package com.example.animelib.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.util.AttributeSet;
import android.util.Log;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Аппаратно-ускоренный View краевой фоновой подсветки (Edge-Diffused Ambilight).
 *
 * - На Android 13+ (API 33+): единый аппаратный AGSL RuntimeShader выполняет аналитический
 *   9-зонный маппинг координат (без диагональных треугольных артефактов drawBitmapMesh),
 *   C2-гладкую 4-tap кубическую B-spline реконструкцию (полностью убирает билинейные полосы Маха
 *   и резкие границы при сильном растяжении) и треугольный Interleaved Gradient Noise дизеринг
 *   (полностью устраняет 8-битный цветовой бандинг на OLED/AMOLED-экранах).
 * - На Android 10–12 (API 29–32) и программных Canvas: аппаратный Canvas.drawBitmapMesh (3x3)
 *   поверх 2D-диффузированного и Байер-дизерированного поля рассеивания (96x72).
 */
public class AmbientLightView extends View {
    private static final String TAG = "AmbientLightView";

    // AGSL-шейдер C2-гладкого апскейла подсветки (API 33+):
    // 1. Аналитический 9-зонный маппинг экранных координат -> [0..uTexSize] без углового перекоса.
    // 2. 4-tap кубическая B-spline фильтрация (неотрицательные веса -> 0 ореолов/звона, C2-гладкость).
    // 3. Треугольный IGN-дизеринг с защитой чистого чёрного OLED (#000000) и premultiplied-инварианта.
    private static final String AMBIENT_GLOW_AGSL =
            "uniform shader uGlow;\n" +
            "uniform float4 uAvail;\n" +
            "uniform float4 uVideo;\n" +
            "uniform float2 uTexSize;\n" +
            "uniform float  uIntensity;\n" +
            "\n" +
            "float mapAxis(float pos, float a0, float v0, float v1, float a1, float texLen) {\n" +
            "    float third = texLen * (1.0 / 3.0);\n" +
            "    if (pos < v0) {\n" +
            "        float span = max(v0 - a0, 1.0);\n" +
            "        return clamp((pos - a0) / span, 0.0, 1.0) * third;\n" +
            "    } else if (pos > v1) {\n" +
            "        float span = max(a1 - v1, 1.0);\n" +
            "        return (2.0 * third) + clamp((pos - v1) / span, 0.0, 1.0) * third;\n" +
            "    } else {\n" +
            "        float span = max(v1 - v0, 1.0);\n" +
            "        return third + clamp((pos - v0) / span, 0.0, 1.0) * third;\n" +
            "    }\n" +
            "}\n" +
            "\n" +
            "float4 sampleBSpline(float2 p) {\n" +
            "    float2 tc = p - 0.5;\n" +
            "    float2 i = floor(tc);\n" +
            "    float2 f = tc - i;\n" +
            "    float2 f2 = f * f;\n" +
            "    float2 f3 = f2 * f;\n" +
            "    float2 invF = 1.0 - f;\n" +
            "\n" +
            "    float2 w0 = (invF * invF * invF) * (1.0 / 6.0);\n" +
            "    float2 w1 = (3.0 * f3 - 6.0 * f2 + 4.0) * (1.0 / 6.0);\n" +
            "    float2 w2 = (-3.0 * f3 + 3.0 * f2 + 3.0 * f + 1.0) * (1.0 / 6.0);\n" +
            "    float2 w3 = f3 * (1.0 / 6.0);\n" +
            "\n" +
            "    float2 g0 = w0 + w1;\n" +
            "    float2 g1 = w2 + w3;\n" +
            "    float2 h0 = (w1 / g0) - 0.5 + i;\n" +
            "    float2 h1 = (w3 / g1) + 1.5 + i;\n" +
            "\n" +
            "    float4 s00 = float4(uGlow.eval(float2(h0.x, h0.y)));\n" +
            "    float4 s10 = float4(uGlow.eval(float2(h1.x, h0.y)));\n" +
            "    float4 s01 = float4(uGlow.eval(float2(h0.x, h1.y)));\n" +
            "    float4 s11 = float4(uGlow.eval(float2(h1.x, h1.y)));\n" +
            "\n" +
            "    float4 row0 = mix(s00, s10, g1.x);\n" +
            "    float4 row1 = mix(s01, s11, g1.x);\n" +
            "    return mix(row0, row1, g1.y);\n" +
            "}\n" +
            "\n" +
            "half4 main(float2 fragCoord) {\n" +
            "    float u = mapAxis(fragCoord.x, uAvail.x, uVideo.x, uVideo.z, uAvail.z, uTexSize.x);\n" +
            "    float v = mapAxis(fragCoord.y, uAvail.y, uVideo.y, uVideo.w, uAvail.w, uTexSize.y);\n" +
            "\n" +
            "    float4 col = sampleBSpline(float2(u, v)) * uIntensity;\n" +
            "\n" +
            "    float ign1 = fract(52.9829189 * fract(dot(fragCoord, float2(0.06711056, 0.00583715))));\n" +
            "    float ign2 = fract(52.9829189 * fract(dot(fragCoord + float2(5.588238, 17.2319), float2(0.06711056, 0.00583715))));\n" +
            "    float peak = max(col.r, max(col.g, col.b));\n" +
            "    float mask = smoothstep(0.0, 0.025, col.a) * smoothstep(0.0, 0.012, peak);\n" +
            "    float dither = (ign1 - ign2) * (1.15 / 255.0) * mask;\n" +
            "\n" +
            "    col.rgb = clamp(col.rgb + dither, float3(0.0), float3(col.a));\n" +
            "    return half4(col);\n" +
            "}\n";

