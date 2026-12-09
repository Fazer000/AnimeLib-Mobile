package com.example.animelib.ui.sheets;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;

import androidx.annotation.NonNull;

import java.util.HashMap;
import java.util.Map;

import com.example.animelib.MainActivity;
import com.example.animelib.R;
import com.example.animelib.controllers.JSInjectionsHandler;
import com.example.animelib.controllers.TvWebViewCursorController;
import com.example.animelib.ui.views.TvCursorOverlayView;
import com.example.animelib.util.CookieSyncManager;
import com.example.animelib.VideoPlayerActivity;
import com.example.animelib.util.TvDeviceUtils;
import com.example.animelib.util.TvFocusHelper;
import com.example.animelib.util.VideoUrlHelper;
import com.example.animelib.util.WebViewHelper;
import com.google.android.material.bottomsheet.BottomSheetBehavior;

public class TitleWebViewBottomSheet extends FlexibleBottomSheetDialog {

    private static final String TAG = "TitleWebViewBS";

    private final String titleName;
    private final String targetUrl;

    private FrameLayout layoutWebHeader;
    private ImageView btnRefreshWeb;
    private ImageView btnCloseWeb;
    private ProgressBar progressBarWeb;
    private WebView webViewTitle;
    private View layoutWebError;
    private Button btnRetryWeb;
    private JSInjectionsHandler jsInjectionsHandler;
    private TvCursorOverlayView tvCursorOverlayView;
    private TvWebViewCursorController tvCursorController;
    private boolean hasInitializedTvCursor = false;
    private boolean isNavigatingToPlayer = false;
    private boolean isCheckingHeaderBack = false;
    private boolean bypassHeaderBackCheck = false;

    public TitleWebViewBottomSheet(@NonNull Context context, String titleName, String targetUrl) {
        super(context);
        this.titleName = titleName;
        this.targetUrl = ensureAbsoluteUrl(context, targetUrl);
    }

