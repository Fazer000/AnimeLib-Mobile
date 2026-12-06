package com.example.animelib.util.markdown;

import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.Layout;
import android.text.Selection;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.ReplacementSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.style.UnderlineSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.res.ResourcesCompat;

import com.example.animelib.R;
import com.example.animelib.models.ArticleResponse;
import com.example.animelib.util.CustomToast;
import com.example.animelib.util.DesignTokens;

import java.util.List;

/**
 * Единый Android-рендерер для {@link RichDocumentParser.Block}, используемый в:
 * - {@code UpdateActivity} (GitHub Release Notes / Markdown changelog)
 * - {@code RulesBottomSheet} (правила комментариев в плеере, ProseMirror AST + Markdown)
 *
 * Все цвета, размеры и скругления берутся строго из Design System ({@link DesignTokens}).
 */
public final class RichTextRenderer {

    private static final int MAX_INLINE_CODE_PILL_LENGTH = 36;

    private RichTextRenderer() {
    }

    public static final class Options {
        public final boolean highlightRuleNumbers;
        public final boolean selectableText;
        public final boolean onElevatedSurface;
        public final boolean decorateTopHeadings;

        private Options(boolean highlightRuleNumbers,
                        boolean selectableText,
                        boolean onElevatedSurface,
                        boolean decorateTopHeadings) {
            this.highlightRuleNumbers = highlightRuleNumbers;
            this.selectableText = selectableText;
            this.onElevatedSurface = onElevatedSurface;
            this.decorateTopHeadings = decorateTopHeadings;
        }

        @NonNull
        public static Options forChangelog() {
            return new Options(false, true, true, true);
        }

        @NonNull
        public static Options forRules() {
            return new Options(true, false, false, true);
        }
    }

    // ==================== Public Entry Points ====================

    public static void renderMarkdown(@NonNull Context context,
                                      @NonNull LinearLayout container,
                                      @Nullable String markdown,
                                      @NonNull Options options,
                                      @Nullable String emptyFallback) {
        container.removeAllViews();
        List<RichDocumentParser.Block> blocks =
                RichDocumentParser.parseMarkdown(markdown, options.highlightRuleNumbers);
        if (blocks.isEmpty()) {
            if (emptyFallback != null && !emptyFallback.isEmpty()) {
                addEmptyFallbackView(context, container, emptyFallback);
            }
            return;
        }
        renderBlocks(context, container, blocks, options, 0);
    }

    public static void renderArticle(@NonNull Context context,
                                     @NonNull LinearLayout container,
                                     @Nullable ArticleResponse.DocContent docContent,
                                     @NonNull Options options,
                                     @Nullable String emptyFallback) {
        container.removeAllViews();
        List<RichDocumentParser.Block> blocks = (docContent != null)
                ? RichDocumentParser.parseArticleNodes(docContent.getContent(), options.highlightRuleNumbers)
                : java.util.Collections.emptyList();
        if (blocks.isEmpty()) {
            if (emptyFallback != null && !emptyFallback.isEmpty()) {
                addEmptyFallbackView(context, container, emptyFallback);
            }
            return;
        }
        renderBlocks(context, container, blocks, options, 0);
    }

    // ==================== Block Rendering ====================

    private static void renderBlocks(@NonNull Context context,
                                     @NonNull LinearLayout container,
                                     @NonNull List<RichDocumentParser.Block> blocks,
                                     @NonNull Options options,
                                     int depth) {
        int count = blocks.size();
        for (int idx = 0; idx < count; idx++) {
            RichDocumentParser.Block block = blocks.get(idx);
            boolean isFirst = (idx == 0 && container.getChildCount() == 0);
            boolean isLast = (idx == count - 1);

            if (block instanceof RichDocumentParser.HeadingBlock) {
                addHeadingView(context, container, (RichDocumentParser.HeadingBlock) block, options, isFirst, isLast);
            } else if (block instanceof RichDocumentParser.ParagraphBlock) {
                addParagraphView(context, container, (RichDocumentParser.ParagraphBlock) block, options, isLast);
            } else if (block instanceof RichDocumentParser.ListBlock) {
                addListView(context, container, (RichDocumentParser.ListBlock) block, options, depth, isLast);
            } else if (block instanceof RichDocumentParser.BlockquoteBlock) {
                addBlockquoteView(context, container, (RichDocumentParser.BlockquoteBlock) block, options, depth, isLast);
            } else if (block instanceof RichDocumentParser.CodeBlock) {
                addCodeBlockView(context, container, (RichDocumentParser.CodeBlock) block, options, isLast);
            } else if (block instanceof RichDocumentParser.DividerBlock) {
                addDividerView(context, container, isLast);
            }
        }
    }

