package com.example.animelib.managers;

import android.annotation.SuppressLint;
import android.content.Context;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import androidx.annotation.OptIn;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.PlayerView;

import com.example.animelib.R;
import com.example.animelib.util.DesignTokens;
import com.example.animelib.util.GesturePlaqueAnimationHelper;

import java.util.Locale;

/**
 * Менеджер для управления жестами плеера.
 * Обеспечивает функциональность свайпа для перемотки и удержания для ускорения
 */
public class GesturesManager {
    private static final String TAG = "GesturesManager";
    private static final int DOUBLE_TAP_SKIP_SECONDS = 10;
    private static final long SKIP_INDICATOR_HIDE_DELAY_MS = 750L;
    private static final long MAX_TAP_DURATION_MS = 250L;
    
    // Контекст и зависимости
    private final Context context;
    private PlayerView playerView;
    private Player player;
    
    // UI компоненты
    private View holdSpeedToast;
    private android.widget.TextView holdSpeedToastTextView;
    private android.widget.ImageView holdSpeedIconView;
    private View seekPreviewText;
    private android.widget.TextView seekPreviewOffsetView;
    private android.widget.TextView seekPreviewTimeView;
    private android.widget.TextView seekPreviewDurationView;
    private android.widget.ImageView seekPreviewIconView;
    private View skipIndicatorLeft;
    private View skipIndicatorRight;
    private android.widget.TextView skipTextLeft;
    private android.widget.TextView skipTextRight;
    
    // Состояние жестов
    private boolean isSwipingSeek = false;
    private boolean isHoldToSpeed = false;
    private boolean isGestureCooldown = false;
    private boolean isHorizontalGestureActive = false; // Флаг для блокировки вертикальных жестов
    private float swipeStartX = 0f;
    private float swipeStartY = 0f;
    private int swipeTouchSlopPx = 0;
    
    // Переменные для hold-to-speed с регулировкой
    private long holdStartTime = 0L;
    private Runnable holdToSpeedRunnable = null;
    private float currentSpeedMultiplier = 1.0f;
    private boolean isSpeedAdjustmentMode = false;
    private float speedAdjustmentStartX = 0f;
    private float speedAdjustmentSensitivity = 0.5f; // Чувствительность регулировки скорости
    
    // Переменные для свайпа (как в оригинале)
    private float swipeAccumulatedDx = 0f;
    private long basePositionMs = 0L;
    private Float lastSwipeX = null;
    private long lastPreviewOffsetSec = Long.MIN_VALUE;
    private long lastPreviewPosSec = Long.MIN_VALUE;
    private long lastPreviewDurSec = Long.MIN_VALUE;
    
    // Переменные для edge swipes (строго в экранных raw-координатах, чтобы масштабирование playerContainer не вызывало дёрганье)
    private boolean isEdgeSwipe = false;
    private boolean isBlockedEdgeSwipe = false;
    private EdgeSwipeType currentEdgeSwipeType = EdgeSwipeType.NONE;
    private float swipeStartRawX = 0f;
    private float swipeStartRawY = 0f;
    private float edgeDragStartRawX = 0f;
    private float edgeDragStartRawY = 0f;
    private static final float EDGE_DRAG_THRESHOLD = 0.20f; // Порог для открытия панели (20%)
    private android.view.VelocityTracker velocityTracker = null;
    private int screenWidth = 0;
    private int screenHeight = 0;
    private static final int EDGE_SWIPE_THRESHOLD = 100; // dp для определения края экрана
    private static final int BOTTOM_ZONE_HEIGHT = 200; // dp для нижней зоны (над таймбаром)
    private static final int TOP_ZONE_HEIGHT = 200; // dp для верхней зоны (для закрытия эпизодов)
    private int edgeSwipeThresholdPx = 0;
    private int bottomZoneHeightPx = 0;
    private int topZoneHeightPx = 0;
    
    // Точный детектор двойного нажатия и накопительной серии перемотки (+10 -> +20 -> +30 ...)
    private int doubleTapSlopPx = 0;
    private int doubleTapTimeoutMs = 300;
    private boolean isTapCandidateValid = false;
    private boolean isPendingSkipTap = false;
    private boolean pendingSkipForward = false;
    private long currentDownTimeMs = 0L;
    private float currentDownX = 0f;
    private float currentDownY = 0f;
    private long lastCleanTapUpTimeMs = 0L;
    private float lastCleanTapX = 0f;
    private float lastCleanTapY = 0f;
    private boolean lastCleanTapForward = false;
    private boolean isSkipStreakActive = false;
    private boolean skipStreakForward = false;
    private int accumulatedSkipSeconds = 0;
    private Runnable hideLeftSkipRunnable;
    private Runnable hideRightSkipRunnable;
    
    // Callback интерфейсы (только для горизонтальных жестов и других не-вертикальных действий)
    public interface GestureCallback {
        void onSeekGesture(long seekPosition);
        void onSpeedChange(float speed);
        void updatePlayLoadingIndicator(int playbackState);
        void onCommentsSwipeFromRight(); // Свайп справа для комментариев
        void onPlayersSwipeFromRight(); // Свайп справа снизу для озвучек
        
        // Методы для drag-to-open панелей (только горизонтальные)
        void onCommentsDragProgress(float progress); // Прогресс вытягивания панели комментариев
        void onPlayersDragProgress(float progress); // Прогресс вытягивания панели озвучек
        void onPanelDragComplete(EdgeSwipeType type, boolean shouldOpen); // Завершение drag жеста

        // Прямой 1:1 пиксельный drag в экранных координатах (без округления до фиксированных 360dp)
        default boolean canStartEdgePanelDrag(EdgeSwipeType type) { return true; }
        default void onPanelDragStart(EdgeSwipeType type) {}
        default void onCommentsDragPx(float draggedLeftPx) {}
        default void onPlayersDragPx(float draggedLeftPx) {}
        default void onPanelDragRelease(EdgeSwipeType type, float draggedLeftPx, float xVelocityPxPerSec) {}
        default void onBlockedEdgeSwipe(EdgeSwipeType type) {}
        
        // Метод для двойного нажатия (длинная перемотка)
        void onDoubleTapSkip(boolean isForward, int skipDurationSeconds); // Двойное нажатия для длинной перемотки
        
        // УСТАРЕВШИЕ методы - оставлены для совместимости, но не используются
        // Вертикальные жесты теперь в VerticalGesturesManager
        @Deprecated default void onEpisodesSwipeUp() {}
        @Deprecated default void onEpisodesSwipeDown() {}
        @Deprecated default void onEpisodesDragProgress(float progress) {}
        @Deprecated default void onRelatedTitlesDragProgress(float progress) {}
        @Deprecated default boolean isEpisodesMenuVisible() { return false; }
        @Deprecated default boolean isRelatedTitlesMenuVisible() { return false; }
    }
    
    private GestureCallback gestureCallback;
    private VerticalGesturesManager verticalGesturesManager;
    