    private static volatile boolean sAgslUnavailable = false;

    private final Paint drawPaint;
    private final Paint agslPaint;
    private final Paint backdropDrawPaint;
    private final float[] meshVerts = new float[32]; // 4x4 vertices * (x, y)
    private final float[] backdropMeshVerts = new float[32];
    private final float[] layoutZones = new float[8]; // availL, availT, availR, availB, vL, vT, vR, vB
    private final int[] tmpScreenLoc = new int[2];

    private Bitmap displayBitmap;
    @Nullable
    private BitmapShader glowBitmapShader;
    @Nullable
    private Object runtimeShaderObj; // android.graphics.RuntimeShader на API 33+

    private long contentGeneration = 0L;
    private long pixelGeneration = 0L;
    private long cachedAgslPixelGen = -1L;
    private float cachedAL = Float.NaN, cachedAT = Float.NaN, cachedAR = Float.NaN, cachedAB = Float.NaN;
    private float cachedVL = Float.NaN, cachedVT = Float.NaN, cachedVR = Float.NaN, cachedVB = Float.NaN;
    private int cachedTexW = -1, cachedTexH = -1;
    private float cachedIntensity = Float.NaN;

    @Nullable
    private Runnable onContentUpdatedListener;

    private float currentIntensity = 1.0f;
    private ValueAnimator intensityAnimator;

    private RectF customVideoBounds = null;
    private RectF availableBounds = null;
    private float videoAspectRatio = 16f / 9f;

    public AmbientLightView(Context context) {
        this(context, null);
    }