    private static void addHeadingView(@NonNull Context context,
                                       @NonNull LinearLayout container,
                                       @NonNull RichDocumentParser.HeadingBlock heading,
                                       @NonNull Options options,
                                       boolean isFirst,
                                       boolean isLast) {
        int accent = resolveAccentColor(context);
        int textDimen;
        int textColor = DesignTokens.color(context, R.color.ds_text_primary);
        int topMargin;
        int bottomMargin;

        if (heading.level <= 1) {
            textDimen = R.dimen.ds_text_title;
            topMargin = isFirst ? 0 : DesignTokens.dimenPx(context, R.dimen.ds_space_lg);
            bottomMargin = isLast ? 0 : DesignTokens.dimenPx(context, R.dimen.ds_space_sm);
        } else if (heading.level == 2) {
            textDimen = R.dimen.ds_text_subtitle;
            topMargin = isFirst ? 0 : DesignTokens.dimenPx(context, R.dimen.ds_space_md);
            bottomMargin = isLast ? 0 : DesignTokens.dimenPx(context, R.dimen.ds_space_xs_plus);
        } else if (heading.level == 3) {
            textDimen = R.dimen.ds_text_body_lg;
            topMargin = isFirst ? 0 : DesignTokens.dimenPx(context, R.dimen.ds_space_sm_plus);
            bottomMargin = isLast ? 0 : DesignTokens.dimenPx(context, R.dimen.ds_space_xs);
        } else {
            textDimen = R.dimen.ds_text_body;
            textColor = DesignTokens.color(context, R.color.ds_text_secondary);
            topMargin = isFirst ? 0 : DesignTokens.dimenPx(context, R.dimen.ds_space_sm);
            bottomMargin = isLast ? 0 : DesignTokens.dimenPx(context, R.dimen.ds_space_xs);
        }

        TextView tvHeading = new TextView(context);
        tvHeading.setTextSize(TypedValue.COMPLEX_UNIT_PX, DesignTokens.dimen(context, textDimen));
        tvHeading.setTextColor(textColor);
        tvHeading.setLinkTextColor(accent);
        tvHeading.setLineSpacing(DesignTokens.dimen(context, R.dimen.ds_space_xxs), 1f);
        applyFont(context, tvHeading, true);

        SpannableStringBuilder ssb = buildSpannable(context, heading.inlines, accent, true);
        bindSpannableToTextView(tvHeading, ssb, options.selectableText);

        if (options.decorateTopHeadings && heading.level <= 2) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            rowLp.topMargin = topMargin;
            rowLp.bottomMargin = bottomMargin;
            row.setLayoutParams(rowLp);

            View pill = new View(context);
            int pillWidth = DesignTokens.dimenPx(context, R.dimen.ds_stroke_heavy);
            int pillHeight = dp(context, heading.level == 1 ? 18 : 15);
            LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(pillWidth, pillHeight);
            pillLp.topMargin = dp(context, 3);
            pillLp.setMarginEnd(DesignTokens.dimenPx(context, R.dimen.ds_space_sm));
            pill.setLayoutParams(pillLp);

            GradientDrawable pillBg = new GradientDrawable();
            pillBg.setShape(GradientDrawable.RECTANGLE);
            pillBg.setCornerRadius(pillWidth);
            pillBg.setColor(accent);
            pill.setBackground(pillBg);

            LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            );
            tvHeading.setLayoutParams(textLp);

