package com.example.animelib.managers;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.widget.Button;

import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.DefaultTimeBar;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.TimeBar;

import android.os.SystemClock;

import com.example.animelib.R;
import com.example.animelib.models.EpisodeResponse;
import com.example.animelib.util.CustomToast;
import com.example.animelib.util.DesignTokens;
import com.example.animelib.ui.views.TimebarSegmentsView;
import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Менеджер для обработки таймкодов и сегментов видео.
 * Делит таймбар на визуальные сегменты и управляет кнопкой пропуска.
 */
public class TimecodeManager {
    private static final String TAG = "TimecodeManager";
    
    private final Context context;
    private ExoPlayer player;
    private PlayerView playerView;
    private TimebarSegmentsView timebarSegmentsView;
    private DefaultTimeBar timeBar;
    private TextView currentSegmentBadge;
    public interface OnTimecodesChangedListener {
        void onTimecodesChanged(boolean hasOfficialTimecodes, boolean hasOfficialOpening);
    }

    private volatile List<EpisodeResponse.TimecodeData> timecodes = new ArrayList<>();
    private Player.Listener playerListener;
    private TimeBar.OnScrubListener scrubListener;
    private Handler updateHandler;
    private Runnable updateRunnable;
    private MaterialButton skipSegmentButton;
    private boolean isControllerVisible = false;
    private boolean isScrubbing = false;
    private boolean isSkipButtonFadingOut = false;
    private boolean autoSkipOpening = false;
    private boolean autoSkipEnding = false;
    private boolean autoSkipSplashscreen = false;
    private boolean autoSkipCompilation = false;
    private final Set<String> autoSkippedSegmentKeys = new HashSet<>();
    private long lastAutoSkipTimestampMs = 0L;
    private static final long AUTO_SKIP_COOLDOWN_MS = 500L;
    private volatile EpisodeResponse.TimecodeData injectedDetectedOpening = null;
    private OnTimecodesChangedListener onTimecodesChangedListener;

    public TimecodeManager(Context context) {
        this.context = context;
        this.updateHandler = new Handler(Looper.getMainLooper());
    }

    public void setOnTimecodesChangedListener(OnTimecodesChangedListener listener) {
        this.onTimecodesChangedListener = listener;
    }

    public void setAutoSkipSettings(boolean opening, boolean ending, boolean splashscreen, boolean compilation) {
        this.autoSkipOpening = opening;
        this.autoSkipEnding = ending;
        this.autoSkipSplashscreen = splashscreen;
        this.autoSkipCompilation = compilation;
        updateTimecodeButtonsVisibility();
        syncPeriodicUpdateState();
    }
    
