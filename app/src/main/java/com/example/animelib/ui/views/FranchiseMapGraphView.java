package com.example.animelib.ui.views;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.OverScroller;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.res.ResourcesCompat;

import com.example.animelib.R;
import com.example.animelib.models.FranchiseResponse;
import com.example.animelib.ui.sheets.FranchiseChronologyBottomSheet;
import com.example.animelib.util.DesignTokens;
import com.example.animelib.util.ImageLoader;
import com.example.animelib.util.TvDeviceUtils;
import com.google.android.material.card.MaterialCardView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Интерактивная хронологическая граф-карта франшизы аниме в стиле Material 3.
 *
 * Архитектура и возможности:
 * - Читаемая хронологическая Sugiyama-раскладка слева направо ({@link FranchiseGraphLayoutEngine})
 *   с выделенной центральной магистралью основного сюжета и ветвлением сайд-стори/фильмов.
 * - Архитектурная точечная сетка холста + шапки колонок по годам выхода.
 * - Распределённые порты на гранях карточек, плавные S-кривые и автоматический обход
 *   промежуточных карточек для длинных переходов.
 * - Интерактивная фильтрация по типу связей и выделение веток с подписями на кривых.
 * - Удобное управление на телефоне: свайп в любом месте (даже поверх карточек) плавно двигает карту,
 *   тап по карточке открывает тайтл, двойной тап масштабирует, а долгое нажатие на карточку
 *   позволяет перетянуть её вручную с живым перестроением линий.
 */
public class FranchiseMapGraphView extends ViewGroup {

    public interface OnNodeClickListener {
        void onNodeClick(FranchiseResponse.NodeItem node, String relation);
    }

    public interface OnZoomChangeListener {
        void onZoomChanged(float scaleFactor);
    }

    public interface OnFilterStateListener {
        void onFilterCleared();
    }

    public static class MapLink {
        private final long id;
        private final long sourceId;
        private final long targetId;
        private final String relation;

        public MapLink(long id, long sourceId, long targetId, String relation) {
            this.id = id;
            this.sourceId = sourceId;
            this.targetId = targetId;
            this.relation = relation;
        }

        public long getId() { return id; }
        public long getSourceId() { return sourceId; }
        public long getTargetId() { return targetId; }
        public String getRelation() { return relation; }
    }

    private static final float MIN_SCALE = 0.25f;
    private static final float MAX_SCALE = 2.00f;
    private static final float DEFAULT_READING_SCALE = 0.85f;

    private FranchiseResponse franchiseData;
    private OnNodeClickListener listener;
    private OnZoomChangeListener zoomChangeListener;
    private OnFilterStateListener filterStateListener;

    private FranchiseGraphLayoutEngine.LayoutResult layoutResult = FranchiseGraphLayoutEngine.LayoutResult.empty();
    private final Map<Long, PointF> nodePositionsMap = new HashMap<>();
    private final Map<Long, View> nodeViewsMap = new HashMap<>();
    private final Map<Long, RectF> nodeBoundsMap = new HashMap<>();
    private final Map<Long, String> nodeRelationsMap = new HashMap<>();

    // Selection & Relation Filter
    private long selectedNodeId = -1;
    private long focusedNodeId = -1;
    @Nullable
    private FranchiseGraphLayoutEngine.EdgeLayout selectedEdge = null;
    @Nullable
    private String activeCategoryFilter = null;
    private final Set<Long> highlightedNodeIds = new HashSet<>();
    private final Set<FranchiseGraphLayoutEngine.EdgeLayout> highlightedEdges = new HashSet<>();

    // Camera (Scale + 2D Scroll + Smooth Animations)
    private float scaleFactor = DEFAULT_READING_SCALE;
    private ScaleGestureDetector scaleGestureDetector;
    private GestureDetector gestureDetector;
    private OverScroller scroller;
    @Nullable
    private ValueAnimator cameraAnimator;
    private boolean wasMultiTouch = false;

    private int contentWidth = 0;
    private int contentHeight = 0;

    // Long-press manual card dragging
    private long draggedNodeId = -1;
    private boolean isDraggingCard = false;
    private float dragOffsetX = 0f;
    private float dragOffsetY = 0f;
    private long pressedNodeId = -1;

    // Metrics
    private int cardWidthPx;
    private int cardHeightPx;
    private int columnGapPx;
    private int rowGapPx;
    private int headerBandPx;
    private int paddingXPx;
    private int paddingYPx;
    private float density;

    // Pre-allocated Paints & Paths (zero allocations in dispatchDraw!)
    private Paint dotGridPaint;
    private Paint guideLinePaint;
    private Paint colPillBgPaint;
    private Paint colPillStrokePaint;
    private Paint colPillTextPaint;

    private Paint linePaintSequel;
    private Paint linePaintMain;
    private Paint linePaintSide;
    private Paint linePaintAlternative;
    private Paint linePaintSummary;
    private Paint linePaintDefault;
    private Paint linePaintDimmed;

    private Paint edgeHaloPaint;
    private Paint edgeGlowPaint;
    private Paint portOuterPaint;
    private Paint portInnerPaint;
    private Paint arrowFillPaint;

    private Paint badgeBgPaint;
    private Paint badgeStrokePaint;
    private Paint badgeTextPaint;
    private Paint tvFocusPaint;

    private final Path reusableEdgePath = new Path();
    private final Path reusableArrowPath = new Path();
    private final RectF reusableRect = new RectF();
    private final EdgeGeometry reusableGeom = new EdgeGeometry();

    public FranchiseMapGraphView(Context context) {
        super(context);
        init(context);
    }

    public FranchiseMapGraphView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public FranchiseMapGraphView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        setWillNotDraw(false);
        setClipChildren(false);
        setClipToPadding(false);

        density = context.getResources().getDisplayMetrics().density;
        scroller = new OverScroller(context);

        cardWidthPx = Math.round(244 * density);
        cardHeightPx = Math.round(104 * density);
        columnGapPx = Math.round(140 * density);
        rowGapPx = Math.round(32 * density);
        headerBandPx = Math.round(64 * density);
        paddingXPx = Math.round(600 * density);
        paddingYPx = Math.round(600 * density);

