package com.example.animelib.ui.views;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.view.ViewParent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.animelib.R;
import com.example.animelib.managers.PlayerBackdropBlurManager;
import com.example.animelib.util.DesignTokens;

import java.lang.ref.WeakReference;

/**
 * Drawable активного матового стекла (зернистое оптическое размытие) для HUD-элементов плеера.
 *
 * - На Android 13+ (API 33+): единый аппаратный AGSL RuntimeShader выполняет оптическое
 *   микро-рассеивание (преломление живого размытого видеокадра по мелкозернистой матрице стекла),
 *   добавляет тактильную кристаллическую зернистость, тёмную тонировку и мягкий верхний блик
 *   за один проход GPU без saveLayer и clipPath.
 * - На Android 10–12 (API 29–32): многослойный аппаратный Canvas с тем же живым
 *   размытым видеокадром, бесшовным тайлингом матовой зернистости, верхним бликом и тонкой рамкой.
 */
public class FrostedGlassDrawable extends Drawable {

    private final int disabledBgNormal;
    private final int disabledBgSelected;
    private final int fallbackBgNormal;
    private final int fallbackBgSelected;
    private final int tintOverlayNormal;
    private final int tintOverlaySelected;
    private final int strokeSelectedColor;
    private final int strokeTopColor;
    private final int strokeBottomColor;
    private final int strokeFallbackColor;
    private final int sheenTopColor;
    private final int sheenBottomColor;
    private final int strokeBaseColor;
    private final float strokeSelectedWidthPx;
    private final float strokeNormalWidthPx;

    // Оптимизированный AGSL-шейдер оптического матового зернистого стекла (API 33+):
    // - 1x hash32 вместо 2x hash22 (-45% ALU на пиксель)
    // - единый общий BitmapShader из PlayerBackdropBlurManager + прямое UV-преобразование через uniform
    private static final String FROSTED_GLASS_AGSL =
            "uniform shader uBackdrop;\n" +
            "uniform float2 uSize;\n" +
            "uniform float2 uBackdropScale;\n" +
            "uniform float2 uBackdropOffset;\n" +
            "uniform float uCellSize;\n" +
            "uniform float uScatterPx;\n" +
            "uniform float4 uTintColor;\n" +
            "uniform float uGrainStrength;\n" +
            "uniform float uSheenStrength;\n" +
            "\n" +
            "float3 hash32(float2 p) {\n" +
            "    float3 p3 = fract(float3(p.xyx) * float3(0.1031, 0.1030, 0.0973));\n" +
            "    p3 += dot(p3, p3.yxz + 33.33);\n" +
            "    return fract((p3.xxy + p3.yzz) * p3.zyx);\n" +
            "}\n" +
            "\n" +
            "half4 main(float2 fragCoord) {\n" +
            "    float2 grainCell = floor(fragCoord / uCellSize);\n" +
            "    float3 rnd = hash32(grainCell);\n" +
            "\n" +
            "    float2 jitter = (rnd.xy - 0.5) * uScatterPx;\n" +
            "    float2 uv = (fragCoord + jitter) * uBackdropScale + uBackdropOffset;\n" +
            "    half3 bg = uBackdrop.eval(uv).rgb;\n" +
            "\n" +
            "    half3 color = mix(bg, half3(uTintColor.rgb), half(uTintColor.a));\n" +
            "\n" +
            "    float grain = (rnd.z * 2.0) - 1.0;\n" +
            "    color += half3(grain * uGrainStrength);\n" +
            "\n" +
            "    float inv = 1.0 - clamp(fragCoord.y / max(uSize.y, 1.0), 0.0, 1.0);\n" +
            "    float topSheen = inv * inv * inv * uSheenStrength;\n" +
            "    color += half3(topSheen);\n" +
            "\n" +
            "    return half4(clamp(color, half3(0.0), half3(1.0)), 1.0);\n" +
            "}\n";

    private static volatile boolean sAgslUnavailable = false;

    private final WeakReference<View> hostViewRef;
    private final PlayerBackdropBlurManager manager;
    private final float cornerRadiusPx;
    private final boolean isPill;
    private final float density;
    private final float grainCellSize;
    private final float scatterPx;

