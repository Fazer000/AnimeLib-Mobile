package com.example.animelib.controllers;

import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.webkit.WebView;

import androidx.annotation.NonNull;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.example.animelib.ui.views.TvCursorOverlayView;
import com.example.animelib.ui.views.TvCursorOverlayView.TargetType;
import com.example.animelib.util.CustomToast;

import java.util.Locale;

/**
 * Контроллер виртуального TV-курсора для WebView.
 * Перехватывает D-Pad стрелки и кнопку OK только тогда, когда активен WebView
 * (не перекрыт поиском, диалогами, экраном ошибки, сплешем или экранной клавиатурой).
 * Поддерживает умное замедление (магнитную точность) над кнопками, ссылками, инпутами и медиа.
 */
public class TvWebViewCursorController {

    public interface HostStateProvider {
        boolean shouldInterceptWebViewDpad();
    }

    public interface OverlayClickDelegate {
        boolean hasClickableOverlayAtScreenPoint(int screenX, int screenY);
        void dispatchClickAtScreenPoint(int screenX, int screenY);
    }

    private static final float INITIAL_SPEED_DP_PER_SEC = 280f;
    private static final float MAX_SPEED_DP_PER_SEC = 980f;
    private static final float ACCEL_RAMP_MS = 450f;
    private static final float TAP_NUDGE_DP = 5.5f;
    private static final float EDGE_SCROLL_MARGIN_DP = 48f;
    private static final float EDGE_SCROLL_SPEED_DP_PER_SEC = 760f;
    private static final float TAP_HORIZONTAL_SCROLL_DP = 36f;
    private static final long JS_SCROLL_THROTTLE_MS = 32L;
    private static final long JS_CAROUSEL_SWIPE_THROTTLE_MS = 280L;

    private static final int HSCROLL_KIND_NONE = 0;
    private static final int HSCROLL_KIND_OVERFLOW = 1;
    private static final int HSCROLL_KIND_SWIPER = 2;
    private static final int HSCROLL_KIND_TRANSFORM = 3;

    // Параметры умного замедления и прицеливания
    private static final long PROBE_THROTTLE_MS = 48L;
    private static final long PROBE_STALE_TIMEOUT_MS = 400L;
    private static final float INTERACTIVE_SPEED_MULT = 0.38f;
    private static final float MEDIA_SPEED_MULT = 0.62f;
    private static final float INTERACTIVE_TAP_MULT = 0.45f;
    private static final float MEDIA_TAP_MULT = 0.72f;
    private static final long TARGET_ESCAPE_HOLD_MS = 550L;
    private static final long TARGET_ESCAPE_RAMP_MS = 500L;
    private static final float TARGET_ESCAPE_MULT = 0.72f;
    private static final float COMPACT_TARGET_MAX_W_DP = 140f;
    private static final float COMPACT_TARGET_MAX_H_DP = 72f;
    private static final float MAX_PERP_ALIGN_STEP_DP = 1.15f;

    private final View rootView;
    private final WebView webView;
    private final TvCursorOverlayView overlayView;
    private final HostStateProvider hostStateProvider;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Rect tempVisibleFrame = new Rect();

    private final float initialSpeedPxPerSec;
    private final float maxSpeedPxPerSec;
    private final float tapNudgePx;
    private final float edgeMarginPx;
    private final float edgeScrollSpeedPxPerSec;
    private final float tapHorizontalScrollPx;
    private final float compactTargetMaxWPx;
    private final float compactTargetMaxHPx;
    private final float maxPerpAlignStepPx;

    private boolean cursorEnabled = true;
    private boolean isDestroyed = false;

    private boolean upHeld = false;
    private boolean downHeld = false;
    private boolean leftHeld = false;
    private boolean rightHeld = false;
    private boolean loopRunning = false;

    private long moveStartUptimeMs = 0L;
    private long lastFrameUptimeMs = 0L;
    private long lastJsScrollUptimeMs = 0L;

    private boolean isSelectKeyDown = false;
    private boolean isOverlayClickDown = false;
    private long selectDownTimeMs = 0L;
    private OverlayClickDelegate overlayClickDelegate;

    // Состояние зондирования элемента под курсором
    private TargetType currentTargetType = TargetType.NONE;
    private boolean hasTargetNormRect = false;
    private float targetNormLeft = 0f;
    private float targetNormTop = 0f;
    private float targetNormRight = 0f;
    private float targetNormBottom = 0f;
    private long targetEnteredUptimeMs = 0L;
    private float smoothedSpeedMultiplier = 1.0f;
    private boolean isProbeInFlight = false;
    private long lastProbeUptimeMs = 0L;

    // Состояние горизонтального скролл-контейнера под курсором
    private int hScrollKind = HSCROLL_KIND_NONE;
    private float hScrollNormLeft = 0f;
    private float hScrollNormTop = 0f;
    private float hScrollNormRight = 0f;
    private float hScrollNormBottom = 0f;
    private boolean hCanScrollLeft = false;
    private boolean hCanScrollRight = false;

    // Состояние внутреннего вертикального скролл-контейнера под курсором
    private boolean hasVerticalScrollContainer = false;
    private float vScrollNormLeft = 0f;
    private float vScrollNormTop = 0f;
    private float vScrollNormRight = 0f;
    private float vScrollNormBottom = 0f;
    private boolean vCanScrollUp = false;
    private boolean vCanScrollDown = false;

    private int pendingJsScrollDx = 0;
    private int pendingJsScrollDy = 0;
    private long lastCarouselSwipeUptimeMs = 0L;
    private boolean isSyntheticSwipeRunning = false;
    private long syntheticSwipeDownTimeMs = 0L;
    private float syntheticSwipeLastX = 0f;
    private float syntheticSwipeLastY = 0f;
    private int syntheticSwipeGeneration = 0;
    private boolean wasImeVisible = false;

    private final ViewTreeObserver.OnGlobalLayoutListener imeLayoutListener = new ViewTreeObserver.OnGlobalLayoutListener() {
        @Override
        public void onGlobalLayout() {
            if (isDestroyed) {
                return;
            }
            boolean imeNow = isImeVisible();
            if (imeNow != wasImeVisible) {
                wasImeVisible = imeNow;
                if (imeNow) {
                    onHostUiStateChanged();
                } else if (isCursorActiveNow()) {
                    if (!webView.hasFocus()) {
                        webView.requestFocus();
                    }
                    ensureCursorInitialized();
                    overlayView.wakeUp();
                    probeElementUnderCursor(true);
                }
            }
        }
    };

    private final Runnable frameRunnable = new Runnable() {
        @Override
        public void run() {
            if (!loopRunning || isDestroyed) {
                return;
            }
            if (!isCursorActiveNow() || (!upHeld && !downHeld && !leftHeld && !rightHeld)) {
                stopMoveLoop();
                return;
            }

            long now = SystemClock.uptimeMillis();
            float dtSec = Math.min(0.05f, Math.max(0.001f, (now - lastFrameUptimeMs) / 1000f));
            lastFrameUptimeMs = now;

            float heldProgress = Math.min(1f, (now - moveStartUptimeMs) / ACCEL_RAMP_MS);
            float easeProgress = heldProgress * heldProgress * (3f - 2f * heldProgress);
            float baseSpeed = initialSpeedPxPerSec + (maxSpeedPxPerSec - initialSpeedPxPerSec) * easeProgress;

            float desiredMult = computeDesiredSpeedMultiplier(now);
            float lerpRate = desiredMult < smoothedSpeedMultiplier ? 0.32f : 0.18f;
            smoothedSpeedMultiplier += (desiredMult - smoothedSpeedMultiplier) * lerpRate;
            float speed = baseSpeed * smoothedSpeedMultiplier;

            int dirX = (rightHeld ? 1 : 0) - (leftHeld ? 1 : 0);
            int dirY = (downHeld ? 1 : 0) - (upHeld ? 1 : 0);

            // Нормализуем диагональное движение
            float normX = dirX;
            float normY = dirY;
            if (dirX != 0 && dirY != 0) {
                float invSqrt2 = 0.70710678f;
                normX *= invSqrt2;
                normY *= invSqrt2;
            }

            moveCursorAndScroll(normX * speed * dtSec, normY * speed * dtSec, dirX, dirY, dtSec, false);
            overlayView.postOnAnimation(this);
        }
    };