    /**
     * Конструктор GesturesManager
     * @param context Контекст приложения
     */
    public GesturesManager(Context context) {
        this.context = context;
        
        // Получаем минимальное расстояние для распознавания свайпа и двойного нажатия
        ViewConfiguration config = ViewConfiguration.get(context);
        swipeTouchSlopPx = config.getScaledTouchSlop();
        doubleTapSlopPx = config.getScaledDoubleTapSlop();
        doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout();
        
        // Конвертируем dp в пиксели для edge swipes
        float density = context.getResources().getDisplayMetrics().density;
        edgeSwipeThresholdPx = (int) (EDGE_SWIPE_THRESHOLD * density);
        bottomZoneHeightPx = (int) (BOTTOM_ZONE_HEIGHT * density);
        topZoneHeightPx = (int) (TOP_ZONE_HEIGHT * density);
        
        // Получаем размеры экрана
        screenWidth = context.getResources().getDisplayMetrics().widthPixels;
        screenHeight = context.getResources().getDisplayMetrics().heightPixels;
        
        Log.d(TAG, "GesturesManager initialized - touch slop: " + swipeTouchSlopPx + 
                ", edge threshold: " + edgeSwipeThresholdPx + 
                ", bottom zone: " + bottomZoneHeightPx + ", top zone: " + topZoneHeightPx +
                ", screen: " + screenWidth + "x" + screenHeight);
    }
    
    /**
     * Инициализация с UI компонентами
     * @param playerView PlayerView для обработки жестов
     * @param player ExoPlayer для управления воспроизведением
     * @param holdSpeedToast Toast для отображения ускорения
     * @param seekPreviewText TextView для отображения превью перемотки
     * @param skipIndicatorLeft Индикатор перемотки назад
     * @param skipIndicatorRight Индикатор перемотки вперед
     */
    public void initializeViews(PlayerView playerView, Player player, View holdSpeedToast, View seekPreviewText,
                                View skipIndicatorLeft, View skipIndicatorRight) {
        this.playerView = playerView;
        this.player = player;
        this.holdSpeedToast = holdSpeedToast;
        this.seekPreviewText = seekPreviewText;
        this.skipIndicatorLeft = skipIndicatorLeft;
        this.skipIndicatorRight = skipIndicatorRight;
        
        cacheHoldSpeedViews();
        cacheSeekPreviewViews();

        // Получаем TextView из индикаторов
        if (skipIndicatorLeft != null) {
            skipTextLeft = skipIndicatorLeft.findViewById(com.example.animelib.R.id.skipTextLeft);
        }
        if (skipIndicatorRight != null) {
            skipTextRight = skipIndicatorRight.findViewById(com.example.animelib.R.id.skipTextRight);
        }

        updateSkipDurationText(DOUBLE_TAP_SKIP_SECONDS);
        updateIndicatorSizesForPortrait(isPortraitMode);
        setupGestures();
    }

    private void cacheSeekPreviewViews() {
        if (seekPreviewText != null) {
            seekPreviewOffsetView = seekPreviewText.findViewById(com.example.animelib.R.id.seekPreviewOffset);
            seekPreviewTimeView = seekPreviewText.findViewById(com.example.animelib.R.id.seekPreviewTime);
            seekPreviewDurationView = seekPreviewText.findViewById(com.example.animelib.R.id.seekPreviewDuration);
            seekPreviewIconView = seekPreviewText.findViewById(com.example.animelib.R.id.seekPreviewIcon);
        } else {
            seekPreviewOffsetView = null;
            seekPreviewTimeView = null;
            seekPreviewDurationView = null;
            seekPreviewIconView = null;
        }
        resetSeekPreviewCache();
    }

    private void cacheHoldSpeedViews() {
        if (holdSpeedToast != null) {
            holdSpeedToastTextView = holdSpeedToast instanceof android.widget.TextView
                    ? (android.widget.TextView) holdSpeedToast
                    : holdSpeedToast.findViewById(com.example.animelib.R.id.holdSpeedToast);
            holdSpeedIconView = holdSpeedToast.findViewById(com.example.animelib.R.id.holdSpeedIcon);
        } else {
            holdSpeedToastTextView = null;
            holdSpeedIconView = null;
        }
    }

    private void resetSeekPreviewCache() {
        lastPreviewOffsetSec = Long.MIN_VALUE;
        lastPreviewPosSec = Long.MIN_VALUE;
        lastPreviewDurSec = Long.MIN_VALUE;
    }
    
    /**
     * Настройка всех жестов
     */
    @SuppressLint("ClickableViewAccessibility")
    private void setupGestures() {
        if (playerView == null) {
            Log.w(TAG, "PlayerView is null, cannot setup gestures");
            return;
        }

        setupCombinedGestures();

        Log.d(TAG, "Gestures setup completed");
    }
    
    private int getEffectiveWidth() {
        if (playerView != null && playerView.getWidth() > 0) {
            return playerView.getWidth();
        }
        return context.getResources().getDisplayMetrics().widthPixels;
    }

    private int getEffectiveScreenWidth() {
        if (playerView != null && playerView.getRootView() != null && playerView.getRootView().getWidth() > 0) {
            return playerView.getRootView().getWidth();
        }
        if (context != null) {
            return context.getResources().getDisplayMetrics().widthPixels;
        }
        return screenWidth;
    }

    private int getEffectiveScreenHeight() {
        if (playerView != null && playerView.getRootView() != null && playerView.getRootView().getHeight() > 0) {
            return playerView.getRootView().getHeight();
        }
        if (context != null) {
            return context.getResources().getDisplayMetrics().heightPixels;
        }
        return screenHeight;
    }

    private static void addRawMovementToVelocityTracker(android.view.VelocityTracker tracker, MotionEvent event) {
        if (tracker == null || event == null) return;
        MotionEvent rawEvent = MotionEvent.obtain(event);
        rawEvent.setLocation(event.getRawX(), event.getRawY());
        tracker.addMovement(rawEvent);
        rawEvent.recycle();
    }

    private void resetTapTracking() {
        isTapCandidateValid = false;
        isPendingSkipTap = false;
        lastCleanTapUpTimeMs = 0L;
    }

    private void hideOppositeSkipIndicator(boolean isForward) {
        View otherIndicator = isForward ? skipIndicatorLeft : skipIndicatorRight;
        if (otherIndicator == null) return;
        if (isForward) {
            if (hideLeftSkipRunnable != null) {
                otherIndicator.removeCallbacks(hideLeftSkipRunnable);
                hideLeftSkipRunnable = null;
            }
        } else {
            if (hideRightSkipRunnable != null) {
                otherIndicator.removeCallbacks(hideRightSkipRunnable);
                hideRightSkipRunnable = null;
            }
        }
        GesturePlaqueAnimationHelper.hide(otherIndicator);
    }

    private void resetSkipStreak(boolean hideIndicatorsImmediately) {
        isSkipStreakActive = false;
        accumulatedSkipSeconds = 0;
        if (skipIndicatorLeft != null) {
            if (hideLeftSkipRunnable != null) {
                skipIndicatorLeft.removeCallbacks(hideLeftSkipRunnable);
                hideLeftSkipRunnable = null;
            }
            if (hideIndicatorsImmediately) {
                GesturePlaqueAnimationHelper.hideImmediate(skipIndicatorLeft);
            }
        }
        if (skipIndicatorRight != null) {
            if (hideRightSkipRunnable != null) {
                skipIndicatorRight.removeCallbacks(hideRightSkipRunnable);
                hideRightSkipRunnable = null;
            }
            if (hideIndicatorsImmediately) {
                GesturePlaqueAnimationHelper.hideImmediate(skipIndicatorRight);
            }
        }
    }

