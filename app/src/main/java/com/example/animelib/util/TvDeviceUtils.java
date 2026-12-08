package com.example.animelib.util;

import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;

/**
 * Утилита определения устройств Android TV / Google TV.
 * На обычных телефонах и планшетах всегда возвращает false,
 * чтобы TV-логика никак не влияла на мобильную версию.
 */
public final class TvDeviceUtils {

    private static volatile Boolean cachedIsTv = null;

    private TvDeviceUtils() {
    }

    public static boolean isTv(Context context) {
        if (cachedIsTv != null) {
            return cachedIsTv;
        }
        if (context == null) {
            return false;
        }

        boolean detected = false;
        try {
            UiModeManager uiModeManager = (UiModeManager) context.getSystemService(Context.UI_MODE_SERVICE);
            if (uiModeManager != null
                    && uiModeManager.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) {
                detected = true;
            }
        } catch (Exception ignored) {
        }

        if (!detected) {
            try {
                PackageManager pm = context.getPackageManager();
                if (pm != null && (pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
                        || pm.hasSystemFeature("android.hardware.type.television"))) {
                    detected = true;
                }
            } catch (Exception ignored) {
            }
        }

        cachedIsTv = detected;
        return detected;
    }
}
