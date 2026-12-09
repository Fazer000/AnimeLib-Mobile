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
import android.webkit.WebView;

import androidx.annotation.NonNull;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.example.animelib.ui.views.TvCursorOverlayView;
import com.example.animelib.util.CustomToast;

import java.util.Locale;

/**
 * Контроллер виртуального TV-курсора для WebView.
 * Перехватывает D-Pad стрелки и кнопку OK только тогда, когда активен WebView
 * (не перекрыт поиском, диалогами, экраном ошибки, сплешем или экранной клавиатурой).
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
    private static final float TAP_NUDGE_DP = 5f;
    private static final float EDGE_SCROLL_MARGIN_DP = 48f;
    private static final float EDGE_SCROLL_SPEED_DP_PER_SEC = 760f;
    private static final long JS_SCROLL_THROTTLE_MS = 32L;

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
            float speed = initialSpeedPxPerSec + (maxSpeedPxPerSec - initialSpeedPxPerSec) * easeProgress;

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

            moveCursorAndScroll(normX * speed * dtSec, normY * speed * dtSec, dirX, dirY, dtSec);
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

        overlayView.setVisibility(View.VISIBLE);
        overlayView.setCursorEnabled(true);
    }

    public void setOverlayClickDelegate(OverlayClickDelegate overlayClickDelegate) {
        this.overlayClickDelegate = overlayClickDelegate;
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
                scrollWebViewBy(0, deltaY);
            }
            return true;
        }

        return false;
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
                // Мгновенный точный шаг при одиночном нажатии
                int dx = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 0);
                int dy = keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : (keyCode == KeyEvent.KEYCODE_DPAD_UP ? -1 : 0);
                moveCursorAndScroll(dx * tapNudgePx, dy * tapNudgePx, dx, dy, 0.016f);
            }

            if (!wasAnyHeld) {
                moveStartUptimeMs = SystemClock.uptimeMillis();
                lastFrameUptimeMs = moveStartUptimeMs;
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
        overlayView.setScrollingEdge(false);
    }

    private void ensureCursorInitialized() {
        if (!overlayView.isCursorInitialized() && overlayView.getWidth() > 0 && overlayView.getHeight() > 0) {
            float startX = overlayView.getWidth() * 0.5f;
            float startY = overlayView.getHeight() * 0.45f;
            overlayView.setCursorPosition(startX, startY);
        }
    }

    private void moveCursorAndScroll(float deltaX, float deltaY, int dirX, int dirY, float dtSec) {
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

        overlayView.setCursorPosition(nextX, nextY);

        // Передаём hover-событие для подсветки интерактивных элементов под курсором
        dispatchHoverToWebView(nextX, nextY);

        // Если зажата кнопка OK — двигаем палец (drag/свайп)
        if (isSelectKeyDown) {
            dispatchTouchToWebView(MotionEvent.ACTION_MOVE, selectDownTimeMs, SystemClock.uptimeMillis());
            overlayView.setScrollingEdge(false);
            return;
        }

        // Edge-скролл при приближении к краям WebView
        int scrollDx = 0;
        int scrollDy = 0;

        float edgeScrollPx = Math.max(4f, edgeScrollSpeedPxPerSec * dtSec);
        if (dirY > 0 && nextY >= maxY - edgeMarginPx) {
            scrollDy = Math.round(edgeScrollPx);
        } else if (dirY < 0 && nextY <= minY + edgeMarginPx) {
            scrollDy = -Math.round(edgeScrollPx);
        }

        if (dirX > 0 && nextX >= maxX - edgeMarginPx * 0.5f) {
            scrollDx = Math.round(edgeScrollPx);
        } else if (dirX < 0 && nextX <= minX + edgeMarginPx * 0.5f) {
            scrollDx = -Math.round(edgeScrollPx);
        }

        boolean scrollingEdge = (scrollDx != 0 || scrollDy != 0);
        overlayView.setScrollingEdge(scrollingEdge);
        if (scrollingEdge) {
            scrollWebViewBy(scrollDx, scrollDy);
        }
    }

    private void scrollWebViewBy(int dx, int dy) {
        if (dx == 0 && dy == 0) {
            return;
        }

        boolean handledVertically = false;
        if (dy != 0 && webView.canScrollVertically(dy > 0 ? 1 : -1)) {
            webView.scrollBy(0, dy);
            handledVertically = true;
        }

        boolean handledHorizontally = false;
        if (dx != 0 && webView.canScrollHorizontally(dx > 0 ? 1 : -1)) {
            webView.scrollBy(dx, 0);
            handledHorizontally = true;
        }

        int remDx = handledHorizontally ? 0 : dx;
        int remDy = handledVertically ? 0 : dy;
        if (remDx == 0 && remDy == 0) {
            return;
        }

        // Фоллбек для внутренних SPA-контейнеров (горизонтальные карусели, модалки, drawer)
        long now = SystemClock.uptimeMillis();
        if (now - lastJsScrollUptimeMs < JS_SCROLL_THROTTLE_MS) {
            return;
        }
        lastJsScrollUptimeMs = now;

        float localX = toWebViewLocalX(overlayView.getCursorX());
        float localY = toWebViewLocalY(overlayView.getCursorY());
        @SuppressWarnings("deprecation")
        float scale = webView.getScale();
        if (scale <= 0f) {
            scale = webView.getResources().getDisplayMetrics().density;
        }

        float cssX = localX / scale;
        float cssY = localY / scale;
        float cssDx = remDx / scale;
        float cssDy = remDy / scale;

        String js = String.format(
                Locale.US,
                "(function(x,y,dx,dy){"
                        + "try{"
                        + "var el=document.elementFromPoint(x,y);"
                        + "while(el&&el!==document.documentElement){"
                        + "var st=window.getComputedStyle(el);"
                        + "if(dy!==0&&(st.overflowY==='auto'||st.overflowY==='scroll'||st.overflowY==='overlay')&&el.scrollHeight>el.clientHeight+2){"
                        + "var pt=el.scrollTop;el.scrollTop+=dy;if(el.scrollTop!==pt)return;"
                        + "}"
                        + "if(dx!==0&&(st.overflowX==='auto'||st.overflowX==='scroll'||st.overflowX==='overlay')&&el.scrollWidth>el.clientWidth+2){"
                        + "var pl=el.scrollLeft;el.scrollLeft+=dx;if(el.scrollLeft!==pl)return;"
                        + "}"
                        + "el=el.parentElement;"
                        + "}"
                        + "if(dy!==0||dx!==0){window.scrollBy(dx,dy);}"
                        + "}catch(_e){}"
                        + "})(%.1f,%.1f,%.1f,%.1f);",
                cssX, cssY, cssDx, cssDy
        );

        try {
            webView.evaluateJavascript(js, null);
        } catch (Exception ignored) {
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

    private void dispatchTouchToWebView(int action, long downTime, long eventTime) {
        float x = toWebViewLocalX(overlayView.getCursorX());
        float y = toWebViewLocalY(overlayView.getCursorY());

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
            overlayView.setCursorEnabled(false);
            CustomToast.showInfo(rootView.getContext(), "Режим курсора выключен (MENU — включить)");
        } else {
            overlayView.setCursorEnabled(true);
            ensureCursorInitialized();
            overlayView.wakeUp();
            CustomToast.showInfo(rootView.getContext(), "Режим курсора включён");
        }
    }

    public void cancelActiveInput() {
        upHeld = false;
        downHeld = false;
        leftHeld = false;
        rightHeld = false;
        stopMoveLoop();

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
            overlayView.hideImmediately();
        }
    }

    public void destroy() {
        isDestroyed = true;
        cancelActiveInput();
        uiHandler.removeCallbacksAndMessages(null);
    }
}