    public static String ensureAbsoluteUrl(Context context, String url) {
        if (url == null || url.trim().isEmpty()) return url;
        String trimmed = url.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed;
        }
        String baseUrl = "https://v5.animelib.org";
        if (context != null) {
            try {
                com.example.animelib.data.DatabaseManager db = com.example.animelib.data.DatabaseManager.getInstance(context);
                String dbUrl = db.getCachedSiteUrlOrNull();
                if (dbUrl == null || dbUrl.trim().isEmpty()) {
                    dbUrl = db.getSiteUrl();
                }
                if (dbUrl != null && !dbUrl.trim().isEmpty()) {
                    baseUrl = dbUrl;
                }
            } catch (Exception ignored) {}
        }
        if (!trimmed.startsWith("/")) {
            trimmed = "/" + trimmed;
        }
        return baseUrl + trimmed;
    }

    private Activity getActivityFromContext(Context ctx) {
        while (ctx instanceof ContextWrapper) {
            if (ctx instanceof Activity) {
                return (Activity) ctx;
            }
            ctx = ((ContextWrapper) ctx).getBaseContext();
        }
        return (ctx instanceof Activity) ? (Activity) ctx : null;
    }

    private synchronized void openPlayerFromUrl(String rawUrl) {
        Activity act = getActivityFromContext(getContext());
        if (act == null || act.isFinishing() || act.isDestroyed()) {
            Log.w(TAG, "Activity is null or finishing, cannot start player");
            return;
        }

        act.runOnUiThread(() -> {
            if (act.isFinishing() || act.isDestroyed()) {
                return;
            }
            synchronized (TitleWebViewBottomSheet.this) {
                if (isNavigatingToPlayer) {
                    Log.d(TAG, "Already navigating to player, ignoring duplicate request: " + rawUrl);
                    return;
                }
                isNavigatingToPlayer = true;
            }

            String currentUrl = (webViewTitle != null && webViewTitle.getUrl() != null) ? webViewTitle.getUrl() : targetUrl;
            String finalUrl = VideoUrlHelper.resolveAnimeUrl(rawUrl, currentUrl);
            Log.d(TAG, "Opening VideoPlayerActivity with resolved URL: " + finalUrl);

            try {
                dismiss();
            } catch (Exception e) {
                Log.w(TAG, "Error dismissing BottomSheet: " + e.getMessage());
            }

            if (act instanceof MainActivity) {
                ((MainActivity) act).getAuthAndStartVideoPlayer(finalUrl);
            } else {
                VideoPlayerActivity.startFromAnimePage(act, finalUrl);
            }
        });
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        View view = LayoutInflater.from(getContext()).inflate(R.layout.bs_title_webview, null);
        setContentView(view);
        setCanceledOnTouchOutside(true);
        setCancelable(true);

        FlexibleBottomSheetUtils.setupFlexibleStyle(this);

        FrameLayout webViewContainer = view.findViewById(R.id.webViewContainer);
        if (webViewContainer != null) {
            boolean isTv = TvDeviceUtils.isTv(getContext());
            int screenHeight = getContext().getResources().getDisplayMetrics().heightPixels;
            int targetHeight = (int) (screenHeight * (isTv ? 0.76f : 0.70f));
            ViewGroup.LayoutParams lp = webViewContainer.getLayoutParams();
            if (lp != null) {
                lp.height = targetHeight;
                webViewContainer.setLayoutParams(lp);
            }
        }

        initViews(view);
        setupWebView();
        setupTvCursorIfNeeded(webViewContainer);
        loadUrl();
        setupBehavior();
    }

    private void setupTvCursorIfNeeded(FrameLayout webViewContainer) {
        if (!TvDeviceUtils.isTv(getContext()) || webViewContainer == null || webViewTitle == null) {
            return;
        }
        TvFocusHelper.applyCircleFocus(btnRefreshWeb);
        TvFocusHelper.applyCircleFocus(btnCloseWeb);
        TvFocusHelper.applyRectFocus(btnRetryWeb);
        if (btnRefreshWeb != null) {
            btnRefreshWeb.setNextFocusRightId(R.id.btnCloseWeb);
            btnRefreshWeb.setNextFocusDownId(View.NO_ID);
        }
        if (btnCloseWeb != null) {
            btnCloseWeb.setNextFocusLeftId(R.id.btnRefreshWeb);
            btnCloseWeb.setNextFocusDownId(View.NO_ID);
        }

        tvCursorOverlayView = new TvCursorOverlayView(getContext());
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        );
        tvCursorOverlayView.setLayoutParams(lp);
        tvCursorOverlayView.setElevation(16f * getContext().getResources().getDisplayMetrics().density);
        webViewContainer.addView(tvCursorOverlayView);

        tvCursorController = new TvWebViewCursorController(
                webViewContainer,
                webViewTitle,
                tvCursorOverlayView,
                () -> isShowing()
                        && webViewTitle != null
                        && (layoutWebError == null || layoutWebError.getVisibility() != View.VISIBLE)
                        && !isHeaderControlFocused()
        );

        returnCursorFocusToWebView();
    }

    void onTvSheetLaidOut() {
        if (!TvDeviceUtils.isTv(getContext()) || tvCursorController == null || !isShowing()) {
            return;
        }
        if (layoutWebError != null && layoutWebError.getVisibility() == View.VISIBLE) {
            return;
        }
        View anchor = tvCursorOverlayView != null ? tvCursorOverlayView : webViewTitle;
        if (anchor != null) {
            anchor.post(() -> {
                if (!isShowing() || tvCursorController == null) {
                    return;
                }
                if (layoutWebError != null && layoutWebError.getVisibility() == View.VISIBLE) {
                    return;
                }
                if (!hasInitializedTvCursor || isHeaderControlFocused()) {
                    hasInitializedTvCursor = true;
                    returnCursorFocusToWebView();
                }
            });
        }
    }

    private void returnCursorFocusToWebView() {
        if (btnRefreshWeb != null) btnRefreshWeb.clearFocus();
        if (btnCloseWeb != null) btnCloseWeb.clearFocus();
        if (btnRetryWeb != null) btnRetryWeb.clearFocus();
        if (webViewTitle != null) {
            webViewTitle.requestFocus();
        }
        if (tvCursorController != null) {
            tvCursorController.showInitialCursor();
        }
    }

    private boolean isHeaderControlFocused() {
        return (btnRefreshWeb != null && btnRefreshWeb.hasFocus())
                || (btnCloseWeb != null && btnCloseWeb.hasFocus());
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!TvDeviceUtils.isTv(getContext())) {
            return;
        }
        if (!hasFocus) {
            if (tvCursorController != null) {
                tvCursorController.cancelActiveInput();
            }
        } else if (!hasInitializedTvCursor
                && (layoutWebError == null || layoutWebError.getVisibility() != View.VISIBLE)) {
            hasInitializedTvCursor = true;
            returnCursorFocusToWebView();
        }
    }

    @Override
    public boolean dispatchKeyEvent(@NonNull android.view.KeyEvent event) {
        if (tvCursorController != null && TvDeviceUtils.isTv(getContext())) {
            int keyCode = event.getKeyCode();
            int action = event.getAction();

            if (isHeaderControlFocused()) {
                if (action == android.view.KeyEvent.ACTION_DOWN
                        && keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                    returnCursorFocusToWebView();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }

            if (layoutWebError != null && layoutWebError.getVisibility() == View.VISIBLE) {
                if (action == android.view.KeyEvent.ACTION_DOWN
                        && keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP
                        && btnRetryWeb != null && btnRetryWeb.hasFocus()
                        && btnRefreshWeb != null) {
                    btnRefreshWeb.requestFocus();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }

            if (action == android.view.KeyEvent.ACTION_DOWN
                    && keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP
                    && event.getRepeatCount() == 0
                    && tvCursorOverlayView != null
                    && tvCursorOverlayView.isCursorInitialized()
                    && tvCursorOverlayView.getCursorY() <= 4f * getContext().getResources().getDisplayMetrics().density
                    && webViewTitle != null
                    && !webViewTitle.canScrollVertically(-1)
                    && btnRefreshWeb != null) {
                tvCursorController.cancelActiveInput();
                tvCursorOverlayView.hideImmediately();
                btnRefreshWeb.requestFocus();
                return true;
            }

            if (tvCursorController.dispatchKeyEvent(event)) {
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void setupBehavior() {
        BottomSheetBehavior<FrameLayout> behavior = getBehavior();
        if (behavior != null) {
            behavior.setFitToContents(true);
            behavior.setSkipCollapsed(true);
            behavior.setHideable(true);
            if (TvDeviceUtils.isTv(getContext())) {
                behavior.setDraggable(false);
            }
            int screenHeight = getContext().getResources().getDisplayMetrics().heightPixels;
            behavior.setPeekHeight(screenHeight * 2);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        }
    }

    private void initViews(View root) {
        layoutWebHeader = root.findViewById(R.id.layoutWebHeader);
        btnRefreshWeb = root.findViewById(R.id.btnRefreshWeb);
        btnCloseWeb = root.findViewById(R.id.btnCloseWeb);
        progressBarWeb = root.findViewById(R.id.progressBarWeb);
        webViewTitle = root.findViewById(R.id.webViewTitle);
        layoutWebError = root.findViewById(R.id.layoutWebError);
        btnRetryWeb = root.findViewById(R.id.btnRetryWeb);

        updateHeaderColor(targetUrl);

        if (btnCloseWeb != null) {
            btnCloseWeb.setOnClickListener(v -> dismiss());
        }

        if (btnRefreshWeb != null) {
            btnRefreshWeb.setOnClickListener(v -> {
                if (webViewTitle != null) {
                    try {
                        webViewTitle.reload();
                    } catch (Exception e) {
                        Log.e(TAG, "Error reloading webView: " + e.getMessage());
                    }
                }
                if (TvDeviceUtils.isTv(getContext())) {
                    returnCursorFocusToWebView();
                }
            });
        }

        if (btnRetryWeb != null) {
            btnRetryWeb.setOnClickListener(v -> {
                if (layoutWebError != null) {
                    layoutWebError.setVisibility(View.GONE);
                }
                if (webViewTitle != null) {
                    try {
                        webViewTitle.reload();
                    } catch (Exception e) {
                        Log.e(TAG, "Error retrying webView: " + e.getMessage());
                    }
                }
                if (TvDeviceUtils.isTv(getContext())) {
                    returnCursorFocusToWebView();
                }
            });
        }
    }

    @Override
    protected boolean onHandleInternalBack() {
        if (bypassHeaderBackCheck) {
            bypassHeaderBackCheck = false;
            return false;
        }
        if (webViewTitle != null && jsInjectionsHandler != null) {
            if (isCheckingHeaderBack) {
                return true;
            }
            isCheckingHeaderBack = true;
            jsInjectionsHandler.tryClickHeaderBackButton(webViewTitle, handled -> {
                isCheckingHeaderBack = false;
                if (!isShowing()) {
                    return;
                }
                if (!handled) {
                    boolean wentBack = false;
                    if (webViewTitle != null) {
                        try {
                            if (webViewTitle.canGoBack()) {
                                webViewTitle.goBack();
                                wentBack = true;
                            }
                        } catch (Exception ignored) {}
                    }
                    if (!wentBack) {
                        bypassHeaderBackCheck = true;
                        TitleWebViewBottomSheet.super.onBackPressed();
                    }
                }
            });
            return true;
        }
        if (webViewTitle != null) {
            try {
                if (webViewTitle.canGoBack()) {
                    webViewTitle.goBack();
                    return true;
                }
            } catch (Exception ignored) {}
        }
        return false;
    }

    private void setupWebView() {
        if (webViewTitle == null) return;

        try {
            jsInjectionsHandler = new JSInjectionsHandler(getContext());
            jsInjectionsHandler.setOnPlayerButtonClickListener(this::openPlayerFromUrl);
            jsInjectionsHandler.addJavaScriptInterface(webViewTitle);

            // Синхронизируем куки сети Lib перед загрузкой BottomSheet
            CookieSyncManager.syncAllCookies();

            WebViewHelper.configureCommonSettings(webViewTitle, WebViewHelper.MOBILE_USER_AGENT);
            webViewTitle.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT);
            if (TvDeviceUtils.isTv(getContext())) {
                webViewTitle.getSettings().setNeedInitialFocus(false);
                webViewTitle.getSettings().setTextZoom(100);
                webViewTitle.setInitialScale(0);
                webViewTitle.setFocusable(true);
                webViewTitle.setFocusableInTouchMode(true);
                webViewTitle.setDefaultFocusHighlightEnabled(false);
            }
            WebViewHelper.attachCookieBridge(webViewTitle);

            try {
                webViewTitle.setBackgroundColor(com.example.animelib.util.ThemeUtils.getSiteHeaderColor(getContext(), targetUrl));
            } catch (Exception ignored) {}

            webViewTitle.setOnTouchListener((v, event) -> {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                    if (v.getParent() != null) {
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    if (v.getParent() != null) {
                        v.getParent().requestDisallowInterceptTouchEvent(false);
                    }
                }
                return false;
            });

            webViewTitle.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    if (request != null && request.getUrl() != null) {
                        return handleUrlLoading(request.getUrl().toString());
                    }
                    return false;
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView view, String url) {
                    return handleUrlLoading(url);
                }

                private boolean handleUrlLoading(String url) {
                    if (url == null) return false;

                    if (WebViewHelper.isExternalScheme(url)) {
                        WebViewHelper.handleExternalUrl(getContext(), url);
                        return true;
                    }

                    if (url.contains("/watch") || url.contains("episode")) {
                        openPlayerFromUrl(url);
                        return true;
                    }
                    return false;
                }

                @Override
                public void onPageStarted(WebView view, String url, Bitmap favicon) {
                    super.onPageStarted(view, url, favicon);
                    updateHeaderColor(url);
                    CookieSyncManager.syncFromUrl(url);
                    CookieSyncManager.injectAuthLocalStorage(view);
                    if (progressBarWeb != null) {
                        progressBarWeb.setVisibility(View.VISIBLE);
                    }
                    if (layoutWebError != null) {
                        layoutWebError.setVisibility(View.GONE);
                    }
                    if (tvCursorController != null) {
                        tvCursorController.onHostUiStateChanged();
                    }
                    WebViewHelper.applyForceDarkForUrl(view, url);
                    if (jsInjectionsHandler != null) {
                        jsInjectionsHandler.setupPlayerButtonListeners(view);
                        jsInjectionsHandler.setupBottomSheetInjections(view);
                    }
                }

                @Override
                public void onPageCommitVisible(WebView view, String url) {
                    super.onPageCommitVisible(view, url);
                    if (progressBarWeb != null) {
                        progressBarWeb.setVisibility(View.GONE);
                    }
                    if (jsInjectionsHandler != null) {
                        jsInjectionsHandler.reinjectDomListeners(view);
                        jsInjectionsHandler.setupBottomSheetInjections(view);
                    }
                }

                @Override
                public void onPageFinished(WebView view, String url) {
                    super.onPageFinished(view, url);
                    updateHeaderColor(url);
                    CookieSyncManager.syncFromUrl(url);
                    CookieSyncManager.injectAuthLocalStorage(view);
                    com.example.animelib.util.LatestViewsManager.injectLatestViewsToWebView(view);
                    WebViewHelper.applyForceDarkForUrl(view, url);
                    if (progressBarWeb != null) {
                        progressBarWeb.setVisibility(View.GONE);
                    }
                    if (jsInjectionsHandler != null) {
                        jsInjectionsHandler.reinjectDomListeners(view);
                        jsInjectionsHandler.setupBottomSheetInjections(view);
                    }
                }

                @Override
                public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                    super.doUpdateVisitedHistory(view, url, isReload);
                    if (url == null || "about:blank".equals(url)) {
                        return;
                    }
                    String lowerUrl = url.toLowerCase();
                    if (!isReload && (lowerUrl.contains("animelib") || lowerUrl.contains("anilib"))
                            && url.contains("/watch")) {
                        openPlayerFromUrl(url);
                        return;
                    }
                    if (jsInjectionsHandler != null) {
                        jsInjectionsHandler.reinjectDomListeners(view);
                        jsInjectionsHandler.setupBottomSheetInjections(view);
                    }
                }

                @Override
                public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                    super.onReceivedError(view, request, error);
                    if (request != null && request.isForMainFrame()) {
                        if (progressBarWeb != null) {
                            progressBarWeb.setVisibility(View.GONE);
                        }
                        if (layoutWebError != null) {
                            layoutWebError.setVisibility(View.VISIBLE);
                        }
                        if (tvCursorController != null) {
                            tvCursorController.onHostUiStateChanged();
                        }
                        if (TvDeviceUtils.isTv(getContext()) && btnRetryWeb != null) {
                            btnRetryWeb.post(btnRetryWeb::requestFocus);
                        }
                    }
                }

                @Override
                public void onReceivedSslError(WebView view, android.webkit.SslErrorHandler handler, android.net.http.SslError error) {
                    if (error != null) {
                        Log.w(TAG, "WebView SSL error blocked: primary=" + error.getPrimaryError() + ", url=" + error.getUrl());
                    }
                    if (handler != null) {
                        handler.cancel();
                    }
                }
            });

            webViewTitle.setWebChromeClient(new WebChromeClient() {
                @Override
                public void onProgressChanged(WebView view, int newProgress) {
                    if (progressBarWeb != null) {
                        if (newProgress < 100) {
                            progressBarWeb.setVisibility(View.VISIBLE);
                            progressBarWeb.setProgress(newProgress);
                        } else {
                            progressBarWeb.setVisibility(View.GONE);
                        }
                    }
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "Failed to setup WebView: " + e.getMessage(), e);
        }
    }

    private Map<String, String> getRequestHeaders() {
        Map<String, String> headers = new java.util.HashMap<>();
        headers.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8");
        headers.put("Accept-Language", "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7");
        return headers;
    }

    private void loadUrl() {
        if (webViewTitle != null && targetUrl != null && !targetUrl.isEmpty()) {
            Log.d(TAG, "Loading URL in BottomSheet WebView: " + targetUrl);
            try {
                CookieSyncManager.syncFromUrl(targetUrl);
                webViewTitle.loadUrl(targetUrl, getRequestHeaders());
            } catch (Exception e) {
                Log.e(TAG, "Failed to load URL: " + e.getMessage(), e);
            }
        }
    }

    private void updateHeaderColor(String url) {
        if (layoutWebHeader == null) return;
        Context context = getContext();
        if (context == null) return;

        int headerColor = com.example.animelib.util.ThemeUtils.getSiteHeaderColor(context, url);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(headerColor);
        float radius = 20 * context.getResources().getDisplayMetrics().density;
        bg.setCornerRadii(new float[]{
                radius, radius, // top-left
                radius, radius, // top-right
                0, 0,           // bottom-right
                0, 0            // bottom-left
        });
        layoutWebHeader.setBackground(bg);
    }

    @Override
    public void dismiss() {
        if (tvCursorController != null) {
            tvCursorController.destroy();
            tvCursorController = null;
        }
        tvCursorOverlayView = null;
        if (webViewTitle != null) {
            final WebView wv = webViewTitle;
            webViewTitle = null;
            try {
                wv.stopLoading();
                if (wv.getParent() instanceof ViewGroup) {
                    ((ViewGroup) wv.getParent()).removeView(wv);
                }
                wv.post(() -> {
                    try {
                        wv.destroy();
                    } catch (Exception e) {
                        Log.w(TAG, "Error destroying webView: " + e.getMessage());
                    }
                });
            } catch (Exception e) {
                Log.w(TAG, "Error detaching webView: " + e.getMessage());
            }
        }
        try {
            super.dismiss();
        } catch (Exception t) {
            Log.w(TAG, "Error dismissing dialog: " + t.getMessage());
        }
    }
}
