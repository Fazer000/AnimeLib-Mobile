package com.example.animelib.util;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.util.TypedValue;

import androidx.annotation.AttrRes;
import androidx.annotation.ColorInt;
import androidx.annotation.ColorRes;
import androidx.annotation.DimenRes;
import androidx.annotation.IntegerRes;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;

/**
 * Централизованный доступ к дизайн-токенам приложения из Java-кода.
 * Автоматически учитывает текущую тему (Light / Dark) через Context,
 * избавляя UI-классы от хардкода цветов, размеров, радиусов и длительностей анимаций.
 */
public final class DesignTokens {

    private DesignTokens() {
    }

    /**
     * Возвращает ARGB-цвет токена с учётом текущей конфигурации (Light / Dark).
     */
    @ColorInt
    public static int color(@NonNull Context context, @ColorRes int colorRes) {
        return ContextCompat.getColor(context, colorRes);
    }

    /**
     * Возвращает ColorStateList токена с учётом текущей темы.
     */
    @NonNull
    public static ColorStateList colorStateList(@NonNull Context context, @ColorRes int colorRes) {
        ColorStateList list = ContextCompat.getColorStateList(context, colorRes);
        return list != null ? list : ColorStateList.valueOf(color(context, colorRes));
    }

    /**
     * Разрешает темовый атрибут цвета (?attr/...) из текущей темы Activity/Context.
     */
    @ColorInt
    public static int attrColor(@NonNull Context context, @AttrRes int attrRes, @ColorRes int fallbackColorRes) {
        TypedValue tv = new TypedValue();
        Resources.Theme theme = context.getTheme();
        if (theme != null && theme.resolveAttribute(attrRes, tv, true)) {
            if (tv.resourceId != 0) {
                return ContextCompat.getColor(context, tv.resourceId);
            }
            if (tv.type >= TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                return tv.data;
            }
        }
        return ContextCompat.getColor(context, fallbackColorRes);
    }

    /**
     * Возвращает размер токена (радиус, отступ, обводка, размер шрифта) в float-пикселях.
     */
    public static float dimen(@NonNull Context context, @DimenRes int dimenRes) {
        return context.getResources().getDimension(dimenRes);
    }

    /**
     * Возвращает размер токена в целых пикселях (аналог layout_width/padding).
     */
    public static int dimenPx(@NonNull Context context, @DimenRes int dimenRes) {
        return context.getResources().getDimensionPixelSize(dimenRes);
    }

    /**
     * Возвращает смещение в целых пикселях (может быть 0 при очень малых значениях).
     */
    public static int dimenOffset(@NonNull Context context, @DimenRes int dimenRes) {
        return context.getResources().getDimensionPixelOffset(dimenRes);
    }

    /**
     * Возвращает длительность анимации в миллисекундах из res/values/integers.xml.
     */
    public static long animDuration(@NonNull Context context, @IntegerRes int integerRes) {
        return context.getResources().getInteger(integerRes);
    }

    /**
     * Возвращает float-значение прозрачности из res/values/integers.xml (ds_alpha_*).
     */
    public static float alpha(@NonNull Context context, @DimenRes int floatDimenRes) {
        TypedValue tv = new TypedValue();
        context.getResources().getValue(floatDimenRes, tv, true);
        return tv.getFloat();
    }

    /**
     * Возвращает копию цвета с заданной долей прозрачности [0f..1f].
     */
    @ColorInt
    public static int withAlpha(@ColorInt int color, float alphaFraction) {
        int a = Math.max(0, Math.min(255, Math.round(alphaFraction * 255f)));
        return (color & 0x00FFFFFF) | (a << 24);
    }

    /**
     * Возвращает копию цвета с заданной прозрачностью [0..255].
     */
    @ColorInt
    public static int withAlphaInt(@ColorInt int color, int alpha0to255) {
        int a = Math.max(0, Math.min(255, alpha0to255));
        return (color & 0x00FFFFFF) | (a << 24);
    }
}