    public AmbientLightView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public AmbientLightView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);

        drawPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        drawPaint.setDither(true);

        agslPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        agslPaint.setDither(true);

        backdropDrawPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        backdropDrawPaint.setDither(true);

        setBackgroundColor(Color.TRANSPARENT);
        // На Android 15+ (ARR) полноэкранный AmbientLightView с обновлением 24 FPS
        // не должен голосовать за снижение герцовки окна при жестах и скролле.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE);
        }
    }

    public void setOnContentUpdatedListener(@Nullable Runnable listener) {
        this.onContentUpdatedListener = listener;
    }

    public long getContentGeneration() {
        return contentGeneration;
    }

    /**
     * Возвращает итоговую видимую прозрачность подсветки на экране [0..1]
     * с учётом currentIntensity и alpha/visibility родительских контейнеров.
     */
    public float getEffectiveAlpha() {
        if (!isAttachedToWindow() || !isShown() || getVisibility() != VISIBLE
                || displayBitmap == null || displayBitmap.isRecycled()) {
            return 0f;
        }
        float alpha = Math.max(0f, Math.min(1f, currentIntensity));
        View current = this;
        int depth = 0;
        while (current != null && depth < 12) {
            if (current.getVisibility() != VISIBLE) {
                return 0f;
            }
            alpha *= current.getAlpha();
            if (alpha <= 0.005f) {
                return 0f;
            }
            android.view.ViewParent parent = current.getParent();
            current = (parent instanceof View) ? (View) parent : null;
            depth++;
        }
        return Math.max(0f, Math.min(1f, alpha));
    }

    private void notifyContentUpdated() {
        contentGeneration++;
        Runnable listener = onContentUpdatedListener;
        if (listener != null) {
            listener.run();
        }
    }

    /**
     * Обновляет предрассчитанное поле краевого рассеивания (GLOW_WIDTH x GLOW_HEIGHT).
     */
    public void updateSamplePixels(int[] pixels, int width, int height) {
        if (pixels == null || pixels.length < width * height || getVisibility() != VISIBLE) {
            return;
        }

        try {
            if (displayBitmap == null || displayBitmap.isRecycled()
                    || displayBitmap.getWidth() != width || displayBitmap.getHeight() != height) {
                if (displayBitmap != null && !displayBitmap.isRecycled()) {
                    displayBitmap.recycle();
                }
                displayBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            }

            displayBitmap.setPixels(pixels, 0, width, 0, 0, width, height);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !sAgslUnavailable) {
                BitmapShader shader = new BitmapShader(displayBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                shader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
                glowBitmapShader = shader;
            } else {
                glowBitmapShader = null;
            }
            pixelGeneration++;
            notifyContentUpdated();
            invalidate();
        } catch (Exception e) {
            Log.e(TAG, "Error updating sample pixels", e);
        }
    }

    public void setVideoAspectRatio(float aspect) {
        if (aspect > 0 && Math.abs(this.videoAspectRatio - aspect) > 0.01f) {
            this.videoAspectRatio = aspect;
            notifyContentUpdated();
            invalidate();
        }
    }

    public void setCustomVideoBounds(float left, float top, float right, float bottom) {
        if (customVideoBounds == null) {
            customVideoBounds = new RectF(left, top, right, bottom);
            notifyContentUpdated();
            invalidate();
        } else if (Math.abs(customVideoBounds.left - left) >= 0.5f
                || Math.abs(customVideoBounds.top - top) >= 0.5f
                || Math.abs(customVideoBounds.right - right) >= 0.5f
                || Math.abs(customVideoBounds.bottom - bottom) >= 0.5f) {
            customVideoBounds.set(left, top, right, bottom);
            notifyContentUpdated();
            invalidate();
        }
    }

    public void clearCustomVideoBounds() {
        if (customVideoBounds != null) {
            customVideoBounds = null;
            notifyContentUpdated();
            invalidate();
        }
    }

    public void setAvailableBounds(float left, float top, float right, float bottom) {
        if (availableBounds == null) {
            availableBounds = new RectF(left, top, right, bottom);
            notifyContentUpdated();
            invalidate();
        } else if (Math.abs(availableBounds.left - left) >= 0.5f
                || Math.abs(availableBounds.top - top) >= 0.5f
                || Math.abs(availableBounds.right - right) >= 0.5f
                || Math.abs(availableBounds.bottom - bottom) >= 0.5f) {
            availableBounds.set(left, top, right, bottom);
            notifyContentUpdated();
            invalidate();
        }
    }

    public void clearAvailableBounds() {
        if (availableBounds != null) {
            availableBounds = null;
            notifyContentUpdated();
            invalidate();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != oldw || h != oldh) {
            notifyContentUpdated();
        }
    }

    private boolean computeLayoutZones(int viewW, int viewH, float[] outZones) {
        float availL = 0f;
        float availT = 0f;
        float availR = viewW;
        float availB = viewH;

        if (availableBounds != null && availableBounds.width() > 0 && availableBounds.height() > 0) {
            availL = Math.max(0f, availableBounds.left);
            availT = Math.max(0f, availableBounds.top);
            availR = Math.min((float) viewW, availableBounds.right);
            availB = Math.min((float) viewH, availableBounds.bottom);
        }

        if (availR <= availL || availB <= availT) {
            return false;
        }

        float vL, vT, vR, vB;
        if (customVideoBounds != null && customVideoBounds.width() > 0 && customVideoBounds.height() > 0) {
            vL = customVideoBounds.left;
            vT = customVideoBounds.top;
            vR = customVideoBounds.right;
            vB = customVideoBounds.bottom;
        } else {
            float aspect = videoAspectRatio > 0 ? videoAspectRatio : 16f / 9f;
            float fullVideoW = Math.min((float) viewW, (float) viewH * aspect);
            float fullVideoH = Math.min((float) viewH, (float) viewW / aspect);
            vL = (viewW - fullVideoW) * 0.5f;
            vT = (viewH - fullVideoH) * 0.5f;
            vR = vL + fullVideoW;
            vB = vT + fullVideoH;
        }

        float x1 = Math.max(availL, Math.min(availR, vL));
        float x2 = Math.max(x1, Math.min(availR, vR));
        float y1 = Math.max(availT, Math.min(availB, vT));
        float y2 = Math.max(y1, Math.min(availB, vB));

        outZones[0] = availL;
        outZones[1] = availT;
        outZones[2] = availR;
        outZones[3] = availB;
        outZones[4] = x1;
        outZones[5] = y1;
        outZones[6] = x2;
        outZones[7] = y2;
        return true;
    }

    private boolean computeMeshVerts(int viewW, int viewH, float[] outVerts) {
        if (!computeLayoutZones(viewW, viewH, layoutZones)) {
            return false;
        }
        float x0 = layoutZones[0];
        float y0 = layoutZones[1];
        float x3 = layoutZones[2];
        float y3 = layoutZones[3];
        float x1 = layoutZones[4];
        float y1 = layoutZones[5];
        float x2 = layoutZones[6];
        float y2 = layoutZones[7];

        // Заполняем 4x4 вершины 3x3 сетки: края ровно по [avail .. video], центр [video]
        outVerts[0]  = x0; outVerts[1]  = y0;
        outVerts[2]  = x1; outVerts[3]  = y0;
        outVerts[4]  = x2; outVerts[5]  = y0;
        outVerts[6]  = x3; outVerts[7]  = y0;

        outVerts[8]  = x0; outVerts[9]  = y1;
        outVerts[10] = x1; outVerts[11] = y1;
        outVerts[12] = x2; outVerts[13] = y1;
        outVerts[14] = x3; outVerts[15] = y1;

        outVerts[16] = x0; outVerts[17] = y2;
        outVerts[18] = x1; outVerts[19] = y2;
        outVerts[20] = x2; outVerts[21] = y2;
        outVerts[22] = x3; outVerts[23] = y2;

        outVerts[24] = x0; outVerts[25] = y3;
        outVerts[26] = x1; outVerts[27] = y3;
        outVerts[28] = x2; outVerts[29] = y3;
        outVerts[30] = x3; outVerts[31] = y3;
        return true;
    }

    /**
     * Отрисовывает текущую 3x3-сетку подсветки в единый буфер заднего фона матового стекла
     * с точным сохранением экранных координат, затухания cinemaFalloff и текущей прозрачности.
     */
    public boolean drawIntoBackdrop(@NonNull Canvas dstCanvas,
                                    float backdropScreenX,
                                    float backdropScreenY,
                                    float backdropScreenW,
                                    float backdropScreenH,
                                    int dstW,
                                    int dstH) {
        if (backdropScreenW <= 1f || backdropScreenH <= 1f || dstW <= 0 || dstH <= 0) {
            return false;
        }
        int viewW = getWidth();
        int viewH = getHeight();
        if (viewW <= 0 || viewH <= 0) {
            return false;
        }
        float effectiveAlpha = getEffectiveAlpha();
        if (effectiveAlpha <= 0.005f || displayBitmap == null || displayBitmap.isRecycled()) {
            return false;
        }
        if (!computeMeshVerts(viewW, viewH, backdropMeshVerts)) {
            return false;
        }

        getLocationOnScreen(tmpScreenLoc);
        float ambientScreenX = tmpScreenLoc[0];
        float ambientScreenY = tmpScreenLoc[1];
        float scaleToDstX = dstW / backdropScreenW;
        float scaleToDstY = dstH / backdropScreenH;
        float offsetX = ambientScreenX - backdropScreenX;
        float offsetY = ambientScreenY - backdropScreenY;

        for (int i = 0; i < 32; i += 2) {
            backdropMeshVerts[i] = (backdropMeshVerts[i] + offsetX) * scaleToDstX;
            backdropMeshVerts[i + 1] = (backdropMeshVerts[i + 1] + offsetY) * scaleToDstY;
        }

        backdropDrawPaint.setAlpha(Math.round(effectiveAlpha * 255f));
        dstCanvas.drawBitmapMesh(displayBitmap, 3, 3, backdropMeshVerts, 0, null, 0, backdropDrawPaint);
        return true;
    }

    private boolean drawWithAgslShader(@NonNull Canvas canvas,
                                       float availL, float availT, float availR, float availB,
                                       float vL, float vT, float vR, float vB) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || sAgslUnavailable
                || !canvas.isHardwareAccelerated()) {
            return false;
        }
        BitmapShader inputShader = glowBitmapShader;
        if (inputShader == null && displayBitmap != null && !displayBitmap.isRecycled()) {
            inputShader = new BitmapShader(displayBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            inputShader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            glowBitmapShader = inputShader;
        }
        if (inputShader == null || displayBitmap == null || displayBitmap.isRecycled()) {
            return false;
        }

        try {
            RuntimeShader shader;
            boolean shaderDirty = false;
            if (runtimeShaderObj instanceof RuntimeShader) {
                shader = (RuntimeShader) runtimeShaderObj;
            } else {
                shader = new RuntimeShader(AMBIENT_GLOW_AGSL);
                runtimeShaderObj = shader;
                cachedAgslPixelGen = -1L;
                cachedAL = Float.NaN;
                cachedVL = Float.NaN;
                cachedTexW = -1;
                cachedTexH = -1;
                cachedIntensity = Float.NaN;
                shaderDirty = true;
            }

            if (cachedAgslPixelGen != pixelGeneration) {
                shader.setInputShader("uGlow", inputShader);
                cachedAgslPixelGen = pixelGeneration;
                shaderDirty = true;
            }

            int texW = displayBitmap.getWidth();
            int texH = displayBitmap.getHeight();
            if (cachedTexW != texW || cachedTexH != texH) {
                shader.setFloatUniform("uTexSize", (float) texW, (float) texH);
                cachedTexW = texW;
                cachedTexH = texH;
                shaderDirty = true;
            }

            if (Float.isNaN(cachedAL)
                    || Math.abs(availL - cachedAL) >= 0.25f
                    || Math.abs(availT - cachedAT) >= 0.25f
                    || Math.abs(availR - cachedAR) >= 0.25f
                    || Math.abs(availB - cachedAB) >= 0.25f) {
                shader.setFloatUniform("uAvail", availL, availT, availR, availB);
                cachedAL = availL;
                cachedAT = availT;
                cachedAR = availR;
                cachedAB = availB;
                shaderDirty = true;
            }

            if (Float.isNaN(cachedVL)
                    || Math.abs(vL - cachedVL) >= 0.25f
                    || Math.abs(vT - cachedVT) >= 0.25f
                    || Math.abs(vR - cachedVR) >= 0.25f
                    || Math.abs(vB - cachedVB) >= 0.25f) {
                shader.setFloatUniform("uVideo", vL, vT, vR, vB);
                cachedVL = vL;
                cachedVT = vT;
                cachedVR = vR;
                cachedVB = vB;
                shaderDirty = true;
            }

            float intensity = Math.max(0f, Math.min(1f, currentIntensity));
            if (Float.isNaN(cachedIntensity) || Math.abs(intensity - cachedIntensity) > 1e-4f) {
                shader.setFloatUniform("uIntensity", intensity);
                cachedIntensity = intensity;
                shaderDirty = true;
            }

            if (shaderDirty || agslPaint.getShader() != shader) {
                agslPaint.setShader(shader);
            }

            canvas.drawRect(availL, availT, availR, availB, agslPaint);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "AGSL ambient shader unavailable, falling back to drawBitmapMesh", t);
            sAgslUnavailable = true;
            runtimeShaderObj = null;
            glowBitmapShader = null;
            agslPaint.setShader(null);
            return false;
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);

        int viewW = getWidth();
        int viewH = getHeight();
        if (viewW <= 0 || viewH <= 0 || getVisibility() != VISIBLE) {
            return;
        }

        if (displayBitmap == null || displayBitmap.isRecycled()) {
            return;
        }

        try {
            if (!computeLayoutZones(viewW, viewH, layoutZones)) {
                return;
            }

            if (drawWithAgslShader(
                    canvas,
                    layoutZones[0], layoutZones[1], layoutZones[2], layoutZones[3],
                    layoutZones[4], layoutZones[5], layoutZones[6], layoutZones[7])) {
                return;
            }

            if (!computeMeshVerts(viewW, viewH, meshVerts)) {
                return;
            }
            drawPaint.setAlpha((int) (currentIntensity * 255));
            canvas.drawBitmapMesh(displayBitmap, 3, 3, meshVerts, 0, null, 0, drawPaint);
        } catch (Exception e) {
            Log.e(TAG, "Error in onDraw", e);
        }
    }

    public void dimToIntensity(float targetIntensity) {
        if (intensityAnimator != null && intensityAnimator.isRunning()) {
            intensityAnimator.cancel();
        }

        final float startIntensity = currentIntensity;
        intensityAnimator = ValueAnimator.ofFloat(startIntensity, targetIntensity);
        intensityAnimator.setDuration(250);
        intensityAnimator.setInterpolator(new DecelerateInterpolator());
        intensityAnimator.addUpdateListener(animation -> {
            currentIntensity = (float) animation.getAnimatedValue();
            notifyContentUpdated();
            invalidate();
        });
        intensityAnimator.start();
    }

    public void suspend() {
        if (intensityAnimator != null && intensityAnimator.isRunning()) {
            intensityAnimator.cancel();
        }
        notifyContentUpdated();
    }

    public void resume() {
        setVisibility(VISIBLE);
        notifyContentUpdated();
        invalidate();
    }

    public void pauseAnimations() {
        suspend();
    }

    public void resumeAnimations() {
        resume();
    }

    public void setColors(int[] left, int[] top, int[] right, int[] bottom) {
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (intensityAnimator != null) {
            intensityAnimator.cancel();
            intensityAnimator = null;
        }
        glowBitmapShader = null;
        runtimeShaderObj = null;
        cachedAgslPixelGen = -1L;
        agslPaint.setShader(null);
        if (displayBitmap != null && !displayBitmap.isRecycled()) {
            displayBitmap.recycle();
            displayBitmap = null;
        }
    }
}