    private boolean isSelected;
    private int drawableAlpha = 255;

    private final RectF boundsRect = new RectF();
    private final RectF strokeRect = new RectF();
    private final Matrix backdropMatrix = new Matrix();
    private final Matrix grainMatrix = new Matrix();
    private final int[] tmpViewLoc = new int[2];
    private final float[] tmpTotalScale = new float[2];

    private final Paint agslPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint backdropPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grainPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    @Nullable
    private final BitmapShader[] fallbackBackdropShaders = new BitmapShader[3];
    @Nullable
    private final Bitmap[] fallbackBackdropBitmaps = new Bitmap[3];

    @Nullable
    private BitmapShader grainShader;
    @Nullable
    private Object runtimeShaderObj; // android.graphics.RuntimeShader на API 33+

    // Кэш состояния AGSL uniform-переменных для исключения лишних JNI-вызовов
    private long cachedAgslFrameGen = -1L;
    private int cachedAgslWidth = -1;
    private int cachedAgslHeight = -1;
    private boolean cachedAgslSelectedValid = false;
    private boolean cachedAgslSelected = false;
    private float cachedAgslScaleX = Float.NaN;
    private float cachedAgslScaleY = Float.NaN;
    private float cachedAgslOffsetX = Float.NaN;
    private float cachedAgslOffsetY = Float.NaN;

    private float lastSheenHeight = -1f;
    private float lastBorderHeight = -1f;
    private boolean lastBorderSelected = false;

    // Последняя отрисованная геометрия (для детекции движения при скролле/анимации)
    private int lastDrawnViewX = Integer.MIN_VALUE;
    private int lastDrawnViewY = Integer.MIN_VALUE;
    private float lastDrawnScaleX = 1f;
    private float lastDrawnScaleY = 1f;
    private float lastDrawnVideoX = Float.NaN;
    private float lastDrawnVideoY = Float.NaN;
    private float lastDrawnVideoW = Float.NaN;
    private float lastDrawnVideoH = Float.NaN;

    public FrostedGlassDrawable(@NonNull View hostView,
                                @NonNull PlayerBackdropBlurManager manager,
                                float cornerRadiusPx,
                                boolean isPill,
                                boolean selected) {
        this.hostViewRef = new WeakReference<>(hostView);
        this.manager = manager;
        this.cornerRadiusPx = cornerRadiusPx;
        this.isPill = isPill;
        this.density = manager.getDensity();
        this.grainCellSize = Math.max(1.0f, (float) Math.floor(density * 0.58f + 0.5f));
        this.scatterPx = 4.5f * density;
        this.isSelected = selected;

        Context ctx = hostView.getContext();
        this.disabledBgNormal = DesignTokens.color(ctx, R.color.ds_player_glass_bg);
        this.disabledBgSelected = DesignTokens.color(ctx, R.color.ds_player_glass_bg);
        this.fallbackBgNormal = DesignTokens.color(ctx, R.color.ds_player_glass_fallback_normal);
        this.fallbackBgSelected = DesignTokens.color(ctx, R.color.ds_player_glass_fallback_selected);
        this.tintOverlayNormal = DesignTokens.color(ctx, R.color.ds_player_glass_tint_normal);
        this.tintOverlaySelected = DesignTokens.color(ctx, R.color.ds_player_glass_tint_selected);
        this.strokeSelectedColor = DesignTokens.color(ctx, R.color.ds_player_glass_stroke_active);
        this.strokeTopColor = DesignTokens.color(ctx, R.color.ds_player_glass_stroke_top);
        this.strokeBottomColor = DesignTokens.color(ctx, R.color.ds_player_glass_stroke_bottom);
        this.strokeFallbackColor = DesignTokens.color(ctx, R.color.ds_player_glass_stroke_fallback);
        this.strokeBaseColor = DesignTokens.color(ctx, R.color.ds_player_text_primary);
        this.sheenTopColor = DesignTokens.withAlpha(this.strokeBaseColor, 0.05f);
        this.sheenBottomColor = DesignTokens.withAlpha(this.strokeBaseColor, 0f);
        this.strokeSelectedWidthPx = DesignTokens.dimen(ctx, R.dimen.ds_stroke_thin);
        this.strokeNormalWidthPx = DesignTokens.dimen(ctx, R.dimen.ds_stroke_hairline);

        strokePaint.setStyle(Paint.Style.STROKE);
        updateStrokeStyle(0f);
    }

