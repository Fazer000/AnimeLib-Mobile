package com.example.animelib.util;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.webkit.WebView;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ScrollView;
import android.widget.SeekBar;

import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.cardview.widget.CardView;
import androidx.core.content.ContextCompat;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import com.example.animelib.R;
import com.example.animelib.ui.views.DraggableSidePanel;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.slider.Slider;
import com.google.android.material.tabs.TabLayout;

/**
 * Утилита TV-фокуса для панелей, адаптеров и BottomSheet-окон.
 * Активируется строго на Android TV ({@link TvDeviceUtils#isTv(Context)}) и не меняет мобильный UI.
 */
public final class TvFocusHelper {

    private TvFocusHelper() {}

    public static void applyRectFocus(@Nullable View view) {
        if (view == null) return;
        Context context = view.getContext();
        if (!TvDeviceUtils.isTv(context)) return;

        view.setFocusable(true);
        view.setFocusableInTouchMode(false);
        if (isAccentFilledButton(context, view)) {
            view.setForeground(ContextCompat.getDrawable(context, R.drawable.bg_tv_accent_button_focus_rect));
            attachScaleFocusListener(view, 1.02f);
        } else {
            view.setForeground(ContextCompat.getDrawable(context, R.drawable.bg_tv_surface_focus_rect));
        }
    }

    public static void applyAccentButtonFocus(@Nullable View view) {
        if (view == null) return;
        Context context = view.getContext();
        if (!TvDeviceUtils.isTv(context)) return;

        view.setFocusable(true);
        view.setFocusableInTouchMode(false);
        view.setForeground(ContextCompat.getDrawable(context, R.drawable.bg_tv_accent_button_focus_rect));
        attachScaleFocusListener(view, 1.02f);
    }

    private static boolean isAccentFilledButton(Context context, View view) {
        if (!(view instanceof MaterialButton)) {
            return false;
        }
        MaterialButton button = (MaterialButton) view;
        ColorStateList tint = button.getBackgroundTintList();
        if (tint == null) {
            return false;
        }
        int defaultColor = tint.getDefaultColor();
        if (defaultColor == Color.TRANSPARENT || Color.alpha(defaultColor) < 128) {
            return false;
        }
        int accentColor = ContextCompat.getColor(context, R.color.ds_accent);
        int accentBright = ContextCompat.getColor(context, R.color.ds_accent_bright);
        int dangerAccent = ContextCompat.getColor(context, R.color.ds_status_danger_accent);
        return defaultColor == accentColor
                || defaultColor == accentBright
                || defaultColor == dangerAccent;
    }

    public static void applyCircleFocus(@Nullable View view) {
        if (view == null) return;
        Context context = view.getContext();
        if (!TvDeviceUtils.isTv(context)) return;

        view.setFocusable(true);
        view.setFocusableInTouchMode(false);
        view.setForeground(ContextCompat.getDrawable(context, R.drawable.bg_tv_surface_focus_circle));
        attachScaleFocusListener(view, 1.03f);
    }

    public static void applyCardFocus(@Nullable View view, float focusedScale) {
        if (view == null) return;
        Context context = view.getContext();
        if (!TvDeviceUtils.isTv(context)) return;

        view.setFocusable(true);
        view.setFocusableInTouchMode(false);
        view.setForeground(ContextCompat.getDrawable(context, R.drawable.bg_tv_surface_focus_rect));
        attachScaleFocusListener(view, focusedScale);
    }

    public static void applyPopupFocus(@Nullable View popupRoot, @IdRes int... preferredIds) {
        if (popupRoot == null || !TvDeviceUtils.isTv(popupRoot.getContext())) return;
        applyFocusTree(popupRoot);
        popupRoot.post(() -> requestInitialFocus(popupRoot, preferredIds));
    }

    public static void applyTabLayoutFocus(@Nullable TabLayout tabLayout) {
        if (tabLayout == null || !TvDeviceUtils.isTv(tabLayout.getContext())) return;
        for (int i = 0; i < tabLayout.getTabCount(); i++) {
            TabLayout.Tab tab = tabLayout.getTabAt(i);
            if (tab != null && tab.view != null) {
                applyRectFocus(tab.view);
            }
        }
    }

