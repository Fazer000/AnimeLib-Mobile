package com.example.animelib;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SimpleItemAnimator;

import com.example.animelib.R;
import com.example.animelib.VideoPlayerActivity;
import com.example.animelib.api.ApiClientCore;
import com.example.animelib.api.ApiService;
import com.example.animelib.data.DatabaseManager;
import com.example.animelib.data.entity.DownloadedAnimeEntity;
import com.example.animelib.data.entity.DownloadedEpisodeEntity;
import com.example.animelib.models.AnimeInfoResponse;
import com.example.animelib.services.DownloadService;
import com.example.animelib.ui.views.M3LinearProgressIndicator;
import com.example.animelib.util.CustomToast;
import com.example.animelib.util.ImageLoader;
import com.example.animelib.util.ThemeUtils;
import com.example.animelib.util.TvDeviceUtils;
import com.example.animelib.util.TvFocusHelper;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.Request;
import okhttp3.Response;

public class DownloadsActivity extends AppCompatActivity implements DownloadService.QueueProgressListener {

    private static final String TAG = "DownloadsActivity";

    private final ExecutorService backgroundExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "downloads-ui-worker");
        t.setDaemon(true);
        return t;
    });
    private volatile ApiService apiService;
    private DatabaseManager databaseManager;

    private static final Object PAYLOAD_PROGRESS = new Object();

    // Queue Section Views
    private NestedScrollView downloadsScrollView;
    private LinearLayout containerQueueSection;
    private RecyclerView rvDownloadQueue;
    private LinearLayoutManager queueLayoutManager;
    private QueueAdapter queueAdapter;
    private ItemTouchHelper queueItemTouchHelper;
    private final List<DownloadService.TitleQueueInfo> queueList = new ArrayList<>();
    private final Map<String, Long> queueStableIds = new ConcurrentHashMap<>();
    private long nextQueueStableId = 1L;
    private boolean isDraggingQueue = false;

    // Search Section Views
    private LinearLayout layoutSearchContainer;
    private EditText etSearchDownloads;
    private ImageButton btnClearSearch;
    private String currentSearchQuery = "";

    // Downloaded Section Views
    private LinearLayout containerDownloadedSection;
    private TextView tvDownloadedSectionHeader;
    private RecyclerView rvDownloadedAnime;
    private LinearLayout layoutEmpty;
    private MaterialButton btnBackToApp;

    private AnimeAdapter animeAdapter;
    private final List<DownloadedAnimeEntity> animeList = new ArrayList<>();
    private final List<DisplayRow> displayedRows = new ArrayList<>();
    private final Map<String, Long> animeSizesMap = new ConcurrentHashMap<>();
    private final Map<String, Integer> animeEpisodeCountsMap = new ConcurrentHashMap<>();
    private final java.util.Set<String> expandedFranchiseKeys = new java.util.HashSet<>();
    private final java.util.Set<String> franchiseBackfillAttempted = ConcurrentHashMap.newKeySet();

    private static final String PREFS_DOWNLOADS_UI = "downloads_ui_prefs";
    private static final String KEY_GROUP_BY_FRANCHISE = "group_by_franchise";
    private boolean groupByFranchise = true;

    private String currentSortType = "date"; // "date", "name", "size"
    private PopupWindow activeSortPopupWindow;
    private PopupWindow activeItemOptionsPopupWindow;
    private AlertDialog activeDeleteDialog;

    public static void start(Context context) {
        Intent intent = new Intent(context, DownloadsActivity.class);
        context.startActivity(intent);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        try {
            ThemeUtils.applyThemeToActivity(this, ThemeUtils.getSavedThemePreference(this));
        } catch (Exception ignored) {}
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_downloads);

        if (getWindow() != null) {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
            int headerColor = androidx.core.content.ContextCompat.getColor(this, R.color.ds_bg_header);
            getWindow().setStatusBarColor(headerColor);
            boolean isDark = ThemeUtils.getSavedThemePreference(this) == ThemeUtils.THEME_DARK ||
                    (ThemeUtils.getSavedThemePreference(this) == ThemeUtils.THEME_SYSTEM &&
                            (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES);
            androidx.core.view.WindowInsetsControllerCompat insetsController =
                    androidx.core.view.WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
            if (insetsController != null) {
                insetsController.setAppearanceLightStatusBars(!isDark);
            }
        }

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                androidx.core.app.ActivityCompat.requestPermissions(this,
                        new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 4201);
            }
        }

        databaseManager = DatabaseManager.getInstance(this);
        groupByFranchise = getSharedPreferences(PREFS_DOWNLOADS_UI, MODE_PRIVATE)
                .getBoolean(KEY_GROUP_BY_FRANCHISE, true);

        View btnBack = findViewById(R.id.btnBack);
        if (btnBack != null) {
            btnBack.setOnClickListener(v -> finish());
        }

        // Search controls
        layoutSearchContainer = findViewById(R.id.layoutSearchContainer);
        etSearchDownloads = findViewById(R.id.etSearchDownloads);
        btnClearSearch = findViewById(R.id.btnClearSearch);

        View btnSearch = findViewById(R.id.btnSearchDownloads);
        if (btnSearch != null) {
            btnSearch.setOnClickListener(v -> toggleSearch());
        }

        if (btnClearSearch != null) {
            btnClearSearch.setOnClickListener(v -> {
                if (etSearchDownloads != null && etSearchDownloads.getText().length() > 0) {
                    etSearchDownloads.setText("");
                } else {
                    hideSearch();
                }
            });
        }

        if (etSearchDownloads != null) {
            etSearchDownloads.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    currentSearchQuery = s != null ? s.toString().trim() : "";
                    applyFilterAndSort();
                }
                @Override public void afterTextChanged(Editable s) {}
            });
            if (TvDeviceUtils.isTv(this)) {
                etSearchDownloads.setOnClickListener(v -> {
                    InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.showSoftInput(etSearchDownloads, InputMethodManager.SHOW_IMPLICIT);
                    }
                });
                etSearchDownloads.setOnEditorActionListener((v, actionId, event) -> {
                    if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                        if (imm != null) {
                            imm.hideSoftInputFromWindow(etSearchDownloads.getWindowToken(), 0);
                        }
                        etSearchDownloads.post(() -> {
                            if (rvDownloadedAnime != null
                                    && rvDownloadedAnime.getVisibility() == View.VISIBLE
                                    && rvDownloadedAnime.getChildCount() > 0) {
                                rvDownloadedAnime.requestFocus();
                            } else if (rvDownloadQueue != null
                                    && containerQueueSection != null
                                    && containerQueueSection.getVisibility() == View.VISIBLE
                                    && rvDownloadQueue.getChildCount() > 0) {
                                rvDownloadQueue.requestFocus();
                            } else if (btnBackToApp != null && btnBackToApp.getVisibility() == View.VISIBLE) {
                                btnBackToApp.requestFocus();
                            } else if (btnClearSearch != null && btnClearSearch.getVisibility() == View.VISIBLE) {
                                btnClearSearch.requestFocus();
                            } else if (btnBack != null) {
                                btnBack.requestFocus();
                            }
                        });
                        return true;
                    }
                    return false;
                });
            }
        }

        // Sort controls
        View btnSort = findViewById(R.id.btnSortDownloads);
        if (btnSort != null) {
            btnSort.setOnClickListener(v -> showSortOptionsPopup(btnSort));
        }

        if (TvDeviceUtils.isTv(this)) {
            TvFocusHelper.applyCircleFocus(btnBack);
            TvFocusHelper.applyRectFocus(btnSort);
            TvFocusHelper.applyRectFocus(btnSearch);
            TvFocusHelper.applyCircleFocus(btnClearSearch);
            TvFocusHelper.applyInputContainerFocus(etSearchDownloads, etSearchDownloads);
        }

        // Initialize Queue section views
        downloadsScrollView = findViewById(R.id.downloadsScrollView);
        if (TvDeviceUtils.isTv(this) && downloadsScrollView != null && downloadsScrollView.getChildCount() > 0) {
            View scrollContent = downloadsScrollView.getChildAt(0);
            scrollContent.setFocusable(false);
            scrollContent.setFocusableInTouchMode(false);
        }
        containerQueueSection = findViewById(R.id.containerQueueSection);
        rvDownloadQueue = findViewById(R.id.rvDownloadQueue);
        queueAdapter = new QueueAdapter();
        if (rvDownloadQueue != null) {
            queueLayoutManager = new LinearLayoutManager(this) {
                @Override
                public boolean canScrollVertically() {
                    return false;
                }

                @Override
                public boolean canScrollHorizontally() {
                    return false;
                }
            };
            rvDownloadQueue.setLayoutManager(queueLayoutManager);
            rvDownloadQueue.setAdapter(queueAdapter);
            if (rvDownloadQueue.getItemAnimator() instanceof SimpleItemAnimator) {
                ((SimpleItemAnimator) rvDownloadQueue.getItemAnimator()).setSupportsChangeAnimations(false);
            }
            queueItemTouchHelper = new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(
                    ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
                @Override
                public boolean isLongPressDragEnabled() {
                    return false;
                }

                @Override
                public boolean isItemViewSwipeEnabled() {
                    return false;
                }

                @Override
                public int interpolateOutOfBoundsScroll(@NonNull RecyclerView recyclerView,
                                                        int viewSize,
                                                        int viewSizeOutOfBounds,
                                                        int totalSize,
                                                        long msSinceStartScroll) {
                    return 0;
                }

                @Override
                public boolean onMove(@NonNull RecyclerView recyclerView,
                                      @NonNull RecyclerView.ViewHolder viewHolder,
                                      @NonNull RecyclerView.ViewHolder target) {
                    int fromPos = viewHolder.getBindingAdapterPosition();
                    int toPos = target.getBindingAdapterPosition();
                    if (fromPos == RecyclerView.NO_POSITION || toPos == RecyclerView.NO_POSITION
                            || fromPos == toPos) {
                        return false;
                    }
                    if (fromPos < toPos) {
                        for (int i = fromPos; i < toPos; i++) {
                            Collections.swap(queueList, i, i + 1);
                        }
                    } else {
                        for (int i = fromPos; i > toPos; i--) {
                            Collections.swap(queueList, i, i - 1);
                        }
                    }
                    queueAdapter.notifyItemMoved(fromPos, toPos);
                    return true;
                }

                @Override
                public void onMoved(@NonNull RecyclerView recyclerView,
                                    @NonNull RecyclerView.ViewHolder viewHolder,
                                    int fromPos,
                                    @NonNull RecyclerView.ViewHolder target,
                                    int toPos,
                                    int x,
                                    int y) {
                    // Avoid LinearLayoutManager.prepareForDrop() shifting position 0 off the top
                    if ((fromPos == 0 || toPos == 0) && queueLayoutManager != null) {
                        queueLayoutManager.scrollToPositionWithOffset(0, 0);
                    }
                }

                @Override
                public void onChildDraw(@NonNull android.graphics.Canvas c,
                                        @NonNull RecyclerView recyclerView,
                                        @NonNull RecyclerView.ViewHolder viewHolder,
                                        float dX,
                                        float dY,
                                        int actionState,
                                        boolean isCurrentlyActive) {
                    float clampedDy = dY;
                    if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && recyclerView.getHeight() > 0) {
                        int slack = dpToPx(4);
                        float minDy = (recyclerView.getPaddingTop() - viewHolder.itemView.getTop()) - slack;
                        float maxDy = ((recyclerView.getHeight() - recyclerView.getPaddingBottom())
                                - viewHolder.itemView.getBottom()) + slack;
                        if (minDy <= maxDy) {
                            clampedDy = Math.max(minDy, Math.min(maxDy, dY));
                        }
                    }
                    super.onChildDraw(c, recyclerView, viewHolder, dX, clampedDy, actionState, isCurrentlyActive);
                }

                @Override
                public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
                    // Swipe disabled
                }

                @Override
                public void onSelectedChanged(RecyclerView.ViewHolder viewHolder, int actionState) {
                    super.onSelectedChanged(viewHolder, actionState);
                    if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                        isDraggingQueue = true;
                        setParentDisallowIntercept(true);
                        if (viewHolder != null) {
                            viewHolder.itemView.setTranslationZ(dpToPx(6));
                            viewHolder.itemView.setAlpha(0.96f);
                            if (viewHolder instanceof QueueAdapter.QueueViewHolder) {
                                ((QueueAdapter.QueueViewHolder) viewHolder).cardQueueItem.setCardElevation(dpToPx(6));
                            }
                        }
                    } else if (actionState == ItemTouchHelper.ACTION_STATE_IDLE) {
                        setParentDisallowIntercept(false);
                    }
                }

                @Override
                public void clearView(@NonNull RecyclerView recyclerView,
                                      @NonNull RecyclerView.ViewHolder viewHolder) {
                    super.clearView(recyclerView, viewHolder);
                    viewHolder.itemView.setTranslationZ(0f);
                    viewHolder.itemView.setAlpha(1f);
                    if (viewHolder instanceof QueueAdapter.QueueViewHolder) {
                        ((QueueAdapter.QueueViewHolder) viewHolder).cardQueueItem.setCardElevation(0f);
                    }
                    isDraggingQueue = false;
                    setParentDisallowIntercept(false);
                    if (queueLayoutManager != null) {
                        queueLayoutManager.scrollToPositionWithOffset(0, 0);
                    }
                    List<String> orderedIds = new ArrayList<>();
                    for (DownloadService.TitleQueueInfo info : queueList) {
                        if (info != null && info.animeId != null) {
                            orderedIds.add(info.animeId);
                        }
                    }
                    if (!orderedIds.isEmpty()) {
                        DownloadService.reorderTitles(DownloadsActivity.this, orderedIds);
                    }
                    updateQueueSection();
                }
            });
            queueItemTouchHelper.attachToRecyclerView(rvDownloadQueue);
        }

        // Initialize Downloaded section views
        containerDownloadedSection = findViewById(R.id.containerDownloadedSection);
        tvDownloadedSectionHeader = findViewById(R.id.tvDownloadedSectionHeader);
        rvDownloadedAnime = findViewById(R.id.rvDownloadedAnime);
        layoutEmpty = findViewById(R.id.layoutEmpty);
        btnBackToApp = findViewById(R.id.btnBackToApp);

        if (btnBackToApp != null) {
            btnBackToApp.setOnClickListener(v -> finish());
            TvFocusHelper.applyAccentButtonFocus(btnBackToApp);
        }

        animeAdapter = new AnimeAdapter();
        if (rvDownloadedAnime != null) {
            rvDownloadedAnime.setLayoutManager(new LinearLayoutManager(this));
            rvDownloadedAnime.setAdapter(animeAdapter);
            if (TvDeviceUtils.isTv(this)) {
                rvDownloadedAnime.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
                rvDownloadedAnime.setFocusable(false);
            }
        }

        databaseManager.getAllDownloadedAnimeLiveData().observe(this, list -> {
            synchronized (animeList) {
                animeList.clear();
                if (list != null) animeList.addAll(list);
            }

            // Ensure posters are cached locally & calculate sizes/episodes count
            if (!backgroundExecutor.isShutdown()) {
                backgroundExecutor.execute(() -> {
                    if (list != null) {
                        for (DownloadedAnimeEntity anime : list) {
                            if (isFinishing() || isDestroyed()) return;
                            List<DownloadedEpisodeEntity> episodes = databaseManager.getEpisodesForAnimeSync(anime.getAnimeId());
                            long totalBytes = 0;
                            int epCount = 0;
                            int subsCount = 0;
                            int segmentsCount = 0;
                            if (episodes != null) {
                                epCount = episodes.size();
                                for (DownloadedEpisodeEntity ep : episodes) {
                                    if (ep != null) {
                                        long actualSize = com.example.animelib.util.FileUtils.getEpisodeTotalDiskSize(ep.getLocalFilePath());
                                        totalBytes += actualSize > 0 ? actualSize : ep.getFileSize();
                                        if (com.example.animelib.models.OfflineEpisodeMetadata.hasSubtitles(ep)) {
                                            subsCount++;
                                        }
                                        if (com.example.animelib.models.OfflineEpisodeMetadata.hasTimecodes(ep)) {
                                            segmentsCount++;
                                        }
                                    }
                                }
                            }
                            animeSizesMap.put(anime.getAnimeId(), totalBytes);
                            animeEpisodeCountsMap.put(anime.getAnimeId(), epCount);
                            animeMetaSummaryMap.put(anime.getAnimeId(), buildOfflineCategorySummary(anime, subsCount, segmentsCount));
                        }
                    }
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            applyFilterAndSort();
                        }
                    });
                    if (list != null) {
                        for (DownloadedAnimeEntity anime : list) {
                            if (isFinishing() || isDestroyed()) return;
                            ensureLocalPoster(anime);
                        }
                        for (DownloadedAnimeEntity anime : list) {
                            if (isFinishing() || isDestroyed()) return;
                            ensureFranchiseMetadata(anime);
                        }
                    }
                });
            }
        });
    }

    private void toggleSearch() {
        if (layoutSearchContainer == null) return;
        if (layoutSearchContainer.getVisibility() == View.VISIBLE) {
            hideSearch();
        } else {
            layoutSearchContainer.setVisibility(View.VISIBLE);
            if (etSearchDownloads != null) {
                etSearchDownloads.requestFocus();
                if (!TvDeviceUtils.isTv(this)) {
                    InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.showSoftInput(etSearchDownloads, InputMethodManager.SHOW_IMPLICIT);
                    }
                }
            }
        }
    }

    private void hideSearch() {
        if (layoutSearchContainer != null) {
            layoutSearchContainer.setVisibility(View.GONE);
        }
        if (etSearchDownloads != null) {
            etSearchDownloads.setText("");
        }
        currentSearchQuery = "";
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && getCurrentFocus() != null) {
            imm.hideSoftInputFromWindow(getCurrentFocus().getWindowToken(), 0);
        }
        applyFilterAndSort();
    }

    private void dismissActivePopupsAndDialogs() {
        if (activeSortPopupWindow != null) {
            try {
                if (activeSortPopupWindow.isShowing()) {
                    activeSortPopupWindow.dismiss();
                }
            } catch (Exception ignored) {}
            activeSortPopupWindow = null;
        }
        if (activeItemOptionsPopupWindow != null) {
            try {
                if (activeItemOptionsPopupWindow.isShowing()) {
                    activeItemOptionsPopupWindow.dismiss();
                }
            } catch (Exception ignored) {}
            activeItemOptionsPopupWindow = null;
        }
        if (activeDeleteDialog != null) {
            try {
                if (activeDeleteDialog.isShowing()) {
                    activeDeleteDialog.dismiss();
                }
            } catch (Exception ignored) {}
            activeDeleteDialog = null;
        }
    }

    private void showSortOptionsPopup(View anchorView) {
        if (isFinishing() || isDestroyed() || anchorView == null || !anchorView.isAttachedToWindow()) return;
        if (activeSortPopupWindow != null) {
            try {
                if (activeSortPopupWindow.isShowing()) activeSortPopupWindow.dismiss();
            } catch (Exception ignored) {}
            activeSortPopupWindow = null;
        }
        View popupView = LayoutInflater.from(this).inflate(R.layout.popup_downloads_sort, null);

        PopupWindow popupWindow = new PopupWindow(
                popupView,
                dpToPx(210),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                true
        );
        activeSortPopupWindow = popupWindow;

        popupWindow.setOutsideTouchable(true);
        popupWindow.setFocusable(true);
        popupWindow.setElevation(dpToPx(12));
        popupWindow.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));

        TextView itemDate = popupView.findViewById(R.id.item_sort_date);
        TextView itemName = popupView.findViewById(R.id.item_sort_name);
        TextView itemSize = popupView.findViewById(R.id.item_sort_size);
        View itemGroupFranchises = popupView.findViewById(R.id.item_group_franchises);
        TextView tvGroupFranchisesLabel = popupView.findViewById(R.id.tv_group_franchises_label);
        ImageView ivGroupFranchisesCheck = popupView.findViewById(R.id.iv_group_franchises_check);

        resetSortItemStyle(itemDate);
        resetSortItemStyle(itemName);
        resetSortItemStyle(itemSize);

        if ("name".equals(currentSortType)) {
            setSortItemSelectedStyle(itemName);
        } else if ("size".equals(currentSortType)) {
            setSortItemSelectedStyle(itemSize);
        } else {
            setSortItemSelectedStyle(itemDate);
        }

        if (ivGroupFranchisesCheck != null) {
            ivGroupFranchisesCheck.setVisibility(groupByFranchise ? View.VISIBLE : View.INVISIBLE);
        }
        if (tvGroupFranchisesLabel != null) {
            tvGroupFranchisesLabel.setTextColor(ContextCompat.getColor(
                    this, groupByFranchise ? R.color.ds_text_primary : R.color.ds_text_secondary));
        }

        itemDate.setOnClickListener(v -> {
            currentSortType = "date";
            applyFilterAndSort();
            popupWindow.dismiss();
        });

        itemName.setOnClickListener(v -> {
            currentSortType = "name";
            applyFilterAndSort();
            popupWindow.dismiss();
        });

        itemSize.setOnClickListener(v -> {
            currentSortType = "size";
            applyFilterAndSort();
            popupWindow.dismiss();
        });

        if (itemGroupFranchises != null) {
            itemGroupFranchises.setOnClickListener(v -> {
                groupByFranchise = !groupByFranchise;
                getSharedPreferences(PREFS_DOWNLOADS_UI, MODE_PRIVATE)
                        .edit()
                        .putBoolean(KEY_GROUP_BY_FRANCHISE, groupByFranchise)
                        .apply();
                applyFilterAndSort();
                popupWindow.dismiss();
            });
        }

        TvFocusHelper.applyPopupFocus(popupView, R.id.item_sort_date, R.id.item_sort_name, R.id.item_sort_size);
        popupWindow.showAsDropDown(anchorView, 0, dpToPx(4));
    }

    private void resetSortItemStyle(TextView tv) {
        if (tv != null) {
            tv.setBackgroundResource(R.drawable.bg_popup_item_ripple);
            tv.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.ds_text_secondary));
        }
    }

    private void setSortItemSelectedStyle(TextView tv) {
        if (tv != null) {
            tv.setBackgroundResource(R.drawable.bg_sort_popup_item_selected);
            tv.setTextColor(androidx.core.content.ContextCompat.getColor(this, R.color.ds_text_selected_neutral));
        }
    }

    private int dpToPx(int dp) {
        return (int) (dp * getResources().getDisplayMetrics().density);
    }

    private static final class FranchiseGroup {
        final String franchiseKey;
        final String displayName;
        final List<DownloadedAnimeEntity> items;
        final int totalEpisodes;
        final long totalBytes;
        final long latestSavedAt;
        final String yearSpanText;

        FranchiseGroup(String franchiseKey,
                       String displayName,
                       List<DownloadedAnimeEntity> items,
                       int totalEpisodes,
                       long totalBytes,
                       long latestSavedAt,
                       String yearSpanText) {
            this.franchiseKey = franchiseKey;
            this.displayName = displayName;
            this.items = items;
            this.totalEpisodes = totalEpisodes;
            this.totalBytes = totalBytes;
            this.latestSavedAt = latestSavedAt;
            this.yearSpanText = yearSpanText;
        }
    }

    private static final class TopLevelEntry {
        final DownloadedAnimeEntity singleAnime;
        final FranchiseGroup franchiseGroup;
        final String sortTitle;
        final long sortSavedAt;
        final long sortSize;

        TopLevelEntry(DownloadedAnimeEntity singleAnime, long sizeBytes) {
            this.singleAnime = singleAnime;
            this.franchiseGroup = null;
            this.sortTitle = singleAnime.getTitle() != null ? singleAnime.getTitle() : "";
            this.sortSavedAt = singleAnime.getSavedAt();
            this.sortSize = sizeBytes;
        }

        TopLevelEntry(FranchiseGroup franchiseGroup) {
            this.singleAnime = null;
            this.franchiseGroup = franchiseGroup;
            this.sortTitle = franchiseGroup.displayName != null ? franchiseGroup.displayName : "";
            this.sortSavedAt = franchiseGroup.latestSavedAt;
            this.sortSize = franchiseGroup.totalBytes;
        }
    }

    private static final class DisplayRow {
        static final int TYPE_SINGLE_ANIME = 0;
        static final int TYPE_FRANCHISE_HEADER = 1;
        static final int TYPE_FRANCHISE_CHILD = 2;

        final int viewType;
        final DownloadedAnimeEntity anime;
        final FranchiseGroup franchiseGroup;
        final boolean expanded;
        final int childIndex;
        final boolean isLastChild;

        private DisplayRow(int viewType,
                           DownloadedAnimeEntity anime,
                           FranchiseGroup franchiseGroup,
                           boolean expanded,
                           int childIndex,
                           boolean isLastChild) {
            this.viewType = viewType;
            this.anime = anime;
            this.franchiseGroup = franchiseGroup;
            this.expanded = expanded;
            this.childIndex = childIndex;
            this.isLastChild = isLastChild;
        }

        static DisplayRow single(DownloadedAnimeEntity anime) {
            return new DisplayRow(TYPE_SINGLE_ANIME, anime, null, false, -1, false);
        }

        static DisplayRow franchiseHeader(FranchiseGroup group, boolean expanded) {
            return new DisplayRow(TYPE_FRANCHISE_HEADER, null, group, expanded, -1, false);
        }

        static DisplayRow franchiseChild(FranchiseGroup group, DownloadedAnimeEntity anime, int index, boolean isLast) {
            return new DisplayRow(TYPE_FRANCHISE_CHILD, anime, group, false, index, isLast);
        }
    }

    private static long resolveChronoOrder(DownloadedAnimeEntity anime) {
        if (anime == null) return Long.MAX_VALUE;
        if (anime.getFranchiseOrder() > 0) {
            return anime.getFranchiseOrder();
        }
        String yearStr = anime.getReleaseYear();
        if (yearStr != null && !yearStr.trim().isEmpty()) {
            try {
                int y = Integer.parseInt(yearStr.trim());
                if (y >= 1900 && y <= 2200) {
                    return y * 10000L;
                }
            } catch (Exception ignored) {
            }
        }
        return Long.MAX_VALUE;
    }

    private static int parseYearSafe(String yearStr) {
        if (yearStr == null) return 0;
        try {
            int y = Integer.parseInt(yearStr.trim());
            return (y >= 1900 && y <= 2200) ? y : 0;
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static String formatRussianTitlesCount(int count) {
        int mod100 = Math.abs(count) % 100;
        int mod10 = mod100 % 10;
        String word;
        if (mod100 >= 11 && mod100 <= 19) {
            word = "тайтлов";
        } else if (mod10 == 1) {
            word = "тайтл";
        } else if (mod10 >= 2 && mod10 <= 4) {
            word = "тайтла";
        } else {
            word = "тайтлов";
        }
        return count + " " + word;
    }

    private void applyFilterAndSort() {
        synchronized (animeList) {
            displayedRows.clear();

            List<DownloadedAnimeEntity> filtered = new ArrayList<>();
            if (currentSearchQuery.isEmpty()) {
                for (DownloadedAnimeEntity a : animeList) {
                    if (a != null) filtered.add(a);
                }
            } else {
                String q = currentSearchQuery.toLowerCase(java.util.Locale.ROOT);
                for (DownloadedAnimeEntity a : animeList) {
                    if (a == null) continue;
                    boolean matchesTitle = a.getTitle() != null
                            && a.getTitle().toLowerCase(java.util.Locale.ROOT).contains(q);
                    boolean matchesFranchise = a.getFranchiseName() != null
                            && a.getFranchiseName().toLowerCase(java.util.Locale.ROOT).contains(q);
                    if (matchesTitle || matchesFranchise) {
                        filtered.add(a);
                    }
                }
            }

            List<TopLevelEntry> entries = new ArrayList<>();

            if (groupByFranchise) {
                Map<String, List<DownloadedAnimeEntity>> byFranchise = new java.util.LinkedHashMap<>();
                List<DownloadedAnimeEntity> ungrouped = new ArrayList<>();

                for (DownloadedAnimeEntity anime : filtered) {
                    String fKey = anime.getFranchiseKey();
                    if (fKey != null && !fKey.trim().isEmpty()) {
                        String normalizedKey = fKey.trim();
                        List<DownloadedAnimeEntity> bucket = byFranchise.get(normalizedKey);
                        if (bucket == null) {
                            bucket = new ArrayList<>();
                            byFranchise.put(normalizedKey, bucket);
                        }
                        bucket.add(anime);
                    } else {
                        ungrouped.add(anime);
                    }
                }

                for (Map.Entry<String, List<DownloadedAnimeEntity>> mapEntry : byFranchise.entrySet()) {
                    List<DownloadedAnimeEntity> groupItems = mapEntry.getValue();
                    if (groupItems.size() < 2) {
                        ungrouped.addAll(groupItems);
                        continue;
                    }

                    // Внутри франшизы сортируем строго в хронологическом порядке Shikimori
                    Collections.sort(groupItems, (a1, a2) -> {
                        int c = Long.compare(resolveChronoOrder(a1), resolveChronoOrder(a2));
                        if (c != 0) return c;
                        String t1 = a1.getTitle() != null ? a1.getTitle() : "";
                        String t2 = a2.getTitle() != null ? a2.getTitle() : "";
                        return t1.compareToIgnoreCase(t2);
                    });

                    int totalEpisodes = 0;
                    long totalBytes = 0L;
                    long latestSavedAt = 0L;
                    int minYear = Integer.MAX_VALUE;
                    int maxYear = 0;
                    String resolvedName = null;

                    for (DownloadedAnimeEntity item : groupItems) {
                        totalEpisodes += animeEpisodeCountsMap.getOrDefault(item.getAnimeId(), 0);
                        totalBytes += animeSizesMap.getOrDefault(item.getAnimeId(), 0L);
                        if (item.getSavedAt() > latestSavedAt) {
                            latestSavedAt = item.getSavedAt();
                        }
                        int y = parseYearSafe(item.getReleaseYear());
                        if (y > 0) {
                            if (y < minYear) minYear = y;
                            if (y > maxYear) maxYear = y;
                        }
                        if ((resolvedName == null || resolvedName.isEmpty())
                                && item.getFranchiseName() != null
                                && !item.getFranchiseName().trim().isEmpty()) {
                            resolvedName = item.getFranchiseName().trim();
                        }
                    }

                    if (resolvedName == null || resolvedName.isEmpty()) {
                        DownloadedAnimeEntity first = groupItems.get(0);
                        resolvedName = first.getTitle() != null ? first.getTitle() : "Франшиза";
                    }

                    String yearSpanText = "";
                    if (minYear != Integer.MAX_VALUE && maxYear > 0) {
                        yearSpanText = (minYear == maxYear) ? String.valueOf(minYear) : (minYear + "–" + maxYear);
                    }

                    FranchiseGroup group = new FranchiseGroup(
                            mapEntry.getKey(),
                            resolvedName,
                            groupItems,
                            totalEpisodes,
                            totalBytes,
                            latestSavedAt,
                            yearSpanText
                    );
                    entries.add(new TopLevelEntry(group));
                }

                for (DownloadedAnimeEntity single : ungrouped) {
                    long sizeBytes = animeSizesMap.getOrDefault(single.getAnimeId(), 0L);
                    entries.add(new TopLevelEntry(single, sizeBytes));
                }
            } else {
                for (DownloadedAnimeEntity single : filtered) {
                    long sizeBytes = animeSizesMap.getOrDefault(single.getAnimeId(), 0L);
                    entries.add(new TopLevelEntry(single, sizeBytes));
                }
            }

            // Единая сортировка верхнего уровня (одиночные тайтлы + группы франшиз)
            if ("name".equals(currentSortType)) {
                Collections.sort(entries, (e1, e2) -> e1.sortTitle.compareToIgnoreCase(e2.sortTitle));
            } else if ("size".equals(currentSortType)) {
                Collections.sort(entries, (e1, e2) -> Long.compare(e2.sortSize, e1.sortSize));
            } else {
                Collections.sort(entries, (e1, e2) -> Long.compare(e2.sortSavedAt, e1.sortSavedAt));
            }

            boolean forceExpandForSearch = !currentSearchQuery.isEmpty();
            for (TopLevelEntry entry : entries) {
                if (entry.franchiseGroup != null) {
                    FranchiseGroup group = entry.franchiseGroup;
                    boolean expanded = forceExpandForSearch || expandedFranchiseKeys.contains(group.franchiseKey);
                    displayedRows.add(DisplayRow.franchiseHeader(group, expanded));
                    if (expanded) {
                        int count = group.items.size();
                        for (int i = 0; i < count; i++) {
                            displayedRows.add(DisplayRow.franchiseChild(group, group.items.get(i), i, i == count - 1));
                        }
                    }
                } else if (entry.singleAnime != null) {
                    displayedRows.add(DisplayRow.single(entry.singleAnime));
                }
            }
        }

        if (animeAdapter != null) {
            animeAdapter.notifyDataSetChanged();
        }

        updateQueueSection();
        updateEmptyState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        try {
            int currentTheme = ThemeUtils.getSavedThemePreference(this);
            ThemeUtils.applyThemeToActivity(this, currentTheme);
            if (getWindow() != null) {
                boolean isDark = currentTheme == ThemeUtils.THEME_DARK ||
                        (currentTheme == ThemeUtils.THEME_SYSTEM &&
                                (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES);
                androidx.core.view.WindowInsetsControllerCompat insetsController =
                        androidx.core.view.WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
                if (insetsController != null) {
                    insetsController.setAppearanceLightStatusBars(!isDark);
                }
            }
        } catch (Exception ignored) {}
        DownloadService.addQueueProgressListener(this);
        updateQueueSection();
    }

    @Override
    protected void onPause() {
        super.onPause();
        DownloadService.removeQueueProgressListener(this);
    }

    private volatile boolean isDestroyedFlag = false;

    @Override
    protected void onDestroy() {
        isDestroyedFlag = true;
        dismissActivePopupsAndDialogs();
        backgroundExecutor.shutdownNow();
        synchronized (this) {
            if (apiService != null) {
                apiService.shutdown();
                apiService = null;
            }
        }
        super.onDestroy();
    }

    @androidx.annotation.Nullable
    private ApiService getOrCreateApiService() {
        if (isDestroyedFlag || isDestroyed()) {
            return null;
        }
        ApiService local = apiService;
        if (local == null) {
            synchronized (this) {
                if (isDestroyedFlag || isDestroyed()) {
                    return null;
                }
                local = apiService;
                if (local == null) {
                    local = new ApiService(getApplicationContext());
                    apiService = local;
                }
            }
        }
        return local;
    }

    @Override
    public void onQueueUpdated() {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) {
                updateQueueSection();
            }
        });
    }

    private void updateEmptyState() {
        boolean hasDownloaded;
        synchronized (animeList) {
            hasDownloaded = !displayedRows.isEmpty();
        }
        boolean hasQueue = !queueList.isEmpty();

        if (containerDownloadedSection != null) {
            containerDownloadedSection.setVisibility(hasDownloaded ? View.VISIBLE : View.GONE);
        }
        if (layoutEmpty != null) {
            layoutEmpty.setVisibility(!hasDownloaded && !hasQueue ? View.VISIBLE : View.GONE);
        }
    }

    private void setParentDisallowIntercept(boolean disallow) {
        if (downloadsScrollView != null) {
            downloadsScrollView.requestDisallowInterceptTouchEvent(disallow);
        } else if (rvDownloadQueue != null && rvDownloadQueue.getParent() != null) {
            rvDownloadQueue.getParent().requestDisallowInterceptTouchEvent(disallow);
        }
    }

    private void updateQueueSection() {
        if (isDraggingQueue) {
            return;
        }

        List<DownloadService.TitleQueueInfo> infos = DownloadService.getTitleQueueInfos();
        List<DownloadService.TitleQueueInfo> newItems = infos != null ? infos : Collections.emptyList();

        boolean sameStructure = newItems.size() == queueList.size();
        if (sameStructure) {
            for (int i = 0; i < newItems.size(); i++) {
                DownloadService.TitleQueueInfo oldItem = queueList.get(i);
                DownloadService.TitleQueueInfo newItem = newItems.get(i);
                String oldId = oldItem != null ? oldItem.animeId : null;
                String newId = newItem != null ? newItem.animeId : null;
                if (oldId == null || !oldId.equals(newId)) {
                    sameStructure = false;
                    break;
                }
            }
        }

        queueList.clear();
        queueList.addAll(newItems);

        boolean hasQueue = !queueList.isEmpty();

        if (tvDownloadedSectionHeader != null) {
            tvDownloadedSectionHeader.setVisibility(hasQueue ? View.VISIBLE : View.GONE);
        }

        if (containerQueueSection != null) {
            containerQueueSection.setVisibility(hasQueue ? View.VISIBLE : View.GONE);
        }

        if (queueAdapter != null) {
            if (sameStructure && hasQueue) {
                queueAdapter.notifyItemRangeChanged(0, queueList.size(), PAYLOAD_PROGRESS);
            } else {
                queueAdapter.notifyDataSetChanged();
                if (hasQueue && queueLayoutManager != null) {
                    queueLayoutManager.scrollToPositionWithOffset(0, 0);
                }
            }
        }

        updateEmptyState();
    }

    private class QueueAdapter extends RecyclerView.Adapter<QueueAdapter.QueueViewHolder> {

        QueueAdapter() {
            setHasStableIds(true);
        }

        @Override
        public long getItemId(int position) {
            if (position < 0 || position >= queueList.size()) return RecyclerView.NO_ID;
            DownloadService.TitleQueueInfo info = queueList.get(position);
            if (info == null || info.animeId == null) return RecyclerView.NO_ID;
            Long stableId = queueStableIds.get(info.animeId);
            if (stableId == null) {
                stableId = nextQueueStableId++;
                queueStableIds.put(info.animeId, stableId);
            }
            return stableId;
        }

        @NonNull
        @Override
        public QueueViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_download_queue, parent, false);
            QueueViewHolder holder = new QueueViewHolder(view);
            if (TvDeviceUtils.isTv(parent.getContext())) {
                TvFocusHelper.applyRectFocus(holder.btnQueuePause);
                TvFocusHelper.applyRectFocus(holder.btnQueueCancel);
                if (holder.ivQueueDragHandle != null) {
                    holder.ivQueueDragHandle.setFocusable(false);
                    holder.ivQueueDragHandle.setFocusableInTouchMode(false);
                }
            }
            return holder;
        }

        @Override
        public void onBindViewHolder(@NonNull QueueViewHolder holder, int position, @NonNull List<Object> payloads) {
            if (!payloads.isEmpty() && payloads.contains(PAYLOAD_PROGRESS)) {
                if (position < 0 || position >= queueList.size()) return;
                DownloadService.TitleQueueInfo info = queueList.get(position);
                if (info == null) return;
                bindDynamicState(holder, info, true);
                return;
            }
            onBindViewHolder(holder, position);
        }

        @SuppressLint("ClickableViewAccessibility")
        @Override
        public void onBindViewHolder(@NonNull QueueViewHolder holder, int position) {
            if (position < 0 || position >= queueList.size()) return;
            DownloadService.TitleQueueInfo info = queueList.get(position);
            if (info == null) return;

            boolean animateProgress = info.animeId != null && info.animeId.equals(holder.lastBoundAnimeId);
            holder.lastBoundAnimeId = info.animeId;

            holder.tvQueueAnimeTitle.setText(info.animeTitle != null ? info.animeTitle : "Загрузка");

            if (info.posterUrl != null && !info.posterUrl.trim().isEmpty()) {
                ImageLoader.getInstance().loadInto(holder.ivQueuePoster, info.posterUrl, R.drawable.skeleton_placeholder);
            } else {
                holder.ivQueuePoster.setImageResource(R.drawable.skeleton_placeholder);
            }

            bindDynamicState(holder, info, animateProgress);

            holder.btnQueueCancel.setOnClickListener(v -> {
                DownloadService.cancelTitle(DownloadsActivity.this, info.animeId);
                CustomToast.showInfo(DownloadsActivity.this, "Загрузка отменена");
                updateQueueSection();
            });

            holder.ivQueueDragHandle.setOnTouchListener((v, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    if (queueList.size() > 1 && queueItemTouchHelper != null) {
                        setParentDisallowIntercept(true);
                        queueItemTouchHelper.startDrag(holder);
                        return true;
                    }
                }
                return false;
            });
        }

        private void bindDynamicState(@NonNull QueueViewHolder holder,
                                      @NonNull DownloadService.TitleQueueInfo info,
                                      boolean animateProgress) {
            holder.tvQueueProgressText.setText(info.overallPercent + "%  " + info.completedCount + " из " + info.totalCount);
            holder.tvQueueBadgeProgress.setText(info.completedCount + " / " + info.totalCount);

            int primaryPurple = ContextCompat.getColor(DownloadsActivity.this, R.color.ds_accent);
            int purpleTrack = ContextCompat.getColor(DownloadsActivity.this, R.color.ds_accent_alpha_25);
            int secondaryText = ContextCompat.getColor(DownloadsActivity.this, R.color.ds_text_secondary);
            int mutedTrack = ColorUtils.setAlphaComponent(secondaryText, 64);
            int accentText = ContextCompat.getColor(DownloadsActivity.this, R.color.ds_text_secondary);
            int unselectedStroke = ContextCompat.getColor(DownloadsActivity.this, R.color.ds_border_default);

            if (info.isFirstInQueue) {
                if (info.isDownloading) {
                    holder.tvQueueStatus.setText("Загрузка");
                    holder.tvQueueStatus.setTextColor(primaryPurple);
                    holder.cardQueueItem.setStrokeColor(primaryPurple);
                    holder.cardQueueItem.setStrokeWidth(dpToPx(1));
                    holder.pbQueueProgress.setIndicatorColor(primaryPurple);
                    holder.pbQueueProgress.setTrackColor(purpleTrack);
                    holder.pbQueueProgress.setStopDotColor(primaryPurple);
                } else {
                    holder.tvQueueStatus.setText("Пауза");
                    holder.tvQueueStatus.setTextColor(accentText);
                    holder.cardQueueItem.setStrokeColor(unselectedStroke);
                    holder.cardQueueItem.setStrokeWidth(Math.max(1, dpToPx(1) / 2));
                    holder.pbQueueProgress.setIndicatorColor(secondaryText);
                    holder.pbQueueProgress.setTrackColor(mutedTrack);
                    holder.pbQueueProgress.setStopDotColor(secondaryText);
                }

                holder.btnQueuePause.setVisibility(View.VISIBLE);
                holder.tvQueuePauseText.setText(info.isDownloading ? "Пауза" : "Продолжить");
                holder.ivQueuePauseIcon.setImageResource(info.isDownloading ? R.drawable.ic_pause : R.drawable.ic_play);
                holder.btnQueuePause.setContentDescription(info.isDownloading ? "Поставить загрузку на паузу" : "Продолжить загрузку");
                holder.btnQueuePause.setOnClickListener(v -> {
                    if (DownloadService.isRunning()) {
                        DownloadService.pause(DownloadsActivity.this);
                        CustomToast.showInfo(DownloadsActivity.this, "Пауза (прогресс сохранён)");
                    } else if (DownloadService.hasPendingQueue()) {
                        DownloadService.resume(DownloadsActivity.this);
                        CustomToast.showInfo(DownloadsActivity.this, "Возобновление загрузки...");
                    }
                    updateQueueSection();
                });
            } else {
                holder.tvQueueStatus.setText("В ожидании");
                holder.tvQueueStatus.setTextColor(accentText);
                holder.cardQueueItem.setStrokeColor(unselectedStroke);
                holder.cardQueueItem.setStrokeWidth(Math.max(1, dpToPx(1) / 2));
                holder.pbQueueProgress.setIndicatorColor(secondaryText);
                holder.pbQueueProgress.setTrackColor(mutedTrack);
                holder.pbQueueProgress.setStopDotColor(secondaryText);
                holder.btnQueuePause.setVisibility(View.GONE);
                holder.btnQueuePause.setOnClickListener(null);
            }

            holder.pbQueueProgress.setProgress(info.overallPercent, animateProgress);
            holder.ivQueueDragHandle.setAlpha(queueList.size() > 1 ? 1.0f : 0.45f);
        }

        @Override
        public int getItemCount() {
            return queueList.size();
        }

        class QueueViewHolder extends RecyclerView.ViewHolder {
            final MaterialCardView cardQueueItem;
            final ImageView ivQueuePoster;
            final TextView tvQueueAnimeTitle;
            final TextView tvQueueStatus;
            final TextView tvQueueProgressText;
            final M3LinearProgressIndicator pbQueueProgress;
            final ImageButton ivQueueDragHandle;
            final TextView tvQueueBadgeProgress;
            final View btnQueuePause;
            final ImageView ivQueuePauseIcon;
            final TextView tvQueuePauseText;
            final View btnQueueCancel;
            String lastBoundAnimeId;

            QueueViewHolder(@NonNull View itemView) {
                super(itemView);
                cardQueueItem = itemView.findViewById(R.id.cardQueueItem);
                ivQueuePoster = itemView.findViewById(R.id.ivQueuePoster);
                tvQueueAnimeTitle = itemView.findViewById(R.id.tvQueueAnimeTitle);
                tvQueueStatus = itemView.findViewById(R.id.tvQueueStatus);
                tvQueueProgressText = itemView.findViewById(R.id.tvQueueProgressText);
                pbQueueProgress = itemView.findViewById(R.id.pbQueueProgress);
                ivQueueDragHandle = itemView.findViewById(R.id.ivQueueDragHandle);
                tvQueueBadgeProgress = itemView.findViewById(R.id.tvQueueBadgeProgress);
                btnQueuePause = itemView.findViewById(R.id.btnQueuePause);
                ivQueuePauseIcon = itemView.findViewById(R.id.ivQueuePauseIcon);
                tvQueuePauseText = itemView.findViewById(R.id.tvQueuePauseText);
                btnQueueCancel = itemView.findViewById(R.id.btnQueueCancel);
            }
        }
    }

    private void ensureLocalPoster(DownloadedAnimeEntity anime) {
        if (anime == null || isFinishing() || isDestroyed()) return;
        String animeId = anime.getAnimeId();
        if (animeId == null || animeId.isEmpty()) return;

        File internalDir = new File(getFilesDir(), "cached_posters");
        if (!internalDir.exists()) internalDir.mkdirs();
        File internalPosterFile = new File(internalDir, animeId + ".jpg");

        File externalDir = getExternalFilesDir("cached_posters");
        if (externalDir != null && !externalDir.exists()) externalDir.mkdirs();
        File externalPosterFile = externalDir != null ? new File(externalDir, animeId + ".jpg") : null;

        String existingPoster = anime.getPosterUrl();
        if (com.example.animelib.util.LatestViewsManager.isValidRemoteCoverUrl(existingPoster)) {
            com.example.animelib.util.LatestViewsManager.cacheMediaFromPosterUrl(
                    this, animeId, anime.getTitle(), existingPoster
            );
        }

        if (internalPosterFile.exists() && internalPosterFile.length() > 0) {
            String path = internalPosterFile.getAbsolutePath();
            if (!path.equals(anime.getPosterUrl())) {
                anime.setPosterUrl(path);
                databaseManager.saveDownloadedAnime(anime);
            }
            if (com.example.animelib.managers.OfflineSyncManager.isNetworkAvailable(DownloadsActivity.this)
                    && !com.example.animelib.util.LatestViewsManager.hasCachedRemoteCover(this, animeId)) {
                try {
                    ApiService api = getOrCreateApiService();
                    if (api != null) {
                        api.fetchAnimeInfoSync(animeId);
                    }
                } catch (Exception ignored) {}
            }
            return;
        }

        if (externalPosterFile != null && externalPosterFile.exists() && externalPosterFile.length() > 0) {
            String path = externalPosterFile.getAbsolutePath();
            if (!path.equals(anime.getPosterUrl())) {
                anime.setPosterUrl(path);
                databaseManager.saveDownloadedAnime(anime);
            }
            if (com.example.animelib.managers.OfflineSyncManager.isNetworkAvailable(DownloadsActivity.this)
                    && !com.example.animelib.util.LatestViewsManager.hasCachedRemoteCover(this, animeId)) {
                try {
                    ApiService api = getOrCreateApiService();
                    if (api != null) {
                        api.fetchAnimeInfoSync(animeId);
                    }
                } catch (Exception ignored) {}
            }
            return;
        }

        if (!com.example.animelib.managers.OfflineSyncManager.isNetworkAvailable(DownloadsActivity.this)) {
            return;
        }

        String posterUrl = anime.getPosterUrl();
        boolean needsTitle = anime.getTitle() == null || anime.getTitle().equals("Аниме") ||
                anime.getTitle().equals("Загрузка") || anime.getTitle().startsWith("Аниме #");

        try {
            if (isFinishing() || isDestroyed()) return;
            String url = posterUrl;
            if (needsTitle || url == null || url.trim().isEmpty() || !url.startsWith("http")) {
                ApiService api = getOrCreateApiService();
                if (api == null) return;
                ApiService.AnimeInfoSyncResult syncRes = api.fetchAnimeInfoSync(anime.getAnimeId());
                if (syncRes != null && syncRes.success && syncRes.response != null && syncRes.response.getData() != null) {
                    AnimeInfoResponse.Data data = syncRes.response.getData();
                    String fetchedCover = data.getCover() != null ? data.getCover().getDefaultUrl() : null;
                    String fetchedTitle = null;
                    if (data.getRus_name() != null && !data.getRus_name().trim().isEmpty()) {
                        fetchedTitle = data.getRus_name().trim();
                    } else if (data.getName() != null && !data.getName().trim().isEmpty()) {
                        fetchedTitle = data.getName().trim();
                    }
                    if (fetchedCover != null && !fetchedCover.trim().isEmpty()) {
                        url = fetchedCover;
                    }
                    if (fetchedTitle != null && !fetchedTitle.trim().isEmpty()) {
                        anime.setTitle(fetchedTitle);
                        databaseManager.saveDownloadedAnime(anime);
                        runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed() && animeAdapter != null) {
                                animeAdapter.notifyDataSetChanged();
                            }
                        });
                    }
                }
            }

            if (url != null && !url.trim().isEmpty()) {
                url = ImageLoader.normalizeImageUrl(url);
                if (url != null) {
                    String referer = ImageLoader.resolveDefaultReferer(this, url);
                    Request.Builder reqBuilder = new Request.Builder()
                            .url(url)
                            .header("User-Agent", ImageLoader.IMAGE_USER_AGENT)
                            .header("Accept", ImageLoader.IMAGE_ACCEPT_HEADER);
                    if (referer != null && !referer.isEmpty()) {
                        reqBuilder.header("Referer", referer);
                    }
                    Request request = reqBuilder.build();
                    try (Response response = ApiClientCore.getSharedHttpClient().newCall(request).execute()) {
                    if (response.isSuccessful() && response.body() != null) {
                        byte[] bytes = response.body().bytes();
                        if (bytes != null && bytes.length > 0) {
                            try (FileOutputStream fos = new FileOutputStream(internalPosterFile)) {
                                fos.write(bytes);
                                fos.flush();
                            }
                            anime.setPosterUrl(internalPosterFile.getAbsolutePath());
                            databaseManager.saveDownloadedAnime(anime);
                            runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed() && animeAdapter != null) {
                                    animeAdapter.notifyDataSetChanged();
                                }
                            });
                        }
                    }
                }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to cache poster offline: " + e.getMessage());
        }
    }

    /**
     * Фоновое дозаполнение данных о франшизе с Shikimori для ранее скачанных тайтлов.
     */
    private void ensureFranchiseMetadata(DownloadedAnimeEntity anime) {
        if (anime == null || isFinishing() || isDestroyed()) return;
        String animeId = anime.getAnimeId();
        if (animeId == null || animeId.isEmpty()) return;
        if (anime.getFranchiseKey() != null) return; // Уже определена (франшиза или подтверждённо одиночный "")
        if (!franchiseBackfillAttempted.add(animeId)) return;
        if (!com.example.animelib.managers.OfflineSyncManager.isNetworkAvailable(DownloadsActivity.this)) {
            franchiseBackfillAttempted.remove(animeId);
            return;
        }

        try {
            ApiService api = getOrCreateApiService();
            if (api == null) return;
            long shikimoriId = anime.getShikimoriId();
            if (shikimoriId <= 0) {
                ApiService.AnimeInfoSyncResult syncRes = api.fetchAnimeInfoSync(animeId);
                if (syncRes != null && syncRes.success && syncRes.response != null && syncRes.response.getData() != null) {
                    AnimeInfoResponse.Data data = syncRes.response.getData();
                    shikimoriId = ApiService.extractShikimoriId(data.getShikimori_href());
                    if (shikimoriId <= 0) {
                        // У тайтла на AnimeLib нет привязки к Shikimori — помечаем проверенным
                        anime.setFranchiseKey("");
                        databaseManager.saveDownloadedAnime(anime);
                        return;
                    }
                    anime.setShikimoriId(shikimoriId);
                } else {
                    franchiseBackfillAttempted.remove(animeId);
                    return;
                }
            }

            if (isFinishing() || isDestroyed()) return;
            com.example.animelib.api.ShikimoriApi.FranchiseMeta fm =
                    api.fetchFranchiseMetadataSync(shikimoriId);
            if (fm != null) {
                anime.setShikimoriId(shikimoriId);
                anime.setFranchiseKey(fm.franchiseKey);
                if (fm.franchiseName != null && !fm.franchiseName.trim().isEmpty()) {
                    anime.setFranchiseName(fm.franchiseName.trim());
                }
                if (fm.franchiseOrder > 0) {
                    anime.setFranchiseOrder(fm.franchiseOrder);
                }
                databaseManager.saveDownloadedAnime(anime);
            } else {
                // Shikimori временно недоступен — разрешим повторную попытку при следующем заходе
                franchiseBackfillAttempted.remove(animeId);
            }

            // Небольшая пауза между запросами к Shikimori, чтобы не упираться в rate limit
            try {
                Thread.sleep(280L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to backfill Shikimori franchise for " + animeId + ": " + e.getMessage());
            franchiseBackfillAttempted.remove(animeId);
        }
    }

    private String resolveLocalPosterPath(DownloadedAnimeEntity anime) {
        if (anime == null) return null;
        String posterPath = anime.getPosterUrl();
        if (posterPath == null || posterPath.isEmpty() || (!posterPath.startsWith("/") && !new File(posterPath).exists())) {
            File internalFile = new File(new File(getFilesDir(), "cached_posters"), anime.getAnimeId() + ".jpg");
            if (internalFile.exists() && internalFile.length() > 0) {
                posterPath = internalFile.getAbsolutePath();
            } else {
                File externalDir = getExternalFilesDir("cached_posters");
                if (externalDir != null) {
                    File externalFile = new File(externalDir, anime.getAnimeId() + ".jpg");
                    if (externalFile.exists() && externalFile.length() > 0) {
                        posterPath = externalFile.getAbsolutePath();
                    }
                }
            }
        }
        return posterPath;
    }

    private void loadPosterInto(ImageView target, DownloadedAnimeEntity anime) {
        if (target == null) return;
        String posterPath = resolveLocalPosterPath(anime);
        if (posterPath != null && !posterPath.isEmpty()) {
            ImageLoader.getInstance().loadInto(target, posterPath, R.drawable.skeleton_placeholder);
        } else {
            target.setImageResource(R.drawable.skeleton_placeholder);
        }
    }

    private static String formatFileSize(long bytes) {
        if (bytes <= 0) return "0 MB";
        double mb = bytes / (1024.0 * 1024.0);
        if (mb >= 1024.0) {
            return String.format("%.2f GB", mb / 1024.0);
        } else {
            return String.format("%.1f MB", mb);
        }
    }

    private final java.util.Map<String, String> animeMetaSummaryMap = new java.util.concurrent.ConcurrentHashMap<>();

    private String buildOfflineCategorySummary(DownloadedAnimeEntity anime, int subsCount, int segmentsCount) {
        java.util.List<String> parts = new java.util.ArrayList<>();
        if (anime != null && anime.getAnimeType() != null && !anime.getAnimeType().trim().isEmpty()) {
            parts.add(anime.getAnimeType().trim());
        } else {
            parts.add("Аниме");
        }
        if (anime != null && anime.getReleaseYear() != null && !anime.getReleaseYear().trim().isEmpty()) {
            parts.add(anime.getReleaseYear().trim());
        }
        if (subsCount > 0) {
            parts.add("Субтитры");
        }
        if (segmentsCount > 0) {
            parts.add("Сегменты");
        }
        return String.join(" • ", parts);
    }

    private String getEpisodeBadgeText(int count) {
        return com.example.animelib.models.OfflineEpisodeMetadata.formatRussianEpisodesCount(count);
    }

    private void toggleFranchiseExpanded(String franchiseKey) {
        if (franchiseKey == null || franchiseKey.isEmpty()) return;
        if (!currentSearchQuery.isEmpty()) {
            // При активном поиске группы раскрыты автоматически
            return;
        }
        if (expandedFranchiseKeys.contains(franchiseKey)) {
            expandedFranchiseKeys.remove(franchiseKey);
        } else {
            expandedFranchiseKeys.add(franchiseKey);
        }
        applyFilterAndSort();
    }

    private class AnimeAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        @Override
        public int getItemViewType(int position) {
            synchronized (animeList) {
                if (position < 0 || position >= displayedRows.size()) return DisplayRow.TYPE_SINGLE_ANIME;
                return displayedRows.get(position).viewType;
            }
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            if (viewType == DisplayRow.TYPE_FRANCHISE_HEADER) {
                View view = inflater.inflate(R.layout.item_downloaded_franchise_group, parent, false);
                FranchiseHeaderViewHolder holder = new FranchiseHeaderViewHolder(view);
                if (TvDeviceUtils.isTv(parent.getContext())) {
                    TvFocusHelper.applyCardFocus(holder.layoutFranchiseHeader, 1.02f);
                    TvFocusHelper.applyCircleFocus(holder.btnFranchiseOptions);
                }
                return holder;
            } else if (viewType == DisplayRow.TYPE_FRANCHISE_CHILD) {
                View view = inflater.inflate(R.layout.item_downloaded_franchise_child, parent, false);
                FranchiseChildViewHolder holder = new FranchiseChildViewHolder(view);
                if (TvDeviceUtils.isTv(parent.getContext())) {
                    TvFocusHelper.applyCardFocus(holder.layoutChildRow, 1.02f);
                    TvFocusHelper.applyCircleFocus(holder.btnAnimeOptions);
                }
                return holder;
            } else {
                View view = inflater.inflate(R.layout.item_downloaded_anime, parent, false);
                SingleAnimeViewHolder holder = new SingleAnimeViewHolder(view);
                if (TvDeviceUtils.isTv(parent.getContext())) {
                    TvFocusHelper.applyCardFocus(holder.layoutHeader, 1.02f);
                    TvFocusHelper.applyCircleFocus(holder.btnAnimeOptions);
                }
                return holder;
            }
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder rawHolder, int position) {
            DisplayRow row;
            synchronized (animeList) {
                if (position < 0 || position >= displayedRows.size()) return;
                row = displayedRows.get(position);
            }
            if (row == null) return;

            if (rawHolder instanceof FranchiseHeaderViewHolder && row.franchiseGroup != null) {
                bindFranchiseHeader((FranchiseHeaderViewHolder) rawHolder, row);
            } else if (rawHolder instanceof FranchiseChildViewHolder && row.anime != null) {
                bindFranchiseChild((FranchiseChildViewHolder) rawHolder, row);
            } else if (rawHolder instanceof SingleAnimeViewHolder && row.anime != null) {
                bindSingleAnime((SingleAnimeViewHolder) rawHolder, row.anime);
            }
        }

        private void bindSingleAnime(@NonNull SingleAnimeViewHolder holder, @NonNull DownloadedAnimeEntity anime) {
            holder.tvAnimeTitle.setText(anime.getTitle() != null ? anime.getTitle() : "Аниме");
            if (holder.tvAnimeCategory != null) {
                String summary = animeMetaSummaryMap.get(anime.getAnimeId());
                holder.tvAnimeCategory.setText(summary != null && !summary.isEmpty() ? summary : "Аниме");
            }

            loadPosterInto(holder.ivPoster, anime);

            long totalBytes = animeSizesMap.getOrDefault(anime.getAnimeId(), 0L);
            int epCount = animeEpisodeCountsMap.getOrDefault(anime.getAnimeId(), 0);

            holder.tvEpisodeBadge.setText(getEpisodeBadgeText(epCount));
            if (holder.tvSizeBadge != null) {
                holder.tvSizeBadge.setText(formatFileSize(totalBytes));
                holder.tvSizeBadge.setVisibility(View.VISIBLE);
            }

            holder.layoutHeader.setOnClickListener(v -> playFirstEpisode(anime));

            if (holder.btnAnimeOptions != null) {
                holder.btnAnimeOptions.setOnClickListener(v -> showAnimeOptionsMenu(holder.btnAnimeOptions, anime));
            }
        }

        private void bindFranchiseHeader(@NonNull FranchiseHeaderViewHolder holder, @NonNull DisplayRow row) {
            FranchiseGroup group = row.franchiseGroup;
            holder.tvFranchiseTitle.setText(group.displayName);
            holder.tvFranchiseBadge.setText("Франшиза • " + formatRussianTitlesCount(group.items.size()));

            if (holder.tvFranchiseYears != null) {
                if (group.yearSpanText != null && !group.yearSpanText.isEmpty()) {
                    holder.tvFranchiseYears.setText(group.yearSpanText);
                    holder.tvFranchiseYears.setVisibility(View.VISIBLE);
                } else {
                    holder.tvFranchiseYears.setVisibility(View.GONE);
                }
            }

            // Передний постер — первый тайтл по хронологии, задний — второй
            if (!group.items.isEmpty()) {
                loadPosterInto(holder.ivPosterFront, group.items.get(0));
            }
            if (group.items.size() > 1) {
                holder.ivPosterBack.setVisibility(View.VISIBLE);
                loadPosterInto(holder.ivPosterBack, group.items.get(1));
            } else {
                holder.ivPosterBack.setVisibility(View.GONE);
            }

            holder.tvEpisodeBadge.setText(getEpisodeBadgeText(group.totalEpisodes));
            holder.tvSizeBadge.setText(formatFileSize(group.totalBytes));

            if (holder.ivExpandChevron != null) {
                holder.ivExpandChevron.setRotation(row.expanded ? 180f : 0f);
            }

            if (holder.cardFranchiseGroup != null) {
                int strokeColor = ContextCompat.getColor(
                        DownloadsActivity.this,
                        row.expanded ? R.color.ds_accent : R.color.ds_border_default
                );
                holder.cardFranchiseGroup.setStrokeColor(strokeColor);
            }

            holder.layoutFranchiseHeader.setOnClickListener(v -> toggleFranchiseExpanded(group.franchiseKey));

            if (holder.btnFranchiseOptions != null) {
                holder.btnFranchiseOptions.setOnClickListener(v -> showFranchiseOptionsMenu(holder.btnFranchiseOptions, group, row.expanded));
            }
        }

        private void bindFranchiseChild(@NonNull FranchiseChildViewHolder holder, @NonNull DisplayRow row) {
            DownloadedAnimeEntity anime = row.anime;
            holder.tvOrderIndex.setText(String.valueOf(row.childIndex + 1));
            holder.viewRailTop.setVisibility(View.VISIBLE);
            holder.viewRailBottom.setVisibility(row.isLastChild ? View.INVISIBLE : View.VISIBLE);
            holder.viewChildBottomDivider.setVisibility(row.isLastChild ? View.GONE : View.VISIBLE);

            holder.tvAnimeTitle.setText(anime.getTitle() != null ? anime.getTitle() : "Аниме");
            if (holder.tvAnimeCategory != null) {
                String summary = animeMetaSummaryMap.get(anime.getAnimeId());
                holder.tvAnimeCategory.setText(summary != null && !summary.isEmpty() ? summary : "Аниме");
            }

            loadPosterInto(holder.ivPoster, anime);

            long totalBytes = animeSizesMap.getOrDefault(anime.getAnimeId(), 0L);
            int epCount = animeEpisodeCountsMap.getOrDefault(anime.getAnimeId(), 0);

            holder.tvEpisodeBadge.setText(getEpisodeBadgeText(epCount));
            if (holder.tvSizeBadge != null) {
                holder.tvSizeBadge.setText(formatFileSize(totalBytes));
            }

            holder.layoutChildRow.setOnClickListener(v -> playFirstEpisode(anime));

            if (holder.btnAnimeOptions != null) {
                holder.btnAnimeOptions.setOnClickListener(v -> showAnimeOptionsMenu(holder.btnAnimeOptions, anime));
            }
        }

        private void showFranchiseOptionsMenu(View anchorView, FranchiseGroup group, boolean isExpanded) {
            if (isFinishing() || isDestroyed() || anchorView == null || !anchorView.isAttachedToWindow()) return;
            if (activeItemOptionsPopupWindow != null) {
                try {
                    if (activeItemOptionsPopupWindow.isShowing()) activeItemOptionsPopupWindow.dismiss();
                } catch (Exception ignored) {}
                activeItemOptionsPopupWindow = null;
            }
            View popupView = LayoutInflater.from(DownloadsActivity.this).inflate(R.layout.popup_franchise_options, null);

            PopupWindow popupWindow = new PopupWindow(
                    popupView,
                    dpToPx(210),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    true
            );
            activeItemOptionsPopupWindow = popupWindow;

            popupWindow.setOutsideTouchable(true);
            popupWindow.setFocusable(true);
            popupWindow.setElevation(dpToPx(12));
            popupWindow.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));

            View itemToggle = popupView.findViewById(R.id.item_franchise_toggle);
            ImageView ivToggleIcon = popupView.findViewById(R.id.iv_franchise_toggle_icon);
            TextView tvToggleText = popupView.findViewById(R.id.tv_franchise_toggle_text);
            View itemDeleteAll = popupView.findViewById(R.id.item_franchise_delete_all);

            if (tvToggleText != null) {
                tvToggleText.setText(isExpanded ? "Свернуть" : "Развернуть");
            }
            if (ivToggleIcon != null) {
                ivToggleIcon.setRotation(isExpanded ? 180f : 0f);
            }
            if (itemToggle != null) {
                itemToggle.setVisibility(currentSearchQuery.isEmpty() ? View.VISIBLE : View.GONE);
                itemToggle.setOnClickListener(v -> {
                    popupWindow.dismiss();
                    toggleFranchiseExpanded(group.franchiseKey);
                });
            }
            if (itemDeleteAll != null) {
                itemDeleteAll.setOnClickListener(v -> {
                    popupWindow.dismiss();
                    confirmDeleteFranchise(group);
                });
            }

            TvFocusHelper.applyPopupFocus(popupView, R.id.item_franchise_toggle, R.id.item_franchise_delete_all);
            popupWindow.showAsDropDown(anchorView, 0, dpToPx(4));
        }

        private void confirmDeleteFranchise(FranchiseGroup group) {
            if (group == null || isFinishing() || isDestroyed()) return;
            try {
                if (activeDeleteDialog != null) {
                    try {
                        if (activeDeleteDialog.isShowing()) activeDeleteDialog.dismiss();
                    } catch (Exception ignored) {}
                    activeDeleteDialog = null;
                }
                View dialogView = LayoutInflater.from(DownloadsActivity.this).inflate(R.layout.dialog_delete_anime, null);
                TextView tvTitle = dialogView.findViewById(R.id.dialogTitle);
                TextView tvMessage = dialogView.findViewById(R.id.dialogMessage);
                ImageButton btnClose = dialogView.findViewById(R.id.btnClose);
                View btnCancel = dialogView.findViewById(R.id.btnCancel);
                View btnDelete = dialogView.findViewById(R.id.btnDelete);

                if (tvTitle != null) {
                    tvTitle.setText("Удалить франшизу?");
                }
                if (tvMessage != null) {
                    tvMessage.setText("Вы уверены, что хотите удалить всю франшизу «" + group.displayName
                            + "» (" + formatRussianTitlesCount(group.items.size()) + ", "
                            + formatFileSize(group.totalBytes) + ") из памяти устройства?");
                }

                AlertDialog dialog = new AlertDialog.Builder(DownloadsActivity.this)
                        .setView(dialogView)
                        .create();
                activeDeleteDialog = dialog;

                if (dialog.getWindow() != null) {
                    dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
                }

                if (btnClose != null) btnClose.setOnClickListener(v -> dialog.dismiss());
                if (btnCancel != null) btnCancel.setOnClickListener(v -> dialog.dismiss());
                if (btnDelete != null) {
                    btnDelete.setOnClickListener(v -> {
                        dialog.dismiss();
                        expandedFranchiseKeys.remove(group.franchiseKey);
                        for (DownloadedAnimeEntity item : group.items) {
                            if (item != null && item.getAnimeId() != null) {
                                databaseManager.deleteDownloadedAnime(item.getAnimeId());
                            }
                        }
                        CustomToast.showSuccess(DownloadsActivity.this, "Франшиза удалена");
                    });
                }

                if (TvDeviceUtils.isTv(DownloadsActivity.this)) {
                    TvFocusHelper.applyCircleFocus(btnClose);
                    TvFocusHelper.applyRectFocus(btnCancel);
                    TvFocusHelper.applyRectFocus(btnDelete);
                    if (btnCancel != null) {
                        btnCancel.post(btnCancel::requestFocus);
                    }
                }

                dialog.show();
            } catch (Exception e) {
                Log.e(TAG, "Error showing delete franchise dialog", e);
                for (DownloadedAnimeEntity item : group.items) {
                    if (item != null && item.getAnimeId() != null) {
                        databaseManager.deleteDownloadedAnime(item.getAnimeId());
                    }
                }
                CustomToast.showSuccess(DownloadsActivity.this, "Франшиза удалена");
            }
        }

        private void showAnimeOptionsMenu(View anchorView, DownloadedAnimeEntity anime) {
            if (isFinishing() || isDestroyed() || anchorView == null || !anchorView.isAttachedToWindow()) return;
            if (activeItemOptionsPopupWindow != null) {
                try {
                    if (activeItemOptionsPopupWindow.isShowing()) activeItemOptionsPopupWindow.dismiss();
                } catch (Exception ignored) {}
                activeItemOptionsPopupWindow = null;
            }
            View popupView = LayoutInflater.from(DownloadsActivity.this).inflate(R.layout.popup_download_item_options, null);

            PopupWindow popupWindow = new PopupWindow(
                    popupView,
                    dpToPx(170),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    true
            );
            activeItemOptionsPopupWindow = popupWindow;

            popupWindow.setOutsideTouchable(true);
            popupWindow.setFocusable(true);
            popupWindow.setElevation(dpToPx(12));
            popupWindow.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));

            View itemPlay = popupView.findViewById(R.id.item_option_play);
            View itemDelete = popupView.findViewById(R.id.item_option_delete);

            itemPlay.setOnClickListener(v -> {
                popupWindow.dismiss();
                playFirstEpisode(anime);
            });

            itemDelete.setOnClickListener(v -> {
                popupWindow.dismiss();
                confirmDeleteAnime(anime);
            });

            TvFocusHelper.applyPopupFocus(popupView, R.id.item_option_play, R.id.item_option_delete);
            popupWindow.showAsDropDown(anchorView, 0, dpToPx(4));
        }

        private void playFirstEpisode(DownloadedAnimeEntity anime) {
            if (backgroundExecutor.isShutdown()) return;
            backgroundExecutor.execute(() -> {
                List<DownloadedEpisodeEntity> episodes = databaseManager.getEpisodesForAnimeSync(anime.getAnimeId());
                if (episodes != null && !episodes.isEmpty()) {
                    DownloadedEpisodeEntity ep = null;
                    boolean hasInternet = com.example.animelib.managers.OfflineSyncManager.isNetworkAvailable(DownloadsActivity.this);
                    boolean allowOfflineDbFallback = !hasInternet;

                    ApiService api = hasInternet ? getOrCreateApiService() : null;
                    if (hasInternet && api != null && api.isAuthorized()) {
                        ApiService.BookmarkFetchSyncResult apiResult =
                                api.fetchAnimeBookmarkWithStatusSync(anime.getAnimeId(), true);
                        if (apiResult != null && apiResult.serverResponded) {
                            com.example.animelib.models.AnimeBookmarkResponse.BookmarkData apiBm =
                                    apiResult.response != null ? apiResult.response.getData() : null;
                            if (com.example.animelib.managers.BookmarkManager.hasExplicitEpisodeReference(apiBm)) {
                                int apiEpId = apiBm.getItemId();
                                if (apiEpId <= 0 && apiBm.getItem() != null) {
                                    apiEpId = apiBm.getItem().getId();
                                }
                                String apiEpNum = (apiBm.getItem() != null && apiBm.getItem().getNumber() != null)
                                        ? apiBm.getItem().getNumber().trim()
                                        : (apiBm.getMeta() != null && apiBm.getMeta().getItemNumber() > 0
                                            ? String.valueOf(apiBm.getMeta().getItemNumber()) : null);
                                for (DownloadedEpisodeEntity dep : episodes) {
                                    if (apiEpId > 0 && (dep.getEpisodeId() == apiEpId
                                            || (dep.getId() != null && dep.getId().equals(String.valueOf(apiEpId))))) {
                                        ep = dep;
                                        break;
                                    }
                                    if (apiEpNum != null && !apiEpNum.isEmpty() && dep.getEpisodeNumber() != null
                                            && dep.getEpisodeNumber().trim().equals(apiEpNum)) {
                                        ep = dep;
                                        break;
                                    }
                                }
                            } else {
                                databaseManager.deleteStaleOfflineBookmarkIfNoPendingSync(anime.getAnimeId(), null);
                            }
                        } else if (apiResult != null && apiResult.networkUnavailable) {
                            allowOfflineDbFallback = true;
                        }
                    }

                    if (ep == null && allowOfflineDbFallback) {
                        com.example.animelib.data.entity.OfflineBookmarkEntity bookmark =
                                databaseManager.getOfflineBookmarkSync(anime.getAnimeId());
                        if (bookmark != null) {
                            for (DownloadedEpisodeEntity dep : episodes) {
                                if (bookmark.getEpisodeId() > 0 && dep.getEpisodeId() == bookmark.getEpisodeId()) {
                                    ep = dep;
                                    break;
                                }
                                if (bookmark.getEpisodeId() > 0 && dep.getId() != null
                                        && dep.getId().equals(String.valueOf(bookmark.getEpisodeId()))) {
                                    ep = dep;
                                    break;
                                }
                                if (bookmark.getEpisodeNumber() != null && !bookmark.getEpisodeNumber().trim().isEmpty()
                                        && dep.getEpisodeNumber() != null
                                        && dep.getEpisodeNumber().trim().equals(bookmark.getEpisodeNumber().trim())) {
                                    ep = dep;
                                    break;
                                }
                            }
                        }
                    }
                    if (ep == null) {
                        ep = episodes.get(0);
                    }
                    DownloadedEpisodeEntity finalEp = ep;
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        VideoPlayerActivity.startForOfflineEpisode(
                                DownloadsActivity.this,
                                finalEp.getLocalFilePath(),
                                anime.getTitle(),
                                VideoPlayerActivity.cleanEpisodeName(finalEp.getEpisodeName(), finalEp.getEpisodeNumber()),
                                anime.getAnimeId(),
                                finalEp.getEpisodeNumber()
                        );
                    });
                } else {
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            com.example.animelib.util.CustomToast.showInfo(DownloadsActivity.this, "Нет скачанных серий");
                        }
                    });
                }
            });
        }

        private void confirmDeleteAnime(DownloadedAnimeEntity anime) {
            if (isFinishing() || isDestroyed()) return;
            try {
                if (activeDeleteDialog != null) {
                    try {
                        if (activeDeleteDialog.isShowing()) activeDeleteDialog.dismiss();
                    } catch (Exception ignored) {}
                    activeDeleteDialog = null;
                }
                View dialogView = LayoutInflater.from(DownloadsActivity.this).inflate(R.layout.dialog_delete_anime, null);
                TextView tvTitle = dialogView.findViewById(R.id.dialogTitle);
                TextView tvMessage = dialogView.findViewById(R.id.dialogMessage);
                ImageButton btnClose = dialogView.findViewById(R.id.btnClose);
                View btnCancel = dialogView.findViewById(R.id.btnCancel);
                View btnDelete = dialogView.findViewById(R.id.btnDelete);

                String animeTitle = (anime != null && anime.getTitle() != null) ? anime.getTitle() : "аниме";
                if (tvMessage != null) {
                    tvMessage.setText("Вы уверены, что хотите удалить «" + animeTitle + "» и все скачанные серии из памяти устройства?");
                }

                AlertDialog dialog = new AlertDialog.Builder(DownloadsActivity.this)
                        .setView(dialogView)
                        .create();
                activeDeleteDialog = dialog;

                if (dialog.getWindow() != null) {
                    dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
                }

                if (btnClose != null) {
                    btnClose.setOnClickListener(v -> dialog.dismiss());
                }
                if (btnCancel != null) {
                    btnCancel.setOnClickListener(v -> dialog.dismiss());
                }
                if (btnDelete != null) {
                    btnDelete.setOnClickListener(v -> {
                        dialog.dismiss();
                        databaseManager.deleteDownloadedAnime(anime.getAnimeId());
                        CustomToast.showSuccess(DownloadsActivity.this, "Аниме удалено");
                    });
                }

                if (TvDeviceUtils.isTv(DownloadsActivity.this)) {
                    TvFocusHelper.applyCircleFocus(btnClose);
                    TvFocusHelper.applyRectFocus(btnCancel);
                    TvFocusHelper.applyRectFocus(btnDelete);
                    if (btnCancel != null) {
                        btnCancel.post(btnCancel::requestFocus);
                    }
                }

                dialog.show();
            } catch (Exception e) {
                Log.e("DownloadsActivity", "Error showing delete anime dialog", e);
                databaseManager.deleteDownloadedAnime(anime.getAnimeId());
                CustomToast.showSuccess(DownloadsActivity.this, "Аниме удалено");
            }
        }

        @Override
        public int getItemCount() {
            synchronized (animeList) {
                return displayedRows.size();
            }
        }

        class SingleAnimeViewHolder extends RecyclerView.ViewHolder {
            View layoutHeader;
            ImageView ivPoster;
            TextView tvAnimeTitle;
            TextView tvAnimeCategory;
            TextView tvEpisodeBadge;
            TextView tvSizeBadge;
            ImageView btnAnimeOptions;

            SingleAnimeViewHolder(@NonNull View itemView) {
                super(itemView);
                layoutHeader = itemView.findViewById(R.id.layoutHeader);
                ivPoster = itemView.findViewById(R.id.ivPoster);
                tvAnimeTitle = itemView.findViewById(R.id.tvAnimeTitle);
                tvAnimeCategory = itemView.findViewById(R.id.tvAnimeCategory);
                tvEpisodeBadge = itemView.findViewById(R.id.tvEpisodeBadge);
                tvSizeBadge = itemView.findViewById(R.id.tvSizeBadge);
                btnAnimeOptions = itemView.findViewById(R.id.btnAnimeOptions);
            }
        }

        class FranchiseHeaderViewHolder extends RecyclerView.ViewHolder {
            MaterialCardView cardFranchiseGroup;
            View layoutFranchiseHeader;
            ImageView ivPosterFront;
            ImageView ivPosterBack;
            TextView tvFranchiseBadge;
            TextView tvFranchiseYears;
            TextView tvFranchiseTitle;
            TextView tvEpisodeBadge;
            TextView tvSizeBadge;
            ImageView ivExpandChevron;
            ImageButton btnFranchiseOptions;

            FranchiseHeaderViewHolder(@NonNull View itemView) {
                super(itemView);
                cardFranchiseGroup = itemView.findViewById(R.id.cardFranchiseGroup);
                layoutFranchiseHeader = itemView.findViewById(R.id.layoutFranchiseHeader);
                ivPosterFront = itemView.findViewById(R.id.ivFranchisePosterFront);
                ivPosterBack = itemView.findViewById(R.id.ivFranchisePosterBack);
                tvFranchiseBadge = itemView.findViewById(R.id.tvFranchiseBadge);
                tvFranchiseYears = itemView.findViewById(R.id.tvFranchiseYears);
                tvFranchiseTitle = itemView.findViewById(R.id.tvFranchiseTitle);
                tvEpisodeBadge = itemView.findViewById(R.id.tvFranchiseEpisodeBadge);
                tvSizeBadge = itemView.findViewById(R.id.tvFranchiseSizeBadge);
                ivExpandChevron = itemView.findViewById(R.id.ivFranchiseExpandChevron);
                btnFranchiseOptions = itemView.findViewById(R.id.btnFranchiseOptions);
            }
        }

        class FranchiseChildViewHolder extends RecyclerView.ViewHolder {
            View layoutChildRow;
            View viewRailTop;
            View viewRailBottom;
            View viewChildBottomDivider;
            TextView tvOrderIndex;
            ImageView ivPoster;
            TextView tvAnimeTitle;
            TextView tvAnimeCategory;
            TextView tvEpisodeBadge;
            TextView tvSizeBadge;
            ImageButton btnAnimeOptions;

            FranchiseChildViewHolder(@NonNull View itemView) {
                super(itemView);
                layoutChildRow = itemView.findViewById(R.id.layoutFranchiseChildRow);
                viewRailTop = itemView.findViewById(R.id.viewRailTop);
                viewRailBottom = itemView.findViewById(R.id.viewRailBottom);
                viewChildBottomDivider = itemView.findViewById(R.id.viewChildBottomDivider);
                tvOrderIndex = itemView.findViewById(R.id.tvFranchiseChildOrder);
                ivPoster = itemView.findViewById(R.id.ivPoster);
                tvAnimeTitle = itemView.findViewById(R.id.tvAnimeTitle);
                tvAnimeCategory = itemView.findViewById(R.id.tvAnimeCategory);
                tvEpisodeBadge = itemView.findViewById(R.id.tvEpisodeBadge);
                tvSizeBadge = itemView.findViewById(R.id.tvSizeBadge);
                btnAnimeOptions = itemView.findViewById(R.id.btnAnimeOptions);
            }
        }
    }
}
