package com.example.animelib.managers;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.AnticipateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.animelib.R;
import com.example.animelib.adapters.HorizontalEpisodesAdapter;
import com.example.animelib.api.ApiService;
import com.example.animelib.models.EpisodesListResponse;
import com.example.animelib.util.CustomToast;
import com.example.animelib.util.TvDeviceUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Менеджер для управления эпизодами и связанным UI
 */
public class EpisodesManager {
    private static final String TAG = "EpisodesManager";

    // Контекст и зависимости
    private final Context context;
    private final ApiService apiService;
    private final BookmarkManager bookmarkManager;

    // UI компоненты
    private View episodesMenuPanel;
    private ImageButton episodesMenuButton;
    private RecyclerView episodesRecyclerView;
    private View landscapeEpisodesContainer;
    private TextView episodesCountText;
    private ImageButton prevEpisodeButton;
    private ImageButton nextEpisodeButton;
    private View menuOverlay;
    private View playersControlBar;

    // Состояние
    private boolean isEpisodesMenuVisible = false;
    private final List<EpisodesListResponse.EpisodeItem> episodes = new ArrayList<>();
    private EpisodesListResponse.EpisodeItem currentEpisode;
    private com.example.animelib.models.AnimeBookmarkResponse.BookmarkData animeBookmark;
    private HorizontalEpisodesAdapter episodesAdapter;
    private RecyclerView portraitEpisodesRecyclerView;
    private HorizontalEpisodesAdapter portraitEpisodesAdapter;
    private View portraitSearchContainer;
    private View landscapeSearchContainer;
    private View landscapeSearchButton;
    private TextView landscapeSearchInput;
    private com.example.animelib.ui.views.LandscapeEpisodeNumpadView landscapeEpisodeNumpad;
    private com.example.animelib.managers.PlayerBackdropBlurManager backdropBlurManager;
    private boolean hasInitialScrolledLandscape = false;
    private boolean hasInitialScrolledPortrait = false;
    private boolean isVerticalDragging = false;
    private boolean isEpisodesTransitionActive = false;
    private int episodesTransitionGen = 0;
    private final Handler transitionHandler = new Handler(Looper.getMainLooper());
    private final Runnable resetTransitionSafetyRunnable = () -> {
        if (!isVerticalDragging) {
            endEpisodesTransition(-1);
        }
    };

    // Смещение в dp (понятное значение)
    private final float totalOffsetDp = 60f;
    private int totalOffsetPx; // Будет вычислено при инициализации

    // Callback интерфейсы
    public interface EpisodeSelectionCallback {
        void onEpisodeSelected(EpisodesListResponse.EpisodeItem episode, boolean autoPlay);
    }

    public interface EpisodesVisibilityCallback {
        void onEpisodesVisibilityChanged(boolean isVisible);
    }

    public interface EpisodesDataCallback {
        void onEpisodesLoaded(List<EpisodesListResponse.EpisodeItem> episodes);

        void onEpisodesError(String error);
    }

    public interface PlayerControlsCallback {
        void onPlayerControlsAutoHideChanged(boolean shouldAutoHide);
    }

    private EpisodeSelectionCallback episodeSelectionCallback;
    private EpisodesVisibilityCallback visibilityCallback;
    private EpisodesDataCallback dataCallback;
    private PlayerControlsCallback playerControlsCallback;

    public EpisodesManager(Context context, ApiService apiService) {
        this.context = context;
        this.apiService = apiService;
        this.bookmarkManager = new BookmarkManager(context, apiService);
    }

    /**
     * Инициализация UI компонентов
     */
    public void initializeViews(View episodesMenuPanel, ImageButton episodesMenuButton,
                                RecyclerView episodesRecyclerView, TextView episodesCountText,
                                ImageButton prevEpisodeButton, ImageButton nextEpisodeButton,
                                View menuOverlay, View playersControlBar) {
        this.episodesMenuPanel = episodesMenuPanel;
        this.episodesMenuButton = episodesMenuButton;
        this.episodesRecyclerView = episodesRecyclerView;
        this.episodesCountText = episodesCountText;
        this.prevEpisodeButton = prevEpisodeButton;
        this.nextEpisodeButton = nextEpisodeButton;
        this.menuOverlay = menuOverlay;
        this.playersControlBar = playersControlBar;

        // Преобразуем dp в px один раз при инициализации
        totalOffsetPx = dpToPx(totalOffsetDp);

        com.example.animelib.managers.PlayerBackdropBlurManager.applyVrrNoPreference(playersControlBar);
        com.example.animelib.managers.PlayerBackdropBlurManager.applyVrrNoPreference(episodesRecyclerView);

        setupEpisodesViews();
        initializeControlBarPosition();
    }

