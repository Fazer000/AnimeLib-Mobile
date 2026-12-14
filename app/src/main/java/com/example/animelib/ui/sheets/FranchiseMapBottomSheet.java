package com.example.animelib.ui.sheets;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.ColorRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.animelib.R;
import com.example.animelib.api.ApiService;
import com.example.animelib.api.ShikimoriApi;
import com.example.animelib.models.FranchiseResponse;
import com.example.animelib.models.SearchResponse;
import com.example.animelib.ui.views.FranchiseGraphLayoutEngine;
import com.example.animelib.ui.views.FranchiseMapGraphView;
import com.example.animelib.util.DesignTokens;
import com.example.animelib.util.TvDeviceUtils;
import com.example.animelib.util.TvFocusHelper;
import com.google.android.material.bottomsheet.BottomSheetBehavior;

/**
 * Интерактивная хронологическая карта франшизы аниме в стиле Material 3.
 */
public class FranchiseMapBottomSheet extends FlexibleBottomSheetDialog {

    private static final String TAG = "FranchiseMapBS";

    private FranchiseResponse franchiseResponse;
    private final long shikimoriId;
    private final ApiService apiService;

    private TextView tvMapCountBadge;
    private View btnOpenChronologyList;
    private ImageButton btnCloseMap;
    private FranchiseMapGraphView franchiseGraphView;
    private View mapGraphContainer;
    private View mapLoadingOverlay;
    private TextView tvMapLoadingText;
    private View mapErrorContainer;
    private TextView tvMapErrorMessage;
    private TextView tvMapErrorSubtitle;
    private View btnRetryMapLoad;
    private View zoomControlsCard;
    private ImageButton btnZoomIn;
    private ImageButton btnZoomOut;
    private ImageButton btnFitMap;
    private ImageButton btnCenterCurrent;
    private TextView tvZoomPercentage;

    private TextView chipLegendSequel;
    private TextView chipLegendSide;
    private TextView chipLegendAlternative;
    private TextView chipLegendSummary;

    public FranchiseMapBottomSheet(@NonNull Context context, FranchiseResponse response) {
        this(context, response, -1);
    }

    public FranchiseMapBottomSheet(@NonNull Context context, FranchiseResponse response, long shikimoriId) {
        super(context);
        this.franchiseResponse = response;
        this.shikimoriId = shikimoriId;
        this.apiService = new ApiService(context);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.bs_franchise_map);

        initViews();
        setupBottomSheetHeightAndTouch();