    @Nullable
    public View getHostView() {
        return hostViewRef.get();
    }

    public void setSelectedState(boolean selected) {
        if (this.isSelected != selected) {
            this.isSelected = selected;
            lastBorderHeight = -1f;
            invalidateSelf();
        }
    }

    public void cleanup() {
        for (int i = 0; i < fallbackBackdropShaders.length; i++) {
            fallbackBackdropShaders[i] = null;
            fallbackBackdropBitmaps[i] = null;
        }
        grainShader = null;
        runtimeShaderObj = null;
        cachedAgslFrameGen = -1L;
        cachedAgslSelectedValid = false;
        agslPaint.setShader(null);
        backdropPaint.setShader(null);
        sheenPaint.setShader(null);
        grainPaint.setShader(null);
        strokePaint.setShader(null);
        hostViewRef.clear();
    }

    public boolean hasGeometryChangedOnScreen(float videoX, float videoY, float videoW, float videoH) {
        View host = hostViewRef.get();
        if (host == null) return false;
        computeTotalScale(host, tmpTotalScale);
        return hasGeometryChangedOnScreen(videoX, videoY, videoW, videoH, tmpTotalScale[0], tmpTotalScale[1]);
    }

    public boolean hasGeometryChangedOnScreen(float videoX, float videoY, float videoW, float videoH,
                                       float totalScaleX, float totalScaleY) {
        View host = hostViewRef.get();
        if (host == null) return false;
        host.getLocationOnScreen(tmpViewLoc);
        return Math.abs(tmpViewLoc[0] - lastDrawnViewX) >= 1
                || Math.abs(tmpViewLoc[1] - lastDrawnViewY) >= 1
                || Math.abs(totalScaleX - lastDrawnScaleX) > 0.005f
                || Math.abs(totalScaleY - lastDrawnScaleY) > 0.005f
                || Math.abs(videoX - lastDrawnVideoX) >= 1f
                || Math.abs(videoY - lastDrawnVideoY) >= 1f
                || Math.abs(videoW - lastDrawnVideoW) >= 1f
                || Math.abs(videoH - lastDrawnVideoH) >= 1f;
    }

    @Override
    protected void onBoundsChange(@NonNull Rect bounds) {
        super.onBoundsChange(bounds);
        boundsRect.set(bounds);
        lastSheenHeight = -1f;
        lastBorderHeight = -1f;
    }

