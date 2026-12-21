package com.example.animelib;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.FrameLayout;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.splashscreen.SplashScreen;
import androidx.core.splashscreen.SplashScreenViewProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.example.animelib.api.ApiClientCore;
import com.example.animelib.api.ApiService;
import com.example.animelib.controllers.MainAuthController;
import com.example.animelib.controllers.MainBannerController;
import com.example.animelib.controllers.MainWebViewController;
import com.example.animelib.controllers.AppSplashController;
import com.example.animelib.controllers.TvWebViewCursorController;
import com.example.animelib.data.DatabaseManager;
import com.example.animelib.models.UpdateInfo;
import com.example.animelib.ui.sheets.settings.ThemeSelectionBottomSheet;
import com.example.animelib.ui.views.TvCursorOverlayView;
import com.example.animelib.controllers.JSInjectionsHandler;
import com.example.animelib.util.CustomToast;
import com.example.animelib.util.DesignTokens;
import com.example.animelib.util.ThemeUtils;
import com.example.animelib.util.TvDeviceUtils;
import com.example.animelib.util.UpdateManager;
import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.google.gson.Gson;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.OkHttpClient;

public class MainActivity extends AppCompatActivity {

    private static final String SEARCH_FRAGMENT_TAG = "search_dialog";

    private WebView webView;
    private CircularProgressIndicator spinner;
    private FrameLayout spinnerBackground;
    private SwipeRefreshLayout swipeRefreshLayout;
    private FrameLayout fullscreenContainer;
    private View webErrorLayout;
    private TvWebViewCursorController tvCursorController;

    private long lastBackPressTime = 0;
    private boolean isHandlingHeaderBack = false;
    private static final int BACK_PRESS_INTERVAL = 2000;
    private static final int REQUEST_URL_INPUT = 1001;

    private OkHttpClient httpClient;
    private ExecutorService executor;
    private Gson gson;

    private ApiService apiService;
    private JSInjectionsHandler jsInjectionsHandler;
    private ThemeSelectionBottomSheet themeBottomSheet;
    private DatabaseManager databaseManager;

    private boolean isUrlInputShowing = false;
    private boolean hasInitialUrlLoaded = false;
    private boolean hasShownInitialBanner = false;
    private boolean hasCompletedInitialWebSplash = false;
    private String pendingBannerUrlAfterSplash = null;

    private static final long INITIAL_WEB_SPLASH_TIMEOUT_MS = 16000L;

    private MainBannerController bannerController;
    private MainAuthController authController;
    private MainWebViewController webViewController;
    private AppSplashController webSplashController;
    private com.example.animelib.ui.sheets.AnixartImportBottomSheet anixartImportBottomSheet;
    private com.example.animelib.ui.sheets.CustomSelectBottomSheet customSelectBottomSheet;
    private com.example.animelib.ui.sheets.SiteSelectionBottomSheet siteSelectionBottomSheet;
    private okhttp3.Call startupUpdateCheckCall;

