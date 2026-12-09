package com.example.animelib.ui.sheets;

import android.content.Context;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.example.animelib.R;
import com.example.animelib.api.ApiService;
import com.example.animelib.models.ArticleResponse;
import com.example.animelib.util.TvDeviceUtils;
import com.example.animelib.util.TvFocusHelper;
import com.example.animelib.util.markdown.RichTextRenderer;
import com.google.android.material.button.MaterialButton;

public class RulesBottomSheet extends FlexibleBottomSheetDialog {

    private static final String TAG = "RulesBottomSheet";

    private ProgressBar pbRulesLoading;
    private LinearLayout layoutRulesError;
    private TextView tvRulesError;
    private MaterialButton btnRulesRetry;
    private LinearLayout rulesContentContainer;
    private TextView tvRulesTitle;
    private MaterialButton btnUnderstandRules;

    private final ApiService apiService;

    public RulesBottomSheet(@NonNull Context context) {
        super(context);
        this.apiService = new ApiService(context);
    }

    public RulesBottomSheet(@NonNull Context context, ApiService apiService) {
        super(context);
        this.apiService = apiService != null ? apiService : new ApiService(context);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        View view = LayoutInflater.from(getContext()).inflate(R.layout.bs_comment_rules, null);
        setContentView(view);
        FlexibleBottomSheetUtils.setupFlexibleStyle(this);

        tvRulesTitle = view.findViewById(R.id.tvRulesTitle);
        ImageButton btnCloseRules = view.findViewById(R.id.btnCloseRules);
        pbRulesLoading = view.findViewById(R.id.pbRulesLoading);
        layoutRulesError = view.findViewById(R.id.layoutRulesError);
        tvRulesError = view.findViewById(R.id.tvRulesError);
        btnRulesRetry = view.findViewById(R.id.btnRulesRetry);
        rulesContentContainer = view.findViewById(R.id.rulesContentContainer);
        btnUnderstandRules = view.findViewById(R.id.btnUnderstandRules);

        if (btnCloseRules != null) {
            btnCloseRules.setOnClickListener(v -> dismiss());
        }
        if (btnUnderstandRules != null) {
            btnUnderstandRules.setOnClickListener(v -> dismiss());
        }
        if (btnRulesRetry != null) {
            btnRulesRetry.setOnClickListener(v -> loadRules());
        }

        loadRules();
    }

    private void loadRules() {
        if (pbRulesLoading != null) pbRulesLoading.setVisibility(View.VISIBLE);
        if (layoutRulesError != null) layoutRulesError.setVisibility(View.GONE);
        if (rulesContentContainer != null) {
            rulesContentContainer.removeAllViews();
            rulesContentContainer.setVisibility(View.GONE);
        }
        if (btnUnderstandRules != null) btnUnderstandRules.setVisibility(View.GONE);

        apiService.getRulesArticle(new ApiService.ArticleCallback() {
            @Override
            public void onArticleReceived(ArticleResponse response) {
                if (!isShowing()) return;
                if (pbRulesLoading != null) pbRulesLoading.setVisibility(View.GONE);
                if (response != null && response.getPost() != null) {
                    displayRules(response.getPost());
                } else {
                    showError("Не удалось получить данные правил.");
                }
            }

            @Override
            public void onError(String error) {
                if (!isShowing()) return;
                Log.e(TAG, "Failed to load rules: " + error);
                if (pbRulesLoading != null) pbRulesLoading.setVisibility(View.GONE);
                showError("Ошибка загрузки правил");
            }
        });
    }

    private void showError(String message) {
        if (layoutRulesError != null) layoutRulesError.setVisibility(View.VISIBLE);
        if (tvRulesError != null) {
            tvRulesError.setText(message != null ? message : "Ошибка загрузки правил");
        }
        if (rulesContentContainer != null) rulesContentContainer.setVisibility(View.GONE);
        if (btnUnderstandRules != null) btnUnderstandRules.setVisibility(View.GONE);
        if (TvDeviceUtils.isTv(getContext()) && btnRulesRetry != null) {
            btnRulesRetry.post(() -> TvFocusHelper.requestInitialFocus(layoutRulesError, R.id.btnRulesRetry));
        }
    }

    private void displayRules(ArticleResponse.Post post) {
        if (post == null) return;

        if (tvRulesTitle != null && post.getTitle() != null && !post.getTitle().isEmpty()) {
            tvRulesTitle.setText(post.getTitle());
        }

        if (rulesContentContainer == null) return;
        rulesContentContainer.setVisibility(View.VISIBLE);
        if (btnUnderstandRules != null) btnUnderstandRules.setVisibility(View.VISIBLE);

        RichTextRenderer.renderArticle(
                getContext(),
                rulesContentContainer,
                post.getContent(),
                RichTextRenderer.Options.forRules(),
                "Правила отсутствуют."
        );

        if (TvDeviceUtils.isTv(getContext()) && btnUnderstandRules != null) {
            btnUnderstandRules.post(() -> btnUnderstandRules.requestFocus());
        }
    }
}