    public TvWebViewCursorController(
            @NonNull View rootView,
            @NonNull WebView webView,
            @NonNull TvCursorOverlayView overlayView,
            @NonNull HostStateProvider hostStateProvider) {
        this.rootView = rootView;
        this.webView = webView;
        this.overlayView = overlayView;
        this.hostStateProvider = hostStateProvider;

        float density = rootView.getResources().getDisplayMetrics().density;
        this.initialSpeedPxPerSec = INITIAL_SPEED_DP_PER_SEC * density;
        this.maxSpeedPxPerSec = MAX_SPEED_DP_PER_SEC * density;
        this.tapNudgePx = TAP_NUDGE_DP * density;
        this.edgeMarginPx = EDGE_SCROLL_MARGIN_DP * density;
        this.edgeScrollSpeedPxPerSec = EDGE_SCROLL_SPEED_DP_PER_SEC * density;
        this.tapHorizontalScrollPx = TAP_HORIZONTAL_SCROLL_DP * density;
        this.compactTargetMaxWPx = COMPACT_TARGET_MAX_W_DP * density;
        this.compactTargetMaxHPx = COMPACT_TARGET_MAX_H_DP * density;
        this.maxPerpAlignStepPx = MAX_PERP_ALIGN_STEP_DP * density;

        overlayView.setVisibility(View.VISIBLE);
        overlayView.setCursorEnabled(true);
        wasImeVisible = isImeVisible();
        overlayView.getViewTreeObserver().addOnGlobalLayoutListener(imeLayoutListener);
    }

    public void setOverlayClickDelegate(OverlayClickDelegate overlayClickDelegate) {
        this.overlayClickDelegate = overlayClickDelegate;
    }

    /**
     * Показывает курсор в центре WebView при открытии экрана или возврате фокуса с шапки.
     */
    public void showInitialCursor() {
        if (isDestroyed || !cursorEnabled) {
            return;
        }
        Runnable reveal = () -> {
            if (isDestroyed || !isCursorActiveNow()) {
                return;
            }
            ensureCursorInitialized();
            overlayView.wakeUp();
            probeElementUnderCursor(true);
        };
        if (overlayView.getWidth() > 0 && overlayView.getHeight() > 0) {
            reveal.run();
        } else {
            overlayView.post(reveal);
        }
    }

    public boolean dispatchKeyEvent(@NonNull KeyEvent event) {
        if (isDestroyed) {
            return false;
        }

        final int keyCode = event.getKeyCode();
        final int action = event.getAction();

        // Кнопка MENU на пульте позволяет временно переключить режим курсора
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (action == KeyEvent.ACTION_UP && hostStateProvider.shouldInterceptWebViewDpad()) {
                toggleCursorEnabled();
                return true;
            }
            return action == KeyEvent.ACTION_DOWN && hostStateProvider.shouldInterceptWebViewDpad();
        }

        if (!isCursorActiveNow()) {
            cancelActiveInput();
            return false;
        }

        if (isDirectionalKey(keyCode)) {
            return handleDirectionalKey(keyCode, action, event.getRepeatCount());
        }

        if (isSelectKey(keyCode)) {
            return handleSelectKey(action, event.getRepeatCount());
        }

        if (isPageScrollKey(keyCode)) {
            if (action == KeyEvent.ACTION_DOWN) {
                int direction = (keyCode == KeyEvent.KEYCODE_PAGE_DOWN || keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN) ? 1 : -1;
                int deltaY = Math.round(webView.getHeight() * 0.55f) * direction;
                ensureCursorInitialized();
                overlayView.wakeUp();
                scrollWebViewBy(0, deltaY, false, false, true);
                clearTargetState();
                clearHorizontalScrollState();
                clearVerticalScrollState();
                probeElementUnderCursor(true);
            }
            return true;
        }

