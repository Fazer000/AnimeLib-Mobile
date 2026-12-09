package com.example.animelib.util;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import com.example.animelib.controllers.JSInjectionsHandler;

/**
 * Общие настройки и вспомогательные методы для WebView (MainWebViewController и TitleWebViewBottomSheet),
 * устраняющие дублирование конфигурации, Cookie-моста и обработки внешних схем.
 */
public final class WebViewHelper {

    private static final String TAG = "WebViewHelper";

    public static final String MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    public static final String DESKTOP_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private WebViewHelper() {
    }

    @SuppressLint("SetJavaScriptEnabled")
    public static void configureCommonSettings(WebView webView, String userAgent) {
        if (webView == null) {
            return;
        }
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);

        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setSupportZoom(false);

        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);

        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setGeolocationEnabled(false);
        settings.setSafeBrowsingEnabled(false);
        settings.setLoadsImagesAutomatically(true);
        settings.setOffscreenPreRaster(true);
        if (userAgent != null && !userAgent.isEmpty()) {
            settings.setUserAgentString(userAgent);
        }

        applyForceDarkMode(settings, true);

        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, true);
    }

    public static void applyForceDarkForUrl(WebView view, String url) {
        if (view == null) {
            return;
        }
        applyForceDarkMode(view.getSettings(), !JSInjectionsHandler.isIgnoredColorDomain(url));
    }

    @SuppressWarnings("deprecation")
    private static void applyForceDarkMode(WebSettings settings, boolean forceDarkAuto) {
        if (settings == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return;
        }
        int targetMode = forceDarkAuto ? WebSettings.FORCE_DARK_AUTO : WebSettings.FORCE_DARK_OFF;
        try {
            if (settings.getForceDark() != targetMode) {
                settings.setForceDark(targetMode);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void attachCookieBridge(WebView webView) {
        if (webView == null) {
            return;
        }
        webView.addJavascriptInterface(new CookieBridge(), "CookieManager");
    }

    private static final java.util.regex.Pattern ANDROID_PACKAGE_PATTERN =
            java.util.regex.Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$");

    private static final int DANGEROUS_INTENT_FLAGS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION;

    public static boolean isExternalScheme(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.trim().toLowerCase(java.util.Locale.ROOT);
        return lower.startsWith("intent://")
                || lower.startsWith("tel:")
                || lower.startsWith("mailto:")
                || lower.startsWith("sms:")
                || lower.startsWith("market:");
    }

    public static void handleExternalUrl(Context context, String url) {
        if (context == null || url == null) {
            return;
        }
        String trimmedUrl = url.trim();
        String lowerUrl = trimmedUrl.toLowerCase(java.util.Locale.ROOT);
        if (lowerUrl.startsWith("intent://")) {
            try {
                Intent intent = Intent.parseUri(trimmedUrl, Intent.URI_INTENT_SCHEME);
                if (intent == null) {
                    CustomToast.showWarning(context, "Ошибка обработки ссылки");
                    return;
                }

                // Читаем browser_fallback_url и package до очистки extras и компонентов
                String fallbackUrl = null;
                try {
                    fallbackUrl = intent.getStringExtra("browser_fallback_url");
                } catch (Exception ignored) {
                }
                String targetPackage = intent.getPackage();

                // Жёсткая санитизация intent:// для защиты от запуска внутренних компонентов и подмены extras/флагов
                intent.setComponent(null);
                intent.setSelector(null);
                intent.replaceExtras((android.os.Bundle) null);
                intent.setFlags(intent.getFlags() & ~DANGEROUS_INTENT_FLAGS);
                intent.addCategory(Intent.CATEGORY_BROWSABLE);

                String action = intent.getAction();
                if (action == null || action.isEmpty()) {
                    intent.setAction(Intent.ACTION_VIEW);
                } else if (!Intent.ACTION_VIEW.equals(action)) {
                    Log.w(TAG, "Blocked intent:// with non-VIEW action: " + action);
                    if (!tryOpenHttpFallback(context, fallbackUrl)) {
                        CustomToast.showWarning(context, "Небезопасная ссылка заблокирована");
                    }
                    return;
                }

                Uri dataUri = intent.getData();
                if (dataUri != null) {
                    String dataScheme = dataUri.getScheme() != null
                            ? dataUri.getScheme().toLowerCase(java.util.Locale.ROOT)
                            : "";
                    if ("file".equals(dataScheme) || "content".equals(dataScheme) || "javascript".equals(dataScheme)) {
                        Log.w(TAG, "Blocked intent:// with unsafe data scheme: " + dataScheme);
                        if (!tryOpenHttpFallback(context, fallbackUrl)) {
                            CustomToast.showWarning(context, "Небезопасная ссылка заблокирована");
                        }
                        return;
                    }
                }

                String ownPackage = context.getPackageName();
                if (ownPackage != null && ownPackage.equals(targetPackage)) {
                    Log.w(TAG, "Blocked intent:// targeting own package");
                    CustomToast.showWarning(context, "Небезопасная ссылка заблокирована");
                    return;
                }

                android.content.pm.PackageManager pm = context.getPackageManager();
                if (pm != null && ownPackage != null) {
                    android.content.pm.ResolveInfo resolved =
                            pm.resolveActivity(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
                    if (resolved != null && resolved.activityInfo != null
                            && ownPackage.equals(resolved.activityInfo.packageName)) {
                        Log.w(TAG, "Blocked intent:// resolving to own internal component");
                        CustomToast.showWarning(context, "Небезопасная ссылка заблокирована");
                        return;
                    }
                }

                try {
                    context.startActivity(intent);
                } catch (android.content.ActivityNotFoundException e) {
                    if (tryOpenHttpFallback(context, fallbackUrl)) {
                        return;
                    }
                    if (targetPackage != null
                            && ANDROID_PACKAGE_PATTERN.matcher(targetPackage).matches()
                            && (ownPackage == null || !ownPackage.equals(targetPackage))) {
                        try {
                            Intent marketIntent = new Intent(Intent.ACTION_VIEW,
                                    Uri.parse("market://details?id=" + Uri.encode(targetPackage)));
                            marketIntent.addCategory(Intent.CATEGORY_BROWSABLE);
                            context.startActivity(marketIntent);
                            return;
                        } catch (Exception ex) {
                            Log.e(TAG, "Failed to open Play Market", ex);
                        }
                    }
                    CustomToast.showWarning(context, "Не удалось открыть приложение");
                }
            } catch (Exception e) {
                Log.e(TAG, "Error parsing intent URL: " + trimmedUrl, e);
                CustomToast.showWarning(context, "Ошибка обработки ссылки");
            }
            return;
        }

        try {
            Intent viewIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(trimmedUrl));
            viewIntent.addCategory(Intent.CATEGORY_BROWSABLE);
            context.startActivity(viewIntent);
        } catch (Exception e) {
            Log.e(TAG, "Error handling special scheme: " + trimmedUrl, e);
            CustomToast.showWarning(context, "Не удалось открыть ссылку");
        }
    }

    private static boolean tryOpenHttpFallback(Context context, String fallbackUrl) {
        if (context == null || fallbackUrl == null) {
            return false;
        }
        String trimmed = fallbackUrl.trim();
        Uri parsed = Uri.parse(trimmed);
        String scheme = parsed.getScheme() != null ? parsed.getScheme().toLowerCase(java.util.Locale.ROOT) : "";
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return false;
        }
        try {
            Intent fallbackIntent = new Intent(Intent.ACTION_VIEW, parsed);
            fallbackIntent.addCategory(Intent.CATEGORY_BROWSABLE);
            context.startActivity(fallbackIntent);
            return true;
        } catch (Exception ex) {
            Log.e(TAG, "Failed to open fallback URL", ex);
            return false;
        }
    }

    private static final class CookieBridge {
        @JavascriptInterface
        public void setCookie(String name, String value, String domain) {
            if (name == null || value == null || domain == null) {
                return;
            }
            String cleanName = name.trim();
            if (cleanName.isEmpty() || containsControlChars(cleanName) || containsControlChars(value) || containsControlChars(domain)) {
                return;
            }
            String cookieString = cleanName + "=" + value;
            CookieManager.getInstance().setCookie(domain, cookieString);
            CookieSyncManager.copyCookieStringToAllDomains(cookieString);
        }

        @JavascriptInterface
        public String getCookie(String name, String domain) {
            if (name == null || domain == null) {
                return null;
            }
            String cookies = CookieManager.getInstance().getCookie(domain);
            if (cookies != null) {
                String[] cookieArray = cookies.split(";");
                for (String cookie : cookieArray) {
                    String[] parts = cookie.trim().split("=", 2);
                    if (parts.length == 2 && parts[0].trim().equals(name)) {
                        return parts[1].trim();
                    }
                }
            }
            return null;
        }

        private static boolean containsControlChars(String s) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\r' || c == '\n' || c == '\0') {
                    return true;
                }
            }
            return false;
        }
    }
}
