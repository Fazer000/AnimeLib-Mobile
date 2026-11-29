package com.example.animelib.ui.views;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;

import com.example.animelib.R;
import com.example.animelib.models.EpisodeResponse;
import com.example.animelib.util.DesignTokens;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Вью для отображения сегментов таймлайна (оппенинги, эндинги и т.д.)
 * со скругленными краями сегментов и прозрачными разделителями (гапами).
 */
public class TimebarSegmentsView extends View {

    private final List<EpisodeResponse.TimecodeData> timecodes = new ArrayList<>();
    private final List<Interval> cachedIntervals = new ArrayList<>();
    private long durationMs = 0;
    private long playedMs = 0;
    private long bufferedMs = 0;

    private Paint playedPaint;
    private Paint bufferedPaint;
    private Paint unplayedPaint;
    private RectF rectF;

    private float defaultPaddingPx;
    private float barHeightPx;
    private float cornerRadiusPx;
    private float gapWidthPx;

    private float lastDrawnPlayX = -1f;
    private float lastDrawnBufX = -1f;
    private int lastDrawnWidth = -1;

    public TimebarSegmentsView(Context context) {
        super(context);
        init();
    }

    public TimebarSegmentsView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public TimebarSegmentsView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        Context ctx = getContext();
        playedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        playedPaint.setColor(DesignTokens.color(ctx, R.color.ds_player_track_played));

        bufferedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bufferedPaint.setColor(DesignTokens.color(ctx, R.color.ds_player_track_buffered));

        unplayedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        unplayedPaint.setColor(DesignTokens.color(ctx, R.color.ds_player_track_unplayed));

        rectF = new RectF();