    private final androidx.activity.result.ActivityResultLauncher<String> filePickerLauncher =
            registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.GetContent(), uri -> {
                if (uri != null && anixartImportBottomSheet != null) {
                    String fileName = getFileNameFromUri(uri);
                    anixartImportBottomSheet.onFileSelected(uri, fileName);
                }
            });

    private String getFileNameFromUri(android.net.Uri uri) {
        String name = "anixart_list.txt";
        if (uri == null) return name;
        if ("content".equals(uri.getScheme())) {
            try (android.database.Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int nameIdx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                    if (nameIdx >= 0) {
                        name = cursor.getString(nameIdx);
                    }
                }
            } catch (Exception ignored) {}
        } else if ("file".equals(uri.getScheme())) {
            name = uri.getLastPathSegment();
        }
        return name;
    }

    public void showAnixartImportBottomSheet() {
        if (isFinishing() || isDestroyed()) return;
        if (anixartImportBottomSheet == null || !anixartImportBottomSheet.isShowing()) {
            anixartImportBottomSheet = new com.example.animelib.ui.sheets.AnixartImportBottomSheet(this);
            anixartImportBottomSheet.setFilePickerRequester(() -> {
                try {
                    filePickerLauncher.launch("text/*");
                } catch (Exception e) {
                    try {
                        filePickerLauncher.launch("*/*");
                    } catch (Exception ex) {
                        CustomToast.showWarning(this, "Не удалось открыть выбор файла");
                    }
                }
            });
            anixartImportBottomSheet.setOnDismissListener(dialog -> notifyTvCursorUiStateChanged(true));
            anixartImportBottomSheet.show();
            notifyTvCursorUiStateChanged(false);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        int initialTheme = ThemeUtils.getSavedThemePreference(this);
        ThemeUtils.applyThemeToActivity(this, initialTheme);

        SplashScreen splashScreen = SplashScreen.installSplashScreen(this);
        splashScreen.setOnExitAnimationListener(SplashScreenViewProvider::remove);

        super.onCreate(savedInstanceState);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            try {
                getSplashScreen().setOnExitAnimationListener(android.window.SplashScreenView::remove);
            } catch (Exception ignored) {}
        }
        JSInjectionsHandler.preloadAssetsAsync(this);
        setContentView(R.layout.activity_main);

        if (savedInstanceState != null) {
            isUrlInputShowing = savedInstanceState.getBoolean("isUrlInputShowing", false);
            hasShownInitialBanner = savedInstanceState.getBoolean("hasShownInitialBanner", false);
            hasCompletedInitialWebSplash = savedInstanceState.getBoolean("hasCompletedInitialWebSplash", false);
            pendingBannerUrlAfterSplash = savedInstanceState.getString("pendingBannerUrlAfterSplash", null);
        }

        webView = findViewById(R.id.webView);
        spinner = findViewById(R.id.spinner);
        spinnerBackground = findViewById(R.id.spinnerBackground);
        swipeRefreshLayout = findViewById(R.id.swipeRefreshLayout);
        fullscreenContainer = findViewById(R.id.fullscreenContainer);
        webErrorLayout = findViewById(R.id.webErrorLayout);

        webSplashController = new AppSplashController(INITIAL_WEB_SPLASH_TIMEOUT_MS);
        webSplashController.initViews(
                findViewById(R.id.mainRootContainer),
                R.id.webSplashScreenOverlay,
                R.id.webSplashContent,
                R.id.webSplashLogoView,
                R.id.webSplashStatusText
        );
        webSplashController.bindSiteLogoView(findViewById(R.id.webSplashSiteLogo));
        webSplashController.setOnSafetyTimeoutCallback(() -> {
            hasCompletedInitialWebSplash = true;
            updateSystemBarColors();
            flushPendingBannerAfterSplash();
            notifyTvCursorUiStateChanged(true);
        });
        if (hasCompletedInitialWebSplash) {
            webSplashController.dismissImmediately();
        } else {
            String initialUrl = getFastKnownSiteUrl();
            if (initialUrl != null && !initialUrl.isEmpty()) {
                webSplashController.setSiteLogoRes(com.example.animelib.util.SiteUtils.getSiteLogoRes(initialUrl));
            }
            webSplashController.showOnEntry();
            if (isUrlInputShowing) {
                webSplashController.pauseTimers();
            }
            updateSystemBarColors();
        }

        httpClient = ApiClientCore.getSharedHttpClient();
        executor = Executors.newSingleThreadExecutor();
        gson = ApiClientCore.getSharedGson();

        apiService = new ApiService(this);
        databaseManager = DatabaseManager.getInstance(this);

        authController = new MainAuthController(this, databaseManager);
        jsInjectionsHandler = new JSInjectionsHandler(this);

        bannerController = new MainBannerController(this, new MainBannerController.BannerCallback() {
            @Override
            public void onChangeUrlRequested() {
                showUrlInputActivity();
            }

            @Override
            public void onDomainSelected(String targetUrl) {
                hasInitialUrlLoaded = true;
                try {
                    if (databaseManager != null) databaseManager.saveSiteUrl(targetUrl);
                } catch (Exception e) {
                    Log.e("MainActivity", "Failed to save domain from banner", e);
                }
                loadUrl(targetUrl, true);
            }
        });

        webViewController = new MainWebViewController(
                this,
                webView,
                spinner,
                spinnerBackground,
                swipeRefreshLayout,
                fullscreenContainer,
                jsInjectionsHandler,
                new MainWebViewController.WebViewCallback() {
                    @Override
                    public void onWatchUrlIntercepted(String resolvedUrl) {
                        getAuthAndStartVideoPlayer(resolvedUrl);
                    }

                    @Override
                    public void onDomainChanged(String newDomain) {
                        Log.d("MainActivity", "Domain changed to: " + newDomain);
                        runOnUiThread(() -> updateSystemBarColors(webView != null ? webView.getUrl() : newDomain));
                    }

                    @Override
                    public void onInitialPageLoaded(String loadedUrl) {
                        runOnUiThread(() -> dismissInitialWebSplash(loadedUrl));
                    }

                    @Override
                    public void onInitialPageLoadFailed(String failingUrl) {
                        runOnUiThread(() -> {
                            pendingBannerUrlAfterSplash = null;
                            dismissInitialWebSplash(failingUrl);
                        });
                    }

                    @Override
                    public boolean isInitialSplashActive() {
                        return isInitialWebSplashActive();
                    }

                    @Override
                    public void onWebUiVisibilityChanged() {
                        notifyTvCursorUiStateChanged(true);
                    }

                    @Override
                    public void onSelectUrlRequested() {
                        runOnUiThread(() -> showUrlInputActivity());
                    }

                    @Override
                    public void onQuickSwitchUrlRequested(String targetBaseUrl, String targetLoadUrl, boolean targetIsOtherRegion) {
                        runOnUiThread(() -> {
                            hasInitialUrlLoaded = true;
                            com.example.animelib.util.SiteUtils.setSavedRegionOther(MainActivity.this, targetIsOtherRegion);
                            try {
                                if (databaseManager != null && targetBaseUrl != null && !targetBaseUrl.isEmpty()) {
                                    databaseManager.saveSiteUrl(targetBaseUrl);
                                }
                            } catch (Exception e) {
                                Log.e("MainActivity", "Failed to save switched domain", e);
                            }
                            if (bannerController != null) {
                                bannerController.hideUrlTopBannerAnimated();
                            }
                            String urlToOpen = (targetLoadUrl != null && !targetLoadUrl.isEmpty())
                                    ? targetLoadUrl
                                    : targetBaseUrl;
                            showSiteSplashOverlay(urlToOpen);
                            loadUrl(urlToOpen, false);
                            CustomToast.showInfo(MainActivity.this,
                                    "Переключение на " + com.example.animelib.util.SiteUtils.getDomainHost(targetBaseUrl));
                        });
                    }
                }
        );

        getWindow().setFlags(
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        );

        loadAndApplyTheme();
        authController.updateTokensOnStartup();

        setupRefreshLayout();
        setupTvCursorIfNeeded();
        setupBackPressHandler();

        checkAndLoadUrl(savedInstanceState);
        checkForUpdatesOnStartup();
    }

    private void setupTvCursorIfNeeded() {
        if (!TvDeviceUtils.isTv(this)) {
            return;
        }
        TvCursorOverlayView tvCursorOverlay = findViewById(R.id.tvCursorOverlay);
        View rootContainer = findViewById(R.id.mainRootContainer);
        if (tvCursorOverlay == null || rootContainer == null || webView == null) {
            return;
        }
        tvCursorController = new TvWebViewCursorController(
                rootContainer,
                webView,
                tvCursorOverlay,
                this::shouldInterceptWebViewCursor
        );
        tvCursorController.setOverlayClickDelegate(new TvWebViewCursorController.OverlayClickDelegate() {
            @Override
            public boolean hasClickableOverlayAtScreenPoint(int screenX, int screenY) {
                return findClickableOverlayAtScreenPoint(screenX, screenY) != null;
            }

            @Override
            public void dispatchClickAtScreenPoint(int screenX, int screenY) {
                View target = findClickableOverlayAtScreenPoint(screenX, screenY);
                if (target != null) {
                    target.performClick();
                }
            }
        });
        if (bannerController != null) {
            bannerController.setVisibilityListener(visible -> onOverlayAlertVisibilityChanged());
        }
        CustomToast.setUpdateAlertVisibilityListener(visible -> onOverlayAlertVisibilityChanged());
        getSupportFragmentManager().addOnBackStackChangedListener(() -> {
            notifyTvCursorUiStateChanged(getSupportFragmentManager().getBackStackEntryCount() == 0);
        });
    }

    private boolean isOverlayAlertVisible() {
        return (bannerController != null && bannerController.isVisible())
                || CustomToast.isUpdateAlertShowing();
    }

    private boolean shouldInterceptWebViewCursor() {
        return shouldInterceptWebViewDpad() && !isOverlayAlertVisible();
    }

    private void onOverlayAlertVisibilityChanged() {
        if (isFinishing() || isDestroyed() || tvCursorController == null) {
            return;
        }
        if (!shouldInterceptWebViewDpad()) {
            tvCursorController.onHostUiStateChanged();
            return;
        }
        if (bannerController != null && bannerController.isVisible()) {
            tvCursorController.onHostUiStateChanged();
            bannerController.requestInitialTvFocus();
            return;
        }
        if (CustomToast.isUpdateAlertShowing()) {
            tvCursorController.onHostUiStateChanged();
            CustomToast.requestUpdateAlertFocus();
            return;
        }
        tvCursorController.onHostUiStateChanged();
        tvCursorController.showInitialCursor();
    }

    private void notifyTvCursorUiStateChanged(boolean showIfActive) {
        if (tvCursorController == null) {
            return;
        }
        if (showIfActive) {
            onOverlayAlertVisibilityChanged();
        } else {
            tvCursorController.onHostUiStateChanged();
        }
    }

    private View findClickableOverlayAtScreenPoint(int screenX, int screenY) {
        if (getWindow() != null) {
            View decor = getWindow().getDecorView();
            View toastView = decor.findViewWithTag("CUSTOM_TOAST_VIEW_TAG");
            if (toastView != null && toastView.isShown() && toastView.isClickable()
                    && isPointInsideViewOnScreen(toastView, screenX, screenY)) {
                return toastView;
            }
        }
        View urlTopBanner = findViewById(R.id.urlTopBanner);
        if (urlTopBanner != null && urlTopBanner.isShown()
                && isPointInsideViewOnScreen(urlTopBanner, screenX, screenY)) {
            View cisBtn = findViewById(R.id.btnBannerSelectCis);
            if (cisBtn != null && cisBtn.isShown() && isPointInsideViewOnScreen(cisBtn, screenX, screenY)) {
                return cisBtn;
            }
            View otherBtn = findViewById(R.id.btnBannerSelectOther);
            if (otherBtn != null && otherBtn.isShown() && isPointInsideViewOnScreen(otherBtn, screenX, screenY)) {
                return otherBtn;
            }
            return urlTopBanner;
        }
        return null;
    }

    private static boolean isPointInsideViewOnScreen(View view, int screenX, int screenY) {
        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        return screenX >= loc[0]
                && screenX <= loc[0] + view.getWidth()
                && screenY >= loc[1]
                && screenY <= loc[1] + view.getHeight();
    }

    private boolean shouldInterceptWebViewDpad() {
        if (isFinishing() || isDestroyed() || isUrlInputShowing || isInitialWebSplashActive()) {
            return false;
        }
        if (webViewController != null && (webViewController.isCustomViewShowing()
                || webViewController.isErrorPageVisible()
                || webViewController.isSwitchUrlDialogShowing())) {
            return false;
        }
        if (getSupportFragmentManager().getBackStackEntryCount() > 0) {
            return false;
        }
        if (webErrorLayout != null && webErrorLayout.getVisibility() == View.VISIBLE) {
            return false;
        }
        if (spinnerBackground != null && spinnerBackground.getVisibility() == View.VISIBLE) {
            return false;
        }
        if ((themeBottomSheet != null && themeBottomSheet.isShowing())
                || (customSelectBottomSheet != null && customSelectBottomSheet.isShowing())
                || (siteSelectionBottomSheet != null && siteSelectionBottomSheet.isShowing())
                || (anixartImportBottomSheet != null && anixartImportBottomSheet.isShowing())) {
            return false;
        }
        return webView != null && webView.getVisibility() == View.VISIBLE;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (tvCursorController != null) {
            if (shouldInterceptWebViewDpad()) {
                if (bannerController != null && bannerController.isVisible()
                        && bannerController.dispatchTvKeyEvent(event)) {
                    return true;
                }
                if (CustomToast.isUpdateAlertShowing()
                        && CustomToast.dispatchUpdateAlertKeyEvent(event)) {
                    return true;
                }
                if (event.getKeyCode() == KeyEvent.KEYCODE_SEARCH) {
                    if (event.getAction() == KeyEvent.ACTION_UP) {
                        tvCursorController.cancelActiveInput();
                        showSearchFragment();
                    }
                    return true;
                }
            }
            if (tvCursorController.dispatchKeyEvent(event)) {
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onPause() {
        if (tvCursorController != null) {
            tvCursorController.cancelActiveInput();
        }
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus && tvCursorController != null) {
            tvCursorController.cancelActiveInput();
        }
    }

    private void checkForUpdatesOnStartup() {
        UpdateManager.cancelCall(startupUpdateCheckCall);
        startupUpdateCheckCall = UpdateManager.checkForUpdates(this, httpClient, new UpdateManager.CheckUpdateCallback() {
            @Override
            public void onUpdateCheckResult(boolean hasUpdate, UpdateInfo updateInfo, String currentVersion) {
                if (isFinishing() || isDestroyed()) return;
                if (hasUpdate && updateInfo != null) {
                    boolean allowBeta = UpdateManager.isBetaUpdatesEnabled(MainActivity.this);
                    if (updateInfo.isBeta() && !allowBeta) {
                        return;
                    }
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed() && !isUrlInputShowing) {
                            CustomToast.showUpdateAlert(MainActivity.this, updateInfo);
                        }
                    });
                }
            }

            @Override
            public void onError(String errorMessage) {
                Log.d("MainActivity", "Startup update check error: " + errorMessage);
            }
        });
    }

    private void loadAndApplyTheme() {
        executor.execute(() -> {
            try {
                // Заодно прогреваем кэш URL сайта вне UI-потока
                databaseManager.getSiteUrl();

                int sharedPrefTheme = ThemeUtils.getSavedThemePreference(this);
                int dbThemeMode = databaseManager.loadThemeSetting();
                int finalTheme = (sharedPrefTheme >= 0 && sharedPrefTheme <= 2) ? sharedPrefTheme : dbThemeMode;

                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    ThemeUtils.applyThemeToActivity(MainActivity.this, finalTheme);
                    updateSystemBarColors();
                });
            } catch (Exception e) {
                Log.e("Theme", "Failed to load and apply theme", e);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    ThemeUtils.applyThemeToActivity(MainActivity.this, 0);
                    updateSystemBarColors();
                });
            }
        });
    }

    public void onAppThemeSelected(int themeMode) {
        ThemeUtils.applyThemeToActivity(this, themeMode);
        updateSystemBarColors();
        if (jsInjectionsHandler != null && webView != null) {
            jsInjectionsHandler.syncAppThemeToWebView(webView, themeMode);
        }
    }

    private String getFastKnownSiteUrl() {
        if (webView != null && webView.getUrl() != null && !webView.getUrl().isEmpty()
                && !"about:blank".equals(webView.getUrl())) {
            return webView.getUrl();
        }
        if (databaseManager != null) {
            String cached = databaseManager.getCachedSiteUrlOrNull();
            if (cached != null && !cached.isEmpty()) {
                return cached;
            }
        }
        return null;
    }

    private boolean isInitialWebSplashActive() {
        return !hasCompletedInitialWebSplash
                && webSplashController != null
                && !webSplashController.hasDismissed();
    }

    private void dismissInitialWebSplash(String url) {
        if (hasCompletedInitialWebSplash) {
            return;
        }
        hasCompletedInitialWebSplash = true;
        updateSystemBarColors(url != null ? url : getFastKnownSiteUrl());

        if (webSplashController != null && !webSplashController.hasDismissed()) {
            webSplashController.dismissWithAnimation(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    updateSystemBarColors();
                    flushPendingBannerAfterSplash();
                    notifyTvCursorUiStateChanged(true);
                }
            });
        } else {
            flushPendingBannerAfterSplash();
            notifyTvCursorUiStateChanged(true);
        }
    }

    private void flushPendingBannerAfterSplash() {
        if (pendingBannerUrlAfterSplash != null && bannerController != null) {
            String bannerUrl = pendingBannerUrlAfterSplash;
            pendingBannerUrlAfterSplash = null;
            bannerController.showUrlTopBannerAnimated(bannerUrl);
        }
    }

    public void updateSystemBarColors() {
        updateSystemBarColors(getFastKnownSiteUrl());
    }

    public void updateSystemBarColors(String url) {
        if (isFinishing() || isDestroyed()) return;

        boolean isDarkTheme = ThemeUtils.isDarkTheme(this);
        boolean splashActive = isInitialWebSplashActive();
        int headerColor = ThemeUtils.getSiteHeaderColor(this, url);
        int canvasColor = DesignTokens.color(this, R.color.ds_bg_canvas);
        int statusBarColor = splashActive ? canvasColor : headerColor;
        int navBarColor = canvasColor;

        try {
            getWindow().setStatusBarColor(statusBarColor);
            getWindow().setNavigationBarColor(navBarColor);
        } catch (Exception e) {
            Log.w("MainActivity", "Failed to set system bar color", e);
        }

        if (swipeRefreshLayout != null) {
            swipeRefreshLayout.setBackgroundColor(headerColor);
        }
        if (webView != null) {
            try {
                webView.setBackgroundColor(headerColor);
            } catch (Exception ignored) {}
        }

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            android.view.WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                int appearance = isDarkTheme ? 0 : mask;
                controller.setSystemBarsAppearance(appearance, mask);
            }
        } else {
            View decorView = getWindow().getDecorView();
            int flags = decorView.getSystemUiVisibility();
            if (isDarkTheme) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            }
            decorView.setSystemUiVisibility(flags);
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("isUrlInputShowing", isUrlInputShowing);
        outState.putBoolean("hasShownInitialBanner", hasShownInitialBanner);
        outState.putBoolean("hasCompletedInitialWebSplash", hasCompletedInitialWebSplash);
        if (pendingBannerUrlAfterSplash != null) {
            outState.putString("pendingBannerUrlAfterSplash", pendingBannerUrlAfterSplash);
        }
        if (webViewController != null) {
            webViewController.saveState(outState);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (webViewController != null) {
            webViewController.onStart();
        }
    }

    @Override
    protected void onStop() {
        if (webViewController != null) {
            webViewController.onStop();
        }
        super.onStop();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.hasExtra("EXTRA_OPEN_URL")) {
            String openUrl = intent.getStringExtra("EXTRA_OPEN_URL");
            intent.removeExtra("EXTRA_OPEN_URL");
            if (openUrl != null && !openUrl.trim().isEmpty()) {
                if (getSupportFragmentManager().getBackStackEntryCount() > 0) {
                    getSupportFragmentManager().popBackStackImmediate(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE);
                }
                hasInitialUrlLoaded = true;
                loadUrl(openUrl.trim(), false);
            }
        }
    }

    private void checkAndLoadUrl(Bundle savedInstanceState) {
        if (databaseManager == null) return;

        if (getIntent() != null && getIntent().hasExtra("EXTRA_OPEN_URL")) {
            String openUrl = getIntent().getStringExtra("EXTRA_OPEN_URL");
            getIntent().removeExtra("EXTRA_OPEN_URL");
            if (openUrl != null && !openUrl.trim().isEmpty()) {
                if (getSupportFragmentManager().getBackStackEntryCount() > 0) {
                    getSupportFragmentManager().popBackStackImmediate(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE);
                }
                hasInitialUrlLoaded = true;
                loadUrl(openUrl.trim(), false);
                checkApiForToast();
                return;
            }
        }

        // Восстанавливаем историю и открытую страницу при пересоздании Activity (смена темы / поворот)
        if (savedInstanceState != null && webViewController != null && webViewController.restoreState(savedInstanceState)) {
            hasInitialUrlLoaded = true;
            hasCompletedInitialWebSplash = true;
            if (webSplashController != null) {
                webSplashController.dismissImmediately();
            }
            updateSystemBarColors(webView != null ? webView.getUrl() : null);
            checkApiForToast();
            return;
        }

        // Быстрый путь: если URL уже прогрет в памяти DatabaseManager — начинаем загрузку сразу без ожидания LiveData
        String cachedSiteUrl = databaseManager != null ? databaseManager.getCachedSiteUrlOrNull() : null;
        if (cachedSiteUrl != null && !cachedSiteUrl.isEmpty()) {
            hasInitialUrlLoaded = true;
            loadUrl(cachedSiteUrl, !hasShownInitialBanner);
            hasShownInitialBanner = true;
            checkApiForToast();
            return;
        }

        executor.execute(() -> {
            String siteUrl = databaseManager.getSiteUrl();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || hasInitialUrlLoaded) {
                    return;
                }
                if (siteUrl != null && !siteUrl.isEmpty()) {
                    hasInitialUrlLoaded = true;
                    loadUrl(siteUrl, !hasShownInitialBanner);
                    hasShownInitialBanner = true;
                } else {
                    Log.d("MainActivity", "No site URL found, opening UrlInputActivity");
                    showUrlInputActivity();
                }
            });
        });

        checkApiForToast();
    }

    private void loadUrl(String url, boolean showTopBanner) {
        if (url == null || url.trim().isEmpty()) {
            showUrlInputActivity();
            return;
        }

        String targetUrl = url.trim();
        if (!targetUrl.startsWith("http://") && !targetUrl.startsWith("https://")) {
            targetUrl = "https://" + targetUrl;
        }

        Log.d("MainActivity", "Loading URL: " + targetUrl);
        if (isInitialWebSplashActive() && webSplashController != null) {
            webSplashController.restartTimers();
        }
        updateSystemBarColors(targetUrl);
        webViewController.loadUrlInWebView(targetUrl);
        if (showTopBanner && bannerController != null) {
            hasShownInitialBanner = true;
            if (isInitialWebSplashActive()) {
                pendingBannerUrlAfterSplash = targetUrl;
            } else {
                bannerController.showUrlTopBannerAnimated(targetUrl);
            }
        }
    }

    public void openUrlSelectionScreen() {
        showUrlInputActivity();
    }

    private void showUrlInputActivity() {
        if (isUrlInputShowing) {
            return;
        }
        isUrlInputShowing = true;
        if (isInitialWebSplashActive() && webSplashController != null) {
            webSplashController.pauseTimers();
        }
        Intent intent = new Intent(this, UrlInputActivity.class);
        String currentUrl = getFastKnownSiteUrl();
        if (currentUrl != null && !currentUrl.isEmpty()) {
            intent.putExtra("current_url", currentUrl);
        }
        startActivityForResult(intent, REQUEST_URL_INPUT);
    }

    private void checkApiForToast() {
        if (apiService != null) {
            apiService.checkApiForToast(new ApiService.ToastCheckCallback() {
                @Override
                public void onToastReceived(String message, String newUrl) {
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed() && message != null && !message.trim().isEmpty()) {
                            CustomToast.showInfo(MainActivity.this, message.trim());
                        }
                    });
                }

                @Override
                public void onError(String error) {
                    Log.d("MainActivity", "No toast or error fetching toast: " + error);
                }
            });
        }
    }

    public void disallowInterceptTouch() {
        if (swipeRefreshLayout instanceof com.example.animelib.ui.views.WebViewSwipeRefreshLayout) {
            ((com.example.animelib.ui.views.WebViewSwipeRefreshLayout) swipeRefreshLayout)
                    .disallowInterceptForCurrentGesture();
        } else if (swipeRefreshLayout != null) {
            swipeRefreshLayout.requestDisallowInterceptTouchEvent(true);
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupRefreshLayout() {
        if (swipeRefreshLayout != null) {
            if (TvDeviceUtils.isTv(this)) {
                swipeRefreshLayout.setEnabled(false);
                return;
            }
            swipeRefreshLayout.setOnRefreshListener(() -> webViewController.reloadWebView());
            swipeRefreshLayout.setOnChildScrollUpCallback((parent, child) ->
                    webView != null && (webView.getScrollY() > 0 || webView.canScrollVertically(-1)));
            swipeRefreshLayout.setOverScrollMode(View.OVER_SCROLL_NEVER);
        }
    }

    private void setupBackPressHandler() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (webViewController != null && webViewController.isCustomViewShowing()) {
                    webViewController.hideCustomView();
                } else if ((webViewController != null && webViewController.isErrorPageVisible())
                        || (webErrorLayout != null && webErrorLayout.getVisibility() == View.VISIBLE)) {
                    performDefaultWebViewBack(this);
                } else if (webView != null && jsInjectionsHandler != null) {
                    if (isHandlingHeaderBack) {
                        return;
                    }
                    isHandlingHeaderBack = true;
                    jsInjectionsHandler.tryClickHeaderBackButton(webView, handled -> {
                        isHandlingHeaderBack = false;
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        if (!handled) {
                            performDefaultWebViewBack(this);
                        }
                    });
                } else {
                    performDefaultWebViewBack(this);
                }
            }
        });
    }

    private void performDefaultWebViewBack(OnBackPressedCallback callback) {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            long currentTime = System.currentTimeMillis();
            if (currentTime - lastBackPressTime < BACK_PRESS_INTERVAL) {
                callback.setEnabled(false);
                getOnBackPressedDispatcher().onBackPressed();
            } else {
                lastBackPressTime = currentTime;
                CustomToast.showInfo(MainActivity.this, "Нажмите еще раз для выхода");
            }
        }
    }

    public void showThemeDialog() {
        if (isFinishing() || isDestroyed()) return;
        if (themeBottomSheet != null) {
            try {
                if (themeBottomSheet.isShowing()) {
                    themeBottomSheet.dismiss();
                }
            } catch (Exception ignored) {}
            themeBottomSheet = null;
        }
        int currentTheme = ThemeUtils.getSavedThemePreference(this);
        themeBottomSheet = new ThemeSelectionBottomSheet(this, currentTheme, themeMode -> {
            if (apiService != null) {
                apiService.saveThemeSetting(themeMode);
            }
            ThemeUtils.saveThemePreference(this, themeMode);
            onAppThemeSelected(themeMode);
        });
        themeBottomSheet.setOnDismissListener(dialog -> notifyTvCursorUiStateChanged(true));
        themeBottomSheet.show();
        notifyTvCursorUiStateChanged(false);
    }

    public void showSearchFragment() {
        if (isFinishing() || isDestroyed() || getSupportFragmentManager().isStateSaved()) {
            return;
        }
        if (getSupportFragmentManager().findFragmentByTag(SEARCH_FRAGMENT_TAG) != null) {
            return;
        }

        String currentSiteKey = com.example.animelib.util.SiteUtils.getSiteKey(getFastKnownSiteUrl());
        SearchFragment searchFragment = SearchFragment.newInstance(currentSiteKey);

        getSupportFragmentManager().beginTransaction()
                .setCustomAnimations(
                        R.anim.fragment_scale_fade_in,
                        R.anim.fragment_scale_fade_out,
                        R.anim.fragment_scale_fade_in,
                        R.anim.fragment_scale_fade_out
                )
                .add(R.id.fragment_container, searchFragment, SEARCH_FRAGMENT_TAG)
                .addToBackStack(SEARCH_FRAGMENT_TAG)
                .commit();

        Log.d("MainActivity", "Search fragment shown with scale-fade animation, site=" + currentSiteKey);
    }

    public void loadUrlInWebView(String url) {
        if (webViewController != null && url != null) {
            String fullUrl = url.startsWith("/") ? resolveBaseUrl() + url : url;
            webViewController.loadUrlInWebView(fullUrl);
        }
    }

    private String resolveBaseUrl() {
        String currentUrl = webView != null ? webView.getUrl() : null;
        if (currentUrl != null && (currentUrl.startsWith("http://") || currentUrl.startsWith("https://"))) {
            try {
                java.net.URL parsed = new java.net.URL(currentUrl);
                return parsed.getProtocol() + "://" + parsed.getHost();
            } catch (Exception e) {
                Log.w("MainActivity", "Failed to parse WebView URL: " + currentUrl, e);
            }
        }
        String cached = databaseManager != null ? databaseManager.getCachedSiteUrlOrNull() : null;
        if (cached != null && !cached.isEmpty()) {
            return cached;
        }
        return "https://" + getString(R.string.site_url);
    }

    public void getAuthFromLocalStorage() {
        getAuthFromLocalStorage(null);
    }

    public void getAuthFromLocalStorage(Runnable callback) {
        if (authController != null) {
            authController.getAuthFromLocalStorage(webView, callback);
        } else if (callback != null) {
            callback.run();
        }
    }

    @OptIn(markerClass = UnstableApi.class)
    public void getAuthAndStartVideoPlayer(String animeUrl) {
        if (authController != null) {
            authController.getAuthAndStartVideoPlayer(webView, animeUrl);
        }
    }

    public void clearAuthToken() {
        if (authController != null) {
            authController.clearAuthToken();
        }
    }

    public void saveOAuthTokenFromJson(String jsonString) {
        if (authController != null) {
            authController.saveOAuthTokenFromJson(jsonString);
        }
    }

    public void saveAuthMeDataFromJson(String jsonString) {
        if (authController != null) {
            authController.saveAuthMeDataFromJson(jsonString);
        }
    }

    public void showCustomSelectDialog(String dialogDataJson) {
        if (isFinishing() || isDestroyed()) return;
        try {
            Gson gsonInstance = gson != null ? gson : ApiClientCore.getSharedGson();
            SelectDialogData dialogData = gsonInstance.fromJson(dialogDataJson, SelectDialogData.class);

            if (dialogData == null || dialogData.options == null || dialogData.values == null) {
                Log.e("MainActivity", "Invalid dialog data received");
                return;
            }

            if (customSelectBottomSheet != null) {
                try {
                    if (customSelectBottomSheet.isShowing()) {
                        customSelectBottomSheet.dismiss();
                    }
                } catch (Exception ignored) {}
                customSelectBottomSheet = null;
            }

            customSelectBottomSheet =
                new com.example.animelib.ui.sheets.CustomSelectBottomSheet(
                    this,
                    dialogData.options,
                    dialogData.values,
                    dialogData.currentValue,
                    (value, text) -> updateSelectButton(dialogData.selectId, value, text)
                );
            customSelectBottomSheet.setOnDismissListener(dialog -> notifyTvCursorUiStateChanged(true));
            customSelectBottomSheet.show();
            notifyTvCursorUiStateChanged(false);

            Log.d("MainActivity", "Custom select bottom sheet shown for: " + dialogData.selectId);

        } catch (Exception e) {
            Log.e("MainActivity", "Error showing custom select dialog", e);
        }
    }

    private static String escapeJsSingleQuoted(String raw) {
        if (raw == null) return "";
        return raw
                .replace("\\", "\\\\")
                .replace("'", "\\'")
                .replace("\r", "\\r")
                .replace("\n", "\\n");
    }

    public void updateSelectButton(String selectId, String selectedValue, String selectedText) {
        if (webView != null) {
            String jsCode = String.format(
                "if (window.customSelectHandler) { " +
                "  window.customSelectHandler.updateButtonAfterSelection('%s', '%s', '%s'); " +
                "}",
                escapeJsSingleQuoted(selectId),
                escapeJsSingleQuoted(selectedValue),
                escapeJsSingleQuoted(selectedText)
            );

            webView.evaluateJavascript(jsCode, result -> {
                Log.d("MainActivity", "Select button updated: " + selectId + " = " + selectedText);
            });
        }
    }

    private static class SelectDialogData {
        public String title;
        public java.util.List<String> options;
        public java.util.List<String> values;
        public String currentValue;
        public String selectId;
    }

    public void showDomainChangeSpinner() {
        if (webViewController != null) {
            webViewController.showDomainChangeSpinner();
        }
    }

    public void hideDomainChangeSpinner() {
        if (webViewController != null) {
            webViewController.hideDomainChangeSpinner();
        }
    }

    public void showSiteSelectionBottomSheet() {
        if (isFinishing() || isDestroyed()) return;
        try {
            String currentUrl = getFastKnownSiteUrl();
            boolean isOtherRegion = com.example.animelib.util.SiteUtils.isOtherRegion(currentUrl, this);

            String animeUrl = com.example.animelib.util.SiteUtils.getUrlForSiteAndRegion("animelib", isOtherRegion);
            String mangaUrl = com.example.animelib.util.SiteUtils.getUrlForSiteAndRegion("mangalib", isOtherRegion);
            String ranobeUrl = com.example.animelib.util.SiteUtils.getUrlForSiteAndRegion("ranobelib", isOtherRegion);

            String currentKey = com.example.animelib.util.SiteUtils.getSiteKey(currentUrl);

            java.util.List<com.example.animelib.models.SiteOption> allSites = new java.util.ArrayList<>();
            allSites.add(new com.example.animelib.models.SiteOption("animelib", "AnimeLib", animeUrl, R.drawable.ic_site_animelib));
            allSites.add(new com.example.animelib.models.SiteOption("mangalib", "MangaLib", mangaUrl, R.drawable.ic_site_mangalib));
            allSites.add(new com.example.animelib.models.SiteOption("ranobelib", "RanobeLib", ranobeUrl, R.drawable.ic_site_ranobelib));

            java.util.List<com.example.animelib.models.SiteOption> filteredSites = new java.util.ArrayList<>();
            for (com.example.animelib.models.SiteOption option : allSites) {
                if (!option.getKey().equalsIgnoreCase(currentKey)) {
                    filteredSites.add(option);
                }
            }

            if (siteSelectionBottomSheet != null) {
                try {
                    if (siteSelectionBottomSheet.isShowing()) {
                        siteSelectionBottomSheet.dismiss();
                    }
                } catch (Exception ignored) {}
                siteSelectionBottomSheet = null;
            }

            siteSelectionBottomSheet =
                new com.example.animelib.ui.sheets.SiteSelectionBottomSheet(
                    this,
                    filteredSites,
                    isOtherRegion,
                    site -> {
                        hasInitialUrlLoaded = true;
                        boolean isSelectedOther = com.example.animelib.util.SiteUtils.isOtherRegion(site.getUrl(), this);
                        com.example.animelib.util.SiteUtils.setSavedRegionOther(this, isSelectedOther);
                        databaseManager.saveSiteUrl(site.getUrl());
                        showSiteSplashOverlay(site.getUrl());
                        loadUrl(site.getUrl(), true);
                    },
                    (selectedIsOther, targetUrl) -> {
                        hasInitialUrlLoaded = true;
                        com.example.animelib.util.SiteUtils.setSavedRegionOther(this, selectedIsOther);
                        databaseManager.saveSiteUrl(targetUrl);
                        String currentHost = com.example.animelib.util.SiteUtils.getDomainHost(getFastKnownSiteUrl());
                        String targetHost = com.example.animelib.util.SiteUtils.getDomainHost(targetUrl);
                        if (!"animelib".equalsIgnoreCase(currentKey) || !targetHost.equalsIgnoreCase(currentHost)) {
                            showSiteSplashOverlay(targetUrl);
                            loadUrl(targetUrl, false);
                        }
                    }
                );
            siteSelectionBottomSheet.setOnDismissListener(dialog -> {
                if (webView != null) {
                    webView.post(() -> webView.evaluateJavascript("if (window.animelibKillSitesPopup) window.animelibKillSitesPopup();", null));
                }
                notifyTvCursorUiStateChanged(true);
            });
            siteSelectionBottomSheet.show();
            notifyTvCursorUiStateChanged(false);
            if (webView != null) {
                webView.post(() -> webView.evaluateJavascript("if (window.animelibKillSitesPopup) window.animelibKillSitesPopup();", null));
            }

            Log.d("MainActivity", "Site selection bottom sheet shown, currentKey=" + currentKey + ", isOtherRegion=" + isOtherRegion);
        } catch (Exception e) {
            Log.e("MainActivity", "Error showing site selection bottom sheet", e);
        }
    }

    public void showSiteSplashOverlay(String url) {
        if (isFinishing() || isDestroyed()) return;
        runOnUiThread(() -> {
            hasCompletedInitialWebSplash = false;
            if (webViewController != null) {
                webViewController.resetPageLoadedState();
            }
            int logoRes = com.example.animelib.util.SiteUtils.getSiteLogoRes(url);
            if (webSplashController != null) {
                webSplashController.showForSiteSwitch(logoRes);
            }
            updateSystemBarColors(url);
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == REQUEST_URL_INPUT) {
            isUrlInputShowing = false;
            if (resultCode == RESULT_OK && data != null) {
                String siteUrl = data.getStringExtra("site_url");
                if (siteUrl != null && !siteUrl.isEmpty()) {
                    hasInitialUrlLoaded = true;
                    databaseManager.saveSiteUrl(siteUrl);
                    loadUrl(siteUrl, true);
                    Log.d("MainActivity", "URL received from UrlInputActivity: " + siteUrl);
                }
            } else {
                if (getFastKnownSiteUrl() == null) {
                    CustomToast.showWarning(this, "Для работы приложения необходимо указать URL сайта");
                    showUrlInputActivity();
                }
            }
        }
    }

    @Override
    protected void onDestroy() {
        if (themeBottomSheet != null) {
            try {
                if (themeBottomSheet.isShowing()) {
                    themeBottomSheet.dismiss();
                }
            } catch (Exception ignored) {}
            themeBottomSheet = null;
        }
        if (customSelectBottomSheet != null) {
            try {
                if (customSelectBottomSheet.isShowing()) {
                    customSelectBottomSheet.dismiss();
                }
            } catch (Exception ignored) {}
            customSelectBottomSheet = null;
        }
        if (siteSelectionBottomSheet != null) {
            try {
                if (siteSelectionBottomSheet.isShowing()) {
                    siteSelectionBottomSheet.dismiss();
                }
            } catch (Exception ignored) {}
            siteSelectionBottomSheet = null;
        }
        if (anixartImportBottomSheet != null) {
            try {
                if (anixartImportBottomSheet.isShowing()) {
                    anixartImportBottomSheet.dismiss();
                }
            } catch (Exception ignored) {}
            anixartImportBottomSheet = null;
        }
        if (tvCursorController != null) {
            CustomToast.setUpdateAlertVisibilityListener(null);
            tvCursorController.destroy();
            tvCursorController = null;
        }
        if (webSplashController != null) {
            webSplashController.dismissImmediately();
        }
        if (bannerController != null) {
            bannerController.destroy();
        }
        if (webViewController != null) {
            webViewController.destroy();
        }
        if (authController != null) {
            authController.shutdown();
        }
        UpdateManager.cancelCall(startupUpdateCheckCall);
        startupUpdateCheckCall = null;
        if (apiService != null) {
            apiService.shutdown();
        }
        if (executor != null) {
            executor.shutdownNow();
        }

        super.onDestroy();
    }
}
