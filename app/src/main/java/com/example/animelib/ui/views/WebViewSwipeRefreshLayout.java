package com.example.animelib.ui.views;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.ViewParent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

/**
 * SwipeRefreshLayout для WebView с жёсткой блокировкой перехвата при горизонтальном свайпе
 * (карусели, слайдеры) и реальной поддержкой requestDisallowInterceptTouchEvent
 * (в стандартном SwipeRefreshLayout она игнорируется, если прямой потомок — FrameLayout/WebView).
 */
public class WebViewSwipeRefreshLayout extends SwipeRefreshLayout {

    private final int touchSlop;
    private float initialDownX;
    private float initialDownY;
    private int activePointerId = MotionEvent.INVALID_POINTER_ID;

    private boolean isGestureActive = false;
    private boolean startedAtTop = false;
    private boolean isHorizontalOrUpwardDrag = false;
    private boolean disallowInterceptForGesture = false;

    public WebViewSwipeRefreshLayout(@NonNull Context context) {
        this(context, null);
    }

    public WebViewSwipeRefreshLayout(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    /**
     * Вызывается из JS-моста при касании карусели или внутреннего скролла.
     * Блокирует перехват только для текущего активного жеста, чтобы запоздавший вызов
     * не заблокировал следующий pull-to-refresh.
     */
    public void disallowInterceptForCurrentGesture() {
        if (isGestureActive) {
            disallowInterceptForGesture = true;
        }
    }

    @Override
    public void requestDisallowInterceptTouchEvent(boolean disallowIntercept) {
        disallowInterceptForGesture = disallowIntercept;
        ViewParent parent = getParent();
        if (parent != null) {
            parent.requestDisallowInterceptTouchEvent(disallowIntercept);
        }
        super.requestDisallowInterceptTouchEvent(disallowIntercept);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        final int action = ev.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                isGestureActive = true;
                isHorizontalOrUpwardDrag = false;
                disallowInterceptForGesture = false;
                startedAtTop = !canChildScrollUp();
                activePointerId = ev.getPointerId(0);
                initialDownX = ev.getX();
                initialDownY = ev.getY();
                break;

            case MotionEvent.ACTION_POINTER_DOWN:
                // Мультитач (например, масштабирование/второй палец) не должен запускать pull-to-refresh
                isHorizontalOrUpwardDrag = true;
                break;

            case MotionEvent.ACTION_POINTER_UP:
                onSecondaryPointerUp(ev);
                break;

            default:
                break;
        }

        boolean handled = super.dispatchTouchEvent(ev);

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            resetGestureState();
        }
        return handled;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        final int action = ev.getActionMasked();

        if (action == MotionEvent.ACTION_DOWN) {
            return super.onInterceptTouchEvent(ev);
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            resetGestureState();
            return super.onInterceptTouchEvent(ev);
        }

        if (action == MotionEvent.ACTION_MOVE) {
            if (disallowInterceptForGesture
                    || isHorizontalOrUpwardDrag
                    || !startedAtTop
                    || ev.getPointerCount() > 1) {
                return false;
            }

            int pointerIndex = ev.findPointerIndex(activePointerId);
            if (pointerIndex < 0) {
                return false;
            }

            float x = ev.getX(pointerIndex);
            float y = ev.getY(pointerIndex);
            float dx = Math.abs(x - initialDownX);
            float dy = y - initialDownY;
            float absDy = Math.abs(dy);

            // Горизонтальный или диагональный свайп (карусель/слайдер) — блокируем перехват до конца жеста
            if (dx > touchSlop * 0.5f && dx >= absDy * 0.8f) {
                isHorizontalOrUpwardDrag = true;
                return false;
            }

            // Прокрутка страницы вниз (движение пальца вверх) — блокируем pull-to-refresh на весь жест
            if (dy < -touchSlop * 0.5f) {
                isHorizontalOrUpwardDrag = true;
                return false;
            }

            // Разрешаем pull-to-refresh только при явном вертикальном потягивании вниз
            if (dy <= touchSlop * 1.5f || dy <= dx * 1.8f) {
                return false;
            }
        }

        return super.onInterceptTouchEvent(ev);
    }

    private void onSecondaryPointerUp(MotionEvent ev) {
        int pointerIndex = ev.getActionIndex();
        int pointerId = ev.getPointerId(pointerIndex);
        if (pointerId == activePointerId) {
            int newPointerIndex = pointerIndex == 0 ? 1 : 0;
            if (newPointerIndex < ev.getPointerCount()) {
                activePointerId = ev.getPointerId(newPointerIndex);
                initialDownX = ev.getX(newPointerIndex);
                initialDownY = ev.getY(newPointerIndex);
            }
        }
    }

    private void resetGestureState() {
        isGestureActive = false;
        isHorizontalOrUpwardDrag = false;
        disallowInterceptForGesture = false;
        startedAtTop = false;
        activePointerId = MotionEvent.INVALID_POINTER_ID;
    }
}
