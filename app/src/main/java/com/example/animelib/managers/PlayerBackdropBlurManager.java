package com.example.animelib.managers;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.RecyclerView;

import com.example.animelib.R;
import com.example.animelib.ui.views.AmbientLightView;
import com.example.animelib.ui.views.FrostedGlassDrawable;
import com.example.animelib.util.DesignTokens;
import com.example.animelib.util.ThemeUtils;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Централизованный высокопроизводительный движок активного матового стекла
 * (зернистое размытие реального видеопотока в реальном времени) для HUD-элементов плеера.
 *
 * Архитектура оптимизации:
 * 1. Единый общий захват кадра 128x72 (~36 КБ), разделяемый с AmbientLightManager по SurfaceTexture
 *    timestamp (максимум 1 GPU->CPU readback на видеокадр вместо 2).
 * 2. Кэшированный 3-слотовый кольцевой буфер 192x108 с предсозданными BitmapShader (0 аллокаций шейдеров).
 * 3. CPU box-blur и темпоральная стабилизация вынесены на выделенный фоновый поток (UI-поток свободен).
 * 4. Единый проход по иерархии родителей на каждый VSYNC вместо 3 отдельных обходов.
 * 5. Корректная работа с Android 15+ ARR/VRR (NO_PREFERENCE в простое, HIGH при жестах).
 */
public class PlayerBackdropBlurManager {

    public static final int BLUR_WIDTH = 128;
    public static final int BLUR_HEIGHT = 72;
    public static final int COMPOSITE_WIDTH = 192;
    public static final int COMPOSITE_HEIGHT = 108;

    private static final int COMPOSITE_RING_SIZE = 3;
    private static final int BLUR_RADIUS = 2;
    private static final int BLUR_DIV = BLUR_RADIUS * 2 + 1; // 5
    private static final int BLUR_INV_DIV = 13108; // ceil(65536 / 5) -> exact [0..255]
    private static final int GRAIN_SIZE = 128;
    private static final long MIN_CAPTURE_INTERVAL_MS = 42L; // ~24 FPS (matches 23.976 FPS anime)
    private static final long SHARED_CAPTURE_FRESH_WINDOW_MS = 14L;

    // Флаги состояния host View (результат единого прохода по родителям)
    private static final int HOST_STATE_INVISIBLE = 0;
    private static final int HOST_STATE_VISIBLE_HW_LAYER = 1;
    private static final int HOST_STATE_VISIBLE_ACTIVE = 2;

    // Предвычисленные координаты для быстрого 2x2 даунсэмплинга 128x72 -> 48x27 (общий кадр для AmbientLight)
    private static final int AMBIENT_W = 48;
    private static final int AMBIENT_H = 27;
    private static final int[] AMBIENT_SRC_X = new int[AMBIENT_W];
    private static final int[] AMBIENT_SRC_Y = new int[AMBIENT_H];
    static {
        for (int x = 0; x < AMBIENT_W; x++) {
            int sx = (int) (((x + 0.5f) * BLUR_WIDTH) / AMBIENT_W) - 1;
            AMBIENT_SRC_X[x] = Math.max(0, Math.min(BLUR_WIDTH - 2, sx));
        }
        for (int y = 0; y < AMBIENT_H; y++) {
            int sy = (int) (((y + 0.5f) * BLUR_HEIGHT) / AMBIENT_H) - 1;
            AMBIENT_SRC_Y[y] = Math.max(0, Math.min(BLUR_HEIGHT - 2, sy));
        }
    }

    private static volatile Bitmap sSharedGrainBitmap;

    private final Context context;
    private final PlayerView playerView;
    private final float density;

    @Nullable
    private AmbientLightView ambientLightView;

    private Bitmap sampleBitmap;
    private Bitmap blurredBitmap;
    private final Bitmap[] compositeBitmaps = new Bitmap[COMPOSITE_RING_SIZE];
    private final Canvas[] compositeCanvases = new Canvas[COMPOSITE_RING_SIZE];
    private final BitmapShader[] compositeShaders = new BitmapShader[COMPOSITE_RING_SIZE];
    private int frontCompositeIndex = 0;
    @Nullable
    private BitmapShader sharedCompositeShader;
    private final Paint compositeVideoPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF tmpVideoDstRect = new RectF();

    // Буферы UI-потока (захват и синхронный первый кадр)
    private final int[] uiRawPixels;
    private final int[] uiSyncBufB;
    private final int[] uiUploadPixels;

    // Фоновый поток размытия + double-buffered обмен с UI-потоком без гонок
    private final Object blurLock = new Object();
    private final int[] pendingRawPixels;
    private final int[] workerBufA;
    private final int[] workerBufB;
    private final int[] workerStabilized;
    private final int[] completedBlurPixels;
    private boolean hasPendingBlurWork = false;
    private boolean blurWorkerScheduled = false;
    private boolean hasCompletedBlur = false;
    private boolean workerHasStabilized = false;
    private int blurResetGen = 0;
    private int pendingWorkGen = 0;
    private int completedBlurGen = -1;
    private boolean pendingSnapImmediate = false;
    private final ExecutorService blurExecutor;
    private final Runnable blurWorkerRunnable;

    // Общий кэш сырого кадра 128x72 для разделения с AmbientLightManager (1 readback на кадр)
    private long sharedRawSurfaceTs = Long.MIN_VALUE;
    private long sharedRawCaptureUptimeMs = 0L;
    private boolean hasSharedRawPixels = false;

    private final List<WeakReference<FrostedGlassDrawable>> targets = new ArrayList<>();
    private final ArrayList<FrostedGlassDrawable> reusableVisibleTargets = new ArrayList<>(16);
    private final float[] reusableTargetScalesX = new float[64];
    private final float[] reusableTargetScalesY = new float[64];
    private final float[] tmpHostScale = new float[2];
    private final int[] tmpVideoLoc = new int[2];

    private TextureView cachedTextureView;
    private long lastSurfaceTimestamp = Long.MIN_VALUE;
    private long lastCaptureUptimeMs = 0L;
    private long frameGeneration = 0L;
    private boolean hasCapturedFrame = false;
    private boolean hasCompositeFrame = false;

    private float videoScreenX = 0f;
    private float videoScreenY = 0f;
    private float videoScreenW = 0f;
    private float videoScreenH = 0f;

    private float backdropScreenX = 0f;
    private float backdropScreenY = 0f;
    private float backdropScreenW = 0f;
    private float backdropScreenH = 0f;

    // Последнее скомпозированное состояние (для избежания лишних перерисовок буфера)
    private long lastComposedAmbientGen = -1L;
    private float lastComposedAmbientAlpha = -1f;
    private float lastComposedVideoX = Float.NaN;
    private float lastComposedVideoY = Float.NaN;
    private float lastComposedVideoW = Float.NaN;
    private float lastComposedVideoH = Float.NaN;
    private float lastComposedBackdropX = Float.NaN;
    private float lastComposedBackdropY = Float.NaN;
    private float lastComposedBackdropW = Float.NaN;
    private float lastComposedBackdropH = Float.NaN;

