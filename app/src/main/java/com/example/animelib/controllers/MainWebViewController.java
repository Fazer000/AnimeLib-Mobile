package com.example.animelib.controllers;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.util.UnstableApi;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.example.animelib.MainActivity;
import com.example.animelib.R;
import com.example.animelib.DownloadsActivity;
import com.example.animelib.controllers.JSInjectionsHandler;
import com.example.animelib.data.DatabaseManager;
import com.example.animelib.ui.dialogs.WebViewSwitchUrlDialog;
import com.example.animelib.util.VideoUrlHelper;
import com.example.animelib.util.CookieSyncManager;
import com.example.animelib.util.CustomToast;
import com.example.animelib.util.LatestViewsManager;
import com.example.animelib.util.ThemeUtils;
import com.example.animelib.util.TvDeviceUtils;
import com.example.animelib.util.TvFocusHelper;
import com.example.animelib.util.WebViewAccessHelper;
import com.example.animelib.util.WebViewHelper;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.net.InetAddress;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainWebViewController {

    private static final String TAG = "MainWebViewController";

    private static final Map<String, String> NAVIGATION_HEADERS;
    private static final Set<String> WARMED_HOSTS = ConcurrentHashMap.newKeySet();
    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "webview-io");
        t.setDaemon(true);
        return t;
    });
    private static final java.util.regex.Pattern SPA_WATCH_PATTERN =
            java.util.regex.Pattern.compile("(?:/[a-z]{2})?/anime/[^/?#]+/watch(?:[/?#]|$)", java.util.regex.Pattern.CASE_INSENSITIVE);

    static {
        Map<String, String> map = new HashMap<>();
        map.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8");
        map.put("Accept-Language", "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7");
        NAVIGATION_HEADERS = Collections.unmodifiableMap(map);
    }

    public interface WebViewCallback {
        void onWatchUrlIntercepted(String resolvedUrl);
        void onDomainChanged(String newDomain);
        void onInitialPageLoaded(String loadedUrl);
        void onInitialPageLoadFailed(String failingUrl);
        boolean isInitialSplashActive();
        default void onWebUiVisibilityChanged() {}
        default void onSelectUrlRequested() {}
        default void onQuickSwitchUrlRequested(String targetBaseUrl, String targetLoadUrl, boolean targetIsOtherRegion) {}
    }

    private final AppCompatActivity activity;
    private final WebView webView;
    private final CircularProgressIndicator spinner;
    private final FrameLayout spinnerBackground;
    private final SwipeRefreshLayout swipeRefreshLayout;
    private final FrameLayout fullscreenContainer;

    private LinearProgressIndicator webProgressBar;
    private View webErrorLayout;
    private TextView tvErrorTitle;
    private TextView tvErrorMessage;
    private MaterialButton btnRetryLoad;
    private View btnOpenDownloads;
    private MaterialButton btnSelectUrl;

    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;

    private String currentDomain = null;
    private String lastFailedUrl = null;
    private String lastRequestedUrl = null;
    private boolean isFirstLoad = true;
    private boolean hasNotifiedInitialPageLoaded = false;
    private long visualStateRequestId = 1L;
    private boolean isDestroyed = false;

    private long loadGeneration = 0L;
    private long lastSwitchAlertGeneration = -1L;
    private boolean isPageLoading = false;
    private boolean hasCommittedVisibleForCurrentLoad = false;
    private String activeLoadingUrl = null;
    private Runnable slowLoadWatchdogRunnable;
    private final WebViewSwitchUrlDialog switchUrlDialog;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable hideSpinnerRunnable = this::hideDomainChangeSpinner;
    private final Runnable hideTopProgressRunnable = () -> {
        if (webProgressBar != null) {
            webProgressBar.setVisibility(View.GONE);
        }
    };

    private final JSInjectionsHandler jsInjectionsHandler;
    private final WebViewCallback callback;
    private final boolean isTvMode;

    public MainWebViewController(
            AppCompatActivity activity,
            WebView webView,
            CircularProgressIndicator spinner,
            FrameLayout spinnerBackground,
            SwipeRefreshLayout swipeRefreshLayout,
            FrameLayout fullscreenContainer,
            JSInjectionsHandler jsInjectionsHandler,
            WebViewCallback callback) {
        this.activity = activity;
        this.webView = webView;
        this.spinner = spinner;
        this.spinnerBackground = spinnerBackground;
        this.swipeRefreshLayout = swipeRefreshLayout;
        this.fullscreenContainer = fullscreenContainer;
        this.jsInjectionsHandler = jsInjectionsHandler;
        this.callback = callback;
        this.isTvMode = TvDeviceUtils.isTv(activity);
        this.switchUrlDialog = new WebViewSwitchUrlDialog(activity);

        initViews();
        setupWebView();
    }

    private void initViews() {
        webProgressBar = activity.findViewById(R.id.webProgressBar);
        webErrorLayout = activity.findViewById(R.id.webErrorLayout);
        tvErrorTitle = activity.findViewById(R.id.tvErrorTitle);
        tvErrorMessage = activity.findViewById(R.id.tvErrorMessage);
        btnRetryLoad = activity.findViewById(R.id.btnRetryLoad);
        btnOpenDownloads = activity.findViewById(R.id.btnOpenDownloads);
        btnSelectUrl = activity.findViewById(R.id.btnSelectUrl);

        if (btnRetryLoad != null) {
            btnRetryLoad.setOnClickListener(v -> reloadWebView());
        }

        if (btnOpenDownloads != null) {
            btnOpenDownloads.setOnClickListener(v -> {
                Intent intent = new Intent(activity, DownloadsActivity.class);
                activity.startActivity(intent);
            });
        }

        if (btnSelectUrl != null) {
            btnSelectUrl.setOnClickListener(v -> {
                cancelSlowLoadWatchdog();
                if (callback != null) {
                    callback.onSelectUrlRequested();
                }
            });
        }

        if (isTvMode) {
            if (webErrorLayout != null) {
                webErrorLayout.setFocusable(false);
            }
            TvFocusHelper.applyAccentButtonFocus(btnRetryLoad);
            TvFocusHelper.applyRectFocus(btnOpenDownloads);
            TvFocusHelper.applyRectFocus(btnSelectUrl);
            if (btnRetryLoad != null && btnOpenDownloads != null) {
                btnRetryLoad.setNextFocusRightId(R.id.btnOpenDownloads);
                btnOpenDownloads.setNextFocusLeftId(R.id.btnRetryLoad);
            }
            if (btnRetryLoad != null && btnSelectUrl != null) {
                btnRetryLoad.setNextFocusDownId(R.id.btnSelectUrl);
                btnSelectUrl.setNextFocusUpId(R.id.btnRetryLoad);
            }
            if (btnOpenDownloads != null && btnSelectUrl != null) {
                btnOpenDownloads.setNextFocusDownId(R.id.btnSelectUrl);
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    public void setupWebView() {
        if (webView == null) return;

        // Предотвращаем белую вспышку при первом рендере в тёмной теме
        try {
            webView.setBackgroundColor(ThemeUtils.getSiteHeaderColor(activity, null));
        } catch (Exception ignored) {}

        WebViewHelper.configureCommonSettings(
                webView,
                isTvMode ? WebViewHelper.DESKTOP_USER_AGENT : WebViewHelper.MOBILE_USER_AGENT
        );

        WebSettings webSettings = webView.getSettings();
        webSettings.setCacheMode(isNetworkAvailable() ? WebSettings.LOAD_DEFAULT : WebSettings.LOAD_CACHE_ELSE_NETWORK);
        webSettings.setTextZoom(100);
        webSettings.setLayoutAlgorithm(WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING);
        webSettings.setNeedInitialFocus(false);
        webSettings.setBlockNetworkImage(false);
        webSettings.setBlockNetworkLoads(false);
        WebView.setWebContentsDebuggingEnabled(false);

        webView.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        webView.setScrollbarFadingEnabled(true);
        webView.setVerticalScrollBarEnabled(true);
        webView.setHorizontalScrollBarEnabled(false);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);

        webView.setInitialScale(0);
        webSettings.setMinimumFontSize(8);
        webSettings.setMinimumLogicalFontSize(8);
        webSettings.setDefaultFontSize(16);
        webSettings.setDefaultFixedFontSize(13);

        CookieSyncManager.warmUpAsync(activity);

        if (jsInjectionsHandler != null) {
            jsInjectionsHandler.addJavaScriptInterface(webView);
        }

        WebViewHelper.attachCookieBridge(webView);

        webView.setWebViewClient(new WebViewClient() {
            @OptIn(markerClass = UnstableApi.class)
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) return false;
                String url = request.getUrl().toString();

                if (WebViewHelper.isExternalScheme(url)) {
                    WebViewHelper.handleExternalUrl(activity, url);
                    return true;
                }

                // Перехватываем переход в нативный плеер ДО проверки сети, чтобы скачанные серии открывались и в офлайне
                if (url.contains("/watch") || url.contains("episode")) {
                    String currentUrl = view.getUrl();
                    String resolvedUrl = VideoUrlHelper.resolveAnimeUrl(url, currentUrl);
                    if (callback != null) {
                        callback.onWatchUrlIntercepted(resolvedUrl);
                    }
                    return true;
                }

                boolean online = isNetworkAvailable();
                view.getSettings().setCacheMode(online ? WebSettings.LOAD_DEFAULT : WebSettings.LOAD_CACHE_ELSE_NETWORK);

                String newDomain = extractDomain(url);
                if (newDomain != null) {
                    prewarmDnsAsync(newDomain);
                    if (currentDomain != null && !currentDomain.equalsIgnoreCase(newDomain)) {
                        showDomainChangeSpinner();
                    }
                }

                return false;
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
                super.onReceivedHttpError(view, request, errorResponse);

                if (request != null && request.isForMainFrame()) {
                    String url = request.getUrl() != null ? request.getUrl().toString() : "";
                    int statusCode = errorResponse != null ? errorResponse.getStatusCode() : 0;
                    Log.w(TAG, "HTTP Error " + statusCode + " for URL: " + url);

                    if (statusCode == 404) {
                        activity.runOnUiThread(() -> {
                            if (webView.canGoBack()) {
                                webView.goBack();
                            } else {
                                showCustomErrorPage(url, "HTTP 404: Страница не найдена");
                            }
                        });
                    } else if (statusCode >= 500) {
                        showCustomErrorPage(url, "Ошибка сервера HTTP " + statusCode);
                    } else if (statusCode == 403) {
                        final long gen = loadGeneration;
                        uiHandler.postDelayed(() -> inspectForDdosGuard(view, url, gen), 250L);
                    }
                }
            }

            @Override
            public void onReceivedSslError(WebView view, android.webkit.SslErrorHandler handler, android.net.http.SslError error) {
                String failingUrl = error != null ? error.getUrl() : null;
                int primaryError = error != null ? error.getPrimaryError() : -1;
                Log.w(TAG, "WebView SSL error blocked: primary=" + primaryError + ", url=" + failingUrl);
                if (handler != null) {
                    handler.cancel();
                }
                String currentMainUrl = view != null ? view.getUrl() : lastRequestedUrl;
                if (failingUrl != null && (failingUrl.equals(currentMainUrl) || failingUrl.equals(lastRequestedUrl))) {
                    showCustomErrorPage(
                            failingUrl,
                            "Ошибка защищённого соединения (SSL)",
                            "Сертификат безопасности сайта не прошёл проверку. Проверьте дату/время на устройстве и настройки сети."
                    );
                }
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                if (url == null || "about:blank".equals(url)) {
                    return;
                }

                lastRequestedUrl = url;
                if (!isPageLoading || activeLoadingUrl == null || !activeLoadingUrl.equals(url)) {
                    startSlowLoadWatchdog(url, true);
                }
                if (isInitialSplashShowing()) {
                    hasNotifiedInitialPageLoaded = false;
                }
                if (webErrorLayout != null && webErrorLayout.getVisibility() == View.VISIBLE) {
                    webErrorLayout.setVisibility(View.GONE);
                }
                if (webView != null && webView.getVisibility() != View.VISIBLE && customView == null) {
                    webView.setVisibility(View.VISIBLE);
                }

                if (!isInitialSplashShowing()) {
                    showTopProgress(15);
                }

                String newDomain = extractDomain(url);
                boolean isEmbedOrPlayer =
                        url.contains("kodik") || url.contains("rutube") ||
                        url.contains("youtube") || url.contains("alloha") ||
                        url.contains("/player") || url.contains("iframe");

                boolean domainChanged = newDomain != null && (currentDomain == null || !currentDomain.equalsIgnoreCase(newDomain));
                boolean isSiteDomain = newDomain != null && (newDomain.contains("animelib") || newDomain.contains("mangalib") || newDomain.contains("ranobelib") || newDomain.contains("hentailib") || newDomain.contains("slashlib") || newDomain.contains("anilib"));

                if (domainChanged && isSiteDomain && !isEmbedOrPlayer) {
                    hasNotifiedInitialPageLoaded = false;
                    if (activity instanceof MainActivity) {
                        ((MainActivity) activity).showSiteSplashOverlay(url);
                    }
                } else if (!isInitialSplashShowing() && !isEmbedOrPlayer && (isFirstLoad || (currentDomain != null && domainChanged))) {
                    showDomainChangeSpinner();
                }

                if (domainChanged) {
                    currentDomain = newDomain;
                    if (callback != null) {
                        callback.onDomainChanged(newDomain);
                    }
                } else if (activity instanceof MainActivity) {
                    ((MainActivity) activity).updateSystemBarColors(url);
                }

                WebViewHelper.applyForceDarkForUrl(view, url);
                CookieSyncManager.syncFromUrl(url);
                CookieSyncManager.injectAuthLocalStorage(view);

                if (jsInjectionsHandler != null) {
                    jsInjectionsHandler.setupPlayerButtonListeners(view);
                }
                injectTvDesktopViewport(view);
            }

            @Override
            public void onPageCommitVisible(WebView view, String url) {
                super.onPageCommitVisible(view, url);
                if (url == null || "about:blank".equals(url)) {
                    return;
                }

                // Как только первые пиксели новой страницы отрисованы — сразу убираем блокирующий спиннер
                // и активируем DOM-слушатели, не дожидаясь загрузки сторонних картинок/скриптов!
                hasCommittedVisibleForCurrentLoad = true;
                hideDomainChangeSpinner();
                if (isFirstLoad) {
                    isFirstLoad = false;
                }
                if (swipeRefreshLayout != null && swipeRefreshLayout.isRefreshing()) {
                    swipeRefreshLayout.setRefreshing(false);
                }
                if (jsInjectionsHandler != null) {
                    jsInjectionsHandler.reinjectDomListeners(view);
                }
                injectTvDesktopViewport(view);
                inspectForDdosGuard(view, url, loadGeneration);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (url == null || "about:blank".equals(url)) {
                    return;
                }

                isPageLoading = false;
                cancelSlowLoadWatchdog();
                hideDomainChangeSpinner();
                completeTopProgress();
                isFirstLoad = false;

                WebViewHelper.applyForceDarkForUrl(view, url);

                if (jsInjectionsHandler != null) {
                    jsInjectionsHandler.reinjectDomListeners(view);
                }
                injectTvDesktopViewport(view);
                CookieSyncManager.syncFromUrl(url);
                CookieSyncManager.injectAuthLocalStorage(view);
                LatestViewsManager.injectLatestViewsToWebView(view);

                if (activity instanceof MainActivity) {
                    ((MainActivity) activity).updateSystemBarColors(url);
                }
                if (swipeRefreshLayout != null) {
                    swipeRefreshLayout.setRefreshing(false);
                }

                inspectForDdosGuard(view, url, loadGeneration);
                notifyInitialPageLoadedWhenRendered(view, url);
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                if (url == null || "about:blank".equals(url)) {
                    return;
                }
                String lowerUrl = url.toLowerCase();
                if (!isReload && (lowerUrl.contains("animelib") || lowerUrl.contains("anilib"))
                        && SPA_WATCH_PATTERN.matcher(url).find()) {
                    String resolvedUrl = VideoUrlHelper.resolveAnimeUrl(url, lastRequestedUrl);
                    if (view.canGoBack()) {
                        view.goBack();
                    }
                    if (callback != null) {
                        callback.onWatchUrlIntercepted(resolvedUrl);
                    }
                    return;
                }
                lastRequestedUrl = url;
                if (jsInjectionsHandler != null) {
                    jsInjectionsHandler.reinjectDomListeners(view);
                }
                injectTvDesktopViewport(view);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request == null || !request.isForMainFrame()) {
                    return;
                }

                String errorDescription = null;
                int errorCode = 0;
                if (error != null) {
                    errorCode = error.getErrorCode();
                    CharSequence desc = error.getDescription();
                    if (desc != null && desc.length() > 0) {
                        errorDescription = desc.toString();
                    }
                }

                // Игнорируем отменённую навигацию при быстрых кликах по ссылкам
                if (errorDescription != null && errorDescription.contains("ERR_ABORTED")) {
                    return;
                }

                String failingUrl = request.getUrl() != null ? request.getUrl().toString() : lastRequestedUrl;
                if (!isNetworkAvailable() || (errorDescription != null && (
                        errorDescription.contains("ERR_INTERNET_DISCONNECTED") ||
                        errorDescription.contains("ERR_NAME_NOT_RESOLVED") ||
                        errorDescription.contains("ERR_ADDRESS_UNREACHABLE")))) {
                    showCustomErrorPage(
                            failingUrl,
                            "Нет подключения к интернету",
                            "Отсутствует подключение к интернету. Проверьте соединение или откройте скачанные аниме."
                    );
                } else {
                    showCustomErrorPage(
                            failingUrl,
                            errorDescription != null ? errorDescription : ("Код ошибки: " + errorCode)
                    );
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                Log.w(TAG, "WebView renderer process gone (didCrash=" + (detail != null && detail.didCrash()) + "), recovering safely");
                hideDomainChangeSpinner();
                completeTopProgress();
                if (!isDestroyed && lastRequestedUrl != null && !activity.isFinishing()) {
                    showCustomErrorPage(lastRequestedUrl, "Страница была выгружена системой", "Нажмите «Обновить», чтобы восстановить страницу.");
                }
                return true;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                super.onProgressChanged(view, newProgress);
                if (newProgress < 100) {
                    showTopProgress(Math.max(15, newProgress));
                    if (newProgress >= 80) {
                        hideDomainChangeSpinner();
                    }
                } else {
                    completeTopProgress();
                    hideDomainChangeSpinner();
                }
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }

                customView = view;
                customViewCallback = callback;

                FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                );
                fullscreenContainer.addView(customView, params);
                fullscreenContainer.setVisibility(View.VISIBLE);

                webView.setVisibility(View.GONE);
                if (MainWebViewController.this.callback != null) {
                    MainWebViewController.this.callback.onWebUiVisibilityChanged();
                }
            }

            @Override
            public void onHideCustomView() {
                if (customView == null) {
                    return;
                }

                fullscreenContainer.removeView(customView);
                customView = null;

                fullscreenContainer.setVisibility(View.GONE);
                webView.setVisibility(View.VISIBLE);
                if (customViewCallback != null) {
                    customViewCallback.onCustomViewHidden();
                }
                if (MainWebViewController.this.callback != null) {
                    MainWebViewController.this.callback.onWebUiVisibilityChanged();
                }
            }
        });
    }

    private boolean isInitialSplashShowing() {
        return callback != null && callback.isInitialSplashActive();
    }

    private void notifyInitialPageLoadedWhenRendered(WebView view, String url) {
        if (!isInitialSplashShowing() || hasNotifiedInitialPageLoaded || callback == null || isDestroyed) {
            return;
        }
        hasNotifiedInitialPageLoaded = true;

        final long checkStartedMs = android.os.SystemClock.uptimeMillis();
        final long maxWaitForSpaMs = 7500L;

        final Runnable deliverLoaded = () -> {
            if (isDestroyed || callback == null) {
                return;
            }
            if (view != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                final boolean[] delivered = {false};
                final Runnable fallbackRunnable = () -> {
                    if (!delivered[0]) {
                        delivered[0] = true;
                        if (!isDestroyed && callback != null) {
                            callback.onInitialPageLoaded(url);
                        }
                    }
                };
                uiHandler.postDelayed(fallbackRunnable, 160L);
                try {
                    view.postVisualStateCallback(visualStateRequestId++, new WebView.VisualStateCallback() {
                        @Override
                        public void onComplete(long requestId) {
                            if (!delivered[0]) {
                                delivered[0] = true;
                                uiHandler.removeCallbacks(fallbackRunnable);
                                uiHandler.post(() -> {
                                    if (!isDestroyed && callback != null) {
                                        callback.onInitialPageLoaded(url);
                                    }
                                });
                            }
                        }
                    });
                    return;
                } catch (Exception ignored) {
                    uiHandler.removeCallbacks(fallbackRunnable);
                }
            }
            uiHandler.postDelayed(() -> {
                if (!isDestroyed && callback != null) {
                    callback.onInitialPageLoaded(url);
                }
            }, 80L);
        };

        if (view == null) {
            deliverLoaded.run();
            return;
        }

        final String readinessJs =
                "(function(){"
                + "try {"
                + "  if (document.readyState !== 'complete') return 'loading';"
                + "  var b = document.body;"
                + "  if (!b) return 'no_body';"
                + "  var h = Math.max(b.scrollHeight || 0, document.documentElement ? (document.documentElement.scrollHeight || 0) : 0);"
                + "  var textLen = (b.innerText || '').replace(/\\s+/g, '').length;"
                + "  var mediaCount = b.querySelectorAll('img, picture, canvas, video, [style*=\"background-image\"]').length;"
                + "  var linkCount = b.querySelectorAll('a[href]').length;"
                + "  var formCount = b.querySelectorAll('input, button, form').length;"
                + "  var skels = b.querySelectorAll('[class*=\"skeleton\"], [class*=\"preloader\"], [class*=\"spinner\"], .is-loading');"
                + "  var visSkels = 0;"
                + "  for (var i = 0; i < skels.length && i < 24; i++) {"
                + "    var r = skels[i].getBoundingClientRect();"
                + "    if (r && r.width > 24 && r.height > 20 && r.top < (window.innerHeight || 900)) visSkels++;"
                + "  }"
                + "  var hasRichContent = (textLen >= 120 && (mediaCount >= 2 || linkCount >= 6)) || mediaCount >= 5 || (formCount >= 2 && textLen >= 30);"
                + "  if (!hasRichContent) return 'waiting_content';"
                + "  if (visSkels >= 4 && mediaCount < 4 && textLen < 280) return 'waiting_skeletons';"
                + "  if (h < 260 && formCount < 2) return 'waiting_layout';"
                + "  return 'ready';"
                + "} catch(e) { return 'ready'; }"
                + "})();";

        final Runnable[] pollTask = new Runnable[1];
        final int[] readyStreak = {0};
        pollTask[0] = () -> {
            if (isDestroyed || callback == null || !isInitialSplashShowing()) {
                return;
            }
            long elapsed = android.os.SystemClock.uptimeMillis() - checkStartedMs;
            if (elapsed >= maxWaitForSpaMs) {
                deliverLoaded.run();
                return;
            }
            try {
                view.evaluateJavascript(readinessJs, value -> {
                    if (isDestroyed || callback == null || !isInitialSplashShowing()) {
                        return;
                    }
                    boolean isReady = value != null && value.contains("ready");
                    if (isReady) {
                        readyStreak[0]++;
                        if (readyStreak[0] >= 2) {
                            deliverLoaded.run();
                        } else {
                            uiHandler.postDelayed(pollTask[0], 120L);
                        }
                    } else {
                        readyStreak[0] = 0;
                        uiHandler.postDelayed(pollTask[0], 140L);
                    }
                });
            } catch (Exception e) {
                deliverLoaded.run();
            }
        };

        uiHandler.postDelayed(pollTask[0], 100L);
    }

    private void showTopProgress(int progress) {
        if (webProgressBar == null || isInitialSplashShowing()) return;
        uiHandler.removeCallbacks(hideTopProgressRunnable);
        if (webProgressBar.getVisibility() != View.VISIBLE) {
            webProgressBar.setAlpha(1f);
            webProgressBar.setVisibility(View.VISIBLE);
        }
        webProgressBar.setProgressCompat(progress, true);
    }

    private void completeTopProgress() {
        if (webProgressBar == null || webProgressBar.getVisibility() != View.VISIBLE) return;
        webProgressBar.setProgressCompat(100, true);
        uiHandler.removeCallbacks(hideTopProgressRunnable);
        uiHandler.postDelayed(hideTopProgressRunnable, 220);
    }

    private void prewarmDnsAsync(final String host) {
        if (host == null || host.isEmpty() || !WARMED_HOSTS.add(host)) {
            return;
        }
        IO_EXECUTOR.execute(() -> {
            try {
                InetAddress.getByName(host);
            } catch (Exception ignored) {
                WARMED_HOSTS.remove(host);
            }
        });
    }

    public void showCustomErrorPage(String failingUrl, String errorMsg) {
        showCustomErrorPage(failingUrl, null, errorMsg);
    }

    public void showCustomErrorPage(String failingUrl, String title, String errorMsg) {
        if (failingUrl != null && !"about:blank".equals(failingUrl)) {
            this.lastFailedUrl = failingUrl;
        }

        activity.runOnUiThread(() -> {
            if (isDestroyed || activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            isPageLoading = false;
            cancelSlowLoadWatchdog();
            if (switchUrlDialog != null) {
                switchUrlDialog.dismiss();
            }
            hideDomainChangeSpinner();
            completeTopProgress();

            if (webErrorLayout != null) {
                webErrorLayout.setVisibility(View.VISIBLE);

                if (tvErrorTitle != null) {
                    tvErrorTitle.setText((title != null && !title.isEmpty()) ? title : "Ошибка загрузки страницы");
                }

                if (tvErrorMessage != null) {
                    tvErrorMessage.setText((errorMsg != null && !errorMsg.isEmpty())
                            ? errorMsg
                            : ("Не удалось открыть страницу: " + (failingUrl != null ? failingUrl : "")));
                }
                if (isTvMode && btnRetryLoad != null) {
                    btnRetryLoad.post(() -> {
                        if (!isDestroyed && btnRetryLoad.getVisibility() == View.VISIBLE) {
                            btnRetryLoad.requestFocus();
                        }
                    });
                }
            }

            if (webView != null) {
                webView.stopLoading();
                webView.setVisibility(View.INVISIBLE);
            }

            if (swipeRefreshLayout != null) {
                swipeRefreshLayout.setRefreshing(false);
            }

            if (callback != null) {
                callback.onWebUiVisibilityChanged();
                if (callback.isInitialSplashActive()) {
                    hasNotifiedInitialPageLoaded = true;
                    callback.onInitialPageLoadFailed(failingUrl);
                }
            }
        });
    }

    public void reloadWebView() {
        if (switchUrlDialog != null) {
            switchUrlDialog.dismiss();
        }
        if (webErrorLayout != null) {
            webErrorLayout.setVisibility(View.GONE);
        }
        if (webView != null) {
            webView.setVisibility(View.VISIBLE);
            if (callback != null) {
                callback.onWebUiVisibilityChanged();
            }
            webView.getSettings().setCacheMode(isNetworkAvailable() ? WebSettings.LOAD_DEFAULT : WebSettings.LOAD_CACHE_ELSE_NETWORK);
            if (lastFailedUrl != null && !lastFailedUrl.isEmpty() && !"about:blank".equals(lastFailedUrl)) {
                String retryUrl = lastFailedUrl;
                lastFailedUrl = null;
                loadUrlInWebView(retryUrl);
            } else if (webView.getUrl() != null && !"about:blank".equals(webView.getUrl())) {
                startSlowLoadWatchdog(webView.getUrl(), true);
                webView.reload();
            } else if (lastRequestedUrl != null && !lastRequestedUrl.isEmpty()) {
                loadUrlInWebView(lastRequestedUrl);
            }
        }
    }

    public void loadUrlInWebView(String url) {
        if (webView == null || url == null || url.trim().isEmpty()) {
            return;
        }
        String cleanUrl = url.trim();
        lastRequestedUrl = cleanUrl;
        if (switchUrlDialog != null) {
            switchUrlDialog.dismiss();
        }
        if (webErrorLayout != null && webErrorLayout.getVisibility() == View.VISIBLE) {
            webErrorLayout.setVisibility(View.GONE);
            if (webView.getVisibility() != View.VISIBLE && customView == null) {
                webView.setVisibility(View.VISIBLE);
            }
            if (callback != null) {
                callback.onWebUiVisibilityChanged();
            }
        }
        startSlowLoadWatchdog(cleanUrl, true);
        String host = extractDomain(cleanUrl);
        if (host != null) {
            prewarmDnsAsync(host);
        }
        webView.getSettings().setCacheMode(isNetworkAvailable() ? WebSettings.LOAD_DEFAULT : WebSettings.LOAD_CACHE_ELSE_NETWORK);
        webView.loadUrl(cleanUrl, NAVIGATION_HEADERS);
    }

    public boolean isNetworkAvailable() {
        try {
            ConnectivityManager cm = (ConnectivityManager) activity.getSystemService(Activity.CONNECTIVITY_SERVICE);
            if (cm != null) {
                Network network = cm.getActiveNetwork();
                if (network == null) return false;
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error checking network availability", e);
        }
        return true;
    }

    public void showDomainChangeSpinner() {
        activity.runOnUiThread(() -> {
            if (isDestroyed || activity.isFinishing() || activity.isDestroyed() || isInitialSplashShowing()) {
                return;
            }
            uiHandler.removeCallbacks(hideSpinnerRunnable);
            if (spinnerBackground != null) {
                spinnerBackground.animate().cancel();
                spinnerBackground.setVisibility(View.VISIBLE);
                spinnerBackground.setAlpha(1f);
            }
            if (spinner != null) {
                spinner.animate().cancel();
                spinner.setVisibility(View.VISIBLE);
                spinner.setAlpha(1f);
                spinner.setScaleX(1f);
                spinner.setScaleY(1f);
            }
            uiHandler.postDelayed(hideSpinnerRunnable, 5000);
        });
    }

    public void hideDomainChangeSpinner() {
        activity.runOnUiThread(() -> {
            if (isDestroyed || activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            uiHandler.removeCallbacks(hideSpinnerRunnable);
            if (spinner != null && spinner.getVisibility() == View.VISIBLE) {
                spinner.animate().cancel();
                spinner.animate()
                        .alpha(0f)
                        .scaleX(0.85f)
                        .scaleY(0.85f)
                        .setDuration(160)
                        .setInterpolator(new AccelerateInterpolator())
                        .withEndAction(() -> {
                            if (spinner != null) spinner.setVisibility(View.GONE);
                        })
                        .start();
            }
            if (spinnerBackground != null && spinnerBackground.getVisibility() == View.VISIBLE) {
                spinnerBackground.animate().cancel();
                spinnerBackground.animate()
                        .alpha(0f)
                        .setDuration(160)
                        .setInterpolator(new AccelerateInterpolator())
                        .withEndAction(() -> {
                            if (spinnerBackground != null) spinnerBackground.setVisibility(View.GONE);
                        })
                        .start();
            }
        });
    }

    public String extractDomain(String url) {
        if (url == null || url.isEmpty()) {
            return null;
        }
        try {
            String candidate = (!url.startsWith("http://") && !url.startsWith("https://"))
                    ? ("https://" + url)
                    : url;
            Uri uri = Uri.parse(candidate);
            String host = uri.getHost();
            return (host != null && !host.isEmpty()) ? host.toLowerCase() : null;
        } catch (Exception e) {
            return null;
        }
    }

    public boolean isCustomViewShowing() {
        return customView != null;
    }

    public void hideCustomView() {
        if (customView != null && webView != null && webView.getWebChromeClient() != null) {
            webView.getWebChromeClient().onHideCustomView();
        }
    }

    public String getCurrentDomain() {
        return currentDomain;
    }

    public void saveState(Bundle outState) {
        if (webView != null && outState != null) {
            webView.saveState(outState);
            if (lastRequestedUrl != null) {
                outState.putString("webview_last_requested_url", lastRequestedUrl);
            }
        }
    }

    public boolean restoreState(Bundle savedInstanceState) {
        if (webView == null || savedInstanceState == null) {
            return false;
        }
        lastRequestedUrl = savedInstanceState.getString("webview_last_requested_url", null);
        if (webView.restoreState(savedInstanceState) != null && webView.getUrl() != null) {
            isFirstLoad = false;
            hasNotifiedInitialPageLoaded = true;
            currentDomain = extractDomain(webView.getUrl());
            return true;
        }
        return false;
    }

    public boolean isErrorPageVisible() {
        return webErrorLayout != null && webErrorLayout.getVisibility() == View.VISIBLE;
    }

    public boolean isSwitchUrlDialogShowing() {
        return switchUrlDialog != null && switchUrlDialog.isShowing();
    }

    private String getConfiguredSiteUrl() {
        try {
            return DatabaseManager.getInstance(activity).getCachedSiteUrlOrNull();
        } catch (Exception ignored) {
            return null;
        }
    }

    private void cancelSlowLoadWatchdog() {
        if (slowLoadWatchdogRunnable != null) {
            uiHandler.removeCallbacks(slowLoadWatchdogRunnable);
            slowLoadWatchdogRunnable = null;
        }
    }

    private void startSlowLoadWatchdog(String url, boolean incrementGeneration) {
        cancelSlowLoadWatchdog();
        if (incrementGeneration) {
            loadGeneration++;
        }
        isPageLoading = true;
        hasCommittedVisibleForCurrentLoad = false;
        activeLoadingUrl = url;

        if (!WebViewAccessHelper.isMonitoredSiteUrl(url, getConfiguredSiteUrl())) {
            return;
        }

        final long gen = loadGeneration;
        final String trackedUrl = url;
        slowLoadWatchdogRunnable = () -> {
            if (isDestroyed || activity.isFinishing() || activity.isDestroyed()
                    || gen != loadGeneration || !isPageLoading
                    || isErrorPageVisible() || !isNetworkAvailable()
                    || lastSwitchAlertGeneration == gen
                    || (switchUrlDialog != null && switchUrlDialog.isShowing())) {
                return;
            }
            if (!hasCommittedVisibleForCurrentLoad || webView == null) {
                Log.w(TAG, "Slow page load detected (" + WebViewAccessHelper.SLOW_LOAD_THRESHOLD_MS + "ms) for: " + trackedUrl);
                triggerSwitchUrlAlert(WebViewAccessHelper.AlertReason.SLOW_LOAD, trackedUrl, null, gen);
                return;
            }
            try {
                webView.evaluateJavascript(WebViewAccessHelper.buildSlowLoadContentCheckJs(), value -> {
                    if (isDestroyed || activity.isFinishing() || activity.isDestroyed()
                            || gen != loadGeneration || isErrorPageVisible()
                            || lastSwitchAlertGeneration == gen
                            || (switchUrlDialog != null && switchUrlDialog.isShowing())) {
                        return;
                    }
                    WebViewAccessHelper.DdosGuardInspectResult ddg = WebViewAccessHelper.parseDdosGuardInspectResult(value);
                    if (ddg.isGeoblocked) {
                        Log.w(TAG, "DDoS-Guard geoblock detected during slow-load check for: " + trackedUrl);
                        triggerSwitchUrlAlert(WebViewAccessHelper.AlertReason.DDOS_GUARD_BLOCKED, trackedUrl, ddg.blockedOrigin, gen);
                    } else if (WebViewAccessHelper.isSlowLoadStillStuck(value)) {
                        Log.w(TAG, "Page still lacks content after slow-load timeout for: " + trackedUrl);
                        triggerSwitchUrlAlert(WebViewAccessHelper.AlertReason.SLOW_LOAD, trackedUrl, null, gen);
                    }
                });
            } catch (Exception e) {
                triggerSwitchUrlAlert(WebViewAccessHelper.AlertReason.SLOW_LOAD, trackedUrl, null, gen);
            }
        };
        uiHandler.postDelayed(slowLoadWatchdogRunnable, WebViewAccessHelper.SLOW_LOAD_THRESHOLD_MS);
    }

    private void inspectForDdosGuard(WebView view, String url, long expectedGeneration) {
        if (isDestroyed || view == null || expectedGeneration != loadGeneration
                || lastSwitchAlertGeneration == expectedGeneration
                || isErrorPageVisible()
                || (switchUrlDialog != null && switchUrlDialog.isShowing())) {
            return;
        }
        String effectiveUrl = (url != null && !url.isEmpty()) ? url : lastRequestedUrl;
        if (!WebViewAccessHelper.isMonitoredSiteUrl(effectiveUrl, getConfiguredSiteUrl())) {
            return;
        }
        try {
            view.evaluateJavascript(WebViewAccessHelper.buildDdosGuardInspectJs(), value -> {
                if (isDestroyed || activity.isFinishing() || activity.isDestroyed()
                        || expectedGeneration != loadGeneration
                        || lastSwitchAlertGeneration == expectedGeneration
                        || isErrorPageVisible()) {
                    return;
                }
                WebViewAccessHelper.DdosGuardInspectResult result =
                        WebViewAccessHelper.parseDdosGuardInspectResult(value);
                if (result.isGeoblocked) {
                    Log.w(TAG, "DDoS-Guard geoblock page detected for URL: " + effectiveUrl
                            + " (origin=" + result.blockedOrigin + ")");
                    triggerSwitchUrlAlert(
                            WebViewAccessHelper.AlertReason.DDOS_GUARD_BLOCKED,
                            effectiveUrl,
                            result.blockedOrigin,
                            expectedGeneration
                    );
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "Failed to inspect WebView DOM for DDoS-Guard", e);
        }
    }

    private void triggerSwitchUrlAlert(
            WebViewAccessHelper.AlertReason reason,
            String url,
            String detectedOrigin,
            long gen
    ) {
        activity.runOnUiThread(() -> {
            if (isDestroyed || activity.isFinishing() || activity.isDestroyed()
                    || lastSwitchAlertGeneration == gen
                    || isErrorPageVisible()
                    || (switchUrlDialog != null && switchUrlDialog.isShowing())) {
                return;
            }
            lastSwitchAlertGeneration = gen;
            cancelSlowLoadWatchdog();
            hideDomainChangeSpinner();
            if (isInitialSplashShowing() && callback != null) {
                hasNotifiedInitialPageLoaded = true;
                callback.onInitialPageLoadFailed(url);
            }
            if (switchUrlDialog == null) {
                return;
            }
            switchUrlDialog.show(reason, url, detectedOrigin, new WebViewSwitchUrlDialog.Listener() {
                @Override
                public void onQuickSwitch(WebViewAccessHelper.SwitchSuggestion suggestion) {
                    if (callback != null) {
                        callback.onQuickSwitchUrlRequested(
                                suggestion.targetBaseUrl,
                                suggestion.targetLoadUrl,
                                suggestion.targetIsOtherRegion
                        );
                    }
                }

                @Override
                public void onOpenUrlSelector() {
                    if (callback != null) {
                        callback.onSelectUrlRequested();
                    }
                }

                @Override
                public void onRetryCurrent() {
                    reloadWebView();
                }

                @Override
                public void onDismissed() {
                    if (callback != null) {
                        callback.onWebUiVisibilityChanged();
                    }
                }
            });
            if (callback != null) {
                callback.onWebUiVisibilityChanged();
            }
        });
    }

    private void injectTvDesktopViewport(WebView view) {
        if (!isTvMode || view == null) {
            return;
        }
        String url = view.getUrl();
        if (url == null || "about:blank".equals(url)) {
            return;
        }
        float density = activity.getResources().getDisplayMetrics().density;
        int widthPx = view.getWidth() > 0 ? view.getWidth() : activity.getResources().getDisplayMetrics().widthPixels;
        float widthDp = density > 0f ? (widthPx / density) : widthPx;
        int targetWidth = Math.max(1280, Math.round(widthDp));
        float initialScale = Math.max(0.35f, Math.min(1.0f, widthDp / (float) targetWidth));
        String targetContent = String.format(
                java.util.Locale.US,
                "width=%d, initial-scale=%.3f, minimum-scale=0.3, maximum-scale=2.0",
                targetWidth,
                initialScale
        );
        String js = "(function(){"
                + "try{"
                + "  var target='" + targetContent + "';"
                + "  var apply=function(){"
                + "    var head=document.head||document.getElementsByTagName('head')[0];"
                + "    if(!head)return;"
                + "    var meta=document.querySelector('meta[name=\"viewport\"]');"
                + "    if(!meta){"
                + "      meta=document.createElement('meta');"
                + "      meta.setAttribute('name','viewport');"
                + "      head.appendChild(meta);"
                + "    }"
                + "    if(meta.getAttribute('content')!==target){"
                + "      meta.setAttribute('content',target);"
                + "    }"
                + "  };"
                + "  apply();"
                + "  if(!window.__animelibTvViewportObs && window.MutationObserver && document.head){"
                + "    window.__animelibTvViewportObs=new MutationObserver(function(){apply();});"
                + "    window.__animelibTvViewportObs.observe(document.head,{childList:true,subtree:true,attributes:true,attributeFilter:['content']});"
                + "  }"
                + "}catch(e){}"
                + "})();";
        view.evaluateJavascript(js, null);
    }

    public void onStart() {
        if (webView != null && !isDestroyed) {
            webView.onResume();
            String currentUrl = webView.getUrl();
            if (currentUrl != null && !"about:blank".equals(currentUrl)) {
                LatestViewsManager.injectLatestViewsToWebView(webView);
                if (jsInjectionsHandler != null) {
                    jsInjectionsHandler.reinjectDomListeners(webView);
                }
            }
        }
    }

    public void onStop() {
        cancelSlowLoadWatchdog();
        if (webView != null && !isDestroyed) {
            webView.onPause();
        }
        IO_EXECUTOR.execute(() -> {
            try {
                CookieManager.getInstance().flush();
            } catch (Exception ignored) {}
        });
    }

    public void destroy() {
        isDestroyed = true;
        cancelSlowLoadWatchdog();
        if (switchUrlDialog != null) {
            switchUrlDialog.dismiss();
        }
        uiHandler.removeCallbacksAndMessages(null);
        if (jsInjectionsHandler != null) {
            jsInjectionsHandler.setOnPlayerButtonClickListener(null);
        }
        if (customView != null) {
            try {
                if (fullscreenContainer != null) {
                    fullscreenContainer.removeView(customView);
                }
            } catch (Exception ignored) {}
            customView = null;
        }
        if (customViewCallback != null) {
            try {
                customViewCallback.onCustomViewHidden();
            } catch (Exception ignored) {}
            customViewCallback = null;
        }
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.removeJavascriptInterface("AndroidInterface");
                webView.removeJavascriptInterface("CookieManager");
                if (webView.getParent() instanceof ViewGroup) {
                    ((ViewGroup) webView.getParent()).removeView(webView);
                }
                webView.setWebChromeClient(null);
                webView.setWebViewClient(null);
                webView.destroy();
            } catch (Exception e) {
                Log.w(TAG, "Error destroying WebView", e);
            }
        }
    }

    public void resetPageLoadedState() {
        this.hasNotifiedInitialPageLoaded = false;
    }
}