            row.addView(pill);
            row.addView(tvHeading);
            container.addView(row);
        } else {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            lp.topMargin = topMargin;
            lp.bottomMargin = bottomMargin;
            tvHeading.setLayoutParams(lp);
            container.addView(tvHeading);
        }
    }

    private static void addParagraphView(@NonNull Context context,
                                         @NonNull LinearLayout container,
                                         @NonNull RichDocumentParser.ParagraphBlock paragraph,
                                         @NonNull Options options,
                                         boolean isLast) {
        int accent = resolveAccentColor(context);
        TextView tv = createBodyTextView(context, accent);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = isLast ? 0 : DesignTokens.dimenPx(context, R.dimen.ds_space_sm);
        tv.setLayoutParams(lp);

        SpannableStringBuilder ssb = buildSpannable(context, paragraph.inlines, accent, false);
        bindSpannableToTextView(tv, ssb, options.selectableText);
        container.addView(tv);
    }

    private static void addListView(@NonNull Context context,
                                    @NonNull LinearLayout container,
                                    @NonNull RichDocumentParser.ListBlock listBlock,
                                    @NonNull Options options,
                                    int depth,
                                    boolean isLast) {
        LinearLayout listContainer = new LinearLayout(context);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        if (depth > 0) {
            listLp.topMargin = DesignTokens.dimenPx(context, R.dimen.ds_space_xs);
            listLp.setMarginStart(DesignTokens.dimenPx(context, R.dimen.ds_space_xs));
        }
        listLp.bottomMargin = isLast ? 0 : DesignTokens.dimenPx(context, depth == 0 ? R.dimen.ds_space_sm : R.dimen.ds_space_xs);
        listContainer.setLayoutParams(listLp);

        int accent = resolveAccentColor(context);
        int itemCount = listBlock.items.size();
        for (int i = 0; i < itemCount; i++) {
            RichDocumentParser.ListItemBlock item = listBlock.items.get(i);
            boolean isLastItem = (i == itemCount - 1);

            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            rowLp.bottomMargin = isLastItem ? 0 : DesignTokens.dimenPx(context, R.dimen.ds_space_xs_plus);
            row.setLayoutParams(rowLp);

            View markerView = createListMarkerView(context, listBlock.ordered, listBlock.startIndex + i,
                    item.taskChecked, depth, accent);
            row.addView(markerView);

            LinearLayout bodyContainer = new LinearLayout(context);
            bodyContainer.setOrientation(LinearLayout.VERTICAL);
            bodyContainer.setLayoutParams(new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ));

            renderBlocks(context, bodyContainer, item.children, options, depth + 1);
            if (bodyContainer.getChildCount() > 0) {
                row.addView(bodyContainer);
                listContainer.addView(row);
            }
        }

        if (listContainer.getChildCount() > 0) {
            container.addView(listContainer);
        }
    }

    @NonNull
    private static View createListMarkerView(@NonNull Context context,
                                             boolean ordered,
                                             int number,
                                             @Nullable Boolean taskChecked,
                                             int depth,
                                             @ColorInt int accent) {
        if (taskChecked != null) {
            TextView tvCheck = new TextView(context);
            int size = dp(context, 16);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.topMargin = dp(context, 3);
            lp.setMarginEnd(DesignTokens.dimenPx(context, R.dimen.ds_space_sm));
            tvCheck.setLayoutParams(lp);
            tvCheck.setGravity(Gravity.CENTER);
            tvCheck.setIncludeFontPadding(false);

            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.RECTANGLE);
            bg.setCornerRadius(dp(context, 4));
            if (taskChecked) {
                bg.setColor(DesignTokens.color(context, R.color.ds_status_success_accent));
                tvCheck.setText("✓");
                tvCheck.setTextColor(DesignTokens.color(context, R.color.ds_text_on_accent));
                tvCheck.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                tvCheck.setTypeface(null, Typeface.BOLD);
            } else {
                bg.setColor(android.graphics.Color.TRANSPARENT);
                bg.setStroke(dp(context, 1.5f), DesignTokens.color(context, R.color.ds_border_strong));
                tvCheck.setText("");
            }
            tvCheck.setBackground(bg);
            return tvCheck;
        }

        if (ordered) {
            TextView tvNum = new TextView(context);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            lp.setMarginEnd(DesignTokens.dimenPx(context, R.dimen.ds_space_sm));
            tvNum.setLayoutParams(lp);
            tvNum.setMinWidth(dp(context, 18));
            tvNum.setText(number + ".");
            tvNum.setTextSize(TypedValue.COMPLEX_UNIT_PX, DesignTokens.dimen(context, R.dimen.ds_text_body));
            tvNum.setTextColor(accent);
            applyFont(context, tvNum, true);
            return tvNum;
        }

        // Unordered bullet: crisp geometric dot (depth 0), hollow ring (depth 1), dash/square (depth 2+)
        View bullet = new View(context);
        int dotSize = dp(context, depth == 0 ? 6 : 5);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dotSize, dotSize);
        lp.topMargin = dp(context, 8);
        lp.setMarginStart(dp(context, 3));
        lp.setMarginEnd(DesignTokens.dimenPx(context, R.dimen.ds_space_sm_plus));
        bullet.setLayoutParams(lp);

        GradientDrawable dotBg = new GradientDrawable();
        if (depth == 0) {
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(accent);
        } else if (depth == 1) {
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(android.graphics.Color.TRANSPARENT);
            dotBg.setStroke(dp(context, 1.5f), accent);
        } else {
            dotBg.setShape(GradientDrawable.RECTANGLE);
            dotBg.setCornerRadius(dp(context, 1));
            dotBg.setColor(DesignTokens.color(context, R.color.ds_text_secondary));
        }
        bullet.setBackground(dotBg);
        return bullet;
    }

    private static void addBlockquoteView(@NonNull Context context,
                                          @NonNull LinearLayout container,
                                          @NonNull RichDocumentParser.BlockquoteBlock quote,
                                          @NonNull Options options,
                                          int depth,
                                          boolean isLast) {
        int accent = resolveAccentColor(context);
        int stripeColor = accent;
        int bgColor = DesignTokens.withAlpha(accent, 0.08f);
        String calloutLabel = null;

        if (quote.calloutType != null) {
            switch (quote.calloutType) {
                case "WARNING":
                    stripeColor = DesignTokens.color(context, R.color.ds_status_warning_accent);
                    bgColor = DesignTokens.color(context, R.color.ds_status_warning_bg);
                    calloutLabel = "Внимание";
                    break;
                case "CAUTION":
                    stripeColor = DesignTokens.color(context, R.color.ds_status_danger_accent);
                    bgColor = DesignTokens.color(context, R.color.ds_status_danger_bg);
                    calloutLabel = "Важно";
                    break;
                case "TIP":
                    stripeColor = DesignTokens.color(context, R.color.ds_status_success_accent);
                    bgColor = DesignTokens.color(context, R.color.ds_status_success_bg);
                    calloutLabel = "Совет";
                    break;
                case "IMPORTANT":
                    calloutLabel = "Важно";
                    break;
                case "NOTE":
                default:
                    calloutLabel = "Примечание";
                    break;
            }
        }

        LinearLayout quoteCard = new LinearLayout(context);
        quoteCard.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        cardLp.topMargin = DesignTokens.dimenPx(context, R.dimen.ds_space_xs);
        cardLp.bottomMargin = isLast ? 0 : DesignTokens.dimenPx(context, R.dimen.ds_space_sm_plus);
        quoteCard.setLayoutParams(cardLp);

        int padH = DesignTokens.dimenPx(context, R.dimen.ds_space_md);
        int padV = DesignTokens.dimenPx(context, R.dimen.ds_space_sm_plus);
        quoteCard.setPadding(padH, padV, padH, padV);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setShape(GradientDrawable.RECTANGLE);
        cardBg.setCornerRadius(DesignTokens.dimen(context, R.dimen.ds_radius_sm));
        cardBg.setColor(bgColor);
        quoteCard.setBackground(cardBg);

        View stripe = new View(context);
        int stripeW = DesignTokens.dimenPx(context, R.dimen.ds_stroke_heavy);
        LinearLayout.LayoutParams stripeLp = new LinearLayout.LayoutParams(
                stripeW, LinearLayout.LayoutParams.MATCH_PARENT
        );
        stripeLp.setMarginEnd(DesignTokens.dimenPx(context, R.dimen.ds_space_sm_plus));
        stripe.setLayoutParams(stripeLp);

        GradientDrawable stripeBg = new GradientDrawable();
        stripeBg.setShape(GradientDrawable.RECTANGLE);
        stripeBg.setCornerRadius(stripeW);
        stripeBg.setColor(stripeColor);
        stripe.setBackground(stripeBg);

        LinearLayout contentCol = new LinearLayout(context);
        contentCol.setOrientation(LinearLayout.VERTICAL);
        contentCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ));

        if (calloutLabel != null) {
            TextView tvLabel = new TextView(context);
            LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            labelLp.bottomMargin = DesignTokens.dimenPx(context, R.dimen.ds_space_xs);
            tvLabel.setLayoutParams(labelLp);
            tvLabel.setText(calloutLabel);
            tvLabel.setTextSize(TypedValue.COMPLEX_UNIT_PX, DesignTokens.dimen(context, R.dimen.ds_text_caption));
            tvLabel.setTextColor(stripeColor);
            applyFont(context, tvLabel, true);
            contentCol.addView(tvLabel);
        }

        renderBlocks(context, contentCol, quote.children, options, depth + 1);
        if (contentCol.getChildCount() > 0) {
            quoteCard.addView(stripe);
            quoteCard.addView(contentCol);
            container.addView(quoteCard);
        }
    }

    private static void addCodeBlockView(@NonNull Context context,
                                         @NonNull LinearLayout container,
                                         @NonNull RichDocumentParser.CodeBlock codeBlock,
                                         @NonNull Options options,
                                         boolean isLast) {
        LinearLayout wrapper = new LinearLayout(context);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wrapLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        wrapLp.topMargin = DesignTokens.dimenPx(context, R.dimen.ds_space_xs);
        wrapLp.bottomMargin = isLast ? 0 : DesignTokens.dimenPx(context, R.dimen.ds_space_sm_plus);
        wrapper.setLayoutParams(wrapLp);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(DesignTokens.dimen(context, R.dimen.ds_radius_sm));
        bg.setColor(DesignTokens.color(
                context,
                options.onElevatedSurface ? R.color.ds_bg_surface : R.color.ds_bg_surface_elevated
        ));
        bg.setStroke(
                Math.max(1, DesignTokens.dimenPx(context, R.dimen.ds_stroke_thin)),
                DesignTokens.color(context, R.color.ds_border_subtle)
        );
        wrapper.setBackground(bg);

        int padH = DesignTokens.dimenPx(context, R.dimen.ds_space_md);
        int padV = DesignTokens.dimenPx(context, R.dimen.ds_space_sm_plus);
        wrapper.setPadding(padH, padV, padH, padV);

        if (codeBlock.language != null && !codeBlock.language.isEmpty()) {
            TextView tvLang = new TextView(context);
            LinearLayout.LayoutParams langLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            langLp.bottomMargin = DesignTokens.dimenPx(context, R.dimen.ds_space_xs);
            tvLang.setLayoutParams(langLp);
            tvLang.setText(codeBlock.language);
            tvLang.setTextSize(TypedValue.COMPLEX_UNIT_PX, DesignTokens.dimen(context, R.dimen.ds_text_micro));
            tvLang.setTextColor(DesignTokens.color(context, R.color.ds_text_muted));
            tvLang.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            wrapper.addView(tvLang);
        }

        HorizontalScrollView hsv = new HorizontalScrollView(context);
        hsv.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        ));
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setOverScrollMode(View.OVER_SCROLL_NEVER);

        TextView tvCode = new TextView(context);
        tvCode.setLayoutParams(new HorizontalScrollView.LayoutParams(
                HorizontalScrollView.LayoutParams.WRAP_CONTENT,
                HorizontalScrollView.LayoutParams.WRAP_CONTENT
        ));
        tvCode.setText(codeBlock.code);
        tvCode.setTypeface(Typeface.MONOSPACE);
        tvCode.setTextSize(TypedValue.COMPLEX_UNIT_PX, DesignTokens.dimen(context, R.dimen.ds_text_body_sm));
        tvCode.setTextColor(DesignTokens.color(context, R.color.ds_text_primary));
        tvCode.setLineSpacing(dp(context, 2), 1f);
        if (options.selectableText) {
            tvCode.setTextIsSelectable(true);
        }

        hsv.addView(tvCode);
        wrapper.addView(hsv);
        container.addView(wrapper);
    }

    private static void addDividerView(@NonNull Context context,
                                       @NonNull LinearLayout container,
                                       boolean isLast) {
        View divider = new View(context);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Math.max(1, DesignTokens.dimenPx(context, R.dimen.ds_stroke_thin))
        );
        lp.topMargin = DesignTokens.dimenPx(context, R.dimen.ds_space_sm);
        lp.bottomMargin = isLast ? 0 : DesignTokens.dimenPx(context, R.dimen.ds_space_md);
        divider.setLayoutParams(lp);
        divider.setBackgroundColor(DesignTokens.color(context, R.color.ds_divider));
        container.addView(divider);
    }

    private static void addEmptyFallbackView(@NonNull Context context,
                                             @NonNull LinearLayout container,
                                             @NonNull String fallback) {
        TextView tv = new TextView(context);
        tv.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        ));
        tv.setText(fallback);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, DesignTokens.dimen(context, R.dimen.ds_text_body));
        tv.setTextColor(DesignTokens.color(context, R.color.ds_text_secondary));
        applyFont(context, tv, false);
        container.addView(tv);
    }

    // ==================== Inline Spannable Builder ====================

    @NonNull
    private static SpannableStringBuilder buildSpannable(@NonNull Context context,
                                                         @NonNull List<RichDocumentParser.InlineSegment> segments,
                                                         @ColorInt int accentColor,
                                                         boolean isHeading) {
        SpannableStringBuilder ssb = new SpannableStringBuilder();
        int codeBgColor = DesignTokens.withAlpha(accentColor, 0.13f);
        float codeCornerRadius = dp(context, 4);
        float codePadH = dp(context, 4);

        for (RichDocumentParser.InlineSegment seg : segments) {
            if (seg == null || seg.text.isEmpty()) continue;
            int start = ssb.length();
            ssb.append(seg.text);
            int end = ssb.length();

            RichDocumentParser.InlineStyle st = seg.style;

            if (st.code) {
                if (seg.text.length() <= MAX_INLINE_CODE_PILL_LENGTH && !seg.text.contains("\n")) {
                    ssb.setSpan(
                            new InlineCodePillSpan(codeBgColor, accentColor, codeCornerRadius, codePadH),
                            start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    );
                } else {
                    ssb.setSpan(new TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new ForegroundColorSpan(accentColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new BackgroundColorSpan(codeBgColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            } else {
                if (st.bold && st.italic) {
                    ssb.setSpan(new StyleSpan(Typeface.BOLD_ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                } else if (st.bold && !isHeading) {
                    ssb.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                } else if (st.italic) {
                    ssb.setSpan(new StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }

                if (st.underline) {
                    ssb.setSpan(new UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                if (st.strike) {
                    ssb.setSpan(new StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                if (st.ruleNumber) {
                    ssb.setSpan(new ForegroundColorSpan(accentColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }

            if (st.linkUrl != null) {
                final String targetUrl = st.linkUrl;
                ssb.setSpan(new SafeUrlClickableSpan(context, targetUrl, accentColor),
                        start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return ssb;
    }

    private static void bindSpannableToTextView(@NonNull TextView tv,
                                                @NonNull SpannableStringBuilder ssb,
                                                boolean selectable) {
        tv.setText(ssb);
        ClickableSpan[] links = ssb.getSpans(0, ssb.length(), ClickableSpan.class);
        if (links != null && links.length > 0) {
            tv.setMovementMethod(SafeLinkMovementMethod.shared());
            tv.setHighlightColor(android.graphics.Color.TRANSPARENT);
        } else if (selectable) {
            tv.setTextIsSelectable(true);
        }
    }

    // ==================== TextView & Helper Factories ====================

    @NonNull
    private static TextView createBodyTextView(@NonNull Context context, @ColorInt int accent) {
        TextView tv = new TextView(context);
        tv.setTextColor(DesignTokens.color(context, R.color.ds_text_primary));
        tv.setLinkTextColor(accent);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, DesignTokens.dimen(context, R.dimen.ds_text_body));
        tv.setLineSpacing(DesignTokens.dimen(context, R.dimen.ds_space_xs), 1f);
        applyFont(context, tv, false);
        return tv;
    }

    private static void applyFont(@NonNull Context context, @NonNull TextView tv, boolean bold) {
        try {
            Typeface tf = ResourcesCompat.getFont(context, bold ? R.font.open_sans_bold : R.font.open_sans);
            if (tf != null) {
                tv.setTypeface(tf, bold ? Typeface.BOLD : Typeface.NORMAL);
            } else if (bold) {
                tv.setTypeface(null, Typeface.BOLD);
            }
        } catch (Exception ignored) {
            if (bold) tv.setTypeface(null, Typeface.BOLD);
        }
    }

    @ColorInt
    private static int resolveAccentColor(@NonNull Context context) {
        return DesignTokens.attrColor(context, R.attr.dsAccent, R.color.ds_accent);
    }

    private static int dp(@NonNull Context context, float dpValue) {
        return Math.round(dpValue * context.getResources().getDisplayMetrics().density);
    }

    // ==================== Custom Spans & Link Movement ====================

    private static final class InlineCodePillSpan extends ReplacementSpan {
        private final int bgColor;
        private final int textColor;
        private final float cornerRadius;
        private final float horizontalPad;
        private final RectF rect = new RectF();

        InlineCodePillSpan(@ColorInt int bgColor, @ColorInt int textColor,
                           float cornerRadius, float horizontalPad) {
            this.bgColor = bgColor;
            this.textColor = textColor;
            this.cornerRadius = cornerRadius;
            this.horizontalPad = horizontalPad;
        }

        @Override
        public int getSize(@NonNull Paint paint, CharSequence text, int start, int end,
                           @Nullable Paint.FontMetricsInt fm) {
            Paint codePaint = makeCodePaint(paint);
            return Math.round(codePaint.measureText(text, start, end) + horizontalPad * 2f);
        }

        @Override
        public void draw(@NonNull Canvas canvas, CharSequence text, int start, int end,
                         float x, int top, int y, int bottom, @NonNull Paint paint) {
            Paint codePaint = makeCodePaint(paint);
            float textWidth = codePaint.measureText(text, start, end);
            Paint.FontMetrics metrics = codePaint.getFontMetrics();
            float bgTop = y + metrics.ascent - 2f;
            float bgBottom = y + metrics.descent + 2f;
            rect.set(x, bgTop, x + textWidth + horizontalPad * 2f, bgBottom);

            int savedColor = paint.getColor();
            paint.setColor(bgColor);
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint);
            paint.setColor(savedColor);

            codePaint.setColor(textColor);
            canvas.drawText(text, start, end, x + horizontalPad, y, codePaint);
        }

        @NonNull
        private Paint makeCodePaint(@NonNull Paint base) {
            Paint p = new Paint(base);
            p.setTypeface(Typeface.MONOSPACE);
            p.setTextSize(base.getTextSize() * 0.92f);
            return p;
        }
    }

    private static final class SafeUrlClickableSpan extends ClickableSpan {
        private final Context context;
        private final String url;
        private final int linkColor;

        SafeUrlClickableSpan(@NonNull Context context, @NonNull String url, @ColorInt int linkColor) {
            this.context = context;
            this.url = url;
            this.linkColor = linkColor;
        }

        @Override
        public void onClick(@NonNull View widget) {
            String safeUrl = RichDocumentParser.sanitizeUrl(url);
            if (safeUrl == null) return;
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(intent);
            } catch (Exception e) {
                CustomToast.showWarning(context, "Не удалось открыть ссылку");
            }
        }

        @Override
        public void updateDrawState(@NonNull TextPaint ds) {
            ds.setColor(linkColor);
            ds.setUnderlineText(true);
        }
    }

    /**
     * Аккуратный LinkMovementMethod, который обрабатывает клики по ClickableSpan,
     * не ломая вертикальную прокрутку внутри NestedScrollView.
     */
    private static final class SafeLinkMovementMethod extends LinkMovementMethod {
        private static SafeLinkMovementMethod instance;

        static SafeLinkMovementMethod shared() {
            if (instance == null) {
                instance = new SafeLinkMovementMethod();
            }
            return instance;
        }

        @Override
        public boolean onTouchEvent(TextView widget, Spannable buffer, MotionEvent event) {
            int action = event.getAction();
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_DOWN) {
                int x = (int) event.getX() - widget.getTotalPaddingLeft() + widget.getScrollX();
                int y = (int) event.getY() - widget.getTotalPaddingTop() + widget.getScrollY();

                Layout layout = widget.getLayout();
                if (layout != null && y >= 0 && y <= layout.getHeight()) {
                    int line = layout.getLineForVertical(y);
                    if (x >= layout.getLineLeft(line) && x <= layout.getLineRight(line)) {
                        int off = layout.getOffsetForHorizontal(line, x);
                        ClickableSpan[] links = buffer.getSpans(off, off, ClickableSpan.class);
                        if (links.length != 0) {
                            if (action == MotionEvent.ACTION_UP) {
                                links[0].onClick(widget);
                            } else {
                                Selection.setSelection(buffer,
                                        buffer.getSpanStart(links[0]),
                                        buffer.getSpanEnd(links[0]));
                            }
                            return true;
                        }
                    }
                }
                Selection.removeSelection(buffer);
                return false;
            }
            return false;
        }
    }
}