    private boolean isEnabled;
    private boolean isLoopRunning = false;
    private boolean isPaused = false;
    private boolean isReleased = false;
    private boolean forceNextCapture = true;
    private boolean isCarouselScrolling = false;
    private boolean isVerticalDragging = false;
    @Nullable
    private WeakReference<RecyclerView> attachedScrollRvRef;
    @Nullable
    private RecyclerView.OnScrollListener scrollListener;

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!isEnabled || !isLoopRunning || isPaused || isReleased) {
                isLoopRunning = false;
                return;
            }

            reusableVisibleTargets.clear();
            boolean anyVisible = false;
            Iterator<WeakReference<FrostedGlassDrawable>> it = targets.iterator();
            while (it.hasNext()) {
                FrostedGlassDrawable drawable = it.next().get();
                if (drawable == null) {
                    it.remove();
                    continue;
                }
                View host = drawable.getHostView();
                if (host == null) {
                    it.remove();
                    continue;
                }
                // Единый проход по цепочке родителей: видимость + HW layer + итоговый scale
                int state = inspectHostViewState(host, tmpHostScale);
                if (state != HOST_STATE_INVISIBLE) {
                    anyVisible = true;
                    if (state == HOST_STATE_VISIBLE_ACTIVE) {
                        int idx = reusableVisibleTargets.size();
                        reusableVisibleTargets.add(drawable);
                        if (idx < reusableTargetScalesX.length) {
                            reusableTargetScalesX[idx] = tmpHostScale[0];
                            reusableTargetScalesY[idx] = tmpHostScale[1];
                        }
                    }
                }
            }

            if (!anyVisible) {
                reusableVisibleTargets.clear();
                isLoopRunning = false;
                return;
            }

            if (!reusableVisibleTargets.isEmpty()) {
                updateVideoBounds();
                boolean blurReady = consumeCompletedBlurIfReady();
                boolean syncCaptured = captureAndBlurIfNeeded(false);
                boolean videoUpdated = blurReady || syncCaptured;
                boolean compositeUpdated = composeUnifiedBackdropIfNeeded(videoUpdated);

                for (int i = 0, size = reusableVisibleTargets.size(); i < size; i++) {
                    FrostedGlassDrawable drawable = reusableVisibleTargets.get(i);
                    View host = drawable.getHostView();
                    if (host != null) {
                        if (compositeUpdated) {
                            host.invalidate();
                        } else if (i < reusableTargetScalesX.length) {
                            if (drawable.hasGeometryChangedOnScreen(
                                    backdropScreenX, backdropScreenY, backdropScreenW, backdropScreenH,
                                    reusableTargetScalesX[i], reusableTargetScalesY[i])) {
                                host.invalidate();
                            }
                        } else if (drawable.hasGeometryChangedOnScreen(
                                backdropScreenX, backdropScreenY, backdropScreenW, backdropScreenH)) {
                            host.invalidate();
                        }
                    }
                }
                reusableVisibleTargets.clear();
            }

            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    public PlayerBackdropBlurManager(@NonNull Context context, @NonNull PlayerView playerView) {
        this.context = context.getApplicationContext();
        this.playerView = playerView;
        this.density = context.getResources().getDisplayMetrics().density;
        this.isEnabled = ThemeUtils.isFrostedGlassEnabled(this.context);

        int pixelCount = BLUR_WIDTH * BLUR_HEIGHT;
        this.uiRawPixels = new int[pixelCount];
        this.uiSyncBufB = new int[pixelCount];
        this.uiUploadPixels = new int[pixelCount];
        this.pendingRawPixels = new int[pixelCount];
        this.workerBufA = new int[pixelCount];
        this.workerBufB = new int[pixelCount];
        this.workerStabilized = new int[pixelCount];
        this.completedBlurPixels = new int[pixelCount];

        this.sampleBitmap = Bitmap.createBitmap(BLUR_WIDTH, BLUR_HEIGHT, Bitmap.Config.ARGB_8888);
        this.blurredBitmap = Bitmap.createBitmap(BLUR_WIDTH, BLUR_HEIGHT, Bitmap.Config.ARGB_8888);
        for (int i = 0; i < COMPOSITE_RING_SIZE; i++) {
            this.compositeBitmaps[i] = Bitmap.createBitmap(COMPOSITE_WIDTH, COMPOSITE_HEIGHT, Bitmap.Config.ARGB_8888);
            this.compositeCanvases[i] = new Canvas(this.compositeBitmaps[i]);
            this.compositeShaders[i] = new BitmapShader(this.compositeBitmaps[i], Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        }

        this.blurExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(() -> {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
                r.run();
            }, "BackdropBlurWorker");
            t.setDaemon(true);
            return t;
        });
        this.blurWorkerRunnable = this::runBlurWorkerLoop;

        ensureSharedGrainBitmap();
    }

    /**
     * Подключает View фоновой подсветки (AmbientLightView), чтобы матовое стекло
     * над областями подсветки (letterbox/pillarbox) брало точные цвета и затухание подсветки,
     * а не растягивало крайний пиксель видео.
     */
    public void setAmbientLightView(@Nullable AmbientLightView ambientView) {
        if (this.ambientLightView == ambientView) return;
        if (this.ambientLightView != null) {
            this.ambientLightView.setOnContentUpdatedListener(null);
        }
        this.ambientLightView = ambientView;
        this.lastComposedAmbientGen = -1L;
        this.lastComposedAmbientAlpha = -1f;
        if (ambientView != null && !isReleased) {
            ambientView.setOnContentUpdatedListener(this::onAmbientContentUpdated);
        }
        if (!isPaused && !isReleased && isEnabled) {
            ensureLoopStarted();
        }
    }

    public boolean isEnabled() {
        return isEnabled && !isReleased;
    }

    public void setEnabled(boolean enabled) {
        if (isReleased || this.isEnabled == enabled) return;
        this.isEnabled = enabled;
        if (!enabled) {
            stopLoop();
            resetBlurStabilization();
            hasCapturedFrame = false;
            hasCompositeFrame = false;
            sharedCompositeShader = null;
            lastSurfaceTimestamp = Long.MIN_VALUE;
            lastComposedAmbientGen = -1L;
            lastComposedAmbientAlpha = -1f;
            invalidateAllTargets();
        } else {
            forceNextCapture = true;
            resetBlurStabilization();
            lastComposedAmbientGen = -1L;
            lastComposedAmbientAlpha = -1f;
            updateVideoBounds();
            if (!isPaused) {
                boolean captured = captureAndBlurIfNeeded(true);
                composeUnifiedBackdropIfNeeded(captured);
                invalidateAllTargets();
                if (hasAnyVisibleTarget()) {
                    ensureLoopStarted();
                }
            } else {
                invalidateAllTargets();
            }
        }
    }

    private void onAmbientContentUpdated() {
        if (!isEnabled || isPaused || isReleased) {
            return;
        }
        // Не делаем немедленный invalidateVisibleTargets() здесь — doFrame() скомпозитит
        // видео + подсветку за один проход VSYNC и перерисует видимые плашки ровно 1 раз.
        if (hasAnyVisibleTarget()) {
            ensureLoopStarted();
        }
    }

    public void setVerticalDragActive(boolean active) {
        if (this.isVerticalDragging == active) return;
        this.isVerticalDragging = active;
        if (isEnabled && !isPaused && !isReleased) {
            ensureLoopStarted();
        }
    }

    private void stopLoop() {
        if (isLoopRunning) {
            Choreographer.getInstance().removeFrameCallback(frameCallback);
            isLoopRunning = false;
        }
    }

    public static void applyVrrNoPreference(@Nullable View view) {
        if (view != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            view.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE);
        }
    }

    public static void setPreferredHighFrameRate(@Nullable View view, boolean high) {
        if (view != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            view.setRequestedFrameRate(high
                    ? View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
                    : View.REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE);
        }
    }

    private boolean hasAnyVisibleTarget() {
        for (int i = targets.size() - 1; i >= 0; i--) {
            FrostedGlassDrawable drawable = targets.get(i).get();
            if (drawable == null) {
                targets.remove(i);
                continue;
            }
            View host = drawable.getHostView();
            if (host != null && isViewEffectivelyVisible(host)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Применяет активное матовое зернистое стекло в форме капсулы (pill, radius = h/2),
     * аккуратно сохраняя текущие padding вьюшки.
     */
    public void applyPillGlass(@Nullable View view) {
        applyStaticGlass(view, 0f, true);
    }

    /**
     * Применяет активное матовое зернистое стекло с заданным скруглением углов в dp.
     */
    public void applyRoundedGlass(@Nullable View view, float cornerRadiusDp) {
        applyStaticGlass(view, cornerRadiusDp, false);
    }

    private void applyStaticGlass(@Nullable View view, float cornerRadiusDp, boolean isPill) {
        if (view == null || isReleased) return;
        applyVrrNoPreference(view);
        Object existing = view.getTag(R.id.tag_frosted_glass_drawable);
        if (existing instanceof FrostedGlassDrawable) {
            return;
        }
        int padL = view.getPaddingLeft();
        int padT = view.getPaddingTop();
        int padR = view.getPaddingRight();
        int padB = view.getPaddingBottom();

        FrostedGlassDrawable drawable = new FrostedGlassDrawable(
                view, this, dpToPx(cornerRadiusDp), isPill, false);
        registerTarget(drawable);
        view.setTag(R.id.tag_frosted_glass_drawable, drawable);
        view.setBackground(drawable);
        ViewCompat.setBackgroundTintList(view, null);
        view.setPadding(padL, padT, padR, padB);
    }

    /**
     * Применяет активное матовое зернистое стекло в форме капсулы (pill, radius = h/2)
     * с Material Ripple (например, для кнопки пропуска сегментов).
     */
    public void applyInteractivePillGlass(@Nullable View view) {
        applyOrUpdateInteractiveGlass(view, 0f, true, false);
    }

    /**
     * Применяет или обновляет состояние (normal / selected) интерактивного матового стекла
     * с Material Ripple (для горизонтальных чипов серий и кнопки поиска в ландшафте).
     * При повторном вызове на той же View не создаёт новых объектов (0 аллокаций при скролле).
     */
    public void applyOrUpdateInteractiveGlass(@Nullable View view, float cornerRadiusDp, boolean selected) {
        applyOrUpdateInteractiveGlass(view, cornerRadiusDp, false, selected);
    }

    private void applyOrUpdateInteractiveGlass(@Nullable View view, float cornerRadiusDp, boolean isPill, boolean selected) {
        if (view == null || isReleased) return;
        applyVrrNoPreference(view);

        Object existingGlass = view.getTag(R.id.tag_frosted_glass_drawable);
        Object existingRipple = view.getTag(R.id.tag_frosted_glass_ripple);
        if (existingGlass instanceof FrostedGlassDrawable && existingRipple instanceof RippleDrawable) {
            FrostedGlassDrawable glass = (FrostedGlassDrawable) existingGlass;
            RippleDrawable ripple = (RippleDrawable) existingRipple;
            glass.setSelectedState(selected);
            ripple.setColor(ColorStateList.valueOf(getRippleColor(selected)));
            if (view.getBackground() != ripple) {
                int padL = view.getPaddingLeft();
                int padT = view.getPaddingTop();
                int padR = view.getPaddingRight();
                int padB = view.getPaddingBottom();
                view.setBackground(ripple);
                ViewCompat.setBackgroundTintList(view, null);
                view.setPadding(padL, padT, padR, padB);
            }
            return;
        }

        int padL = view.getPaddingLeft();
        int padT = view.getPaddingTop();
        int padR = view.getPaddingRight();
        int padB = view.getPaddingBottom();

        float radiusPx = isPill ? 0f : dpToPx(cornerRadiusDp);
        FrostedGlassDrawable glass = new FrostedGlassDrawable(view, this, radiusPx, isPill, selected);
        registerTarget(glass);

        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.RECTANGLE);
        mask.setCornerRadius(isPill ? DesignTokens.dimen(context, R.dimen.ds_radius_pill) : radiusPx);
        mask.setColor(Color.WHITE);

        RippleDrawable ripple = new RippleDrawable(
                ColorStateList.valueOf(getRippleColor(selected)),
                glass,
                mask
        );

        view.setTag(R.id.tag_frosted_glass_drawable, glass);
        view.setTag(R.id.tag_frosted_glass_ripple, ripple);
        view.setBackground(ripple);
        ViewCompat.setBackgroundTintList(view, null);
        view.setPadding(padL, padT, padR, padB);
    }

    /**
     * Подключает RecyclerView с матовыми чипами, чтобы при скролле даже на паузе
     * фон стекла каждого чипа плавно скользил по размытому видеокадру без GPU readback.
     */
    public void attachScrollableGlassContainer(@Nullable RecyclerView recyclerView) {
        if (recyclerView == null || isReleased) return;
        applyVrrNoPreference(recyclerView);
        if (attachedScrollRvRef != null) {
            RecyclerView prevRv = attachedScrollRvRef.get();
            if (prevRv == recyclerView) {
                return;
            }
            if (prevRv != null && scrollListener != null) {
                prevRv.removeOnScrollListener(scrollListener);
            }
        }
        attachedScrollRvRef = new WeakReference<>(recyclerView);
        if (scrollListener == null) {
            scrollListener = new RecyclerView.OnScrollListener() {
                @Override
                public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                    boolean scrolling = (newState != RecyclerView.SCROLL_STATE_IDLE);
                    if (isCarouselScrolling != scrolling) {
                        isCarouselScrolling = scrolling;
                        setPreferredHighFrameRate(rv, scrolling);
                        if (!isPaused && !isReleased) {
                            ensureLoopStarted();
                        }
                    }
                }

                @Override
                public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                    if (!isEnabled || (dx == 0 && dy == 0)) return;
                    if (hasHardwareLayerInChain(rv)) return;
                    int childCount = rv.getChildCount();
                    for (int i = 0; i < childCount; i++) {
                        View child = rv.getChildAt(i);
                        if (child != null && child.getVisibility() == View.VISIBLE) {
                            child.invalidate();
                        }
                    }
                }
            };
        }
        recyclerView.addOnScrollListener(scrollListener);
    }

    private int getRippleColor(boolean selected) {
        return DesignTokens.color(context,
                selected ? R.color.ds_ripple_accent : R.color.ds_ripple_on_dark);
    }

    private void registerTarget(@NonNull FrostedGlassDrawable drawable) {
        for (int i = targets.size() - 1; i >= 0; i--) {
            FrostedGlassDrawable existing = targets.get(i).get();
            if (existing == null) {
                targets.remove(i);
            } else if (existing == drawable) {
                return;
            }
        }
        targets.add(new WeakReference<>(drawable));
    }

    /**
     * Вызывается из FrostedGlassDrawable.draw(), чтобы разбудить цикл после простоя
     * и при самом первом показе гарантировать наличие хотя бы одного композитного кадра.
     */
    public void notifyDrawableDrawn() {
        if (!isEnabled || isPaused || isReleased) return;
        if (!hasCapturedFrame) {
            updateVideoBounds();
            boolean captured = captureAndBlurIfNeeded(true);
            composeUnifiedBackdropIfNeeded(captured);
        } else if (!hasCompositeFrame) {
            if (backdropScreenW <= 0f || backdropScreenH <= 0f || videoScreenW <= 0f || videoScreenH <= 0f) {
                updateVideoBounds();
            }
            composeUnifiedBackdropIfNeeded(false);
        }
        ensureLoopStarted();
    }

    private void ensureLoopStarted() {
        if (!isEnabled || isLoopRunning || isPaused || isReleased) return;
        isLoopRunning = true;
        Choreographer.getInstance().postFrameCallback(frameCallback);
    }

    private void resetBlurStabilization() {
        synchronized (blurLock) {
            blurResetGen++;
            workerHasStabilized = false;
            hasCompletedBlur = false;
            hasPendingBlurWork = false;
            pendingSnapImmediate = true;
        }
        hasSharedRawPixels = false;
        sharedRawSurfaceTs = Long.MIN_VALUE;
    }

    public void requestImmediateRefresh() {
        if (!isEnabled || isReleased) return;
        forceNextCapture = true;
        resetBlurStabilization();
        lastComposedAmbientGen = -1L;
        updateVideoBounds();
        if (!isPaused) {
            boolean captured = captureAndBlurIfNeeded(true);
            composeUnifiedBackdropIfNeeded(captured);
            invalidateVisibleTargets();
            ensureLoopStarted();
        }
    }

    public void onConfigurationChanged() {
        if (isReleased) return;
        cachedTextureView = null;
        forceNextCapture = true;
        resetBlurStabilization();
        lastComposedAmbientGen = -1L;
        videoScreenW = 0f;
        videoScreenH = 0f;
        backdropScreenW = 0f;
        backdropScreenH = 0f;
        invalidateVisibleTargets();
    }

    public void onPause() {
        isPaused = true;
        hasSharedRawPixels = false;
        if (isLoopRunning) {
            Choreographer.getInstance().removeFrameCallback(frameCallback);
            isLoopRunning = false;
        }
    }

    public void onResume() {
        if (isReleased) return;
        isPaused = false;
        boolean prefEnabled = ThemeUtils.isFrostedGlassEnabled(context);
        if (prefEnabled != isEnabled) {
            setEnabled(prefEnabled);
            return;
        }
        if (!isEnabled) {
            return;
        }
        forceNextCapture = true;
        resetBlurStabilization();
        invalidateVisibleTargets();
    }

    public void cleanup() {
        isReleased = true;
        isPaused = true;
        isVerticalDragging = false;
        isCarouselScrolling = false;
        stopLoop();
        resetBlurStabilization();
        blurExecutor.shutdownNow();
        reusableVisibleTargets.clear();
        if (ambientLightView != null) {
            ambientLightView.setOnContentUpdatedListener(null);
            ambientLightView = null;
        }
        if (attachedScrollRvRef != null) {
            RecyclerView rv = attachedScrollRvRef.get();
            if (rv != null && scrollListener != null) {
                rv.removeOnScrollListener(scrollListener);
            }
            attachedScrollRvRef.clear();
            attachedScrollRvRef = null;
        }
        scrollListener = null;
        for (int i = 0, size = targets.size(); i < size; i++) {
            FrostedGlassDrawable drawable = targets.get(i).get();
            if (drawable != null) {
                View host = drawable.getHostView();
                if (host != null) {
                    host.setTag(R.id.tag_frosted_glass_drawable, null);
                    host.setTag(R.id.tag_frosted_glass_ripple, null);
                }
                drawable.cleanup();
            }
        }
        targets.clear();
        cachedTextureView = null;
        sharedCompositeShader = null;
        if (sampleBitmap != null && !sampleBitmap.isRecycled()) {
            sampleBitmap.recycle();
        }
        sampleBitmap = null;
        if (blurredBitmap != null && !blurredBitmap.isRecycled()) {
            blurredBitmap.recycle();
        }
        blurredBitmap = null;
        for (int i = 0; i < COMPOSITE_RING_SIZE; i++) {
            if (compositeBitmaps[i] != null && !compositeBitmaps[i].isRecycled()) {
                compositeBitmaps[i].recycle();
            }
            compositeBitmaps[i] = null;
            compositeCanvases[i] = null;
            compositeShaders[i] = null;
        }
    }

    /**
     * Возвращает true, если движок стекла сейчас активно обновляется на экране
     * (используется AmbientLightManager для объединения GPU->CPU захвата кадра).
     */
    public boolean isActivelySampling() {
        return isEnabled && !isReleased && !isPaused && isLoopRunning
                && sampleBitmap != null && !sampleBitmap.isRecycled();
    }

    /**
     * Общий захват видеокадра для AmbientLightManager (строго с UI-потока):
     * - Если стекло уже захватило этот видеокадр на текущем VSYNC, отдаёт его 2x2 даунсэмпл
     *   в 48x27 из RAM (~0.01 мс) без повторного TextureView.getBitmap().
     * - Если AmbientLight сработал раньше стекла на текущем VSYNC, делает ОДИН общий
     *   getBitmap(128x72), отдаёт даунсэмпл подсветке и отправляет тот же кадр в фоновый блюр стекла.
     *
     * @return SurfaceTexture timestamp (>= 0) при успехе, либо Long.MIN_VALUE при невозможности захвата.
     */
    public long tryAcquireSharedFrameForAmbient(@NonNull TextureView tv,
                                                @Nullable SurfaceTexture st,
                                                long preTs,
                                                boolean mustCapture,
                                                @NonNull int[] outAmbientPixels) {
        if (!isEnabled || isReleased || isPaused || sampleBitmap == null || sampleBitmap.isRecycled()
                || outAmbientPixels.length < AMBIENT_W * AMBIENT_H) {
            return Long.MIN_VALUE;
        }
        long nowMs = SystemClock.uptimeMillis();
        if (hasSharedRawPixels && !mustCapture) {
            boolean sameTs = (preTs != 0L && sharedRawSurfaceTs != Long.MIN_VALUE && preTs == sharedRawSurfaceTs);
            boolean freshInVsync = (nowMs - sharedRawCaptureUptimeMs) <= SHARED_CAPTURE_FRESH_WINDOW_MS;
            if (sameTs || freshInVsync) {
                downsample128x72To48x27(uiRawPixels, outAmbientPixels);
                return sharedRawSurfaceTs != Long.MIN_VALUE ? sharedRawSurfaceTs : preTs;
            }
        }

        try {
            Bitmap captured = tv.getBitmap(sampleBitmap);
            if (captured == null) {
                return Long.MIN_VALUE;
            }
            long postTs = (st != null) ? st.getTimestamp() : preTs;
            captured.getPixels(uiRawPixels, 0, BLUR_WIDTH, 0, 0, BLUR_WIDTH, BLUR_HEIGHT);
            sharedRawSurfaceTs = (postTs != 0L) ? postTs : Long.MIN_VALUE;
            sharedRawCaptureUptimeMs = nowMs;
            hasSharedRawPixels = true;

            // Передаём этот же захваченный кадр движку стекла, чтобы его doFrame() не делал второй getBitmap()
            boolean shouldUpdateGlass = forceNextCapture || !hasCapturedFrame
                    || (nowMs - lastCaptureUptimeMs) >= MIN_CAPTURE_INTERVAL_MS
                    || (postTs != 0L && postTs != lastSurfaceTimestamp);
            if (shouldUpdateGlass) {
                if (postTs != 0L) {
                    lastSurfaceTimestamp = postTs;
                }
                lastCaptureUptimeMs = nowMs;
                forceNextCapture = false;
                if (!hasCapturedFrame) {
                    runSyncBlurAndUpload(true);
                    hasCapturedFrame = true;
                } else {
                    submitAsyncBlur(false);
                }
            }

            downsample128x72To48x27(uiRawPixels, outAmbientPixels);
            return postTs;
        } catch (Throwable ignored) {
            return Long.MIN_VALUE;
        }
    }

    private static void downsample128x72To48x27(@NonNull int[] src128x72, @NonNull int[] dst48x27) {
        int dstIdx = 0;
        for (int y = 0; y < AMBIENT_H; y++) {
            int row0 = AMBIENT_SRC_Y[y] * BLUR_WIDTH;
            int row1 = row0 + BLUR_WIDTH;
            for (int x = 0; x < AMBIENT_W; x++) {
                int sx = AMBIENT_SRC_X[x];
                int p00 = src128x72[row0 + sx];
                int p10 = src128x72[row0 + sx + 1];
                int p01 = src128x72[row1 + sx];
                int p11 = src128x72[row1 + sx + 1];

                int r = (((p00 >>> 16) & 0xFF) + ((p10 >>> 16) & 0xFF) + ((p01 >>> 16) & 0xFF) + ((p11 >>> 16) & 0xFF) + 2) >>> 2;
                int g = (((p00 >>> 8) & 0xFF) + ((p10 >>> 8) & 0xFF) + ((p01 >>> 8) & 0xFF) + ((p11 >>> 8) & 0xFF) + 2) >>> 2;
                int b = ((p00 & 0xFF) + (p10 & 0xFF) + (p01 & 0xFF) + (p11 & 0xFF) + 2) >>> 2;
                dst48x27[dstIdx++] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
    }

    @Nullable
    public Bitmap getCompositeBackdropBitmap() {
        if (!hasCompositeFrame || isReleased) return null;
        Bitmap front = compositeBitmaps[frontCompositeIndex];
        return (front != null && !front.isRecycled()) ? front : null;
    }

    public int getFrontCompositeSlotIndex() {
        return hasCompositeFrame ? frontCompositeIndex : -1;
    }

    @Nullable
    public BitmapShader getSharedCompositeShader() {
        if (!hasCompositeFrame || isReleased) return null;
        return sharedCompositeShader;
    }

    public long getFrameGeneration() {
        return frameGeneration;
    }

    public float getBackdropScreenX() {
        return backdropScreenX;
    }

    public float getBackdropScreenY() {
        return backdropScreenY;
    }

    public float getBackdropScreenW() {
        return backdropScreenW;
    }

    public float getBackdropScreenH() {
        return backdropScreenH;
    }

    public float getDensity() {
        return density;
    }

    @NonNull
    public static Bitmap getSharedGrainBitmap() {
        return ensureSharedGrainBitmap();
    }

    private void invalidateAllTargets() {
        for (int i = targets.size() - 1; i >= 0; i--) {
            FrostedGlassDrawable drawable = targets.get(i).get();
            if (drawable == null) {
                targets.remove(i);
                continue;
            }
            drawable.invalidateSelf();
            View host = drawable.getHostView();
            if (host != null) {
                host.invalidate();
            }
        }
    }

    private void invalidateVisibleTargets() {
        for (int i = targets.size() - 1; i >= 0; i--) {
            FrostedGlassDrawable drawable = targets.get(i).get();
            if (drawable == null) {
                targets.remove(i);
                continue;
            }
            View host = drawable.getHostView();
            if (host != null && inspectHostViewState(host, null) == HOST_STATE_VISIBLE_ACTIVE) {
                host.invalidate();
            }
        }
    }

    /**
     * Единый проход по цепочке родителей (до 12 уровней):
     * проверяет видимость (attached/shown/size/alpha), наличие LAYER_TYPE_HARDWARE и накапливает totalScale.
     */
    private static int inspectHostViewState(@NonNull View view, @Nullable float[] outScale) {
        if (!view.isAttachedToWindow() || !view.isShown()
                || view.getWidth() <= 0 || view.getHeight() <= 0) {
            return HOST_STATE_INVISIBLE;
        }
        float sx = 1f;
        float sy = 1f;
        boolean hasHwLayer = false;
        View current = view;
        int depth = 0;
        while (current != null && depth < 12) {
            if (current.getAlpha() <= 0.01f) {
                return HOST_STATE_INVISIBLE;
            }
            if (!hasHwLayer && depth < 10 && current.getLayerType() == View.LAYER_TYPE_HARDWARE) {
                hasHwLayer = true;
            }
            if (outScale != null) {
                sx *= current.getScaleX();
                sy *= current.getScaleY();
            }
            ViewParent parent = current.getParent();
            current = (parent instanceof View) ? (View) parent : null;
            depth++;
        }
        if (outScale != null) {
            outScale[0] = sx;
            outScale[1] = sy;
        }
        return hasHwLayer ? HOST_STATE_VISIBLE_HW_LAYER : HOST_STATE_VISIBLE_ACTIVE;
    }

    private static boolean hasHardwareLayerInChain(@NonNull View view) {
        View current = view;
        int depth = 0;
        while (current != null && depth < 10) {
            if (current.getLayerType() == View.LAYER_TYPE_HARDWARE) {
                return true;
            }
            ViewParent parent = current.getParent();
            current = (parent instanceof View) ? (View) parent : null;
            depth++;
        }
        return false;
    }

    void updateVideoBounds() {
        float pvScaleX = 1f;
        float pvScaleY = 1f;
        boolean hasPlayerViewScale = false;
        if (playerView != null && playerView.getWidth() > 0 && playerView.getHeight() > 0) {
            playerView.getLocationOnScreen(tmpVideoLoc);
            View pvCurrent = playerView;
            while (pvCurrent != null) {
                pvScaleX *= pvCurrent.getScaleX();
                pvScaleY *= pvCurrent.getScaleY();
                ViewParent parent = pvCurrent.getParent();
                pvCurrent = (parent instanceof View) ? (View) parent : null;
            }
            hasPlayerViewScale = true;
            backdropScreenX = tmpVideoLoc[0];
            backdropScreenY = tmpVideoLoc[1];
            backdropScreenW = playerView.getWidth() * pvScaleX;
            backdropScreenH = playerView.getHeight() * pvScaleY;
        }

        TextureView tv = getTextureView();
        if (tv == null || tv.getWidth() <= 0 || tv.getHeight() <= 0) {
            return;
        }
        tv.getLocationOnScreen(tmpVideoLoc);
        float totalScaleX = 1f;
        float totalScaleY = 1f;
        View current = tv;
        while (current != null) {
            // TextureView почти всегда внутри playerView — останавливаемся на нём и переиспользуем pvScale
            if (hasPlayerViewScale && current == playerView) {
                totalScaleX *= pvScaleX;
                totalScaleY *= pvScaleY;
                break;
            }
            totalScaleX *= current.getScaleX();
            totalScaleY *= current.getScaleY();
            ViewParent parent = current.getParent();
            current = (parent instanceof View) ? (View) parent : null;
        }
        videoScreenX = tmpVideoLoc[0];
        videoScreenY = tmpVideoLoc[1];
        videoScreenW = tv.getWidth() * totalScaleX;
        videoScreenH = tv.getHeight() * totalScaleY;

        // Если playerView ещё не получил размеры, используем границы видео как fallback
        if (backdropScreenW <= 1f || backdropScreenH <= 1f) {
            backdropScreenX = videoScreenX;
            backdropScreenY = videoScreenY;
            backdropScreenW = videoScreenW;
            backdropScreenH = videoScreenH;
        }
    }

    private boolean composeUnifiedBackdropIfNeeded(boolean videoUpdated) {
        if (isReleased) {
            return false;
        }
        int nextIndex = hasCompositeFrame ? ((frontCompositeIndex + 1) % COMPOSITE_RING_SIZE) : 0;
        Bitmap targetBitmap = compositeBitmaps[nextIndex];
        Canvas targetCanvas = compositeCanvases[nextIndex];
        BitmapShader targetShader = compositeShaders[nextIndex];
        if (targetBitmap == null || targetBitmap.isRecycled() || targetCanvas == null || targetShader == null) {
            return false;
        }
        if (backdropScreenW <= 1f || backdropScreenH <= 1f) {
            return false;
        }

        long ambGen = (ambientLightView != null) ? ambientLightView.getContentGeneration() : 0L;
        float ambAlpha = (ambientLightView != null) ? ambientLightView.getEffectiveAlpha() : 0f;

        boolean ambientChanged = ambGen != lastComposedAmbientGen
                || Math.abs(ambAlpha - lastComposedAmbientAlpha) >= 0.005f;
        boolean geometryChanged = Float.isNaN(lastComposedVideoX)
                || Math.abs(videoScreenX - lastComposedVideoX) >= 0.5f
                || Math.abs(videoScreenY - lastComposedVideoY) >= 0.5f
                || Math.abs(videoScreenW - lastComposedVideoW) >= 0.5f
                || Math.abs(videoScreenH - lastComposedVideoH) >= 0.5f
                || Math.abs(backdropScreenX - lastComposedBackdropX) >= 0.5f
                || Math.abs(backdropScreenY - lastComposedBackdropY) >= 0.5f
                || Math.abs(backdropScreenW - lastComposedBackdropW) >= 0.5f
                || Math.abs(backdropScreenH - lastComposedBackdropH) >= 0.5f;

        if (!videoUpdated && !ambientChanged && !geometryChanged && hasCompositeFrame) {
            return false;
        }
        if (!hasCapturedFrame && ambAlpha <= 0.005f) {
            return false;
        }

        // Композитим все 3 слоя строго в свободный back-буфер кольца, чтобы HWUI RenderThread
        // никогда не прочитал кадр между drawColor(BLACK) и drawBitmap(blurredBitmap).
        // 1. Чёрная подложка плеера (как фон activity_video_player)
        targetCanvas.drawColor(Color.BLACK);

        // 2. Реальная краевая подсветка AmbientLightView (1:1 цвета, диффузия и затухание)
        boolean ambientDrawn = false;
        if (ambientLightView != null && ambAlpha > 0.005f) {
            ambientDrawn = ambientLightView.drawIntoBackdrop(
                    targetCanvas,
                    backdropScreenX,
                    backdropScreenY,
                    backdropScreenW,
                    backdropScreenH,
                    COMPOSITE_WIDTH,
                    COMPOSITE_HEIGHT
            );
        }

        // 3. Размытый видеокадр строго в пределах реального прямоугольника видео
        if (hasCapturedFrame && blurredBitmap != null && !blurredBitmap.isRecycled()
                && videoScreenW > 1f && videoScreenH > 1f) {
            float scaleX = COMPOSITE_WIDTH / backdropScreenW;
            float scaleY = COMPOSITE_HEIGHT / backdropScreenH;
            float dstL = (videoScreenX - backdropScreenX) * scaleX;
            float dstT = (videoScreenY - backdropScreenY) * scaleY;
            float dstR = dstL + videoScreenW * scaleX;
            float dstB = dstT + videoScreenH * scaleY;
            tmpVideoDstRect.set(dstL, dstT, dstR, dstB);
            targetCanvas.drawBitmap(blurredBitmap, null, tmpVideoDstRect, compositeVideoPaint);
        }

        if (ambAlpha <= 0.005f || ambientDrawn) {
            lastComposedAmbientGen = ambGen;
            lastComposedAmbientAlpha = ambAlpha;
        } else {
            lastComposedAmbientGen = -1L;
            lastComposedAmbientAlpha = -1f;
        }
        lastComposedVideoX = videoScreenX;
        lastComposedVideoY = videoScreenY;
        lastComposedVideoW = videoScreenW;
        lastComposedVideoH = videoScreenH;
        lastComposedBackdropX = backdropScreenX;
        lastComposedBackdropY = backdropScreenY;
        lastComposedBackdropW = backdropScreenW;
        lastComposedBackdropH = backdropScreenH;

        frontCompositeIndex = nextIndex;
        // Используем предсозданный BitmapShader для слота кольца (0 аллокаций на кадр)
        sharedCompositeShader = targetShader;
        hasCompositeFrame = true;
        frameGeneration++;
        return true;
    }

    private boolean consumeCompletedBlurIfReady() {
        if (isReleased || blurredBitmap == null || blurredBitmap.isRecycled()) {
            return false;
        }
        boolean copied = false;
        synchronized (blurLock) {
            if (hasCompletedBlur && completedBlurGen == blurResetGen) {
                System.arraycopy(completedBlurPixels, 0, uiUploadPixels, 0, uiUploadPixels.length);
                hasCompletedBlur = false;
                copied = true;
            } else if (hasCompletedBlur) {
                hasCompletedBlur = false;
            }
        }
        if (copied) {
            blurredBitmap.setPixels(uiUploadPixels, 0, BLUR_WIDTH, 0, 0, BLUR_WIDTH, BLUR_HEIGHT);
            hasCapturedFrame = true;
            return true;
        }
        return false;
    }

    private void runSyncBlurAndUpload(boolean snapImmediate) {
        if (isReleased || blurredBitmap == null || blurredBitmap.isRecycled()) {
            return;
        }
        final int count = BLUR_WIDTH * BLUR_HEIGHT;
        boxBlurHorizontal(uiRawPixels, uiSyncBufB, BLUR_WIDTH, BLUR_HEIGHT);
        boxBlurVertical(uiSyncBufB, uiUploadPixels, BLUR_WIDTH, BLUR_HEIGHT, true);
        synchronized (blurLock) {
            stabilizeBlurredPixels(uiUploadPixels, workerStabilized, count, snapImmediate || !workerHasStabilized);
            workerHasStabilized = true;
            System.arraycopy(workerStabilized, 0, uiUploadPixels, 0, count);
            hasCompletedBlur = false;
            hasPendingBlurWork = false;
        }
        blurredBitmap.setPixels(uiUploadPixels, 0, BLUR_WIDTH, 0, 0, BLUR_WIDTH, BLUR_HEIGHT);
    }

    private void submitAsyncBlur(boolean snapImmediate) {
        if (isReleased) return;
        boolean shouldSchedule = false;
        synchronized (blurLock) {
            System.arraycopy(uiRawPixels, 0, pendingRawPixels, 0, pendingRawPixels.length);
            pendingWorkGen = blurResetGen;
            pendingSnapImmediate = pendingSnapImmediate || snapImmediate;
            hasPendingBlurWork = true;
            if (!blurWorkerScheduled) {
                blurWorkerScheduled = true;
                shouldSchedule = true;
            }
        }
        if (shouldSchedule) {
            try {
                blurExecutor.execute(blurWorkerRunnable);
            } catch (Throwable ignored) {
                synchronized (blurLock) {
                    blurWorkerScheduled = false;
                }
            }
        }
    }

    private void runBlurWorkerLoop() {
        final int count = BLUR_WIDTH * BLUR_HEIGHT;
        while (!isReleased) {
            int workGen;
            boolean snap;
            synchronized (blurLock) {
                if (!hasPendingBlurWork) {
                    blurWorkerScheduled = false;
                    return;
                }
                System.arraycopy(pendingRawPixels, 0, workerBufA, 0, count);
                workGen = pendingWorkGen;
                snap = pendingSnapImmediate;
                hasPendingBlurWork = false;
                pendingSnapImmediate = false;
            }

            // 1-проходный O(1) сепарабельный box-блюр + vibrancy строго вне UI-потока
            boxBlurHorizontal(workerBufA, workerBufB, BLUR_WIDTH, BLUR_HEIGHT);
            boxBlurVertical(workerBufB, workerBufA, BLUR_WIDTH, BLUR_HEIGHT, true);

            synchronized (blurLock) {
                if (isReleased) {
                    blurWorkerScheduled = false;
                    return;
                }
                if (workGen == blurResetGen) {
                    stabilizeBlurredPixels(workerBufA, workerStabilized, count, snap || !workerHasStabilized);
                    workerHasStabilized = true;
                    System.arraycopy(workerStabilized, 0, completedBlurPixels, 0, count);
                    completedBlurGen = workGen;
                    hasCompletedBlur = true;
                }
            }
        }
        synchronized (blurLock) {
            blurWorkerScheduled = false;
        }
    }

    private boolean captureAndBlurIfNeeded(boolean force) {
        if (isReleased || sampleBitmap == null || blurredBitmap == null) {
            return false;
        }
        TextureView tv = getTextureView();
        if (tv == null || !tv.isAvailable() || tv.getWidth() <= 0 || tv.getHeight() <= 0) {
            return false;
        }

        long nowMs = SystemClock.uptimeMillis();
        boolean forced = force || forceNextCapture;
        if (!forced && (nowMs - lastCaptureUptimeMs) < MIN_CAPTURE_INTERVAL_MS) {
            return false;
        }

        SurfaceTexture st = tv.getSurfaceTexture();
        long ts = (st != null) ? st.getTimestamp() : Long.MIN_VALUE;
        if (!forced && hasCapturedFrame && ts != Long.MIN_VALUE && ts == lastSurfaceTimestamp) {
            return false;
        }

        try {
            Bitmap captured = tv.getBitmap(sampleBitmap);
            if (captured == null) {
                return false;
            }
            long postTs = (st != null) ? st.getTimestamp() : ts;
            captured.getPixels(uiRawPixels, 0, BLUR_WIDTH, 0, 0, BLUR_WIDTH, BLUR_HEIGHT);

            // Сохраняем общий сырой кадр, чтобы AmbientLightManager на этом VSYNC взял его без getBitmap()
            sharedRawSurfaceTs = (postTs != Long.MIN_VALUE && postTs != 0L) ? postTs : Long.MIN_VALUE;
            sharedRawCaptureUptimeMs = nowMs;
            hasSharedRawPixels = true;

            lastSurfaceTimestamp = (postTs != Long.MIN_VALUE) ? postTs : ts;
            lastCaptureUptimeMs = nowMs;
            forceNextCapture = false;

            if (force || !hasCapturedFrame) {
                // Первый кадр или принудительный refresh — синхронно, чтобы не было пустого кадра
                runSyncBlurAndUpload(forced);
                hasCapturedFrame = true;
                return true;
            }

            // Рабочий поток воспроизведения — размытие и стабилизация идут на BackdropBlurWorker
            submitAsyncBlur(forced);
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Темпоральная анти-мерцательная стабилизация видеозоны без шлейфов:
     * - Мелкое дрожание из-за даунсэмплинга/квантования кодека (diff < 24) мягко сглаживается;
     * - Резкое движение и смена сцены (diff >= 24) применяются мгновенно без задержки.
     */
    private static void stabilizeBlurredPixels(int[] src, int[] dst, int count, boolean snapImmediate) {
        if (snapImmediate) {
            System.arraycopy(src, 0, dst, 0, count);
            return;
        }
        for (int i = 0; i < count; i++) {
            int cur = src[i];
            int prev = dst[i];

            int r = (cur >>> 16) & 0xFF;
            int g = (cur >>> 8) & 0xFF;
            int b = cur & 0xFF;

            int pr = (prev >>> 16) & 0xFF;
            int pg = (prev >>> 8) & 0xFF;
            int pb = prev & 0xFF;

            int dr = Math.abs(r - pr);
            int dg = Math.abs(g - pg);
            int db = Math.abs(b - pb);
            int maxDiff = Math.max(dr, Math.max(dg, db));

            if (maxDiff <= 2) {
                continue;
            }
            if (maxDiff >= 24) {
                dst[i] = cur;
            } else {
                int w = 80 + (maxDiff * 5); // 95..195 / 256
                int outR = pr + (((r - pr) * w) >> 8);
                int outG = pg + (((g - pg) * w) >> 8);
                int outB = pb + (((b - pb) * w) >> 8);
                dst[i] = 0xFF000000 | (outR << 16) | (outG << 8) | outB;
            }
        }
    }

    /**
     * Скользящий горизонтальный проход O(1) на пиксель без аллокаций.
     */
    private static void boxBlurHorizontal(int[] src, int[] dst, int w, int h) {
        final int r = BLUR_RADIUS;
        final int wMinus1 = w - 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int first = src[row];
            int sumR = ((first >>> 16) & 0xFF) * (r + 1);
            int sumG = ((first >>> 8) & 0xFF) * (r + 1);
            int sumB = (first & 0xFF) * (r + 1);
            for (int i = 1; i <= r; i++) {
                int p = src[row + Math.min(i, wMinus1)];
                sumR += (p >>> 16) & 0xFF;
                sumG += (p >>> 8) & 0xFF;
                sumB += p & 0xFF;
            }

            for (int x = 0; x < w; x++) {
                int outR = (sumR * BLUR_INV_DIV) >>> 16;
                int outG = (sumG * BLUR_INV_DIV) >>> 16;
                int outB = (sumB * BLUR_INV_DIV) >>> 16;
                dst[row + x] = 0xFF000000 | (outR << 16) | (outG << 8) | outB;

                int addX = x + r + 1;
                if (addX > wMinus1) addX = wMinus1;
                int remX = x - r;
                if (remX < 0) remX = 0;

                int pAdd = src[row + addX];
                int pRem = src[row + remX];
                sumR += ((pAdd >>> 16) & 0xFF) - ((pRem >>> 16) & 0xFF);
                sumG += ((pAdd >>> 8) & 0xFF) - ((pRem >>> 8) & 0xFF);
                sumB += (pAdd & 0xFF) - (pRem & 0xFF);
            }
        }
    }

    /**
     * Скользящий вертикальный проход O(1) на пиксель.
     * На финальном проходе добавляет лёгкое усиление насыщенности (+20%), чтобы цвета
     * аниме мягко и живо светились сквозь тёмное матовое стекло (как в iOS/macOS Vibrancy).
     */
    private static void boxBlurVertical(int[] src, int[] dst, int w, int h, boolean applyVibrancy) {
        final int r = BLUR_RADIUS;
        final int hMinus1 = h - 1;
        for (int x = 0; x < w; x++) {
            int first = src[x];
            int sumR = ((first >>> 16) & 0xFF) * (r + 1);
            int sumG = ((first >>> 8) & 0xFF) * (r + 1);
            int sumB = (first & 0xFF) * (r + 1);
            for (int i = 1; i <= r; i++) {
                int p = src[Math.min(i, hMinus1) * w + x];
                sumR += (p >>> 16) & 0xFF;
                sumG += (p >>> 8) & 0xFF;
                sumB += p & 0xFF;
            }

            for (int y = 0; y < h; y++) {
                int outR = (sumR * BLUR_INV_DIV) >>> 16;
                int outG = (sumG * BLUR_INV_DIV) >>> 16;
                int outB = (sumB * BLUR_INV_DIV) >>> 16;

                if (applyVibrancy) {
                    int luma = (77 * outR + 150 * outG + 29 * outB) >> 8;
                    outR = clamp255(luma + (((outR - luma) * 274) >> 8));
                    outG = clamp255(luma + (((outG - luma) * 274) >> 8));
                    outB = clamp255(luma + (((outB - luma) * 274) >> 8));
                }

                dst[y * w + x] = 0xFF000000 | (outR << 16) | (outG << 8) | outB;

                int addY = y + r + 1;
                if (addY > hMinus1) addY = hMinus1;
                int remY = y - r;
                if (remY < 0) remY = 0;

                int pAdd = src[addY * w + x];
                int pRem = src[remY * w + x];
                sumR += ((pAdd >>> 16) & 0xFF) - ((pRem >>> 16) & 0xFF);
                sumG += ((pAdd >>> 8) & 0xFF) - ((pRem >>> 8) & 0xFF);
                sumB += (pAdd & 0xFF) - (pRem & 0xFF);
            }
        }
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : (Math.min(v, 255));
    }

    private static boolean isViewEffectivelyVisible(@NonNull View view) {
        if (!view.isAttachedToWindow() || !view.isShown()
                || view.getWidth() <= 0 || view.getHeight() <= 0) {
            return false;
        }
        View current = view;
        int depth = 0;
        while (current != null && depth < 12) {
            if (current.getAlpha() <= 0.01f) {
                return false;
            }
            ViewParent parent = current.getParent();
            current = (parent instanceof View) ? (View) parent : null;
            depth++;
        }
        return true;
    }

    @Nullable
    private TextureView getTextureView() {
        if (cachedTextureView != null && cachedTextureView.isAvailable()) {
            return cachedTextureView;
        }
        if (playerView == null) return null;
        View surface = playerView.getVideoSurfaceView();
        if (surface instanceof TextureView) {
            cachedTextureView = (TextureView) surface;
            return cachedTextureView;
        }
        cachedTextureView = findTextureView(playerView);
        return cachedTextureView;
    }

    @Nullable
    private static TextureView findTextureView(@Nullable ViewGroup group) {
        if (group == null) return null;
        int count = group.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = group.getChildAt(i);
            if (child instanceof TextureView) {
                return (TextureView) child;
            } else if (child instanceof ViewGroup) {
                TextureView found = findTextureView((ViewGroup) child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private float dpToPx(float dp) {
        return dp * density;
    }

    @NonNull
    private static Bitmap ensureSharedGrainBitmap() {
        Bitmap existing = sSharedGrainBitmap;
        if (existing != null && !existing.isRecycled()) {
            return existing;
        }
        synchronized (PlayerBackdropBlurManager.class) {
            if (sSharedGrainBitmap != null && !sSharedGrainBitmap.isRecycled()) {
                return sSharedGrainBitmap;
            }
            Bitmap bmp = Bitmap.createBitmap(GRAIN_SIZE, GRAIN_SIZE, Bitmap.Config.ARGB_8888);
            int[] pixels = new int[GRAIN_SIZE * GRAIN_SIZE];
            int seed = 0x5F3759DF;
            for (int i = 0; i < pixels.length; i++) {
                seed ^= (seed << 13);
                seed ^= (seed >>> 17);
                seed ^= (seed << 5);
                int r1 = seed & 0xFF;

                seed ^= (seed << 13);
                seed ^= (seed >>> 17);
                seed ^= (seed << 5);
                int r2 = seed & 0xFF;

                // Треугольное распределение (деликатное мелкое матовое зерно без лишней яркости)
                int delta = (r1 + r2) - 255; // [-255..+255]
                if (delta >= 0) {
                    int alpha = (delta * 30) / 255;
                    pixels[i] = (alpha << 24) | 0x00FFFFFF;
                } else {
                    int alpha = ((-delta) * 30) / 255;
                    pixels[i] = (alpha << 24) | 0x0006080D;
                }
            }
            bmp.setPixels(pixels, 0, GRAIN_SIZE, 0, 0, GRAIN_SIZE, GRAIN_SIZE);
            sSharedGrainBitmap = bmp;
            return bmp;
        }
    }
}