        defaultPaddingPx = DesignTokens.dimen(ctx, R.dimen.ds_space_sm);
        barHeightPx = DesignTokens.dimen(ctx, R.dimen.ds_progress_thickness);
        cornerRadiusPx = barHeightPx / 2f; // Скругление концов сегмента (полный pill)
        gapWidthPx = DesignTokens.dimen(ctx, R.dimen.ds_stroke_heavy);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != oldw) {
            lastDrawnPlayX = -1f;
            lastDrawnBufX = -1f;
            lastDrawnWidth = -1;
        }
    }

    public void setProgress(long playedMs, long bufferedMs, long durationMs) {
        long clampedPlayed = Math.max(0L, playedMs);
        long clampedBuffered = Math.max(0L, bufferedMs);
        boolean durationChanged = durationMs > 0 && this.durationMs != durationMs;
        if (durationChanged) {
            this.durationMs = durationMs;
            rebuildIntervals();
            lastDrawnPlayX = -1f;
            lastDrawnBufX = -1f;
        }

        boolean valuesChanged = (this.playedMs != clampedPlayed) || (this.bufferedMs != clampedBuffered);
        this.playedMs = clampedPlayed;
        this.bufferedMs = clampedBuffered;

        if (!durationChanged && !valuesChanged) {
            return;
        }
        if (getVisibility() != VISIBLE || !isShown()) {
            return;
        }

        if (!durationChanged && this.durationMs > 0 && lastDrawnWidth == getWidth() && lastDrawnPlayX >= 0f) {
            float paddingLeft = getPaddingLeft() > 0 ? getPaddingLeft() : defaultPaddingPx;
            float paddingRight = getPaddingRight() > 0 ? getPaddingRight() : defaultPaddingPx;
            float width = getWidth() - paddingLeft - paddingRight;
            if (width > 0f) {
                float newPlayX = paddingLeft + ((float) Math.min(clampedPlayed, this.durationMs) / this.durationMs) * width;
                float newBufX = paddingLeft + ((float) Math.min(clampedBuffered, this.durationMs) / this.durationMs) * width;
                if (Math.abs(newPlayX - lastDrawnPlayX) < 0.5f && Math.abs(newBufX - lastDrawnBufX) < 0.5f) {
                    return;
                }
            }
        }

        invalidate();
    }

    public void setTimecodes(List<EpisodeResponse.TimecodeData> timecodes, long durationMs) {
        this.timecodes.clear();
        if (timecodes != null) {
            this.timecodes.addAll(timecodes);
            Collections.sort(this.timecodes, (t1, t2) -> Long.compare(t1.getFromMs(), t2.getFromMs()));
        }
        if (durationMs > 0) {
            this.durationMs = durationMs;
        }
        rebuildIntervals();
        lastDrawnPlayX = -1f;
        lastDrawnBufX = -1f;
        if (getVisibility() == VISIBLE && isShown()) {
            invalidate();
        }
    }

    public void setDuration(long durationMs) {
        if (this.durationMs != durationMs) {
            this.durationMs = durationMs;
            rebuildIntervals();
            lastDrawnPlayX = -1f;
            lastDrawnBufX = -1f;
            if (getVisibility() == VISIBLE && isShown()) {
                invalidate();
            }
        }
    }

    private static class Interval {
        final long fromMs;
        final long toMs;

        Interval(long fromMs, long toMs) {
            this.fromMs = fromMs;
            this.toMs = toMs;
        }
    }

    private void rebuildIntervals() {
        cachedIntervals.clear();
        if (durationMs <= 0) return;

        long currentPointer = 0;

        for (int i = 0, size = timecodes.size(); i < size; i++) {
            EpisodeResponse.TimecodeData tc = timecodes.get(i);
            if (tc == null) continue;
            long from = Math.max(0, tc.getFromMs());
            long to = Math.min(durationMs, tc.getToMs());

            if (to <= from || from >= durationMs) continue;

            if (from > currentPointer) {
                cachedIntervals.add(new Interval(currentPointer, from));
            }
            cachedIntervals.add(new Interval(from, to));
            currentPointer = Math.max(currentPointer, to);
        }

        if (currentPointer < durationMs) {
            cachedIntervals.add(new Interval(currentPointer, durationMs));
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        if (durationMs <= 0 || cachedIntervals.isEmpty()) {
            return;
        }

        float paddingLeft = getPaddingLeft() > 0 ? getPaddingLeft() : defaultPaddingPx;
        float paddingRight = getPaddingRight() > 0 ? getPaddingRight() : defaultPaddingPx;
        int viewWidth = getWidth();
        float width = viewWidth - paddingLeft - paddingRight;
        float height = getHeight();

        if (width <= 0 || height <= 0) return;

        float centerY = height / 2f;
        float top = centerY - barHeightPx / 2f;
        float bottom = centerY + barHeightPx / 2f;
        float invDuration = 1f / (float) durationMs;

        float bufX = paddingLeft + (Math.min(bufferedMs, durationMs) * invDuration) * width;
        float playX = paddingLeft + (Math.min(playedMs, durationMs) * invDuration) * width;
        lastDrawnWidth = viewWidth;
        lastDrawnBufX = bufX;
        lastDrawnPlayX = playX;

        int count = cachedIntervals.size();
        float halfGap = gapWidthPx / 2f;

        for (int i = 0; i < count; i++) {
            Interval interval = cachedIntervals.get(i);
            if (interval.toMs <= interval.fromMs) continue;

            float rawStartX = paddingLeft + (interval.fromMs * invDuration) * width;
            float rawEndX = paddingLeft + (interval.toMs * invDuration) * width;

            // Накладываем отступы разделителей (гапов) между соседними сегментами
            float left = (i == 0) ? rawStartX : (rawStartX + halfGap);
            float right = (i == count - 1) ? rawEndX : (rawEndX - halfGap);

            if (right <= left) continue;

            rectF.set(left, top, right, bottom);

            // 1. Отрисовка не сыгранного фона сегмента со скруглениями
            canvas.drawRoundRect(rectF, cornerRadiusPx, cornerRadiusPx, unplayedPaint);

            // 2. Отрисовка забуферизованной части
            if (bufferedMs > interval.fromMs) {
                float clipRight = Math.min(right, bufX);
                if (clipRight > left) {
                    canvas.save();
                    canvas.clipRect(left, top, clipRight, bottom);
                    canvas.drawRoundRect(rectF, cornerRadiusPx, cornerRadiusPx, bufferedPaint);
                    canvas.restore();
                }
            }

            // 3. Отрисовка сыгранной части
            if (playedMs > interval.fromMs) {
                float clipRight = Math.min(right, playX);
                if (clipRight > left) {
                    canvas.save();
                    canvas.clipRect(left, top, clipRight, bottom);
                    canvas.drawRoundRect(rectF, cornerRadiusPx, cornerRadiusPx, playedPaint);
                    canvas.restore();
                }
            }
        }
    }
}
