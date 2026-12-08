package com.example.animelib.ui.views;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.animelib.R;
import com.example.animelib.util.DesignTokens;

/**
 * Прозрачный оверлей для отрисовки виртуального TV-курсора поверх WebView.
 * Не перехватывает touch-события и не получает фокус, рисуется только в TV-режиме.
 */
public class TvCursorOverlayView extends View {

    private static final long AUTO_HIDE_DELAY_MS = 5000L;
    private static final long FADE_DURATION_MS = 220L;
    private static final long RIPPLE_DURATION_MS = 260L;

    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outerBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerDotStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgeHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final float circleRadiusPx;
    private final float centerDotRadiusPx;
    private final float shadowOffsetPx;
    private final float rippleMaxRadiusPx;
    private final int accentColor;

    private float cursorX = -1f;
    private float cursorY = -1f;
    private boolean cursorInitialized = false;
    private boolean isPressed = false;
    private boolean isCursorEnabled = true;
    private boolean isScrollingEdge = false;

    private float pressScale = 1f;
    private long lastActivityUptimeMs = 0L;
    private long rippleStartUptimeMs = 0L;

    private float cursorAlpha = 0f;
    private boolean targetVisible = false;

    public TvCursorOverlayView(@NonNull Context context) {
        this(context, null);
    }

    public TvCursorOverlayView(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public TvCursorOverlayView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);

        setClickable(false);
        setFocusable(false);
        setFocusableInTouchMode(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

        circleRadiusPx = dpToPx(11.5f);
        centerDotRadiusPx = dpToPx(2.5f);
        shadowOffsetPx = dpToPx(1.5f);
        rippleMaxRadiusPx = dpToPx(24f);
        accentColor = DesignTokens.color(context, R.color.ds_accent);

        shadowPaint.setStyle(Paint.Style.STROKE);
        shadowPaint.setStrokeWidth(dpToPx(4.2f));
        shadowPaint.setColor(0x55000000);

        outerBorderPaint.setStyle(Paint.Style.STROKE);
        outerBorderPaint.setStrokeWidth(dpToPx(4.0f));
        outerBorderPaint.setColor(0xD811131A);

        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(dpToPx(2.2f));
        ringPaint.setColor(Color.WHITE);

        innerFillPaint.setStyle(Paint.Style.FILL);
        innerFillPaint.setColor(Color.WHITE);

        centerDotStrokePaint.setStyle(Paint.Style.STROKE);
        centerDotStrokePaint.setStrokeWidth(dpToPx(1.4f));
        centerDotStrokePaint.setColor(0xD811131A);

        centerDotPaint.setStyle(Paint.Style.FILL);
        centerDotPaint.setColor(Color.WHITE);

        ripplePaint.setStyle(Paint.Style.STROKE);
        ripplePaint.setStrokeWidth(dpToPx(2.0f));
        ripplePaint.setColor(accentColor);

        edgeHaloPaint.setStyle(Paint.Style.FILL);
        edgeHaloPaint.setColor(accentColor);
    }