    @Override
    public void draw(@NonNull Canvas canvas) {
        Rect bounds = getBounds();
        int width = bounds.width();
        int height = bounds.height();
        if (width <= 0 || height <= 0) return;

        boundsRect.set(bounds);
        float radius = isPill ? (Math.min(width, height) * 0.5f) : cornerRadiusPx;

        if (!manager.isEnabled()) {
            tintPaint.setColor(isSelected ? disabledBgSelected : disabledBgNormal);
            tintPaint.setAlpha(scaleAlpha(tintPaint.getAlpha()));
            canvas.drawRoundRect(boundsRect, radius, radius, tintPaint);

            updateStrokeStyle(height);
            float halfStroke = strokePaint.getStrokeWidth() * 0.5f;
            strokeRect.set(
                    boundsRect.left + halfStroke,
                    boundsRect.top + halfStroke,
                    boundsRect.right - halfStroke,
                    boundsRect.bottom - halfStroke
            );
            float strokeRadius = Math.max(0f, radius - halfStroke);
            canvas.drawRoundRect(strokeRect, strokeRadius, strokeRadius, strokePaint);
            return;
        }

        manager.notifyDrawableDrawn();

        View host = hostViewRef.get();
        Bitmap backdrop = manager.getCompositeBackdropBitmap();
        float backdropW = manager.getBackdropScreenW();
        float backdropH = manager.getBackdropScreenH();

        boolean drewLiveBackdrop = false;

        if (host != null && backdrop != null && backdropW > 1f && backdropH > 1f) {
            long gen = manager.getFrameGeneration();

            host.getLocationOnScreen(tmpViewLoc);
            float viewX = tmpViewLoc[0];
            float viewY = tmpViewLoc[1];
            computeTotalScale(host, tmpTotalScale);
            float totalScaleX = tmpTotalScale[0];
            float totalScaleY = tmpTotalScale[1];
            float backdropX = manager.getBackdropScreenX();
            float backdropY = manager.getBackdropScreenY();

            lastDrawnViewX = tmpViewLoc[0];
            lastDrawnViewY = tmpViewLoc[1];
            lastDrawnScaleX = totalScaleX;
            lastDrawnScaleY = totalScaleY;
            lastDrawnVideoX = backdropX;
            lastDrawnVideoY = backdropY;
            lastDrawnVideoW = backdropW;
            lastDrawnVideoH = backdropH;

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !sAgslUnavailable) {
                BitmapShader sharedShader = manager.getSharedCompositeShader();
                if (sharedShader != null) {
                    float compPerScreenX = PlayerBackdropBlurManager.COMPOSITE_WIDTH / backdropW;
                    float compPerScreenY = PlayerBackdropBlurManager.COMPOSITE_HEIGHT / backdropH;
                    float uvScaleX = totalScaleX * compPerScreenX;
                    float uvScaleY = totalScaleY * compPerScreenY;
                    float uvOffsetX = (viewX - backdropX - bounds.left * totalScaleX) * compPerScreenX;
                    float uvOffsetY = (viewY - backdropY - bounds.top * totalScaleY) * compPerScreenY;
                    drewLiveBackdrop = drawWithAgslShader(
                            canvas, width, height, radius, sharedShader, gen,
                            uvScaleX, uvScaleY, uvOffsetX, uvOffsetY);
                }
            }

            if (!drewLiveBackdrop) {
                int slot = manager.getFrontCompositeSlotIndex();
                BitmapShader fallbackShader = null;
                if (slot >= 0 && slot < fallbackBackdropShaders.length) {
                    if (fallbackBackdropShaders[slot] == null || fallbackBackdropBitmaps[slot] != backdrop) {
                        fallbackBackdropShaders[slot] = new BitmapShader(backdrop, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                        fallbackBackdropBitmaps[slot] = backdrop;
                    }
                    fallbackShader = fallbackBackdropShaders[slot];
                } else {
                    fallbackShader = new BitmapShader(backdrop, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                }
                float invScaleX = totalScaleX > 0.01f ? (1f / totalScaleX) : 1f;
                float invScaleY = totalScaleY > 0.01f ? (1f / totalScaleY) : 1f;
                float sx = (backdropW / (float) PlayerBackdropBlurManager.COMPOSITE_WIDTH) * invScaleX;
                float sy = (backdropH / (float) PlayerBackdropBlurManager.COMPOSITE_HEIGHT) * invScaleY;
                float tx = (backdropX - viewX) * invScaleX + bounds.left;
                float ty = (backdropY - viewY) * invScaleY + bounds.top;

                backdropMatrix.reset();
                backdropMatrix.setScale(sx, sy);
                backdropMatrix.postTranslate(tx, ty);
                fallbackShader.setLocalMatrix(backdropMatrix);

                backdropPaint.setShader(fallbackShader);
                backdropPaint.setAlpha(drawableAlpha);
                canvas.drawRoundRect(boundsRect, radius, radius, backdropPaint);

                tintPaint.setColor(isSelected ? tintOverlaySelected : tintOverlayNormal);
                tintPaint.setAlpha(scaleAlpha(tintPaint.getAlpha()));
                canvas.drawRoundRect(boundsRect, radius, radius, tintPaint);

                drawSheenAndGrainFallback(canvas, height, radius);
                drewLiveBackdrop = true;
            }
        }

        if (!drewLiveBackdrop) {
            tintPaint.setColor(isSelected ? fallbackBgSelected : fallbackBgNormal);
            tintPaint.setAlpha(scaleAlpha(tintPaint.getAlpha()));
            canvas.drawRoundRect(boundsRect, radius, radius, tintPaint);
            drawSheenAndGrainFallback(canvas, height, radius);
        }

        // Тонкая стеклянная окантовка (верхний край чуть светлее для объёма матового стекла)
        updateStrokeStyle(height);
        float halfStroke = strokePaint.getStrokeWidth() * 0.5f;
        strokeRect.set(
                boundsRect.left + halfStroke,
                boundsRect.top + halfStroke,
                boundsRect.right - halfStroke,
                boundsRect.bottom - halfStroke
        );
        float strokeRadius = Math.max(0f, radius - halfStroke);
        canvas.drawRoundRect(strokeRect, strokeRadius, strokeRadius, strokePaint);
    }

    private boolean drawWithAgslShader(@NonNull Canvas canvas,
                                       int width,
                                       int height,
                                       float radius,
                                       @NonNull BitmapShader sharedBackdropShader,
                                       long frameGen,
                                       float uvScaleX,
                                       float uvScaleY,
                                       float uvOffsetX,
                                       float uvOffsetY) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return false;
        }
        try {
            RuntimeShader shader;
            boolean shaderDirty = false;
            if (runtimeShaderObj instanceof RuntimeShader) {
                shader = (RuntimeShader) runtimeShaderObj;
            } else {
                shader = new RuntimeShader(FROSTED_GLASS_AGSL);
                shader.setFloatUniform("uCellSize", grainCellSize);
                shader.setFloatUniform("uScatterPx", scatterPx);
                runtimeShaderObj = shader;
                cachedAgslFrameGen = -1L;
                cachedAgslWidth = -1;
                cachedAgslHeight = -1;
                cachedAgslSelectedValid = false;
                cachedAgslScaleX = Float.NaN;
                cachedAgslOffsetX = Float.NaN;
                shaderDirty = true;
            }

            if (cachedAgslFrameGen != frameGen) {
                shader.setInputShader("uBackdrop", sharedBackdropShader);
                cachedAgslFrameGen = frameGen;
                shaderDirty = true;
            }

            if (cachedAgslWidth != width || cachedAgslHeight != height) {
                shader.setFloatUniform("uSize", (float) width, (float) height);
                cachedAgslWidth = width;
                cachedAgslHeight = height;
                shaderDirty = true;
            }

            if (Float.isNaN(cachedAgslScaleX)
                    || Math.abs(uvScaleX - cachedAgslScaleX) > 1e-4f
                    || Math.abs(uvScaleY - cachedAgslScaleY) > 1e-4f) {
                shader.setFloatUniform("uBackdropScale", uvScaleX, uvScaleY);
                cachedAgslScaleX = uvScaleX;
                cachedAgslScaleY = uvScaleY;
                shaderDirty = true;
            }

            if (Float.isNaN(cachedAgslOffsetX)
                    || Math.abs(uvOffsetX - cachedAgslOffsetX) > 1e-3f
                    || Math.abs(uvOffsetY - cachedAgslOffsetY) > 1e-3f) {
                shader.setFloatUniform("uBackdropOffset", uvOffsetX, uvOffsetY);
                cachedAgslOffsetX = uvOffsetX;
                cachedAgslOffsetY = uvOffsetY;
                shaderDirty = true;
            }

            if (!cachedAgslSelectedValid || cachedAgslSelected != isSelected) {
                int tintColor = isSelected ? tintOverlaySelected : tintOverlayNormal;
                shader.setFloatUniform(
                        "uTintColor",
                        Color.red(tintColor) / 255f,
                        Color.green(tintColor) / 255f,
                        Color.blue(tintColor) / 255f,
                        Color.alpha(tintColor) / 255f
                );
                if (isSelected) {
                    shader.setFloatUniform("uGrainStrength", 0.040f);
                    shader.setFloatUniform("uSheenStrength", 0.034f);
                } else {
                    shader.setFloatUniform("uGrainStrength", 0.042f);
                    shader.setFloatUniform("uSheenStrength", 0.026f);
                }
                cachedAgslSelected = isSelected;
                cachedAgslSelectedValid = true;
                shaderDirty = true;
            }

            if (shaderDirty || agslPaint.getShader() != shader) {
                agslPaint.setShader(shader);
            }
            agslPaint.setAlpha(drawableAlpha);
            canvas.drawRoundRect(boundsRect, radius, radius, agslPaint);
            return true;
        } catch (Throwable ignored) {
            sAgslUnavailable = true;
            runtimeShaderObj = null;
            return false;
        }
    }

    private void drawSheenAndGrainFallback(@NonNull Canvas canvas, float height, float radius) {
        if (Math.abs(height - lastSheenHeight) > 0.5f) {
            lastSheenHeight = height;
            sheenPaint.setShader(new LinearGradient(
                    0f, boundsRect.top,
                    0f, boundsRect.top + height * 0.45f,
                    sheenTopColor,
                    sheenBottomColor,
                    Shader.TileMode.CLAMP
            ));
        }
        sheenPaint.setAlpha(drawableAlpha);
        canvas.drawRoundRect(boundsRect, radius, radius, sheenPaint);

        if (grainShader == null) {
            Bitmap grainBmp = PlayerBackdropBlurManager.getSharedGrainBitmap();
            grainShader = new BitmapShader(grainBmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
            float grainScale = Math.max(1.0f, (float) Math.floor(density * 0.58f + 0.5f));
            grainMatrix.reset();
            grainMatrix.setScale(grainScale, grainScale);
            grainShader.setLocalMatrix(grainMatrix);
            grainPaint.setShader(grainShader);
        }
        grainPaint.setAlpha(drawableAlpha);
        canvas.drawRoundRect(boundsRect, radius, radius, grainPaint);
    }

    private void updateStrokeStyle(float height) {
        if (Math.abs(height - lastBorderHeight) <= 0.5f && isSelected == lastBorderSelected) {
            strokePaint.setAlpha(drawableAlpha);
            return;
        }
        lastBorderHeight = height;
        lastBorderSelected = isSelected;

        if (isSelected) {
            strokePaint.setShader(null);
            strokePaint.setStrokeWidth(strokeSelectedWidthPx);
            strokePaint.setColor(strokeSelectedColor);
            strokePaint.setAlpha(drawableAlpha);
        } else {
            strokePaint.setStrokeWidth(strokeNormalWidthPx);
            strokePaint.setColor(strokeBaseColor);
            if (height > 1f) {
                strokePaint.setShader(new LinearGradient(
                        0f, boundsRect.top,
                        0f, boundsRect.bottom,
                        strokeTopColor,
                        strokeBottomColor,
                        Shader.TileMode.CLAMP
                ));
            } else {
                strokePaint.setShader(null);
                strokePaint.setColor(strokeFallbackColor);
            }
            strokePaint.setAlpha(drawableAlpha);
        }
    }

    private int scaleAlpha(int baseAlpha) {
        return (baseAlpha * drawableAlpha) / 255;
    }

    private static void computeTotalScale(@NonNull View view, @NonNull float[] outScale) {
        float sx = 1f;
        float sy = 1f;
        View current = view;
        int depth = 0;
        while (current != null && depth < 12) {
            sx *= current.getScaleX();
            sy *= current.getScaleY();
            ViewParent parent = current.getParent();
            current = (parent instanceof View) ? (View) parent : null;
            depth++;
        }
        outScale[0] = sx;
        outScale[1] = sy;
    }

    @Override
    public void setAlpha(int alpha) {
        this.drawableAlpha = Math.max(0, Math.min(255, alpha));
        invalidateSelf();
    }

    @Override
    public void setColorFilter(@Nullable ColorFilter colorFilter) {
        agslPaint.setColorFilter(colorFilter);
        backdropPaint.setColorFilter(colorFilter);
        tintPaint.setColorFilter(colorFilter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