        if (franchiseResponse != null && franchiseResponse.getNodes() != null && !franchiseResponse.getNodes().isEmpty()) {
            bindFranchiseData(franchiseResponse);
        } else if (shikimoriId > 0) {
            loadMapData();
        } else {
            showMissingLibIdError();
        }
    }

    private void initViews() {
        tvMapCountBadge = findViewById(R.id.tvMapCountBadge);
        btnOpenChronologyList = findViewById(R.id.btnOpenChronologyList);
        btnCloseMap = findViewById(R.id.btnCloseMap);
        franchiseGraphView = findViewById(R.id.franchiseGraphView);
        mapGraphContainer = findViewById(R.id.mapGraphContainer);
        mapLoadingOverlay = findViewById(R.id.mapLoadingOverlay);
        tvMapLoadingText = findViewById(R.id.tvMapLoadingText);
        mapErrorContainer = findViewById(R.id.mapErrorContainer);
        tvMapErrorMessage = findViewById(R.id.tvMapErrorMessage);
        tvMapErrorSubtitle = findViewById(R.id.tvMapErrorSubtitle);
        btnRetryMapLoad = findViewById(R.id.btnRetryMapLoad);
        zoomControlsCard = findViewById(R.id.zoomControlsCard);

        btnZoomIn = findViewById(R.id.btnZoomIn);
        btnZoomOut = findViewById(R.id.btnZoomOut);
        btnFitMap = findViewById(R.id.btnFitMap);
        btnCenterCurrent = findViewById(R.id.btnCenterCurrent);
        tvZoomPercentage = findViewById(R.id.tvZoomPercentage);

        chipLegendSequel = findViewById(R.id.chipLegendSequel);
        chipLegendSide = findViewById(R.id.chipLegendSide);
        chipLegendAlternative = findViewById(R.id.chipLegendAlternative);
        chipLegendSummary = findViewById(R.id.chipLegendSummary);

        if (btnRetryMapLoad != null) {
            btnRetryMapLoad.setOnClickListener(v -> loadMapData());
        }

        if (btnCloseMap != null) {
            btnCloseMap.setOnClickListener(v -> dismiss());
        }

        if (btnOpenChronologyList != null) {
            if (TvDeviceUtils.isTv(getContext())) {
                TvFocusHelper.applyRectFocus(btnOpenChronologyList);
                btnOpenChronologyList.setOnClickListener(v -> {
                    if (franchiseResponse == null) return;
                    dismiss();
                    FranchiseChronologyBottomSheet listSheet =
                            new FranchiseChronologyBottomSheet(getContext(), franchiseResponse);
                    listSheet.setOnBackPressedAction(this::show);
                    listSheet.show();
                });
            } else {
                btnOpenChronologyList.setVisibility(View.GONE);
            }
        }

        if (TvDeviceUtils.isTv(getContext())) {
            TvFocusHelper.applyRectFocus(tvZoomPercentage);
        }

        setupLegendFilterChips();
    }

    private void setupLegendFilterChips() {
        bindLegendChip(chipLegendSequel, FranchiseGraphLayoutEngine.CATEGORY_SEQUEL);
        bindLegendChip(chipLegendSide, FranchiseGraphLayoutEngine.CATEGORY_SIDE);
        bindLegendChip(chipLegendAlternative, FranchiseGraphLayoutEngine.CATEGORY_ALTERNATIVE);
        bindLegendChip(chipLegendSummary, FranchiseGraphLayoutEngine.CATEGORY_SUMMARY);
        refreshLegendChipStyles(null);
    }

    private void bindLegendChip(@Nullable TextView chip, @NonNull String category) {
        if (chip == null) return;
        chip.setOnClickListener(v -> {
            if (franchiseGraphView == null) return;
            franchiseGraphView.setRelationFilter(category);
            refreshLegendChipStyles(franchiseGraphView.getActiveRelationFilter());
        });
    }

    private void refreshLegendChipStyles(@Nullable String activeCategory) {
        styleLegendChip(chipLegendSequel, FranchiseGraphLayoutEngine.CATEGORY_SEQUEL, activeCategory, R.color.ds_graph_sequel);
        styleLegendChip(chipLegendSide, FranchiseGraphLayoutEngine.CATEGORY_SIDE, activeCategory, R.color.ds_graph_side);
        styleLegendChip(chipLegendAlternative, FranchiseGraphLayoutEngine.CATEGORY_ALTERNATIVE, activeCategory, R.color.ds_graph_alternative);
        styleLegendChip(chipLegendSummary, FranchiseGraphLayoutEngine.CATEGORY_SUMMARY, activeCategory, R.color.ds_graph_summary);
    }

    private void styleLegendChip(@Nullable TextView chip,
                                 @NonNull String category,
                                 @Nullable String activeCategory,
                                 @ColorRes int colorRes) {
        if (chip == null) return;
        Context ctx = getContext();
        int catColor = DesignTokens.color(ctx, colorRes);
        int hairlineStrokePx = DesignTokens.dimenPx(ctx, R.dimen.ds_stroke_hairline);
        boolean isSelected = category.equals(activeCategory);
        boolean isDimmed = activeCategory != null && !isSelected;

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(DesignTokens.dimen(ctx, R.dimen.ds_radius_pill));

        if (isSelected) {
            bg.setColor(DesignTokens.withAlpha(catColor, 0.18f));
            bg.setStroke(hairlineStrokePx, catColor);
        } else {
            bg.setColor(DesignTokens.color(ctx, R.color.ds_bg_surface_elevated));
            bg.setStroke(hairlineStrokePx, DesignTokens.color(ctx, R.color.ds_border_default));
        }

        chip.setBackground(bg);
        chip.setAlpha(isDimmed ? 0.50f : 1.0f);
    }

    private void showLoadingOverlay(boolean animate, String message) {
        if (mapLoadingOverlay == null) return;

        if (tvMapLoadingText != null) {
            if (message != null && !message.trim().isEmpty()) {
                tvMapLoadingText.setText(message);
                tvMapLoadingText.setVisibility(View.VISIBLE);
            } else {
                tvMapLoadingText.setVisibility(View.GONE);
            }
        }

        mapLoadingOverlay.animate().cancel();
        if (animate) {
            mapLoadingOverlay.setAlpha(0f);
            mapLoadingOverlay.setVisibility(View.VISIBLE);
            mapLoadingOverlay.animate()
                    .alpha(1.0f)
                    .setDuration(240)
                    .setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator())
                    .start();
        } else {
            mapLoadingOverlay.setAlpha(1.0f);
            mapLoadingOverlay.setVisibility(View.VISIBLE);
        }
    }

    private void hideLoadingOverlay(boolean animate) {
        if (mapLoadingOverlay == null) return;

        mapLoadingOverlay.animate().cancel();
        if (animate && mapLoadingOverlay.getVisibility() == View.VISIBLE) {
            mapLoadingOverlay.animate()
                    .alpha(0f)
                    .setDuration(180)
                    .setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator())
                    .withEndAction(() -> {
                        if (mapLoadingOverlay != null) {
                            mapLoadingOverlay.setVisibility(View.GONE);
                            mapLoadingOverlay.setAlpha(1.0f);
                        }
                    })
                    .start();
        } else {
            mapLoadingOverlay.setVisibility(View.GONE);
            mapLoadingOverlay.setAlpha(1.0f);
        }
    }

    private void loadMapData() {
        if (shikimoriId <= 0) {
            showMissingLibIdError();
            return;
        }

        showLoadingOverlay(false, null);
        if (mapErrorContainer != null) mapErrorContainer.setVisibility(View.GONE);
        if (franchiseGraphView != null) franchiseGraphView.setVisibility(View.GONE);
        if (zoomControlsCard != null) zoomControlsCard.setVisibility(View.GONE);

        apiService.getFranchise(shikimoriId, new ApiService.FranchiseCallback() {
            @Override
            public void onFranchiseReceived(FranchiseResponse response) {
                Activity act = getActivityFromContext(getContext());
                if (act == null || act.isFinishing()) return;

                act.runOnUiThread(() -> {
                    if (!isShowing()) return;
                    franchiseResponse = response;
                    hideLoadingOverlay(true);
                    if (mapErrorContainer != null) mapErrorContainer.setVisibility(View.GONE);
                    if (franchiseGraphView != null) franchiseGraphView.setVisibility(View.VISIBLE);
                    if (zoomControlsCard != null) zoomControlsCard.setVisibility(View.VISIBLE);
                    bindFranchiseData(response);
                });
            }

            @Override
            public void onError(String error) {
                Activity act = getActivityFromContext(getContext());
                if (act == null || act.isFinishing()) return;

                act.runOnUiThread(() -> {
                    if (!isShowing()) return;
                    hideLoadingOverlay(false);
                    if (ShikimoriApi.ERROR_NOT_FOUND.equals(error)) {
                        showError(
                                "Тайтл не найден в API Shikimori",
                                "Аниме с ID " + shikimoriId + " отсутствует в базе Shikimori",
                                true
                        );
                    } else if (ShikimoriApi.ERROR_EMPTY_FRANCHISE.equals(error)) {
                        showError(
                                "Тайтл не найден в API Shikimori",
                                "Для этого тайтла не указана хронология франшизы на Shikimori",
                                true
                        );
                    } else {
                        String subtitle = (error != null && !error.trim().isEmpty())
                                ? error.trim()
                                : "Проверьте соединение с интернетом";
                        showError(
                                "Не удалось загрузить карту франшизы",
                                subtitle,
                                true
                        );
                    }
                });
            }
        });
    }

    private void showMissingLibIdError() {
        showError(
                "Не указан ID в API AnimeLib",
                "Для этого тайтла отсутствует привязка к Shikimori в API AnimeLib",
                false
        );
    }

    private void showError(String message) {
        showError(message, "Проверьте соединение с интернетом", true);
    }

    private void showError(String message, @Nullable String subtitle, boolean showRetry) {
        hideLoadingOverlay(false);
        if (franchiseGraphView != null) franchiseGraphView.setVisibility(View.GONE);
        if (zoomControlsCard != null) zoomControlsCard.setVisibility(View.GONE);
        if (mapErrorContainer != null) {
            if (tvMapErrorMessage != null && message != null) {
                tvMapErrorMessage.setText(message);
            }
            if (tvMapErrorSubtitle != null) {
                if (subtitle != null && !subtitle.trim().isEmpty()) {
                    tvMapErrorSubtitle.setText(subtitle);
                    tvMapErrorSubtitle.setVisibility(View.VISIBLE);
                } else {
                    tvMapErrorSubtitle.setVisibility(View.GONE);
                }
            }
            if (btnRetryMapLoad != null) {
                btnRetryMapLoad.setVisibility(showRetry ? View.VISIBLE : View.GONE);
            }
            mapErrorContainer.setVisibility(View.VISIBLE);
            if (TvDeviceUtils.isTv(getContext())) {
                mapErrorContainer.post(() -> TvFocusHelper.requestInitialFocus(
                        findViewById(R.id.bsMapRoot), R.id.btnRetryMapLoad, R.id.btnCloseMap));
            }
        }
        if (btnOpenChronologyList != null) {
            btnOpenChronologyList.setVisibility(View.GONE);
        }
    }

    private void bindFranchiseData(FranchiseResponse response) {
        if (response == null || response.getNodes() == null || response.getNodes().isEmpty()) {
            showError(
                    "Нет данных для отображения карты",
                    "API Shikimori не вернул список частей франшизы",
                    shikimoriId > 0
            );
            return;
        }

        if (tvMapCountBadge != null) {
            tvMapCountBadge.setText(formatPartsCount(response.getNodes().size()));
        }

        refreshLegendChipStyles(null);

        if (franchiseGraphView != null) {
            franchiseGraphView.setVisibility(View.VISIBLE);
            franchiseGraphView.setFranchiseData(response, (node, relation) -> watchSelectedNode(node));
            franchiseGraphView.setOnFilterStateListener(() -> refreshLegendChipStyles(null));

            if (btnZoomIn != null) {
                btnZoomIn.setOnClickListener(v -> franchiseGraphView.zoomIn());
            }
            if (btnZoomOut != null) {
                btnZoomOut.setOnClickListener(v -> franchiseGraphView.zoomOut());
            }
            if (btnFitMap != null) {
                btnFitMap.setOnClickListener(v -> franchiseGraphView.fitAll(true));
            }
            if (btnCenterCurrent != null) {
                btnCenterCurrent.setOnClickListener(v -> franchiseGraphView.centerOnCurrent(true));
            }
            if (tvZoomPercentage != null) {
                tvZoomPercentage.setText(Math.round(franchiseGraphView.getScaleFactor() * 100) + "%");
                franchiseGraphView.setOnZoomChangeListener(scale ->
                        tvZoomPercentage.setText(Math.round(scale * 100) + "%")
                );
                tvZoomPercentage.setOnClickListener(v -> franchiseGraphView.fitAll(true));
            }
        }

        if (zoomControlsCard != null) {
            zoomControlsCard.setVisibility(View.VISIBLE);
        }

        if (btnOpenChronologyList != null) {
            btnOpenChronologyList.setVisibility(TvDeviceUtils.isTv(getContext()) ? View.VISIBLE : View.GONE);
        }

        if (TvDeviceUtils.isTv(getContext()) && franchiseGraphView != null) {
            franchiseGraphView.post(() -> {
                if (isShowing() && franchiseGraphView != null) {
                    franchiseGraphView.requestFocus();
                }
            });
        }
    }

    @NonNull
    private static String formatPartsCount(int count) {
        int mod100 = count % 100;
        int mod10 = count % 10;
        if (mod100 >= 11 && mod100 <= 14) {
            return count + " частей";
        }
        if (mod10 == 1) {
            return count + " часть";
        }
        if (mod10 >= 2 && mod10 <= 4) {
            return count + " части";
        }
        return count + " частей";
    }

    private void setupBottomSheetHeightAndTouch() {
        Context context = getContext();
        if (context == null) return;

        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        int screenHeight = dm.heightPixels;
        int minHeight = screenHeight / 2;
        int targetHeight = Math.max(minHeight, (int) (screenHeight * 0.86));

        View bsRoot = findViewById(R.id.bsMapRoot);
        if (bsRoot != null) {
            ViewGroup.LayoutParams lp = bsRoot.getLayoutParams();
            if (lp != null) {
                lp.height = targetHeight;
                bsRoot.setLayoutParams(lp);
            }
        }

        FrameLayout bottomSheet = findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (bottomSheet != null) {
            BottomSheetBehavior<FrameLayout> behavior = BottomSheetBehavior.from(bottomSheet);
            behavior.setSkipCollapsed(true);
            behavior.setPeekHeight(targetHeight);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);

            ViewGroup.LayoutParams lp = bottomSheet.getLayoutParams();
            if (lp != null) {
                lp.height = targetHeight;
                bottomSheet.setLayoutParams(lp);
            }
        }

        if (mapGraphContainer != null) {
            mapGraphContainer.setOnTouchListener((v, event) -> {
                v.getParent().requestDisallowInterceptTouchEvent(true);
                return false;
            });
        }
    }

    private void watchSelectedNode(FranchiseResponse.NodeItem node) {
        if (node == null) return;

        Log.d(TAG, "Navigating to node: " + node.getName() + " (ID: " + node.getId() + ")");

        showLoadingOverlay(true, "Открываем " + node.getName() + "…");

        long animeId = node.getId();

        apiService.fetchShikimoriAnimeDetails(animeId, new ApiService.ShikimoriAnimeDetailsCallback() {
            @Override
            public void onSuccess(String name, String russianName) {
                String searchQuery = (name != null && !name.trim().isEmpty()) ? name.trim() : node.getName();
                performAnimelibSearchAndNavigate(node, searchQuery, russianName);
            }

            @Override
            public void onError(String error) {
                performAnimelibSearchAndNavigate(node, node.getName(), null);
            }
        });
    }

    private void performAnimelibSearchAndNavigate(FranchiseResponse.NodeItem node, String searchQuery, String fallbackQuery) {
        apiService.searchAnime(searchQuery, new ApiService.SearchCallback() {
            @Override
            public void onSearchResults(SearchResponse response) {
                Activity act = getActivityFromContext(getContext());
                if (act == null || act.isFinishing()) return;

                act.runOnUiThread(() -> {
                    if (response != null && response.getData() != null && !response.getData().isEmpty()) {
                        SearchResponse.AnimeSearchItem bestMatch = response.getData().get(0);
                        String slugUrl = bestMatch.getSlugUrl();
                        if (slugUrl == null || slugUrl.trim().isEmpty()) {
                            slugUrl = bestMatch.getSlug();
                        }

                        hideLoadingOverlay(false);
                        dismiss();

                        String titleName = bestMatch.getRusName();
                        if (titleName == null || titleName.trim().isEmpty()) {
                            titleName = bestMatch.getName();
                        }
                        if (titleName == null || titleName.trim().isEmpty()) {
                            titleName = searchQuery;
                        }

                        String webUrl = com.example.animelib.adapters.HorizontalRelatedTitlesAdapter.buildWebUrl(slugUrl, bestMatch.getModel(), getContext());
                        if (webUrl == null || webUrl.isEmpty()) {
                            webUrl = "https://v5.animelib.org/ru/anime/" + slugUrl;
                        }

                        TitleWebViewBottomSheet webSheet = new TitleWebViewBottomSheet(act, titleName, webUrl);
                        webSheet.setOnBackPressedAction(FranchiseMapBottomSheet.this::show);
                        webSheet.show();
                    } else if (fallbackQuery != null && !fallbackQuery.equals(searchQuery)) {
                        performAnimelibSearchAndNavigate(node, fallbackQuery, null);
                    } else {
                        hideLoadingOverlay(false);
                        dismiss();
                        String searchUrl = "https://v5.animelib.org/ru/anime?q=" + Uri.encode(searchQuery);
                        TitleWebViewBottomSheet webSheet = new TitleWebViewBottomSheet(act, searchQuery, searchUrl);
                        webSheet.setOnBackPressedAction(FranchiseMapBottomSheet.this::show);
                        webSheet.show();
                    }
                });
            }

            @Override
            public void onError(String error) {
                Activity act = getActivityFromContext(getContext());
                if (act == null || act.isFinishing()) return;

                act.runOnUiThread(() -> {
                    if (fallbackQuery != null && !fallbackQuery.equals(searchQuery)) {
                        performAnimelibSearchAndNavigate(node, fallbackQuery, null);
                    } else {
                        hideLoadingOverlay(false);
                        dismiss();
                        String searchUrl = "https://v5.animelib.org/ru/anime?q=" + Uri.encode(searchQuery);
                        TitleWebViewBottomSheet webSheet = new TitleWebViewBottomSheet(act, searchQuery, searchUrl);
                        webSheet.setOnBackPressedAction(FranchiseMapBottomSheet.this::show);
                        webSheet.show();
                    }
                });
            }
        });
    }

    @Override
    public void show() {
        super.show();
        setupBottomSheetHeightAndTouch();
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
}
