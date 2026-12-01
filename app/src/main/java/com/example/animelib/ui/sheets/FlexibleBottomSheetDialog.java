package com.example.animelib.ui.sheets;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.animelib.R;
import com.example.animelib.VideoPlayerActivity;
import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

public class FlexibleBottomSheetDialog extends BottomSheetDialog {

    private static final Object REGISTRY_LOCK = new Object();
    private static final WeakHashMap<Activity, Set<FlexibleBottomSheetDialog>> ACTIVE_DIALOGS = new WeakHashMap<>();

    private Runnable backPressedAction;
    private boolean isCancelableFlag = true;

    public FlexibleBottomSheetDialog(@NonNull Context context) {
        super(context, R.style.ThemeOverlay_AnimeLIB_BottomSheetDialog);
    }

    public FlexibleBottomSheetDialog(@NonNull Context context, int theme) {
        super(context, theme != 0 ? theme : R.style.ThemeOverlay_AnimeLIB_BottomSheetDialog);
    }

    @Nullable
    public static Activity resolveHostActivity(@Nullable Context context) {
        Context current = context;
        while (current instanceof ContextWrapper) {
            if (current instanceof Activity) {
                return (Activity) current;
            }
            current = ((ContextWrapper) current).getBaseContext();
        }
        return null;
    }

    public static boolean isActivityInPip(@Nullable Activity activity) {
        if (activity == null) return false;
        if (activity instanceof VideoPlayerActivity && ((VideoPlayerActivity) activity).isInPipMode()) {
            return true;
        }
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity.isInPictureInPictureMode();
    }

    private static void registerDialog(@NonNull FlexibleBottomSheetDialog dialog) {
        Activity host = resolveHostActivity(dialog.getContext());
        if (host == null) return;
        synchronized (REGISTRY_LOCK) {
            Set<FlexibleBottomSheetDialog> set = ACTIVE_DIALOGS.get(host);
            if (set == null) {
                set = Collections.newSetFromMap(new WeakHashMap<>());
                ACTIVE_DIALOGS.put(host, set);
            }
            set.add(dialog);
        }
    }

    private static void unregisterDialog(@NonNull FlexibleBottomSheetDialog dialog) {
        Activity host = resolveHostActivity(dialog.getContext());
        synchronized (REGISTRY_LOCK) {
            if (host != null) {
                Set<FlexibleBottomSheetDialog> set = ACTIVE_DIALOGS.get(host);
                if (set != null) {
                    set.remove(dialog);
                    if (set.isEmpty()) {
                        ACTIVE_DIALOGS.remove(host);
                    }
                }
            } else {
                for (Set<FlexibleBottomSheetDialog> set : ACTIVE_DIALOGS.values()) {
                    if (set != null) {
                        set.remove(dialog);
                    }
                }
            }
        }
    }

    /**
     * Закрывает все открытые BottomSheet, привязанные к указанной Activity
     * (например, при входе в режим PiP).
     */
    public static void dismissAllForActivity(@Nullable Activity activity) {
        if (activity == null) return;
        List<FlexibleBottomSheetDialog> toDismiss;
        synchronized (REGISTRY_LOCK) {
            Set<FlexibleBottomSheetDialog> set = ACTIVE_DIALOGS.remove(activity);
            if (set == null || set.isEmpty()) {
                return;
            }
            toDismiss = new ArrayList<>(set);
        }
        for (FlexibleBottomSheetDialog dialog : toDismiss) {
            if (dialog == null) continue;
            try {
                if (dialog.isShowing()) {
                    dialog.dismiss();
                }
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Устанавливает действие возврата к предыдущему BottomSheet при нажатии системной кнопки Назад.
     * Если {@code null}, то этот BottomSheet считается корневым и при нажатии Назад закрывается.
     */
    public void setOnBackPressedAction(@Nullable Runnable action) {
        this.backPressedAction = action;
    }

    @Nullable
    public Runnable getOnBackPressedAction() {
        return this.backPressedAction;
    }

    /**
     * Переопределяется в подклассах, если внутри самого BottomSheet есть вложенные шаги
     * или внутренняя история (например, Шаг 2 -> Шаг 1, или WebView.canGoBack()).
     *
     * @return {@code true}, если нажатие Назад обработано внутри текущего BottomSheet;
     *         {@code false}, если текущий BottomSheet находится в своем корневом состоянии.
     */
    protected boolean onHandleInternalBack() {
        return false;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FlexibleBottomSheetUtils.setupFlexibleStyle(this);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                onBackPressed();
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        Activity host = resolveHostActivity(getContext());
        if (isActivityInPip(host)) {
            try {
                dismiss();
            } catch (Exception ignored) {
            }
            return;
        }
        registerDialog(this);
    }

    @Override
    protected void onStop() {
        unregisterDialog(this);
        super.onStop();
    }

    @Override
    public void dismiss() {
        unregisterDialog(this);
        super.dismiss();
    }

    @Override
    public void setCancelable(boolean flag) {
        super.setCancelable(flag);
        this.isCancelableFlag = flag;
    }

    @Override
    public void onBackPressed() {
        if (onHandleInternalBack()) {
            return;
        }
        if (backPressedAction != null) {
            Runnable action = backPressedAction;
            dismiss();
            action.run();
        } else if (isCancelableFlag) {
            dismiss();
        }
    }

    @Override
    public void setContentView(View view) {
        super.setContentView(view);
        FlexibleBottomSheetUtils.applyFlexibleToView(this);
    }

    @Override
    public void setContentView(int layoutResId) {
        super.setContentView(layoutResId);
        FlexibleBottomSheetUtils.applyFlexibleToView(this);
    }

    @Override
    public void setContentView(View view, ViewGroup.LayoutParams params) {
        super.setContentView(view, params);
        FlexibleBottomSheetUtils.applyFlexibleToView(this);
    }

    @Override
    public void show() {
        Activity host = resolveHostActivity(getContext());
        if (host != null && (host.isFinishing() || host.isDestroyed() || isActivityInPip(host))) {
            return;
        }
        registerDialog(this);
        super.show();
        FlexibleBottomSheetUtils.applyFlexibleToView(this);
    }
}