    public void setPortraitEpisodesRecyclerView(RecyclerView portraitRv) {
        this.portraitEpisodesRecyclerView = portraitRv;
        if (this.portraitEpisodesRecyclerView != null) {
            this.portraitEpisodesRecyclerView.setHasFixedSize(true);
            this.portraitEpisodesRecyclerView.setItemAnimator(null);
            this.portraitEpisodesRecyclerView.setItemViewCacheSize(20);
            this.portraitEpisodesRecyclerView.setHorizontalFadingEdgeEnabled(true);
            this.portraitEpisodesRecyclerView.setFadingEdgeLength(dpToPx(40));
            this.portraitEpisodesRecyclerView.setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false));
            setupTouchInterception(this.portraitEpisodesRecyclerView);
            updateEpisodesRecyclerView();
        }
    }

    public void setLandscapeEpisodesContainer(View container) {
        this.landscapeEpisodesContainer = container;
        com.example.animelib.managers.PlayerBackdropBlurManager.applyVrrNoPreference(container);
    }

    public void setBackdropBlurManager(@androidx.annotation.Nullable com.example.animelib.managers.PlayerBackdropBlurManager blurManager) {
        this.backdropBlurManager = blurManager;
        if (episodesAdapter != null) {
            episodesAdapter.setBackdropBlurManager(blurManager);
        }
        if (blurManager != null) {
            if (episodesRecyclerView != null) {
                blurManager.attachScrollableGlassContainer(episodesRecyclerView);
            }
            if (landscapeSearchContainer != null) {
                blurManager.applyOrUpdateInteractiveGlass(landscapeSearchContainer, 12f, isLandscapeSearchActive());
            }
        }
    }

    private View getLandscapeEpisodesView() {
        if (landscapeEpisodesContainer != null) {
            return landscapeEpisodesContainer;
        }
        return episodesRecyclerView;
    }

    /**
     * Преобразование dp в px
     */
    private int dpToPx(float dp) {
        float density = context.getResources().getDisplayMetrics().density;
        return (int) (dp * density + 0.5f); // +0.5f для правильного округления
    }

    private boolean isPortrait() {
        return context != null && context.getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT;
    }

    private float getClosedTranslationY() {
        if (isPortrait()) {
            return 0f;
        }
        return totalOffsetPx;
    }

    /**
     * Инициализация позиции playersControlBar
     */
    private void initializeControlBarPosition() {
        if (playersControlBar == null) return;

        // Устанавливаем начальное смещение вниз (закрытое состояние)
        playersControlBar.setTranslationY(getClosedTranslationY());
        
        Log.d(TAG, "Initialized playersControlBar translationY=" + getClosedTranslationY() + "px (closed state)");
    }

    /**
     * Настройка UI компонентов эпизодов
     */
    private void setupEpisodesViews() {
        if (episodesMenuButton != null) {
            episodesMenuButton.setOnClickListener(v -> toggleEpisodesMenu());
        }

        setupEpisodesRecyclerView();
        setupEpisodeNavigationButtons();
    }

    /**
     * Настройка RecyclerView для эпизодов (горизонтальный список)
     */
    private void setupEpisodesRecyclerView() {
        if (episodesRecyclerView == null) return;

        episodesRecyclerView.setHasFixedSize(true);
        episodesRecyclerView.setItemAnimator(null);
        episodesRecyclerView.setItemViewCacheSize(20);
        episodesRecyclerView.setHorizontalFadingEdgeEnabled(true);
        episodesRecyclerView.setFadingEdgeLength(dpToPx(40));

        episodesAdapter = new HorizontalEpisodesAdapter(episodes, currentEpisode, true, episode -> {
            if (episodeSelectionCallback != null) {
                episodeSelectionCallback.onEpisodeSelected(episode, true);
            }
            hideEpisodesMenu();
        });
        episodesAdapter.setBackdropBlurManager(backdropBlurManager);

        LinearLayoutManager layoutManager = new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false);
        episodesRecyclerView.setLayoutManager(layoutManager);
        episodesRecyclerView.setAdapter(episodesAdapter);
        setupTouchInterception(episodesRecyclerView);
        if (backdropBlurManager != null) {
            backdropBlurManager.attachScrollableGlassContainer(episodesRecyclerView);
        }
    }

    /**
     * Предотвращает перехват касаний родительскими контейнерами (например, NestedScrollView) во время перетаскивания карусели.
     */
    private void setupTouchInterception(RecyclerView rv) {
        if (rv == null) return;
        rv.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
            @Override
            public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                    case MotionEvent.ACTION_MOVE:
                        if (rv.getParent() != null) {
                            rv.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (rv.getParent() != null) {
                            rv.getParent().requestDisallowInterceptTouchEvent(false);
                        }
                        break;
                }
                return false;
            }
        });
    }

    /**
     * Настройка кнопок навигации по эпизодам
     */
    private void setupEpisodeNavigationButtons() {
        if (prevEpisodeButton != null) {
            prevEpisodeButton.setOnClickListener(v -> navigateToPreviousEpisode());
        }

        if (nextEpisodeButton != null) {
            nextEpisodeButton.setOnClickListener(v -> navigateToNextEpisode());
        }

        updateEpisodeNavigationButtonsVisibility();
    }

    /**
     * Настройка поиска серии для портретного режима
     */
    public void setupPortraitSearchViews(View searchBtn, EditText inputEt) {
        if (searchBtn != null) {
            if (searchBtn.getParent() instanceof View) {
                this.portraitSearchContainer = (View) searchBtn.getParent();
            } else if (searchBtn.getRootView() != null) {
                this.portraitSearchContainer = searchBtn.getRootView().findViewById(R.id.portraitSearchContainer);
            }
            updatePortraitSearchVisibility();
        }
        setupSearchUI(searchBtn, inputEt);
    }

    private void updatePortraitSearchVisibility() {
        safeRunOnUiThread(() -> {
            if (portraitSearchContainer != null) {
                portraitSearchContainer.setVisibility((episodes != null && !episodes.isEmpty()) ? View.VISIBLE : View.GONE);
            }
            if (isLandscapeSearchActive()) {
                String currentQuery = landscapeSearchInput != null && landscapeSearchInput.getText() != null
                        ? landscapeSearchInput.getText().toString()
                        : "";
                updateLandscapeNumpadPreview(currentQuery);
            }
        });
    }

    /**
     * Настройка поиска серии для альбомного режима (с кастомной числовой клавиатурой)
     */
    public void setupLandscapeSearchViews(View searchBtn, TextView inputEt) {
        setupLandscapeSearchViews(searchBtn, inputEt, null);
    }

    public void setupLandscapeSearchViews(View searchBtn, TextView inputEt, @androidx.annotation.Nullable View numpadRoot) {
        this.landscapeSearchButton = searchBtn;
        this.landscapeSearchInput = inputEt;
        if (searchBtn != null) {
            if (searchBtn.getParent() instanceof View) {
                this.landscapeSearchContainer = (View) searchBtn.getParent();
            } else if (searchBtn.getRootView() != null) {
                this.landscapeSearchContainer = searchBtn.getRootView().findViewById(R.id.landscapeSearchContainer);
            }
        }
        if (numpadRoot != null && searchBtn != null && inputEt != null) {
            setupLandscapeCustomNumpadSearch(searchBtn, inputEt, numpadRoot);
            if (backdropBlurManager != null) {
                backdropBlurManager.applyRoundedGlass(numpadRoot, 16f);
            }
        } else if (inputEt instanceof EditText) {
            setupSearchUI(searchBtn, (EditText) inputEt);
        }
        if (backdropBlurManager != null && landscapeSearchContainer != null) {
            backdropBlurManager.applyOrUpdateInteractiveGlass(landscapeSearchContainer, 12f, false);
        }
    }

    private void setupLandscapeCustomNumpadSearch(@NonNull View searchBtn,
                                                  @NonNull TextView inputEt,
                                                  @NonNull View numpadRoot) {
        // Кастомный нумпад не использует системную клавиатуру — отключаем IME/Editor.
        // На Android TV кнопка поиска остаётся фокусируемой для D-Pad навигации.
        boolean isTv = TvDeviceUtils.isTv(context);
        searchBtn.setFocusable(isTv);
        searchBtn.setFocusableInTouchMode(false);
        inputEt.setLongClickable(false);
        inputEt.setFocusable(false);
        inputEt.setFocusableInTouchMode(false);
        if (inputEt instanceof EditText) {
            inputEt.setShowSoftInputOnFocus(false);
            inputEt.setCursorVisible(false);
            inputEt.setKeyListener(null);
        }

        landscapeEpisodeNumpad = new com.example.animelib.ui.views.LandscapeEpisodeNumpadView(numpadRoot);
        landscapeEpisodeNumpad.setListener(new com.example.animelib.ui.views.LandscapeEpisodeNumpadView.Listener() {
            @Override
            public void onDigitPressed(char digit) {
                String current = inputEt.getText() != null ? inputEt.getText().toString() : "";
                if (current.length() >= 4) {
                    return;
                }
                if ("0".equals(current) && digit == '0') {
                    return;
                }
                String updated = "0".equals(current) ? String.valueOf(digit) : (current + digit);
                inputEt.setText(updated);
            }

            @Override
            public void onBackspacePressed() {
                String current = inputEt.getText() != null ? inputEt.getText().toString() : "";
                if (!current.isEmpty()) {
                    String updated = current.substring(0, current.length() - 1);
                    inputEt.setText(updated);
                }
            }

            @Override
            public void onClearPressed() {
                inputEt.setText("");
            }

            @Override
            public void onConfirmPressed() {
                String query = inputEt.getText() != null ? inputEt.getText().toString().trim() : "";
                if (query.isEmpty()) {
                    closeLandscapeSearch(false);
                    return;
                }
                boolean found = scrollToEpisodeNumber(query, true);
                if (found) {
                    closeLandscapeSearch(false);
                    hideEpisodesMenu();
                } else {
                    CustomToast.showWarning(context, "Серия №" + query + " не найдена");
                }
            }

            @Override
            public void onDismissRequested() {
                closeLandscapeSearch(false);
            }
        });

        searchBtn.setOnClickListener(v -> {
            if (isPortrait()) {
                return;
            }
            searchBtn.setVisibility(View.GONE);
            inputEt.setVisibility(View.VISIBLE);
            inputEt.setText("");
            if (landscapeSearchContainer != null) {
                if (backdropBlurManager != null) {
                    backdropBlurManager.applyOrUpdateInteractiveGlass(landscapeSearchContainer, 12f, true);
                } else {
                    landscapeSearchContainer.setBackgroundResource(R.drawable.player_episode_item_horizontal_selected);
                }
            }
            updateLandscapeNumpadPreview("");
            landscapeEpisodeNumpad.show();
        });

        inputEt.setOnClickListener(v -> {
            if (landscapeEpisodeNumpad != null && !landscapeEpisodeNumpad.isVisible() && !isPortrait()) {
                updateLandscapeNumpadPreview(inputEt.getText() != null ? inputEt.getText().toString() : "");
                landscapeEpisodeNumpad.show();
            }
        });

        inputEt.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                String query = s != null ? s.toString().trim() : "";
                if (!query.isEmpty()) {
                    scrollToEpisodeNumber(query, false);
                }
                updateLandscapeNumpadPreview(query);
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });
    }

    public boolean isLandscapeSearchActive() {
        return (landscapeEpisodeNumpad != null && landscapeEpisodeNumpad.isVisible())
                || (landscapeSearchInput != null && landscapeSearchInput.getVisibility() == View.VISIBLE);
    }

    public void closeLandscapeSearch(boolean immediate) {
        if (landscapeEpisodeNumpad != null) {
            landscapeEpisodeNumpad.hide(immediate);
        }
        if (landscapeSearchInput != null && landscapeSearchInput.getVisibility() != View.GONE) {
            landscapeSearchInput.setVisibility(View.GONE);
        }
        if (landscapeSearchButton != null && landscapeSearchButton.getVisibility() != View.VISIBLE) {
            landscapeSearchButton.setVisibility(View.VISIBLE);
        }
        if (landscapeSearchContainer != null) {
            if (backdropBlurManager != null) {
                backdropBlurManager.applyOrUpdateInteractiveGlass(landscapeSearchContainer, 12f, false);
            } else {
                landscapeSearchContainer.setBackgroundResource(R.drawable.player_episode_item_horizontal_normal);
            }
        }
        if (!immediate && TvDeviceUtils.isTv(context) && isEpisodesMenuVisible && landscapeSearchButton != null) {
            landscapeSearchButton.post(() -> {
                if (isEpisodesMenuVisible && landscapeSearchButton != null
                        && landscapeSearchButton.getVisibility() == View.VISIBLE) {
                    landscapeSearchButton.requestFocus();
                }
            });
        }
    }

    public boolean isTouchOnLandscapeNumpadArea(float rawX, float rawY) {
        if (landscapeEpisodeNumpad != null && landscapeEpisodeNumpad.isPointInside(rawX, rawY)) {
            return true;
        }
        return isPointInsideView(landscapeSearchContainer, rawX, rawY);
    }

    public boolean isTouchOnLandscapeEpisodesCarousel(float rawX, float rawY) {
        return isPointInsideView(episodesRecyclerView, rawX, rawY);
    }

    private static boolean isPointInsideView(@androidx.annotation.Nullable View view, float rawX, float rawY) {
        if (view == null || view.getVisibility() != View.VISIBLE) {
            return false;
        }
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        float left = location[0];
        float top = location[1];
        float right = left + view.getWidth() * view.getScaleX();
        float bottom = top + view.getHeight() * view.getScaleY();
        return rawX >= left && rawX <= right && rawY >= top && rawY <= bottom;
    }

    private void updateLandscapeNumpadPreview(@androidx.annotation.Nullable String query) {
        if (landscapeEpisodeNumpad == null) return;
        String trimmed = query != null ? query.trim() : "";
        String rangeLabel = buildEpisodesRangeLabel();
        if (trimmed.isEmpty()) {
            landscapeEpisodeNumpad.updatePreview("", false, null, rangeLabel);
            return;
        }
        int matchedIndex = findEpisodeIndexByQuery(trimmed);
        if (matchedIndex != -1 && matchedIndex < episodes.size()) {
            EpisodesListResponse.EpisodeItem matchedEp = episodes.get(matchedIndex);
            String matchedNum = matchedEp != null ? matchedEp.getNumber() : trimmed;
            landscapeEpisodeNumpad.updatePreview(trimmed, true, matchedNum, rangeLabel);
        } else {
            landscapeEpisodeNumpad.updatePreview(trimmed, false, null, rangeLabel);
        }
    }

    @androidx.annotation.Nullable
    private String buildEpisodesRangeLabel() {
        if (episodes == null || episodes.isEmpty()) {
            return null;
        }
        EpisodesListResponse.EpisodeItem first = episodes.get(0);
        EpisodesListResponse.EpisodeItem last = episodes.get(episodes.size() - 1);
        String firstNum = first != null && first.getNumber() != null ? first.getNumber().trim() : null;
        String lastNum = last != null && last.getNumber() != null ? last.getNumber().trim() : null;
        if (firstNum != null && !firstNum.isEmpty() && lastNum != null && !lastNum.isEmpty()) {
            if (firstNum.equals(lastNum)) {
                return firstNum + " сер.";
            }
            return firstNum + "–" + lastNum;
        }
        return episodes.size() + " сер.";
    }

    /**
     * Настройка функционала поиска серии по номеру (кнопка 38x38 заменяется на инпут)
     */
    public void setupSearchUI(View searchBtn, EditText inputEt) {
        if (searchBtn == null || inputEt == null) return;

        inputEt.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);

        searchBtn.setOnClickListener(v -> {
            searchBtn.setVisibility(View.GONE);
            inputEt.setVisibility(View.VISIBLE);
            inputEt.setText("");
            inputEt.requestFocus();
            showKeyboard(inputEt);
        });

        inputEt.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) {
                inputEt.setVisibility(View.GONE);
                searchBtn.setVisibility(View.VISIBLE);
                hideKeyboard(inputEt);
            }
        });

        inputEt.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (s != null && s.length() > 0) {
                    scrollToEpisodeNumber(s.toString().trim(), false);
                }
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });

        inputEt.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN)) {
                String query = inputEt.getText().toString().trim();
                if (!query.isEmpty()) {
                    boolean found = scrollToEpisodeNumber(query, true);
                    if (found) {
                        inputEt.clearFocus();
                        inputEt.setVisibility(View.GONE);
                        searchBtn.setVisibility(View.VISIBLE);
                        hideKeyboard(inputEt);
                    } else {
                        CustomToast.showWarning(context, "Серия №" + query + " не найдена");
                    }
                } else {
                    inputEt.clearFocus();
                    inputEt.setVisibility(View.GONE);
                    searchBtn.setVisibility(View.VISIBLE);
                    hideKeyboard(inputEt);
                }
                return true;
            }
            return false;
        });
    }

    /**
     * Поиск индекса серии по номеру
     */
    private int findEpisodeIndexByQuery(String queryNumber) {
        if (episodes == null || episodes.isEmpty() || queryNumber == null || queryNumber.isEmpty()) return -1;

        // 1. Точное совпадение по номеру
        for (int i = 0; i < episodes.size(); i++) {
            EpisodesListResponse.EpisodeItem item = episodes.get(i);
            if (item != null && item.getNumber() != null) {
                String num = item.getNumber().trim();
                if (num.equalsIgnoreCase(queryNumber)) {
                    return i;
                }
            }
        }

        // 2. Если не найдено, ищем по числовому значению
        try {
            int parsedTarget = Integer.parseInt(queryNumber);
            for (int i = 0; i < episodes.size(); i++) {
                EpisodesListResponse.EpisodeItem item = episodes.get(i);
                if (item != null && item.getNumber() != null) {
                    try {
                        int num = Integer.parseInt(item.getNumber().trim());
                        if (num == parsedTarget) {
                            return i;
                        }
                    } catch (NumberFormatException ignored) {}
                }
            }
        } catch (NumberFormatException ignored) {}

        // 3. Если не найдено, ищем по совпадению с начала
        for (int i = 0; i < episodes.size(); i++) {
            EpisodesListResponse.EpisodeItem item = episodes.get(i);
            if (item != null && item.getNumber() != null && item.getNumber().trim().startsWith(queryNumber)) {
                return i;
            }
        }

        return -1;
    }

    /**
     * Прокрутка и выбор серии по введённому номеру
     */
    public boolean scrollToEpisodeNumber(String queryNumber, boolean autoSelect) {
        int foundIndex = findEpisodeIndexByQuery(queryNumber);

        if (foundIndex != -1) {
            final int indexToScroll = foundIndex;
            EpisodesListResponse.EpisodeItem foundEpisode = episodes.get(indexToScroll);

            // Прокручиваем активные RecyclerView
            if (portraitEpisodesRecyclerView != null && portraitEpisodesRecyclerView.getLayoutManager() instanceof LinearLayoutManager) {
                ((LinearLayoutManager) portraitEpisodesRecyclerView.getLayoutManager()).scrollToPositionWithOffset(indexToScroll, 0);
            }
            if (episodesRecyclerView != null && episodesRecyclerView.getLayoutManager() instanceof LinearLayoutManager) {
                ((LinearLayoutManager) episodesRecyclerView.getLayoutManager()).scrollToPositionWithOffset(indexToScroll, 0);
            }

            if (autoSelect && foundEpisode != null) {
                if (episodeSelectionCallback != null) {
                    episodeSelectionCallback.onEpisodeSelected(foundEpisode, true);
                }
            }
            return true;
        }

        return false;
    }

    private void showKeyboard(View view) {
        if (view == null || context == null) return;
        InputMethodManager imm = (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void hideKeyboard(View view) {
        if (view == null || context == null) return;
        InputMethodManager imm = (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
    }

    /**
     * Переключение видимости меню эпизодов
     */
    public void toggleEpisodesMenu() {
        if (isEpisodesMenuVisible) {
            hideEpisodesMenu();
        } else {
            showEpisodesMenu();
        }
    }

    /**
     * Показать меню эпизодов (поднять весь playersControlBar)
     */
    public void showEpisodesMenu() {
        if (isPortrait() || episodesRecyclerView == null || playersControlBar == null) return;

        Log.d(TAG, "Showing episodes horizontal list - lifting playersControlBar");
        isEpisodesMenuVisible = true;

        if (episodesAdapter != null && currentEpisode != null) {
            episodesAdapter.setCurrentEpisode(currentEpisode);
            scrollToCurrentEpisode();
        }

        // Отключаем автоматическое скрытие интерфейса плеера
        if (playerControlsCallback != null) {
            playerControlsCallback.onPlayerControlsAutoHideChanged(false);
        }

        View targetView = getLandscapeEpisodesView();

        // Сначала показываем View с анимацией появления
        if (targetView != null) {
            targetView.animate().cancel();
            targetView.setVisibility(View.VISIBLE);
            targetView.setAlpha(0f);
            targetView.setScaleX(0.95f);
            targetView.setScaleY(0.95f);
        }
        if (episodesRecyclerView != null) {
            episodesRecyclerView.setVisibility(View.VISIBLE);
        }

        final int myGen = beginEpisodesTransition(true);
        playersControlBar.animate().cancel();

        // Анимация для playersControlBar - подъем с "пружинным" эффектом
        Log.d(TAG, "EpisodesManager: Animating playersControlBar translationY to: 0px (opened)");
        playersControlBar.animate()
                .translationY(0)
                .setDuration(300)
                .setInterpolator(new OvershootInterpolator(0.6f)) // Пружинный эффект
                .withStartAction(() -> {
                    // Параллельная анимация появления списка эпизодов
                    if (targetView != null) {
                        targetView.animate()
                                .alpha(1f)
                                .scaleX(1f)
                                .scaleY(1f)
                                .setDuration(250)
                                .setInterpolator(new DecelerateInterpolator())
                                .start();
                    }
                })
                .withEndAction(() -> {
                    endEpisodesTransition(myGen);
                    if (visibilityCallback != null) {
                        visibilityCallback.onEpisodesVisibilityChanged(true);
                    }
                    if (TvDeviceUtils.isTv(context) && episodesRecyclerView != null) {
                        episodesRecyclerView.post(() -> {
                            if (isEpisodesMenuVisible && episodesRecyclerView != null) {
                                episodesRecyclerView.requestFocus();
                            }
                        });
                    }
                })
                .start();

        updateEpisodeNavigationButtonsVisibility();
    }

    /**
     * Скрыть меню эпизодов (опустить весь playersControlBar)
     */
    public void hideEpisodesMenu() {
        isVerticalDragging = false;
        closeLandscapeSearch(false);
        if (episodesRecyclerView == null || playersControlBar == null) {
            endEpisodesTransition(-1);
            return;
        }

        Log.d(TAG, "Hiding episodes horizontal list - lowering playersControlBar");
        isEpisodesMenuVisible = false;

        View targetView = getLandscapeEpisodesView();

        if (isPortrait()) {
            ++episodesTransitionGen;
            endEpisodesTransition(-1);
            if (targetView != null) {
                targetView.animate().cancel();
                targetView.setAlpha(1f);
                targetView.setScaleX(1f);
                targetView.setScaleY(1f);
                targetView.setVisibility(View.GONE);
            }
            if (episodesRecyclerView != null) {
                episodesRecyclerView.animate().cancel();
                episodesRecyclerView.setAlpha(1f);
                episodesRecyclerView.setScaleX(1f);
                episodesRecyclerView.setScaleY(1f);
                episodesRecyclerView.setVisibility(View.GONE);
            }
            playersControlBar.animate().cancel();
            playersControlBar.setTranslationY(0f);
            updateEpisodeNavigationButtonsVisibility();
            if (visibilityCallback != null) {
                visibilityCallback.onEpisodesVisibilityChanged(false);
            }
            return;
        }

        // Включаем автоматическое скрытие интерфейса плеера
        if (playerControlsCallback != null) {
            playerControlsCallback.onPlayerControlsAutoHideChanged(true);
        }

        final int myGen = beginEpisodesTransition(true);
        playersControlBar.animate().cancel();

        // Анимация исчезновения списка эпизодов
        if (targetView != null) {
            targetView.animate().cancel();
            targetView.animate()
                    .alpha(0f)
                    .scaleX(0.95f)
                    .scaleY(0.95f)
                    .setDuration(150)
                    .setInterpolator(new AccelerateInterpolator())
                    .withEndAction(() -> {
                        if (myGen == episodesTransitionGen && !isEpisodesMenuVisible && !isVerticalDragging && !isPortrait()) {
                            // Устанавливаем INVISIBLE чтобы сохранить место в layout
                            targetView.setVisibility(View.INVISIBLE);
                        }
                    })
                    .start();
        }

        // Анимация для playersControlBar - опускание с "антиципацией"
        Log.d(TAG, "EpisodesManager: Animating playersControlBar translationY to: " + getClosedTranslationY() + "px (closed)");
        playersControlBar.animate()
                .translationY(getClosedTranslationY())
                .setDuration(250)
                .setInterpolator(new AnticipateInterpolator(1f)) // Эффект anticipation
                .withEndAction(() -> {
                    endEpisodesTransition(myGen);
                    if (visibilityCallback != null) {
                        visibilityCallback.onEpisodesVisibilityChanged(false);
                    }
                })
                .start();

        updateEpisodeNavigationButtonsVisibility();
    }

    /**
     * Навигация к предыдущему эпизоду
     */
    public void navigateToPreviousEpisode() {
        Log.d(TAG, "navigateToPreviousEpisode called");

        if (episodes.isEmpty()) {
            Log.d(TAG, "No episodes available");
            return;
        }

        if (currentEpisode == null) {
            Log.d(TAG, "No current episode, cannot navigate to previous");
            return;
        }

        int currentIndex = findEpisodeIndex(currentEpisode);

        Log.d(TAG, "Current index: " + currentIndex + ", episodes count: " + episodes.size());

        if (currentIndex > 0) {
            EpisodesListResponse.EpisodeItem previousEpisode = episodes.get(currentIndex - 1);
            Log.d(TAG, "Navigating to previous episode: " + previousEpisode.getNumber());

            if (episodeSelectionCallback != null) {
                episodeSelectionCallback.onEpisodeSelected(previousEpisode, true);
            }
        } else {
            Log.d(TAG, "No previous episode available");
        }
    }

    /**
     * Навигация к следующему эпизоду
     */
    public void navigateToNextEpisode() {
        Log.d(TAG, "navigateToNextEpisode called");

        if (episodes.isEmpty()) {
            Log.d(TAG, "No episodes available");
            return;
        }

        if (currentEpisode == null) {
            Log.d(TAG, "No current episode, cannot navigate to next");
            return;
        }

        int currentIndex = findEpisodeIndex(currentEpisode);

        Log.d(TAG, "Current index: " + currentIndex + ", episodes count: " + episodes.size());

        if (currentIndex >= 0 && currentIndex < episodes.size() - 1) {
            EpisodesListResponse.EpisodeItem nextEpisode = episodes.get(currentIndex + 1);
            Log.d(TAG, "Navigating to next episode: " + nextEpisode.getNumber());

            if (episodeSelectionCallback != null) {
                episodeSelectionCallback.onEpisodeSelected(nextEpisode, true);
            }
        } else {
            Log.d(TAG, "No next episode available");
        }
    }

    /**
     * Обновление видимости кнопок навигации по эпизодам
     */
    public void updateEpisodeNavigationButtonsVisibility() {
        Log.d(TAG, "updateEpisodeNavigationButtonsVisibility called");

        if (prevEpisodeButton == null || nextEpisodeButton == null) {
            Log.d(TAG, "Navigation buttons not initialized");
            return;
        }

        // Показываем кнопки только если меню эпизодов скрыто и есть эпизоды
        boolean shouldShow = !episodes.isEmpty();
        int visibility = shouldShow ? View.VISIBLE : View.GONE;

        // Проверяем, есть ли текущий эпизод
        boolean hasCurrentEpisode = currentEpisode != null;

        boolean isFirstEpisode = false;
        boolean isLastEpisode = false;

        if (hasCurrentEpisode && !episodes.isEmpty()) {
            int currentIndex = findEpisodeIndex(currentEpisode);
            if (currentIndex >= 0) {
                isFirstEpisode = (currentIndex == 0);
                isLastEpisode = (currentIndex == episodes.size() - 1);
            }
        }

        // Устанавливаем видимость
        prevEpisodeButton.setVisibility(visibility);
        nextEpisodeButton.setVisibility(visibility);

        // Активируем/деактивируем кнопки в зависимости от позиции
        prevEpisodeButton.setEnabled(!isFirstEpisode && shouldShow);
        nextEpisodeButton.setEnabled(!isLastEpisode && shouldShow);

        // Меняем прозрачность для неактивных кнопок
        float activeAlpha = 1.0f;
        float inactiveAlpha = 0.5f;

        prevEpisodeButton.setAlpha(isFirstEpisode || !shouldShow ? inactiveAlpha : activeAlpha);
        nextEpisodeButton.setAlpha(isLastEpisode || !shouldShow ? inactiveAlpha : activeAlpha);
    }

    /**
     * Полный сброс состояния эпизодов и закладки при переходе на другое аниме
     */
    @SuppressLint("NotifyDataSetChanged")
    public void resetForNewAnime() {
        currentEpisode = null;
        animeBookmark = null;
        episodes.clear();
        hasInitialScrolledLandscape = false;
        hasInitialScrolledPortrait = false;
        if (bookmarkManager != null) {
            bookmarkManager.clearAllMemoryCache();
        }
        safeRunOnUiThread(() -> {
            if (episodesAdapter != null) {
                episodesAdapter.setAnimeBookmark(null);
                episodesAdapter.setCurrentEpisode(null);
                episodesAdapter.notifyDataSetChanged();
            }
            if (portraitEpisodesAdapter != null) {
                portraitEpisodesAdapter.setAnimeBookmark(null);
                portraitEpisodesAdapter.setCurrentEpisode(null);
                portraitEpisodesAdapter.notifyDataSetChanged();
            }
            updateEpisodesCount();
            updateEpisodeNavigationButtonsVisibility();
            updatePortraitSearchVisibility();
        });
    }

    /**
     * Установка списка эпизодов вручную (например, для офлайн режима)
     */
    @SuppressLint("NotifyDataSetChanged")
    public void setEpisodes(List<EpisodesListResponse.EpisodeItem> newEpisodes) {
        hasInitialScrolledLandscape = false;
        hasInitialScrolledPortrait = false;
        episodes.clear();
        if (newEpisodes != null) {
            episodes.addAll(newEpisodes);
        }
        updateEpisodesRecyclerView();
        if (episodesAdapter != null) {
            episodesAdapter.notifyDataSetChanged();
        }
        if (portraitEpisodesAdapter != null) {
            portraitEpisodesAdapter.notifyDataSetChanged();
        }
        updateEpisodesCount();
        updateEpisodeNavigationButtonsVisibility();
        if (episodesMenuButton != null) {
            boolean hasEpisodes = !episodes.isEmpty();
            episodesMenuButton.setEnabled(hasEpisodes);
            episodesMenuButton.setAlpha(hasEpisodes ? 1.0f : 0.3f);
        }
    }

    /**
     * Загрузка эпизодов
     */
    @SuppressLint("NotifyDataSetChanged")
    public void loadEpisodes(String animeId) {
        hasInitialScrolledLandscape = false;
        hasInitialScrolledPortrait = false;
        Log.d(TAG, "Loading episodes for anime ID: " + animeId);

        apiService.fetchEpisodesList(animeId, new ApiService.EpisodesCallback() {
            @Override
            public void onEpisodesReceived(EpisodesListResponse response) {
                safeRunOnUiThread(() -> {
                    if (response != null && response.getData() != null) {
                        episodes.clear();
                        episodes.addAll(response.getData());

                        Log.d(TAG, "Episodes loaded: " + episodes.size());

                        updateEpisodesRecyclerView();
                        if (episodesAdapter != null) {
                            episodesAdapter.notifyDataSetChanged();
                        }
                        if (portraitEpisodesAdapter != null) {
                            portraitEpisodesAdapter.notifyDataSetChanged();
                        }
                        updateEpisodesCount();
                        updateEpisodeNavigationButtonsVisibility();

                        if (dataCallback != null) {
                            dataCallback.onEpisodesLoaded(episodes);
                        }
                    }
                });
            }

            @Override
            public void onError(String error) {
                safeRunOnUiThread(() -> {
                    Log.e(TAG, "Error loading episodes: " + error);

                    if (dataCallback != null) {
                        dataCallback.onEpisodesError(error);
                    }
                });
            }
        });
    }
    
    /**
     * Загружает эпизоды и закладку аниме
     * @param animeId ID аниме
     * @param mediaSlug Слаг медиа для получения закладки
     */
    public void loadEpisodesWithBookmark(String animeId, String mediaSlug) {
        Log.d(TAG, "Loading episodes and bookmark for anime ID: " + animeId + ", mediaSlug: " + mediaSlug);
        this.animeBookmark = null;

        // Загружаем эпизоды (Этап 1 критического пути запуска видео)
        loadEpisodes(animeId);

        // Загружаем закладку параллельно только если пользователь авторизован
        if (mediaSlug != null && !mediaSlug.isEmpty() && apiService != null && apiService.isAuthorized()) {
            bookmarkManager.fetchAnimeBookmark(mediaSlug, new BookmarkManager.AnimeBookmarkCallback() {
                @Override
                public void onBookmarkReceived(com.example.animelib.models.AnimeBookmarkResponse response) {
                    safeRunOnUiThread(() -> {
                        if (response != null && response.getData() != null) {
                            animeBookmark = response.getData();
                            Log.d(TAG, "Anime bookmark loaded: episode " + animeBookmark.getItemId() +
                                       ", progress: " + animeBookmark.getProgress());

                            // Обновляем RecyclerView с информацией о закладке
                            updateEpisodesRecyclerView();
                            if (bookmarkLoadedListener != null) {
                                bookmarkLoadedListener.onBookmarkLoaded(animeBookmark);
                            }
                        }
                    });
                }

                @Override
                public void onError(String error) {
                    Log.d(TAG, "Skipping/failed anime bookmark load: " + error);
                }
            });
        }
    }

    /**
     * Обновление RecyclerView эпизодов
     */
    public void updateEpisodesRecyclerView() {
        if (episodesRecyclerView != null) {
            Log.d(TAG, "Updating landscape episodes RecyclerView with current episode: " + 
                (currentEpisode != null ? currentEpisode.getNumber() + " (ID: " + currentEpisode.getId() + ")" : "null"));
            
            if (episodesAdapter == null) {
                episodesAdapter = new HorizontalEpisodesAdapter(episodes, currentEpisode, true, episode -> {
                    if (episodeSelectionCallback != null) {
                        episodeSelectionCallback.onEpisodeSelected(episode, true);
                    }
                    hideEpisodesMenu();
                });
                episodesAdapter.setBackdropBlurManager(backdropBlurManager);
                episodesRecyclerView.setAdapter(episodesAdapter);
            } else {
                episodesAdapter.setBackdropBlurManager(backdropBlurManager);
                episodesAdapter.setCurrentEpisode(currentEpisode);
            }
            
            episodesAdapter.setAnimeBookmark(animeBookmark);
            
            if (isEpisodesMenuVisible && currentEpisode != null) {
                scrollToCurrentEpisode();
            }
        }

        if (portraitEpisodesRecyclerView != null) {
            if (portraitEpisodesAdapter == null) {
                portraitEpisodesAdapter = new HorizontalEpisodesAdapter(episodes, currentEpisode, false, episode -> {
                    if (episodeSelectionCallback != null) {
                        episodeSelectionCallback.onEpisodeSelected(episode, true);
                    }
                });
                portraitEpisodesRecyclerView.setAdapter(portraitEpisodesAdapter);
            } else {
                portraitEpisodesAdapter.setCurrentEpisode(currentEpisode);
            }

            portraitEpisodesAdapter.setAnimeBookmark(animeBookmark);

            if (currentEpisode != null) {
                scrollToCurrentEpisode();
            }
        }

        updatePortraitSearchVisibility();
    }
    
    /**
     * Прокрутка к текущему эпизоду в списке (только при первоначальном входе в плеер/загрузке)
     */
    private void scrollToCurrentEpisode() {
        if ((episodesRecyclerView == null && portraitEpisodesRecyclerView == null) || currentEpisode == null || episodes.isEmpty()) {
            return;
        }
        
        int currentIndex = findEpisodeIndex(currentEpisode);

        if (currentIndex >= 0) {
            final int targetIndex = currentIndex;
            
            if (episodesRecyclerView != null && !hasInitialScrolledLandscape) {
                hasInitialScrolledLandscape = true;
                Log.d(TAG, "Initial scroll to current episode (landscape) at position: " + targetIndex);
                episodesRecyclerView.post(() -> {
                    if (episodesRecyclerView.getLayoutManager() instanceof LinearLayoutManager) {
                        ((LinearLayoutManager) episodesRecyclerView.getLayoutManager()).scrollToPositionWithOffset(targetIndex, 0);
                    } else {
                        episodesRecyclerView.scrollToPosition(targetIndex);
                    }
                });
            }

            if (portraitEpisodesRecyclerView != null && !hasInitialScrolledPortrait) {
                hasInitialScrolledPortrait = true;
                Log.d(TAG, "Initial scroll to current episode (portrait) at position: " + targetIndex);
                portraitEpisodesRecyclerView.post(() -> {
                    if (portraitEpisodesRecyclerView.getLayoutManager() instanceof LinearLayoutManager) {
                        ((LinearLayoutManager) portraitEpisodesRecyclerView.getLayoutManager()).scrollToPositionWithOffset(targetIndex, 0);
                    } else {
                        portraitEpisodesRecyclerView.scrollToPosition(targetIndex);
                    }
                });
            }
        }
    }

    /**
     * Обновление счетчика эпизодов
     */
    @SuppressLint("SetTextI18n")
    private void updateEpisodesCount() {
        if (episodesCountText != null) {
            episodesCountText.setText(episodes.size() + " эпизодов");
        }
    }

    /**
     * Установка текущего эпизода
     */
    public void setCurrentEpisode(EpisodesListResponse.EpisodeItem episode) {
        Log.d(TAG, "Setting current episode: " + (episode != null ? episode.getNumber() + " (ID: " + episode.getId() + ")" : "null"));
        this.currentEpisode = episode;
        
        // Обновляем UI на главном потоке
        safeRunOnUiThread(() -> {
                updateEpisodesRecyclerView();
                updateEpisodeNavigationButtonsVisibility();
            });
    }

    /**
     * Поиск и установка текущего эпизода по URL
     */
    public void findAndSetCurrentEpisodeFromUrl(String url) {
        if (url == null || episodes.isEmpty()) {
            Log.d(TAG, "URL is null or episodes list is empty");
            return;
        }

        Log.d(TAG, "Finding current episode from URL: " + url);

        // Извлекаем episode ID из URL (например, ?episode=133642)
        String episodeIdStr = null;
        if (url.contains("episode=")) {
            try {
                episodeIdStr = url.substring(url.indexOf("episode=") + 8);
                if (episodeIdStr.contains("&")) {
                    episodeIdStr = episodeIdStr.substring(0, episodeIdStr.indexOf("&"));
                }
                if (episodeIdStr.contains("#")) {
                    episodeIdStr = episodeIdStr.substring(0, episodeIdStr.indexOf("#"));
                }
            } catch (Exception e) {
                Log.e(TAG, "Error extracting episode ID from URL", e);
            }
        }

        if (episodeIdStr != null) {
            try {
                int episodeId = Integer.parseInt(episodeIdStr);
                Log.d(TAG, "Looking for episode with ID: " + episodeId);

                // Ищем эпизод по ID
                for (EpisodesListResponse.EpisodeItem episode : episodes) {
                    if (episode.getId() == episodeId) {
                        Log.d(TAG, "Found episode by ID: " + episode.getNumber());
                        setCurrentEpisode(episode);
                        return;
                    }
                }

                Log.d(TAG, "Episode with ID " + episodeId + " not found");
            } catch (NumberFormatException e) {
                Log.e(TAG, "Invalid episode ID format: " + episodeIdStr, e);
            }
        }

        // Если не нашли по ID, берем первый эпизод
        if (!episodes.isEmpty()) {
            Log.d(TAG, "Using first episode as fallback");
            setCurrentEpisode(episodes.get(0));
        }
    }

    /**
     * Получение текущего эпизода
     */
    public EpisodesListResponse.EpisodeItem getCurrentEpisode() {
        return currentEpisode;
    }
    
    private int findEpisodeIndex(EpisodesListResponse.EpisodeItem target) {
        if (target == null || episodes.isEmpty()) {
            return -1;
        }
        if (target.getId() > 0) {
            for (int i = 0; i < episodes.size(); i++) {
                EpisodesListResponse.EpisodeItem ep = episodes.get(i);
                if (ep != null && ep.getId() == target.getId()) {
                    return i;
                }
            }
        }
        if (target.getNumber() != null) {
            for (int i = 0; i < episodes.size(); i++) {
                EpisodesListResponse.EpisodeItem ep = episodes.get(i);
                if (ep != null && Objects.equals(ep.getNumber(), target.getNumber())) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * Получить следующий эпизод (без переключения)
     */
    public EpisodesListResponse.EpisodeItem getNextEpisode() {
        if (episodes == null || episodes.isEmpty() || currentEpisode == null) {
            return null;
        }
        
        int currentIndex = findEpisodeIndex(currentEpisode);
        
        if (currentIndex >= 0 && currentIndex < episodes.size() - 1) {
            return episodes.get(currentIndex + 1);
        }
        
        return null;
    }
    
    /**
     * Получает BookmarkManager
     */
    public BookmarkManager getBookmarkManager() {
        return bookmarkManager;
    }
    
    public interface OnBookmarkLoadedListener {
        void onBookmarkLoaded(com.example.animelib.models.AnimeBookmarkResponse.BookmarkData bookmarkData);
    }

    private OnBookmarkLoadedListener bookmarkLoadedListener;

    public void setOnBookmarkLoadedListener(OnBookmarkLoadedListener listener) {
        this.bookmarkLoadedListener = listener;
    }

    public com.example.animelib.models.AnimeBookmarkResponse.BookmarkData getAnimeBookmark() {
        return animeBookmark;
    }

    /**
     * Обновляет закладку в адаптере
     */
    public void updateBookmarkInAdapter(com.example.animelib.models.AnimeBookmarkResponse.BookmarkData bookmark) {
        animeBookmark = bookmark;
        if (episodesAdapter != null) {
            episodesAdapter.setAnimeBookmark(bookmark);
        }
        if (portraitEpisodesAdapter != null) {
            portraitEpisodesAdapter.setAnimeBookmark(bookmark);
        }
        if (bookmarkLoadedListener != null) {
            bookmarkLoadedListener.onBookmarkLoaded(bookmark);
        }
    }

    /**
     * Получение списка эпизодов
     */
    public List<EpisodesListResponse.EpisodeItem> getEpisodes() {
        return episodes;
    }

    /**
     * Проверка видимости меню эпизодов
     */
    public boolean isEpisodesMenuVisible() {
        return isEpisodesMenuVisible;
    }
    
    /**
     * Сбрасывает позицию контроллера (используется при конфликтах со связанными тайтлами)
     */
    public void resetControllerPosition() {
        isVerticalDragging = false;
        ++episodesTransitionGen;
        endEpisodesTransition(-1);
        closeLandscapeSearch(true);
        if (playersControlBar != null) {
            playersControlBar.animate().cancel();
            playersControlBar.setTranslationY(0f);
        }
        View targetView = getLandscapeEpisodesView();
        if (targetView != null) {
            targetView.animate().cancel();
            targetView.setAlpha(1f);
            targetView.setScaleX(1f);
            targetView.setScaleY(1f);
            targetView.setVisibility(isPortrait() ? View.GONE : View.INVISIBLE);
        }
        if (episodesRecyclerView != null) {
            episodesRecyclerView.animate().cancel();
            episodesRecyclerView.setVisibility(View.GONE);
        }
        isEpisodesMenuVisible = false;
    }

    /**
     * Синхронно сбрасывает состояние карусели эпизодов и отменяет отложенные анимации при смене ориентации / выходе из PiP.
     */
    public void forceResetForOrientation(boolean isPortrait) {
        isVerticalDragging = false;
        isEpisodesMenuVisible = false;
        ++episodesTransitionGen;
        endEpisodesTransition(-1);
        closeLandscapeSearch(true);

        if (playersControlBar != null) {
            playersControlBar.animate().cancel();
            playersControlBar.setTranslationY(isPortrait ? 0f : totalOffsetPx);
        }

        View targetView = getLandscapeEpisodesView();
        if (targetView != null) {
            targetView.animate().cancel();
            targetView.setAlpha(1f);
            targetView.setScaleX(1f);
            targetView.setScaleY(1f);
            targetView.setVisibility(isPortrait ? View.GONE : View.INVISIBLE);
        }

        if (episodesRecyclerView != null) {
            episodesRecyclerView.animate().cancel();
            episodesRecyclerView.setAlpha(1f);
            episodesRecyclerView.setScaleX(1f);
            episodesRecyclerView.setScaleY(1f);
            episodesRecyclerView.setVisibility(isPortrait ? View.GONE : View.VISIBLE);
        }

        if (playerControlsCallback != null) {
            playerControlsCallback.onPlayerControlsAutoHideChanged(true);
        }
        updateEpisodeNavigationButtonsVisibility();
        if (visibilityCallback != null) {
            visibilityCallback.onEpisodesVisibilityChanged(false);
        }
    }

    /**
     * Скрытие всех UI элементов эпизодов (для PiP режима)
     */
    public void hideAllEpisodesUI() {
        closeLandscapeSearch(true);
        if (episodesRecyclerView != null) {
            episodesRecyclerView.setVisibility(View.GONE);
        }
        if (prevEpisodeButton != null) {
            prevEpisodeButton.setVisibility(View.GONE);
        }
        if (nextEpisodeButton != null) {
            nextEpisodeButton.setVisibility(View.GONE);
        }
    }

    /**
     * Скрытие UI элементов эпизодов для PiP режима (НЕ трогаем playersControlBar)
     */
    public void hideEpisodesUIForPiP() {
        closeLandscapeSearch(true);
        Log.d(TAG, "EpisodesManager: Hiding episodes UI for PiP (keeping playersControlBar)");
        if (prevEpisodeButton != null) {
            prevEpisodeButton.setVisibility(View.GONE);
        }
        if (nextEpisodeButton != null) {
            nextEpisodeButton.setVisibility(View.GONE);
        }
        // НЕ трогаем playersControlBar - оставляем его в текущей позиции
    }

    /**
     * Показ всех UI элементов эпизодов (выход из PiP режима)
     */
    public void showAllEpisodesUI() {
        updateEpisodeNavigationButtonsVisibility();
        // Меню эпизодов показывается только по запросу пользователя
    }

    /**
     * Установка callback для выбора эпизода
     */
    public void setEpisodeSelectionCallback(EpisodeSelectionCallback callback) {
        this.episodeSelectionCallback = callback;
    }

    /**
     * Установка callback для изменения видимости
     */
    public void setVisibilityCallback(EpisodesVisibilityCallback callback) {
        this.visibilityCallback = callback;
    }

    /**
     * Установка callback для данных
     */
    public void setDataCallback(EpisodesDataCallback callback) {
        this.dataCallback = callback;
    }

    /**
     * Установка callback для управления автоматическим скрытием плеера
     */
    public void setPlayerControlsCallback(PlayerControlsCallback callback) {
        this.playerControlsCallback = callback;
    }

    /**
     * Безопасно вызывает код в главном потоке
     */
    private void safeRunOnUiThread(Runnable runnable) {
        try {
            if (context instanceof android.app.Activity) {
                ((android.app.Activity) context).runOnUiThread(runnable);
            } else {
                runnable.run();
            }
        } catch (Exception e) {
            Log.e(TAG, "Error calling UI thread", e);
            // Fallback - вызываем в текущем потоке
            try {
                runnable.run();
            } catch (Exception ex) {
                Log.e(TAG, "Error in fallback callback", ex);
            }
        }
    }

    /**
     * Запрашивает высокую герцовку (ARR) на время жеста и доводки карусели эпизодов
     * без заморозки матового стекла и без отключения живого параллакса.
     */
    private int beginEpisodesTransition(boolean scheduleSafetyTimeout) {
        final int myGen = ++episodesTransitionGen;
        transitionHandler.removeCallbacks(resetTransitionSafetyRunnable);
        if (scheduleSafetyTimeout) {
            transitionHandler.postDelayed(resetTransitionSafetyRunnable, 700L);
        }
        if (!isEpisodesTransitionActive) {
            isEpisodesTransitionActive = true;
            View targetView = getLandscapeEpisodesView();
            com.example.animelib.managers.PlayerBackdropBlurManager.setPreferredHighFrameRate(playersControlBar, true);
            com.example.animelib.managers.PlayerBackdropBlurManager.setPreferredHighFrameRate(targetView, true);
        }
        return myGen;
    }

    /**
     * Возвращает стандартный ARR-режим после завершения доводки.
     */
    private void endEpisodesTransition(int expectedGen) {
        if (expectedGen != -1 && (expectedGen != episodesTransitionGen || isVerticalDragging)) {
            return;
        }
        transitionHandler.removeCallbacks(resetTransitionSafetyRunnable);
        if (!isEpisodesTransitionActive) {
            return;
        }
        isEpisodesTransitionActive = false;
        View targetView = getLandscapeEpisodesView();
        com.example.animelib.managers.PlayerBackdropBlurManager.setPreferredHighFrameRate(playersControlBar, false);
        com.example.animelib.managers.PlayerBackdropBlurManager.setPreferredHighFrameRate(targetView, false);
    }

    /**
     * Устанавливает прогресс drag (0.0 = закрыто, 1.0 = открыто)
     * Используется для плавного вытягивания панели во время жеста
     */
    public void setDragProgress(float progress) {
        if (isPortrait() || playersControlBar == null || episodesRecyclerView == null) return;

        // Ограничиваем progress от 0.0 до 1.0
        progress = Math.max(0f, Math.min(1f, progress));

        View targetView = getLandscapeEpisodesView();
        if (targetView == null) targetView = episodesRecyclerView;

        if (!isVerticalDragging) {
            isVerticalDragging = true;
            if (isLandscapeSearchActive()) {
                closeLandscapeSearch(true);
            }
            // Останавливаем текущие анимации только в начале жеста
            playersControlBar.animate().cancel();
            targetView.animate().cancel();
            // Держим контейнер VISIBLE на весь жест (alpha=0 при progress=0), чтобы не сбрасывать
            // аппаратный GPU-слой при касании нулевой отметки во время драга.
            if (targetView.getVisibility() != View.VISIBLE) {
                targetView.setVisibility(View.VISIBLE);
            }
            if (episodesRecyclerView.getVisibility() != View.VISIBLE) {
                episodesRecyclerView.setVisibility(View.VISIBLE);
            }
            beginEpisodesTransition(false);
        } else if (progress > 0f) {
            if (targetView.getVisibility() != View.VISIBLE) {
                targetView.setVisibility(View.VISIBLE);
            }
            if (episodesRecyclerView.getVisibility() != View.VISIBLE) {
                episodesRecyclerView.setVisibility(View.VISIBLE);
            }
        }

        // Вычисляем смещение:
        // progress = 0 (закрыто): translationY = totalOffsetPx (опущено вниз)
        // progress = 1 (открыто): translationY = 0 (на своей позиции)
        float translationY = Math.max(0f, Math.min(totalOffsetPx, totalOffsetPx * (1f - progress)));
        playersControlBar.setTranslationY(translationY);

        // Обновляем прозрачность и масштаб списка эпизодов
        targetView.setAlpha(progress);
        float scale = 0.95f + 0.05f * progress;
        targetView.setScaleX(scale);
        targetView.setScaleY(scale);
    }

    /**
     * Завершает drag жест с решением открыть или закрыть панель эпизодов
     */
    public void completeDrag(boolean shouldOpen) {
        isVerticalDragging = false;
        if (isPortrait() || playersControlBar == null || episodesRecyclerView == null) {
            endEpisodesTransition(-1);
            return;
        }

        View targetView = getLandscapeEpisodesView();
        if (targetView == null) targetView = episodesRecyclerView;

        // Отменяем текущие анимации
        playersControlBar.animate().cancel();
        targetView.animate().cancel();

        final int myGen = beginEpisodesTransition(true);
        
        if (shouldOpen) {
            // Открываем панель
            isEpisodesMenuVisible = true;
            
            // Отключаем автоматическое скрытие интерфейса плеера
            if (playerControlsCallback != null) {
                playerControlsCallback.onPlayerControlsAutoHideChanged(false);
            }
            
            // Показываем RecyclerView если скрыт
            targetView.setVisibility(View.VISIBLE);
            if (episodesRecyclerView != null) {
                episodesRecyclerView.setVisibility(View.VISIBLE);
            }
            
            // Анимация к открытому состоянию
            playersControlBar.animate()
                    .translationY(0f)
                    .setDuration(300)
                    .setInterpolator(new OvershootInterpolator(0.6f))
                    .withEndAction(() -> {
                        endEpisodesTransition(myGen);
                        if (visibilityCallback != null) {
                            visibilityCallback.onEpisodesVisibilityChanged(true);
                        }
                    })
                    .start();
            
            targetView.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(250)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
            
            updateEpisodeNavigationButtonsVisibility();
        } else {
            // Закрываем панель
            isEpisodesMenuVisible = false;
            
            // Включаем автоматическое скрытие интерфейса плеера
            if (playerControlsCallback != null) {
                playerControlsCallback.onPlayerControlsAutoHideChanged(true);
            }
            
            View finalTarget = targetView;
            // Анимация к закрытому состоянию
            targetView.animate()
                    .alpha(0f)
                    .scaleX(0.95f)
                    .scaleY(0.95f)
                    .setDuration(150)
                    .setInterpolator(new AccelerateInterpolator())
                    .withEndAction(() -> {
                        if (myGen == episodesTransitionGen && !isEpisodesMenuVisible && !isVerticalDragging && !isPortrait()) {
                            finalTarget.setVisibility(View.INVISIBLE);
                        }
                    })
                    .start();
            
            playersControlBar.animate()
                    .translationY(totalOffsetPx)
                    .setDuration(250)
                    .setInterpolator(new AnticipateInterpolator(1f))
                    .withEndAction(() -> {
                        endEpisodesTransition(myGen);
                        if (visibilityCallback != null) {
                            visibilityCallback.onEpisodesVisibilityChanged(false);
                        }
                    })
                    .start();
            
            updateEpisodeNavigationButtonsVisibility();
        }
    }
    
    /**
     * Обновляет состояние после drag без повторной анимации
     */
    public void updateDragState(boolean shouldOpen) {
        isVerticalDragging = false;
        if (isPortrait()) {
            endEpisodesTransition(-1);
            return;
        }
        Log.d(TAG, "Update episodes drag state: shouldOpen=" + shouldOpen);
        
        if (shouldOpen && !isEpisodesMenuVisible) {
            // Обновляем флаг и завершаем анимацию БЕЗ повторного запуска
            isEpisodesMenuVisible = true;
            
            // Отключаем автоскрытие контролов
            if (playerControlsCallback != null) {
                playerControlsCallback.onPlayerControlsAutoHideChanged(false);
            }
            
            // Уведомляем
            if (visibilityCallback != null) {
                visibilityCallback.onEpisodesVisibilityChanged(true);
            }
            
            updateEpisodeNavigationButtonsVisibility();
            
            View targetView = getLandscapeEpisodesView();
            if (targetView == null) targetView = episodesRecyclerView;

            // Завершаем анимацию до конечного состояния С АНИМАЦИЕЙ
            if (playersControlBar != null && targetView != null) {
                playersControlBar.animate().cancel();
                targetView.animate().cancel();
                final int myGen = beginEpisodesTransition(true);
                
                // Анимируем к конечным значениям
                playersControlBar.animate()
                    .translationY(0f)
                    .setDuration(200)
                    .setInterpolator(new DecelerateInterpolator())
                    .withEndAction(() -> endEpisodesTransition(myGen))
                    .start();
                
                targetView.setVisibility(View.VISIBLE);
                if (episodesRecyclerView != null) {
                    episodesRecyclerView.setVisibility(View.VISIBLE);
                }
                targetView.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(200)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
            } else {
                endEpisodesTransition(-1);
            }
        } else if (!shouldOpen && isEpisodesMenuVisible) {
            hideEpisodesMenu();
        } else {
            endEpisodesTransition(-1);
        }
    }
    
    /**
     * Очистка ресурсов
     */
    public void cleanup() {
        isVerticalDragging = false;
        endEpisodesTransition(-1);
        transitionHandler.removeCallbacksAndMessages(null);
        episodes.clear();
        currentEpisode = null;
        episodeSelectionCallback = null;
        visibilityCallback = null;
        dataCallback = null;
        playerControlsCallback = null;
        
        // Очищаем BookmarkManager
        if (bookmarkManager != null) {
            bookmarkManager.cleanup();
        }
    }
}