    private float dpToPx(float dp) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, getResources().getDisplayMetrics());
    }

    public void setCursorPosition(float x, float y) {
        this.cursorX = x;
        this.cursorY = y;
        this.cursorInitialized = true;
        wakeUp();
    }

    public float getCursorX() {
        return cursorX;
    }

    public float getCursorY() {
        return cursorY;
    }

    public boolean isCursorInitialized() {
        return cursorInitialized;
    }

    public void setCursorEnabled(boolean enabled) {
        this.isCursorEnabled = enabled;
        if (!enabled) {
            isPressed = false;
            isScrollingEdge = false;
            targetVisible = false;
            cursorAlpha = 0f;
        } else {
            wakeUp();
        }
        postInvalidateOnAnimation();
    }

    public void wakeUp() {
        if (!isCursorEnabled) {
            return;
        }
        lastActivityUptimeMs = SystemClock.uptimeMillis();
        targetVisible = true;
        postInvalidateOnAnimation();
    }

    public void hideImmediately() {
        isPressed = false;
        isScrollingEdge = false;
        targetVisible = false;
        cursorAlpha = 0f;
        invalidate();
    }

    public void setPressedState(boolean pressed) {
        if (this.isPressed == pressed) {
            return;
        }
        this.isPressed = pressed;
        if (pressed) {
            rippleStartUptimeMs = SystemClock.uptimeMillis();
            wakeUp();
        }
        postInvalidateOnAnimation();
    }

    public void setScrollingEdge(boolean scrollingEdge) {
        if (this.isScrollingEdge != scrollingEdge) {
            this.isScrollingEdge = scrollingEdge;
            postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);

        if (!isCursorEnabled || !cursorInitialized) {
            return;
        }

        long now = SystemClock.uptimeMillis();

        // Автоматически скрываем курсор при бездействии, чтобы не мешал читать
        if (targetVisible && !isPressed && !isScrollingEdge && (now - lastActivityUptimeMs) > AUTO_HIDE_DELAY_MS) {
            targetVisible = false;
        }

        float targetAlpha = targetVisible ? 1f : 0f;
        boolean needsNextFrame = false;

        if (Math.abs(cursorAlpha - targetAlpha) > 0.01f) {
            float step = 16f / (float) FADE_DURATION_MS;
            if (cursorAlpha < targetAlpha) {
                cursorAlpha = Math.min(targetAlpha, cursorAlpha + step);
            } else {
                cursorAlpha = Math.max(targetAlpha, cursorAlpha - step);
            }
            needsNextFrame = true;
        } else {
            cursorAlpha = targetAlpha;
        }

        float targetScale = isPressed ? 0.84f : 1f;
        if (Math.abs(pressScale - targetScale) > 0.01f) {
            pressScale += (targetScale - pressScale) * 0.35f;
            needsNextFrame = true;
        } else {
            pressScale = targetScale;
        }

        if (cursorAlpha <= 0.01f) {
            return;
        }

        int alphaInt = Math.max(0, Math.min(255, Math.round(cursorAlpha * 255f)));

        canvas.save();
        canvas.translate(cursorX, cursorY);

        // Эффект волны при клике OK / Enter
        long rippleElapsed = now - rippleStartUptimeMs;
        if (rippleStartUptimeMs > 0 && rippleElapsed >= 0 && rippleElapsed < RIPPLE_DURATION_MS) {
            float progress = rippleElapsed / (float) RIPPLE_DURATION_MS;
            float radius = circleRadiusPx + (rippleMaxRadiusPx - circleRadiusPx) * progress;
            int rippleAlpha = Math.round((1f - progress) * 215f * cursorAlpha);
            ripplePaint.setAlpha(rippleAlpha);
            canvas.drawCircle(0f, 0f, radius, ripplePaint);
            needsNextFrame = true;
        }

        canvas.scale(pressScale, pressScale);

        // Акцентная подсветка внутри при удержании OK или edge-скролле
        if (isPressed || isScrollingEdge) {
            edgeHaloPaint.setAlpha(Math.round(78f * cursorAlpha));
            canvas.drawCircle(0f, 0f, circleRadiusPx, edgeHaloPaint);
        } else {
            // Полупрозрачное заполнение: видно контент под курсором
            innerFillPaint.setAlpha(Math.round(48f * cursorAlpha));
            canvas.drawCircle(0f, 0f, circleRadiusPx, innerFillPaint);
        }

        // Тень под кольцом
        shadowPaint.setAlpha(Math.round(90f * cursorAlpha));
        canvas.drawCircle(0f, shadowOffsetPx, circleRadiusPx, shadowPaint);

        // Тёмный внешний контур для читаемости на светлых страницах
        outerBorderPaint.setAlpha(Math.round(215f * cursorAlpha));
        canvas.drawCircle(0f, 0f, circleRadiusPx, outerBorderPaint);

        // Чёткое белое (или акцентное при нажатии) кольцо
        ringPaint.setColor(isPressed ? accentColor : Color.WHITE);
        ringPaint.setAlpha(alphaInt);
        canvas.drawCircle(0f, 0f, circleRadiusPx, ringPaint);

        // Центральная точка — точное место клика
        centerDotStrokePaint.setAlpha(Math.round(210f * cursorAlpha));
        canvas.drawCircle(0f, 0f, centerDotRadiusPx, centerDotStrokePaint);

        centerDotPaint.setColor(isPressed ? accentColor : Color.WHITE);
        centerDotPaint.setAlpha(alphaInt);
        canvas.drawCircle(0f, 0f, centerDotRadiusPx, centerDotPaint);

        canvas.restore();

        if (targetVisible || needsNextFrame) {
            postInvalidateOnAnimation();
        }
    }
}