        return false;
    }

    private float computeDesiredSpeedMultiplier(long now) {
        if (isSelectKeyDown || currentTargetType == TargetType.NONE) {
            return 1.0f;
        }
        float baseMult = (currentTargetType == TargetType.MEDIA) ? MEDIA_SPEED_MULT : INTERACTIVE_SPEED_MULT;
        if (targetEnteredUptimeMs > 0L) {
            long elapsedOnTarget = now - targetEnteredUptimeMs;
            if (elapsedOnTarget > TARGET_ESCAPE_HOLD_MS) {
                float escapeProgress = Math.min(1f,
                        (elapsedOnTarget - TARGET_ESCAPE_HOLD_MS) / (float) TARGET_ESCAPE_RAMP_MS);
                baseMult += (TARGET_ESCAPE_MULT - baseMult) * escapeProgress;
            }
        }
        return baseMult;
    }

    private float getTapNudgeMultiplier() {
        if (isSelectKeyDown || currentTargetType == TargetType.NONE) {
            return 1.0f;
        }
        return (currentTargetType == TargetType.MEDIA) ? MEDIA_TAP_MULT : INTERACTIVE_TAP_MULT;
    }

    private boolean isCursorActiveNow() {
        if (!cursorEnabled || isDestroyed) {
            return false;
        }
        if (overlayView.getWidth() <= 0 || overlayView.getHeight() <= 0) {
            return false;
        }
        if (webView.getVisibility() != View.VISIBLE || webView.getWidth() <= 0 || webView.getHeight() <= 0) {
            return false;
        }
        if (!hostStateProvider.shouldInterceptWebViewDpad()) {
            return false;
        }
        if (isImeVisible()) {
            return false;
        }
        return true;
    }

    private boolean isImeVisible() {
        try {
            WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(rootView);
            if (insets != null) {
                return insets.isVisible(WindowInsetsCompat.Type.ime());
            }
        } catch (Exception ignored) {
        }
        try {
            View topRoot = rootView.getRootView();
            topRoot.getWindowVisibleDisplayFrame(tempVisibleFrame);
            int heightDiff = topRoot.getHeight() - tempVisibleFrame.height();
            float thresholdPx = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP, 120f, rootView.getResources().getDisplayMetrics());
            return heightDiff > thresholdPx;
        } catch (Exception ignored) {
        }
        return false;
    }

    private static boolean isDirectionalKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_UP
                || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
    }

    private static boolean isSelectKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    private static boolean isPageScrollKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_PAGE_UP
                || keyCode == KeyEvent.KEYCODE_PAGE_DOWN
                || keyCode == KeyEvent.KEYCODE_CHANNEL_UP
                || keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN;
    }

    private boolean handleDirectionalKey(int keyCode, int action, int repeatCount) {
        ensureCursorInitialized();

        if (action == KeyEvent.ACTION_DOWN) {
            boolean wasAnyHeld = upHeld || downHeld || leftHeld || rightHeld;
            setDirectionHeld(keyCode, true);

            if (repeatCount == 0) {
                // Мгновенный точный шаг при одиночном нажатии с учётом замедления на цели
                int dx = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 0);
                int dy = keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : (keyCode == KeyEvent.KEYCODE_DPAD_UP ? -1 : 0);
                float nudgePx = tapNudgePx * getTapNudgeMultiplier();
                moveCursorAndScroll(dx * nudgePx, dy * nudgePx, dx, dy, 0.016f, true);
            }

            if (!wasAnyHeld) {
                long now = SystemClock.uptimeMillis();
                moveStartUptimeMs = now;
                lastFrameUptimeMs = now;
                if (currentTargetType != TargetType.NONE) {
                    targetEnteredUptimeMs = now;
                    smoothedSpeedMultiplier = computeDesiredSpeedMultiplier(now);
                } else {
                    smoothedSpeedMultiplier = 1.0f;
                }
            }
            startMoveLoop();
            return true;
        } else if (action == KeyEvent.ACTION_UP) {
            setDirectionHeld(keyCode, false);
            if (!upHeld && !downHeld && !leftHeld && !rightHeld) {
                stopMoveLoop();
            }
            return true;
        }
        return true;
    }

    private void setDirectionHeld(int keyCode, boolean held) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                upHeld = held;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                downHeld = held;
                break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                leftHeld = held;
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                rightHeld = held;
                break;
            default:
                break;
        }
    }

    private boolean handleSelectKey(int action, int repeatCount) {
        ensureCursorInitialized();

        if (action == KeyEvent.ACTION_DOWN) {
            if (repeatCount == 0 && !isSelectKeyDown) {
                cancelSyntheticSwipe();
                isSelectKeyDown = true;
                selectDownTimeMs = SystemClock.uptimeMillis();
                overlayView.setPressedState(true);
                int[] screenPt = getCursorScreenPoint();
                if (overlayClickDelegate != null
                        && overlayClickDelegate.hasClickableOverlayAtScreenPoint(screenPt[0], screenPt[1])) {
                    isOverlayClickDown = true;
                } else {
                    isOverlayClickDown = false;
                    dispatchTouchToWebView(MotionEvent.ACTION_DOWN, selectDownTimeMs, selectDownTimeMs);
                }
            }
            return true;
        } else if (action == KeyEvent.ACTION_UP) {
            if (isSelectKeyDown) {
                if (isOverlayClickDown) {
                    int[] screenPt = getCursorScreenPoint();
                    if (overlayClickDelegate != null) {
                        overlayClickDelegate.dispatchClickAtScreenPoint(screenPt[0], screenPt[1]);
                    }
                    isOverlayClickDown = false;
                } else {
                    long eventTime = SystemClock.uptimeMillis();
                    dispatchTouchToWebView(MotionEvent.ACTION_UP, selectDownTimeMs, eventTime);
                }
                isSelectKeyDown = false;
                overlayView.setPressedState(false);
                // После клика DOM может измениться — обновляем тип цели под курсором
                uiHandler.postDelayed(() -> probeElementUnderCursor(true), 80L);
            }
            return true;
        }
        return true;
    }

    private int[] getCursorScreenPoint() {
        int[] overlayLoc = new int[2];
        overlayView.getLocationOnScreen(overlayLoc);
        return new int[]{
                overlayLoc[0] + Math.round(overlayView.getCursorX()),
                overlayLoc[1] + Math.round(overlayView.getCursorY())
        };
    }

    private void startMoveLoop() {
        if (!loopRunning) {
            loopRunning = true;
            lastFrameUptimeMs = SystemClock.uptimeMillis();
            overlayView.postOnAnimation(frameRunnable);
        }
    }

    private void stopMoveLoop() {
        loopRunning = false;
        overlayView.removeCallbacks(frameRunnable);
        overlayView.setScrollingEdge(false, 0, 0);
        pendingJsScrollDx = 0;
        pendingJsScrollDy = 0;
        if (isCursorActiveNow()) {
            probeElementUnderCursor(true);
        }
    }

    private void ensureCursorInitialized() {
        if (overlayView.isCursorInitialized() || overlayView.getWidth() <= 0 || overlayView.getHeight() <= 0) {
            return;
        }
        float startX = overlayView.getWidth() * 0.5f;
        float startY = overlayView.getHeight() * 0.45f;

        if (webView.getWidth() > 0 && webView.getHeight() > 0) {
            int[] webLoc = new int[2];
            int[] overlayLoc = new int[2];
            webView.getLocationOnScreen(webLoc);
            overlayView.getLocationOnScreen(overlayLoc);
            float minX = Math.max(0f, webLoc[0] - overlayLoc[0]);
            float minY = Math.max(0f, webLoc[1] - overlayLoc[1]);
            float maxX = Math.min(overlayView.getWidth() - 1f, minX + webView.getWidth() - 1f);
            float maxY = Math.min(overlayView.getHeight() - 1f, minY + webView.getHeight() - 1f);
            if (maxX > minX && maxY > minY) {
                startX = (minX + maxX) * 0.5f;
                startY = minY + (maxY - minY) * 0.45f;
            }
        }
        overlayView.setCursorPosition(startX, startY);
    }

    private void moveCursorAndScroll(float deltaX, float deltaY, int dirX, int dirY, float dtSec, boolean isTapNudge) {
        int[] webLoc = new int[2];
        int[] overlayLoc = new int[2];
        webView.getLocationOnScreen(webLoc);
        overlayView.getLocationOnScreen(overlayLoc);

        float minX = Math.max(0f, webLoc[0] - overlayLoc[0]);
        float minY = Math.max(0f, webLoc[1] - overlayLoc[1]);
        float maxX = Math.min(overlayView.getWidth() - 1f, minX + webView.getWidth() - 1f);
        float maxY = Math.min(overlayView.getHeight() - 1f, minY + webView.getHeight() - 1f);

        if (maxX <= minX || maxY <= minY) {
            return;
        }

        float currentX = overlayView.isCursorInitialized() ? overlayView.getCursorX() : (minX + maxX) * 0.5f;
        float currentY = overlayView.isCursorInitialized() ? overlayView.getCursorY() : (minY + maxY) * 0.45f;

        float nextX = Math.max(minX, Math.min(maxX, currentX + deltaX));
        float nextY = Math.max(minY, Math.min(maxY, currentY + deltaY));

        float webW = Math.max(1f, webView.getWidth());
        float webH = Math.max(1f, webView.getHeight());
        float normX = Math.max(0f, Math.min(1f, (nextX + overlayLoc[0] - webLoc[0]) / webW));
        float normY = Math.max(0f, Math.min(1f, (nextY + overlayLoc[1] - webLoc[1]) / webH));

        // Проверка горизонтального скролл-контейнера под курсором при нажатии влево/вправо
        boolean insideHScrollY = hScrollKind != HSCROLL_KIND_NONE
                && normY >= hScrollNormTop - 0.004f
                && normY <= hScrollNormBottom + 0.004f;

        int hContainerScrollDx = 0;
        if (!isSelectKeyDown && insideHScrollY && dirX != 0 && dirY == 0) {
            float webOriginX = webLoc[0] - overlayLoc[0];
            float hLeftPx = Math.max(minX, webOriginX + hScrollNormLeft * webW);
            float hRightPx = Math.min(maxX, webOriginX + hScrollNormRight * webW);
            float hWidthPx = hRightPx - hLeftPx;

            if (hWidthPx > 16f) {
                float hEdgeMarginPx = Math.min(edgeMarginPx, hWidthPx * 0.28f);
                float hStepPx = isTapNudge
                        ? Math.max(tapHorizontalScrollPx, edgeScrollSpeedPxPerSec * dtSec)
                        : Math.max(4f, edgeScrollSpeedPxPerSec * dtSec);
                if (dirX > 0 && hCanScrollRight && currentX <= hRightPx + 2f && nextX >= hRightPx - hEdgeMarginPx) {
                    float clampX = Math.max(currentX, hRightPx - hEdgeMarginPx);
                    nextX = Math.min(nextX, Math.min(hRightPx - 2f, clampX));
                    nextX = Math.max(minX, Math.min(maxX, nextX));
                    normX = Math.max(0f, Math.min(1f, (nextX + overlayLoc[0] - webLoc[0]) / webW));
                    hContainerScrollDx = Math.round(hStepPx);
                } else if (dirX < 0 && hCanScrollLeft && currentX >= hLeftPx - 2f && nextX <= hLeftPx + hEdgeMarginPx) {
                    float clampX = Math.min(currentX, hLeftPx + hEdgeMarginPx);
                    nextX = Math.max(nextX, Math.max(hLeftPx + 2f, clampX));
                    nextX = Math.max(minX, Math.min(maxX, nextX));
                    normX = Math.max(0f, Math.min(1f, (nextX + overlayLoc[0] - webLoc[0]) / webW));
                    hContainerScrollDx = -Math.round(hStepPx);
                }
            }
        }

        // Проверка внутреннего вертикального скролл-контейнера (модалки, drawer, списки на сайте)
        boolean insideVScrollX = hasVerticalScrollContainer
                && normX >= vScrollNormLeft - 0.004f
                && normX <= vScrollNormRight + 0.004f;

        int vContainerScrollDy = 0;
        if (!isSelectKeyDown && insideVScrollX && dirY != 0 && dirX == 0) {
            float webOriginY = webLoc[1] - overlayLoc[1];
            float vTopPx = Math.max(minY, webOriginY + vScrollNormTop * webH);
            float vBottomPx = Math.min(maxY, webOriginY + vScrollNormBottom * webH);
            float vHeightPx = vBottomPx - vTopPx;

            if (vHeightPx > 16f) {
                float vEdgeMarginPx = Math.min(edgeMarginPx, vHeightPx * 0.28f);
                float vStepPx = Math.max(4f, edgeScrollSpeedPxPerSec * dtSec);
                if (dirY > 0 && vCanScrollDown && currentY <= vBottomPx + 2f && nextY >= vBottomPx - vEdgeMarginPx) {
                    float clampY = Math.max(currentY, vBottomPx - vEdgeMarginPx);
                    nextY = Math.min(nextY, Math.min(vBottomPx - 2f, clampY));
                    nextY = Math.max(minY, Math.min(maxY, nextY));
                    normY = Math.max(0f, Math.min(1f, (nextY + overlayLoc[1] - webLoc[1]) / webH));
                    vContainerScrollDy = Math.round(vStepPx);
                } else if (dirY < 0 && vCanScrollUp && currentY >= vTopPx - 2f && nextY <= vTopPx + vEdgeMarginPx) {
                    float clampY = Math.min(currentY, vTopPx + vEdgeMarginPx);
                    nextY = Math.max(nextY, Math.max(vTopPx + 2f, clampY));
                    nextY = Math.max(minY, Math.min(maxY, nextY));
                    normY = Math.max(0f, Math.min(1f, (nextY + overlayLoc[1] - webLoc[1]) / webH));
                    vContainerScrollDy = -Math.round(vStepPx);
                }
            }
        }

        // Мягкое перпендикулярное доведение к центру компактных кнопок/инпутов
        if (!isSelectKeyDown
                && hContainerScrollDx == 0
                && vContainerScrollDy == 0
                && hasTargetNormRect
                && (currentTargetType == TargetType.INTERACTIVE || currentTargetType == TargetType.INPUT)
                && ((dirX != 0 && dirY == 0) || (dirY != 0 && dirX == 0))) {
            float targetW = (targetNormRight - targetNormLeft) * webW;
            float targetH = (targetNormBottom - targetNormTop) * webH;
            if (targetW > 0f && targetH > 0f
                    && targetW <= compactTargetMaxWPx && targetH <= compactTargetMaxHPx
                    && normX >= targetNormLeft && normX <= targetNormRight
                    && normY >= targetNormTop && normY <= targetNormBottom) {
                float factor = isTapNudge ? 0.14f : 0.08f;
                if (dirX != 0) {
                    float centerOverlayY = (webLoc[1] - overlayLoc[1]) + ((targetNormTop + targetNormBottom) * 0.5f) * webH;
                    float shiftY = clamp((centerOverlayY - nextY) * factor, -maxPerpAlignStepPx, maxPerpAlignStepPx);
                    nextY = Math.max(minY, Math.min(maxY, nextY + shiftY));
                    normY = Math.max(0f, Math.min(1f, (nextY + overlayLoc[1] - webLoc[1]) / webH));
                } else {
                    float centerOverlayX = (webLoc[0] - overlayLoc[0]) + ((targetNormLeft + targetNormRight) * 0.5f) * webW;
                    float shiftX = clamp((centerOverlayX - nextX) * factor, -maxPerpAlignStepPx, maxPerpAlignStepPx);
                    nextX = Math.max(minX, Math.min(maxX, nextX + shiftX));
                    normX = Math.max(0f, Math.min(1f, (nextX + overlayLoc[0] - webLoc[0]) / webW));
                }
            }
        }

        overlayView.setCursorPosition(nextX, nextY);

        // Передаём hover-событие для подсветки интерактивных элементов под курсором
        dispatchHoverToWebView(nextX, nextY);

        // Если вышли за пределы закэшированного прямоугольника цели — мгновенно сбрасываем и перепроверяем
        boolean exitedCachedRect = hasTargetNormRect && (
                normX < targetNormLeft - 0.004f
                        || normX > targetNormRight + 0.004f
                        || normY < targetNormTop - 0.004f
                        || normY > targetNormBottom + 0.004f
        );
        if (exitedCachedRect) {
            clearTargetState();
        }

        boolean exitedHScrollRect = hScrollKind != HSCROLL_KIND_NONE && (
                normX < hScrollNormLeft - 0.004f
                        || normX > hScrollNormRight + 0.004f
                        || normY < hScrollNormTop - 0.004f
                        || normY > hScrollNormBottom + 0.004f
        );
        if (exitedHScrollRect) {
            clearHorizontalScrollState();
        }

        boolean exitedVScrollRect = hasVerticalScrollContainer && (
                normX < vScrollNormLeft - 0.004f
                        || normX > vScrollNormRight + 0.004f
                        || normY < vScrollNormTop - 0.004f
                        || normY > vScrollNormBottom + 0.004f
        );
        if (exitedVScrollRect) {
            clearVerticalScrollState();
        }

        // Если зажата кнопка OK — двигаем палец (drag/свайп)
        if (isSelectKeyDown) {
            dispatchTouchToWebView(MotionEvent.ACTION_MOVE, selectDownTimeMs, SystemClock.uptimeMillis());
            overlayView.setScrollingEdge(false, 0, 0);
            return;
        }

        probeElementUnderCursor(exitedCachedRect || exitedHScrollRect || exitedVScrollRect);

        // Edge-скролл при приближении к краям WebView или внутренних скролл-контейнеров
        int scrollDx = hContainerScrollDx;
        int scrollDy = vContainerScrollDy;

        float edgeScrollPx = Math.max(4f, edgeScrollSpeedPxPerSec * dtSec);
        if (scrollDy == 0) {
            if (dirY > 0 && nextY >= maxY - edgeMarginPx) {
                scrollDy = Math.round(edgeScrollPx);
            } else if (dirY < 0 && nextY <= minY + edgeMarginPx) {
                scrollDy = -Math.round(edgeScrollPx);
            }
        }

        if (scrollDx == 0) {
            if (dirX > 0 && nextX >= maxX - edgeMarginPx * 0.5f) {
                scrollDx = Math.round(edgeScrollPx);
            } else if (dirX < 0 && nextX <= minX + edgeMarginPx * 0.5f) {
                scrollDx = -Math.round(edgeScrollPx);
            }
        }

        boolean scrollingEdge = (scrollDx != 0 || scrollDy != 0);
        int edgeDirX = Integer.compare(scrollDx, 0);
        int edgeDirY = Integer.compare(scrollDy, 0);
        overlayView.setScrollingEdge(scrollingEdge, edgeDirX, edgeDirY);
        if (scrollingEdge) {
            hasTargetNormRect = false;
            if (scrollDy != 0) {
                clearHorizontalScrollState();
            }
            if (scrollDx != 0) {
                clearVerticalScrollState();
            }
            if (hContainerScrollDx != 0 && hScrollKind == HSCROLL_KIND_SWIPER) {
                scrollSwiperContainer(hContainerScrollDx > 0 ? 1 : -1, isTapNudge);
            } else if (hContainerScrollDx != 0 && hScrollKind == HSCROLL_KIND_TRANSFORM) {
                performHorizontalCarouselSwipe(hContainerScrollDx > 0 ? 1 : -1, nextY, isTapNudge);
            } else {
                boolean preferInnerHorizontal = hContainerScrollDx != 0 && hScrollKind == HSCROLL_KIND_OVERFLOW;
                boolean preferInnerVertical = vContainerScrollDy != 0 && hasVerticalScrollContainer;
                scrollWebViewBy(scrollDx, scrollDy, preferInnerHorizontal, preferInnerVertical, isTapNudge);
            }
        }
    }

    private void probeElementUnderCursor(boolean force) {
        if (isDestroyed || isSyntheticSwipeRunning || !isCursorActiveNow() || webView.getWidth() <= 0 || webView.getHeight() <= 0) {
            return;
        }
        if (!overlayView.isCursorInitialized()) {
            return;
        }

        if (overlayClickDelegate != null) {
            int[] screenPt = getCursorScreenPoint();
            if (overlayClickDelegate.hasClickableOverlayAtScreenPoint(screenPt[0], screenPt[1])) {
                hasTargetNormRect = false;
                clearHorizontalScrollState();
                clearVerticalScrollState();
                updateTargetType(TargetType.INTERACTIVE, false);
                return;
            }
        }

        long now = SystemClock.uptimeMillis();
        if (isProbeInFlight) {
            if (now - lastProbeUptimeMs > PROBE_STALE_TIMEOUT_MS) {
                isProbeInFlight = false;
            } else {
                return;
            }
        }
        if (!force && (now - lastProbeUptimeMs) < PROBE_THROTTLE_MS) {
            return;
        }
        lastProbeUptimeMs = now;
        isProbeInFlight = true;

        float normX = clamp(toWebViewLocalX(overlayView.getCursorX()) / Math.max(1f, webView.getWidth()), 0f, 1f);
        float normY = clamp(toWebViewLocalY(overlayView.getCursorY()) / Math.max(1f, webView.getHeight()), 0f, 1f);

        String js = String.format(
                Locale.US,
                "(function(nx,ny){"
                        + "try{"
                        + "var vw=window.innerWidth||document.documentElement.clientWidth||1;"
                        + "var vh=window.innerHeight||document.documentElement.clientHeight||1;"
                        + "var el=document.elementFromPoint(nx*vw,ny*vh);"
                        + "var cur=el,depth=0,kind='N',hit=null;"
                        + "while(cur&&cur!==document.body&&cur!==document.documentElement&&depth<6){"
                        + "var tag=(cur.tagName||'').toUpperCase();"
                        + "if(tag==='TEXTAREA'||tag==='SELECT'||cur.isContentEditable){kind='T';hit=cur;break;}"
                        + "if(tag==='INPUT'){"
                        + "var tp=(cur.type||'text').toLowerCase();"
                        + "kind=(tp==='button'||tp==='submit'||tp==='reset'||tp==='checkbox'||tp==='radio'||tp==='file'||tp==='image'||tp==='range'||tp==='color')?'I':'T';"
                        + "hit=cur;break;"
                        + "}"
                        + "if(tag==='A'&&cur.hasAttribute('href')){kind='I';hit=cur;break;}"
                        + "if(tag==='BUTTON'||tag==='SUMMARY'||tag==='LABEL'||tag==='OPTION'){kind='I';hit=cur;break;}"
                        + "var role=cur.getAttribute?cur.getAttribute('role'):'';"
                        + "if(role&&/^(button|link|tab|menuitem|checkbox|switch|radio|option|slider)$/i.test(role)){kind='I';hit=cur;break;}"
                        + "if(cur.hasAttribute&&(cur.hasAttribute('onclick')||cur.hasAttribute('data-action'))){kind='I';hit=cur;break;}"
                        + "var ti=cur.getAttribute?cur.getAttribute('tabindex'):null;"
                        + "if(ti!==null&&ti!==''&&ti!=='-1'){kind='I';hit=cur;break;}"
                        + "var cs=window.getComputedStyle(cur);"
                        + "if(cs&&cs.cursor==='pointer'){"
                        + "var rr=cur.getBoundingClientRect();"
                        + "if(!(rr.width>vw*0.92&&rr.height>vh*0.85)){kind='I';hit=cur;break;}"
                        + "}"
                        + "if(kind==='N'&&(tag==='IMG'||tag==='VIDEO'||tag==='PICTURE'||tag==='CANVAS')){"
                        + "var mr=cur.getBoundingClientRect();"
                        + "if(mr.width>=28&&mr.height>=28&&!(mr.width>vw*0.92&&mr.height>vh*0.85)){kind='M';hit=cur;}"
                        + "}"
                        + "cur=cur.parentElement;depth++;"
                        + "}"
                        + "var res='N';"
                        + "if(hit&&kind!=='N'){"
                        + "var r=hit.getBoundingClientRect();"
                        + "res=(r&&r.width>0&&r.height>0)"
                        + "?(kind+'|'+(r.left/vw).toFixed(4)+'|'+(r.top/vh).toFixed(4)+'|'+(r.right/vw).toFixed(4)+'|'+(r.bottom/vh).toFixed(4))"
                        + ":kind;"
                        + "}"
                        + "var hEl=null,hKind=0,hFlags=0;"
                        + "var vEl=null,vFlags=0;"
                        + "var sc=el,scDepth=0;"
                        + "while(sc&&sc!==document.documentElement&&sc!==document.body&&scDepth<16){"
                        + "var st=window.getComputedStyle(sc);"
                        + "if(st){"
                        + "var ox=st.overflowX;"
                        + "if(!hEl){"
                        + "if((ox==='auto'||ox==='scroll'||ox==='overlay')&&sc.clientWidth>=20&&sc.scrollWidth>sc.clientWidth+2){"
                        + "var hr=sc.getBoundingClientRect();"
                        + "if(hr&&hr.width>=20&&hr.height>=12){"
                        + "var maxSl=Math.max(0,sc.scrollWidth-sc.clientWidth);"
                        + "var sl=sc.scrollLeft;"
                        + "var isRtl=(st.direction==='rtl');"
                        + "var canL=isRtl?(sl>-maxSl+1):(sl>1);"
                        + "var canR=isRtl?(sl<-1):((maxSl-sl)>1);"
                        + "if(canL||canR){hKind=1;hEl=sc;hFlags=(canL?1:0)|(canR?2:0);}"
                        + "}"
                        + "}"
                        + "else if(sc.swiper&&typeof sc.swiper.slideNext==='function'){"
                        + "var shr=sc.getBoundingClientRect();"
                        + "if(shr&&shr.width>=20&&shr.height>=12){"
                        + "var sCanL=!sc.swiper.isBeginning,sCanR=!sc.swiper.isEnd;"
                        + "if(sCanL||sCanR){hKind=2;hEl=sc;hFlags=(sCanL?1:0)|(sCanR?2:0);}"
                        + "}"
                        + "}"
                        + "else if((ox==='hidden'||ox==='clip')&&sc.matches&&sc.matches('.embla,.splide,.keen-slider,.slick-slider,.owl-carousel,[data-carousel],[class*=\"carousel\"]')){"
                        + "var thr=sc.getBoundingClientRect();"
                        + "var track=sc.firstElementChild;"
                        + "if(thr&&thr.width>=20&&thr.height>=12&&track&&track.scrollWidth>sc.clientWidth+2){"
                        + "var tSt=window.getComputedStyle(track);"
                        + "var tx=0;"
                        + "if(tSt&&tSt.transform&&tSt.transform!=='none'){"
                        + "var m=tSt.transform.match(/matrix\\([^,]+,[^,]+,[^,]+,[^,]+,([^,]+),/);"
                        + "if(m)tx=parseFloat(m[1])||0;"
                        + "else{var m3=tSt.transform.match(/matrix3d\\((?:[^,]+,){12}([^,]+),/);if(m3)tx=parseFloat(m3[1])||0;}"
                        + "}"
                        + "var tCanL=tx<-1;"
                        + "var tCanR=(track.scrollWidth+tx-sc.clientWidth)>2;"
                        + "if(tCanL||tCanR){hKind=3;hEl=sc;hFlags=(tCanL?1:0)|(tCanR?2:0);}"
                        + "}"
                        + "}"
                        + "}"
                        + "if(!vEl){"
                        + "var oy=st.overflowY;"
                        + "if((oy==='auto'||oy==='scroll'||oy==='overlay')&&sc.clientHeight>=24&&sc.scrollHeight>sc.clientHeight+2){"
                        + "var vr=sc.getBoundingClientRect();"
                        + "if(vr&&vr.width>=20&&vr.height>=24){"
                        + "var maxSt=Math.max(0,sc.scrollHeight-sc.clientHeight);"
                        + "var stTop=sc.scrollTop;"
                        + "var vCanU=stTop>1;"
                        + "var vCanD=(maxSt-stTop)>1;"
                        + "if(vCanU||vCanD){vEl=sc;vFlags=(vCanU?1:0)|(vCanD?2:0);}"
                        + "}"
                        + "}"
                        + "}"
                        + "if(hEl&&vEl)break;"
                        + "}"
                        + "sc=sc.parentElement;scDepth++;"
                        + "}"
                        + "if(hEl&&hFlags>0){"
                        + "var hRect=hEl.getBoundingClientRect();"
                        + "var hl=Math.max(0,Math.min(1,hRect.left/vw));"
                        + "var ht=Math.max(0,Math.min(1,hRect.top/vh));"
                        + "var hrr=Math.max(0,Math.min(1,hRect.right/vw));"
                        + "var hb=Math.max(0,Math.min(1,hRect.bottom/vh));"
                        + "if(hrr>hl+0.01&&hb>ht+0.01){"
                        + "res+='~H:'+hKind+'|'+hl.toFixed(4)+'|'+ht.toFixed(4)+'|'+hrr.toFixed(4)+'|'+hb.toFixed(4)+'|'+hFlags;"
                        + "}"
                        + "}"
                        + "if(vEl&&vFlags>0){"
                        + "var vRect=vEl.getBoundingClientRect();"
                        + "var vl=Math.max(0,Math.min(1,vRect.left/vw));"
                        + "var vt=Math.max(0,Math.min(1,vRect.top/vh));"
                        + "var vrr=Math.max(0,Math.min(1,vRect.right/vw));"
                        + "var vb=Math.max(0,Math.min(1,vRect.bottom/vh));"
                        + "if(vrr>vl+0.01&&vb>vt+0.01){"
                        + "res+='~V:'+vl.toFixed(4)+'|'+vt.toFixed(4)+'|'+vrr.toFixed(4)+'|'+vb.toFixed(4)+'|'+vFlags;"
                        + "}"
                        + "}"
                        + "return res;"
                        + "}catch(_e){return 'N';}"
                        + "})(%.4f,%.4f);",
                normX, normY
        );

        try {
            webView.evaluateJavascript(js, value -> {
                isProbeInFlight = false;
                if (isDestroyed || !isCursorActiveNow()) {
                    return;
                }
                applyProbeResult(value);
            });
        } catch (Exception ignored) {
            isProbeInFlight = false;
        }
    }

    private void applyProbeResult(String rawValue) {
        if (rawValue == null || rawValue.isEmpty() || "null".equals(rawValue)) {
            clearTargetState();
            clearHorizontalScrollState();
            clearVerticalScrollState();
            return;
        }
        String decoded = rawValue.trim();
        if (decoded.startsWith("\"") && decoded.endsWith("\"") && decoded.length() >= 2) {
            decoded = decoded.substring(1, decoded.length() - 1);
        }
        if (decoded.isEmpty()) {
            clearTargetState();
            clearHorizontalScrollState();
            clearVerticalScrollState();
            return;
        }

        String[] sections = decoded.split("~");
        String targetSection = sections[0];

        if (targetSection.isEmpty() || targetSection.charAt(0) == 'N') {
            clearTargetState();
        } else {
            char kind = targetSection.charAt(0);
            TargetType newType;
            if (kind == 'T') {
                newType = TargetType.INPUT;
            } else if (kind == 'I') {
                newType = TargetType.INTERACTIVE;
            } else if (kind == 'M') {
                newType = TargetType.MEDIA;
            } else {
                newType = TargetType.NONE;
            }

            if (newType == TargetType.NONE) {
                clearTargetState();
            } else {
                boolean rectChanged = false;
                String[] parts = targetSection.split("\\|");
                if (parts.length == 5) {
                    try {
                        float l = Float.parseFloat(parts[1]);
                        float t = Float.parseFloat(parts[2]);
                        float r = Float.parseFloat(parts[3]);
                        float b = Float.parseFloat(parts[4]);
                        float oldCenterX = (targetNormLeft + targetNormRight) * 0.5f;
                        float oldCenterY = (targetNormTop + targetNormBottom) * 0.5f;
                        float newCenterX = (l + r) * 0.5f;
                        float newCenterY = (t + b) * 0.5f;
                        rectChanged = !hasTargetNormRect
                                || Math.abs(newCenterX - oldCenterX) > 0.012f
                                || Math.abs(newCenterY - oldCenterY) > 0.012f;
                        targetNormLeft = l;
                        targetNormTop = t;
                        targetNormRight = r;
                        targetNormBottom = b;
                        hasTargetNormRect = true;
                    } catch (NumberFormatException ignored) {
                        hasTargetNormRect = false;
                    }
                } else {
                    hasTargetNormRect = false;
                }
                updateTargetType(newType, rectChanged);
            }
        }

        boolean foundH = false;
        boolean foundV = false;
        for (int i = 1; i < sections.length; i++) {
            String sec = sections[i];
            if (sec.startsWith("H:")) {
                String[] hParts = sec.substring(2).split("\\|");
                if (hParts.length == 6) {
                    try {
                        int kind = Integer.parseInt(hParts[0]);
                        float hl = Float.parseFloat(hParts[1]);
                        float ht = Float.parseFloat(hParts[2]);
                        float hr = Float.parseFloat(hParts[3]);
                        float hb = Float.parseFloat(hParts[4]);
                        int flags = Integer.parseInt(hParts[5]);
                        if (kind > HSCROLL_KIND_NONE && flags > 0 && hr > hl && hb > ht) {
                            hScrollKind = kind;
                            hScrollNormLeft = hl;
                            hScrollNormTop = ht;
                            hScrollNormRight = hr;
                            hScrollNormBottom = hb;
                            hCanScrollLeft = (flags & 1) != 0;
                            hCanScrollRight = (flags & 2) != 0;
                            foundH = true;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            } else if (sec.startsWith("V:")) {
                String[] vParts = sec.substring(2).split("\\|");
                if (vParts.length == 5) {
                    try {
                        float vl = Float.parseFloat(vParts[0]);
                        float vt = Float.parseFloat(vParts[1]);
                        float vr = Float.parseFloat(vParts[2]);
                        float vb = Float.parseFloat(vParts[3]);
                        int flags = Integer.parseInt(vParts[4]);
                        if (flags > 0 && vr > vl && vb > vt) {
                            hasVerticalScrollContainer = true;
                            vScrollNormLeft = vl;
                            vScrollNormTop = vt;
                            vScrollNormRight = vr;
                            vScrollNormBottom = vb;
                            vCanScrollUp = (flags & 1) != 0;
                            vCanScrollDown = (flags & 2) != 0;
                            foundV = true;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        if (!foundH) {
            clearHorizontalScrollState();
        }
        if (!foundV) {
            clearVerticalScrollState();
        }
    }

    private void updateTargetType(@NonNull TargetType newType, boolean rectChanged) {
        if (currentTargetType != newType || (newType != TargetType.NONE && rectChanged)) {
            targetEnteredUptimeMs = (newType == TargetType.NONE) ? 0L : SystemClock.uptimeMillis();
        }
        currentTargetType = newType;
        overlayView.setTargetType(newType);
    }

    private void clearTargetState() {
        hasTargetNormRect = false;
        updateTargetType(TargetType.NONE, false);
    }

    private void clearHorizontalScrollState() {
        hScrollKind = HSCROLL_KIND_NONE;
        hCanScrollLeft = false;
        hCanScrollRight = false;
    }

    private void clearVerticalScrollState() {
        hasVerticalScrollContainer = false;
        vCanScrollUp = false;
        vCanScrollDown = false;
    }

    private void scrollWebViewBy(
            int dx,
            int dy,
            boolean preferInnerHorizontal,
            boolean preferInnerVertical,
            boolean bypassThrottle) {
        if (dx == 0 && dy == 0) {
            return;
        }

        boolean handledVertically = false;
        if (dy != 0 && !preferInnerVertical && webView.canScrollVertically(dy > 0 ? 1 : -1)) {
            webView.scrollBy(0, dy);
            handledVertically = true;
        }

        boolean handledHorizontally = false;
        if (dx != 0 && !preferInnerHorizontal && webView.canScrollHorizontally(dx > 0 ? 1 : -1)) {
            webView.scrollBy(dx, 0);
            handledHorizontally = true;
        }

        int remDx = handledHorizontally ? 0 : dx;
        int remDy = handledVertically ? 0 : dy;
        if (remDx == 0 && remDy == 0) {
            return;
        }

        if ((pendingJsScrollDx > 0 && remDx < 0) || (pendingJsScrollDx < 0 && remDx > 0)) {
            pendingJsScrollDx = 0;
        }
        if ((pendingJsScrollDy > 0 && remDy < 0) || (pendingJsScrollDy < 0 && remDy > 0)) {
            pendingJsScrollDy = 0;
        }

        // Фоллбек для внутренних SPA-контейнеров (горизонтальные карусели, модалки, drawer)
        long now = SystemClock.uptimeMillis();
        if (!bypassThrottle && (now - lastJsScrollUptimeMs < JS_SCROLL_THROTTLE_MS)) {
            pendingJsScrollDx += remDx;
            pendingJsScrollDy += remDy;
            return;
        }

        int dispatchDx = remDx + pendingJsScrollDx;
        int dispatchDy = remDy + pendingJsScrollDy;
        pendingJsScrollDx = 0;
        pendingJsScrollDy = 0;
        lastJsScrollUptimeMs = now;

        int webW = Math.max(1, webView.getWidth());
        int webH = Math.max(1, webView.getHeight());
        float normX = clamp(toWebViewLocalX(overlayView.getCursorX()) / webW, 0f, 1f);
        float normY = clamp(toWebViewLocalY(overlayView.getCursorY()) / webH, 0f, 1f);
        int allowWinH = preferInnerHorizontal ? 0 : 1;
        int allowWinV = preferInnerVertical ? 0 : 1;

        String js = String.format(
                Locale.US,
                "(function(nx,ny,dx,dy,ww,allowWinH,allowWinV){"
                        + "try{"
                        + "var vw=window.innerWidth||document.documentElement.clientWidth||1;"
                        + "var vh=window.innerHeight||document.documentElement.clientHeight||1;"
                        + "var k=vw/Math.max(1,ww);"
                        + "var cdx=dx*k,cdy=dy*k;"
                        + "var el=document.elementFromPoint(nx*vw,ny*vh);"
                        + "var hRes='',vRes='';"
                        + "var depth=0;"
                        + "while(el&&el!==document.documentElement&&depth<18){"
                        + "var st=window.getComputedStyle(el);"
                        + "if(st){"
                        + "if(cdy!==0&&(st.overflowY==='auto'||st.overflowY==='scroll'||st.overflowY==='overlay')&&el.scrollHeight>el.clientHeight+2){"
                        + "var vSnap=st.scrollSnapType&&st.scrollSnapType!=='none';"
                        + "var vSmooth=st.scrollBehavior==='smooth';"
                        + "if(vSnap||vSmooth){"
                        + "if(el._tvScrollTimer){clearTimeout(el._tvScrollTimer);}"
                        + "else{if(vSnap)el._tvOrigSnap=el.style.scrollSnapType;if(vSmooth)el._tvOrigSmooth=el.style.scrollBehavior;}"
                        + "if(vSnap)el.style.scrollSnapType='none';"
                        + "if(vSmooth)el.style.scrollBehavior='auto';"
                        + "(function(t,rs,rm){t._tvScrollTimer=setTimeout(function(){t._tvScrollTimer=null;if(rs)t.style.scrollSnapType=t._tvOrigSnap||'';if(rm)t.style.scrollBehavior=t._tvOrigSmooth||'';},240);})(el,vSnap,vSmooth);"
                        + "}"
                        + "var pt=el.scrollTop;el.scrollTop+=cdy;"
                        + "if(Math.abs(el.scrollTop-pt)>0.2){"
                        + "var maxSt=Math.max(0,el.scrollHeight-el.clientHeight);"
                        + "var stTop=el.scrollTop;"
                        + "var vCanU=stTop>1,vCanD=(maxSt-stTop)>1;"
                        + "vRes='V'+((vCanU?1:0)|(vCanD?2:0));"
                        + "cdy=0;if(cdx===0)return vRes;"
                        + "}"
                        + "}"
                        + "if(cdx!==0&&(st.overflowX==='auto'||st.overflowX==='scroll'||st.overflowX==='overlay')&&el.scrollWidth>el.clientWidth+2){"
                        + "var hadSnap=st.scrollSnapType&&st.scrollSnapType!=='none';"
                        + "var hadSmooth=st.scrollBehavior==='smooth';"
                        + "if(hadSnap||hadSmooth){"
                        + "if(el._tvScrollTimer){clearTimeout(el._tvScrollTimer);}"
                        + "else{if(hadSnap)el._tvOrigSnap=el.style.scrollSnapType;if(hadSmooth)el._tvOrigSmooth=el.style.scrollBehavior;}"
                        + "if(hadSnap)el.style.scrollSnapType='none';"
                        + "if(hadSmooth)el.style.scrollBehavior='auto';"
                        + "(function(t,rs,rm){t._tvScrollTimer=setTimeout(function(){t._tvScrollTimer=null;if(rs)t.style.scrollSnapType=t._tvOrigSnap||'';if(rm)t.style.scrollBehavior=t._tvOrigSmooth||'';},240);})(el,hadSnap,hadSmooth);"
                        + "}"
                        + "var pl=el.scrollLeft;el.scrollLeft+=cdx;"
                        + "if(Math.abs(el.scrollLeft-pl)>0.2){"
                        + "var maxSl=Math.max(0,el.scrollWidth-el.clientWidth);"
                        + "var sl=el.scrollLeft;"
                        + "var isRtl=(st.direction==='rtl');"
                        + "var canL=isRtl?(sl>-maxSl+1):(sl>1);"
                        + "var canR=isRtl?(sl<-1):((maxSl-sl)>1);"
                        + "hRes='H'+((canL?1:0)|(canR?2:0));"
                        + "cdx=0;if(cdy===0)return hRes;"
                        + "}"
                        + "}"
                        + "}"
                        + "el=el.parentElement;depth++;"
                        + "}"
                        + "var winDx=allowWinH?cdx:0,winDy=allowWinV?cdy:0;"
                        + "if(winDx!==0||winDy!==0){window.scrollBy(winDx,winDy);}"
                        + "if(hRes)return hRes;"
                        + "if(vRes)return vRes;"
                        + "if(cdx!==0)return 'NONE';"
                        + "if(cdy!==0)return 'VNONE';"
                        + "return 'S';"
                        + "}catch(_e){return '';}"
                        + "})(%.4f,%.4f,%d,%d,%d,%d,%d);",
                normX, normY, dispatchDx, dispatchDy, webW, allowWinH, allowWinV
        );

        try {
            final int attemptedDx = dispatchDx;
            final int attemptedDy = dispatchDy;
            webView.evaluateJavascript(js, value -> {
                if (isDestroyed || !isCursorActiveNow()) {
                    return;
                }
                if (attemptedDx != 0) {
                    applyHorizontalScrollStepResult(value, attemptedDx);
                }
                if (attemptedDy != 0) {
                    applyVerticalScrollStepResult(value, attemptedDy);
                }
            });
        } catch (Exception ignored) {
        }
    }

    private void applyVerticalScrollStepResult(String rawValue, int attemptedDy) {
        if (rawValue == null || rawValue.isEmpty() || "null".equals(rawValue)) {
            return;
        }
        String decoded = rawValue.trim();
        if (decoded.startsWith("\"") && decoded.endsWith("\"") && decoded.length() >= 2) {
            decoded = decoded.substring(1, decoded.length() - 1);
        }
        if (decoded.startsWith("V") && decoded.length() == 2 && Character.isDigit(decoded.charAt(1))) {
            int flags = decoded.charAt(1) - '0';
            if (flags >= 0 && flags <= 3) {
                vCanScrollUp = (flags & 1) != 0;
                vCanScrollDown = (flags & 2) != 0;
            }
        } else if ("VNONE".equals(decoded)) {
            if (attemptedDy > 0) {
                vCanScrollDown = false;
            } else if (attemptedDy < 0) {
                vCanScrollUp = false;
            }
        }
    }

    private void applyHorizontalScrollStepResult(String rawValue, int attemptedDirOrDx) {
        if (rawValue == null || rawValue.isEmpty() || "null".equals(rawValue)) {
            return;
        }
        String decoded = rawValue.trim();
        if (decoded.startsWith("\"") && decoded.endsWith("\"") && decoded.length() >= 2) {
            decoded = decoded.substring(1, decoded.length() - 1);
        }
        if (decoded.startsWith("H") && decoded.length() >= 2) {
            int flags = decoded.charAt(1) - '0';
            if (flags >= 0 && flags <= 3) {
                hCanScrollLeft = (flags & 1) != 0;
                hCanScrollRight = (flags & 2) != 0;
            }
            if (decoded.endsWith("!")) {
                if (attemptedDirOrDx > 0) {
                    hCanScrollRight = false;
                } else if (attemptedDirOrDx < 0) {
                    hCanScrollLeft = false;
                }
            }
        } else if ("NONE".equals(decoded)) {
            if (attemptedDirOrDx > 0) {
                hCanScrollRight = false;
            } else if (attemptedDirOrDx < 0) {
                hCanScrollLeft = false;
            }
        }
    }

    private void scrollSwiperContainer(int dir, boolean bypassThrottle) {
        if (dir == 0 || isDestroyed || !isCursorActiveNow()) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (!bypassThrottle && (now - lastCarouselSwipeUptimeMs < JS_CAROUSEL_SWIPE_THROTTLE_MS)) {
            return;
        }
        lastCarouselSwipeUptimeMs = now;

        int webW = Math.max(1, webView.getWidth());
        int webH = Math.max(1, webView.getHeight());
        float normX = clamp(toWebViewLocalX(overlayView.getCursorX()) / webW, 0f, 1f);
        float normY = clamp(toWebViewLocalY(overlayView.getCursorY()) / webH, 0f, 1f);

        String js = String.format(
                Locale.US,
                "(function(nx,ny,dir){"
                        + "try{"
                        + "var vw=window.innerWidth||document.documentElement.clientWidth||1;"
                        + "var vh=window.innerHeight||document.documentElement.clientHeight||1;"
                        + "var el=document.elementFromPoint(nx*vw,ny*vh);"
                        + "var depth=0;"
                        + "while(el&&el!==document.documentElement&&el!==document.body&&depth<16){"
                        + "if(el.swiper&&typeof el.swiper.slideNext==='function'){"
                        + "var moved=dir>0?el.swiper.slideNext():el.swiper.slidePrev();"
                        + "var flags=(!el.swiper.isBeginning?1:0)|(!el.swiper.isEnd?2:0);"
                        + "return 'H'+flags+(moved===false?'!':'');"
                        + "}"
                        + "el=el.parentElement;depth++;"
                        + "}"
                        + "return 'NONE';"
                        + "}catch(_e){return 'NONE';}"
                        + "})(%.4f,%.4f,%d);",
                normX, normY, dir
        );

        try {
            webView.evaluateJavascript(js, value -> {
                if (isDestroyed || !isCursorActiveNow()) {
                    return;
                }
                applyHorizontalScrollStepResult(value, dir);
            });
        } catch (Exception ignored) {
        }
    }

    private void performHorizontalCarouselSwipe(int dir, float overlayY, boolean bypassThrottle) {
        if (dir == 0 || isDestroyed || isSyntheticSwipeRunning || !isCursorActiveNow()) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (!bypassThrottle && (now - lastCarouselSwipeUptimeMs < JS_CAROUSEL_SWIPE_THROTTLE_MS)) {
            return;
        }
        lastCarouselSwipeUptimeMs = now;

        float webW = Math.max(1f, webView.getWidth());
        float hLeftLocal = clamp(hScrollNormLeft * webW, 0f, webW - 1f);
        float hRightLocal = clamp(hScrollNormRight * webW, 0f, webW - 1f);
        float hWidthLocal = hRightLocal - hLeftLocal;
        if (hWidthLocal < 40f) {
            return;
        }

        float centerLocal = (hLeftLocal + hRightLocal) * 0.5f;
        float halfDist = Math.min(tapHorizontalScrollPx * 1.4f, Math.max(20f, hWidthLocal * 0.25f));
        final float startX = clamp(centerLocal + dir * halfDist, hLeftLocal + 4f, hRightLocal - 4f);
        final float endX = clamp(centerLocal - dir * halfDist, hLeftLocal + 4f, hRightLocal - 4f);
        final float y = toWebViewLocalY(overlayY);
        if (Math.abs(endX - startX) < 16f) {
            return;
        }

        isSyntheticSwipeRunning = true;
        final int gen = ++syntheticSwipeGeneration;
        final long downTime = now;
        syntheticSwipeDownTimeMs = downTime;
        syntheticSwipeLastX = startX;
        syntheticSwipeLastY = y;

        dispatchRawTouchToWebView(MotionEvent.ACTION_DOWN, downTime, downTime, startX, y);

        final int steps = 4;
        final long stepDelayMs = 12L;
        for (int i = 1; i <= steps; i++) {
            final float fraction = i / (float) steps;
            final float stepX = startX + (endX - startX) * fraction;
            final boolean isLast = (i == steps);
            uiHandler.postDelayed(() -> {
                if (isDestroyed || gen != syntheticSwipeGeneration || !isCursorActiveNow()) {
                    return;
                }
                long eventTime = SystemClock.uptimeMillis();
                syntheticSwipeLastX = stepX;
                dispatchRawTouchToWebView(MotionEvent.ACTION_MOVE, downTime, eventTime, stepX, y);
                if (isLast) {
                    dispatchRawTouchToWebView(MotionEvent.ACTION_UP, downTime, eventTime + 2L, stepX, y);
                    isSyntheticSwipeRunning = false;
                    uiHandler.postDelayed(() -> {
                        if (!isDestroyed && gen == syntheticSwipeGeneration && isCursorActiveNow()) {
                            probeElementUnderCursor(true);
                        }
                    }, 80L);
                }
            }, i * stepDelayMs);
        }
    }

    private void cancelSyntheticSwipe() {
        syntheticSwipeGeneration++;
        if (isSyntheticSwipeRunning) {
            long now = SystemClock.uptimeMillis();
            dispatchRawTouchToWebView(MotionEvent.ACTION_CANCEL, syntheticSwipeDownTimeMs, now, syntheticSwipeLastX, syntheticSwipeLastY);
            isSyntheticSwipeRunning = false;
        }
    }

    private float toWebViewLocalX(float overlayX) {
        int[] webLoc = new int[2];
        int[] overlayLoc = new int[2];
        webView.getLocationOnScreen(webLoc);
        overlayView.getLocationOnScreen(overlayLoc);
        float localX = overlayX + overlayLoc[0] - webLoc[0];
        return Math.max(0f, Math.min(webView.getWidth() - 1f, localX));
    }

    private float toWebViewLocalY(float overlayY) {
        int[] webLoc = new int[2];
        int[] overlayLoc = new int[2];
        webView.getLocationOnScreen(webLoc);
        overlayView.getLocationOnScreen(overlayLoc);
        float localY = overlayY + overlayLoc[1] - webLoc[1];
        return Math.max(0f, Math.min(webView.getHeight() - 1f, localY));
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private void dispatchTouchToWebView(int action, long downTime, long eventTime) {
        float x = toWebViewLocalX(overlayView.getCursorX());
        float y = toWebViewLocalY(overlayView.getCursorY());
        dispatchRawTouchToWebView(action, downTime, eventTime, x, y);
    }

    private void dispatchRawTouchToWebView(int action, long downTime, long eventTime, float x, float y) {
        MotionEvent event = null;
        try {
            event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            webView.dispatchTouchEvent(event);
        } catch (Exception ignored) {
        } finally {
            if (event != null) {
                event.recycle();
            }
        }
    }

    private void dispatchHoverToWebView(float overlayX, float overlayY) {
        float x = toWebViewLocalX(overlayX);
        float y = toWebViewLocalY(overlayY);
        long now = SystemClock.uptimeMillis();
        MotionEvent event = null;
        try {
            event = MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_MOVE, x, y, 0);
            event.setSource(InputDevice.SOURCE_MOUSE);
            webView.dispatchGenericMotionEvent(event);
        } catch (Exception ignored) {
        } finally {
            if (event != null) {
                event.recycle();
            }
        }
    }

    public void toggleCursorEnabled() {
        cursorEnabled = !cursorEnabled;
        if (!cursorEnabled) {
            cancelActiveInput();
            clearTargetState();
            clearHorizontalScrollState();
            clearVerticalScrollState();
            overlayView.setCursorEnabled(false);
            CustomToast.showInfo(rootView.getContext(), "Режим курсора выключен (MENU — включить)");
        } else {
            overlayView.setCursorEnabled(true);
            ensureCursorInitialized();
            overlayView.wakeUp();
            probeElementUnderCursor(true);
            CustomToast.showInfo(rootView.getContext(), "Режим курсора включён");
        }
    }

    public void cancelActiveInput() {
        upHeld = false;
        downHeld = false;
        leftHeld = false;
        rightHeld = false;
        stopMoveLoop();
        cancelSyntheticSwipe();

        if (isSelectKeyDown) {
            if (!isOverlayClickDown) {
                long now = SystemClock.uptimeMillis();
                dispatchTouchToWebView(MotionEvent.ACTION_CANCEL, selectDownTimeMs, now);
            }
            isSelectKeyDown = false;
            isOverlayClickDown = false;
            overlayView.setPressedState(false);
        }
    }

    public void onHostUiStateChanged() {
        if (!isCursorActiveNow()) {
            cancelActiveInput();
            clearTargetState();
            clearHorizontalScrollState();
            clearVerticalScrollState();
            overlayView.hideImmediately();
        } else if (cursorEnabled && !overlayView.isCursorInitialized()) {
            showInitialCursor();
        }
    }

    public void destroy() {
        isDestroyed = true;
        isProbeInFlight = false;
        try {
            if (overlayView.getViewTreeObserver().isAlive()) {
                overlayView.getViewTreeObserver().removeOnGlobalLayoutListener(imeLayoutListener);
            }
        } catch (Exception ignored) {
        }
        cancelActiveInput();
        uiHandler.removeCallbacksAndMessages(null);
    }
}
