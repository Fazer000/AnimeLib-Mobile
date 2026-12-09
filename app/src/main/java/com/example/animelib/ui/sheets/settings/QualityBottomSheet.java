package com.example.animelib.ui.sheets.settings;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageButton;
import android.widget.TextView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.animelib.R;
import com.example.animelib.adapters.QualityAdapter;
import com.example.animelib.ui.sheets.FlexibleBottomSheetDialog;
import com.example.animelib.ui.sheets.FlexibleBottomSheetUtils;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import android.widget.FrameLayout;
import android.view.ViewGroup;
import android.util.TypedValue;
import java.util.List;
import java.util.Objects;

public class QualityBottomSheet extends FlexibleBottomSheetDialog {
    private final QualityAdapter.OnQualitySelectedListener listener;
    private QualityAdapter adapter;
    private RecyclerView qualityRecyclerView;
    private OnBackPressedListener onBackPressedListener;
    private String titleText;
    private String activePlayingQuality;
    
    public interface OnBackPressedListener {
        void onBackPressed();
    }

    public QualityBottomSheet(Context context, List<String> qualities, String currentQuality, QualityAdapter.OnQualitySelectedListener listener) {
        super(context, com.example.animelib.R.style.ThemeOverlay_AnimeLIB_BottomSheetDialog);
        this.listener = listener;
        
        // Create adapter immediately with the provided data and dismiss dialog on selection
        this.adapter = new QualityAdapter(qualities, currentQuality, quality -> {
            if (listener != null) {
                listener.onQualitySelected(quality);
            }
            dismiss();
        });
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        @SuppressLint("InflateParams") View view = LayoutInflater.from(getContext()).inflate(R.layout.bs_quality, null);
        setContentView(view);
        FlexibleBottomSheetUtils.setupFlexibleStyle(this);

        // Setup back button
        ImageButton backButton = view.findViewById(R.id.backButton);
        backButton.setOnClickListener(v -> {
            // Call back listener to show main settings
            if (onBackPressedListener != null) {
                onBackPressedListener.onBackPressed();
            }
            dismiss();
        });

        // Setup quality list
        qualityRecyclerView = view.findViewById(R.id.qualityRecyclerView);
        qualityRecyclerView.setLayoutManager(new LinearLayoutManager(getContext()));
        qualityRecyclerView.setNestedScrollingEnabled(false);
        qualityRecyclerView.setAdapter(adapter);

        applyTitle();
        setCancelable(true);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (com.example.animelib.util.TvDeviceUtils.isTv(getContext()) && qualityRecyclerView != null) {
            qualityRecyclerView.post(() -> focusSelectedQualityItem(0));
        }
    }

    private void focusSelectedQualityItem(int attempt) {
        if (!isShowing() || qualityRecyclerView == null) return;
        if (qualityRecyclerView.getChildCount() == 0) {
            if (adapter != null && adapter.getItemCount() > 0 && attempt < 4) {
                qualityRecyclerView.post(() -> focusSelectedQualityItem(attempt + 1));
            }
            return;
        }
        int targetPos = adapter != null ? Math.max(0, adapter.getSelectedIndex()) : 0;
        RecyclerView.ViewHolder vh = qualityRecyclerView.findViewHolderForAdapterPosition(targetPos);
        if (vh != null) {
            View focusTarget = vh.itemView.findViewById(R.id.itemContainer);
            if (focusTarget == null) focusTarget = vh.itemView;
            if (focusTarget.isFocusable() && focusTarget.requestFocus()) {
                return;
            }
        }
        qualityRecyclerView.scrollToPosition(targetPos);
        qualityRecyclerView.post(() -> {
            if (!isShowing() || qualityRecyclerView == null) return;
            RecyclerView.ViewHolder deferredVh = qualityRecyclerView.findViewHolderForAdapterPosition(targetPos);
            View fallback = deferredVh != null ? deferredVh.itemView : qualityRecyclerView.getChildAt(0);
            if (fallback != null) {
                View focusTarget = fallback.findViewById(R.id.itemContainer);
                if (focusTarget == null) focusTarget = fallback;
                focusTarget.requestFocus();
            }
        });
    }

    /**
     * Задаёт заголовок шита
     */
    public void setTitleText(String titleText) {
        this.titleText = titleText;
        applyTitle();
    }

    /**
     * Применяет заголовок к разметке
     */
    private void applyTitle() {
        if (titleText == null) {
            return;
        }
        TextView titleView = findViewById(R.id.qualityTitle);
        if (titleView != null) {
            titleView.setText(titleText);
        }
    }
    
    public void setActivePlayingQuality(String activePlayingQuality) {
        this.activePlayingQuality = activePlayingQuality;
        if (adapter != null) {
            adapter.setActivePlayingQuality(activePlayingQuality);
        }
    }

    public void updateCurrentQuality(String newCurrentQuality) {
        if (adapter != null) {
            adapter.updateCurrentQuality(newCurrentQuality);
        }
    }
    
    /**
     * Обновляет список доступных качеств
     */
    public void updateQualities(List<String> newQualities, String newCurrentQuality) {
        updateQualities(newQualities, newCurrentQuality, this.activePlayingQuality);
    }

    public void updateQualities(List<String> newQualities, String newCurrentQuality, String newActivePlayingQuality) {
        this.activePlayingQuality = newActivePlayingQuality;
        if (adapter != null) {
            adapter.updateQualities(newQualities, newCurrentQuality, newActivePlayingQuality);
        }
    }
    
    public void setOnBackPressedListener(OnBackPressedListener listener) {
        this.onBackPressedListener = listener;
        setOnBackPressedAction(listener != null ? listener::onBackPressed : null);
    }
    
}
