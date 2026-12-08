package com.example.animelib.adapters;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewStub;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListUpdateCallback;
import androidx.recyclerview.widget.RecyclerView;

import com.example.animelib.R;
import com.example.animelib.managers.CommentsDataCoordinator;
import com.example.animelib.models.CommentsResponse;
import com.example.animelib.ui.sheets.settings.CommentSettingsBottomSheet;
import com.example.animelib.util.CommentFormattingHelper;
import com.example.animelib.util.CommentHtmlProcessor;
import com.example.animelib.util.ImageLoader;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class CommentsAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    private static final int INITIAL_CHUNK_INSERT_SIZE = 3;
    private static final int CHUNK_INSERT_SIZE = 2;
    private static final long CHUNK_FALLBACK_DELAY_MS = 16L;
    private static final int PORTRAIT_FRAME_REVEAL_CHUNK = 2;
    private static final int PORTRAIT_APPEND_REVEAL_COUNT = 6;
    public static final int INITIAL_PORTRAIT_RENDER_COUNT = 6;
    public static final int PORTRAIT_SCROLL_BATCH_SIZE = 12;

    public static final String PAYLOAD_VOTES = "payload_votes";
    public static final String PAYLOAD_CONTENT_PARSED = "payload_content_parsed";
    public static final String PAYLOAD_REPLY_STATE = "payload_reply_state";

    public interface CommentActionListener {
        void onReplyClicked(CommentsResponse.CommentItem comment);
        void onReplyCancelled(CommentsResponse.CommentItem comment);
        void onSendInlineReply(CommentsResponse.CommentItem comment, CharSequence rawText, EditText inputField);
        void onVoteClicked(CommentsResponse.CommentItem comment, int targetVote);
        void onMoreActionsClicked(View anchorView, CommentsResponse.CommentItem comment);
        default void onInlineReplyInputBound(EditText inputField, View inlineReplyContainer) {}
        default void onRepliesExpanded(long parentId) {}
    }

    public interface AsyncHtmlParseListener {
        void onParseNeeded(CommentsResponse.CommentItem item);
    }

    private CommentActionListener commentActionListener;
    private AsyncHtmlParseListener asyncHtmlParseListener;
    private Long activeReplyCommentId = null;
    private Long pendingAutoFocusReplyCommentId = null;
    private Long submittingReplyCommentId = null;

    public static void applySendButtonLoadingState(View sendButton, View loadingContainer, boolean isLoading) {
        if (sendButton != null) {
            sendButton.setEnabled(!isLoading);
            sendButton.setVisibility(isLoading ? View.INVISIBLE : View.VISIBLE);
        }
        if (loadingContainer != null) {
            loadingContainer.setVisibility(isLoading ? View.VISIBLE : View.GONE);
        }
    }

    private int repliesLimit = 3;
    private final Set<Long> expandedParentIds = new HashSet<>();

    // Cached theme/metrics values for zero-allocation binding
    private CommentHtmlProcessor htmlProcessor;
    private Integer cachedNeutralVoteColor;
    private int cachedVoteUpColor;
    private int cachedVoteDownColor;
    private int cachedPrimaryTextColor;
    private int cachedPurpleColor;
    private float cachedDensity = 0f;
    private int padBaseH;
    private int padReplyIndent;
    private int threadColumnMarginPx;
    private int padBaseV;
    private int stickyPadH;
    private int stickyPadV;
    private int stickyMarginPx;
    private int avatarTargetPx;
    private float avatarCornerRadiusPx;

    // Portrait NestedScrollView virtualization: avoids inflating/measuring offscreen items at once
    private boolean portraitViewportMode = false;
    private final List<DisplayItem> deferredViewportQueue = new ArrayList<>();
    private int pendingPortraitRevealRemaining = 0;
    private boolean pendingPortraitRevealScheduled = false;

    // Frame-paced progressive batch insertion queue (Landscape & Expand)
    private Handler mainHandler;
    private boolean handlerUnavailable = false;
    private boolean choreographerUnavailable = false;
    private boolean pendingFrameScheduled = false;
    private final List<DisplayItem> pendingQueue = new ArrayList<>();
    private Runnable onBatchCompletedListener;

    private final Choreographer.FrameCallback frameInsertCallback = frameTimeNanos -> {
        pendingFrameScheduled = false;
        runNextPendingChunk();
    };

    private final Choreographer.FrameCallback framePortraitRevealCallback = frameTimeNanos -> {
        pendingPortraitRevealScheduled = false;
        runNextPortraitRevealChunk();
    };

    private final Runnable chunkInsertRunnable = this::runNextPendingChunk;
    private final Runnable portraitRevealRunnable = this::runNextPortraitRevealChunk;

    public CommentsAdapter() {
        try {
            setHasStableIds(true);
        } catch (Throwable ignored) {
            // In unmocked JVM unit tests android.database.Observable.mObservers is null
        }
    }

    private void runNextPendingChunk() {
        if (pendingQueue.isEmpty()) {
            if (onBatchCompletedListener != null) {
                onBatchCompletedListener.run();
            }
            return;
        }
        int batchLimit = flat.isEmpty() ? INITIAL_CHUNK_INSERT_SIZE : CHUNK_INSERT_SIZE;
        int count = Math.min(batchLimit, pendingQueue.size());
        int insertPos = flat.size();
        List<DisplayItem> slice = pendingQueue.subList(0, count);
        flat.addAll(slice);
        slice.clear();
        safeNotifyItemRangeInserted(insertPos, count);
        if (!pendingQueue.isEmpty()) {
            scheduleNextChunkFrame();
        } else if (onBatchCompletedListener != null) {
            onBatchCompletedListener.run();
        }
    }

    private void runNextPortraitRevealChunk() {
        if (deferredViewportQueue.isEmpty() || pendingPortraitRevealRemaining <= 0) {
            pendingPortraitRevealRemaining = 0;
            return;
        }
        int count = Math.min(Math.min(PORTRAIT_FRAME_REVEAL_CHUNK, pendingPortraitRevealRemaining), deferredViewportQueue.size());
        int revealed = revealNextViewportBatch(count);
        pendingPortraitRevealRemaining = Math.max(0, pendingPortraitRevealRemaining - revealed);
        if (pendingPortraitRevealRemaining > 0 && !deferredViewportQueue.isEmpty()) {
            schedulePortraitRevealFrame();
        } else {
            pendingPortraitRevealRemaining = 0;
        }
    }

    private void schedulePortraitRevealFrame() {
        if (pendingPortraitRevealScheduled) return;
        if (!choreographerUnavailable) {
            try {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    pendingPortraitRevealScheduled = true;
                    Choreographer.getInstance().postFrameCallback(framePortraitRevealCallback);
                    return;
                }
            } catch (Throwable t) {
                choreographerUnavailable = true;
                pendingPortraitRevealScheduled = false;
            }
        }
        postToMainDelayed(portraitRevealRunnable, CHUNK_FALLBACK_DELAY_MS);
    }

    private void scheduleNextChunkFrame() {
        if (pendingFrameScheduled) return;
        if (!choreographerUnavailable) {
            try {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    pendingFrameScheduled = true;
                    Choreographer.getInstance().postFrameCallback(frameInsertCallback);
                    return;
                }
            } catch (Throwable t) {
                choreographerUnavailable = true;
                pendingFrameScheduled = false;
            }
        }
        postToMainDelayed(chunkInsertRunnable, CHUNK_FALLBACK_DELAY_MS);
    }

    private void cancelScheduledFrames() {
        if ((pendingFrameScheduled || pendingPortraitRevealScheduled) && !choreographerUnavailable) {
            try {
                Choreographer choreographer = Choreographer.getInstance();
                if (pendingFrameScheduled) {
                    choreographer.removeFrameCallback(frameInsertCallback);
                }
                if (pendingPortraitRevealScheduled) {
                    choreographer.removeFrameCallback(framePortraitRevealCallback);
                }
            } catch (Throwable ignored) {}
        }
        pendingFrameScheduled = false;
        pendingPortraitRevealScheduled = false;
        pendingPortraitRevealRemaining = 0;
        removeFromMain(chunkInsertRunnable);
        removeFromMain(portraitRevealRunnable);
    }

    private Handler getSafeMainHandler() {
        if (handlerUnavailable) return null;
        if (mainHandler == null) {
            try {
                Looper looper = Looper.getMainLooper();
                if (looper != null) {
                    mainHandler = new Handler(looper);
                } else {
                    handlerUnavailable = true;
                }
            } catch (Throwable t) {
                handlerUnavailable = true;
            }
        }
        return mainHandler;
    }

    private void postToMain(Runnable r) {
        Handler h = getSafeMainHandler();
        if (h != null) {
            try {
                h.post(r);
                return;
            } catch (Throwable ignored) {}
        }
        r.run();
    }

    private void postToMainDelayed(Runnable r, long delayMs) {
        Handler h = getSafeMainHandler();
        if (h != null) {
            try {
                h.postDelayed(r, delayMs);
                return;
            } catch (Throwable ignored) {}
        }
        r.run();
    }

    private void removeFromMain(Runnable r) {
        Handler h = getSafeMainHandler();
        if (h != null) {
            try {
                h.removeCallbacks(r);
            } catch (Throwable ignored) {}
        }
    }

    private void safeNotifyDataSetChanged() {
        try {
            notifyDataSetChanged();
        } catch (Throwable ignored) {}
    }

    private void safeNotifyItemRangeInserted(int start, int count) {
        try {
            notifyItemRangeInserted(start, count);
        } catch (Throwable t) {
            safeNotifyDataSetChanged();
        }
    }

    // Infinite scroll bottom loading indicator
    private boolean isLoadingMore = false;

    public static class DisplayItem {
        public static final int TYPE_COMMENT = 0;
        public static final int TYPE_SHOW_MORE = 1;
        public static final int TYPE_LOADING_FOOTER = 2;

        final int type;
        final CommentsResponse.CommentItem item;
        final int level;
        final long parentId;
        final int hiddenCount;
        final List<CommentsResponse.CommentItem> hiddenReplies;
        @Nullable final String replyToUsername;
        @Nullable final String formattedDate;
        @Nullable final String sourceHashKey;

        public DisplayItem(CommentsResponse.CommentItem item, int level) {
            this(item, level, null, null, null);
        }

        public DisplayItem(CommentsResponse.CommentItem item,
                           int level,
                           @Nullable String replyToUsername,
                           @Nullable String formattedDate,
                           @Nullable String sourceHashKey) {
            this.type = TYPE_COMMENT;
            this.item = item;
            this.level = level;
            this.parentId = 0;
            this.hiddenCount = 0;
            this.hiddenReplies = null;
            this.replyToUsername = replyToUsername;
            this.formattedDate = formattedDate;
            this.sourceHashKey = sourceHashKey;
        }

        public DisplayItem(long parentId, int hiddenCount, List<CommentsResponse.CommentItem> hiddenReplies) {
            this.type = TYPE_SHOW_MORE;
            this.item = null;
            this.level = 1;
            this.parentId = parentId;
            this.hiddenCount = hiddenCount;
            this.hiddenReplies = hiddenReplies;
            this.replyToUsername = null;
            this.formattedDate = null;
            this.sourceHashKey = null;
        }

        public int getType() {
            return type;
        }

        public CommentsResponse.CommentItem getItem() {
            return item;
        }

        public int getLevel() {
            return level;
        }

        public long getParentId() {
            return parentId;
        }

        public int getHiddenCount() {
            return hiddenCount;
        }

        @Nullable
        public String getSourceHashKey() {
            return sourceHashKey;
        }
    }

    // Source storage
    private final List<CommentsResponse.CommentItem> stickyRoots = new ArrayList<>();
    private final Map<Long, CommentsResponse.CommentItem> allById = new HashMap<>();
    private final List<CommentsResponse.CommentItem> roots = new ArrayList<>();
    private final Map<Long, List<CommentsResponse.CommentItem>> childrenByParentId = new HashMap<>();

    // Flattened visible items for RecyclerView (excluding loading footer)
    private final List<DisplayItem> flat = new ArrayList<>();
    private final Map<Long, CommentHtmlProcessor.ParsedCommentContent> parsedContentCache = new ConcurrentHashMap<>();

    public void setOnBatchCompletedListener(Runnable listener) {
        this.onBatchCompletedListener = listener;
    }

    public void setAsyncHtmlParseListener(@Nullable AsyncHtmlParseListener listener) {
        this.asyncHtmlParseListener = listener;
    }

    public void putParsedContentMap(Map<Long, CommentHtmlProcessor.ParsedCommentContent> map) {
        if (map != null && !map.isEmpty()) {
            parsedContentCache.putAll(map);
        }
    }

    public void notifyCommentContentParsed(long commentId, CommentHtmlProcessor.ParsedCommentContent parsed) {
        if (parsed != null) {
            parsedContentCache.put(commentId, parsed);
        }
        notifyCommentChangedWithPayload(commentId, PAYLOAD_CONTENT_PARSED);
    }

    public void setPortraitViewportMode(boolean enabled) {
        this.portraitViewportMode = enabled;
    }

    public boolean isPortraitViewportMode() {
        return portraitViewportMode;
    }

    public boolean hasDeferredViewportItems() {
        return !deferredViewportQueue.isEmpty();
    }

    public int getDeferredViewportCount() {
        return deferredViewportQueue.size();
    }

    public Set<Long> getExpandedParentIdsSnapshot() {
        return new HashSet<>(expandedParentIds);
    }

    public Set<Long> getLoadedCommentIdsSnapshot() {
        return new HashSet<>(allById.keySet());
    }

    public Map<Long, CommentsResponse.CommentItem> getAllByIdSnapshot() {
        return new HashMap<>(allById);
    }

    public List<DisplayItem> getCurrentVisibleFlatSnapshot() {
        return new ArrayList<>(flat);
    }

    /**
     * Подгружает следующую порцию уже распарсенных комментариев в портретный список.
     */
    public int revealNextViewportBatch(int maxCount) {
        if (deferredViewportQueue.isEmpty()) {
            return 0;
        }
        int count = Math.min(Math.max(1, maxCount), deferredViewportQueue.size());
        int insertPos = flat.size();
        List<DisplayItem> slice = deferredViewportQueue.subList(0, count);
        flat.addAll(slice);
        slice.clear();
        safeNotifyItemRangeInserted(insertPos, count);
        if (deferredViewportQueue.isEmpty() && onBatchCompletedListener != null) {
            onBatchCompletedListener.run();
        }
        return count;
    }

    /**
     * Покадрово (по 2 элемента на vsync) догружает отложенные комментарии в портретный список,
     * не вызывая единовременного раздувания View и пересчёта NestedScrollView во время скролла.
     */
    public void schedulePortraitReveal(int targetCount) {
        if (deferredViewportQueue.isEmpty() || targetCount <= 0) {
            return;
        }
        int clamped = Math.min(targetCount, deferredViewportQueue.size());
        pendingPortraitRevealRemaining = Math.min(
                deferredViewportQueue.size(),
                Math.max(pendingPortraitRevealRemaining, clamped)
        );
        if (!pendingPortraitRevealScheduled) {
            schedulePortraitRevealFrame();
        }
    }

    public boolean isPendingInsertion() {
        return !pendingQueue.isEmpty() || pendingPortraitRevealRemaining > 0;
    }

    public boolean hasAnySourceComments() {
        return !stickyRoots.isEmpty() || !roots.isEmpty();
    }

    public int getTotalTargetCount() {
        return flat.size() + pendingQueue.size() + deferredViewportQueue.size();
    }

    public void cancelPendingInsertions() {
        cancelScheduledFrames();
        pendingQueue.clear();
        deferredViewportQueue.clear();
    }

    private void flushPendingQueueImmediate() {
        cancelScheduledFrames();
        if (!pendingQueue.isEmpty()) {
            int insertPos = flat.size();
            int count = pendingQueue.size();
            flat.addAll(pendingQueue);
            pendingQueue.clear();
            safeNotifyItemRangeInserted(insertPos, count);
        }
    }

    public void setLoadingMore(boolean loadingMore) {
        if (this.isLoadingMore == loadingMore) return;
        this.isLoadingMore = loadingMore;
        int footerPos = flat.size();
        try {
            if (loadingMore) {
                notifyItemInserted(footerPos);
            } else {
                notifyItemRemoved(footerPos);
            }
        } catch (Throwable ignored) {
            safeNotifyDataSetChanged();
        }
    }

    public boolean isLoadingMore() {
        return isLoadingMore;
    }

    public void setRepliesLimit(int limit) {
        if (this.repliesLimit == limit) return;
        this.repliesLimit = limit;
        flushPendingQueueImmediate();
        rebuildFlatImmediate();
    }

    public int getRepliesLimit() {
        return repliesLimit;
    }

    public void markParentExpanded(long parentId) {
        if (expandedParentIds.add(parentId) && commentActionListener != null) {
            commentActionListener.onRepliesExpanded(parentId);
        }
    }

    public void syncExpandedParentIds(Set<Long> parentIds) {
        if (parentIds == null || parentIds.isEmpty()) return;
        boolean changed = expandedParentIds.addAll(parentIds);
        if (changed && hasAnySourceComments()) {
            flushPendingQueueImmediate();
            rebuildFlatImmediate();
        }
    }

    public void setCommentActionListener(CommentActionListener listener) {
        this.commentActionListener = listener;
    }

    public void setActiveReplyCommentId(Long commentId) {
        setActiveReplyCommentId(commentId, false);
    }

    public void setActiveReplyCommentId(Long commentId, boolean requestAutoFocus) {
        if (commentId == null) {
            this.submittingReplyCommentId = null;
            this.pendingAutoFocusReplyCommentId = null;
        } else if (requestAutoFocus) {
            this.pendingAutoFocusReplyCommentId = commentId;
        }
        if (Objects.equals(this.activeReplyCommentId, commentId)) {
            if (requestAutoFocus && commentId != null) {
                notifyCommentChangedWithPayload(commentId, PAYLOAD_REPLY_STATE);
            }
            return;
        }
        Long oldId = this.activeReplyCommentId;
        this.activeReplyCommentId = commentId;
        if (oldId != null) {
            notifyCommentChangedWithPayload(oldId, PAYLOAD_REPLY_STATE);
        }
        if (commentId != null) {
            notifyCommentChangedWithPayload(commentId, PAYLOAD_REPLY_STATE);
        }
    }

    public Long getActiveReplyCommentId() {
        return activeReplyCommentId;
    }

    public void setSubmittingReplyCommentId(Long commentId) {
        this.submittingReplyCommentId = commentId;
    }

    public Long getSubmittingReplyCommentId() {
        return submittingReplyCommentId;
    }

    public void notifyCommentChanged(long commentId) {
        notifyCommentChangedWithPayload(commentId, null);
    }

    public void notifyCommentVotesChanged(long commentId) {
        notifyCommentChangedWithPayload(commentId, PAYLOAD_VOTES);
    }

    private void notifyCommentChangedWithPayload(long commentId, @Nullable Object payload) {
        for (int i = 0, size = flat.size(); i < size; i++) {
            DisplayItem di = flat.get(i);
            if (di.type == DisplayItem.TYPE_COMMENT && di.item != null && di.item.getId() == commentId) {
                try {
                    if (payload != null) {
                        notifyItemChanged(i, payload);
                    } else {
                        notifyItemChanged(i);
                    }
                } catch (Throwable ignored) {}
                return;
            }
        }
    }

    public void clearAll() {
        cancelPendingInsertions();
        isLoadingMore = false;
        activeReplyCommentId = null;
        pendingAutoFocusReplyCommentId = null;
        submittingReplyCommentId = null;
        expandedParentIds.clear();
        stickyRoots.clear();
        allById.clear();
        roots.clear();
        childrenByParentId.clear();
        flat.clear();
        parsedContentCache.clear();
        safeNotifyDataSetChanged();
    }

    /**
     * Мгновенно применить полностью собранный в фоновом потоке снимок дерева комментариев.
     * Если список был пуст — запускается плавная покадровая вставка; иначе применяется DiffUtil без мигания.
     */
    public void applyPreparedSnapshot(@Nullable CommentsDataCoordinator.PreparedTreeSnapshot snapshot,
                                      @Nullable DiffUtil.DiffResult precomputedDiff) {
        if (snapshot == null) return;
        cancelPendingInsertions();
        setLoadingMore(false);

        allById.clear();
        allById.putAll(snapshot.allById);
        stickyRoots.clear();
        stickyRoots.addAll(snapshot.stickyRoots);
        roots.clear();
        roots.addAll(snapshot.roots);
        childrenByParentId.clear();
        for (Map.Entry<Long, List<CommentsResponse.CommentItem>> e : snapshot.childrenByParentId.entrySet()) {
            childrenByParentId.put(e.getKey(), new ArrayList<>(e.getValue()));
        }
        putParsedContentMap(snapshot.parsedContent);

        boolean stateMatchesSnapshot = (snapshot.repliesLimit == this.repliesLimit)
                && Objects.equals(snapshot.expandedParentIds, this.expandedParentIds);
        List<DisplayItem> targetItems = stateMatchesSnapshot
                ? snapshot.flatItems
                : CommentsDataCoordinator.buildFlatListStatic(
                        stickyRoots,
                        roots,
                        allById,
                        childrenByParentId,
                        repliesLimit,
                        expandedParentIds,
                        System.currentTimeMillis()
                );
        DiffUtil.DiffResult effectiveDiff = stateMatchesSnapshot ? precomputedDiff : null;

        if (flat.isEmpty()) {
            enqueueProgressiveInsertion(new ArrayList<>(targetItems), true);
        } else {
            applyTargetFlatWithDiff(targetItems, Math.max(INITIAL_PORTRAIT_RENDER_COUNT, flat.size()), null, effectiveDiff);
        }
    }

    /**
     * Применить предподготовленную в фоне страницу догрузки.
     */
    public void applyPreparedAppendBatch(@Nullable CommentsDataCoordinator.PreparedAppendBatch batch) {
        if (batch == null) return;
        putParsedContentMap(batch.parsedContent);

        for (CommentsResponse.CommentItem r : batch.addedRoots) {
            if (r != null && r.getId() > 0 && !allById.containsKey(r.getId())) {
                allById.put(r.getId(), r);
                roots.add(r);
            }
        }
        CommentsDataCoordinator.registerRepliesBatchStatic(batch.addedReplies, allById, childrenByParentId);

        if (batch.addedRoots.isEmpty()) {
            if (batch.requiresFullRebuild || !batch.addedReplies.isEmpty()) {
                rebuildFlatImmediate();
            }
            return;
        }

        if (batch.requiresFullRebuild) {
            rebuildFlatImmediate();
            return;
        }

        enqueueProgressiveInsertion(new ArrayList<>(batch.newDisplayItems), false);
    }

    /**
     * Установить закреплённые комментарии (если они пришли отдельно).
     */
    public void setStickyComments(List<CommentsResponse.CommentItem> stickyComments) {
        flushPendingQueueImmediate();
        stickyRoots.clear();
        if (stickyComments != null) {
            for (CommentsResponse.CommentItem item : stickyComments) {
                if (item != null) {
                    item.setSticky(true);
                    if (!allById.containsKey(item.getId())) {
                        allById.put(item.getId(), item);
                    } else {
                        CommentsResponse.CommentItem existing = allById.get(item.getId());
                        if (existing != null) existing.setSticky(true);
                    }
                    stickyRoots.add(item);
                }
            }
        }
        if (!stickyRoots.isEmpty() && !roots.isEmpty()) {
            Set<Long> stickyIds = new HashSet<>();
            for (CommentsResponse.CommentItem s : stickyRoots) {
                stickyIds.add(s.getId());
            }
            for (int i = roots.size() - 1; i >= 0; i--) {
                if (stickyIds.contains(roots.get(i).getId())) {
                    roots.remove(i);
                }
            }
        }
        rebuildFlatImmediate();
    }

    /**
     * Задать первую порцию комментариев (закреплённые + 1-я страница) с плавной покадровой вставкой.
     */
    public void setInitialComments(List<CommentsResponse.CommentItem> stickyComments, CommentsResponse response) {
        List<CommentsResponse> pages = response != null ? Collections.singletonList(response) : Collections.emptyList();
        CommentsDataCoordinator.PreparedTreeSnapshot snapshot = CommentsDataCoordinator.compileSnapshot(
                stickyComments,
                pages,
                null,
                true,
                repliesLimit,
                expandedParentIds,
                null,
                System.currentTimeMillis()
        );

        cancelPendingInsertions();
        setLoadingMore(false);
        allById.clear();
        allById.putAll(snapshot.allById);
        stickyRoots.clear();
        stickyRoots.addAll(snapshot.stickyRoots);
        roots.clear();
        roots.addAll(snapshot.roots);
        childrenByParentId.clear();
        childrenByParentId.putAll(snapshot.childrenByParentId);

        if (!flat.isEmpty()) {
            int oldSize = flat.size();
            flat.clear();
            try {
                notifyItemRangeRemoved(0, oldSize);
            } catch (Throwable ignored) {
                safeNotifyDataSetChanged();
            }
        }

        enqueueProgressiveInsertion(new ArrayList<>(snapshot.flatItems), true);
    }

    private Long resolveRootIdForComment(CommentsResponse.CommentItem comment) {
        if (comment == null) return null;
        if (comment.getRoot_id() != null && comment.getRoot_id() > 0) {
            return comment.getRoot_id();
        }
        Long cur = comment.getParent_comment();
        Set<Long> visited = new HashSet<>();
        while (cur != null && cur > 0 && visited.add(cur)) {
            CommentsResponse.CommentItem parent = allById.get(cur);
            if (parent == null) {
                return cur;
            }
            if (parent.getRoot_id() != null && parent.getRoot_id() > 0) {
                return parent.getRoot_id();
            }
            if (parent.getParent_comment() == null || parent.getParent_comment() <= 0) {
                return parent.getId();
            }
            cur = parent.getParent_comment();
        }
        return comment.getParent_comment();
    }

    public boolean containsComment(long commentId) {
        return allById.containsKey(commentId);
    }

    public CommentsResponse.CommentItem getCommentById(long commentId) {
        return allById.get(commentId);
    }

    public int findCommentAdapterPosition(long commentId) {
        for (int i = 0, size = flat.size(); i < size; i++) {
            DisplayItem di = flat.get(i);
            if (di.type == DisplayItem.TYPE_COMMENT && di.item != null && di.item.getId() == commentId) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Мгновенно добавить новый комментарий/ответ или обновить отредактированный комментарий в списке.
     */
    public void upsertComment(CommentsResponse.CommentItem comment, boolean prependRoot) {
        if (comment == null || comment.getId() <= 0) return;
        flushPendingQueueImmediate();
        parsedContentCache.remove(comment.getId());

        if (allById.containsKey(comment.getId())) {
            replaceExistingCommentInPlace(comment);
            rebuildFlatInternal(flat.size(), comment.getId());
            return;
        }

        insertCommentIntoSourceStructures(comment, prependRoot);
        rebuildFlatInternal(flat.size() + 1, comment.getId());
    }

    private void replaceExistingCommentInPlace(CommentsResponse.CommentItem updated) {
        CommentsResponse.CommentItem existing = allById.get(updated.getId());
        if (existing != null && existing != updated) {
            if (updated.getComment() != null) existing.setComment(updated.getComment());
            if (updated.getUser() != null) existing.setUser(updated.getUser());
            if (updated.getVotes() != null) existing.setVotes(updated.getVotes());
            if (updated.getCreated_at() != null) existing.setCreated_at(updated.getCreated_at());
            if (updated.getCreated_at_ts() > 0) existing.setCreated_at_ts(updated.getCreated_at_ts());
        } else {
            allById.put(updated.getId(), updated);
        }
    }

    private void insertCommentIntoSourceStructures(CommentsResponse.CommentItem comment, boolean prependRoot) {
        allById.put(comment.getId(), comment);
        boolean isReply = CommentsDataCoordinator.isReplyComment(comment);
        if (isReply) {
            Long rootId = resolveRootIdForComment(comment);
            if (rootId != null && rootId > 0) {
                markParentExpanded(rootId);
            }
            if (comment.getParent_comment() != null && comment.getParent_comment() > 0) {
                markParentExpanded(comment.getParent_comment());
            }
            CommentsDataCoordinator.attachReplyToParentMapStatic(comment, allById, childrenByParentId);
        } else {
            if (prependRoot) {
                roots.add(0, comment);
            } else {
                roots.add(comment);
            }
        }
    }

    /**
     * Обновить страницы комментариев после перезагрузки с сервера без сброса раскрытых веток и позиции портретного вьюпорта.
     */
    public void replacePagesOnRefresh(List<CommentsResponse.CommentItem> stickyComments,
                                      List<CommentsResponse> pages,
                                      CommentsResponse.CommentItem ensurePresentComment,
                                      boolean prependRootIfMissing) {
        flushPendingQueueImmediate();
        int previousVisibleCount = flat.size();
        cancelPendingInsertions();
        setLoadingMore(false);

        if (ensurePresentComment != null && ensurePresentComment.getId() > 0
                && CommentsDataCoordinator.isReplyComment(ensurePresentComment)) {
            Long rootId = resolveRootIdForComment(ensurePresentComment);
            if (rootId != null && rootId > 0) {
                expandedParentIds.add(rootId);
            }
        }

        CommentsDataCoordinator.PreparedTreeSnapshot snapshot = CommentsDataCoordinator.compileSnapshot(
                stickyComments,
                pages,
                ensurePresentComment,
                prependRootIfMissing,
                repliesLimit,
                expandedParentIds,
                null,
                System.currentTimeMillis()
        );

        allById.clear();
        allById.putAll(snapshot.allById);
        stickyRoots.clear();
        stickyRoots.addAll(snapshot.stickyRoots);
        roots.clear();
        roots.addAll(snapshot.roots);
        childrenByParentId.clear();
        childrenByParentId.putAll(snapshot.childrenByParentId);

        Long ensureVisibleId = (ensurePresentComment != null && ensurePresentComment.getId() > 0)
                ? ensurePresentComment.getId() : null;
        applyTargetFlatWithDiff(snapshot.flatItems, previousVisibleCount, ensureVisibleId, null);
    }

    public void setPageResponse(CommentsResponse response, int page) {
        setInitialComments(new ArrayList<>(stickyRoots), response);
    }

    /**
     * Плавно догрузить следующую страницу комментариев в конец списка без перерисовки существующих элементов.
     */
    public void appendCommentsPage(CommentsResponse response) {
        if (response == null || response.getData() == null) {
            return;
        }

        List<CommentsResponse.CommentItem> newRoots = response.getData().getRoot();
        List<CommentsResponse.CommentItem> replies = response.getData().getReplies();

        List<CommentsResponse.CommentItem> addedRoots = new ArrayList<>();
        if (newRoots != null) {
            for (CommentsResponse.CommentItem r : newRoots) {
                if (r == null) continue;
                if (allById.containsKey(r.getId())) {
                    continue;
                }
                allById.put(r.getId(), r);
                roots.add(r);
                addedRoots.add(r);
            }
        }

        int addedReplies = CommentsDataCoordinator.registerRepliesBatchStatic(replies, allById, childrenByParentId);

        if (addedRoots.isEmpty()) {
            if (addedReplies > 0) {
                rebuildFlatImmediate();
            }
            return;
        }

        long nowMs = System.currentTimeMillis();
        List<DisplayItem> newDisplayItems = new ArrayList<>();
        for (CommentsResponse.CommentItem addedRoot : addedRoots) {
            CommentsDataCoordinator.collectWithChildrenStatic(
                    addedRoot,
                    0,
                    allById,
                    childrenByParentId,
                    repliesLimit,
                    expandedParentIds,
                    nowMs,
                    newDisplayItems
            );
        }

        enqueueProgressiveInsertion(newDisplayItems, false);
    }

    public void appendResponse(CommentsResponse response, boolean append) {
        if (!append) {
            setInitialComments(new ArrayList<>(stickyRoots), response);
        } else {
            appendCommentsPage(response);
        }
    }

    private void enqueueProgressiveInsertion(List<DisplayItem> itemsToInsert, boolean isInitialBatch) {
        if (itemsToInsert == null || itemsToInsert.isEmpty()) {
            if (onBatchCompletedListener != null) {
                onBatchCompletedListener.run();
            }
            return;
        }

        if (portraitViewportMode) {
            if (isInitialBatch) {
                int initialCount = Math.min(INITIAL_PORTRAIT_RENDER_COUNT, itemsToInsert.size());
                if (initialCount > 0) {
                    int insertPos = flat.size();
                    flat.addAll(itemsToInsert.subList(0, initialCount));
                    safeNotifyItemRangeInserted(insertPos, initialCount);
                }
                if (itemsToInsert.size() > initialCount) {
                    deferredViewportQueue.addAll(itemsToInsert.subList(initialCount, itemsToInsert.size()));
                } else if (onBatchCompletedListener != null) {
                    onBatchCompletedListener.run();
                }
            } else {
                boolean hadDeferred = !deferredViewportQueue.isEmpty();
                deferredViewportQueue.addAll(itemsToInsert);
                if (!hadDeferred) {
                    schedulePortraitReveal(PORTRAIT_APPEND_REVEAL_COUNT);
                }
            }
            return;
        }

        boolean wasQueueRunning = !pendingQueue.isEmpty();
        pendingQueue.addAll(itemsToInsert);

        if (!wasQueueRunning) {
            cancelScheduledFrames();
            if (isInitialBatch) {
                chunkInsertRunnable.run();
            } else {
                postToMain(chunkInsertRunnable);
            }
        }
    }

    private void rebuildFlatImmediate() {
        rebuildFlatInternal(flat.size(), null);
    }

    private void rebuildFlatInternal(int previousVisibleCount, Long ensureVisibleCommentId) {
        cancelPendingInsertions();
        setLoadingMore(false);
        List<DisplayItem> allItems = CommentsDataCoordinator.buildFlatListStatic(
                stickyRoots,
                roots,
                allById,
                childrenByParentId,
                repliesLimit,
                expandedParentIds,
                System.currentTimeMillis()
        );
        applyTargetFlatWithDiff(allItems, previousVisibleCount, ensureVisibleCommentId, null);
    }

    private void applyTargetFlatWithDiff(List<DisplayItem> allItems,
                                         int previousVisibleCount,
                                         @Nullable Long ensureVisibleCommentId,
                                         @Nullable DiffUtil.DiffResult precomputedDiff) {
        List<DisplayItem> targetVisible;
        deferredViewportQueue.clear();
        pendingPortraitRevealRemaining = 0;
        if (portraitViewportMode) {
            int minRequired = Math.max(INITIAL_PORTRAIT_RENDER_COUNT, previousVisibleCount);
            if (!flat.isEmpty()) {
                for (int j = flat.size() - 1; j >= 0; j--) {
                    DisplayItem lastDi = flat.get(j);
                    if (lastDi.type == DisplayItem.TYPE_COMMENT && lastDi.item != null) {
                        long lastVisibleId = lastDi.item.getId();
                        for (int i = 0; i < allItems.size(); i++) {
                            DisplayItem candidate = allItems.get(i);
                            if (candidate.type == DisplayItem.TYPE_COMMENT && candidate.item != null
                                    && candidate.item.getId() == lastVisibleId) {
                                minRequired = Math.max(minRequired, i + 1);
                                break;
                            }
                        }
                        break;
                    }
                }
            }
            if (ensureVisibleCommentId != null) {
                for (int i = 0; i < allItems.size(); i++) {
                    DisplayItem di = allItems.get(i);
                    if (di.type == DisplayItem.TYPE_COMMENT && di.item != null
                            && di.item.getId() == ensureVisibleCommentId) {
                        minRequired = Math.max(minRequired, i + 1);
                        break;
                    }
                }
            }
            int keepCount = Math.min(allItems.size(), minRequired);
            targetVisible = keepCount > 0 ? new ArrayList<>(allItems.subList(0, keepCount)) : new ArrayList<>();
            if (allItems.size() > keepCount) {
                deferredViewportQueue.addAll(allItems.subList(keepCount, allItems.size()));
            }
        } else {
            targetVisible = new ArrayList<>(allItems);
        }

        if (flat.isEmpty()) {
            flat.addAll(targetVisible);
            if (!targetVisible.isEmpty()) {
                safeNotifyItemRangeInserted(0, targetVisible.size());
            }
            return;
        }

        if (targetVisible.isEmpty()) {
            int removedCount = flat.size();
            flat.clear();
            try {
                notifyItemRangeRemoved(0, removedCount);
            } catch (Throwable ignored) {
                safeNotifyDataSetChanged();
            }
            return;
        }

        DiffUtil.DiffResult diff = (precomputedDiff != null && !portraitViewportMode)
                ? precomputedDiff
                : CommentsDataCoordinator.calculateDisplayDiff(flat, targetVisible);

        flat.clear();
        flat.addAll(targetVisible);

        try {
            diff.dispatchUpdatesTo(new ListUpdateCallback() {
                @Override
                public void onInserted(int position, int count) {
                    try {
                        notifyItemRangeInserted(position, count);
                    } catch (Throwable ignored) {}
                }

                @Override
                public void onRemoved(int position, int count) {
                    try {
                        notifyItemRangeRemoved(position, count);
                    } catch (Throwable ignored) {}
                }

                @Override
                public void onMoved(int fromPosition, int toPosition) {
                    try {
                        notifyItemMoved(fromPosition, toPosition);
                    } catch (Throwable ignored) {}
                }

                @Override
                public void onChanged(int position, int count, @Nullable Object payload) {
                    try {
                        notifyItemRangeChanged(position, count, payload);
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            safeNotifyDataSetChanged();
        }
    }

    public void expandReplies(long parentId, int position, List<CommentsResponse.CommentItem> hiddenReplies) {
        markParentExpanded(parentId);

        int targetPos = -1;
        if (position >= 0 && position < flat.size()) {
            DisplayItem candidate = flat.get(position);
            if (candidate.type == DisplayItem.TYPE_SHOW_MORE && candidate.parentId == parentId) {
                targetPos = position;
            }
        }
        if (targetPos < 0) {
            for (int i = 0; i < flat.size(); i++) {
                DisplayItem candidate = flat.get(i);
                if (candidate.type == DisplayItem.TYPE_SHOW_MORE && candidate.parentId == parentId) {
                    targetPos = i;
                    break;
                }
            }
        }
        if (targetPos < 0) return;

        flat.remove(targetPos);
        try {
            notifyItemRemoved(targetPos);
        } catch (Throwable ignored) {}

        long nowMs = System.currentTimeMillis();
        List<DisplayItem> newItems = new ArrayList<>();
        if (hiddenReplies != null) {
            for (CommentsResponse.CommentItem child : hiddenReplies) {
                newItems.add(CommentsDataCoordinator.createEnrichedDisplayItem(child, 1, allById, nowMs));
            }
        }

        if (!newItems.isEmpty()) {
            if (newItems.size() <= 6) {
                flat.addAll(targetPos, newItems);
                safeNotifyItemRangeInserted(targetPos, newItems.size());
            } else {
                List<DisplayItem> firstBatch = new ArrayList<>(newItems.subList(0, 6));
                flat.addAll(targetPos, firstBatch);
                safeNotifyItemRangeInserted(targetPos, firstBatch.size());
                expandRemainingRepliesChunked(parentId, targetPos + firstBatch.size(), new ArrayList<>(newItems.subList(6, newItems.size())));
            }
        }
    }

    private void expandRemainingRepliesChunked(long parentId, int nextPos, List<DisplayItem> remaining) {
        if (remaining.isEmpty()) return;
        postToMainDelayed(() -> {
            if (!expandedParentIds.contains(parentId) || remaining.isEmpty()) return;
            int safePos = Math.min(nextPos, flat.size());
            int count = Math.min(CHUNK_INSERT_SIZE, remaining.size());
            List<DisplayItem> sub = new ArrayList<>(remaining.subList(0, count));
            flat.addAll(safePos, sub);
            safeNotifyItemRangeInserted(safePos, count);
            if (remaining.size() > count) {
                expandRemainingRepliesChunked(parentId, safePos + count, new ArrayList<>(remaining.subList(count, remaining.size())));
            }
        }, CHUNK_FALLBACK_DELAY_MS);
    }

    private void ensureThemeMetricsInitialized(Context context) {
        if (cachedDensity > 0f && htmlProcessor != null && cachedNeutralVoteColor != null) {
            return;
        }
        cachedDensity = context.getResources().getDisplayMetrics().density;
        padBaseH = com.example.animelib.util.DesignTokens.dimenPx(context, R.dimen.ds_space_md);
        padReplyIndent = com.example.animelib.util.DesignTokens.dimenPx(context, R.dimen.ds_space_md);
        threadColumnMarginPx = com.example.animelib.util.DesignTokens.dimenPx(context, R.dimen.ds_space_lg);
        padBaseV = com.example.animelib.util.DesignTokens.dimenPx(context, R.dimen.ds_space_sm);
        stickyPadH = com.example.animelib.util.DesignTokens.dimenPx(context, R.dimen.ds_radius_md_plus);
        stickyPadV = com.example.animelib.util.DesignTokens.dimenPx(context, R.dimen.ds_space_sm_plus);
        stickyMarginPx = com.example.animelib.util.DesignTokens.dimenPx(context, R.dimen.ds_space_xs);
        avatarTargetPx = Math.max(68, Math.round(34f * cachedDensity));
        avatarCornerRadiusPx = com.example.animelib.util.DesignTokens.dimen(context, R.dimen.ds_radius_sm);
        cachedNeutralVoteColor = com.example.animelib.util.DesignTokens.color(context, R.color.ds_text_secondary);
        cachedVoteUpColor = com.example.animelib.util.DesignTokens.color(context, R.color.ds_vote_up);
        cachedVoteDownColor = com.example.animelib.util.DesignTokens.color(context, R.color.ds_vote_down);
        cachedPrimaryTextColor = CommentHtmlProcessor.resolvePrimaryTextColor(context);
        cachedPurpleColor = com.example.animelib.util.DesignTokens.color(context, R.color.ds_accent);
        htmlProcessor = new CommentHtmlProcessor(context);
    }

    @Override
    public long getItemId(int position) {
        if (position >= 0 && position < flat.size()) {
            DisplayItem di = flat.get(position);
            if (di.type == DisplayItem.TYPE_SHOW_MORE) {
                return -1_000_000_000L - Math.abs(di.parentId);
            }
            if (di.item != null && di.item.getId() > 0) {
                return di.item.getId();
            }
            return -2_000_000_000L - position;
        }
        if (isLoadingMore && position == flat.size()) {
            return Long.MIN_VALUE + 1L;
        }
        return RecyclerView.NO_ID;
    }

    @Override
    public int getItemViewType(int position) {
        if (position >= 0 && position < flat.size()) {
            return flat.get(position).type;
        }
        if (isLoadingMore && position == flat.size()) {
            return DisplayItem.TYPE_LOADING_FOOTER;
        }
        return DisplayItem.TYPE_COMMENT;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ensureThemeMetricsInitialized(parent.getContext());
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == DisplayItem.TYPE_LOADING_FOOTER) {
            View v = inflater.inflate(R.layout.item_comment_loading, parent, false);
            return new LoadingFooterVH(v);
        }
        if (viewType == DisplayItem.TYPE_SHOW_MORE) {
            View v = inflater.inflate(R.layout.item_comment_show_more, parent, false);
            com.example.animelib.util.TvFocusHelper.applyFocusTree(v);
            return new ShowMoreVH(v, this);
        }
        View v = inflater.inflate(R.layout.item_comment, parent, false);
        com.example.animelib.util.TvFocusHelper.applyFocusTree(v);
        return new CommentVH(v, this);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder rawHolder, int position, @NonNull List<Object> payloads) {
        if (payloads.isEmpty()) {
            onBindViewHolder(rawHolder, position);
            return;
        }
        if (!(rawHolder instanceof CommentVH) || position < 0 || position >= flat.size()) {
            onBindViewHolder(rawHolder, position);
            return;
        }

        ensureThemeMetricsInitialized(rawHolder.itemView.getContext());
        CommentVH holder = (CommentVH) rawHolder;
        DisplayItem di = flat.get(position);
        CommentsResponse.CommentItem item = di.item;
        if (item == null) return;

        boolean handledAll = true;
        for (Object p : payloads) {
            if (PAYLOAD_VOTES.equals(p)) {
                bindVotes(holder, item);
            } else if (PAYLOAD_CONTENT_PARSED.equals(p)) {
                bindCommentBody(holder, di, item);
            } else if (PAYLOAD_REPLY_STATE.equals(p)) {
                bindInlineReplyState(holder, item);
            } else {
                handledAll = false;
            }
        }
        if (!handledAll) {
            onBindViewHolder(rawHolder, position);
        }
    }

    @SuppressLint("SetTextI18n")
    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder rawHolder, int position) {
        if (rawHolder instanceof LoadingFooterVH) {
            return;
        }

        if (position < 0 || position >= flat.size()) return;

        if (rawHolder instanceof ShowMoreVH) {
            ShowMoreVH holder = (ShowMoreVH) rawHolder;
            DisplayItem di = flat.get(position);
            int baseH = portraitViewportMode ? 0 : padBaseH;
            int leftPad = baseH + padReplyIndent;
            int rightPad = baseH;
            if (holder.itemView.getPaddingLeft() != leftPad
                    || holder.itemView.getPaddingTop() != padBaseV
                    || holder.itemView.getPaddingRight() != rightPad
                    || holder.itemView.getPaddingBottom() != padBaseV) {
                holder.itemView.setPadding(leftPad, padBaseV, rightPad, padBaseV);
            }
            if (holder.ivShowMoreIcon != null && holder.ivShowMoreIcon.getRotation() != 0f) {
                holder.ivShowMoreIcon.setRotation(0f);
            }
            if (holder.threadGuideLine != null && holder.threadGuideLine.getVisibility() != View.VISIBLE) {
                holder.threadGuideLine.setVisibility(View.VISIBLE);
            }
            if (holder.tvShowMoreText != null && holder.boundHiddenCount != di.hiddenCount) {
                holder.boundHiddenCount = di.hiddenCount;
                holder.tvShowMoreText.setText("Показать ещё " + CommentSettingsBottomSheet.formatRepliesPlural(di.hiddenCount));
            }
            return;
        }

        ensureThemeMetricsInitialized(rawHolder.itemView.getContext());

        CommentVH holder = (CommentVH) rawHolder;
        DisplayItem di = flat.get(position);
        CommentsResponse.CommentItem item = di.item;
        if (item == null) return;
        holder.boundItem = item;

        String username = item.getUser() != null ? item.getUser().getUsername() : "";
        if (!Objects.equals(holder.boundUsername, username)) {
            holder.boundUsername = username;
            holder.usernameView.setText(username);
        }

        if (di.level > 0) {
            String replyUser = di.replyToUsername;
            if (replyUser == null) {
                Long parentId = item.getParent_comment() != null ? item.getParent_comment() : item.getRoot_id();
                CommentsResponse.CommentItem parentComment = parentId != null ? allById.get(parentId) : null;
                if (parentComment != null && parentComment.getUser() != null) {
                    replyUser = parentComment.getUser().getUsername();
                }
            }
            if (replyUser != null && !replyUser.isEmpty()) {
                if (!Objects.equals(holder.boundReplyTo, replyUser)) {
                    holder.boundReplyTo = replyUser;
                    holder.replyToView.setText(replyUser);
                }
                if (holder.llReply.getVisibility() != View.VISIBLE) {
                    holder.llReply.setVisibility(View.VISIBLE);
                }
            } else if (holder.llReply.getVisibility() != View.GONE) {
                holder.llReply.setVisibility(View.GONE);
            }
        } else if (holder.llReply.getVisibility() != View.GONE) {
            holder.llReply.setVisibility(View.GONE);
        }

        bindCommentBody(holder, di, item);

        String dateStr = di.formattedDate != null
                ? di.formattedDate
                : CommentsDataCoordinator.formatRelativeTime(item.getCreated_at_ts(), item.getCreated_at(), System.currentTimeMillis());
        if (!Objects.equals(holder.boundDateStr, dateStr)) {
            holder.boundDateStr = dateStr;
            holder.dateView.setText(dateStr);
        }

        bindVotes(holder, item);
        bindInlineReplyState(holder, item);

        if (holder.boundLevel != di.level) {
            holder.boundLevel = di.level;
            boolean isReply = di.level > 0;
            if (holder.threadGuideLine != null) {
                int guideVis = isReply ? View.VISIBLE : View.GONE;
                if (holder.threadGuideLine.getVisibility() != guideVis) {
                    holder.threadGuideLine.setVisibility(guideVis);
                }
            }
            if (holder.commentContentColumn != null) {
                ViewGroup.LayoutParams rawLp = holder.commentContentColumn.getLayoutParams();
                if (rawLp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) rawLp;
                    int targetStart = isReply ? threadColumnMarginPx : 0;
                    if (lp.getMarginStart() != targetStart) {
                        lp.setMarginStart(targetStart);
                        holder.commentContentColumn.setLayoutParams(lp);
                    }
                }
            }
        }

        boolean isSticky = item.isSticky();
        if (holder.stickyBadgeContainer != null) {
            int badgeVis = isSticky ? View.VISIBLE : View.GONE;
            if (holder.stickyBadgeContainer.getVisibility() != badgeVis) {
                holder.stickyBadgeContainer.setVisibility(badgeVis);
            }
        }

        if (!Objects.equals(holder.boundStickyState, isSticky)) {
            holder.boundStickyState = isSticky;
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) holder.itemView.getLayoutParams();
            if (isSticky) {
                holder.itemView.setBackgroundResource(R.drawable.bg_sticky_comment);
                if (lp != null && (lp.leftMargin != 0 || lp.topMargin != stickyMarginPx
                        || lp.rightMargin != 0 || lp.bottomMargin != stickyMarginPx)) {
                    lp.setMargins(0, stickyMarginPx, 0, stickyMarginPx);
                    holder.itemView.setLayoutParams(lp);
                }
            } else {
                holder.itemView.setBackgroundColor(Color.TRANSPARENT);
                if (lp != null && (lp.leftMargin != 0 || lp.topMargin != 0 || lp.rightMargin != 0 || lp.bottomMargin != 0)) {
                    lp.setMargins(0, 0, 0, 0);
                    holder.itemView.setLayoutParams(lp);
                }
            }
        }

        int baseH = portraitViewportMode ? 0 : padBaseH;
        int leftPad = (isSticky ? stickyPadH : baseH) + (di.level > 0 ? padReplyIndent : 0);
        int rightPad = isSticky ? stickyPadH : baseH;
        int topPad = isSticky ? stickyPadV : padBaseV;
        int bottomPad = isSticky ? stickyPadV : padBaseV;

        if (holder.itemView.getPaddingLeft() != leftPad
                || holder.itemView.getPaddingTop() != topPad
                || holder.itemView.getPaddingRight() != rightPad
                || holder.itemView.getPaddingBottom() != bottomPad) {
            holder.itemView.setPadding(leftPad, topPad, rightPad, bottomPad);
        }

        String avatarUrl = null;
        if (item.getUser() != null && item.getUser().getAvatar() != null) {
            avatarUrl = item.getUser().getAvatar().getUrl();
        }
        if (!Objects.equals(holder.boundAvatarUrl, avatarUrl) || holder.avatarView.getDrawable() == null) {
            holder.boundAvatarUrl = avatarUrl;
            ImageLoader.getInstance().loadAvatarInto(
                    holder.avatarView,
                    avatarUrl,
                    R.drawable.ic_avatar_placeholder,
                    avatarTargetPx,
                    avatarCornerRadiusPx
            );
        }
    }

    private void bindCommentBody(CommentVH holder, DisplayItem di, CommentsResponse.CommentItem item) {
        String commentText = item.getComment() != null ? item.getComment() : "";
        String expectedSourceKey = di.sourceHashKey != null
                ? di.sourceHashKey
                : CommentHtmlProcessor.computeSourceKey(commentText);
        CommentHtmlProcessor.ParsedCommentContent parsed = parsedContentCache.get(item.getId());

        if (parsed == null || !expectedSourceKey.equals(parsed.sourceHashKey)) {
            if (!CommentHtmlProcessor.containsHtmlTagOrEntity(commentText)) {
                parsed = CommentHtmlProcessor.ParsedCommentContent.simple(expectedSourceKey, CommentHtmlProcessor.normalizeHtmlWhitespace(commentText));
                parsedContentCache.put(item.getId(), parsed);
            } else if (asyncHtmlParseListener != null) {
                // Никогда не блокируем UI-поток вызовом Jsoup/Html.fromHtml при промахе кэша
                if (holder.spoilerContainer.getVisibility() != View.GONE) {
                    holder.spoilerContainer.removeAllViews();
                    holder.spoilerContainer.setVisibility(View.GONE);
                }
                if (holder.spoilerContainer.getTag() != null) {
                    holder.spoilerContainer.setTag(null);
                }
                if (holder.commentHtmlView.getVisibility() != View.VISIBLE) {
                    holder.commentHtmlView.setVisibility(View.VISIBLE);
                }
                if (!"__pending__".equals(holder.boundSimpleTextKey)) {
                    holder.boundSimpleTextKey = "__pending__";
                    holder.commentHtmlView.setText("");
                }
                asyncHtmlParseListener.onParseNeeded(item);
                return;
            } else {
                parsed = CommentHtmlProcessor.parseHtmlOffThread(commentText, cachedPrimaryTextColor, cachedPurpleColor);
                parsedContentCache.put(item.getId(), parsed);
            }
        }

        if (parsed.isSimple()) {
            if (holder.commentHtmlView.getVisibility() != View.VISIBLE) {
                holder.commentHtmlView.setVisibility(View.VISIBLE);
            }
            if (holder.spoilerContainer.getVisibility() != View.GONE) {
                holder.spoilerContainer.removeAllViews();
                holder.spoilerContainer.setVisibility(View.GONE);
            }
            if (holder.spoilerContainer.getTag() != null) {
                holder.spoilerContainer.setTag(null);
            }
            String simpleKey = item.getId() + ":" + parsed.sourceHashKey;
            if (!simpleKey.equals(holder.boundSimpleTextKey)) {
                holder.boundSimpleTextKey = simpleKey;
                holder.commentHtmlView.setText(parsed.simpleText);
            }
        } else {
            holder.boundSimpleTextKey = null;
            if (holder.commentHtmlView.getVisibility() != View.GONE) {
                holder.commentHtmlView.setVisibility(View.GONE);
            }
            if (holder.spoilerContainer.getVisibility() != View.VISIBLE) {
                holder.spoilerContainer.setVisibility(View.VISIBLE);
            }
            String renderTag = item.getId() + ":" + parsed.sourceHashKey;
            Object currentTag = holder.spoilerContainer.getTag();
            if (!renderTag.equals(currentTag)) {
                holder.spoilerContainer.setTag(renderTag);
                htmlProcessor.renderParsedBlocks(parsed, holder.spoilerContainer);
            }
        }
    }

    private void bindVotes(CommentVH holder, CommentsResponse.CommentItem item) {
        ensureThemeMetricsInitialized(holder.itemView.getContext());
        int neutralColor = cachedNeutralVoteColor;
        int score = item.getVotes() != null ? (item.getVotes().getUp() - item.getVotes().getDown()) : 0;
        int targetScoreColor = score > 0 ? cachedVoteUpColor : (score < 0 ? cachedVoteDownColor : neutralColor);

        if (holder.boundVoteScore == null || holder.boundVoteScore != score) {
            holder.boundVoteScore = score;
            holder.votesView.setText(score == 0 ? "0" : String.valueOf(Math.abs(score)));
        }
        if (holder.boundVoteScoreColor == null || holder.boundVoteScoreColor != targetScoreColor) {
            holder.boundVoteScoreColor = targetScoreColor;
            holder.votesView.setTextColor(targetScoreColor);
        }

        Integer userVote = getUserVoteValue(item.getVotes());
        int upTint = (userVote != null && userVote == 1) ? cachedVoteUpColor : neutralColor;
        int downTint = (userVote != null && userVote == 0) ? cachedVoteDownColor : neutralColor;

        if (holder.voteUpIcon instanceof ImageView
                && (holder.boundVoteUpColor == null || holder.boundVoteUpColor != upTint)) {
            holder.boundVoteUpColor = upTint;
            ((ImageView) holder.voteUpIcon).setColorFilter(upTint);
        }
        if (holder.voteDownIcon instanceof ImageView
                && (holder.boundVoteDownColor == null || holder.boundVoteDownColor != downTint)) {
            holder.boundVoteDownColor = downTint;
            ((ImageView) holder.voteDownIcon).setColorFilter(downTint);
        }
    }

    private void bindInlineReplyState(CommentVH holder, CommentsResponse.CommentItem item) {
        boolean isReplyingToThis = (activeReplyCommentId != null && activeReplyCommentId.equals(item.getId()));
        if (isReplyingToThis) {
            holder.ensureInlineReplyInflated();
            if (holder.inlineReplyContainer != null) {
                holder.inlineReplyContainer.setVisibility(View.VISIBLE);
                boolean isSubmittingThisReply = (submittingReplyCommentId != null && submittingReplyCommentId.equals(item.getId()));
                applySendButtonLoadingState(holder.btnInlineSendComment, holder.inlineSendCommentLoadingContainer, isSubmittingThisReply);

                String replyToUsername = (item.getUser() != null && item.getUser().getUsername() != null)
                        ? item.getUser().getUsername() : "пользователю";
                if (holder.tvInlineReplyToText != null) {
                    holder.tvInlineReplyToText.setText("Ответ для @" + replyToUsername);
                }
                if (holder.btnInlineCancelReply != null) {
                    holder.btnInlineCancelReply.setOnClickListener(v -> {
                        if (submittingReplyCommentId != null && submittingReplyCommentId.equals(item.getId())) {
                            return;
                        }
                        setActiveReplyCommentId(null);
                        if (commentActionListener != null) {
                            commentActionListener.onReplyCancelled(item);
                        }
                    });
                }
                if (holder.inlineCommentInputField != null) {
                    CommentFormattingHelper.attachFormattingTextWatcher(holder.inlineCommentInputField);
                    if (commentActionListener != null) {
                        commentActionListener.onInlineReplyInputBound(holder.inlineCommentInputField, holder.inlineReplyContainer);
                    }
                    boolean shouldAutoFocus = !isSubmittingThisReply
                            && pendingAutoFocusReplyCommentId != null
                            && pendingAutoFocusReplyCommentId.equals(item.getId());
                    if (shouldAutoFocus) {
                        pendingAutoFocusReplyCommentId = null;
                        holder.inlineCommentInputField.post(() -> {
                            if (activeReplyCommentId == null || !activeReplyCommentId.equals(item.getId())) {
                                return;
                            }
                            holder.inlineCommentInputField.requestFocus();
                            try {
                                InputMethodManager imm = (InputMethodManager) holder.itemView.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
                                if (imm != null) {
                                    imm.showSoftInput(holder.inlineCommentInputField, InputMethodManager.SHOW_IMPLICIT);
                                }
                            } catch (Exception ignored) {}
                        });
                    }
                }
                if (holder.btnInlineFormatBold != null && holder.inlineCommentInputField != null) {
                    holder.btnInlineFormatBold.setOnClickListener(v -> CommentFormattingHelper.applyFormat(holder.inlineCommentInputField, CommentFormattingHelper.FormatType.BOLD));
                }
                if (holder.btnInlineFormatItalic != null && holder.inlineCommentInputField != null) {
                    holder.btnInlineFormatItalic.setOnClickListener(v -> CommentFormattingHelper.applyFormat(holder.inlineCommentInputField, CommentFormattingHelper.FormatType.ITALIC));
                }
                if (holder.btnInlineFormatUnderline != null && holder.inlineCommentInputField != null) {
                    holder.btnInlineFormatUnderline.setOnClickListener(v -> CommentFormattingHelper.applyFormat(holder.inlineCommentInputField, CommentFormattingHelper.FormatType.UNDERLINE));
                }
                if (holder.btnInlineFormatStrike != null && holder.inlineCommentInputField != null) {
                    holder.btnInlineFormatStrike.setOnClickListener(v -> CommentFormattingHelper.applyFormat(holder.inlineCommentInputField, CommentFormattingHelper.FormatType.STRIKE));
                }
                if (holder.btnInlineFormatSpoiler != null && holder.inlineCommentInputField != null) {
                    holder.btnInlineFormatSpoiler.setOnClickListener(v -> CommentFormattingHelper.applyFormat(holder.inlineCommentInputField, CommentFormattingHelper.FormatType.SPOILER));
                }
                if (holder.btnInlineFormatQuote != null && holder.inlineCommentInputField != null) {
                    holder.btnInlineFormatQuote.setOnClickListener(v -> CommentFormattingHelper.applyFormat(holder.inlineCommentInputField, CommentFormattingHelper.FormatType.QUOTE));
                }
                if (holder.btnInlineSendComment != null && holder.inlineCommentInputField != null) {
                    holder.btnInlineSendComment.setOnClickListener(v -> {
                        if (commentActionListener != null) {
                            CharSequence text = holder.inlineCommentInputField.getText();
                            commentActionListener.onSendInlineReply(item, text, holder.inlineCommentInputField);
                        }
                    });
                    holder.inlineCommentInputField.setOnEditorActionListener((v, actionId, event) -> {
                        if (actionId == EditorInfo.IME_ACTION_SEND) {
                            if (commentActionListener != null) {
                                CharSequence text = holder.inlineCommentInputField.getText();
                                commentActionListener.onSendInlineReply(item, text, holder.inlineCommentInputField);
                            }
                            return true;
                        }
                        return false;
                    });
                }
            }
        } else if (holder.inlineReplyContainer != null && holder.inlineReplyContainer.getVisibility() != View.GONE) {
            applySendButtonLoadingState(holder.btnInlineSendComment, holder.inlineSendCommentLoadingContainer, false);
            holder.inlineReplyContainer.setVisibility(View.GONE);
        }
    }

    private Integer getUserVoteValue(CommentsResponse.Votes votes) {
        if (votes == null || votes.getUser() == null) return null;
        try {
            if (votes.getUser() instanceof Number) {
                return ((Number) votes.getUser()).intValue();
            } else if (votes.getUser() instanceof Boolean) {
                return ((Boolean) votes.getUser()) ? 1 : 0;
            } else {
                String str = votes.getUser().toString().trim();
                if ("true".equalsIgnoreCase(str)) return 1;
                if ("false".equalsIgnoreCase(str)) return 0;
                return Integer.parseInt(str);
            }
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public int getItemCount() {
        return flat.size() + (isLoadingMore ? 1 : 0);
    }

    public int getCommentDisplayCount() {
        return flat.size();
    }

    public void removeComment(long commentId) {
        flushPendingQueueImmediate();
        allById.remove(commentId);

        for (int i = 0; i < stickyRoots.size(); i++) {
            if (stickyRoots.get(i).getId() == commentId) {
                stickyRoots.remove(i);
                break;
            }
        }

        for (int i = 0; i < roots.size(); i++) {
            if (roots.get(i).getId() == commentId) {
                roots.remove(i);
                break;
            }
        }

        for (Map.Entry<Long, List<CommentsResponse.CommentItem>> entry : childrenByParentId.entrySet()) {
            List<CommentsResponse.CommentItem> list = entry.getValue();
            if (list != null) {
                for (int i = 0; i < list.size(); i++) {
                    if (list.get(i).getId() == commentId) {
                        list.remove(i);
                        break;
                    }
                }
            }
        }

        childrenByParentId.remove(commentId);
        parsedContentCache.remove(commentId);

        rebuildFlatImmediate();
    }

    public static class CommentVH extends RecyclerView.ViewHolder {
        View commentContentColumn;
        View stickyBadgeContainer;
        ImageView avatarView;
        TextView usernameView;
        TextView replyToView;
        TextView commentHtmlView;
        LinearLayout spoilerContainer;
        TextView dateView;
        TextView votesView;
        LinearLayout llReply;
        View threadGuideLine;
        TextView replyActionView;
        TextView reportActionView;
        View moreActionsView;
        View voteUpIcon;
        View voteDownIcon;

        CommentsResponse.CommentItem boundItem;
        String boundAvatarUrl;
        Boolean boundStickyState;
        String boundUsername;
        String boundDateStr;
        String boundReplyTo;
        String boundSimpleTextKey;
        Integer boundVoteScore;
        Integer boundVoteScoreColor;
        Integer boundVoteUpColor;
        Integer boundVoteDownColor;
        int boundLevel = -1;

        ViewStub inlineReplyStub;
        View inlineReplyContainer;
        TextView tvInlineReplyToText;
        ImageButton btnInlineCancelReply;
        TextView btnInlineFormatBold;
        TextView btnInlineFormatItalic;
        TextView btnInlineFormatUnderline;
        TextView btnInlineFormatStrike;
        TextView btnInlineFormatSpoiler;
        TextView btnInlineFormatQuote;
        EditText inlineCommentInputField;
        ImageButton btnInlineSendComment;
        View inlineSendCommentLoadingContainer;

        public CommentVH(@NonNull View itemView) {
            this(itemView, null);
        }

        public CommentVH(@NonNull View itemView, @Nullable CommentsAdapter adapter) {
            super(itemView);
            commentContentColumn = itemView.findViewById(R.id.commentContentColumn);
            stickyBadgeContainer = itemView.findViewById(R.id.stickyBadgeContainer);
            avatarView = itemView.findViewById(R.id.avatarView);
            usernameView = itemView.findViewById(R.id.usernameView);
            replyToView = itemView.findViewById(R.id.replyToView);
            commentHtmlView = itemView.findViewById(R.id.commentHtmlView);
            spoilerContainer = itemView.findViewById(R.id.spoilerContainer);
            dateView = itemView.findViewById(R.id.dateView);
            votesView = itemView.findViewById(R.id.votesView);
            llReply = itemView.findViewById(R.id.llReply);
            threadGuideLine = itemView.findViewById(R.id.threadGuideLine);
            replyActionView = itemView.findViewById(R.id.replyActionView);
            reportActionView = itemView.findViewById(R.id.reportActionView);
            moreActionsView = itemView.findViewById(R.id.moreActionsView);
            voteUpIcon = itemView.findViewById(R.id.voteUpIcon);
            voteDownIcon = itemView.findViewById(R.id.voteDownIcon);

            inlineReplyStub = itemView.findViewById(R.id.inlineReplyStub);
            inlineReplyContainer = itemView.findViewById(R.id.inlineReplyContainer);

            if (adapter != null) {
                final WeakReference<CommentsAdapter> adapterRef = new WeakReference<>(adapter);
                if (replyActionView != null) {
                    replyActionView.setOnClickListener(v -> {
                        CommentsAdapter a = adapterRef.get();
                        CommentsResponse.CommentItem current = boundItem;
                        if (a == null || current == null || a.submittingReplyCommentId != null) {
                            return;
                        }
                        boolean currentlyReplying = (a.activeReplyCommentId != null && a.activeReplyCommentId.equals(current.getId()));
                        if (currentlyReplying) {
                            a.setActiveReplyCommentId(null, false);
                            if (a.commentActionListener != null) {
                                a.commentActionListener.onReplyCancelled(current);
                            }
                        } else {
                            a.setActiveReplyCommentId(current.getId(), true);
                            if (a.commentActionListener != null) {
                                a.commentActionListener.onReplyClicked(current);
                            }
                        }
                    });
                }
                if (voteUpIcon != null) {
                    voteUpIcon.setOnClickListener(v -> {
                        CommentsAdapter a = adapterRef.get();
                        CommentsResponse.CommentItem current = boundItem;
                        if (a != null && current != null && a.commentActionListener != null) {
                            a.commentActionListener.onVoteClicked(current, 1);
                        }
                    });
                }
                if (voteDownIcon != null) {
                    voteDownIcon.setOnClickListener(v -> {
                        CommentsAdapter a = adapterRef.get();
                        CommentsResponse.CommentItem current = boundItem;
                        if (a != null && current != null && a.commentActionListener != null) {
                            a.commentActionListener.onVoteClicked(current, 0);
                        }
                    });
                }
                if (moreActionsView != null) {
                    moreActionsView.setOnClickListener(v -> {
                        CommentsAdapter a = adapterRef.get();
                        CommentsResponse.CommentItem current = boundItem;
                        if (a != null && current != null && a.commentActionListener != null) {
                            a.commentActionListener.onMoreActionsClicked(v, current);
                        }
                    });
                }
            }
        }

        void ensureInlineReplyInflated() {
            if (inlineReplyContainer == null && inlineReplyStub != null) {
                inlineReplyContainer = inlineReplyStub.inflate();
                inlineReplyStub = null;
            }
            if (inlineReplyContainer != null && inlineCommentInputField == null) {
                com.example.animelib.util.TvFocusHelper.applyFocusTree(inlineReplyContainer);
                tvInlineReplyToText = inlineReplyContainer.findViewById(R.id.tvInlineReplyToText);
                btnInlineCancelReply = inlineReplyContainer.findViewById(R.id.btnInlineCancelReply);
                btnInlineFormatBold = inlineReplyContainer.findViewById(R.id.btnInlineFormatBold);
                btnInlineFormatItalic = inlineReplyContainer.findViewById(R.id.btnInlineFormatItalic);
                btnInlineFormatUnderline = inlineReplyContainer.findViewById(R.id.btnInlineFormatUnderline);
                btnInlineFormatStrike = inlineReplyContainer.findViewById(R.id.btnInlineFormatStrike);
                btnInlineFormatSpoiler = inlineReplyContainer.findViewById(R.id.btnInlineFormatSpoiler);
                btnInlineFormatQuote = inlineReplyContainer.findViewById(R.id.btnInlineFormatQuote);
                inlineCommentInputField = inlineReplyContainer.findViewById(R.id.inlineCommentInputField);
                btnInlineSendComment = inlineReplyContainer.findViewById(R.id.btnInlineSendComment);
                inlineSendCommentLoadingContainer = inlineReplyContainer.findViewById(R.id.inlineSendCommentLoadingContainer);
            }
        }
    }

    public static class ShowMoreVH extends RecyclerView.ViewHolder {
        public final View threadGuideLine;
        public final View btnShowMore;
        public final ImageView ivShowMoreIcon;
        public final TextView tvShowMoreText;
        int boundHiddenCount = -1;

        public ShowMoreVH(@NonNull View itemView) {
            this(itemView, null);
        }

        public ShowMoreVH(@NonNull View itemView, @Nullable CommentsAdapter adapter) {
            super(itemView);
            threadGuideLine = itemView.findViewById(R.id.threadGuideLine);
            btnShowMore = itemView.findViewById(R.id.btnShowMore);
            ivShowMoreIcon = itemView.findViewById(R.id.ivShowMoreIcon);
            tvShowMoreText = itemView.findViewById(R.id.tvShowMoreText);

            if (btnShowMore != null && adapter != null) {
                final WeakReference<CommentsAdapter> adapterRef = new WeakReference<>(adapter);
                btnShowMore.setOnClickListener(v -> {
                    CommentsAdapter a = adapterRef.get();
                    if (a == null) return;
                    int pos = getBindingAdapterPosition();
                    if (pos != RecyclerView.NO_POSITION && pos < a.flat.size()) {
                        DisplayItem item = a.flat.get(pos);
                        if (item.type == DisplayItem.TYPE_SHOW_MORE) {
                            a.markParentExpanded(item.parentId);
                            if (ivShowMoreIcon != null) {
                                ivShowMoreIcon.animate()
                                        .rotation(180f)
                                        .setDuration(com.example.animelib.util.DesignTokens.animDuration(
                                                ivShowMoreIcon.getContext(), R.integer.ds_anim_fast))
                                        .withEndAction(() -> a.expandReplies(item.parentId, pos, item.hiddenReplies))
                                        .start();
                            } else {
                                a.expandReplies(item.parentId, pos, item.hiddenReplies);
                            }
                        }
                    }
                });
            }
        }
    }

    public static class LoadingFooterVH extends RecyclerView.ViewHolder {
        public LoadingFooterVH(@NonNull View itemView) {
            super(itemView);
        }
    }
}