    public static void applyInputContainerFocus(@Nullable EditText editText, @Nullable View container) {
        if (editText == null || container == null) return;
        Context context = editText.getContext();
        if (!TvDeviceUtils.isTv(context)) return;

        ensureUnclippedParents(container);
        android.graphics.drawable.GradientDrawable focusDrawable = new android.graphics.drawable.GradientDrawable();
        focusDrawable.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        focusDrawable.setColor(ContextCompat.getColor(context, R.color.ds_accent_alpha_10));
        float density = context.getResources().getDisplayMetrics().density;
        focusDrawable.setCornerRadius(context.getResources().getDimension(R.dimen.ds_radius_md));
        focusDrawable.setStroke(Math.max(1, Math.round(0.5f * density)), ContextCompat.getColor(context, R.color.ds_accent));

        container.setForeground(editText.hasFocus() ? focusDrawable : null);
        editText.setOnFocusChangeListener((v, hasFocus) ->
                container.setForeground(hasFocus ? focusDrawable : null));
    }

    public static void applyFocusTree(@Nullable View root) {
        if (root == null || !TvDeviceUtils.isTv(root.getContext())) return;
        applyFocusTreeInternal(root);
    }

    private static void applyFocusTreeInternal(@Nullable View view) {
        if (view == null) return;

        if (view instanceof EditText
                || view instanceof WebView) {
            return;
        }

        if (view instanceof Slider || view instanceof SeekBar) {
            ensureUnclippedParents(view);
            view.setFocusable(true);
            view.setFocusableInTouchMode(false);
            view.setForeground(ContextCompat.getDrawable(view.getContext(), R.drawable.bg_tv_surface_focus_rect));
            return;
        }

        if (view instanceof TabLayout) {
            applyTabLayoutFocus((TabLayout) view);
            return;
        }

        if (view instanceof RecyclerView || view instanceof ViewPager2) {
            ViewGroup vg = (ViewGroup) view;
            vg.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            vg.setFocusable(false);
            return;
        }

        if (view instanceof NestedScrollView || view instanceof ScrollView) {
            ViewGroup vg = (ViewGroup) view;
            vg.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            vg.setFocusable(false);
            vg.setFocusableInTouchMode(false);
        }

        if (!isContainerExcludedFromFocus(view)) {
            if (view instanceof ImageButton || isCircleCloseButtonId(view.getId())) {
                applyCircleFocus(view);
            } else if (view instanceof CompoundButton) {
                if (view.isClickable() || view.isFocusable()) {
                    applyRectFocus(view);
                }
            } else if (view.isClickable() || view.hasOnClickListeners()) {
                applyRectFocus(view);
            }
        }

        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                applyFocusTreeInternal(vg.getChildAt(i));
            }
        }
    }

    private static boolean isCircleCloseButtonId(@IdRes int id) {
        return id == R.id.bs_exit
                || id == R.id.backButton
                || id == R.id.bs_resize_back
                || id == R.id.bs_subtitles_back
                || id == R.id.bs_theme_back
                || id == R.id.closeButton
                || id == R.id.btnCloseSettings
                || id == R.id.closeMenuButton
                || id == R.id.closeCommentsButton
                || id == R.id.btnCloseMap
                || id == R.id.btnCloseWeb
                || id == R.id.btnNumpadClose
                || id == R.id.closeErrorCrossButton
                || id == R.id.closeDownloadedErrorCrossButton
                || id == R.id.btnCloseIgnoreDialog;
    }

    private static boolean isContainerExcludedFromFocus(@Nullable View view) {
        if (view == null) return true;
        if (view instanceof DraggableSidePanel) return true;
        int id = view.getId();
        return id == R.id.menuOverlay
                || id == R.id.relatedTitlesDimOverlay
                || id == R.id.layoutLockedOverlay
                || id == com.google.android.material.R.id.touch_outside
                || id == com.google.android.material.R.id.design_bottom_sheet
                || id == com.google.android.material.R.id.container;
    }

    public static boolean requestInitialFocus(@Nullable View root, @IdRes int... preferredIds) {
        if (root == null || !TvDeviceUtils.isTv(root.getContext())) return false;

        if (preferredIds != null) {
            for (int id : preferredIds) {
                if (id == View.NO_ID) continue;
                View candidate = root.findViewById(id);
                if (isReadyForFocus(candidate) && candidate.requestFocus()) {
                    return true;
                }
            }
        }

        View fallback = findFirstFocusableChild(root, true);
        if (fallback == null) {
            fallback = findFirstFocusableChild(root, false);
        }
        return fallback != null && fallback.requestFocus();
    }

    private static boolean isReadyForFocus(@Nullable View view) {
        if (view == null || view.getVisibility() != View.VISIBLE || !view.isEnabled()) {
            return false;
        }
        if (view instanceof ViewGroup && ((ViewGroup) view).getDescendantFocusability() == ViewGroup.FOCUS_AFTER_DESCENDANTS) {
            return view.isFocusable() || ((ViewGroup) view).getChildCount() > 0;
        }
        return view.isFocusable();
    }

    @Nullable
    private static View findFirstFocusableChild(@Nullable View view, boolean skipHeaderCloseButtons) {
        if (view == null || view.getVisibility() != View.VISIBLE) return null;

        if (skipHeaderCloseButtons && isCircleCloseButtonId(view.getId())) {
            return null;
        }

        if (view instanceof RecyclerView) {
            RecyclerView rv = (RecyclerView) view;
            return rv.isEnabled() && rv.getChildCount() > 0 ? rv : null;
        }

        if (!(view instanceof ViewGroup) || ((ViewGroup) view).getChildCount() == 0) {
            if (view.isFocusable() && view.isEnabled() && !(view instanceof EditText)) {
                return view;
            }
            return null;
        }

        if (view.isFocusable() && view.isClickable() && view.isEnabled() && !isContainerExcludedFromFocus(view)) {
            return view;
        }

        ViewGroup vg = (ViewGroup) view;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View match = findFirstFocusableChild(vg.getChildAt(i), skipHeaderCloseButtons);
            if (match != null) {
                return match;
            }
        }
        return null;
    }

    private static void attachScaleFocusListener(@Nullable View view, float focusedScale) {
        if (view == null) return;
        if (focusedScale > 1.0f && TvDeviceUtils.isTv(view.getContext())) {
            ensureUnclippedParents(view);
        }
        view.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus && focusedScale > 1.0f && TvDeviceUtils.isTv(v.getContext())) {
                ensureUnclippedParents(v);
            }
            float targetScale = hasFocus ? focusedScale : 1.0f;
            v.animate().cancel();
            v.animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .setDuration(120L)
                    .start();
        });
    }

    public static void ensureUnclippedParents(@NonNull View view) {
        ViewParent parent = view.getParent();
        int depth = 0;
        while (parent instanceof ViewGroup && depth < 2) {
            ViewGroup vg = (ViewGroup) parent;
            if (vg.getId() == android.R.id.content
                    || isScrollableOrClippingBoundary(vg)
                    || vg instanceof CardView
                    || vg instanceof DraggableSidePanel
                    || containsScrollableView(vg)) {
                break;
            }
            vg.setClipChildren(false);
            vg.setClipToPadding(false);
            parent = vg.getParent();
            depth++;
        }
    }

    private static boolean containsScrollableView(@NonNull ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (isScrollableOrClippingBoundary(child)) {
                return true;
            }
            if (child instanceof ViewGroup && containsScrollableView((ViewGroup) child)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isScrollableOrClippingBoundary(@NonNull View view) {
        return view instanceof RecyclerView
                || view instanceof ScrollView
                || view instanceof NestedScrollView
                || view instanceof HorizontalScrollView
                || view instanceof ViewPager2
                || view instanceof WebView
                || view instanceof android.widget.AdapterView<?>;
    }

    public static boolean isDescendantOrSelf(@Nullable View view, @Nullable View container) {
        if (view == null || container == null) return false;
        View current = view;
        while (current != null) {
            if (current == container) {
                return true;
            }
            ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return false;
    }
}
