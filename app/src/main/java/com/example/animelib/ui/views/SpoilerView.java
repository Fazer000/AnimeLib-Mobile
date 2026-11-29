package com.example.animelib.ui.views;

import android.content.Context;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.example.animelib.R;
import com.example.animelib.util.DesignTokens;

/**
 * Компонент для отображения спойлеров в комментариях
 */
public class SpoilerView extends LinearLayout {

    private LinearLayout headerLayout;
    private ImageView eyeIcon;
    private TextView titleView;
    private TextView actionBadge;
    private ImageView chevronIcon;
    private View lineView;
    private TextView contentView;
    private boolean isExpanded = false;
    private String spoilerTitle = "Спойлер";

    public SpoilerView(Context context) {
        super(context);
        init();
    }

    public SpoilerView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public SpoilerView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        Context ctx = getContext();
        int spaceXxs = DesignTokens.dimenPx(ctx, R.dimen.ds_space_xxs);
        int spaceXs = DesignTokens.dimenPx(ctx, R.dimen.ds_space_xs);
        int spaceXsPlus = DesignTokens.dimenPx(ctx, R.dimen.ds_space_xs_plus);
        int spaceSm = DesignTokens.dimenPx(ctx, R.dimen.ds_space_sm);
        int spaceSmPlus = DesignTokens.dimenPx(ctx, R.dimen.ds_space_sm_plus);
        int spaceMd = DesignTokens.dimenPx(ctx, R.dimen.ds_space_md);

        setOrientation(VERTICAL);
        setBackgroundResource(R.drawable.spoiler_background);

        // Заголовочный контейнер
        headerLayout = new LinearLayout(ctx);
        headerLayout.setOrientation(HORIZONTAL);
        headerLayout.setGravity(Gravity.CENTER_VERTICAL);
        headerLayout.setPadding(spaceMd, spaceSmPlus, spaceMd, spaceSmPlus);
        headerLayout.setClickable(true);
        headerLayout.setFocusable(true);

        // Иконка глаза
        eyeIcon = new ImageView(ctx);
        eyeIcon.setImageResource(R.drawable.ic_eye_spoiler);
        int eyeSize = DesignTokens.dimenPx(ctx, R.dimen.ds_icon_sm_plus);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(eyeSize, eyeSize);
        iconParams.setMarginEnd(spaceSmPlus);
        eyeIcon.setLayoutParams(iconParams);
        headerLayout.addView(eyeIcon);

        // Название спойлера
        titleView = new TextView(ctx);
        titleView.setTextColor(DesignTokens.color(ctx, R.color.ds_text_primary));
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_PX, DesignTokens.dimen(ctx, R.dimen.ds_text_body_sm));
        titleView.setTypeface(null, Typeface.BOLD);
        titleView.setText("Спойлер");
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.0f);
        titleView.setLayoutParams(titleParams);
        headerLayout.addView(titleView);

        // Текстовый бейдж "Показать" / "Скрыть"
        actionBadge = new TextView(ctx);
        actionBadge.setText("Показать");
        actionBadge.setTextSize(TypedValue.COMPLEX_UNIT_PX, DesignTokens.dimen(ctx, R.dimen.ds_text_micro));
        actionBadge.setTypeface(null, Typeface.BOLD);
        actionBadge.setTextColor(DesignTokens.color(ctx, R.color.ds_accent));
        actionBadge.setPadding(spaceSm, spaceXs, spaceSm, spaceXs);
        actionBadge.setBackgroundResource(R.drawable.chip_selected);

        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        badgeParams.setMarginEnd(spaceXsPlus);
        actionBadge.setLayoutParams(badgeParams);
        headerLayout.addView(actionBadge);

        // Стрелка разворачивания
        chevronIcon = new ImageView(ctx);
        chevronIcon.setImageResource(R.drawable.ic_chevron_right);
        chevronIcon.setColorFilter(DesignTokens.color(ctx, R.color.ds_text_secondary));
        int chevronSize = DesignTokens.dimenPx(ctx, R.dimen.ds_icon_sm);
        LinearLayout.LayoutParams chevronParams = new LinearLayout.LayoutParams(chevronSize, chevronSize);
        chevronIcon.setLayoutParams(chevronParams);
        headerLayout.addView(chevronIcon);

        headerLayout.setOnClickListener(v -> toggleExpanded());

        addView(headerLayout);

        // Разделительная линия
        lineView = new View(ctx);
        lineView.setBackgroundColor(DesignTokens.color(ctx, R.color.ds_border_default));
        lineView.setVisibility(View.GONE);
        LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                DesignTokens.dimenPx(ctx, R.dimen.ds_stroke_thin)
        );
        lineView.setLayoutParams(lineParams);
        addView(lineView);

        // Содержимое спойлера
        contentView = new TextView(ctx);
        contentView.setTextColor(DesignTokens.color(ctx, R.color.ds_text_primary));
        contentView.setTextSize(TypedValue.COMPLEX_UNIT_PX, DesignTokens.dimen(ctx, R.dimen.ds_text_body_sm));
        contentView.setLineSpacing(spaceXxs, 1.0f);
        contentView.setPadding(spaceMd, spaceSmPlus, spaceMd, spaceSmPlus);
        contentView.setVisibility(GONE);

        LinearLayout.LayoutParams contentParams = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        contentView.setLayoutParams(contentParams);
        addView(contentView);

        // Внешние отступы
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        params.setMargins(0, spaceXsPlus, 0, spaceXsPlus);
        setLayoutParams(params);
    }

    public void setSpoilerData(String title, CharSequence content) {
        if (title != null && !title.trim().isEmpty()) {
            this.spoilerTitle = title.trim();
        } else {
            this.spoilerTitle = "Спойлер";
        }
        titleView.setText(this.spoilerTitle);

        if (content != null) {
            contentView.setText(content);
        }
    }

    public void setSpoilerData(String title, String content) {
        setSpoilerData(title, (CharSequence) content);
    }

    private void toggleExpanded() {
        isExpanded = !isExpanded;
        long normalDuration = DesignTokens.animDuration(getContext(), R.integer.ds_anim_normal);
        long fastDuration = DesignTokens.animDuration(getContext(), R.integer.ds_anim_fast);

        if (isExpanded) {
            lineView.setVisibility(View.VISIBLE);
            contentView.setVisibility(VISIBLE);
            contentView.setAlpha(0f);
            contentView.animate().alpha(1f).setDuration(normalDuration).start();

            actionBadge.setText("Скрыть");
            chevronIcon.animate().rotation(90f).setDuration(normalDuration).start();
        } else {
            lineView.setVisibility(View.GONE);
            contentView.animate().alpha(0f).setDuration(fastDuration)
                    .withEndAction(() -> contentView.setVisibility(GONE)).start();

            actionBadge.setText("Показать");
            chevronIcon.animate().rotation(0f).setDuration(normalDuration).start();
        }
    }
}