    /**
     * Инициализация с UI компонентами
     */
    public void initializeViews(ExoPlayer player, PlayerView playerView, MaterialButton skipSegmentButton) {
        if (this.player != null && playerListener != null) {
            try {
                this.player.removeListener(playerListener);
            } catch (Exception ignored) {}
        }
        this.player = player;
        this.playerView = playerView;
        this.skipSegmentButton = skipSegmentButton;

        if (playerView != null) {
            View controllerView = playerView.findViewById(R.id.exo_controller);
            if (controllerView != null) {
                timebarSegmentsView = controllerView.findViewById(R.id.timebarSegmentsView);
                timeBar = controllerView.findViewById(R.id.exo_progress);
                currentSegmentBadge = controllerView.findViewById(R.id.currentSegmentBadge);
                this.isControllerVisible = controllerView.getVisibility() == View.VISIBLE && controllerView.getAlpha() > 0.05f;
            }
        }
        applyOrientationSizing();
        
        // Настраиваем обработчик нажатия кнопки пропуска
        if (skipSegmentButton != null) {
            skipSegmentButton.setOnClickListener(v -> {
                if (this.player != null) {
                    long currentPositionMs = this.player.getCurrentPosition();

                    // Ищем активный сегмент
                    for (EpisodeResponse.TimecodeData timecode : timecodes) {
                        if (timecode != null
                                && currentPositionMs >= timecode.getFromMs()
                                && currentPositionMs <= timecode.getToMs()) {
                            long seekPosition = timecode.getToMs();
                            this.player.seekTo(seekPosition);
                            if (timebarSegmentsView != null) {
                                timebarSegmentsView.setProgress(seekPosition, this.player.getBufferedPosition(), this.player.getDuration());
                            }
                            Log.d(TAG, "Skipping segment: " + timecode.getType() + " from " + timecode.getFromSeconds() + "s to " + timecode.getToSeconds() + "s at " + seekPosition + "ms");
                            break;
                        }
                    }
                }
            });
        }

        if (timeBar != null) {
            if (scrubListener != null) {
                timeBar.removeListener(scrubListener);
            }
            scrubListener = new TimeBar.OnScrubListener() {
                @Override
                public void onScrubStart(@NonNull TimeBar timeBar, long position) {
                    isScrubbing = true;
                    if (isPortraitOrientation() && skipSegmentButton != null) {
                        skipSegmentButton.setVisibility(View.GONE);
                    }
                    if (timebarSegmentsView != null && TimecodeManager.this.player != null) {
                        timebarSegmentsView.setProgress(position, TimecodeManager.this.player.getBufferedPosition(), TimecodeManager.this.player.getDuration());
                    }
                    updateSegmentBadgeForPosition(position);
                }

                @Override
                public void onScrubMove(@NonNull TimeBar timeBar, long position) {
                    isScrubbing = true;
                    if (isPortraitOrientation() && skipSegmentButton != null) {
                        skipSegmentButton.setVisibility(View.GONE);
                    }
                    if (timebarSegmentsView != null && TimecodeManager.this.player != null) {
                        timebarSegmentsView.setProgress(position, TimecodeManager.this.player.getBufferedPosition(), TimecodeManager.this.player.getDuration());
                    }
                    updateSegmentBadgeForPosition(position);
                }

                @Override
                public void onScrubStop(@NonNull TimeBar timeBar, long position, boolean canceled) {
                    isScrubbing = false;
                    if (!canceled) {
                        markActiveSegmentAsAutoSkippedAt(position);
                    }
                    if (timebarSegmentsView != null && TimecodeManager.this.player != null) {
                        timebarSegmentsView.setProgress(position, TimecodeManager.this.player.getBufferedPosition(), TimecodeManager.this.player.getDuration());
                    }
                    updateTimecodeButtonsVisibility();
                }
            };
            timeBar.addListener(scrubListener);
        }
        
        ensurePlayerListener();
        if (this.player != null) {
            try {
                this.player.addListener(playerListener);
            } catch (Exception ignored) {}
        }

        updateTimecodeSegmentsOnBar();
        syncPeriodicUpdateState();
    }

