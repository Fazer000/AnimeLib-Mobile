package com.example.animelib.controllers;

import android.content.Context;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;

import com.example.animelib.VideoPlayerActivity;
import com.example.animelib.util.TvDeviceUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Класс для обработки нажатий кнопок плеера и пакетного внедрения JS-скриптов в WebView.
 */
public class JSInjectionsHandler {
    private static final String TAG = "JSInjectionsHandler";
    private static final String JS_INTERFACE_NAME = "AndroidInterface";

    private static final Map<String, String> JS_CACHE = new ConcurrentHashMap<>();
    private static volatile String cachedStartBundle = null;
    private static volatile String cachedFinishBundle = null;
    private static volatile String cachedStartBundleTv = null;
    private static volatile String cachedFinishBundleTv = null;
    private static final ExecutorService PRELOAD_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "js-preload");
        t.setDaemon(true);
        return t;
    });

    private static final String[] START_SCRIPTS = new String[] {
            "js/license-button-listener.js",
            "js/player-button-listener.js",
            "js/theme-button-listener.js",
            "js/custom-select-handler.js",
            "js/domain-change-handler.js",
            "js/auth-handler.js",
            "js/search-button-listener.js",
            "js/downloaded-button-listener.js",
            "js/anixart-import-button-listener.js",
            "js/carousel-fix.js",
            "js/site-logo-long-press.js",
            "js/remove-slider-block.js",
            "js/header-back-button-handler.js",
            "js/floating-bottom-menu.js"
    };

    private static final String[] FINISH_SCRIPTS = new String[] {
            "js/license-button-listener.js",
            "js/player-button-listener.js",
            "js/theme-button-listener.js",
            "js/search-button-listener.js",
            "js/downloaded-button-listener.js",
            "js/anixart-import-button-listener.js",
            "js/carousel-fix.js",
            "js/auth-handler.js",
            "js/site-logo-long-press.js",
            "js/remove-slider-block.js",
            "js/header-back-button-handler.js",
            "js/floating-bottom-menu.js"
    };

    private final Context appContext;
    private final WeakReference<Context> contextRef;
    private final boolean isTvMode;

    public interface OnPlayerButtonClickListener {
        void onPlayerButtonClicked(String buttonHref);
    }

    private volatile OnPlayerButtonClickListener onPlayerButtonClickListener;

    public void setOnPlayerButtonClickListener(OnPlayerButtonClickListener listener) {
        this.onPlayerButtonClickListener = listener;
    }

    public JSInjectionsHandler(Context context) {
        this.appContext = context != null ? context.getApplicationContext() : null;
        this.contextRef = new WeakReference<>(context);
        this.isTvMode = TvDeviceUtils.isTv(context);
        preloadAssetsAsync(context);
    }

    /**
     * Асинхронно предзагружает и собирает единые JS-бандлы в памяти,
     * чтобы исключить чтение файлов из assets на UI-потоке и сократить число IPC вызовов evaluateJavascript.
     */
    public static void preloadAssetsAsync(final Context ctx) {
        if (ctx == null) {
            return;
        }
        final boolean isTv = TvDeviceUtils.isTv(ctx);
        boolean ready = isTv
                ? (cachedStartBundleTv != null && cachedFinishBundleTv != null)
                : (cachedStartBundle != null && cachedFinishBundle != null);
        if (ready) {
            return;
        }
        final Context appCtx = ctx.getApplicationContext();
        PRELOAD_EXECUTOR.execute(() -> {
            try {
                ensureBundlesBuilt(appCtx, isTv);
                readAssetStatic(appCtx, "js/theme-color-override.js");
                readAssetStatic(appCtx, "js/remove-bottom-menu.js");
            } catch (Exception e) {
                Log.w(TAG, "Failed to preload JS bundles", e);
            }
        });
    }

    private static synchronized void ensureBundlesBuilt(Context ctx, boolean isTv) {
        if (isTv) {
            if (cachedStartBundleTv == null) {
                cachedStartBundleTv = buildCombinedBundle(ctx, START_SCRIPTS, true);
            }
            if (cachedFinishBundleTv == null) {
                cachedFinishBundleTv = buildCombinedBundle(ctx, FINISH_SCRIPTS, true);
            }
        } else {
            if (cachedStartBundle == null) {
                cachedStartBundle = buildCombinedBundle(ctx, START_SCRIPTS, false);
            }
            if (cachedFinishBundle == null) {
                cachedFinishBundle = buildCombinedBundle(ctx, FINISH_SCRIPTS, false);
            }
        }
    }

    private static String buildCombinedBundle(Context ctx, String[] paths, boolean isTv) {
        StringBuilder sb = new StringBuilder(32768);
        sb.append("(function(){");
        sb.append("if(!window.location||!window.location.href||window.location.href==='about:blank'||!window.location.hostname){return;}");
        if (isTv) {
            sb.append("window.__animelibTvKeepBottomMenu=true;");
        }
        for (String path : paths) {
            String code = readAssetStatic(ctx, path);
            if (code != null && !code.isEmpty()) {
                sb.append("\ntry {\n").append(code).append("\n} catch(_e) {}\n");
            }
        }
        sb.append("})();");
        return sb.toString();
    }

    /**
     * Добавляет JavaScript интерфейс к WebView
     */
    public void addJavaScriptInterface(WebView webView) {
        webView.addJavascriptInterface(new PlayerButtonJSInterface(), JS_INTERFACE_NAME);
    }

    /**
     * Настраивает слушатели кнопок плеера для SPA приложений одним пакетным IPC-вызовом
     */
    public void setupPlayerButtonListeners(WebView webView) {
        if (webView == null) return;
        String bundle = isTvMode ? cachedStartBundleTv : cachedStartBundle;
        if (bundle == null) {
            ensureBundlesBuilt(appContext, isTvMode);
            bundle = isTvMode ? cachedStartBundleTv : cachedStartBundle;
        }
        if (bundle != null && !bundle.isEmpty()) {
            webView.evaluateJavascript(bundle, null);
        }
        injectThemeColorOverride(webView);
    }

    /**
     * Повторно внедряет DOM-зависимые слушатели после отрисовки/загрузки страницы одним вызовом
     */
    public void reinjectDomListeners(WebView webView) {
        if (webView == null) return;
        String bundle = isTvMode ? cachedFinishBundleTv : cachedFinishBundle;
        if (bundle == null) {
            ensureBundlesBuilt(appContext, isTvMode);
            bundle = isTvMode ? cachedFinishBundleTv : cachedFinishBundle;
        }
        if (bundle != null && !bundle.isEmpty()) {
            webView.evaluateJavascript(bundle, null);
        }
        injectThemeColorOverride(webView);
    }

    public static boolean isIgnoredColorDomain(String url) {
        if (url == null) return false;
        String lowerUrl = url.toLowerCase();
        return lowerUrl.contains("auth.hentaicdn.org") || lowerUrl.contains("hentaicdn.org/auth");
    }

    private void injectThemeColorOverride(WebView webView) {
        if (webView == null) return;
        String url = webView.getUrl();
        if (isIgnoredColorDomain(url)) {
            webView.evaluateJavascript(
                "(function(){ var el = document.getElementById('animelib-player-theme-colors-override'); if (el) el.remove(); })();",
                null
            );
            return;
        }
        loadAndExecuteJS(webView, "js/theme-color-override.js");
    }

    /**
     * Синхронизирует выбранную пользователем тему приложения ("light", "dark", "auto") с атрибутом data-theme сайта.
     */
    public void syncAppThemeToWebView(WebView webView, int themeMode) {
        if (webView == null) return;
        String url = webView.getUrl();
        if (url == null || "about:blank".equals(url) || isIgnoredColorDomain(url)) return;

        final String webThemeValue;
        if (themeMode == com.example.animelib.util.ThemeUtils.THEME_DARK) {
            webThemeValue = "dark";
        } else if (themeMode == com.example.animelib.util.ThemeUtils.THEME_LIGHT) {
            webThemeValue = "light";
        } else {
            webThemeValue = "auto";
        }

        String syncJs = "(function(){" +
                "try {" +
                "  if (document.documentElement) {" +
                "    document.documentElement.setAttribute('data-theme', '" + webThemeValue + "');" +
                "  }" +
                "} catch(e) {}" +
                "})();";
        webView.evaluateJavascript(syncJs, null);
        injectThemeColorOverride(webView);
        webView.evaluateJavascript(
                "(function(){try{if(typeof window.__animelibSyncFloatingBottomMenuTheme==='function'){window.__animelibSyncFloatingBottomMenuTheme();}}catch(e){}})();",
                null
        );
    }

    /**
     * Внедряет скрипты, специфичные для BottomSheet WebView (например, скрытие нижнего меню)
     */
    public void setupBottomSheetInjections(WebView webView) {
        loadAndExecuteJS(webView, "js/remove-bottom-menu.js");
    }

    public interface OnHeaderBackHandledListener {
        void onResult(boolean handled);
    }

    /**
     * Проверяет наличие видимой кнопки возврата в шапке страницы и имитирует её нажатие,
     * не перехватывая и не блокируя обычные нажатия на сайте.
     */
    public void tryClickHeaderBackButton(WebView webView, OnHeaderBackHandledListener listener) {
        if (listener == null) return;
        if (webView == null) {
            listener.onResult(false);
            return;
        }
        String url = webView.getUrl();
        if (url == null || url.isEmpty() || "about:blank".equals(url)) {
            listener.onResult(false);
            return;
        }

        final java.util.concurrent.atomic.AtomicBoolean finished = new java.util.concurrent.atomic.AtomicBoolean(false);
        final Runnable timeoutFallback = () -> {
            if (finished.compareAndSet(false, true)) {
                listener.onResult(false);
            }
        };
        webView.postDelayed(timeoutFallback, 350L);

        String helperScript = readAssetStatic(appContext, "js/header-back-button-handler.js");
        StringBuilder evalJs = new StringBuilder();
        evalJs.append("(function(){try{");
        if (helperScript != null && !helperScript.isEmpty()) {
            evalJs.append("if(typeof window.__animelibClickHeaderBackButton!=='function'){");
            evalJs.append(helperScript);
            evalJs.append("}");
        }
        evalJs.append("return typeof window.__animelibClickHeaderBackButton==='function' && !!window.__animelibClickHeaderBackButton();");
        evalJs.append("}catch(_e){return false;}})();");

        try {
            webView.evaluateJavascript(evalJs.toString(), value -> {
                webView.removeCallbacks(timeoutFallback);
                if (finished.compareAndSet(false, true)) {
                    boolean handled = "true".equalsIgnoreCase(value != null ? value.trim() : "");
                    listener.onResult(handled);
                }
            });
        } catch (Exception e) {
            webView.removeCallbacks(timeoutFallback);
            if (finished.compareAndSet(false, true)) {
                Log.w(TAG, "Failed to evaluate header back button script", e);
                listener.onResult(false);
            }
        }
    }

    private static String readAssetStatic(Context ctx, String assetPath) {
        String existing = JS_CACHE.get(assetPath);
        if (existing != null) {
            return existing;
        }
        if (ctx == null) return null;
        try (InputStream inputStream = ctx.getAssets().open(assetPath);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int read;
            while ((read = inputStream.read(buf)) != -1) {
                out.write(buf, 0, read);
            }
            String jsCode = out.toString(StandardCharsets.UTF_8.name());
            JS_CACHE.put(assetPath, jsCode);
            return jsCode;
        } catch (IOException e) {
            Log.e(TAG, "Failed to load JS file: " + assetPath, e);
            return null;
        }
    }

    private void loadAndExecuteJS(WebView webView, String assetPath) {
        if (webView == null) return;
        String jsCode = readAssetStatic(appContext, assetPath);
        if (jsCode != null && !jsCode.isEmpty()) {
            webView.evaluateJavascript(jsCode, null);
        }
    }
    
    
    private android.app.Activity getHostActivity() {
        return getActivityFromContext(contextRef.get());
    }

    private static android.app.Activity getActivityFromContext(Context ctx) {
        while (ctx instanceof android.content.ContextWrapper) {
            if (ctx instanceof android.app.Activity) {
                return (android.app.Activity) ctx;
            }
            ctx = ((android.content.ContextWrapper) ctx).getBaseContext();
        }
        return (ctx instanceof android.app.Activity) ? (android.app.Activity) ctx : null;
    }

    /**
     * JavaScript интерфейс для обработки нажатий кнопок плеера
     */
    private class PlayerButtonJSInterface {
        @OptIn(markerClass = UnstableApi.class)
        @JavascriptInterface
        public void onPlayerButtonClicked(String buttonHref) {
            if (buttonHref != null && buttonHref.startsWith("http")) {
                String lowerHref = buttonHref.toLowerCase();
                if (!lowerHref.contains("animelib") && !lowerHref.contains("anilib")) {
                    Log.d(TAG, "Ignoring player button click for non-animelib domain: " + buttonHref);
                    return;
                }
            }
            OnPlayerButtonClickListener listener = onPlayerButtonClickListener;
            if (listener != null) {
                listener.onPlayerButtonClicked(buttonHref);
                return;
            }
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "Getting auth token before starting VideoPlayerActivity for URL: " + buttonHref);
                    if (activity instanceof com.example.animelib.MainActivity) {
                        ((com.example.animelib.MainActivity) activity).getAuthAndStartVideoPlayer(buttonHref);
                    } else {
                        VideoPlayerActivity.startFromAnimePage(activity, buttonHref);
                    }
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot start VideoPlayerActivity");
            }
        }
        
        @JavascriptInterface
        public void onThemeButtonClicked() {
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "Theme button clicked, showing theme dialog");
                    if (activity instanceof com.example.animelib.MainActivity) {
                        ((com.example.animelib.MainActivity) activity).showThemeDialog();
                    }
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot show theme dialog");
            }
        }

        @JavascriptInterface
        public void onSiteLogoLongPressed() {
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "Site logo long pressed, showing site selection BS");
                    if (activity instanceof com.example.animelib.MainActivity) {
                        ((com.example.animelib.MainActivity) activity).showSiteSelectionBottomSheet();
                    }
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot show site selection bottom sheet");
            }
        }
        
        @JavascriptInterface
        public void showCustomSelectDialog(String dialogDataJson) {
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "Custom select dialog requested with data: " + dialogDataJson);
                    if (activity instanceof com.example.animelib.MainActivity) {
                        ((com.example.animelib.MainActivity) activity).showCustomSelectDialog(dialogDataJson);
                    }
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot show custom select dialog");
            }
        }
        
        @JavascriptInterface
        public void updateSelectButton(String selectId, String selectedValue, String selectedText) {
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "Updating select button: " + selectId + " = " + selectedText);
                    if (activity instanceof com.example.animelib.MainActivity) {
                        ((com.example.animelib.MainActivity) activity).updateSelectButton(selectId, selectedValue, selectedText);
                    }
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot update select button");
            }
        }
        
        @JavascriptInterface
        public void showDomainChangeSpinner() {
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "Showing domain change spinner");
                    if (activity instanceof com.example.animelib.MainActivity) {
                        ((com.example.animelib.MainActivity) activity).showDomainChangeSpinner();
                    }
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot show domain change spinner");
            }
        }
        
        @JavascriptInterface
        public void hideDomainChangeSpinner() {
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "Hiding domain change spinner");
                    if (activity instanceof com.example.animelib.MainActivity) {
                        ((com.example.animelib.MainActivity) activity).hideDomainChangeSpinner();
                    }
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot hide domain change spinner");
            }
        }
        
        @JavascriptInterface
        public void handleOnBackPressed() {
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "Back button pressed from WebView");
                    if (activity instanceof com.example.animelib.MainActivity) {
                        ((com.example.animelib.MainActivity) activity).onBackPressed();
                    }
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot handle back press");
            }
        }
        
        @JavascriptInterface
        public void saveAuthLocalStorage(String authJson) {
            com.example.animelib.util.CookieSyncManager.saveAuthJson(authJson);
        }

        @JavascriptInterface
        public String getSavedAuthJson() {
            return com.example.animelib.util.CookieSyncManager.getAuthJson(appContext);
        }

        @JavascriptInterface
        public void saveLatestViews(String latestViewsJson) {
            com.example.animelib.util.LatestViewsManager.updateFromJS(appContext, latestViewsJson);
        }

        @JavascriptInterface
        public String getLatestViewsJson() {
            return com.example.animelib.util.LatestViewsManager.getLatestViewsJson(appContext);
        }

        @JavascriptInterface
        public void getAuthFromLocalStorage() {
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "Getting auth from localStorage");
                    if (activity instanceof com.example.animelib.MainActivity) {
                        ((com.example.animelib.MainActivity) activity).getAuthFromLocalStorage();
                    }
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot get auth from localStorage");
            }
        }

        @JavascriptInterface
        public void clearAuthToken() {
            com.example.animelib.util.CookieSyncManager.clearAuthJson();
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "Clearing auth token from WebView logout");
                    if (activity instanceof com.example.animelib.MainActivity) {
                        ((com.example.animelib.MainActivity) activity).clearAuthToken();
                    }
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot clear auth token");
            }
        }

        @JavascriptInterface
        public void saveOAuthToken(String jsonString) {
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "OAuth token response received from WebView");
                    if (activity instanceof com.example.animelib.MainActivity) {
                        ((com.example.animelib.MainActivity) activity).saveOAuthTokenFromJson(jsonString);
                    }
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot save OAuth token");
            }
        }

        @JavascriptInterface
        public void saveAuthMeData(String jsonString) {
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "Auth me response received from WebView");
                    if (activity instanceof com.example.animelib.MainActivity) {
                        ((com.example.animelib.MainActivity) activity).saveAuthMeDataFromJson(jsonString);
                    }
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot save Auth me data");
            }
        }
        
        @JavascriptInterface
        public void onSearchButtonClicked() {
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "Search button clicked from WebView");
                    if (activity instanceof com.example.animelib.MainActivity) {
                        ((com.example.animelib.MainActivity) activity).showSearchFragment();
                    }
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot handle search button click");
            }
        }

        @JavascriptInterface
        public void onDownloadedButtonClicked() {
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "Downloaded button clicked from WebView");
                    com.example.animelib.DownloadsActivity.start(activity);
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot open DownloadsActivity");
            }
        }

        @JavascriptInterface
        public void onAnixartImportButtonClicked() {
            android.app.Activity activity = getHostActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    Log.d("PlayerHandler", "Anixart import button clicked from WebView");
                    if (activity instanceof com.example.animelib.MainActivity) {
                        ((com.example.animelib.MainActivity) activity).showAnixartImportBottomSheet();
                    }
                });
            } else {
                Log.e(TAG, "Context is not an Activity, cannot open AnixartImportBottomSheet");
            }
        }

        @JavascriptInterface
        public void disallowInterceptTouch() {
            android.app.Activity activity = getHostActivity();
            if (activity instanceof com.example.animelib.MainActivity) {
                activity.runOnUiThread(() -> {
                    ((com.example.animelib.MainActivity) activity).disallowInterceptTouch();
                });
            }
        }
    }
}
