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

    public enum TargetType {
        NONE,
        INTERACTIVE,
        MEDIA,
        INPUT
    }

    private static final long AUTO_HIDE_DELAY_MS = 5000L;
    private static final long FADE_DURATION_MS = 220L;
    private static final long RIPPLE_DURATION_MS = 260L;

    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outerBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint targetHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerDotStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint inputBarPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgeHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgeArrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final float baseRadiusPx;
    private final float interactiveRadiusPx;
    private final float mediaRadiusPx;
    private final float centerDotRadiusPx;
    private final float shadowOffsetPx;
    private final float rippleMaxRadiusPx;
    private final float inputBarHalfHeightPx;
    private final float edgeArrowOffsetPx;
    private final float edgeArrowSizePx;
    private final int accentColor;

    private float cursorX = -1f;
    private float cursorY = -1f;
    private boolean cursorInitialized = false;
    private boolean isPressed = false;
    private boolean isCursorEnabled = true;
    private boolean isScrollingEdge = false;
    private int edgeDirX = 0;
    private int edgeDirY = 0;
    private TargetType targetType = TargetType.NONE;

    private float currentRadiusPx;
    private float targetHighlightProgress = 0f;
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

        baseRadiusPx = dpToPx(11.0f);
        interactiveRadiusPx = dpToPx(13.2f);
        mediaRadiusPx = dpToPx(12.2f);
        currentRadiusPx = baseRadiusPx;
        centerDotRadiusPx = dpToPx(2.4f);
        shadowOffsetPx = dpToPx(1.5f);
        rippleMaxRadiusPx = dpToPx(24f);
        inputBarHalfHeightPx = dpToPx(5.5f);
        edgeArrowOffsetPx = dpToPx(17.5f);
        edgeArrowSizePx = dpToPx(4.2f);
        accentColor = DesignTokens.color(context, R.color.ds_accent);

        shadowPaint.setStyle(Paint.Style.STROKE);
        shadowPaint.setStrokeWidth(dpToPx(4.2f));
        shadowPaint.setColor(0x55000000);

        outerBorderPaint.setStyle(Paint.Style.STROKE);
        outerBorderPaint.setStrokeWidth(dpToPx(4.0f));
        outerBorderPaint.setColor(0xD811131A);

        targetHaloPaint.setStyle(Paint.Style.STROKE);
        targetHaloPaint.setStrokeWidth(dpToPx(2.0f));
        targetHaloPaint.setColor(accentColor);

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

        inputBarPaint.setStyle(Paint.Style.STROKE);
        inputBarPaint.setStrokeWidth(dpToPx(1.8f));
        inputBarPaint.setStrokeCap(Paint.Cap.ROUND);
        inputBarPaint.setColor(Color.WHITE);

        ripplePaint.setStyle(Paint.Style.STROKE);
        ripplePaint.setStrokeWidth(dpToPx(2.0f));
        ripplePaint.setColor(accentColor);

        edgeHaloPaint.setStyle(Paint.Style.FILL);
        edgeHaloPaint.setColor(accentColor);

        edgeArrowPaint.setStyle(Paint.Style.STROKE);
        edgeArrowPaint.setStrokeWidth(dpToPx(2.0f));
        edgeArrowPaint.setStrokeCap(Paint.Cap.ROUND);
        edgeArrowPaint.setStrokeJoin(Paint.Join.ROUND);
        edgeArrowPaint.setColor(Color.WHITE);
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
            edgeDirX = 0;
            edgeDirY = 0;
            targetType = TargetType.NONE;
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
        edgeDirX = 0;
        edgeDirY = 0;
        targetType = TargetType.NONE;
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

    public void setTargetType(@NonNull TargetType type) {
        if (this.targetType != type) {
            this.targetType = type;
            postInvalidateOnAnimation();
        }
    }

    public void setScrollingEdge(boolean scrollingEdge) {
        setScrollingEdge(scrollingEdge, 0, 0);
    }

    public void setScrollingEdge(boolean scrollingEdge, int dirX, int dirY) {
        if (this.isScrollingEdge != scrollingEdge || this.edgeDirX != dirX || this.edgeDirY != dirY) {
            this.isScrollingEdge = scrollingEdge;
            this.edgeDirX = scrollingEdge ? dirX : 0;
            this.edgeDirY = scrollingEdge ? dirY : 0;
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

        float desiredRadius;
        float desiredHighlight;
        if (targetType == TargetType.INTERACTIVE || targetType == TargetType.INPUT) {
            desiredRadius = interactiveRadiusPx;
            desiredHighlight = 1f;
        } else if (targetType == TargetType.MEDIA) {
            desiredRadius = mediaRadiusPx;
            desiredHighlight = 0.55f;
        } else {
            desiredRadius = baseRadiusPx;
            desiredHighlight = 0f;
        }

        if (Math.abs(currentRadiusPx - desiredRadius) > 0.1f) {
            currentRadiusPx += (desiredRadius - currentRadiusPx) * 0.28f;
            needsNextFrame = true;
        } else {
            currentRadiusPx = desiredRadius;
        }

        if (Math.abs(targetHighlightProgress - desiredHighlight) > 0.01f) {
            targetHighlightProgress += (desiredHighlight - targetHighlightProgress) * 0.28f;
            needsNextFrame = true;
        } else {
            targetHighlightProgress = desiredHighlight;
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
            float radius = currentRadiusPx + (rippleMaxRadiusPx - currentRadiusPx) * progress;
            int rippleAlpha = Math.round((1f - progress) * 215f * cursorAlpha);
            ripplePaint.setAlpha(rippleAlpha);
            canvas.drawCircle(0f, 0f, radius, ripplePaint);
            needsNextFrame = true;
        }

        canvas.scale(pressScale, pressScale);

        final int mediaTintColor = 0xFF7DD3FC;

        // Акцентная подсветка внутри при удержании OK, edge-скролле или наведении на элемент
        if (isPressed || isScrollingEdge) {
            edgeHaloPaint.setColor(accentColor);
            edgeHaloPaint.setAlpha(Math.round(86f * cursorAlpha));
            canvas.drawCircle(0f, 0f, currentRadiusPx, edgeHaloPaint);
        } else if (targetHighlightProgress > 0.02f) {
            int haloColor = targetType == TargetType.MEDIA ? mediaTintColor : accentColor;
            edgeHaloPaint.setColor(haloColor);
            edgeHaloPaint.setAlpha(Math.round(52f * targetHighlightProgress * cursorAlpha));
            canvas.drawCircle(0f, 0f, currentRadiusPx, edgeHaloPaint);
        } else {
            // Полупрозрачное заполнение: видно контент под курсором
            innerFillPaint.setAlpha(Math.round(44f * cursorAlpha));
            canvas.drawCircle(0f, 0f, currentRadiusPx, innerFillPaint);
        }

        // Тень под кольцом
        shadowPaint.setAlpha(Math.round(90f * cursorAlpha));
        canvas.drawCircle(0f, shadowOffsetPx, currentRadiusPx, shadowPaint);

        // Внешний акцентный ореол при наведении на кнопку / ссылку / фото / инпут
        if (targetHighlightProgress > 0.02f && !isPressed) {
            int haloColor = targetType == TargetType.MEDIA ? mediaTintColor : accentColor;
            targetHaloPaint.setColor(haloColor);
            targetHaloPaint.setAlpha(Math.round(200f * targetHighlightProgress * cursorAlpha));
            canvas.drawCircle(0f, 0f, currentRadiusPx + dpToPx(2.3f), targetHaloPaint);
        }

        // Тёмный внешний контур для читаемости на светлых страницах
        outerBorderPaint.setAlpha(Math.round(215f * cursorAlpha));
        canvas.drawCircle(0f, 0f, currentRadiusPx, outerBorderPaint);

        // Чёткое белое (или акцентное при нажатии) кольцо
        ringPaint.setColor(isPressed ? accentColor : Color.WHITE);
        ringPaint.setAlpha(alphaInt);
        canvas.drawCircle(0f, 0f, currentRadiusPx, ringPaint);

        if (targetType == TargetType.INPUT) {
            // Тонкий вертикальный маркер ввода внутри кольца
            inputBarPaint.setColor(isPressed ? accentColor : Color.WHITE);
            inputBarPaint.setAlpha(alphaInt);
            canvas.drawLine(0f, -inputBarHalfHeightPx, 0f, inputBarHalfHeightPx, inputBarPaint);
        } else {
            // Центральная точка — точное место клика
            float dotRadius = targetType == TargetType.INTERACTIVE ? centerDotRadiusPx * 0.85f : centerDotRadiusPx;
            centerDotStrokePaint.setAlpha(Math.round(210f * cursorAlpha));
            canvas.drawCircle(0f, 0f, dotRadius, centerDotStrokePaint);

            centerDotPaint.setColor((isPressed || targetType == TargetType.INTERACTIVE) ? accentColor : Color.WHITE);
            centerDotPaint.setAlpha(alphaInt);
            canvas.drawCircle(0f, 0f, dotRadius, centerDotPaint);
        }

        // Небольшая стрелка направления при edge-скролле
        if (isScrollingEdge && (edgeDirX != 0 || edgeDirY != 0)) {
            edgeArrowPaint.setAlpha(Math.round(220f * cursorAlpha));
            if (edgeDirY != 0) {
                float ay = edgeDirY * edgeArrowOffsetPx;
                float tipY = ay + edgeDirY * edgeArrowSizePx;
                canvas.drawLine(-edgeArrowSizePx, ay, 0f, tipY, edgeArrowPaint);
                canvas.drawLine(edgeArrowSizePx, ay, 0f, tipY, edgeArrowPaint);
            }
            if (edgeDirX != 0) {
                float ax = edgeDirX * edgeArrowOffsetPx;
                float tipX = ax + edgeDirX * edgeArrowSizePx;
                canvas.drawLine(ax, -edgeArrowSizePx, tipX, 0f, edgeArrowPaint);
                canvas.drawLine(ax, edgeArrowSizePx, tipX, 0f, edgeArrowPaint);
            }
        }

        canvas.restore();

        if (targetVisible || needsNextFrame) {
            postInvalidateOnAnimation();
        }
    }
}