        initPaints(context);
        initGestures(context);
        if (TvDeviceUtils.isTv(context)) {
            setFocusable(true);
            setFocusableInTouchMode(false);
        }
    }

    private void initPaints(Context context) {
        float heavyStroke = 2.6f * density;
        float mediumStroke = 1.9f * density;
        float thinStroke = 1.2f * density;

        int surfaceColor = DesignTokens.color(context, R.color.ds_bg_surface);
        int elevatedColor = DesignTokens.color(context, R.color.ds_bg_surface_elevated);
        int borderSubtle = DesignTokens.color(context, R.color.ds_border_subtle);
        int textSecondary = DesignTokens.color(context, R.color.ds_text_secondary);
        int textMuted = DesignTokens.color(context, R.color.ds_text_muted);

        dotGridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        dotGridPaint.setStyle(Paint.Style.FILL);
        dotGridPaint.setColor(DesignTokens.withAlpha(textMuted, 0.18f));

        guideLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        guideLinePaint.setStyle(Paint.Style.STROKE);
        guideLinePaint.setStrokeWidth(Math.max(1f, 1.15f * density));
        guideLinePaint.setColor(DesignTokens.withAlpha(textMuted, 0.44f));
        guideLinePaint.setPathEffect(new DashPathEffect(new float[]{6 * density, 6 * density}, 0));

        colPillBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        colPillBgPaint.setStyle(Paint.Style.FILL);
        colPillBgPaint.setColor(elevatedColor);

        colPillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        colPillStrokePaint.setStyle(Paint.Style.STROKE);
        colPillStrokePaint.setStrokeWidth(DesignTokens.dimen(context, R.dimen.ds_stroke_hairline));
        colPillStrokePaint.setColor(borderSubtle);

        Typeface boldTf = loadFont(context, true);

        colPillTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        colPillTextPaint.setColor(textSecondary);
        colPillTextPaint.setTextSize(12.5f * density);
        colPillTextPaint.setTextAlign(Paint.Align.CENTER);
        colPillTextPaint.setTypeface(boldTf != null ? boldTf : Typeface.DEFAULT_BOLD);

        linePaintSequel = createCurvePaint(DesignTokens.color(context, R.color.ds_graph_sequel), heavyStroke, false);
        linePaintMain = createCurvePaint(DesignTokens.color(context, R.color.ds_graph_main), heavyStroke, false);
        linePaintSide = createCurvePaint(DesignTokens.color(context, R.color.ds_graph_side), mediumStroke, true);
        linePaintAlternative = createCurvePaint(DesignTokens.color(context, R.color.ds_graph_alternative), mediumStroke, true);
        linePaintSummary = createCurvePaint(DesignTokens.color(context, R.color.ds_graph_summary), mediumStroke, false);
        linePaintDefault = createCurvePaint(DesignTokens.color(context, R.color.ds_graph_default), mediumStroke, false);
        linePaintDimmed = createCurvePaint(DesignTokens.color(context, R.color.ds_graph_dimmed), thinStroke, false);

        edgeHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        edgeHaloPaint.setStyle(Paint.Style.STROKE);
        edgeHaloPaint.setStrokeCap(Paint.Cap.ROUND);
        edgeHaloPaint.setStrokeJoin(Paint.Join.ROUND);
        edgeHaloPaint.setColor(DesignTokens.withAlpha(surfaceColor, 0.86f));

        edgeGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        edgeGlowPaint.setStyle(Paint.Style.STROKE);
        edgeGlowPaint.setStrokeCap(Paint.Cap.ROUND);
        edgeGlowPaint.setStrokeJoin(Paint.Join.ROUND);

        portOuterPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        portOuterPaint.setStyle(Paint.Style.FILL);
        portOuterPaint.setColor(surfaceColor);

        portInnerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        portInnerPaint.setStyle(Paint.Style.FILL);

        arrowFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        arrowFillPaint.setStyle(Paint.Style.FILL);

        badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        badgeBgPaint.setStyle(Paint.Style.FILL);
        badgeBgPaint.setColor(elevatedColor);

        badgeStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        badgeStrokePaint.setStyle(Paint.Style.STROKE);
        badgeStrokePaint.setStrokeWidth(DesignTokens.dimen(context, R.dimen.ds_stroke_hairline));

        badgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        badgeTextPaint.setTextSize(10f * density);
        badgeTextPaint.setTextAlign(Paint.Align.CENTER);
        badgeTextPaint.setTypeface(boldTf != null ? boldTf : Typeface.DEFAULT_BOLD);

        tvFocusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        tvFocusPaint.setStyle(Paint.Style.STROKE);
        tvFocusPaint.setStrokeWidth(Math.max(1f, 0.5f * density));
        tvFocusPaint.setColor(DesignTokens.color(context, R.color.ds_accent));
    }

    private Paint createCurvePaint(@ColorInt int color, float strokeWidth, boolean dashed) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(strokeWidth);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        if (dashed) {
            paint.setPathEffect(new DashPathEffect(new float[]{8f * density, 5.5f * density}, 0));
        }
        return paint;
    }

    @Nullable
    private Typeface loadFont(Context context, boolean bold) {
        try {
            return ResourcesCompat.getFont(context, bold ? R.font.open_sans_bold : R.font.open_sans);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void initGestures(Context context) {
        scaleGestureDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(@NonNull ScaleGestureDetector detector) {
                cancelCameraAnimation();
                float factor = detector.getScaleFactor();
                if (Float.isNaN(factor) || Float.isInfinite(factor) || factor <= 0f) return true;
                float fx = detector.getFocusX();
                float fy = detector.getFocusY();
                if (Float.isNaN(fx) || Float.isInfinite(fx)) fx = getWidth() / 2f;
                if (Float.isNaN(fy) || Float.isInfinite(fy)) fy = getHeight() / 2f;
                setScaleFactor(scaleFactor * factor, fx, fy);
                return true;
            }
        });

        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(@NonNull MotionEvent e) {
                cancelCameraAnimation();
                if (!scroller.isFinished()) {
                    scroller.forceFinished(true);
                }
                float cx = (e.getX() + getScrollX()) / scaleFactor;
                float cy = (e.getY() + getScrollY()) / scaleFactor;
                long hit = findNodeAt(cx, cy);
                setPressedNode(hit);
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                float cx = (e.getX() + getScrollX()) / scaleFactor;
                float cy = (e.getY() + getScrollY()) / scaleFactor;

                long hitNode = findNodeAt(cx, cy);
                if (hitNode > 0) {
                    onCardTapped(hitNode);
                    return true;
                }

                FranchiseGraphLayoutEngine.EdgeLayout hitEdge = findEdgeAt(cx, cy);
                if (hitEdge != null) {
                    selectBranchEdge(hitEdge);
                    return true;
                }

                // Clear active selection/filter when tapping empty canvas
                clearSelectionAndFilter();
                return true;
            }

            @Override
            public boolean onDoubleTap(@NonNull MotionEvent e) {
                if (scaleFactor < 0.92f) {
                    float targetScale = 1.05f;
                    float canvasX = (e.getX() + getScrollX()) / scaleFactor;
                    float canvasY = (e.getY() + getScrollY()) / scaleFactor;
                    int targetScrollX = Math.round(canvasX * targetScale - getWidth() / 2f);
                    int targetScrollY = Math.round(canvasY * targetScale - getHeight() / 2f);
                    animateCamera(targetScale, targetScrollX, targetScrollY);
                } else {
                    fitAll(true);
                }
                return true;
            }

            @Override
            public void onLongPress(@NonNull MotionEvent e) {
                if (wasMultiTouch || scaleGestureDetector.isInProgress()) return;
                float cx = (e.getX() + getScrollX()) / scaleFactor;
                float cy = (e.getY() + getScrollY()) / scaleFactor;
                long hitNode = findNodeAt(cx, cy);
                if (hitNode > 0) {
                    startCardDrag(hitNode, cx, cy);
                }
            }

            @Override
            public boolean onScroll(MotionEvent e1, @NonNull MotionEvent e2, float distanceX, float distanceY) {
                setPressedNode(-1);
                scrollBy(Math.round(distanceX), Math.round(distanceY));
                clampScroll();
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, @NonNull MotionEvent e2, float velocityX, float velocityY) {
                setPressedNode(-1);
                scroller.fling(
                        getScrollX(), getScrollY(),
                        Math.round(-velocityX), Math.round(-velocityY),
                        getMinScrollX(), getMaxScrollX(),
                        getMinScrollY(), getMaxScrollY()
                );
                postInvalidateOnAnimation();
                return true;
            }
        });
    }

    // ==================== Public API ====================

    public void setOnZoomChangeListener(@Nullable OnZoomChangeListener listener) {
        this.zoomChangeListener = listener;
    }

    public void setOnFilterStateListener(@Nullable OnFilterStateListener listener) {
        this.filterStateListener = listener;
    }

    public float getScaleFactor() {
        return scaleFactor;
    }

    public void setScaleFactor(float newScale) {
        setScaleFactor(newScale, getWidth() / 2f, getHeight() / 2f);
    }

    public void setScaleFactor(float newScale, float focusX, float focusY) {
        if (Float.isNaN(newScale) || Float.isInfinite(newScale) || newScale <= 0f) return;
        if (Float.isNaN(focusX) || Float.isInfinite(focusX)) focusX = getWidth() / 2f;
        if (Float.isNaN(focusY) || Float.isInfinite(focusY)) focusY = getHeight() / 2f;

        float clamped = Math.max(MIN_SCALE, Math.min(MAX_SCALE, newScale));
        if (Math.abs(this.scaleFactor - clamped) <= 0.001f) return;

        float oldScale = this.scaleFactor > 0.001f ? this.scaleFactor : 1f;
        this.scaleFactor = clamped;

        float canvasFocusX = (getScrollX() + focusX) / oldScale;
        float canvasFocusY = (getScrollY() + focusY) / oldScale;

        int newScrollX = Math.round(canvasFocusX * clamped - focusX);
        int newScrollY = Math.round(canvasFocusY * clamped - focusY);

        scrollTo(
                Math.max(getMinScrollX(), Math.min(newScrollX, getMaxScrollX())),
                Math.max(getMinScrollY(), Math.min(newScrollY, getMaxScrollY()))
        );
        invalidate();

        if (zoomChangeListener != null) {
            zoomChangeListener.onZoomChanged(this.scaleFactor);
        }
    }

    public void zoomIn() {
        float target = Math.min(MAX_SCALE, scaleFactor + 0.18f);
        float canvasCenterX = (getScrollX() + getWidth() / 2f) / scaleFactor;
        float canvasCenterY = (getScrollY() + getHeight() / 2f) / scaleFactor;
        animateCamera(
                target,
                Math.round(canvasCenterX * target - getWidth() / 2f),
                Math.round(canvasCenterY * target - getHeight() / 2f)
        );
    }

    public void zoomOut() {
        float target = Math.max(MIN_SCALE, scaleFactor - 0.18f);
        float canvasCenterX = (getScrollX() + getWidth() / 2f) / scaleFactor;
        float canvasCenterY = (getScrollY() + getHeight() / 2f) / scaleFactor;
        animateCamera(
                target,
                Math.round(canvasCenterX * target - getWidth() / 2f),
                Math.round(canvasCenterY * target - getHeight() / 2f)
        );
    }

    public void setFranchiseData(@Nullable FranchiseResponse franchise, @Nullable OnNodeClickListener listener) {
        this.franchiseData = franchise;
        this.listener = listener;

        cancelCameraAnimation();
        removeAllViews();
        nodePositionsMap.clear();
        nodeViewsMap.clear();
        nodeBoundsMap.clear();
        nodeRelationsMap.clear();
        highlightedNodeIds.clear();
        highlightedEdges.clear();
        selectedNodeId = -1;
        focusedNodeId = -1;
        selectedEdge = null;
        activeCategoryFilter = null;

        if (franchise == null || franchise.getNodes() == null || franchise.getNodes().isEmpty()) {
            layoutResult = FranchiseGraphLayoutEngine.LayoutResult.empty();
            contentWidth = 0;
            contentHeight = 0;
            requestLayout();
            invalidate();
            return;
        }

        List<FranchiseResponse.NodeItem> chronoOrder =
                FranchiseChronologyBottomSheet.sortNodesChronologically(franchise);
        nodeRelationsMap.putAll(FranchiseChronologyBottomSheet.buildRelationsMap(franchise));

        FranchiseGraphLayoutEngine.Metrics metrics = new FranchiseGraphLayoutEngine.Metrics(
                cardWidthPx, cardHeightPx, columnGapPx, rowGapPx, headerBandPx, paddingXPx, paddingYPx
        );
        layoutResult = FranchiseGraphLayoutEngine.computeLayout(franchise, chronoOrder, metrics);

        contentWidth = Math.round(layoutResult.contentWidth);
        contentHeight = Math.round(layoutResult.contentHeight);

        LayoutInflater inflater = LayoutInflater.from(getContext());
        long firstId = -1;
        for (FranchiseResponse.NodeItem node : franchise.getNodes()) {
            if (node == null) continue;
            FranchiseGraphLayoutEngine.NodeLayout nl = layoutResult.nodes.get(node.getId());
            if (nl == null) continue;
            if (firstId <= 0) {
                firstId = node.getId();
            }
            nodePositionsMap.put(node.getId(), new PointF(nl.x, nl.y));

            View cardView = createNodeCardView(inflater, node, nl, franchise.getCurrentId());
            nodeViewsMap.put(node.getId(), cardView);
            addView(cardView);
        }

        focusedNodeId = (layoutResult.focalNodeId > 0 && nodePositionsMap.containsKey(layoutResult.focalNodeId))
                ? layoutResult.focalNodeId
                : firstId;

        requestLayout();
        invalidate();

        post(this::applyInitialSmartViewport);
    }

    /**
     * Умная стартовая камера: компактные франшизы вмещает целиком на экран,
     * а крупные сразу центрирует на текущем аниме в комфортном масштабе чтения.
     */
    private void applyInitialSmartViewport() {
        if (getWidth() <= 0 || getHeight() <= 0 || layoutResult.nodes.isEmpty()) return;

        float fitScale = computeFitAllScale();
        if (fitScale >= 0.72f) {
            fitAll(false);
        } else {
            scaleFactor = DEFAULT_READING_SCALE;
            if (zoomChangeListener != null) {
                zoomChangeListener.onZoomChanged(scaleFactor);
            }
            centerOnCurrent(false);
        }
    }

    public void fitAll(boolean animate) {
        if (getWidth() <= 0 || getHeight() <= 0 || layoutResult.nodes.isEmpty()) return;

        float targetScale = computeFitAllScale();
        float graphCenterX = (layoutResult.graphMinX + layoutResult.graphMaxX) * 0.5f;
        float graphCenterY = (layoutResult.graphMinY + layoutResult.graphMaxY) * 0.5f;

        int targetScrollX = Math.round(graphCenterX * targetScale - getWidth() * 0.5f);
        int targetScrollY = Math.round(graphCenterY * targetScale - getHeight() * 0.5f);

        if (animate) {
            animateCamera(targetScale, targetScrollX, targetScrollY);
        } else {
            applyCameraImmediate(targetScale, targetScrollX, targetScrollY);
        }
    }

    public void centerOnCurrent(boolean animate) {
        long focalId = layoutResult.focalNodeId;
        if (focalId <= 0) return;
        centerOnNode(focalId, animate, Math.max(scaleFactor, DEFAULT_READING_SCALE));
    }

    public void centerOnNode(long nodeId, boolean animate) {
        centerOnNode(nodeId, animate, scaleFactor);
    }

    private void centerOnNode(long nodeId, boolean animate, float desiredScale) {
        PointF pos = nodePositionsMap.get(nodeId);
        if (pos == null || getWidth() <= 0 || getHeight() <= 0) return;

        float clampedScale = Math.max(MIN_SCALE, Math.min(MAX_SCALE, desiredScale));
        float cardCenterX = pos.x + cardWidthPx * 0.5f;
        float cardCenterY = pos.y + cardHeightPx * 0.5f;

        int targetScrollX = Math.round(cardCenterX * clampedScale - getWidth() * 0.5f);
        int targetScrollY = Math.round(cardCenterY * clampedScale - getHeight() * 0.5f);

        if (animate) {
            animateCamera(clampedScale, targetScrollX, targetScrollY);
        } else {
            applyCameraImmediate(clampedScale, targetScrollX, targetScrollY);
        }
    }

    public void setRelationFilter(@Nullable String category) {
        if (category == null || category.equals(activeCategoryFilter)) {
            activeCategoryFilter = null;
            selectedEdge = null;
            selectedNodeId = -1;
            highlightedNodeIds.clear();
            highlightedEdges.clear();
            updateCardHighlightAlphas();
            invalidate();
            return;
        }

        activeCategoryFilter = category;
        selectedEdge = null;
        selectedNodeId = -1;
        highlightedNodeIds.clear();
        highlightedEdges.clear();

        for (FranchiseGraphLayoutEngine.EdgeLayout edge : layoutResult.edges) {
            if (category.equals(edge.category)) {
                highlightedEdges.add(edge);
                highlightedNodeIds.add(edge.sourceId);
                highlightedNodeIds.add(edge.targetId);
            }
        }

        updateCardHighlightAlphas();
        invalidate();
    }

    @Nullable
    public String getActiveRelationFilter() {
        return activeCategoryFilter;
    }

    public void clearSelectionAndFilter() {
        boolean hadFilter = activeCategoryFilter != null;
        if (selectedNodeId <= 0 && selectedEdge == null && !hadFilter && highlightedNodeIds.isEmpty()) {
            return;
        }
        selectedNodeId = -1;
        selectedEdge = null;
        activeCategoryFilter = null;
        highlightedNodeIds.clear();
        highlightedEdges.clear();
        updateCardHighlightAlphas();
        invalidate();
        if (hadFilter && filterStateListener != null) {
            filterStateListener.onFilterCleared();
        }
    }

    // ==================== Camera Helpers ====================

    private float computeFitAllScale() {
        float graphW = Math.max(cardWidthPx, layoutResult.graphMaxX - layoutResult.graphMinX);
        float graphH = Math.max(cardHeightPx, layoutResult.graphMaxY - layoutResult.graphMinY);
        float marginPx = 44f * density;
        float availW = Math.max(1f, getWidth() - marginPx * 2f);
        float availH = Math.max(1f, getHeight() - marginPx * 2f);

        float fit = Math.min(availW / graphW, availH / graphH);
        return Math.max(MIN_SCALE, Math.min(1.05f, fit));
    }

    private void animateCamera(float targetScale, int rawTargetScrollX, int rawTargetScrollY) {
        cancelCameraAnimation();
        if (!scroller.isFinished()) scroller.forceFinished(true);

        final float startScale = this.scaleFactor;
        final float endScale = Math.max(MIN_SCALE, Math.min(MAX_SCALE, targetScale));
        final int startX = getScrollX();
        final int startY = getScrollY();

        int minScrollAtEndX = getMinScrollForDimension(contentWidth, endScale, getWidth());
        int maxScrollAtEndX = getMaxScrollForDimension(contentWidth, endScale, getWidth());
        int minScrollAtEndY = getMinScrollForDimension(contentHeight, endScale, getHeight());
        int maxScrollAtEndY = getMaxScrollForDimension(contentHeight, endScale, getHeight());
        final int endX = Math.max(minScrollAtEndX, Math.min(rawTargetScrollX, maxScrollAtEndX));
        final int endY = Math.max(minScrollAtEndY, Math.min(rawTargetScrollY, maxScrollAtEndY));

        cameraAnimator = ValueAnimator.ofFloat(0f, 1f);
        cameraAnimator.setDuration(280);
        cameraAnimator.setInterpolator(new DecelerateInterpolator(1.6f));
        cameraAnimator.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            float s = startScale + (endScale - startScale) * f;
            int sx = Math.round(startX + (endX - startX) * f);
            int sy = Math.round(startY + (endY - startY) * f);
            applyCameraImmediate(s, sx, sy);
        });
        cameraAnimator.start();
    }

    private void applyCameraImmediate(float scale, int scrollX, int scrollY) {
        this.scaleFactor = Math.max(MIN_SCALE, Math.min(MAX_SCALE, scale));
        int clampedX = Math.max(getMinScrollX(), Math.min(scrollX, getMaxScrollX()));
        int clampedY = Math.max(getMinScrollY(), Math.min(scrollY, getMaxScrollY()));
        scrollTo(clampedX, clampedY);
        invalidate();
        if (zoomChangeListener != null) {
            zoomChangeListener.onZoomChanged(this.scaleFactor);
        }
    }

    private void cancelCameraAnimation() {
        if (cameraAnimator != null && cameraAnimator.isRunning()) {
            cameraAnimator.cancel();
        }
        cameraAnimator = null;
    }

    // ==================== Card Creation & Selection ====================

    private View createNodeCardView(LayoutInflater inflater,
                                    FranchiseResponse.NodeItem node,
                                    FranchiseGraphLayoutEngine.NodeLayout nl,
                                    long currentId) {
        View view = inflater.inflate(R.layout.item_franchise_map_card, this, false);
        Context ctx = getContext();

        MaterialCardView card = view.findViewById(R.id.cardMapNode);
        ImageView ivCover = view.findViewById(R.id.ivMapCardCover);
        TextView tvStepNumber = view.findViewById(R.id.tvMapCardStepNumber);
        TextView tvCurrentBadge = view.findViewById(R.id.tvMapCardCurrentBadge);
        TextView tvRelation = view.findViewById(R.id.tvMapCardRelation);
        TextView tvTitle = view.findViewById(R.id.tvMapCardTitle);
        TextView tvKind = view.findViewById(R.id.tvMapCardKind);

        if (tvTitle != null) tvTitle.setText(node.getName());

        if (tvKind != null) {
            String kindStr = node.getFormattedKind();
            int year = node.getYear();
            if (!TextUtils.isEmpty(kindStr) && year > 0) {
                tvKind.setText(kindStr + " • " + year);
            } else if (year > 0) {
                tvKind.setText(String.valueOf(year));
            } else {
                tvKind.setText(kindStr);
            }
        }

        if (tvStepNumber != null) {
            if (nl.chronologicalStep > 0) {
                tvStepNumber.setText("#" + nl.chronologicalStep);
                tvStepNumber.setVisibility(VISIBLE);
            } else {
                tvStepNumber.setVisibility(GONE);
            }
        }

        boolean isCurrent = (node.getId() == currentId);
        int accent = DesignTokens.attrColor(ctx, R.attr.dsAccent, R.color.ds_accent);

        if (tvRelation != null) {
            String relDisplay = nodeRelationsMap.get(node.getId());
            String relCategory = nl.incomingRelation != null
                    ? FranchiseGraphLayoutEngine.classifyCategory(nl.incomingRelation)
                    : FranchiseGraphLayoutEngine.classifyCategory(relDisplay);

            if (TextUtils.isEmpty(relDisplay) && nl.incomingRelation != null) {
                relDisplay = FranchiseGraphLayoutEngine.getRelationShortLabel(nl.incomingRelation);
            } else if (TextUtils.isEmpty(relDisplay) && nl.onMainSpine) {
                relDisplay = nl.col == 0 ? "Начало" : "Основной сюжет";
                relCategory = FranchiseGraphLayoutEngine.CATEGORY_SEQUEL;
            }

            if (!TextUtils.isEmpty(relDisplay)) {
                int labelColor = isCurrent ? accent : getCategoryColor(ctx, relCategory);
                tvRelation.setText(relDisplay);
                tvRelation.setTextColor(labelColor);
                tvRelation.setBackground(null);
                tvRelation.setVisibility(VISIBLE);
            } else {
                tvRelation.setVisibility(GONE);
            }
        }

        if (ivCover != null) {
            String imageUrl = node.getFullImageUrl();
            if (!TextUtils.isEmpty(imageUrl)) {
                ImageLoader.getInstance().loadInto(ivCover, imageUrl, R.drawable.ic_image_placeholder);
            } else {
                ivCover.setImageResource(R.drawable.ic_image_placeholder);
            }
        }

        if (card != null) {
            int hairlineStrokePx = DesignTokens.dimenPx(ctx, R.dimen.ds_stroke_hairline);
            if (isCurrent) {
                if (tvCurrentBadge != null) tvCurrentBadge.setVisibility(VISIBLE);
                card.setStrokeColor(accent);
                card.setStrokeWidth(hairlineStrokePx);
                card.setCardElevation(5f * density);
                card.setCardBackgroundColor(DesignTokens.color(ctx, R.color.ds_accent_container));
            } else {
                card.setStrokeColor(DesignTokens.color(ctx, R.color.ds_border_subtle));
                card.setStrokeWidth(hairlineStrokePx);
                card.setCardElevation(2f * density);
                card.setCardBackgroundColor(DesignTokens.color(ctx, R.color.ds_bg_surface_elevated));
            }
            card.setClickable(false);
            card.setFocusable(false);
        }

        view.setClickable(false);
        view.setFocusable(false);
        return view;
    }

    private void onCardTapped(long nodeId) {
        if (listener == null || franchiseData == null || franchiseData.getNodes() == null) return;
        for (FranchiseResponse.NodeItem node : franchiseData.getNodes()) {
            if (node != null && node.getId() == nodeId) {
                listener.onNodeClick(node, nodeRelationsMap.get(nodeId));
                return;
            }
        }
    }

    private void selectBranchEdge(@NonNull FranchiseGraphLayoutEngine.EdgeLayout edge) {
        if (selectedEdge != null && selectedEdge.sourceId == edge.sourceId && selectedEdge.targetId == edge.targetId) {
            clearSelectionAndFilter();
            return;
        }
        boolean hadFilter = activeCategoryFilter != null;
        activeCategoryFilter = null;
        selectedNodeId = -1;
        selectedEdge = edge;
        highlightedNodeIds.clear();
        highlightedEdges.clear();

        // Collect full directed lineage through this edge (ancestors of source + edge + descendants of target)
        highlightedEdges.add(edge);
        highlightedNodeIds.add(edge.sourceId);
        highlightedNodeIds.add(edge.targetId);

        // Descendants forward
        List<Long> fwd = new ArrayList<>();
        fwd.add(edge.targetId);
        for (int i = 0; i < fwd.size(); i++) {
            long cur = fwd.get(i);
            for (FranchiseGraphLayoutEngine.EdgeLayout e : layoutResult.edges) {
                if (e.sourceId == cur) {
                    highlightedEdges.add(e);
                    if (highlightedNodeIds.add(e.targetId)) {
                        fwd.add(e.targetId);
                    }
                }
            }
        }

        // Ancestors backward
        List<Long> bwd = new ArrayList<>();
        bwd.add(edge.sourceId);
        for (int i = 0; i < bwd.size(); i++) {
            long cur = bwd.get(i);
            for (FranchiseGraphLayoutEngine.EdgeLayout e : layoutResult.edges) {
                if (e.targetId == cur) {
                    highlightedEdges.add(e);
                    if (highlightedNodeIds.add(e.sourceId)) {
                        bwd.add(e.sourceId);
                    }
                }
            }
        }

        updateCardHighlightAlphas();
        invalidate();
        if (hadFilter && filterStateListener != null) {
            filterStateListener.onFilterCleared();
        }
    }

    private void updateCardHighlightAlphas() {
        boolean active = isHighlightModeActive();
        for (Map.Entry<Long, View> entry : nodeViewsMap.entrySet()) {
            View v = entry.getValue();
            float targetAlpha = (!active || highlightedNodeIds.contains(entry.getKey())) ? 1.0f : 0.24f;
            v.animate().alpha(targetAlpha).setDuration(180).start();
        }
    }

    private boolean isHighlightModeActive() {
        return activeCategoryFilter != null || selectedEdge != null || selectedNodeId > 0;
    }

    private void setPressedNode(long nodeId) {
        if (pressedNodeId == nodeId) return;
        if (pressedNodeId > 0) {
            View prev = nodeViewsMap.get(pressedNodeId);
            if (prev != null && !isDraggingCard) {
                prev.animate().scaleX(1f).scaleY(1f).setDuration(110).start();
            }
        }
        pressedNodeId = nodeId;
        if (pressedNodeId > 0) {
            View next = nodeViewsMap.get(pressedNodeId);
            if (next != null) {
                next.animate().scaleX(0.975f).scaleY(0.975f).setDuration(90).start();
            }
        }
    }

    // ==================== Manual Long-Press Dragging ====================

    private void startCardDrag(long nodeId, float canvasX, float canvasY) {
        PointF pos = nodePositionsMap.get(nodeId);
        View card = nodeViewsMap.get(nodeId);
        if (pos == null || card == null) return;

        draggedNodeId = nodeId;
        isDraggingCard = true;
        dragOffsetX = canvasX - pos.x;
        dragOffsetY = canvasY - pos.y;

        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        card.bringToFront();
        card.animate().scaleX(1.04f).scaleY(1.04f).setDuration(130).start();
        if (card instanceof MaterialCardView) {
            ((MaterialCardView) card).setCardElevation(10f * density);
        }
    }

    private void updateCardDrag(float canvasX, float canvasY) {
        if (!isDraggingCard || draggedNodeId <= 0) return;
        PointF pos = nodePositionsMap.get(draggedNodeId);
        if (pos == null) return;

        float minCoord = 24f * density;
        pos.x = Math.max(minCoord, canvasX - dragOffsetX);
        pos.y = Math.max(layoutResult.headerCenterY + 28f * density, canvasY - dragOffsetY);

        // Clear stale precomputed bypass lanes on edges attached to the manually moved card
        for (FranchiseGraphLayoutEngine.EdgeLayout e : layoutResult.edges) {
            if (e.sourceId == draggedNodeId || e.targetId == draggedNodeId) {
                e.bypassLaneY = null;
                e.sameColumnBypass = false;
            }
        }

        if (pos.x + cardWidthPx + paddingXPx > contentWidth) {
            contentWidth = Math.round(pos.x + cardWidthPx + paddingXPx);
        }
        if (pos.y + cardHeightPx + paddingYPx > contentHeight) {
            contentHeight = Math.round(pos.y + cardHeightPx + paddingYPx);
        }

        updateViewPositionsAndBounds();
        invalidate();
    }

    private void endCardDrag() {
        if (!isDraggingCard) return;
        View card = nodeViewsMap.get(draggedNodeId);
        boolean isCurrent = franchiseData != null && draggedNodeId == franchiseData.getCurrentId();
        if (card != null) {
            card.animate().scaleX(1f).scaleY(1f).setDuration(150).start();
            if (card instanceof MaterialCardView) {
                ((MaterialCardView) card).setCardElevation((isCurrent ? 5f : 2f) * density);
            }
        }
        isDraggingCard = false;
        draggedNodeId = -1;
        clampScroll();
        invalidate();
    }

    // ==================== Layout & Drawing ====================

    private void updateViewPositionsAndBounds() {
        for (Map.Entry<Long, PointF> entry : nodePositionsMap.entrySet()) {
            long nodeId = entry.getKey();
            PointF pos = entry.getValue();
            View child = nodeViewsMap.get(nodeId);
            if (child != null && pos != null) {
                int left = Math.round(pos.x);
                int top = Math.round(pos.y);
                int right = left + cardWidthPx;
                int bottom = top + cardHeightPx;
                child.layout(left, top, right, bottom);
                RectF r = nodeBoundsMap.get(nodeId);
                if (r == null) {
                    nodeBoundsMap.put(nodeId, new RectF(left, top, right, bottom));
                } else {
                    r.set(left, top, right, bottom);
                }
            }
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int childW = MeasureSpec.makeMeasureSpec(cardWidthPx, MeasureSpec.EXACTLY);
        int childH = MeasureSpec.makeMeasureSpec(cardHeightPx, MeasureSpec.EXACTLY);
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).measure(childW, childH);
        }
        int measuredW = resolveSize(Math.round(contentWidth * scaleFactor), widthMeasureSpec);
        int measuredH = resolveSize(Math.round(contentHeight * scaleFactor), heightMeasureSpec);
        setMeasuredDimension(measuredW, measuredH);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        updateViewPositionsAndBounds();
    }

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        canvas.save();
        canvas.scale(scaleFactor, scaleFactor);

        // 1. Subtle architectural M3 dot-grid canvas backdrop (viewport-culled)
        drawDotGrid(canvas);

        // 2. Chronological column guides and year pills
        drawColumnHeadersAndGuides(canvas);

        // 3. Connection curves (two passes: dimmed/inactive first, highlighted on top)
        drawConnectionCurves(canvas);

        // 4. Native M3 CardViews
        super.dispatchDraw(canvas);

        // 4.5. TV D-Pad focus highlight ring around focused node card
        if (TvDeviceUtils.isTv(getContext()) && hasFocus() && focusedNodeId > 0) {
            PointF focusPos = nodePositionsMap.get(focusedNodeId);
            if (focusPos != null) {
                reusableRect.set(
                        focusPos.x - 4f * density,
                        focusPos.y - 4f * density,
                        focusPos.x + cardWidthPx + 4f * density,
                        focusPos.y + cardHeightPx + 4f * density
                );
                canvas.drawRoundRect(reusableRect, 16f * density, 16f * density, tvFocusPaint);
            }
        }

        // 5. Floating relation badges on actively highlighted curves (drawn crisp above curves)
        if (isHighlightModeActive()) {
            drawHighlightedEdgeBadges(canvas);
        }

        canvas.restore();
    }

    @Override
    protected void onFocusChanged(boolean gainFocus, int direction, @Nullable Rect previouslyFocusedRect) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
        if (TvDeviceUtils.isTv(getContext())) {
            if (gainFocus && focusedNodeId <= 0 && !nodePositionsMap.isEmpty()) {
                focusedNodeId = (layoutResult.focalNodeId > 0 && nodePositionsMap.containsKey(layoutResult.focalNodeId))
                        ? layoutResult.focalNodeId
                        : nodePositionsMap.keySet().iterator().next();
            }
            invalidate();
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (!TvDeviceUtils.isTv(getContext()) || nodePositionsMap.isEmpty()) {
            return super.onKeyDown(keyCode, event);
        }
        if (focusedNodeId <= 0 || !nodePositionsMap.containsKey(focusedNodeId)) {
            focusedNodeId = (layoutResult.focalNodeId > 0 && nodePositionsMap.containsKey(layoutResult.focalNodeId))
                    ? layoutResult.focalNodeId
                    : nodePositionsMap.keySet().iterator().next();
        }

        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (event.getRepeatCount() == 0 && focusedNodeId > 0) {
                    onCardTapped(focusedNodeId);
                }
                return true;

            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN: {
                long nextId = findNearestNodeInDirection(focusedNodeId, keyCode);
                if (nextId > 0) {
                    focusedNodeId = nextId;
                    centerOnNode(nextId, true, Math.max(scaleFactor, DEFAULT_READING_SCALE));
                    invalidate();
                    return true;
                }
                // На верхней/нижней границе графа отдаём фокус легенде или кнопкам зума
                return keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
            }

            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    private long findNearestNodeInDirection(long fromNodeId, int keyCode) {
        PointF fromPos = nodePositionsMap.get(fromNodeId);
        if (fromPos == null) return -1L;

        float fromCx = fromPos.x + cardWidthPx * 0.5f;
        float fromCy = fromPos.y + cardHeightPx * 0.5f;
        float minHorizontalDelta = cardWidthPx * 0.2f;
        float minVerticalDelta = cardHeightPx * 0.2f;

        long bestId = -1L;
        float bestScore = Float.MAX_VALUE;

        for (Map.Entry<Long, PointF> entry : nodePositionsMap.entrySet()) {
            long id = entry.getKey();
            if (id == fromNodeId) continue;
            PointF p = entry.getValue();
            if (p == null) continue;

            float dx = (p.x + cardWidthPx * 0.5f) - fromCx;
            float dy = (p.y + cardHeightPx * 0.5f) - fromCy;

            float primary;
            float perp;
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    primary = dx;
                    perp = Math.abs(dy);
                    if (primary <= minHorizontalDelta) continue;
                    break;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    primary = -dx;
                    perp = Math.abs(dy);
                    if (primary <= minHorizontalDelta) continue;
                    break;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    primary = dy;
                    perp = Math.abs(dx);
                    if (primary <= minVerticalDelta) continue;
                    break;
                case KeyEvent.KEYCODE_DPAD_UP:
                    primary = -dy;
                    perp = Math.abs(dx);
                    if (primary <= minVerticalDelta) continue;
                    break;
                default:
                    continue;
            }

            float score = primary + perp * 1.8f;
            if (score < bestScore) {
                bestScore = score;
                bestId = id;
            }
        }
        return bestId;
    }

    private void drawDotGrid(@NonNull Canvas canvas) {
        if (getWidth() <= 0 || getHeight() <= 0) return;

        // Adapt grid spacing across zoom levels so dots remain crisp and balanced from 25% to 200%
        float spacing = (scaleFactor < 0.55f) ? (48f * density) : (24f * density);
        float radius = (1.55f * density) / Math.max(0.35f, Math.min(1.35f, scaleFactor));

        float visLeft = getScrollX() / scaleFactor;
        float visTop = getScrollY() / scaleFactor;
        float visRight = (getScrollX() + getWidth()) / scaleFactor;
        float visBottom = (getScrollY() + getHeight()) / scaleFactor;

        float startX = (float) Math.floor(visLeft / spacing) * spacing;
        float startY = (float) Math.floor(visTop / spacing) * spacing;

        for (float x = startX; x <= visRight + spacing; x += spacing) {
            for (float y = startY; y <= visBottom + spacing; y += spacing) {
                canvas.drawCircle(x, y, radius, dotGridPaint);
            }
        }
    }

    private void drawColumnHeadersAndGuides(@NonNull Canvas canvas) {
        if (layoutResult.columns.isEmpty() || getHeight() <= 0) return;

        float headerY = layoutResult.headerCenterY;
        float pillHeight = 36f * density;
        float pillHalfH = pillHeight * 0.5f;
        float pillPadH = 14f * density;

        // Span vertical dashed column guide across the entire height, anchored to the 12dp dash cycle
        // so dashes stay completely steady while scrolling; year pill stays at its fixed headerY.
        float visTop = getScrollY() / scaleFactor;
        float visBottom = (getScrollY() + getHeight()) / scaleFactor;
        float dashCycle = 12f * density;
        float guideStartY = (float) Math.floor((visTop - dashCycle) / dashCycle) * dashCycle;
        float guideEndY = visBottom + dashCycle;

        // Keep dashed column guide crisp across all zoom levels and render via Path so HWUI honors DashPathEffect
        guideLinePaint.setStrokeWidth((1.25f * density) / Math.max(0.35f, Math.min(1.25f, scaleFactor)));

        Paint.FontMetrics fm = colPillTextPaint.getFontMetrics();
        float textBaselineOffset = -(fm.ascent + fm.descent) * 0.5f;

        for (FranchiseGraphLayoutEngine.ColumnHeader col : layoutResult.columns) {
            reusableEdgePath.reset();
            reusableEdgePath.moveTo(col.centerX, guideStartY);
            reusableEdgePath.lineTo(col.centerX, guideEndY);
            canvas.drawPath(reusableEdgePath, guideLinePaint);

            // Clean M3 year/era pill header drawn over the full-height guide
            float textW = colPillTextPaint.measureText(col.label);
            float pillHalfW = textW * 0.5f + pillPadH;
            reusableRect.set(
                    col.centerX - pillHalfW,
                    headerY - pillHalfH,
                    col.centerX + pillHalfW,
                    headerY + pillHalfH
            );
            canvas.drawRoundRect(reusableRect, pillHalfH, pillHalfH, colPillBgPaint);
            canvas.drawRoundRect(reusableRect, pillHalfH, pillHalfH, colPillStrokePaint);
            canvas.drawText(col.label, col.centerX, headerY + textBaselineOffset, colPillTextPaint);
        }
    }

    private void drawConnectionCurves(@NonNull Canvas canvas) {
        if (layoutResult.edges.isEmpty()) return;

        boolean highlightActive = isHighlightModeActive();

        // Pass 1: Non-highlighted (or all normal) edges
        for (FranchiseGraphLayoutEngine.EdgeLayout edge : layoutResult.edges) {
            boolean isActive = highlightActive && highlightedEdges.contains(edge);
            if (isActive) continue;

            if (!computeEdgeGeometry(edge, reusableGeom)) continue;
            Paint paint = highlightActive ? linePaintDimmed : getPaintForCategory(edge.category, edge.relation);
            drawSingleEdge(canvas, reusableGeom, paint, false, !highlightActive);
        }

        // Pass 2: Highlighted edges drawn crisply on top with M3 tonal glow
        if (highlightActive) {
            for (FranchiseGraphLayoutEngine.EdgeLayout edge : layoutResult.edges) {
                if (!highlightedEdges.contains(edge)) continue;
                if (!computeEdgeGeometry(edge, reusableGeom)) continue;
                Paint paint = getPaintForCategory(edge.category, edge.relation);
                drawSingleEdge(canvas, reusableGeom, paint, true, true);
            }
        }
    }

    private void drawSingleEdge(@NonNull Canvas canvas,
                                @NonNull EdgeGeometry geom,
                                @NonNull Paint paint,
                                boolean emphasized,
                                boolean drawHalo) {
        buildEdgePath(geom, reusableEdgePath);
        float origStroke = paint.getStrokeWidth();
        float strokeWidth = emphasized ? (origStroke * 1.38f) : origStroke;

        // Soft surface halo prevents visual collision where curves cross
        if (drawHalo) {
            edgeHaloPaint.setStrokeWidth(strokeWidth + 3.2f * density);
            canvas.drawPath(reusableEdgePath, edgeHaloPaint);
        }

        // Subtle M3 glow behind highlighted path
        if (emphasized) {
            edgeGlowPaint.setColor(DesignTokens.withAlpha(paint.getColor(), 0.20f));
            edgeGlowPaint.setStrokeWidth(strokeWidth * 2.9f);
            canvas.drawPath(reusableEdgePath, edgeGlowPaint);
            paint.setStrokeWidth(strokeWidth);
        }

        canvas.drawPath(reusableEdgePath, paint);

        // Source socket port dot (outer surface ring + inner colored dot)
        float dotR = emphasized ? (4.0f * density) : (3.0f * density);
        canvas.drawCircle(geom.startX, geom.startY, dotR + 1.4f * density, portOuterPaint);
        portInnerPaint.setColor(paint.getColor());
        canvas.drawCircle(geom.startX, geom.startY, dotR, portInnerPaint);

        // Sleek dart arrowhead docked cleanly at target port
        drawDartArrowHead(canvas, geom, paint.getColor(), emphasized);

        if (emphasized) {
            paint.setStrokeWidth(origStroke);
        }
    }

    private void drawDartArrowHead(@NonNull Canvas canvas,
                                   @NonNull EdgeGeometry geom,
                                   @ColorInt int color,
                                   boolean emphasized) {
        float arrowLen = (emphasized ? 9.5f : 7.8f) * density;
        float arrowHalfW = arrowLen * 0.56f;

        float vx = geom.endX - geom.lastCtrlX;
        float vy = geom.endY - geom.lastCtrlY;
        float len = (float) Math.hypot(vx, vy);
        if (len < 0.001f) {
            vx = 1f;
            vy = 0f;
            len = 1f;
        }
        float ux = vx / len;
        float uy = vy / len;
        float nx = -uy;
        float ny = ux;

        float tipX = geom.endX;
        float tipY = geom.endY;
        float backX = tipX - ux * arrowLen;
        float backY = tipY - uy * arrowLen;
        float notchX = tipX - ux * (arrowLen * 0.72f);
        float notchY = tipY - uy * (arrowLen * 0.72f);

        reusableArrowPath.reset();
        reusableArrowPath.moveTo(tipX, tipY);
        reusableArrowPath.lineTo(backX + nx * arrowHalfW, backY + ny * arrowHalfW);
        reusableArrowPath.lineTo(notchX, notchY);
        reusableArrowPath.lineTo(backX - nx * arrowHalfW, backY - ny * arrowHalfW);
        reusableArrowPath.close();

        arrowFillPaint.setColor(color);
        canvas.drawPath(reusableArrowPath, arrowFillPaint);
    }

    private void drawHighlightedEdgeBadges(@NonNull Canvas canvas) {
        Paint.FontMetrics fm = badgeTextPaint.getFontMetrics();
        float baselineOffset = -(fm.ascent + fm.descent) * 0.5f;
        float pillH = 20f * density;
        float halfH = pillH * 0.5f;
        float padH = 7f * density;

        for (FranchiseGraphLayoutEngine.EdgeLayout edge : highlightedEdges) {
            if (!computeEdgeGeometry(edge, reusableGeom)) continue;
            String label = FranchiseGraphLayoutEngine.getRelationShortLabel(edge.relation);
            int color = getCategoryColor(getContext(), edge.category);

            float textW = badgeTextPaint.measureText(label);
            float halfW = textW * 0.5f + padH;
            reusableRect.set(
                    reusableGeom.midX - halfW,
                    reusableGeom.midY - halfH,
                    reusableGeom.midX + halfW,
                    reusableGeom.midY + halfH
            );

            badgeStrokePaint.setColor(DesignTokens.withAlpha(color, 0.55f));
            badgeTextPaint.setColor(color);

            canvas.drawRoundRect(reusableRect, halfH, halfH, badgeBgPaint);
            canvas.drawRoundRect(reusableRect, halfH, halfH, badgeStrokePaint);
            canvas.drawText(label, reusableGeom.midX, reusableGeom.midY + baselineOffset, badgeTextPaint);
        }
    }

    // ==================== Smart Edge Geometry & Hit Testing ====================

    private static final class EdgeGeometry {
        boolean isBypassTwoSegment;
        float startX, startY;
        float c1x, c1y, c2x, c2y;
        float midX, midY;
        float c3x, c3y, c4x, c4y;
        float endX, endY;
        float lastCtrlX, lastCtrlY;
    }

    private boolean computeEdgeGeometry(@NonNull FranchiseGraphLayoutEngine.EdgeLayout edge,
                                        @NonNull EdgeGeometry out) {
        RectF src = nodeBoundsMap.get(edge.sourceId);
        RectF dst = nodeBoundsMap.get(edge.targetId);
        if (src == null || dst == null) return false;

        float srcPortY = computePortY(src, edge.sourcePortIndex, edge.sourcePortCount);
        float dstPortY = computePortY(dst, edge.targetPortIndex, edge.targetPortCount);
        float dx = dst.centerX() - src.centerX();
        float dy = dst.centerY() - src.centerY();

        // Case 1: Long-span edge arching cleanly above/below obstructing intermediate cards
        if (edge.bypassLaneY != null && dx > cardWidthPx * 0.6f) {
            float laneY = edge.bypassLaneY;
            out.isBypassTwoSegment = true;
            out.startX = src.right;
            out.startY = srcPortY;
            out.endX = dst.left;
            out.endY = dstPortY;
            out.midX = (out.startX + out.endX) * 0.5f;
            out.midY = laneY;

            float leg1 = Math.max(36f * density, (out.midX - out.startX) * 0.55f);
            out.c1x = out.startX + leg1 * 0.55f;
            out.c1y = out.startY;
            out.c2x = out.startX + leg1 * 0.72f;
            out.c2y = laneY;

            float leg2 = Math.max(36f * density, (out.endX - out.midX) * 0.55f);
            out.c3x = out.endX - leg2 * 0.72f;
            out.c3y = laneY;
            out.c4x = out.endX - leg2 * 0.55f;
            out.c4y = out.endY;

            out.lastCtrlX = out.c4x;
            out.lastCtrlY = out.c4y;
            return true;
        }

        out.isBypassTwoSegment = false;

        // Case 2: Same-column non-adjacent edge -> clean right-gutter C-curve
        if (edge.sameColumnBypass && Math.abs(dx) < cardWidthPx * 0.5f) {
            out.startX = src.right;
            out.startY = srcPortY;
            out.endX = dst.right;
            out.endY = dstPortY;
            float arch = Math.min(72f * density, Math.max(44f * density, columnGapPx * 0.52f));
            out.c1x = out.startX + arch;
            out.c1y = out.startY;
            out.c2x = out.endX + arch;
            out.c2y = out.endY;
            out.lastCtrlX = out.c2x;
            out.lastCtrlY = out.c2y;
            computeCubicMidpoint(out);
            return true;
        }

        // Case 3: Standard left-to-right chronological flow (source.right -> target.left)
        if (dx > cardWidthPx * 0.35f) {
            out.startX = src.right;
            out.startY = srcPortY;
            out.endX = dst.left;
            out.endY = dstPortY;
            float lead = Math.max(36f * density, Math.min(130f * density, (out.endX - out.startX) * 0.48f));
            out.c1x = out.startX + lead;
            out.c1y = out.startY;
            out.c2x = out.endX - lead;
            out.c2y = out.endY;
            out.lastCtrlX = out.c2x;
            out.lastCtrlY = out.c2y;
            computeCubicMidpoint(out);
            return true;
        }

        // Case 4: Right-to-left (only if manually dragged left of source)
        if (dx < -cardWidthPx * 0.35f) {
            out.startX = src.left;
            out.startY = srcPortY;
            out.endX = dst.right;
            out.endY = dstPortY;
            float lead = Math.max(36f * density, Math.min(130f * density, (out.startX - out.endX) * 0.48f));
            out.c1x = out.startX - lead;
            out.c1y = out.startY;
            out.c2x = out.endX + lead;
            out.c2y = out.endY;
            out.lastCtrlX = out.c2x;
            out.lastCtrlY = out.c2y;
            computeCubicMidpoint(out);
            return true;
        }

        // Case 5: Vertical same-column adjacent edge
        out.startX = src.centerX();
        out.endX = dst.centerX();
        if (dy >= 0f) {
            out.startY = src.bottom;
            out.endY = dst.top;
            float lead = Math.max(24f * density, (out.endY - out.startY) * 0.45f);
            out.c1x = out.startX;
            out.c1y = out.startY + lead;
            out.c2x = out.endX;
            out.c2y = out.endY - lead;
        } else {
            out.startY = src.top;
            out.endY = dst.bottom;
            float lead = Math.max(24f * density, (out.startY - out.endY) * 0.45f);
            out.c1x = out.startX;
            out.c1y = out.startY - lead;
            out.c2x = out.endX;
            out.c2y = out.endY + lead;
        }
        out.lastCtrlX = out.c2x;
        out.lastCtrlY = out.c2y;
        computeCubicMidpoint(out);
        return true;
    }

    private float computePortY(@NonNull RectF rect, int portIndex, int portCount) {
        if (portCount <= 1) return rect.centerY();
        float span = rect.height() * 0.52f;
        float topY = rect.centerY() - span * 0.5f;
        float ratio = (float) portIndex / (portCount - 1);
        return topY + span * ratio;
    }

    private void computeCubicMidpoint(@NonNull EdgeGeometry g) {
        g.midX = 0.125f * g.startX + 0.375f * g.c1x + 0.375f * g.c2x + 0.125f * g.endX;
        g.midY = 0.125f * g.startY + 0.375f * g.c1y + 0.375f * g.c2y + 0.125f * g.endY;
    }

    private void buildEdgePath(@NonNull EdgeGeometry g, @NonNull Path path) {
        path.reset();
        path.moveTo(g.startX, g.startY);
        if (g.isBypassTwoSegment) {
            path.cubicTo(g.c1x, g.c1y, g.c2x, g.c2y, g.midX, g.midY);
            path.cubicTo(g.c3x, g.c3y, g.c4x, g.c4y, g.endX, g.endY);
        } else {
            path.cubicTo(g.c1x, g.c1y, g.c2x, g.c2y, g.endX, g.endY);
        }
    }

    @Nullable
    private FranchiseGraphLayoutEngine.EdgeLayout findEdgeAt(float canvasX, float canvasY) {
        if (layoutResult.edges.isEmpty()) return null;
        float effectiveScale = Math.max(0.30f, Math.min(1.5f, scaleFactor));
        float bestDist = (22f * density) / effectiveScale;
        FranchiseGraphLayoutEngine.EdgeLayout best = null;

        for (FranchiseGraphLayoutEngine.EdgeLayout edge : layoutResult.edges) {
            if (!computeEdgeGeometry(edge, reusableGeom)) continue;
            float dist;
            if (reusableGeom.isBypassTwoSegment) {
                float d1 = minDistanceToCubic(canvasX, canvasY,
                        reusableGeom.startX, reusableGeom.startY,
                        reusableGeom.c1x, reusableGeom.c1y,
                        reusableGeom.c2x, reusableGeom.c2y,
                        reusableGeom.midX, reusableGeom.midY);
                float d2 = minDistanceToCubic(canvasX, canvasY,
                        reusableGeom.midX, reusableGeom.midY,
                        reusableGeom.c3x, reusableGeom.c3y,
                        reusableGeom.c4x, reusableGeom.c4y,
                        reusableGeom.endX, reusableGeom.endY);
                dist = Math.min(d1, d2);
            } else {
                dist = minDistanceToCubic(canvasX, canvasY,
                        reusableGeom.startX, reusableGeom.startY,
                        reusableGeom.c1x, reusableGeom.c1y,
                        reusableGeom.c2x, reusableGeom.c2y,
                        reusableGeom.endX, reusableGeom.endY);
            }
            if (dist < bestDist) {
                bestDist = dist;
                best = edge;
            }
        }
        return best;
    }

    private static float minDistanceToCubic(float px, float py,
                                            float x0, float y0, float c1x, float c1y,
                                            float c2x, float c2y, float x3, float y3) {
        float minD = Float.MAX_VALUE;
        float prevX = x0;
        float prevY = y0;
        final int steps = 16;
        for (int i = 1; i <= steps; i++) {
            float t = (float) i / steps;
            float u = 1f - t;
            float x = u * u * u * x0 + 3f * u * u * t * c1x + 3f * u * t * t * c2x + t * t * t * x3;
            float y = u * u * u * y0 + 3f * u * u * t * c1y + 3f * u * t * t * c2y + t * t * t * y3;
            float d = distanceToSegment(px, py, prevX, prevY, x, y);
            if (d < minD) minD = d;
            prevX = x;
            prevY = y;
        }
        return minD;
    }

    private static float distanceToSegment(float px, float py, float x1, float y1, float x2, float y2) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        float lenSq = dx * dx + dy * dy;
        if (lenSq == 0f) return (float) Math.hypot(px - x1, py - y1);
        float t = Math.max(0f, Math.min(1f, ((px - x1) * dx + (py - y1) * dy) / lenSq));
        return (float) Math.hypot(px - (x1 + t * dx), py - (y1 + t * dy));
    }

    private long findNodeAt(float canvasX, float canvasY) {
        for (Map.Entry<Long, RectF> entry : nodeBoundsMap.entrySet()) {
            RectF b = entry.getValue();
            if (b != null && b.contains(canvasX, canvasY)) {
                return entry.getKey();
            }
        }
        return -1L;
    }

    // ==================== Colors & Paints Lookup ====================

    private Paint getPaintForCategory(@NonNull String category, @NonNull String relation) {
        switch (category) {
            case FranchiseGraphLayoutEngine.CATEGORY_SEQUEL:
                if ("parent_story".equals(relation) || "full_story".equals(relation)) {
                    return linePaintMain;
                }
                return linePaintSequel;
            case FranchiseGraphLayoutEngine.CATEGORY_SIDE:
                return linePaintSide;
            case FranchiseGraphLayoutEngine.CATEGORY_ALTERNATIVE:
                return linePaintAlternative;
            case FranchiseGraphLayoutEngine.CATEGORY_SUMMARY:
                return linePaintSummary;
            default:
                return linePaintDefault;
        }
    }

    @ColorInt
    private static int getCategoryColor(@NonNull Context context, @NonNull String category) {
        switch (category) {
            case FranchiseGraphLayoutEngine.CATEGORY_SEQUEL:
                return DesignTokens.color(context, R.color.ds_graph_sequel);
            case FranchiseGraphLayoutEngine.CATEGORY_SIDE:
                return DesignTokens.color(context, R.color.ds_graph_side);
            case FranchiseGraphLayoutEngine.CATEGORY_ALTERNATIVE:
                return DesignTokens.color(context, R.color.ds_graph_alternative);
            case FranchiseGraphLayoutEngine.CATEGORY_SUMMARY:
                return DesignTokens.color(context, R.color.ds_graph_summary);
            default:
                return DesignTokens.color(context, R.color.ds_graph_default);
        }
    }

    // ==================== Touch & Scroll Lifecycle ====================

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        return true;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (getParent() != null) {
            getParent().requestDisallowInterceptTouchEvent(true);
        }

        int action = ev.getActionMasked();

        if (action == MotionEvent.ACTION_DOWN) {
            wasMultiTouch = false;
        }

        if (ev.getPointerCount() > 1 || action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
            wasMultiTouch = true;
            setPressedNode(-1);
            if (isDraggingCard) {
                endCardDrag();
            }
        }

        scaleGestureDetector.onTouchEvent(ev);
        if (scaleGestureDetector.isInProgress() || ev.getPointerCount() > 1) {
            return true;
        }

        if (wasMultiTouch) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                wasMultiTouch = false;
                clampScroll();
            }
            return true;
        }

        if (isDraggingCard) {
            float canvasX = (ev.getX() + getScrollX()) / scaleFactor;
            float canvasY = (ev.getY() + getScrollY()) / scaleFactor;
            if (action == MotionEvent.ACTION_MOVE) {
                updateCardDrag(canvasX, canvasY);
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                endCardDrag();
            }
            return true;
        }

        boolean handled = gestureDetector.onTouchEvent(ev);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            setPressedNode(-1);
            clampScroll();
        }
        return handled || true;
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.getCurrX(), scroller.getCurrY());
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelCameraAnimation();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        clampScroll();
    }

    private void clampScroll() {
        int clampedX = Math.max(getMinScrollX(), Math.min(getScrollX(), getMaxScrollX()));
        int clampedY = Math.max(getMinScrollY(), Math.min(getScrollY(), getMaxScrollY()));
        if (clampedX != getScrollX() || clampedY != getScrollY()) {
            scrollTo(clampedX, clampedY);
        }
    }

    private int getMinScrollForDimension(int contentSize, float scale, int viewSize) {
        int scaled = Math.round(contentSize * scale);
        if (viewSize > 0 && scaled < viewSize) {
            return Math.round((scaled - viewSize) * 0.5f);
        }
        return 0;
    }

    private int getMaxScrollForDimension(int contentSize, float scale, int viewSize) {
        int scaled = Math.round(contentSize * scale);
        if (viewSize > 0 && scaled < viewSize) {
            return Math.round((scaled - viewSize) * 0.5f);
        }
        return Math.max(0, scaled - viewSize);
    }

    private int getMinScrollX() {
        return getMinScrollForDimension(contentWidth, scaleFactor, getWidth());
    }

    private int getMinScrollY() {
        return getMinScrollForDimension(contentHeight, scaleFactor, getHeight());
    }

    private int getMaxScrollX() {
        return getMaxScrollForDimension(contentWidth, scaleFactor, getWidth());
    }

    private int getMaxScrollY() {
        return getMaxScrollForDimension(contentHeight, scaleFactor, getHeight());
    }
}