    private boolean isWithinDoubleTapSlop(float x1, float y1, float x2, float y2) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        long maxDistSq = (long) doubleTapSlopPx * (long) doubleTapSlopPx;
        return (dx * dx + dy * dy) <= maxDistSq;
    }
    
    /**
     * Настройка объединенных жестов (swipe seek + hold to speed)
     */
    @SuppressLint({"ClickableViewAccessibility", "SetTextI18n"})
    private void setupCombinedGestures() {
        if (playerView == null) return;
        
        // Убираем OnLongClickListener - будем обрабатывать все через OnTouchListener
        playerView.setOnLongClickListener(null);
        
        // Setup combined touch listener for both swipe seek and hold-to-speed
        setupSwipeSeek();
    }
    
    /**
     * Настройка свайпа для перемотки (оригинальная реализация)
     */
    private boolean isScreenLocked = false;

    public void setScreenLocked(boolean locked) {
        this.isScreenLocked = locked;
        if (locked) {
            hideAllGesturesUI();
        }
    }

    public boolean isScreenLocked() {
        return isScreenLocked;
    }

    @OptIn(markerClass = UnstableApi.class)
    @SuppressLint({"ClickableViewAccessibility", "SetTextI18n"})
    private void setupSwipeSeek() {
        if (playerView == null) return;
        
        playerView.setOnTouchListener((v, event) -> {
            if (isScreenLocked || player == null) {
                resetTapTracking();
                return false;
            }

            if (event.getPointerCount() > 1 || event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
                resetTapTracking();
            }

            // ПРИОРИТЕТ 1: Вертикальные жесты (эпизоды, яркость и громкость) обрабатываются ПЕРВЫМИ
            // НО: блокируем если уже активен горизонтальный жест
            if (!isHorizontalGestureActive && verticalGesturesManager != null && verticalGesturesManager.onTouchEvent(event)) {
                Log.d(TAG, "Event handled by VerticalGesturesManager");
                resetTapTracking();
                return true;
            }

            // Если активен вертикальный жест, блокируем горизонтальные и тапы
            if (verticalGesturesManager != null && verticalGesturesManager.isDragging()) {
                resetTapTracking();
                return false;
            }

            // Если активен cooldown после жестов, не перехватываем события и сбрасываем историю тапов
            if (isGestureCooldown) {
                resetTapTracking();
                return false;
            }

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (velocityTracker == null) {
                        velocityTracker = android.view.VelocityTracker.obtain();
                    } else {
                        velocityTracker.clear();
                    }
                    addRawMovementToVelocityTracker(velocityTracker, event);

                    // Принудительно сбрасываем все состояния жестов
                    if (isHoldToSpeed && player != null) {
                        Log.d(TAG, "Force reset hold-to-speed on new touch");
                        resetHoldToSpeed();
                    }

                    // Инициализируем переменные для жестов
                    isSwipingSeek = false;
                    isEdgeSwipe = false;
                    isBlockedEdgeSwipe = false;
                    isHorizontalGestureActive = false; // Сбрасываем флаг блокировки
                    currentEdgeSwipeType = EdgeSwipeType.NONE;
                    isSpeedAdjustmentMode = false;
                    swipeAccumulatedDx = 0f;
                    basePositionMs = player.getCurrentPosition();
                    lastSwipeX = event.getX();
                    swipeStartX = event.getX();
                    swipeStartY = event.getY();
                    swipeStartRawX = event.getRawX();
                    swipeStartRawY = event.getRawY();
                    edgeDragStartRawX = swipeStartRawX;
                    edgeDragStartRawY = swipeStartRawY;
                    speedAdjustmentStartX = event.getX();
                    holdStartTime = System.currentTimeMillis();
                    currentSpeedMultiplier = 1.0f; // Сбрасываем скорость на 1.0x при новом касании

                    // Определяем, является ли касание кандидатом на двойной тап или продолжение серии перемотки
                    currentDownTimeMs = event.getEventTime();
                    currentDownX = event.getX();
                    currentDownY = event.getY();
                    isTapCandidateValid = (event.getPointerCount() == 1);

                    boolean isForwardSide = currentDownX >= (getEffectiveWidth() / 2f);
                    boolean continueActiveStreak = isSkipStreakActive && (isForwardSide == skipStreakForward);
                    boolean secondTapOfDoubleTap = !isSkipStreakActive
                            && lastCleanTapUpTimeMs > 0L
                            && (currentDownTimeMs - lastCleanTapUpTimeMs) <= doubleTapTimeoutMs
                            && (isForwardSide == lastCleanTapForward)
                            && isWithinDoubleTapSlop(lastCleanTapX, lastCleanTapY, currentDownX, currentDownY);

                    if (continueActiveStreak || secondTapOfDoubleTap) {
                        isPendingSkipTap = true;
                        pendingSkipForward = isForwardSide;
                    } else {
                        isPendingSkipTap = false;
                        if (isSkipStreakActive && isForwardSide != skipStreakForward) {
                            hideOppositeSkipIndicator(isForwardSide);
                            isSkipStreakActive = false;
                            accumulatedSkipSeconds = 0;
                        }
                    }

                    // Запускаем таймер для hold-to-speed
                    if (holdToSpeedRunnable != null) {
                        v.removeCallbacks(holdToSpeedRunnable);
                    }
                    holdToSpeedRunnable = () -> {
                        if (!isSwipingSeek && !isEdgeSwipe && !isBlockedEdgeSwipe && !isHoldToSpeed && player != null) {
                            Log.d(TAG, "Hold to speed activated");
                            activateHoldToSpeed();
                        }
                    };
                    v.postDelayed(holdToSpeedRunnable, 500); // 500ms для активации hold-to-speed

                    resetSeekPreviewCache();
                    return false; // НЕ перехватываем событие, позволяем контролам работать
                    
                case MotionEvent.ACTION_MOVE:
                    addRawMovementToVelocityTracker(velocityTracker, event);

                    float currentRawX = event.getRawX();
                    float currentRawY = event.getRawY();
                    float deltaRawX = currentRawX - swipeStartRawX;
                    float deltaRawY = currentRawY - swipeStartRawY;
                    float absDeltaRawX = Math.abs(deltaRawX);
                    float absDeltaRawY = Math.abs(deltaRawY);

                    if (isTapCandidateValid) {
                        float tapMoveDx = event.getX() - currentDownX;
                        float tapMoveDy = event.getY() - currentDownY;
                        if ((tapMoveDx * tapMoveDx + tapMoveDy * tapMoveDy) > (swipeTouchSlopPx * swipeTouchSlopPx)) {
                            isTapCandidateValid = false;
                            isPendingSkipTap = false;
                        }
                    }

                    // Проверяем edge swipe строго в экранных raw-координатах до трансформации playerContainer
                    if (!isEdgeSwipe && !isBlockedEdgeSwipe && !isSwipingSeek && !isHoldToSpeed
                            && !isPortraitMode
                            && isEdgeSwipeStart(swipeStartRawX)
                            && deltaRawX < -swipeTouchSlopPx
                            && absDeltaRawX > absDeltaRawY * 1.15f) {
                        EdgeSwipeType swipeType = detectEdgeSwipeType(swipeStartRawY);
                        if (swipeType != EdgeSwipeType.NONE) {
                            resetTapTracking();
                            if (holdToSpeedRunnable != null) {
                                v.removeCallbacks(holdToSpeedRunnable);
                                holdToSpeedRunnable = null;
                            }
                            if (isHoldToSpeed) {
                                resetHoldToSpeed();
                            }

                            android.view.ViewParent parent = v.getParent();
                            if (parent != null) {
                                parent.requestDisallowInterceptTouchEvent(true);
                            }

                            isHorizontalGestureActive = true;
                            currentEdgeSwipeType = swipeType;
                            // Якорим начало drag к точке пересечения touchSlop, чтобы панель пошла плавно с 0px
                            edgeDragStartRawX = currentRawX;
                            edgeDragStartRawY = currentRawY;

                            if (gestureCallback != null && !gestureCallback.canStartEdgePanelDrag(swipeType)) {
                                isBlockedEdgeSwipe = true;
                                return true;
                            }

                            isEdgeSwipe = true;
                            if (gestureCallback != null) {
                                gestureCallback.onPanelDragStart(swipeType);
                            }
                            updateEdgeDragPx(swipeType, 0f);
                            Log.d(TAG, "Edge drag started: " + swipeType + " at rawX=" + currentRawX);
                            return true;
                        }
                    }

                    if (isBlockedEdgeSwipe) {
                        return true;
                    }

                    // Обработка 1:1 drag для edge swipe строго по rawX
                    if (isEdgeSwipe && currentEdgeSwipeType != EdgeSwipeType.NONE) {
                        float draggedLeftPx = Math.max(0f, edgeDragStartRawX - currentRawX);
                        updateEdgeDragPx(currentEdgeSwipeType, draggedLeftPx);
                        return true;
                    }

                    float currentX = event.getX();
                    float currentY = event.getY();
                    float totalDx = Math.abs(currentX - swipeStartX);
                    float totalDy = Math.abs(currentY - swipeStartY);
                    boolean passedDeadZone = totalDx > swipeTouchSlopPx && totalDx > totalDy * 1.5f;

                    // Если есть движение, отменяем hold-to-speed
                    if (passedDeadZone && holdToSpeedRunnable != null) {
                        v.removeCallbacks(holdToSpeedRunnable);
                        holdToSpeedRunnable = null;
                    }

                    // Обработка регулировки скорости при активном hold-to-speed
                    // НЕ обрабатываем если уже начался edge swipe
                    if (isHoldToSpeed && !isEdgeSwipe) {
                        handleSpeedAdjustment(currentX);
                        return true;
                    }

                    if (!isSwipingSeek && !isEdgeSwipe) {
                        if (passedDeadZone) {
                            resetTapTracking();
                            isSwipingSeek = true; // Устанавливаем сразу без задержки
                            isHorizontalGestureActive = true; // Блокируем вертикальные жесты
                            // блокируем перехват родителями (ViewPager и т.п.)
                            android.view.ViewParent p = v.getParent();
                            if (p != null) p.requestDisallowInterceptTouchEvent(true);
                            // показать превью с единой анимацией
                            if (seekPreviewText != null) {
                                updateSeekPreviewText(0, basePositionMs, player != null ? player.getDuration() : 0);
                                GesturePlaqueAnimationHelper.show(seekPreviewText);
                            }
                            if (gestureCallback != null && player != null) {
                                gestureCallback.updatePlayLoadingIndicator(player.getPlaybackState());
                            }
                            
                            // Показываем контролы при начале свайпа
                            if (playerView != null) {
                                playerView.showController();
                            }
                            
                            Log.d(TAG, "Swipe seek started - blocking vertical gestures");
                            return true;
                        } else {
                            return false; // НЕ перехватываем событие для обычных касаний
                        }
                    }

                    // уже в режиме свайпа — накапливаем дельту
                    if (lastSwipeX == null) lastSwipeX = currentX;
                    float delta = currentX - lastSwipeX;
                    lastSwipeX = currentX;
                    swipeAccumulatedDx += delta;
                    long offsetSec = Math.round(swipeAccumulatedDx / 12f);
                    if (offsetSec != lastPreviewOffsetSec) {
                        long offsetMs = offsetSec * 1000L;
                        long dragNewPos = Math.max(0, basePositionMs + offsetMs);
                        long dragDur = player != null ? player.getDuration() : 0;
                        if (dragDur > 0) dragNewPos = Math.min(dragNewPos, dragDur);

                        updateSeekPreviewText(offsetSec, dragNewPos, dragDur);
                        if (gestureCallback != null && player != null) {
                            gestureCallback.updatePlayLoadingIndicator(player.getPlaybackState());
                        }
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    float xVel = 0f;
                    if (velocityTracker != null) {
                        addRawMovementToVelocityTracker(velocityTracker, event);
                        velocityTracker.computeCurrentVelocity(1000);
                        xVel = event.getActionMasked() == MotionEvent.ACTION_CANCEL ? 0f : velocityTracker.getXVelocity();
                        velocityTracker.recycle();
                        velocityTracker = null;
                    }

                    // Отменяем таймер hold-to-speed
                    if (holdToSpeedRunnable != null) {
                        v.removeCallbacks(holdToSpeedRunnable);
                        holdToSpeedRunnable = null;
                    }
                    
                    // Плавно скрываем seek preview если он видим
                    if (seekPreviewText != null && seekPreviewText.getVisibility() == View.VISIBLE) {
                        GesturePlaqueAnimationHelper.hide(seekPreviewText);
                    }
                    
                    boolean handledGesture = false;
                    
                    // Handle swipe seek completion
                    if (isSwipingSeek) {
                        long finalOffsetMs = Math.round(swipeAccumulatedDx / 12f) * 1000L;
                        long newPos = Math.max(0, basePositionMs + finalOffsetMs);
                        long dur = player.getDuration();
                        if (dur > 0) newPos = Math.min(newPos, dur);
                        player.seekTo(newPos);
                        if (gestureCallback != null) {
                            gestureCallback.onSeekGesture(newPos);
                        }
                        Log.d(TAG, "Seek completed: " + finalOffsetMs + "ms");
                        
                        if (playerView != null) {
                            playerView.showController();
                        }
                        activateGestureCooldown();
                        handledGesture = true;
                    }
                    
                    // Handle hold-to-speed release
                    if (isHoldToSpeed) {
                        Log.d(TAG, "Hold to speed deactivated");
                        resetHoldToSpeed();
                        if (playerView != null) {
                            playerView.showController();
                        }
                        activateGestureCooldown();
                        handledGesture = true;
                    }

                    if (isBlockedEdgeSwipe && currentEdgeSwipeType != EdgeSwipeType.NONE) {
                        float leftPx = Math.max(0f, edgeDragStartRawX - event.getRawX());
                        if (event.getActionMasked() == MotionEvent.ACTION_UP
                                && gestureCallback != null
                                && (leftPx > swipeTouchSlopPx || xVel < -300f)) {
                            gestureCallback.onBlockedEdgeSwipe(currentEdgeSwipeType);
                        }
                        handledGesture = true;
                    } else if (isEdgeSwipe && currentEdgeSwipeType != EdgeSwipeType.NONE) {
                        float draggedLeftPx = Math.max(0f, edgeDragStartRawX - event.getRawX());
                        float finalProgress = calculateEdgeDragProgress(currentEdgeSwipeType, draggedLeftPx);
                        boolean shouldOpen = com.example.animelib.ui.views.DraggableSidePanel.shouldOpenPanelOnRelease(finalProgress, xVel);

                        Log.d(TAG, "Edge drag completed: " + currentEdgeSwipeType +
                              ", leftPx=" + draggedLeftPx + ", xVel=" + xVel + ", shouldOpen=" + shouldOpen);

                        if (gestureCallback != null) {
                            gestureCallback.onPanelDragRelease(currentEdgeSwipeType, draggedLeftPx, xVel);
                            gestureCallback.onPanelDragComplete(currentEdgeSwipeType, shouldOpen);
                        }

                        handledGesture = true;
                    }
                    
                    // Обрабатываем двойной тап / продолжение серии перемотки только если это чистый короткий тап
                    if (handledGesture || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                        resetTapTracking();
                    } else {
                        long tapDurationMs = event.getEventTime() - currentDownTimeMs;
                        boolean cleanTap = isTapCandidateValid && tapDurationMs >= 0L && tapDurationMs <= MAX_TAP_DURATION_MS;
                        boolean shouldSkip = cleanTap && isPendingSkipTap;
                        boolean skipForward = pendingSkipForward;
                        isTapCandidateValid = false;
                        isPendingSkipTap = false;

                        if (shouldSkip) {
                            lastCleanTapUpTimeMs = 0L;
                            if (showSkipIndicator(skipForward)) {
                                v.setPressed(false);
                                handledGesture = true;
                            }
                        } else if (cleanTap) {
                            lastCleanTapUpTimeMs = event.getEventTime();
                            lastCleanTapX = currentDownX;
                            lastCleanTapY = currentDownY;
                            lastCleanTapForward = currentDownX >= (getEffectiveWidth() / 2f);
                        } else {
                            lastCleanTapUpTimeMs = 0L;
                        }
                    }

                    // Сбрасываем состояние
                    isSwipingSeek = false;
                    isEdgeSwipe = false;
                    isBlockedEdgeSwipe = false;
                    isHorizontalGestureActive = false; // Разблокируем вертикальные жесты
                    currentEdgeSwipeType = EdgeSwipeType.NONE;
                    swipeAccumulatedDx = 0f;
                    lastSwipeX = null;

                    return handledGesture;
            }
            return false;
        });
    }
    
    /**
     * Типы edge swipes (только горизонтальные - вертикальные в VerticalGesturesManager)
     */
    public enum EdgeSwipeType {
        NONE,
        COMMENTS_RIGHT,     // Свайп справа сверху для комментариев
        PLAYERS_RIGHT       // Свайп справа снизу для озвучек
    }
    
    /**
     * Проверяет, начался ли жест с правого края экрана (в экранных raw-координатах)
     */
    private boolean isEdgeSwipeStart(float rawX) {
        return rawX > (getEffectiveScreenWidth() - edgeSwipeThresholdPx);
    }
    
    /**
     * Определяет тип правой боковой панели по вертикальной позиции старта касания
     */
    private EdgeSwipeType detectEdgeSwipeType(float startRawY) {
        if (isPortraitMode) {
            return EdgeSwipeType.NONE;
        }
        int effHeight = getEffectiveScreenHeight();
        boolean isTopHalf = startRawY < (effHeight / 2f);
        return isTopHalf ? EdgeSwipeType.COMMENTS_RIGHT : EdgeSwipeType.PLAYERS_RIGHT;
    }

    private float calculateEdgeDragProgress(EdgeSwipeType swipeType, float draggedLeftPx) {
        if (swipeType == EdgeSwipeType.NONE) return 0f;
        float density = context != null ? context.getResources().getDisplayMetrics().density : 1f;
        float fallbackWidthPx = 360f * density;
        return Math.max(0f, Math.min(1f, draggedLeftPx / fallbackWidthPx));
    }

    private void updateEdgeDragPx(EdgeSwipeType swipeType, float draggedLeftPx) {
        if (gestureCallback == null) return;
        float fallbackProgress = calculateEdgeDragProgress(swipeType, draggedLeftPx);
        switch (swipeType) {
            case COMMENTS_RIGHT:
                gestureCallback.onCommentsDragPx(draggedLeftPx);
                gestureCallback.onCommentsDragProgress(fallbackProgress);
                break;
            case PLAYERS_RIGHT:
                gestureCallback.onPlayersDragPx(draggedLeftPx);
                gestureCallback.onPlayersDragProgress(fallbackProgress);
                break;
            case NONE:
                break;
        }
    }
    
    /**
     * Активирует режим ускорения с начальной скоростью 2x
     */
    private void activateHoldToSpeed() {
        resetTapTracking();
        isHoldToSpeed = true;
        isHorizontalGestureActive = true; // Блокируем вертикальные жесты
        currentSpeedMultiplier = 2.0f;
        
        // Set playback speed to 2x
        if (player != null) {
            player.setPlaybackSpeed(currentSpeedMultiplier);
        }
        
        // Обновляем текст в toast и показываем с единой анимацией
        updateSpeedToast();
        if (holdSpeedIconView != null) {
            android.view.animation.AlphaAnimation blink = new android.view.animation.AlphaAnimation(1.0f, 0.25f);
            blink.setDuration(400);
            blink.setRepeatCount(android.view.animation.Animation.INFINITE);
            blink.setRepeatMode(android.view.animation.Animation.REVERSE);
            holdSpeedIconView.startAnimation(blink);
        }
        GesturePlaqueAnimationHelper.show(holdSpeedToast);
        
        // Notify callback about speed change
        if (gestureCallback != null) {
            gestureCallback.onSpeedChange(currentSpeedMultiplier);
        }
        
        Log.d(TAG, "Hold to speed activated with speed: " + currentSpeedMultiplier + " - blocking vertical gestures");
    }
    
    /**
     * Сбрасывает режим ускорения
     */
    private void resetHoldToSpeed() {
        isHoldToSpeed = false;
        isSpeedAdjustmentMode = false;
        currentSpeedMultiplier = 1.0f;
        
        // Reset to normal speed
        if (player != null) {
            player.setPlaybackSpeed(1.0f);
        }
        
        // Hide speed toast with unified animation
        if (holdSpeedIconView != null) {
            holdSpeedIconView.clearAnimation();
        }
        GesturePlaqueAnimationHelper.hide(holdSpeedToast);
        
        // Notify callback about speed reset
        if (gestureCallback != null) {
            gestureCallback.onSpeedChange(1.0f);
        }
        
        if (gestureCallback != null && player != null) {
            gestureCallback.updatePlayLoadingIndicator(player.getPlaybackState());
        }
        
        Log.d(TAG, "Hold to speed reset to 1.0x");
    }
    
    /**
     * Обрабатывает регулировку скорости движением влево/вправо
     */
    private void handleSpeedAdjustment(float currentX) {
        if (!isSpeedAdjustmentMode) {
            // Активируем режим регулировки скорости при первом движении
            isSpeedAdjustmentMode = true;
            speedAdjustmentStartX = currentX;
            Log.d(TAG, "Speed adjustment mode activated");
            return;
        }
        
        // Вычисляем изменение позиции
        float deltaX = currentX - speedAdjustmentStartX;
        
        // Вычисляем новую скорость на основе движения
        // Движение вправо = увеличение скорости, влево = уменьшение
        float speedChange = deltaX * speedAdjustmentSensitivity / 100f; // Чувствительность
        float newSpeed = Math.max(0.25f, Math.min(4.0f, 2.0f + speedChange)); // Ограничиваем от 0.25x до 4x
        
        // Обновляем скорость только если она изменилась значительно
        if (Math.abs(newSpeed - currentSpeedMultiplier) > 0.1f) {
            currentSpeedMultiplier = newSpeed;
            
            // Применяем новую скорость
            if (player != null) {
                player.setPlaybackSpeed(currentSpeedMultiplier);
            }
            
            // Обновляем toast с новой скоростью
            updateSpeedToast();
            
            // Notify callback about speed change
            if (gestureCallback != null) {
                gestureCallback.onSpeedChange(currentSpeedMultiplier);
            }
            
            Log.d(TAG, "Speed adjusted to: " + currentSpeedMultiplier + "x (deltaX: " + deltaX + ")");
        }
    }
    
    /**
     * Обновляет отображение скорости в toast
     */
    private void updateSpeedToast() {
        if (holdSpeedToastTextView != null) {
            @SuppressLint("DefaultLocale")
            String speedText = String.format(Locale.US, "%.1f", currentSpeedMultiplier) + "x";
            holdSpeedToastTextView.setText(speedText);
        }
    }

    private void updateSeekPreviewText(long offsetSec, long currentPosMs, long totalDurationMs) {
        if (seekPreviewText == null) return;

        long posSec = Math.max(0L, currentPosMs) / 1000L;
        long durSec = Math.max(0L, totalDurationMs) / 1000L;

        boolean offsetChanged = (offsetSec != lastPreviewOffsetSec);
        boolean posChanged = (posSec != lastPreviewPosSec);
        boolean durChanged = (durSec != lastPreviewDurSec);
        if (!offsetChanged && !posChanged && !durChanged) {
            return;
        }

        lastPreviewOffsetSec = offsetSec;
        lastPreviewPosSec = posSec;
        lastPreviewDurSec = durSec;

        if (seekPreviewOffsetView != null && seekPreviewTimeView != null && seekPreviewDurationView != null) {
            if (offsetChanged) {
                seekPreviewOffsetView.setText((offsetSec >= 0 ? "+" : "") + offsetSec + " сек");
                if (seekPreviewIconView != null) {
                    float targetRotation = offsetSec >= 0 ? 0f : 180f;
                    if (seekPreviewIconView.getRotation() != targetRotation) {
                        seekPreviewIconView.setRotation(targetRotation);
                    }
                }
            }
            if (posChanged) {
                seekPreviewTimeView.setText(com.example.animelib.api.ApiService.formatTimecode(currentPosMs));
            }
            if (durChanged) {
                seekPreviewDurationView.setText(" / " + com.example.animelib.api.ApiService.formatTimecode(totalDurationMs));
            }
        } else if (seekPreviewText instanceof android.widget.TextView) {
            String currentFormatted = com.example.animelib.api.ApiService.formatTimecode(currentPosMs);
            String durationFormatted = com.example.animelib.api.ApiService.formatTimecode(totalDurationMs);
            String previewText = (offsetSec >= 0 ? "+" : "") + offsetSec + " [" + currentFormatted + " / " + durationFormatted + "]";
            ((android.widget.TextView) seekPreviewText).setText(previewText);
        }
    }
    
    /**
     * Запускает перемотку с пульта TV с тем же анимированным индикатором накопления секунд.
     */
    public void triggerSkipFromRemote(boolean isForward) {
        showSkipIndicator(isForward);
    }

    /**
     * Показывает индикатор перемотки с накоплением секунд за серию нажатий и выполняет перемотку.
     * @param isForward true - вперед, false - назад
     * @return true если перемотка была выполнена и индикатор показан
     */
    private boolean showSkipIndicator(boolean isForward) {
        if (player == null
                || gestureCallback == null
                || player.getPlaybackState() == Player.STATE_IDLE
                || !player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
            Log.d(TAG, "Skip ignored - player is not ready/seekable");
            resetSkipStreak(false);
            return false;
        }

        View indicator = isForward ? skipIndicatorRight : skipIndicatorLeft;
        android.widget.TextView textView = isForward ? skipTextRight : skipTextLeft;

        if (indicator == null) {
            Log.w(TAG, "Skip indicator is null");
            return false;
        }

        if (!isSkipStreakActive || skipStreakForward != isForward) {
            hideOppositeSkipIndicator(isForward);
            accumulatedSkipSeconds = DOUBLE_TAP_SKIP_SECONDS;
        } else {
            accumulatedSkipSeconds += DOUBLE_TAP_SKIP_SECONDS;
        }
        isSkipStreakActive = true;
        skipStreakForward = isForward;

        if (textView != null) {
            textView.setText((isForward ? "+" : "-") + accumulatedSkipSeconds + " сек");
            if (accumulatedSkipSeconds > DOUBLE_TAP_SKIP_SECONDS) {
                textView.animate().cancel();
                textView.setScaleX(1.08f);
                textView.setScaleY(1.08f);
                textView.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .setDuration(120)
                        .start();
            }
        }

        gestureCallback.onDoubleTapSkip(isForward, DOUBLE_TAP_SKIP_SECONDS);

        if (isForward) {
            if (hideRightSkipRunnable != null) {
                indicator.removeCallbacks(hideRightSkipRunnable);
            }
            hideRightSkipRunnable = () -> {
                if (isSkipStreakActive && skipStreakForward) {
                    isSkipStreakActive = false;
                    accumulatedSkipSeconds = 0;
                }
                GesturePlaqueAnimationHelper.hide(indicator);
            };
            GesturePlaqueAnimationHelper.show(indicator);
            indicator.postDelayed(hideRightSkipRunnable, SKIP_INDICATOR_HIDE_DELAY_MS);
        } else {
            if (hideLeftSkipRunnable != null) {
                indicator.removeCallbacks(hideLeftSkipRunnable);
            }
            hideLeftSkipRunnable = () -> {
                if (isSkipStreakActive && !skipStreakForward) {
                    isSkipStreakActive = false;
                    accumulatedSkipSeconds = 0;
                }
                GesturePlaqueAnimationHelper.hide(indicator);
            };
            GesturePlaqueAnimationHelper.show(indicator);
            indicator.postDelayed(hideLeftSkipRunnable, SKIP_INDICATOR_HIDE_DELAY_MS);
        }

        Log.d(TAG, "Skip indicator shown: " + (isForward ? "+" : "-") + accumulatedSkipSeconds + "s");
        return true;
    }
    
    /**
     * Обновляет текст в skip индикаторах
     * @param skipDurationSeconds Длительность перемотки в секундах
     */
    public void updateSkipDurationText(int skipDurationSeconds) {
        if (skipTextLeft != null) {
            skipTextLeft.setText("-" + skipDurationSeconds + " сек");
        }
        if (skipTextRight != null) {
            skipTextRight.setText("+" + skipDurationSeconds + " сек");
        }
        Log.d(TAG, "Skip duration text updated: " + skipDurationSeconds + " seconds");
    }
    
    // handleSeekSwipe logic is now integrated into setupSwipeSeek
    
    // setupHoldToSpeed logic is now integrated into setupCombinedGestures
    
    /**
     * Обновление ссылки на плеер
     * @param player Новый экземпляр плеера
     */
    public void updatePlayer(Player player) {
        // Принудительно сбрасываем hold-to-speed и серию перемотки при смене плеера
        if (isHoldToSpeed && this.player != null) {
            Log.d(TAG, "Resetting hold-to-speed on player update");
            resetHoldToSpeed();
        }
        resetTapTracking();
        resetSkipStreak(true);

        this.player = player;
        Log.d(TAG, "Player updated");
    }
    
    /**
     * Обновление ссылки на PlayerView
     * @param playerView Новый экземпляр PlayerView
     */
    public void updatePlayerView(PlayerView playerView) {
        // Принудительно сбрасываем hold-to-speed при смене PlayerView
        if (isHoldToSpeed && player != null) {
            Log.d(TAG, "Resetting hold-to-speed on PlayerView update");
            resetHoldToSpeed();
        }
        
        this.playerView = playerView;
        setupCombinedGestures(); // Re-setup gestures with new PlayerView
        Log.d(TAG, "PlayerView updated and gestures re-setup");
    }
    
    /**
     * Активирует cooldown для восстановления кликабельности контролов
     */
    private void activateGestureCooldown() {
        isGestureCooldown = true;
        Log.d(TAG, "Gesture cooldown activated");
        
        // Отключаем cooldown через 300мс
        if (playerView != null) {
            playerView.postDelayed(() -> {
                isGestureCooldown = false;
                Log.d(TAG, "Gesture cooldown deactivated");
            }, 300);
        }
    }
    
    /**
     * Проверка, выполняется ли свайп для перемотки
     * @return true если выполняется свайп
     */
    public boolean isSwipingSeek() {
        return isSwipingSeek;
    }
    
    /**
     * Проверка, активно ли ускорение удержанием
     * @return true если активно ускорение
     */
    public boolean isHoldToSpeed() {
        return isHoldToSpeed;
    }
    
    /**
     * Проверка, активен ли любой горизонтальный жест
     * @return true если активен горизонтальный жест (seek, edge swipe, hold-to-speed)
     */
    public boolean isHorizontalGestureActive() {
        return isHorizontalGestureActive || isSwipingSeek || isHoldToSpeed || isEdgeSwipe;
    }
    
    /**
     * Принудительная остановка всех жестов
     */
    public void stopAllGestures() {
        Log.d(TAG, "Stopping all gestures");
        
        isSwipingSeek = false;
        isEdgeSwipe = false;
        isBlockedEdgeSwipe = false;
        isHorizontalGestureActive = false; // Разблокируем вертикальные жесты
        isGestureCooldown = false; // Сбрасываем cooldown
        currentEdgeSwipeType = EdgeSwipeType.NONE;
        resetTapTracking();
        resetSkipStreak(false);
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
        
        // Принудительно отменяем таймер
        if (holdToSpeedRunnable != null && playerView != null) {
            playerView.removeCallbacks(holdToSpeedRunnable);
            holdToSpeedRunnable = null;
        }
        
        // Принудительно скрываем seek preview
        GesturePlaqueAnimationHelper.hideImmediate(seekPreviewText);
        
        // Принудительно сбрасываем hold-to-speed
        if (isHoldToSpeed && player != null) {
            Log.d(TAG, "Force stopping hold-to-speed");
            resetHoldToSpeed();
        }
        
        // Re-setup gestures to restore normal functionality
        setupCombinedGestures();
    }
    
    /**
     * Скрытие всех UI элементов жестов (для PiP режима)
     */
    public void hideAllGesturesUI() {
        // Принудительно сбрасываем hold-to-speed
        if (isHoldToSpeed && player != null) {
            Log.d(TAG, "Force resetting hold-to-speed on UI hide");
            resetHoldToSpeed();
        }
        
        GesturePlaqueAnimationHelper.hideImmediate(holdSpeedToast);
        GesturePlaqueAnimationHelper.hideImmediate(seekPreviewText);
        
        // Скрываем skip индикаторы и сбрасываем серию
        resetTapTracking();
        resetSkipStreak(true);
        
        // Stop any active gestures
        stopAllGestures();
        
        Log.d(TAG, "All gestures UI hidden");
    }
    
    /**
     * Показ всех UI элементов жестов (выход из PiP режима)
     */
    public void showAllGesturesUI() {
        // Gestures are automatically restored when PlayerView is available
        setupCombinedGestures();
        
        Log.d(TAG, "All gestures UI shown");
    }
    
    // Getters and Setters
    public void setGestureCallback(GestureCallback callback) {
        this.gestureCallback = callback;
    }
    
    private boolean isPortraitMode = false;

    public void setVerticalGesturesManager(VerticalGesturesManager manager) {
        this.verticalGesturesManager = manager;
    }
    
    public void setPortraitMode(boolean isPortrait) {
        this.isPortraitMode = isPortrait;
        if (verticalGesturesManager != null) {
            verticalGesturesManager.setPortraitMode(isPortrait);
        }
        updateIndicatorSizesForPortrait(isPortrait);
    }

    private void updateIndicatorSizesForPortrait(boolean isPortrait) {
        if (context == null) return;
        float density = context.getResources().getDisplayMetrics().density;

        if (skipIndicatorLeft != null) {
            android.view.ViewGroup.LayoutParams lp = skipIndicatorLeft.getLayoutParams();
            if (lp instanceof android.widget.FrameLayout.LayoutParams) {
                android.widget.FrameLayout.LayoutParams params = (android.widget.FrameLayout.LayoutParams) lp;
                params.leftMargin = (int) ((isPortrait ? 32 : 130) * density);
                skipIndicatorLeft.setLayoutParams(params);
            }
            View iconLeft = skipIndicatorLeft.findViewById(com.example.animelib.R.id.skipIconLeft);
            if (iconLeft != null) {
                android.view.ViewGroup.LayoutParams iconParams = iconLeft.getLayoutParams();
                int iconSize = (int) ((isPortrait ? 38 : 64) * density);
                iconParams.width = iconSize;
                iconParams.height = iconSize;
                iconLeft.setLayoutParams(iconParams);
            }
            if (skipTextLeft != null) {
                skipTextLeft.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                        DesignTokens.dimen(context, isPortrait ? R.dimen.ds_text_micro : R.dimen.ds_text_body));
                int padH = DesignTokens.dimenPx(context, isPortrait ? R.dimen.ds_space_sm : R.dimen.ds_space_md);
                int padV = DesignTokens.dimenPx(context, isPortrait ? R.dimen.ds_space_xs : R.dimen.ds_space_xs_plus);
                skipTextLeft.setPadding(padH, padV, padH, padV);
            }
        }

        if (skipIndicatorRight != null) {
            android.view.ViewGroup.LayoutParams lp = skipIndicatorRight.getLayoutParams();
            if (lp instanceof android.widget.FrameLayout.LayoutParams) {
                android.widget.FrameLayout.LayoutParams params = (android.widget.FrameLayout.LayoutParams) lp;
                params.rightMargin = (int) ((isPortrait ? 32 : 130) * density);
                skipIndicatorRight.setLayoutParams(params);
            }
            View iconRight = skipIndicatorRight.findViewById(com.example.animelib.R.id.skipIconRight);
            if (iconRight != null) {
                android.view.ViewGroup.LayoutParams iconParams = iconRight.getLayoutParams();
                int iconSize = (int) ((isPortrait ? 38 : 64) * density);
                iconParams.width = iconSize;
                iconParams.height = iconSize;
                iconRight.setLayoutParams(iconParams);
            }
            if (skipTextRight != null) {
                skipTextRight.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                        DesignTokens.dimen(context, isPortrait ? R.dimen.ds_text_micro : R.dimen.ds_text_body));
                int padH = DesignTokens.dimenPx(context, isPortrait ? R.dimen.ds_space_sm : R.dimen.ds_space_md);
                int padV = DesignTokens.dimenPx(context, isPortrait ? R.dimen.ds_space_xs : R.dimen.ds_space_xs_plus);
                skipTextRight.setPadding(padH, padV, padH, padV);
            }
        }

        if (seekPreviewText != null) {
            android.view.ViewGroup.LayoutParams lp = seekPreviewText.getLayoutParams();
            if (lp instanceof android.widget.FrameLayout.LayoutParams) {
                android.widget.FrameLayout.LayoutParams params = (android.widget.FrameLayout.LayoutParams) lp;
                params.topMargin = (int) ((isPortrait ? 20 : 80) * density);
                seekPreviewText.setLayoutParams(params);
            }
            int padH = DesignTokens.dimenPx(context, isPortrait ? R.dimen.ds_space_sm : R.dimen.ds_space_lg);
            int padV = DesignTokens.dimenPx(context, isPortrait ? R.dimen.ds_space_xs : R.dimen.ds_space_sm);
            seekPreviewText.setPadding(padH, padV, padH, padV);

            float previewMainTextPx = DesignTokens.dimen(context, isPortrait ? R.dimen.ds_text_caption : R.dimen.ds_text_body_lg);
            if (seekPreviewOffsetView != null) seekPreviewOffsetView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, previewMainTextPx);
            if (seekPreviewTimeView != null) seekPreviewTimeView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, previewMainTextPx);
            if (seekPreviewDurationView != null) {
                seekPreviewDurationView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                        DesignTokens.dimen(context, isPortrait ? R.dimen.ds_text_micro : R.dimen.ds_text_body));
            }
            if (seekPreviewIconView != null) {
                android.view.ViewGroup.LayoutParams iconLp = seekPreviewIconView.getLayoutParams();
                int iconPx = DesignTokens.dimenPx(context, isPortrait ? R.dimen.ds_icon_xs : R.dimen.ds_icon_sm_plus);
                iconLp.width = iconPx;
                iconLp.height = iconPx;
                seekPreviewIconView.setLayoutParams(iconLp);
            }

            if (seekPreviewText instanceof android.widget.TextView) {
                ((android.widget.TextView) seekPreviewText).setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                        DesignTokens.dimen(context, isPortrait ? R.dimen.ds_text_caption : R.dimen.ds_text_subtitle));
            }
        }

        if (holdSpeedToast != null) {
            android.view.ViewGroup.LayoutParams lp = holdSpeedToast.getLayoutParams();
            if (lp instanceof android.widget.FrameLayout.LayoutParams) {
                android.widget.FrameLayout.LayoutParams params = (android.widget.FrameLayout.LayoutParams) lp;
                params.topMargin = (int) ((isPortrait ? 20 : 80) * density);
                holdSpeedToast.setLayoutParams(params);
            }
            int padH = DesignTokens.dimenPx(context, isPortrait ? R.dimen.ds_space_sm_plus : R.dimen.ds_space_lg);
            int padV = DesignTokens.dimenPx(context, isPortrait ? R.dimen.ds_space_xs : R.dimen.ds_space_sm);
            holdSpeedToast.setPadding(padH, padV, padH, padV);

            if (holdSpeedToastTextView != null) {
                holdSpeedToastTextView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                        DesignTokens.dimen(context, isPortrait ? R.dimen.ds_text_body_sm : R.dimen.ds_text_body_lg));
            }
            if (holdSpeedIconView != null) {
                android.view.ViewGroup.LayoutParams iconLp = holdSpeedIconView.getLayoutParams();
                int iconPx = DesignTokens.dimenPx(context, isPortrait ? R.dimen.ds_icon_sm : R.dimen.ds_icon_md);
                iconLp.width = iconPx;
                iconLp.height = iconPx;
                holdSpeedIconView.setLayoutParams(iconLp);
            }

            if (holdSpeedToast instanceof android.widget.TextView) {
                ((android.widget.TextView) holdSpeedToast).setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                        DesignTokens.dimen(context, isPortrait ? R.dimen.ds_text_body_sm : R.dimen.ds_text_title));
            }
        }
    }
    
    /**
     * Отменяет таймер hold-to-speed (вызывается из VerticalGesturesManager)
     */
    public void cancelHoldToSpeedTimer() {
        resetTapTracking();
        if (holdToSpeedRunnable != null && playerView != null) {
            playerView.removeCallbacks(holdToSpeedRunnable);
            holdToSpeedRunnable = null;
            Log.d(TAG, "Hold-to-speed timer cancelled by VerticalGesturesManager");
        }
    }
    
    public void setHoldSpeedToast(View holdSpeedToast) {
        this.holdSpeedToast = holdSpeedToast;
        cacheHoldSpeedViews();
    }
    
    public void setSeekPreviewText(View seekPreviewText) {
        this.seekPreviewText = seekPreviewText;
        cacheSeekPreviewViews();
    }
    
    /**
     * Очистка ресурсов
     */
    public void cleanup() {
        stopAllGestures();
        
        if (playerView != null) {
            playerView.setOnTouchListener(null);
            playerView.setOnLongClickListener(null);
            if (holdToSpeedRunnable != null) {
                playerView.removeCallbacks(holdToSpeedRunnable);
                holdToSpeedRunnable = null;
            }
        }
        
        playerView = null;
        player = null;
        holdSpeedToast = null;
        holdSpeedToastTextView = null;
        holdSpeedIconView = null;
        seekPreviewText = null;
        seekPreviewOffsetView = null;
        seekPreviewTimeView = null;
        seekPreviewDurationView = null;
        seekPreviewIconView = null;
        skipIndicatorLeft = null;
        skipIndicatorRight = null;
        skipTextLeft = null;
        skipTextRight = null;
        gestureCallback = null;
        resetSeekPreviewCache();
        
        Log.d(TAG, "GesturesManager cleaned up");
    }
}