    private void ensurePlayerListener() {
        if (playerListener == null) {
            playerListener = new Player.Listener() {
                @Override
                public void onPositionDiscontinuity(Player.PositionInfo oldPosition, Player.PositionInfo newPosition, int reason) {
                    updateProgress();
                    updateTimecodeButtonsVisibility();
                }
                
                @Override
                public void onIsPlayingChanged(boolean isPlaying) {
                    updateProgress();
                    updateTimecodeButtonsVisibility();
                    syncPeriodicUpdateState();
                }

                @Override
                public void onPlaybackStateChanged(int state) {
                    updateProgress();
                    if (state == Player.STATE_READY) {
                        updateTimecodeSegmentsOnBar();
                    }
                    updateTimecodeButtonsVisibility();
                    syncPeriodicUpdateState();
                }

                @Override
                public void onEvents(Player player, Player.Events events) {
                    if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_IS_LOADING_CHANGED)) {
                        updateProgress();
                    }
                }
            };
        }
    }

    /**
     * Обновляет инстанс плеера (например, при бесшовной смене качества/озвучки)
     */
    public void updatePlayer(ExoPlayer newPlayer) {
        if (this.player != null && playerListener != null) {
            try {
                this.player.removeListener(playerListener);
            } catch (Exception ignored) {}
        }
        this.player = newPlayer;
        ensurePlayerListener();
        if (this.player != null) {
            try {
                this.player.addListener(playerListener);
            } catch (Exception ignored) {}
        }
        updateTimecodeSegmentsOnBar();
        updateProgress();
        updateTimecodeButtonsVisibility();
        syncPeriodicUpdateState();
    }
    
    public void updateProgress() {
        if (player != null && timebarSegmentsView != null && !isScrubbing && isControllerVisible) {
            timebarSegmentsView.setProgress(player.getCurrentPosition(), player.getBufferedPosition(), player.getDuration());
        }
    }
    
    /**
     * Устанавливает таймкоды из PlayerData
     */
    public void setTimecodes(EpisodeResponse.PlayerData playerData) {
        setTimecodes(playerData != null ? playerData.getTimecode() : null);
    }

    /**
     * Устанавливает список таймкодов напрямую (в том числе из сохранённых офлайн-метаданных).
     */
    public void setTimecodes(List<EpisodeResponse.TimecodeData> newTimecodes) {
        autoSkippedSegmentKeys.clear();
        lastAutoSkipTimestampMs = 0L;
        injectedDetectedOpening = null;
        if (newTimecodes != null && !newTimecodes.isEmpty()) {
            this.timecodes = new ArrayList<>(newTimecodes);
            Log.d(TAG, "Timecodes set: " + timecodes.size() + " items");
            updateTimecodeButtons();
        } else {
            this.timecodes = new ArrayList<>();
            hideTimecodeButtons();
            Log.d(TAG, "No timecodes found");
        }
        updateTimecodeSegmentsOnBar();
        updateTimecodeButtonsVisibility();
        syncPeriodicUpdateState();
        if (onTimecodesChangedListener != null) {
            onTimecodesChangedListener.onTimecodesChanged(hasOfficialTimecodes(), hasOfficialOpeningTimecode());
        }
    }

    /**
     * Проверяет, есть ли уже любой сегмент опенинга среди текущих таймкодов (из API или найденный).
     */
    public boolean hasOpeningTimecode() {
        List<EpisodeResponse.TimecodeData> snapshot = this.timecodes;
        if (snapshot == null || snapshot.isEmpty()) return false;
        for (EpisodeResponse.TimecodeData tc : snapshot) {
            if (tc != null && "opening".equalsIgnoreCase(tc.getType()) && tc.getToMs() > tc.getFromMs()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Проверяет, заданы ли официальные сегменты из API (не вставленные локальным аудиодетектором).
     */
    public boolean hasOfficialTimecodes() {
        List<EpisodeResponse.TimecodeData> snapshot = this.timecodes;
        EpisodeResponse.TimecodeData detected = this.injectedDetectedOpening;
        if (snapshot == null || snapshot.isEmpty()) return false;
        for (EpisodeResponse.TimecodeData tc : snapshot) {
            if (tc != null && tc != detected && tc.getToMs() > tc.getFromMs()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Проверяет, задан ли официальный опенинг из API (не вставленный локальным аудиодетектором).
     */
    public boolean hasOfficialOpeningTimecode() {
        List<EpisodeResponse.TimecodeData> snapshot = this.timecodes;
        EpisodeResponse.TimecodeData detected = this.injectedDetectedOpening;
        if (snapshot == null || snapshot.isEmpty()) return false;
        for (EpisodeResponse.TimecodeData tc : snapshot) {
            if (tc != null && tc != detected
                    && "opening".equalsIgnoreCase(tc.getType()) && tc.getToMs() > tc.getFromMs()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Проверяет, добавлен ли уже локально найденный аудио-опенинг для текущей серии.
     */
    public boolean hasDetectedOpeningTimecode() {
        EpisodeResponse.TimecodeData detected = this.injectedDetectedOpening;
        List<EpisodeResponse.TimecodeData> snapshot = this.timecodes;
        return detected != null && snapshot != null && snapshot.contains(detected);
    }

    /**
     * Добавляет или уточняет автоматически найденный аудио-опенинг на таймбаре,
     * не перезаписывая официальный таймкод из API.
     */
    public boolean addDetectedOpeningTimecode(int fromSec, int toSec) {
        if (fromSec < 0 || toSec <= fromSec || hasOfficialOpeningTimecode()) {
            return false;
        }
        if (injectedDetectedOpening != null && timecodes.contains(injectedDetectedOpening)) {
            if (injectedDetectedOpening.getFrom() == fromSec && injectedDetectedOpening.getTo() == toSec) {
                return false;
            }
            injectedDetectedOpening.setFrom(fromSec);
            injectedDetectedOpening.setTo(toSec);
            List<EpisodeResponse.TimecodeData> updated = new ArrayList<>(this.timecodes);
            updated.sort((a, b) -> Long.compare(a.getFromMs(), b.getFromMs()));
            this.timecodes = updated;
            updateTimecodeSegmentsOnBar();
            updateTimecodeButtonsVisibility();
            Log.d(TAG, "Refined detected opening segment: " + fromSec + "s -> " + toSec + "s");
            return true;
        }

        EpisodeResponse.TimecodeData detected = new EpisodeResponse.TimecodeData();
        detected.setType("opening");
        detected.setFrom(fromSec);
        detected.setTo(toSec);
        injectedDetectedOpening = detected;

        List<EpisodeResponse.TimecodeData> updated = new ArrayList<>(this.timecodes);
        updated.add(detected);
        updated.sort((a, b) -> Long.compare(a.getFromMs(), b.getFromMs()));
        this.timecodes = updated;

        updateTimecodeSegmentsOnBar();
        updateTimecodeButtonsVisibility();
        syncPeriodicUpdateState();
        Log.d(TAG, "Injected detected opening segment: " + fromSec + "s -> " + toSec + "s");
        return true;
    }

    /**
     * Удаляет автоматически найденный аудио-опенинг с таймбара (не затрагивая официальные таймкоды из API).
     */
    public boolean removeDetectedOpeningTimecode() {
        if (injectedDetectedOpening == null) {
            return false;
        }
        EpisodeResponse.TimecodeData toRemove = injectedDetectedOpening;
        injectedDetectedOpening = null;
        if (this.timecodes.contains(toRemove)) {
            List<EpisodeResponse.TimecodeData> updated = new ArrayList<>(this.timecodes);
            updated.remove(toRemove);
            this.timecodes = updated;
            updateTimecodeSegmentsOnBar();
            updateTimecodeButtonsVisibility();
            syncPeriodicUpdateState();
            Log.d(TAG, "Removed detected opening segment");
            return true;
        }
        return false;
    }

    /**
     * Обновляет отображение сегментов на самом таймбаре и устанавливает маркера
     */
    public void updateTimecodeSegmentsOnBar() {
        if (timebarSegmentsView != null) {
            long duration = (player != null && player.getDuration() > 0) ? player.getDuration() : 0;
            timebarSegmentsView.setTimecodes(timecodes, duration);
            if (player != null && duration > 0) {
                timebarSegmentsView.setProgress(player.getCurrentPosition(), player.getBufferedPosition(), duration);
            }
        }

        if (timeBar != null) {
            timeBar.setAdGroupTimesMs(null, null, 0);
        }
    }
    
    private static void setVisibilityIfChanged(View view, int visibility) {
        if (view != null && view.getVisibility() != visibility) {
            view.setVisibility(visibility);
        }
    }

    private static void setTextIfChanged(TextView view, CharSequence newText) {
        if (view != null && !TextUtils.equals(view.getText(), newText)) {
            view.setText(newText);
        }
    }

    private boolean isInPipMode = false;

    public void setInPipMode(boolean inPip) {
        this.isInPipMode = inPip;
        if (inPip) {
            hideSkipButtonImmediately();
            setVisibilityIfChanged(currentSegmentBadge, View.GONE);
        } else {
            updateTimecodeButtonsVisibility();
        }
    }

    private void hideSkipButtonImmediately() {
        if (skipSegmentButton == null) return;
        if (isSkipButtonFadingOut) {
            skipSegmentButton.animate().cancel();
            isSkipButtonFadingOut = false;
        }
        setVisibilityIfChanged(skipSegmentButton, View.GONE);
    }

    /**
     * Обновляет видимость кнопки пропуска сегмента и бейджа текущего сегмента
     */
    private void updateTimecodeButtonsVisibility() {
        if (player == null || timecodes.isEmpty()) {
            setVisibilityIfChanged(currentSegmentBadge, View.GONE);
            hideSkipButtonImmediately();
            return;
        }

        if (isScrubbing) return;

        if (checkAndPerformAutoSkip()) {
            hideSkipButtonImmediately();
            setVisibilityIfChanged(currentSegmentBadge, View.GONE);
            return;
        }

        if (isInPipMode) {
            hideSkipButtonImmediately();
            setVisibilityIfChanged(currentSegmentBadge, View.GONE);
            return;
        }

        // Если контроллер скрыт и кнопка/бейдж уже скрыты (или уже в процессе плавного скрытия),
        // не тратим время на пересчеты и операции с View
        if (!isControllerVisible) {
            setVisibilityIfChanged(currentSegmentBadge, View.GONE);
            if (skipSegmentButton != null) {
                if (skipSegmentButton.getVisibility() == View.VISIBLE && !isSkipButtonFadingOut) {
                    isSkipButtonFadingOut = true;
                    skipSegmentButton.animate().cancel();
                    skipSegmentButton.animate().alpha(0f).setDuration(150)
                            .withEndAction(() -> {
                                isSkipButtonFadingOut = false;
                                if (skipSegmentButton != null) {
                                    setVisibilityIfChanged(skipSegmentButton, View.GONE);
                                }
                            })
                            .start();
                } else if (!isSkipButtonFadingOut) {
                    setVisibilityIfChanged(skipSegmentButton, View.GONE);
                }
            }
            return;
        }
        
        long currentPositionMs = player.getCurrentPosition();

        // Ищем активный сегмент
        EpisodeResponse.TimecodeData activeSegment = null;
        List<EpisodeResponse.TimecodeData> snapshot = this.timecodes;
        for (int i = 0, size = snapshot.size(); i < size; i++) {
            EpisodeResponse.TimecodeData timecode = snapshot.get(i);
            if (timecode != null
                    && currentPositionMs >= timecode.getFromMs()
                    && currentPositionMs <= timecode.getToMs()) {
                activeSegment = timecode;
                break;
            }
        }
        
        if (activeSegment != null) {
            boolean isPortrait = isPortraitOrientation();
            // В портретном режиме скрываем дублирующий бейдж "• Оппенинг", так как справа отображается сама кнопка пропуска
            if (currentSegmentBadge != null) {
                if (!isPortrait) {
                    setTextIfChanged(currentSegmentBadge, "• " + getSegmentDisplayName(activeSegment.getType()));
                    setVisibilityIfChanged(currentSegmentBadge, View.VISIBLE);
                } else {
                    setVisibilityIfChanged(currentSegmentBadge, View.GONE);
                }
            }

            if (skipSegmentButton != null) {
                setTextIfChanged(skipSegmentButton, getSkipButtonText(activeSegment));
                if (isSkipButtonFadingOut) {
                    skipSegmentButton.animate().cancel();
                    isSkipButtonFadingOut = false;
                }
                if (skipSegmentButton.getVisibility() != View.VISIBLE) {
                    skipSegmentButton.setVisibility(View.VISIBLE);
                    skipSegmentButton.setAlpha(0f);
                    skipSegmentButton.animate().alpha(1f).setDuration(200).start();
                } else if (skipSegmentButton.getAlpha() < 1f) {
                    skipSegmentButton.setAlpha(1f);
                }
            }
        } else {
            hideSkipButtonImmediately();
            setVisibilityIfChanged(currentSegmentBadge, View.GONE);
        }
    }

    private void updateSegmentBadgeForPosition(long positionMs) {
        if (currentSegmentBadge == null || timecodes.isEmpty()) return;

        EpisodeResponse.TimecodeData targetSegment = null;
        List<EpisodeResponse.TimecodeData> snapshot = this.timecodes;
        for (int i = 0, size = snapshot.size(); i < size; i++) {
            EpisodeResponse.TimecodeData tc = snapshot.get(i);
            if (tc != null && positionMs >= tc.getFromMs() && positionMs <= tc.getToMs()) {
                targetSegment = tc;
                break;
            }
        }

        if (targetSegment != null) {
            setTextIfChanged(
                    currentSegmentBadge,
                    "• " + getSegmentDisplayName(targetSegment.getType()) + " (" + formatTime(targetSegment.getFrom()) + " - " + formatTime(targetSegment.getTo()) + ")"
            );
            setVisibilityIfChanged(currentSegmentBadge, View.VISIBLE);
        } else {
            setVisibilityIfChanged(currentSegmentBadge, View.GONE);
        }
    }
    
    /**
     * Устанавливает видимость контроллера (вызывается извне)
     */
    public void setControllerVisibility(boolean visible) {
        this.isControllerVisible = visible;
        if (visible) {
            updateProgress();
        }
        updateTimecodeButtonsVisibility();
        syncPeriodicUpdateState();
    }

    /**
     * Адаптирует размеры кнопки пропуска и видимость бейджа при смене ориентации экрана
     */
    public void updateForOrientation() {
        applyOrientationSizing();
        updateTimecodeButtonsVisibility();
    }

    private boolean isPortraitOrientation() {
        return context != null && context.getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT;
    }

    private void applyOrientationSizing() {
        if (skipSegmentButton == null || context == null) return;
        float density = context.getResources().getDisplayMetrics().density;
        boolean isPortrait = isPortraitOrientation();
        int hPad = DesignTokens.dimenPx(context, isPortrait ? R.dimen.ds_space_sm_plus : R.dimen.ds_space_md);
        skipSegmentButton.setPadding(hPad, 0, hPad, 0);
        skipSegmentButton.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                DesignTokens.dimen(context, isPortrait ? R.dimen.ds_text_nano : R.dimen.ds_text_micro));
        android.view.ViewGroup.LayoutParams lp = skipSegmentButton.getLayoutParams();
        if (lp instanceof android.view.ViewGroup.MarginLayoutParams) {
            android.view.ViewGroup.MarginLayoutParams mlp = (android.view.ViewGroup.MarginLayoutParams) lp;
            mlp.height = Math.round((isPortrait ? 26f : 28f) * density);
            mlp.setMarginEnd(DesignTokens.dimenPx(context, isPortrait ? R.dimen.ds_space_xs_plus : R.dimen.ds_space_sm));
            skipSegmentButton.setLayoutParams(mlp);
        }
    }

    private boolean hasAnyAutoSkipEnabled() {
        return autoSkipOpening || autoSkipEnding || autoSkipSplashscreen || autoSkipCompilation;
    }

    private boolean shouldRunPeriodicUpdates() {
        if (player == null || updateHandler == null) return false;
        if (!player.isPlaying()) return false;
        return isControllerVisible || (!timecodes.isEmpty() && hasAnyAutoSkipEnabled());
    }

    private void syncPeriodicUpdateState() {
        if (shouldRunPeriodicUpdates()) {
            if (updateRunnable == null) {
                startPeriodicUpdate();
            }
        } else {
            stopPeriodicUpdate();
        }
    }
    
    /**
     * Запускает периодическое обновление видимости кнопок (только при активном воспроизведении)
     */
    private void startPeriodicUpdate() {
        stopPeriodicUpdate(); // Останавливаем предыдущий, если есть
        if (!shouldRunPeriodicUpdates()) {
            return;
        }
        
        updateRunnable = new Runnable() {
            @Override
            public void run() {
                if (!shouldRunPeriodicUpdates()) {
                    updateRunnable = null;
                    return;
                }
                if (isControllerVisible) {
                    updateProgress();
                }
                updateTimecodeButtonsVisibility();
                if (updateHandler != null && shouldRunPeriodicUpdates()) {
                    updateHandler.postDelayed(this, isControllerVisible ? 100L : 200L);
                } else {
                    updateRunnable = null;
                }
            }
        };
        updateHandler.post(updateRunnable);
    }
    
    /**
     * Останавливает периодическое обновление
     */
    private void stopPeriodicUpdate() {
        if (updateRunnable != null) {
            if (updateHandler != null) {
                updateHandler.removeCallbacks(updateRunnable);
            }
            updateRunnable = null;
        }
    }
    
    /**
     * Обновляет кнопки таймкодов
     */
    private void updateTimecodeButtons() {
        if (timecodes.isEmpty()) {
            if (skipSegmentButton != null) {
                skipSegmentButton.setVisibility(View.GONE);
            }
            return;
        }
        
        // Кнопка уже создана в разметке, просто скрываем её
        if (skipSegmentButton != null) {
            skipSegmentButton.setVisibility(View.GONE);
        }
        Log.d(TAG, "Skip segment button ready");
    }
    
    private boolean isAutoSkipEnabledForType(String type) {
        if (type == null) return false;
        switch (type.toLowerCase(Locale.US)) {
            case "opening":
                return autoSkipOpening;
            case "ending":
                return autoSkipEnding;
            case "splashscreen":
                return autoSkipSplashscreen;
            case "compilation":
                return autoSkipCompilation;
            default:
                return false;
        }
    }

    private String buildSegmentKey(EpisodeResponse.TimecodeData tc) {
        String safeType = tc.getType() != null ? tc.getType().toLowerCase(Locale.US) : "";
        return safeType + ":" + tc.getFromMs() + ":" + tc.getToMs();
    }

    private void markActiveSegmentAsAutoSkippedAt(long positionMs) {
        if (timecodes.isEmpty()) return;
        for (EpisodeResponse.TimecodeData tc : timecodes) {
            if (tc != null && tc.getToMs() > tc.getFromMs()
                    && positionMs >= tc.getFromMs() && positionMs <= tc.getToMs()) {
                autoSkippedSegmentKeys.add(buildSegmentKey(tc));
                break;
            }
        }
    }

    private boolean checkAndPerformAutoSkip() {
        if (player == null || timecodes.isEmpty() || isScrubbing) {
            return false;
        }
        if (!autoSkipOpening && !autoSkipEnding && !autoSkipSplashscreen && !autoSkipCompilation) {
            return false;
        }
        if (!player.isPlaying() || player.getPlaybackState() != Player.STATE_READY) {
            return false;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastAutoSkipTimestampMs < AUTO_SKIP_COOLDOWN_MS) {
            return false;
        }

        long currentPosMs = player.getCurrentPosition();
        long durationMs = player.getDuration();

        for (EpisodeResponse.TimecodeData tc : timecodes) {
            if (tc == null || tc.getFromSeconds() < 0 || tc.getToMs() <= tc.getFromMs()) {
                continue;
            }
            if (!isAutoSkipEnabledForType(tc.getType())) {
                continue;
            }
            long fromMs = tc.getFromMs();
            long toMs = tc.getToMs();
            if (currentPosMs >= fromMs && currentPosMs < toMs - 500L) {
                String key = buildSegmentKey(tc);
                if (autoSkippedSegmentKeys.contains(key)) {
                    return false;
                }
                autoSkippedSegmentKeys.add(key);
                lastAutoSkipTimestampMs = now;

                long seekTargetMs = (durationMs > 0) ? Math.min(toMs, durationMs) : toMs;
                player.seekTo(seekTargetMs);
                if (timebarSegmentsView != null) {
                    timebarSegmentsView.setProgress(seekTargetMs, player.getBufferedPosition(), durationMs);
                }
                if (context != null) {
                    CustomToast.showInfo(context, "Автопропуск: " + getSegmentDisplayName(tc.getType()));
                }
                Log.d(TAG, "Auto-skipped segment: " + tc.getType() + " (" + tc.getFrom() + "s -> " + tc.getTo() + "s)");
                return true;
            }
        }
        return false;
    }

    private String getSegmentDisplayName(String type) {
        if (type == null) return "Сегмент";
        switch (type.toLowerCase(Locale.US)) {
            case "opening":
                return "Опенинг";
            case "ending":
                return "Эндинг";
            case "splashscreen":
                return "Заставка";
            case "compilation":
                return "Компиляция";
            default:
                return type;
        }
    }

    /**
     * Возвращает текст для кнопки пропуска сегмента
     */
    private String getSkipButtonText(EpisodeResponse.TimecodeData timecode) {
        String type = timecode.getType();
        
        switch (type.toLowerCase()) {
            case "opening":
                return "Пропустить оппенинг";
            case "ending":
                return "Пропустить эндинг";
            case "splashscreen":
                return "Пропустить заставку";
            case "compilation":
                return "Пропустить компиляцию";
            default:
                return "Пропустить " + type;
        }
    }
    
    /**
     * Форматирует время в формат MM:SS
     */
    private String formatTime(int seconds) {
        int minutes = seconds / 60;
        int remainingSeconds = seconds % 60;
        return String.format("%d:%02d", minutes, remainingSeconds);
    }
    
    /**
     * Скрывает кнопки таймкодов
     */
    public void hideTimecodeButtons() {
        if (skipSegmentButton != null) {
            skipSegmentButton.setVisibility(View.GONE);
        }
    }
    
    /**
     * Показывает кнопки таймкодов
     */
    public void showTimecodeButtons() {
        if (skipSegmentButton != null && !timecodes.isEmpty()) {
            skipSegmentButton.setVisibility(View.VISIBLE);
        }
    }
    
    /**
     * Проверяет, есть ли таймкоды
     */
    public boolean hasTimecodes() {
        return !timecodes.isEmpty();
    }
    
    /**
     * Возвращает список таймкодов
     */
    public List<EpisodeResponse.TimecodeData> getTimecodes() {
        return timecodes;
    }
    
    /**
     * Очистка ресурсов
     */
    public void cleanup() {
        stopPeriodicUpdate();
        
        if (player != null && playerListener != null) {
            player.removeListener(playerListener);
        }
        
        if (skipSegmentButton != null) {
            skipSegmentButton.setVisibility(View.GONE);
        }
        
        this.timecodes = new ArrayList<>();
        autoSkippedSegmentKeys.clear();
        injectedDetectedOpening = null;
        onTimecodesChangedListener = null;
        player = null;
        playerListener = null;
        updateHandler = null;
        updateRunnable = null;
        skipSegmentButton = null;
        
        Log.d(TAG, "TimecodeManager cleaned up");
    }
}
