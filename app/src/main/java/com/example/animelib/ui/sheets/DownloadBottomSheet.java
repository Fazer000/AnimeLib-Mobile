package com.example.animelib.ui.sheets;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.interpolator.view.animation.FastOutSlowInInterpolator;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.animelib.DownloadsActivity;
import com.example.animelib.R;
import com.example.animelib.api.ApiCacheManager;
import com.example.animelib.api.ApiService;
import com.example.animelib.data.DatabaseManager;
import com.example.animelib.data.entity.DownloadedEpisodeEntity;
import com.example.animelib.managers.DownloadsManager;
import com.example.animelib.models.DownloadTask;
import com.example.animelib.models.EpisodeResponse;
import com.example.animelib.models.EpisodesListResponse;
import com.example.animelib.models.KodikResponse;
import com.example.animelib.services.DownloadService;
import com.example.animelib.util.DesignTokens;
import com.example.animelib.util.TvDeviceUtils;
import com.example.animelib.util.TvFocusHelper;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class DownloadBottomSheet extends FlexibleBottomSheetDialogFragment {

    private static final int CHIP_CORNER_OUTER_DP = 14;
    private static final int CHIP_CORNER_INNER_DP = 6;
    private static final int CHIP_CORNER_ACTIVE_PILL_DP = 18;
    private static final int EPISODE_CORNER_OUTER_DP = 16;
    private static final int EPISODE_CORNER_INNER_DP = 6;
    private static final int EPISODE_CORNER_ACTIVE_PILL_DP = 20;
    private static final long EXPRESSIVE_MORPH_DURATION_MS = 220L;

    private static final class ExpressivePillState {
        final TextView view;
        final GradientDrawable shape;
        final RippleDrawable ripple;
        float[] inactiveRadii;
        final float activeRadius;
        float progress;
        boolean targetActive;
        ValueAnimator animator;

        ExpressivePillState(TextView view,
                            GradientDrawable shape,
                            RippleDrawable ripple,
                            float[] inactiveRadii,
                            float activeRadius,
                            boolean initialActive) {
            this.view = view;
            this.shape = shape;
            this.ripple = ripple;
            this.inactiveRadii = inactiveRadii;
            this.activeRadius = activeRadius;
            this.progress = initialActive ? 1f : 0f;
            this.targetActive = initialActive;
        }
    }

    private final Map<TextView, ExpressivePillState> expressiveChipStates = new HashMap<>();

    public static class VoiceoverOption {
        public String title;
        public String teamName;
        public int teamId;
        public int playerId;
        public int translationTypeId;
        public String translationTypeLabel;
        public String playerType;
        public String coverUrl;
        public String qualitiesString;

        public VoiceoverOption(String title, String teamName, int teamId, String playerType, String coverUrl, String qualitiesString) {
            this(title, teamName, teamId, 0, 0, null, playerType, coverUrl, qualitiesString);
        }

        public VoiceoverOption(String title, String teamName, int teamId, int playerId,
                               int translationTypeId, String translationTypeLabel,
                               String playerType, String coverUrl, String qualitiesString) {
            this.title = title;
            this.teamName = teamName;
            this.teamId = teamId;
            this.playerId = playerId;
            this.translationTypeId = translationTypeId;
            this.translationTypeLabel = translationTypeLabel;
            this.playerType = playerType;
            this.coverUrl = coverUrl;
            this.qualitiesString = qualitiesString;
        }

        public VoiceoverOption(String title, String teamName, int teamId, String playerType) {
            this(title, teamName, teamId, 0, 0, null, playerType, null, null);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof VoiceoverOption)) return false;
            VoiceoverOption other = (VoiceoverOption) o;
            if (playerId > 0 && other.playerId > 0) {
                return playerId == other.playerId;
            }
            return teamId == other.teamId
                    && translationTypeId == other.translationTypeId
                    && java.util.Objects.equals(playerType, other.playerType)
                    && java.util.Objects.equals(teamName, other.teamName);
        }

        @Override
        public int hashCode() {
            if (playerId > 0) {
                return java.util.Objects.hash(playerId);
            }
            return java.util.Objects.hash(teamId, translationTypeId, playerType, teamName);
        }

        @NonNull
        @Override
        public String toString() {
            return title;
        }
    }

    public static class EpisodeCheckItem {
        public EpisodesListResponse.EpisodeItem episode;
        public boolean isChecked;
        public boolean isAvailable;
        public boolean isAlreadyDownloaded;
        public boolean isDownloading;
        public boolean isVoiceoverVerified;
        public boolean isUserManuallyToggled;

        public EpisodeCheckItem(EpisodesListResponse.EpisodeItem episode, boolean isChecked, boolean isAvailable, boolean isAlreadyDownloaded) {
            this.episode = episode;
            this.isChecked = isChecked;
            this.isAvailable = isAvailable;
            this.isAlreadyDownloaded = isAlreadyDownloaded;
            this.isDownloading = false;
            this.isVoiceoverVerified = false;
            this.isUserManuallyToggled = false;
        }
    }

    private String animeId;
    private String animeTitle;
    private String posterUrl;
    private int sourceEpisodeId;
    private List<EpisodesListResponse.EpisodeItem> episodeItems = new ArrayList<>();
    private List<EpisodeResponse.PlayerData> currentPlayers = new ArrayList<>();

    // UI Elements - Navigation & Header
    private ImageButton btnBsBack;
    private ImageButton btnBsClose;
    private TextView tvTitle;
    private TextView tvSubtitle;

    // Step 1 UI Elements
    private View layoutStep1;
    private TextView chipPlayerAnimelib;
    private TextView chipPlayerKodik;
    private LinearLayout cgQualities;
    private TextView chipQ2160;
    private TextView chipQ1080;
    private TextView chipQ720;
    private TextView chipQ480;
    private TextView chipQ360;
    private RecyclerView rvVoiceovers;
    private MaterialButton btnNextStep;

    // Step 2 UI Elements
    private LinearLayout layoutStep2;
    private TextView btnSelectAll;
    private TextView btnDeselectAll;
    private TextView btnInvertSelection;
    private TextView tvSelectedCounter;
    private TextView tvAvailabilityNotice;
    private ProgressBar pbLoading;
    private RecyclerView rvEpisodes;
    private MaterialButton btnDownload;

    // State Variables
    private String selectedPlayerType = "animelib"; // "animelib" or "kodik"
    private String selectedQuality = "1080p";
    private VoiceoverOption selectedVoiceover;

    private final Map<String, Set<String>> kodikQualitiesCache = new HashMap<>();
    private final Map<Integer, List<EpisodeResponse.PlayerData>> episodePlayersCache = new ConcurrentHashMap<>();
    private final List<TextView> dynamicQualityChips = new ArrayList<>();

    private final List<VoiceoverOption> allVoiceovers = new ArrayList<>();
    private final List<VoiceoverOption> displayedVoiceovers = new ArrayList<>();
    private VoiceoverAdapter voiceoverAdapter;

    private final List<EpisodeCheckItem> checkItems = new ArrayList<>();
    private EpisodeAdapter episodeAdapter;

    private ApiService apiService;
    private DatabaseManager databaseManager;
    private androidx.appcompat.app.AlertDialog activeErrorDialog;
    private final AtomicInteger availabilityCheckGeneration = new AtomicInteger(0);
    private volatile boolean isCheckingVoiceoverAvailability = false;
    private volatile boolean hadAvailabilityRateLimitOrError = false;
    private final ExecutorService backgroundExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "download-bs-worker");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService episodeCheckPool = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "download-bs-ep-check");
        t.setDaemon(true);
        return t;
    });

    public static DownloadBottomSheet newInstance(String animeId, String animeTitle, String posterUrl,
                                                 List<EpisodesListResponse.EpisodeItem> episodeItems,
                                                 List<EpisodeResponse.PlayerData> currentPlayers) {
        return newInstance(animeId, animeTitle, posterUrl, episodeItems, currentPlayers, 0);
    }

    public static DownloadBottomSheet newInstance(String animeId, String animeTitle, String posterUrl,
                                                 List<EpisodesListResponse.EpisodeItem> episodeItems,
                                                 List<EpisodeResponse.PlayerData> currentPlayers,
                                                 int sourceEpisodeId) {
        DownloadBottomSheet fragment = new DownloadBottomSheet();
        fragment.animeId = animeId;
        fragment.animeTitle = animeTitle;
        fragment.posterUrl = posterUrl;
        fragment.sourceEpisodeId = sourceEpisodeId;
        if (episodeItems != null) fragment.episodeItems = episodeItems;
        if (currentPlayers != null) fragment.currentPlayers = currentPlayers;
        return fragment;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setStyle(STYLE_NORMAL, com.example.animelib.R.style.ThemeOverlay_AnimeLIB_BottomSheetDialog);
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.bs_download, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        if (getDialog() instanceof BottomSheetDialog) {
            FlexibleBottomSheetUtils.setupFlexibleStyle((BottomSheetDialog) getDialog());
        }

        Context ctx = requireContext();
        apiService = new ApiService(ctx);
        databaseManager = DatabaseManager.getInstance(ctx);

        // Header & Views init
        btnBsBack = view.findViewById(R.id.btnBsBack);
        btnBsClose = view.findViewById(R.id.btnBsClose);
        tvTitle = view.findViewById(R.id.tvTitle);
        tvSubtitle = view.findViewById(R.id.tvSubtitle);

        // Step 1 Views init
        layoutStep1 = view.findViewById(R.id.layoutStep1);
        chipPlayerAnimelib = view.findViewById(R.id.chipPlayerAnimelib);
        chipPlayerKodik = view.findViewById(R.id.chipPlayerKodik);
        cgQualities = view.findViewById(R.id.cgQualities);
        chipQ2160 = view.findViewById(R.id.chipQ2160);
        chipQ1080 = view.findViewById(R.id.chipQ1080);
        chipQ720 = view.findViewById(R.id.chipQ720);
        chipQ480 = view.findViewById(R.id.chipQ480);
        chipQ360 = view.findViewById(R.id.chipQ360);
        rvVoiceovers = view.findViewById(R.id.rvVoiceovers);
        btnNextStep = view.findViewById(R.id.btnNextStep);

        // Step 2 Views init
        layoutStep2 = view.findViewById(R.id.layoutStep2);
        btnSelectAll = view.findViewById(R.id.btnSelectAll);
        btnDeselectAll = view.findViewById(R.id.btnDeselectAll);
        btnInvertSelection = view.findViewById(R.id.btnInvertSelection);
        tvSelectedCounter = view.findViewById(R.id.tvSelectedCounter);
        tvAvailabilityNotice = view.findViewById(R.id.tvAvailabilityNotice);
        pbLoading = view.findViewById(R.id.pbLoading);
        rvEpisodes = view.findViewById(R.id.rvEpisodes);
        btnDownload = view.findViewById(R.id.btnDownload);

        if (sourceEpisodeId > 0 && currentPlayers != null && !currentPlayers.isEmpty()) {
            episodePlayersCache.put(sourceEpisodeId, new ArrayList<>(currentPlayers));
        }

        // Setup Header Listeners
        if (btnBsClose != null) btnBsClose.setOnClickListener(v -> dismiss());
        if (btnBsBack != null) {
            btnBsBack.setVisibility(getOnBackPressedAction() != null ? View.VISIBLE : View.GONE);
            btnBsBack.setOnClickListener(v -> performBackPress());
        }
        ImageButton btnBsGoToDownloads = view.findViewById(R.id.btnBsGoToDownloads);
        if (btnBsGoToDownloads != null) {
            btnBsGoToDownloads.setOnClickListener(v -> {
                dismiss();
                DownloadsActivity.start(requireContext());
            });
        }

        // Setup Step 1 Chips & Recycler
        setupPlayerChips();
        setupQualityChips();
        parseAllVoiceovers();
        updatePlayerChipsUI();
        setupVoiceoversList();

        btnNextStep.setOnClickListener(v -> {
            if (selectedVoiceover == null && !displayedVoiceovers.isEmpty()) {
                selectedVoiceover = displayedVoiceovers.get(0);
            }
            if (selectedVoiceover == null) {
                com.example.animelib.util.CustomToast.showWarning(requireContext(), "Выберите озвучку");
                return;
            }
            showStep2();
        });

        // Setup Step 2 Listeners & Recycler
        setupEpisodesList();

        if (btnSelectAll != null) {
            btnSelectAll.setOnClickListener(v -> {
                int availableCount = 0;
                for (EpisodeCheckItem item : checkItems) {
                    if (item.isAvailable) {
                        availableCount++;
                        if (!item.isAlreadyDownloaded && !item.isDownloading) {
                            item.isChecked = true;
                            item.isUserManuallyToggled = true;
                        }
                    }
                }
                if (availableCount == 0 && !checkItems.isEmpty() && !isCheckingVoiceoverAvailability) {
                    com.example.animelib.util.CustomToast.showWarning(requireContext(), "В выбранной озвучке нет доступных серий");
                }
                if (episodeAdapter != null) episodeAdapter.notifyDataSetChanged();
                updateDownloadButtonText();
            });
        }

        if (btnDeselectAll != null) {
            btnDeselectAll.setOnClickListener(v -> {
                for (EpisodeCheckItem item : checkItems) {
                    item.isChecked = false;
                    item.isUserManuallyToggled = true;
                }
                if (episodeAdapter != null) episodeAdapter.notifyDataSetChanged();
                updateDownloadButtonText();
            });
        }

        if (btnInvertSelection != null) {
            btnInvertSelection.setOnClickListener(v -> {
                int availableCount = 0;
                for (EpisodeCheckItem item : checkItems) {
                    if (item.isAvailable) {
                        availableCount++;
                        if (!item.isAlreadyDownloaded && !item.isDownloading) {
                            item.isChecked = !item.isChecked;
                            item.isUserManuallyToggled = true;
                        }
                    }
                }
                if (availableCount == 0 && !checkItems.isEmpty() && !isCheckingVoiceoverAvailability) {
                    com.example.animelib.util.CustomToast.showWarning(requireContext(), "В выбранной озвучке нет доступных серий");
                }
                if (episodeAdapter != null) episodeAdapter.notifyDataSetChanged();
                updateDownloadButtonText();
            });
        }

        btnDownload.setOnClickListener(v -> startDownloadQueue());
    }

    @Override
    public void onStart() {
        super.onStart();
        if (getDialog() instanceof BottomSheetDialog) {
            FlexibleBottomSheetUtils.applyFlexibleToView((BottomSheetDialog) getDialog());
        }
    }

    @Override
    public void onDestroyView() {
        availabilityCheckGeneration.incrementAndGet();
        isCheckingVoiceoverAvailability = false;
        dismissActiveErrorDialog();
        for (ExpressivePillState state : expressiveChipStates.values()) {
            if (state != null && state.animator != null) {
                state.animator.cancel();
                state.animator = null;
            }
        }
        expressiveChipStates.clear();
        super.onDestroyView();
    }

    @Override
    public void onDestroy() {
        availabilityCheckGeneration.incrementAndGet();
        dismissActiveErrorDialog();
        backgroundExecutor.shutdownNow();
        episodeCheckPool.shutdownNow();
        if (apiService != null) {
            apiService.shutdown();
            apiService = null;
        }
        super.onDestroy();
    }

    private void dismissActiveErrorDialog() {
        if (activeErrorDialog != null) {
            try {
                if (activeErrorDialog.isShowing()) {
                    activeErrorDialog.dismiss();
                }
            } catch (Exception ignored) {
            }
            activeErrorDialog = null;
        }
    }

    @Override
    protected boolean onHandleInternalBack() {
        if (layoutStep2 != null && layoutStep2.getVisibility() == View.VISIBLE) {
            showStep1();
            return true;
        }
        return false;
    }

    private void showStep1() {
        availabilityCheckGeneration.incrementAndGet();
        isCheckingVoiceoverAvailability = false;
        if (pbLoading != null) pbLoading.setVisibility(View.GONE);
        if (tvAvailabilityNotice != null) tvAvailabilityNotice.setVisibility(View.GONE);
        if (btnBsBack != null) {
            btnBsBack.setVisibility(getOnBackPressedAction() != null ? View.VISIBLE : View.GONE);
        }
        tvTitle.setText("Скачивание серий");
        tvSubtitle.setText("Озвучка и качество");

        if (layoutStep2.getVisibility() == View.VISIBLE) {
            layoutStep2.animate()
                .alpha(0f)
                .translationX(100f)
                .setDuration(180)
                .withEndAction(() -> {
                    layoutStep2.setVisibility(View.GONE);
                    layoutStep1.setTranslationX(-100f);
                    layoutStep1.setAlpha(0f);
                    layoutStep1.setVisibility(View.VISIBLE);
                    layoutStep1.animate()
                        .alpha(1f)
                        .translationX(0f)
                        .setDuration(180)
                        .withEndAction(() -> focusStep1OnTv())
                        .start();
                })
                .start();
        } else {
            layoutStep1.setVisibility(View.VISIBLE);
            layoutStep2.setVisibility(View.GONE);
            focusStep1OnTv();
        }
    }

    private void showStep2() {
        btnBsBack.setVisibility(View.VISIBLE);
        tvTitle.setText("Выбор серий");
        if (tvSubtitle != null) {
            String voiceoverName = (selectedVoiceover != null ? selectedVoiceover.teamName : "Озвучка");
            String qualityName = selectedQuality != null ? selectedQuality : "";
            tvSubtitle.setText(voiceoverName + " • " + qualityName);
        }
        updateDownloadButtonText();

        if (selectedVoiceover != null) {
            checkVoiceoverAvailability(selectedVoiceover);
        }

        if (layoutStep1.getVisibility() == View.VISIBLE) {
            layoutStep1.animate()
                .alpha(0f)
                .translationX(-100f)
                .setDuration(180)
                .withEndAction(() -> {
                    layoutStep1.setVisibility(View.GONE);
                    layoutStep2.setTranslationX(100f);
                    layoutStep2.setAlpha(0f);
                    layoutStep2.setVisibility(View.VISIBLE);
                    layoutStep2.animate()
                        .alpha(1f)
                        .translationX(0f)
                        .setDuration(180)
                        .withEndAction(() -> focusStep2OnTv())
                        .start();
                })
                .start();
        } else {
            layoutStep1.setVisibility(View.GONE);
            layoutStep2.setVisibility(View.VISIBLE);
            focusStep2OnTv();
        }
    }

    private void focusStep1OnTv() {
        View root = getView();
        if (root != null && TvDeviceUtils.isTv(root.getContext())) {
            root.post(() -> TvFocusHelper.requestInitialFocus(
                    layoutStep1, R.id.rvVoiceovers, R.id.chipPlayerAnimelib, R.id.btnNextStep));
        }
    }

    private void focusStep2OnTv() {
        View root = getView();
        if (root != null && TvDeviceUtils.isTv(root.getContext())) {
            root.post(() -> TvFocusHelper.requestInitialFocus(
                    layoutStep2, R.id.rvEpisodes, R.id.btnDownload, R.id.btnSelectAll));
        }
    }

    private void setupPlayerChips() {
        chipPlayerAnimelib.setOnClickListener(v -> {
            if (!"animelib".equalsIgnoreCase(selectedPlayerType)) {
                selectedPlayerType = "animelib";
                updatePlayerChipsUI(true);
                updateVoiceoversForSelectedPlayer();
            }
        });

        chipPlayerKodik.setOnClickListener(v -> {
            if (!"kodik".equalsIgnoreCase(selectedPlayerType)) {
                selectedPlayerType = "kodik";
                updatePlayerChipsUI(true);
                updateVoiceoversForSelectedPlayer();
            }
        });

        updatePlayerChipsUI(false);
    }

    private void updatePlayerChipsUI() {
        updatePlayerChipsUI(false);
    }

    private void updatePlayerChipsUI(boolean animate) {
        if (!isAdded() || getContext() == null) return;

        boolean hasAnimelib = false;
        boolean hasKodik = false;

        if (currentPlayers != null) {
            for (EpisodeResponse.PlayerData p : currentPlayers) {
                if (p != null && p.getPlayer() != null) {
                    String pType = p.getPlayer().toLowerCase();
                    if (pType.contains("animelib")) {
                        hasAnimelib = true;
                    }
                    if (pType.contains("kodik")) {
                        hasKodik = true;
                    }
                }
            }
        }

        for (VoiceoverOption vo : allVoiceovers) {
            if (vo != null && vo.playerType != null) {
                if (vo.playerType.contains("animelib")) hasAnimelib = true;
                if (vo.playerType.contains("kodik")) hasKodik = true;
            }
        }

        if (!hasAnimelib && !hasKodik) {
            hasAnimelib = true;
            hasKodik = true;
        }

        if (chipPlayerAnimelib != null) {
            chipPlayerAnimelib.setVisibility(hasAnimelib ? View.VISIBLE : View.GONE);
        }
        if (chipPlayerKodik != null) {
            chipPlayerKodik.setVisibility(hasKodik ? View.VISIBLE : View.GONE);
        }

        if ("animelib".equalsIgnoreCase(selectedPlayerType) && !hasAnimelib && hasKodik) {
            selectedPlayerType = "kodik";
        } else if ("kodik".equalsIgnoreCase(selectedPlayerType) && !hasKodik && hasAnimelib) {
            selectedPlayerType = "animelib";
        }

        List<TextView> visiblePlayers = new ArrayList<>();
        if (chipPlayerAnimelib != null && hasAnimelib) visiblePlayers.add(chipPlayerAnimelib);
        if (chipPlayerKodik != null && hasKodik) visiblePlayers.add(chipPlayerKodik);

        boolean animelibSelected = "animelib".equalsIgnoreCase(selectedPlayerType);
        updateConnectedExpressiveRow(visiblePlayers, chip ->
                (chip == chipPlayerAnimelib) ? animelibSelected : !animelibSelected, animate);
    }

    private void setupQualityChips() {
        View.OnClickListener listener = v -> {
            TextView tv = (TextView) v;
            String clickedQuality = tv.getText().toString();
            if (!clickedQuality.equalsIgnoreCase(selectedQuality)) {
                selectedQuality = clickedQuality;
                updateQualityChipsUI(true);
            }
        };

        if (chipQ2160 != null) chipQ2160.setOnClickListener(listener);
        if (chipQ1080 != null) chipQ1080.setOnClickListener(listener);
        if (chipQ720 != null) chipQ720.setOnClickListener(listener);
        if (chipQ480 != null) chipQ480.setOnClickListener(listener);
        if (chipQ360 != null) chipQ360.setOnClickListener(listener);

        updateQualityChipsUI(false);
    }

    private void updateQualityChipsUI() {
        updateQualityChipsUI(false);
    }

    private void updateQualityChipsUI(boolean animate) {
        List<TextView> allChips = new ArrayList<>();
        if (chipQ2160 != null) allChips.add(chipQ2160);
        if (chipQ1080 != null) allChips.add(chipQ1080);
        if (chipQ720 != null) allChips.add(chipQ720);
        if (chipQ480 != null) allChips.add(chipQ480);
        if (chipQ360 != null) allChips.add(chipQ360);
        allChips.addAll(dynamicQualityChips);

        if (!isAdded() || getContext() == null) return;

        List<TextView> visibleChips = new ArrayList<>();
        for (TextView chip : allChips) {
            if (chip != null && chip.getVisibility() == View.VISIBLE) {
                visibleChips.add(chip);
            }
        }

        updateConnectedExpressiveRow(visibleChips,
                chip -> chip.getText().toString().equalsIgnoreCase(selectedQuality), animate);
    }

    private interface ChipActivePredicate {
        boolean isActive(TextView chip);
    }

    private void updateConnectedExpressiveRow(List<TextView> visibleChips,
                                              ChipActivePredicate predicate,
                                              boolean animate) {
        if (!isAdded() || getContext() == null || visibleChips.isEmpty()) return;
        float density = getResources().getDisplayMetrics().density;
        float outerPx = CHIP_CORNER_OUTER_DP * density;
        float innerPx = CHIP_CORNER_INNER_DP * density;
        float pillPx = CHIP_CORNER_ACTIVE_PILL_DP * density;
        int gapPx = (int) (4 * density);

        int count = visibleChips.size();
        for (int i = 0; i < count; i++) {
            TextView chip = visibleChips.get(i);
            boolean isFirst = (i == 0);
            boolean isLast = (i == count - 1);

            ViewGroup.LayoutParams rawLp = chip.getLayoutParams();
            if (rawLp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) rawLp;
                int desiredMarginEnd = isLast ? 0 : gapPx;
                if (mlp.getMarginEnd() != desiredMarginEnd) {
                    mlp.setMarginEnd(desiredMarginEnd);
                    chip.setLayoutParams(mlp);
                }
            }

            float leftRadius = isFirst ? outerPx : innerPx;
            float rightRadius = isLast ? outerPx : innerPx;
            float[] inactiveRadii = new float[]{
                    leftRadius, leftRadius,
                    rightRadius, rightRadius,
                    rightRadius, rightRadius,
                    leftRadius, leftRadius
            };

            boolean active = predicate.isActive(chip);
            ExpressivePillState state = expressiveChipStates.get(chip);
            if (state == null) {
                GradientDrawable shape = new GradientDrawable();
                shape.setShape(GradientDrawable.RECTANGLE);
                RippleDrawable ripple = new RippleDrawable(
                        ColorStateList.valueOf(ContextCompat.getColor(requireContext(), R.color.ds_ripple)),
                        shape,
                        null
                );
                chip.setBackground(ripple);
                state = new ExpressivePillState(chip, shape, ripple, inactiveRadii, pillPx, active);
                expressiveChipStates.put(chip, state);
                applyExpressiveChipVisual(state, active ? 1f : 0f);
            } else {
                state.inactiveRadii = inactiveRadii;
                if (animate && state.targetActive != active) {
                    state.targetActive = active;
                    animateExpressiveChipState(state, active);
                } else {
                    if (state.animator != null) {
                        state.animator.cancel();
                        state.animator = null;
                    }
                    state.targetActive = active;
                    applyExpressiveChipVisual(state, active ? 1f : 0f);
                }
            }
            chip.setSelected(active);
        }
    }

    private void animateExpressiveChipState(ExpressivePillState state, boolean active) {
        if (state.animator != null) {
            state.animator.cancel();
        }
        float start = state.progress;
        float end = active ? 1f : 0f;
        ValueAnimator animator = ValueAnimator.ofFloat(start, end);
        animator.setDuration(EXPRESSIVE_MORPH_DURATION_MS);
        animator.setInterpolator(new FastOutSlowInInterpolator());
        animator.addUpdateListener(anim -> applyExpressiveChipVisual(state, (float) anim.getAnimatedValue()));
        state.animator = animator;
        animator.start();
    }

    private void applyExpressiveChipVisual(ExpressivePillState state, float progress) {
        if (!isAdded() || getContext() == null) return;
        state.progress = progress;

        float[] radii = new float[8];
        for (int i = 0; i < 8; i++) {
            radii[i] = state.inactiveRadii[i] + (state.activeRadius - state.inactiveRadii[i]) * progress;
        }
        state.shape.setCornerRadii(radii);

        Context ctx = requireContext();
        int inactiveBg = DesignTokens.color(ctx, R.color.ds_bg_surface_elevated);
        int activeBg = DesignTokens.color(ctx, R.color.ds_accent);
        int inactiveStroke = DesignTokens.color(ctx, R.color.ds_border_subtle);
        int activeStroke = DesignTokens.color(ctx, R.color.ds_accent);
        int inactiveText = DesignTokens.color(ctx, R.color.ds_text_primary);
        int activeText = DesignTokens.color(ctx, R.color.ds_text_on_accent);

        ArgbEvaluator evaluator = new ArgbEvaluator();
        int currentBg = (int) evaluator.evaluate(progress, inactiveBg, activeBg);
        int currentStroke = (int) evaluator.evaluate(progress, inactiveStroke, activeStroke);
        int currentText = (int) evaluator.evaluate(progress, inactiveText, activeText);

        state.shape.setColor(currentBg);
        state.shape.setStroke(Math.max(1, DesignTokens.dimenPx(ctx, R.dimen.ds_stroke_hairline)), currentStroke);
        state.view.setTextColor(currentText);

        int rippleColor = DesignTokens.color(ctx,
                progress >= 0.5f ? R.color.ds_ripple_on_dark_strong : R.color.ds_ripple);
        state.ripple.setColor(ColorStateList.valueOf(rippleColor));
    }

    private EpisodeResponse.PlayerData getSelectedPlayerData() {
        if (currentPlayers == null || currentPlayers.isEmpty()) {
            return null;
        }
        if (selectedVoiceover != null) {
            if (selectedVoiceover.playerId > 0) {
                for (EpisodeResponse.PlayerData p : currentPlayers) {
                    if (p != null && p.getId() == selectedVoiceover.playerId && matchesSelectedPlayerType(p)) {
                        return p;
                    }
                }
            }
            for (EpisodeResponse.PlayerData p : currentPlayers) {
                if (p != null && matchesSelectedPlayerType(p) && p.getTeam() != null) {
                    int pTeamId = p.getTeam().getId();
                    boolean matchTeam;
                    if (selectedVoiceover.teamId > 0 && pTeamId > 0) {
                        matchTeam = (pTeamId == selectedVoiceover.teamId);
                    } else {
                        matchTeam = (p.getTeam().getName() != null && selectedVoiceover.teamName != null
                                && p.getTeam().getName().trim().equalsIgnoreCase(selectedVoiceover.teamName.trim()));
                    }
                    int pTransId = p.getTranslationType() != null ? p.getTranslationType().getId() : 0;
                    boolean matchTrans = (selectedVoiceover.translationTypeId <= 0 || pTransId <= 0
                            || pTransId == selectedVoiceover.translationTypeId);
                    if (matchTeam && matchTrans) {
                        return p;
                    }
                }
            }
        }
        for (EpisodeResponse.PlayerData p : currentPlayers) {
            if (p != null && matchesSelectedPlayerType(p)) {
                return p;
            }
        }
        return null;
    }

    private boolean matchesSelectedPlayerType(EpisodeResponse.PlayerData p) {
        if (p == null || p.getPlayer() == null || selectedPlayerType == null) {
            return false;
        }
        String pLower = p.getPlayer().toLowerCase();
        return p.getPlayer().equalsIgnoreCase(selectedPlayerType)
                || ("animelib".equalsIgnoreCase(selectedPlayerType) && pLower.contains("animelib"))
                || ("kodik".equalsIgnoreCase(selectedPlayerType) && pLower.contains("kodik"));
    }

    private void updateAvailableQualities() {
        EpisodeResponse.PlayerData playerData = getSelectedPlayerData();
        Set<String> availableQualities = new HashSet<>();

        if (playerData != null) {
            if (playerData.getVideo() != null && playerData.getVideo().getQuality() != null && !playerData.getVideo().getQuality().isEmpty()) {
                for (EpisodeResponse.QualityData qd : playerData.getVideo().getQuality()) {
                    if (qd != null && qd.getQuality() > 0) {
                        availableQualities.add(String.valueOf(qd.getQuality()));
                    }
                }
            }

            if (availableQualities.isEmpty() && playerData.getSrc() != null && !playerData.getSrc().isEmpty()) {
                String src = playerData.getSrc();
                if (kodikQualitiesCache.containsKey(src)) {
                    availableQualities.addAll(kodikQualitiesCache.get(src));
                } else if ("kodik".equalsIgnoreCase(selectedPlayerType) || src.contains("kodik")) {
                    apiService.fetchKodikVideoLinks(src, new ApiService.KodikVideoCallback() {
                        @Override
                        public void onKodikVideoReceived(KodikResponse response) {
                            if (response != null && response.getData() != null && !response.getData().isEmpty()) {
                                Set<String> fetched = new HashSet<>(response.getData().keySet());
                                kodikQualitiesCache.put(src, fetched);
                                if (isAdded() && getActivity() != null) {
                                    getActivity().runOnUiThread(() -> updateAvailableQualities());
                                }
                            }
                        }

                        @Override
                        public void onError(String error) {
                        }
                    });
                }
            }
        }

        applyQualityFilter(availableQualities);
    }

    private void applyQualityFilter(Set<String> availableQualities) {
        if (!isAdded() || getContext() == null) return;

        if (cgQualities != null && !dynamicQualityChips.isEmpty()) {
            for (TextView dynamicChip : dynamicQualityChips) {
                ExpressivePillState stale = expressiveChipStates.remove(dynamicChip);
                if (stale != null && stale.animator != null) {
                    stale.animator.cancel();
                }
                cgQualities.removeView(dynamicChip);
            }
            dynamicQualityChips.clear();
        }

        TextView[] standardChips = new TextView[]{chipQ2160, chipQ1080, chipQ720, chipQ480, chipQ360};
        String[] standardKeys = new String[]{"2160", "1080", "720", "480", "360"};

        if (availableQualities == null || availableQualities.isEmpty()) {
            for (TextView chip : standardChips) {
                if (chip != null) chip.setVisibility(View.VISIBLE);
            }
            updateQualityChipsUI();
            return;
        }

        List<String> sortedQualities = new ArrayList<>(availableQualities);
        Collections.sort(sortedQualities, (q1, q2) -> {
            try {
                return Integer.compare(Integer.parseInt(q2), Integer.parseInt(q1));
            } catch (NumberFormatException e) {
                return q2.compareTo(q1);
            }
        });

        for (TextView chip : standardChips) {
            if (chip != null) chip.setVisibility(View.GONE);
        }

        for (String qKey : sortedQualities) {
            boolean matched = false;
            for (int i = 0; i < standardKeys.length; i++) {
                if (standardKeys[i].equalsIgnoreCase(qKey)) {
                    if (standardChips[i] != null) {
                        standardChips[i].setVisibility(View.VISIBLE);
                    }
                    matched = true;
                    break;
                }
            }

            if (!matched && cgQualities != null) {
                TextView dynamicChip = createDynamicQualityChip(qKey);
                dynamicQualityChips.add(dynamicChip);
                cgQualities.addView(dynamicChip);
            }
        }

        boolean isSelectedAvailable = false;
        for (String qKey : sortedQualities) {
            if (selectedQuality != null && selectedQuality.equalsIgnoreCase(qKey + "p")) {
                isSelectedAvailable = true;
                break;
            }
        }

        if (!isSelectedAvailable && !sortedQualities.isEmpty()) {
            selectedQuality = sortedQualities.get(0) + "p";
        }

        updateQualityChipsUI();
    }

    private TextView createDynamicQualityChip(String qualityKey) {
        Context ctx = requireContext();
        TextView chip = new TextView(ctx);
        float density = getResources().getDisplayMetrics().density;
        chip.setText(qualityKey + "p");
        chip.setTextSize(TypedValue.COMPLEX_UNIT_PX, DesignTokens.dimen(ctx, R.dimen.ds_text_body));
        chip.setTypeface(androidx.core.content.res.ResourcesCompat.getFont(ctx, R.font.open_sans_bold), android.graphics.Typeface.BOLD);
        chip.setGravity(android.view.Gravity.CENTER);
        chip.setMinWidth((int) (64 * density));
        chip.setTextColor(DesignTokens.color(ctx, R.color.ds_text_primary));
        int pdH = DesignTokens.dimenPx(ctx, R.dimen.ds_space_md);
        chip.setPadding(pdH, 0, pdH, 0);
        chip.setClickable(true);
        chip.setFocusable(true);
        if (TvDeviceUtils.isTv(ctx)) {
            TvFocusHelper.applyRectFocus(chip);
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                DesignTokens.dimenPx(ctx, R.dimen.ds_button_height_sm)
        );
        lp.setMarginEnd(DesignTokens.dimenPx(ctx, R.dimen.ds_space_xs));
        chip.setLayoutParams(lp);

        chip.setOnClickListener(v -> {
            String clickedQuality = qualityKey + "p";
            if (!clickedQuality.equalsIgnoreCase(selectedQuality)) {
                selectedQuality = clickedQuality;
                updateQualityChipsUI(true);
            }
        });
        return chip;
    }

    private void parseAllVoiceovers() {
        allVoiceovers.clear();
        Set<String> addedKeys = new HashSet<>();

        if (currentPlayers != null) {
            for (EpisodeResponse.PlayerData p : currentPlayers) {
                if (p != null && p.getTeam() != null) {
                    String pType = p.getPlayer() != null ? p.getPlayer().toLowerCase() : "animelib";
                    String rawName = p.getTeam().getName();
                    String title = rawName != null ? rawName : "";
                    int teamId = p.getTeam().getId();
                    int playerId = p.getId();
                    int transId = p.getTranslationType() != null ? p.getTranslationType().getId() : 0;
                    String transLabel = p.getTranslationType() != null ? p.getTranslationType().getLabel() : null;

                    String key = playerId > 0
                            ? (pType + "_pid_" + playerId)
                            : (pType + "_tid_" + teamId + "_tr_" + transId + "_name_" + title.trim().toLowerCase());
                    if (!addedKeys.contains(key)) {
                        addedKeys.add(key);
                        String coverUrl = p.getCoverUrl();
                        String qualitiesStr = "";
                        if (p.getVideo() != null && p.getVideo().getQuality() != null && !p.getVideo().getQuality().isEmpty()) {
                            List<String> qList = new ArrayList<>();
                            for (EpisodeResponse.QualityData qd : p.getVideo().getQuality()) {
                                if (qd != null && qd.getQuality() > 0) {
                                    qList.add(qd.getQuality() + "p");
                                }
                            }
                            if (!qList.isEmpty()) {
                                qualitiesStr = String.join(", ", qList);
                            }
                        }
                        allVoiceovers.add(new VoiceoverOption(
                                title, rawName, teamId, playerId, transId, transLabel, pType, coverUrl, qualitiesStr));
                    }
                }
            }
        }
    }

    private void setupVoiceoversList() {
        rvVoiceovers.setLayoutManager(new LinearLayoutManager(requireContext()));
        rvVoiceovers.setNestedScrollingEnabled(false);
        voiceoverAdapter = new VoiceoverAdapter();
        rvVoiceovers.setAdapter(voiceoverAdapter);

        updateVoiceoversForSelectedPlayer();
    }

    private void updateVoiceoversForSelectedPlayer() {
        displayedVoiceovers.clear();

        for (VoiceoverOption vo : allVoiceovers) {
            if (vo.playerType.equalsIgnoreCase(selectedPlayerType) ||
               ("animelib".equalsIgnoreCase(selectedPlayerType) && vo.playerType.contains("animelib")) ||
               ("kodik".equalsIgnoreCase(selectedPlayerType) && vo.playerType.contains("kodik"))) {
                displayedVoiceovers.add(vo);
            }
        }

        if (displayedVoiceovers.isEmpty()) {
            // Default fallback for chosen player
            String defaultTeamName = "animelib".equalsIgnoreCase(selectedPlayerType) ? "Основная озвучка (AnimeLib)" : "Основная озвучка (Kodik)";
            String defaultQualities = "kodik".equalsIgnoreCase(selectedPlayerType) ? "720p, 480p, 360p" : "1080p, 720p, 480p, 360p";
            displayedVoiceovers.add(new VoiceoverOption(defaultTeamName, defaultTeamName, 0, selectedPlayerType, null, defaultQualities));
        }

        selectedVoiceover = displayedVoiceovers.get(0);
        if (voiceoverAdapter != null) {
            voiceoverAdapter.notifyDataSetChanged();
        }
        updateAvailableQualities();
    }

    private void setupEpisodesList() {
        checkItems.clear();
        if (episodeItems != null && !episodeItems.isEmpty()) {
            for (EpisodesListResponse.EpisodeItem ep : episodeItems) {
                checkItems.add(new EpisodeCheckItem(ep, true, true, false));
            }
        }

        rvEpisodes.setLayoutManager(new GridLayoutManager(requireContext(), 3));
        rvEpisodes.setNestedScrollingEnabled(false);
        rvEpisodes.setItemAnimator(null);
        episodeAdapter = new EpisodeAdapter();
        rvEpisodes.setAdapter(episodeAdapter);
        updateDownloadButtonText();

        if ((episodeItems == null || episodeItems.isEmpty()) && animeId != null) {
            fetchEpisodesFromApi();
        }
    }

    private void fetchEpisodesFromApi() {
        if (pbLoading != null) pbLoading.setVisibility(View.VISIBLE);
        apiService.fetchEpisodesList(animeId, new ApiService.EpisodesCallback() {
            @Override
            public void onEpisodesReceived(EpisodesListResponse response) {
                if (isAdded() && getActivity() != null) {
                    getActivity().runOnUiThread(() -> {
                        if (pbLoading != null) pbLoading.setVisibility(View.GONE);
                        if (response != null && response.getData() != null) {
                            episodeItems = response.getData();
                            checkItems.clear();
                            for (EpisodesListResponse.EpisodeItem ep : episodeItems) {
                                checkItems.add(new EpisodeCheckItem(ep, true, true, false));
                            }
                            if (episodeAdapter != null) episodeAdapter.notifyDataSetChanged();
                            if (selectedVoiceover != null && layoutStep2 != null && layoutStep2.getVisibility() == View.VISIBLE) {
                                checkVoiceoverAvailability(selectedVoiceover);
                            } else {
                                updateDownloadButtonText();
                            }
                        }
                    });
                }
            }

            @Override
            public void onError(String error) {
                if (isAdded() && getActivity() != null) {
                    getActivity().runOnUiThread(() -> {
                        if (pbLoading != null) pbLoading.setVisibility(View.GONE);
                        showErrorAlertDialog("Ошибка загрузки озвучек", "Не удалось загрузить список серий и озвучек.", () -> fetchEpisodesFromApi());
                    });
                }
            }
        });
    }

    private void showErrorAlertDialog(String title, String message, Runnable retryAction) {
        if (!isAdded() || getContext() == null) return;
        try {
            View dialogView = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_video_error, null);
            TextView titleTv = dialogView.findViewById(R.id.errorTitleText);
            TextView messageTv = dialogView.findViewById(R.id.errorMessageText);
            TextView detailsTv = dialogView.findViewById(R.id.errorPlayerDetailsText);
            com.google.android.material.button.MaterialButton retryBtn = dialogView.findViewById(R.id.retryButton);
            com.google.android.material.button.MaterialButton exitBtn = dialogView.findViewById(R.id.exitButton);
            ImageButton closeCrossBtn = dialogView.findViewById(R.id.closeErrorCrossButton);

            if (titleTv != null && title != null) titleTv.setText(title);
            if (messageTv != null && message != null) messageTv.setText(message);
            if (detailsTv != null) detailsTv.setVisibility(View.GONE);

            dismissActiveErrorDialog();
            androidx.appcompat.app.AlertDialog.Builder builder = new androidx.appcompat.app.AlertDialog.Builder(requireContext());
            builder.setView(dialogView);
            androidx.appcompat.app.AlertDialog dialog = builder.create();
            activeErrorDialog = dialog;
            dialog.setOnDismissListener(d -> {
                if (activeErrorDialog == dialog) {
                    activeErrorDialog = null;
                }
            });

            if (dialog.getWindow() != null) {
                dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
            }

            if (exitBtn != null) {
                exitBtn.setOnClickListener(v -> dialog.dismiss());
            }

            if (retryBtn != null) {
                retryBtn.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (retryAction != null) {
                        retryAction.run();
                    }
                });
            }

            if (closeCrossBtn != null) {
                closeCrossBtn.setOnClickListener(v -> dialog.dismiss());
            }

            if (TvDeviceUtils.isTv(requireContext())) {
                TvFocusHelper.applyFocusTree(dialogView);
            }
            dialog.show();
            if (TvDeviceUtils.isTv(requireContext())) {
                dialogView.post(() -> TvFocusHelper.requestInitialFocus(dialogView, R.id.retryButton, R.id.exitButton));
            }
        } catch (Exception e) {
            com.example.animelib.util.CustomToast.show(requireContext(), message);
        }
    }

    private void checkVoiceoverAvailability(VoiceoverOption option) {
        if (option == null) return;
        final int gen = availabilityCheckGeneration.incrementAndGet();
        isCheckingVoiceoverAvailability = true;
        hadAvailabilityRateLimitOrError = false;
        if (pbLoading != null) pbLoading.setVisibility(View.VISIBLE);
        updateAvailabilityNotice();
        if (backgroundExecutor.isShutdown()) {
            isCheckingVoiceoverAvailability = false;
            if (pbLoading != null) pbLoading.setVisibility(View.GONE);
            updateAvailabilityNotice();
            return;
        }

        for (EpisodeCheckItem item : checkItems) {
            if (item != null) {
                item.isUserManuallyToggled = false;
            }
        }

        // Snapshot list on UI thread to avoid ConcurrentModificationException and field races
        final List<EpisodeCheckItem> snapshot = new ArrayList<>(checkItems);
        final String targetAnimeId = animeId;
        final VoiceoverOption targetOption = option;
        final int openEpisodeId = sourceEpisodeId;
        final ApiService serviceRef = apiService;

        backgroundExecutor.execute(() -> {
            if (availabilityCheckGeneration.get() != gen) return;

            List<DownloadService.TaskProgressItem> activeTasks = DownloadService.getActiveTaskItems();
            List<DownloadedEpisodeEntity> animeDownloads = databaseManager != null
                    ? databaseManager.getEpisodesForAnimeSync(targetAnimeId)
                    : Collections.emptyList();
            int size = snapshot.size();
            boolean[] downloadedFlags = new boolean[size];
            boolean[] downloadingFlags = new boolean[size];
            boolean[] availableFlags = new boolean[size];
            boolean[] verifiedFlags = new boolean[size];
            final List<Integer> pendingIndices = new ArrayList<>();

            for (int i = 0; i < size; i++) {
                EpisodeCheckItem item = snapshot.get(i);
                if (item == null || item.episode == null) continue;
                int epId = item.episode.getId();
                String epNum = item.episode.getNumber();
                int targetPlayerIdForEp = (openEpisodeId > 0 && epId == openEpisodeId) ? targetOption.playerId : 0;

                DownloadedEpisodeEntity downloaded = com.example.animelib.controllers.PlayerDownloadController.findDownloadedEpisodeForVoiceoverIds(
                        animeDownloads,
                        epId,
                        epNum,
                        targetPlayerIdForEp,
                        targetOption.teamId,
                        targetOption.teamName,
                        targetOption.playerType,
                        targetOption.translationTypeLabel
                );

                boolean isDownloadingOrQueued = false;
                if (activeTasks != null) {
                    for (DownloadService.TaskProgressItem activeItem : activeTasks) {
                        if (activeItem.task != null &&
                            java.util.Objects.equals(activeItem.task.getAnimeId(), targetAnimeId) &&
                            (activeItem.task.getEpisodeId() == epId || java.util.Objects.equals(activeItem.task.getEpisodeNumber(), epNum)) &&
                            (activeItem.status == DownloadService.TaskProgressItem.STATUS_WAITING ||
                             activeItem.status == DownloadService.TaskProgressItem.STATUS_DOWNLOADING) &&
                            isTaskMatchingVoiceover(activeItem.task, targetOption, targetPlayerIdForEp)) {
                            isDownloadingOrQueued = true;
                            break;
                        }
                    }
                }

                boolean hasValidFile = false;
                if (downloaded != null && downloaded.getLocalFilePath() != null) {
                    java.io.File localFile = new java.io.File(downloaded.getLocalFilePath());
                    hasValidFile = localFile.exists() && localFile.length() > 0;
                }

                downloadedFlags[i] = hasValidFile;
                downloadingFlags[i] = isDownloadingOrQueued;

                List<EpisodeResponse.PlayerData> cachedPlayers = resolveCachedEpisodePlayers(epId);
                if (cachedPlayers != null) {
                    verifiedFlags[i] = true;
                    availableFlags[i] = isVoiceoverAvailableInPlayers(cachedPlayers, targetOption, targetPlayerIdForEp);
                } else if (epId > 0 && serviceRef != null) {
                    verifiedFlags[i] = false;
                    availableFlags[i] = true;
                    pendingIndices.add(i);
                } else {
                    verifiedFlags[i] = true;
                    availableFlags[i] = true;
                }
            }

            if (availabilityCheckGeneration.get() != gen) return;

            final boolean hasPendingChecks = !pendingIndices.isEmpty();
            if (isAdded() && getActivity() != null) {
                getActivity().runOnUiThread(() -> {
                    if (!isAdded() || availabilityCheckGeneration.get() != gen) return;
                    for (int i = 0; i < size; i++) {
                        EpisodeCheckItem item = snapshot.get(i);
                        if (item == null) continue;
                        item.isAlreadyDownloaded = downloadedFlags[i];
                        item.isDownloading = downloadingFlags[i];
                        item.isAvailable = availableFlags[i];
                        item.isVoiceoverVerified = verifiedFlags[i];
                        if (!item.isUserManuallyToggled || !item.isAvailable || item.isAlreadyDownloaded || item.isDownloading) {
                            item.isChecked = item.isAvailable && !item.isAlreadyDownloaded && !item.isDownloading;
                        }
                    }
                    isCheckingVoiceoverAvailability = hasPendingChecks;
                    if (!hasPendingChecks && pbLoading != null) {
                        pbLoading.setVisibility(View.GONE);
                    }
                    if (episodeAdapter != null) episodeAdapter.notifyDataSetChanged();
                    updateDownloadButtonText();
                    updateAvailabilityNotice();
                });
            }

            if (!hasPendingChecks) {
                return;
            }

            final AtomicInteger cursor = new AtomicInteger(0);
            final AtomicBoolean rateLimitAbort = new AtomicBoolean(false);
            final AtomicBoolean hadErrorOrLimit = new AtomicBoolean(false);
            final int workerCount = Math.min(3, pendingIndices.size());
            final CountDownLatch workersLatch = new CountDownLatch(workerCount);

            for (int w = 0; w < workerCount; w++) {
                if (episodeCheckPool.isShutdown()) {
                    workersLatch.countDown();
                    continue;
                }
                episodeCheckPool.execute(() -> {
                    try {
                        while (availabilityCheckGeneration.get() == gen
                                && !rateLimitAbort.get()
                                && !Thread.currentThread().isInterrupted()) {
                            int pos = cursor.getAndIncrement();
                            if (pos >= pendingIndices.size()) {
                                break;
                            }
                            final int itemIndex = pendingIndices.get(pos);
                            final EpisodeCheckItem item = snapshot.get(itemIndex);
                            if (item == null || item.episode == null || item.episode.getId() <= 0) {
                                continue;
                            }
                            int epId = item.episode.getId();
                            int targetPlayerIdForEp = (openEpisodeId > 0 && epId == openEpisodeId) ? targetOption.playerId : 0;

                            ApiService.EpisodeDataSyncResult res = serviceRef.fetchEpisodeDataSyncWithStatus(epId);
                            if (res.rateLimited && availabilityCheckGeneration.get() == gen && !rateLimitAbort.get()) {
                                try {
                                    Thread.sleep(1200L);
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                    break;
                                }
                                if (availabilityCheckGeneration.get() != gen) break;
                                res = serviceRef.fetchEpisodeDataSyncWithStatus(epId);
                                if (res.rateLimited) {
                                    hadErrorOrLimit.set(true);
                                    rateLimitAbort.set(true);
                                    break;
                                }
                            }

                            if (availabilityCheckGeneration.get() != gen) {
                                break;
                            }

                            if (res.success && res.response != null && res.response.getData() != null) {
                                List<EpisodeResponse.PlayerData> players = res.response.getData().getPlayers();
                                if (players == null) {
                                    players = Collections.emptyList();
                                }
                                episodePlayersCache.put(epId, players);
                                final boolean epAvailable = isVoiceoverAvailableInPlayers(players, targetOption, targetPlayerIdForEp);

                                if (isAdded() && getActivity() != null) {
                                    getActivity().runOnUiThread(() -> {
                                        if (!isAdded() || availabilityCheckGeneration.get() != gen) return;
                                        item.isVoiceoverVerified = true;
                                        item.isAvailable = epAvailable;
                                        if (!epAvailable) {
                                            item.isChecked = false;
                                        } else if (!item.isUserManuallyToggled) {
                                            item.isChecked = !item.isAlreadyDownloaded && !item.isDownloading;
                                        }
                                        if (episodeAdapter != null && itemIndex >= 0 && itemIndex < checkItems.size()) {
                                            episodeAdapter.notifyItemChanged(itemIndex);
                                        }
                                        updateDownloadButtonText();
                                        updateAvailabilityNotice();
                                    });
                                }
                            } else {
                                hadErrorOrLimit.set(true);
                            }
                        }
                    } finally {
                        workersLatch.countDown();
                    }
                });
            }

            try {
                workersLatch.await();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }

            if (availabilityCheckGeneration.get() != gen) return;
            if (isAdded() && getActivity() != null) {
                getActivity().runOnUiThread(() -> {
                    if (!isAdded() || availabilityCheckGeneration.get() != gen) return;
                    isCheckingVoiceoverAvailability = false;
                    hadAvailabilityRateLimitOrError = hadErrorOrLimit.get();
                    if (pbLoading != null) pbLoading.setVisibility(View.GONE);
                    updateDownloadButtonText();
                    updateAvailabilityNotice();
                });
            }
        });
    }

    @Nullable
    private List<EpisodeResponse.PlayerData> resolveCachedEpisodePlayers(int epId) {
        if (epId <= 0) return null;
        List<EpisodeResponse.PlayerData> local = episodePlayersCache.get(epId);
        if (local != null) {
            return local;
        }
        EpisodeResponse cached = ApiCacheManager.EPISODE_DATA.getValid(epId, 5L * 60L * 1000L);
        if (cached != null && cached.getData() != null) {
            List<EpisodeResponse.PlayerData> players = cached.getData().getPlayers();
            if (players == null) {
                players = Collections.emptyList();
            }
            episodePlayersCache.put(epId, players);
            return players;
        }
        return null;
    }

    private static boolean isVoiceoverAvailableInPlayers(@Nullable List<EpisodeResponse.PlayerData> players,
                                                         @NonNull VoiceoverOption option,
                                                         int targetPlayerIdForEp) {
        EpisodeResponse.PlayerData matched = DownloadsManager.findMatchingPlayer(
                players,
                option.playerType,
                targetPlayerIdForEp,
                option.teamId,
                option.translationTypeId,
                option.teamName
        );
        return matched != null && DownloadsManager.isPlayerPlayable(matched);
    }

    private static boolean isTaskMatchingVoiceover(DownloadTask task, VoiceoverOption option, int targetPlayerIdForEp) {
        if (task == null || option == null) return false;
        String taskPlayerType = task.getPlayerType() != null ? task.getPlayerType().trim() : "";
        String optPlayerType = option.playerType != null ? option.playerType.trim() : "";
        if (!taskPlayerType.isEmpty() && !optPlayerType.isEmpty() && !taskPlayerType.equalsIgnoreCase(optPlayerType)) {
            return false;
        }
        if (targetPlayerIdForEp > 0 && task.getPlayerId() > 0) {
            return task.getPlayerId() == targetPlayerIdForEp;
        }
        if (option.teamId > 0 && task.getTeamId() > 0) {
            if (task.getTeamId() != option.teamId) {
                return false;
            }
            if (option.translationTypeId > 0 && task.getTranslationTypeId() > 0
                    && task.getTranslationTypeId() != option.translationTypeId) {
                return false;
            }
            return true;
        }
        String taskTeam = task.getTeamName() != null ? task.getTeamName().trim() : "";
        String optTeam = option.teamName != null ? option.teamName.trim() : "";
        if (!taskTeam.isEmpty() && !optTeam.isEmpty()) {
            return taskTeam.equalsIgnoreCase(optTeam);
        }
        return true;
    }

    private void updateDownloadButtonText() {
        int selectedCount = 0;
        int unavailableCount = 0;
        for (EpisodeCheckItem item : checkItems) {
            if (!item.isAvailable) {
                unavailableCount++;
            } else if (!item.isAlreadyDownloaded && !item.isDownloading && item.isChecked) {
                selectedCount++;
            }
        }

        if (tvSelectedCounter != null) {
            tvSelectedCounter.setText(selectedCount + " из " + checkItems.size());
        }

        if (tvSubtitle != null && layoutStep2 != null && layoutStep2.getVisibility() == View.VISIBLE) {
            String voiceoverName = (selectedVoiceover != null ? selectedVoiceover.teamName : "Озвучка");
            String qualityName = selectedQuality != null ? selectedQuality : "";
            tvSubtitle.setText(voiceoverName + " • " + qualityName);
        }

        if (btnDownload != null) {
            boolean allUnavailable = !checkItems.isEmpty()
                    && unavailableCount >= checkItems.size()
                    && !isCheckingVoiceoverAvailability;
            if (allUnavailable) {
                btnDownload.setText("Нет в этой озвучке");
            } else {
                btnDownload.setText(selectedCount > 0 ? ("Скачать (" + selectedCount + ")") : "Скачать");
            }
            btnDownload.setEnabled(selectedCount > 0);
            btnDownload.setAlpha(selectedCount > 0 ? 1.0f : 0.45f);
        }
    }

    private void updateAvailabilityNotice() {
        if (tvAvailabilityNotice == null || !isAdded() || getContext() == null) return;
        Context ctx = requireContext();

        List<String> unavailableNumbers = new ArrayList<>();
        for (EpisodeCheckItem item : checkItems) {
            if (item != null && !item.isAvailable && item.episode != null) {
                String num = item.episode.getNumber();
                unavailableNumbers.add(num != null && !num.trim().isEmpty() ? num.trim() : "?");
            }
        }

        int unavailableCount = unavailableNumbers.size();
        if (isCheckingVoiceoverAvailability) {
            tvAvailabilityNotice.setBackgroundResource(R.drawable.bg_m3_tonal_pill_purple);
            tvAvailabilityNotice.setTextColor(DesignTokens.color(ctx, R.color.ds_accent));
            if (unavailableCount > 0) {
                tvAvailabilityNotice.setText("Проверка серий в озвучке… (нет: " + unavailableCount + ")");
            } else {
                tvAvailabilityNotice.setText("Проверка наличия серий в выбранной озвучке…");
            }
            tvAvailabilityNotice.setVisibility(View.VISIBLE);
            return;
        }

        if (unavailableCount > 0) {
            tvAvailabilityNotice.setBackgroundResource(R.drawable.badge_error);
            tvAvailabilityNotice.setTextColor(DesignTokens.color(ctx, R.color.ds_status_danger_fg));
            if (!checkItems.isEmpty() && unavailableCount >= checkItems.size()) {
                tvAvailabilityNotice.setText("В выбранной озвучке нет ни одной серии");
            } else if (unavailableNumbers.size() <= 5) {
                tvAvailabilityNotice.setText("Нет в выбранной озвучке: серия " + String.join(", ", unavailableNumbers));
            } else {
                tvAvailabilityNotice.setText("В выбранной озвучке отсутствует серий: "
                        + unavailableCount + " из " + checkItems.size());
            }
            tvAvailabilityNotice.setVisibility(View.VISIBLE);
            return;
        }

        if (hadAvailabilityRateLimitOrError) {
            tvAvailabilityNotice.setBackgroundResource(R.drawable.bg_m3_tonal_pill_purple);
            tvAvailabilityNotice.setTextColor(DesignTokens.color(ctx, R.color.ds_text_secondary));
            tvAvailabilityNotice.setText("Не все серии удалось проверить (ошибка сети или лимит запросов)");
            tvAvailabilityNotice.setVisibility(View.VISIBLE);
            return;
        }

        tvAvailabilityNotice.setVisibility(View.GONE);
    }

    private void startDownloadQueue() {
        if (selectedVoiceover == null || selectedQuality == null) return;
        String qualityNum = selectedQuality.replace("p", "");

        ArrayList<DownloadTask> tasks = new ArrayList<>();
        for (EpisodeCheckItem item : checkItems) {
            if (item.isChecked && item.isAvailable && !item.isAlreadyDownloaded && !item.isDownloading) {
                int epId = item.episode.getId();
                int taskPlayerId = (sourceEpisodeId > 0 && epId == sourceEpisodeId) ? selectedVoiceover.playerId : 0;
                String epNum = item.episode.getNumber();
                String rawName = item.episode.getName();
                String epName = com.example.animelib.VideoPlayerActivity.cleanEpisodeName(rawName, epNum);
                DownloadTask task = new DownloadTask(
                        animeId,
                        animeTitle != null ? animeTitle : "Аниме #" + animeId,
                        posterUrl,
                        epId,
                        epNum,
                        epName,
                        selectedVoiceover.teamName,
                        selectedVoiceover.teamId,
                        taskPlayerId,
                        selectedVoiceover.translationTypeId,
                        selectedVoiceover.playerType,
                        qualityNum
                );
                tasks.add(task);
            }
        }

        if (tasks.isEmpty()) {
            com.example.animelib.util.CustomToast.showWarning(requireContext(), "Не выбрано ни одной серии");
            return;
        }

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (androidx.core.content.ContextCompat.checkSelfPermission(requireContext(), android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 4201);
            }
        }

        DownloadService.startQueue(requireContext(), tasks);
        com.example.animelib.util.CustomToast.showSuccess(requireContext(),
                "Скачивание запущено в фоне (" + com.example.animelib.models.OfflineEpisodeMetadata.formatRussianEpisodesCount(tasks.size()) + ")");
        dismiss();
    }

    private int getAttrColor(int attrRes, int defaultColor) {
        try {
            android.util.TypedValue typedValue = new android.util.TypedValue();
            if (requireContext().getTheme().resolveAttribute(attrRes, typedValue, true)) {
                return typedValue.data;
            }
        } catch (Exception ignored) {}
        return defaultColor;
    }

    // ================= ADAPTERS =================

    private class VoiceoverAdapter extends RecyclerView.Adapter<VoiceoverAdapter.ViewHolder> {

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_voiceover_choice, parent, false);
            ViewHolder holder = new ViewHolder(view);
            TvFocusHelper.applyRectFocus(holder.itemContainer != null ? holder.itemContainer : view);
            return holder;
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            VoiceoverOption vo = displayedVoiceovers.get(position);
            holder.tvVoiceoverName.setText(vo.teamName);

            String qText = vo.qualitiesString;
            if (qText != null && !qText.isEmpty()) {
                holder.tvVoiceoverDetails.setText("Качество: " + qText);
            } else if ("kodik".equalsIgnoreCase(vo.playerType)) {
                holder.tvVoiceoverDetails.setText("Качество: 720p, 480p, 360p");
            } else {
                holder.tvVoiceoverDetails.setText("Качество: 1080p, 720p, 480p, 360p");
            }

            if (holder.teamIcon != null) {
                if (vo.coverUrl != null && !vo.coverUrl.isEmpty()) {
                    com.example.animelib.util.ImageLoader.getInstance().loadInto(holder.teamIcon, vo.coverUrl, R.drawable.ic_avatar_placeholder);
                } else {
                    holder.teamIcon.setImageResource(R.drawable.ic_avatar_placeholder);
                }
            }

            int count = getItemCount();
            if (holder.itemContainer != null) {
                if (count == 1) {
                    holder.itemContainer.setBackgroundResource(R.drawable.bg_m3_item_single);
                } else if (position == 0) {
                    holder.itemContainer.setBackgroundResource(R.drawable.bg_m3_item_top);
                } else if (position == count - 1) {
                    holder.itemContainer.setBackgroundResource(R.drawable.bg_m3_item_bottom);
                } else {
                    holder.itemContainer.setBackgroundResource(R.drawable.bg_m3_item_middle);
                }
            }

            boolean isSelected = (selectedVoiceover != null && selectedVoiceover.equals(vo));
            if (holder.selectedPill != null) {
                holder.selectedPill.setVisibility(isSelected ? View.VISIBLE : View.GONE);
            }
            if (holder.unselectedIndicator != null) {
                holder.unselectedIndicator.setVisibility(isSelected ? View.GONE : View.VISIBLE);
            }
            if (holder.tvVoiceoverName != null) {
                holder.tvVoiceoverName.setTextColor(androidx.core.content.ContextCompat.getColor(holder.itemView.getContext(), isSelected ? R.color.ds_accent : R.color.ds_text_primary));
            }

            holder.itemContainer.setScaleX(1.0f);
            holder.itemContainer.setScaleY(1.0f);

            holder.itemContainer.setOnClickListener(v -> {
                com.example.animelib.util.ItemAnimationUtils.animateItemClick(v, () -> {
                    selectedVoiceover = vo;
                    notifyDataSetChanged();
                    updateAvailableQualities();
                });
            });
        }

        @Override
        public int getItemCount() {
            return displayedVoiceovers.size();
        }

        class ViewHolder extends RecyclerView.ViewHolder {
            View itemContainer;
            ImageView teamIcon;
            TextView tvVoiceoverName;
            TextView tvVoiceoverDetails;
            View selectedPill;
            View unselectedIndicator;

            ViewHolder(@NonNull View itemView) {
                super(itemView);
                itemContainer = itemView.findViewById(R.id.itemContainer);
                teamIcon = itemView.findViewById(R.id.teamIcon);
                tvVoiceoverName = itemView.findViewById(R.id.tvVoiceoverName);
                tvVoiceoverDetails = itemView.findViewById(R.id.tvVoiceoverDetails);
                selectedPill = itemView.findViewById(R.id.selectedPill);
                unselectedIndicator = itemView.findViewById(R.id.unselectedIndicator);
            }
        }
    }

    private class EpisodeAdapter extends RecyclerView.Adapter<EpisodeAdapter.ViewHolder> {

        private static final int GRID_SPAN = 3;

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_download_episode, parent, false);
            TvFocusHelper.applyRectFocus(view);
            return new ViewHolder(view);
        }

        private float[] computeGridInactiveRadii(Context ctx, int position, int totalCount) {
            float density = ctx.getResources().getDisplayMetrics().density;
            float outerPx = EPISODE_CORNER_OUTER_DP * density;
            float innerPx = EPISODE_CORNER_INNER_DP * density;

            int row = position / GRID_SPAN;
            int col = position % GRID_SPAN;
            int lastRow = Math.max(0, (totalCount - 1) / GRID_SPAN);

            boolean isTopRow = (row == 0);
            boolean isBottomRow = (row == lastRow);
            boolean isBottomEdge = (position + GRID_SPAN >= totalCount);
            boolean isLeftCol = (col == 0);
            boolean isRightEdge = (col == GRID_SPAN - 1) || (position == totalCount - 1);

            float tl = (isTopRow && isLeftCol) ? outerPx : innerPx;
            float tr = (isTopRow && isRightEdge) ? outerPx : innerPx;
            float bl = (isBottomRow && isLeftCol) ? outerPx : innerPx;
            float br = (isBottomEdge && isRightEdge) ? outerPx : innerPx;

            return new float[]{tl, tl, tr, tr, br, br, bl, bl};
        }

        private void applyEpisodeExpressiveState(ViewHolder holder, float progress) {
            Context ctx = holder.itemView.getContext();
            holder.progress = progress;

            float[] radii = new float[8];
            for (int i = 0; i < 8; i++) {
                radii[i] = holder.inactiveRadii[i] + (holder.activePillRadius - holder.inactiveRadii[i]) * progress;
            }
            holder.tileShape.setCornerRadii(radii);

            int cardBg = DesignTokens.color(ctx, R.color.ds_bg_surface_elevated);
            int inactiveStroke = DesignTokens.color(ctx, R.color.ds_border_subtle);
            int activeStroke = DesignTokens.color(ctx, R.color.ds_accent);
            int titleColor = DesignTokens.color(ctx, R.color.ds_text_primary);
            int inactiveStatus = DesignTokens.color(ctx, R.color.ds_text_secondary);
            int activeStatus = DesignTokens.color(ctx, R.color.ds_accent);

            ArgbEvaluator evaluator = new ArgbEvaluator();
            int strokeWidthPx = Math.max(1, DesignTokens.dimenPx(ctx, R.dimen.ds_stroke_hairline));

            holder.tileShape.setColor(cardBg);
            holder.tileShape.setStroke(strokeWidthPx, (int) evaluator.evaluate(progress, inactiveStroke, activeStroke));
            holder.tvEpisodeName.setTextColor(titleColor);
            holder.tvStatus.setTextColor((int) evaluator.evaluate(progress, inactiveStatus, activeStatus));

            int rippleColor = DesignTokens.color(ctx,
                    progress >= 0.5f ? R.color.ds_accent_alpha_25 : R.color.ds_ripple);
            holder.tileRipple.setColor(ColorStateList.valueOf(rippleColor));

            boolean showCheck = progress >= 0.5f;
            holder.tvStatus.setText(showCheck ? "Выбрано" : "Доступно");
            if (holder.ivEpisodeStatus != null) {
                holder.ivEpisodeStatus.setVisibility(showCheck ? View.VISIBLE : View.GONE);
                if (showCheck) {
                    holder.ivEpisodeStatus.setImageResource(R.drawable.ic_check);
                    holder.ivEpisodeStatus.setImageTintList(ColorStateList.valueOf(activeStatus));
                }
            }
        }

        private void animateEpisodeState(ViewHolder holder, boolean active) {
            if (holder.morphAnimator != null) {
                holder.morphAnimator.cancel();
            }
            float start = holder.progress;
            float end = active ? 1f : 0f;
            ValueAnimator animator = ValueAnimator.ofFloat(start, end);
            animator.setDuration(EXPRESSIVE_MORPH_DURATION_MS);
            animator.setInterpolator(new FastOutSlowInInterpolator());
            animator.addUpdateListener(anim -> applyEpisodeExpressiveState(holder, (float) anim.getAnimatedValue()));
            holder.morphAnimator = animator;
            animator.start();
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            if (holder.morphAnimator != null) {
                holder.morphAnimator.cancel();
                holder.morphAnimator = null;
            }

            EpisodeCheckItem item = checkItems.get(position);
            String title = item.episode.getNumber() + " Серия";
            holder.tvEpisodeName.setText(title);

            String statusTag = com.example.animelib.models.EpisodesListResponse.EpisodeItem.Status.getFormattedLabel(item.episode.getStatus());
            if (holder.statusTagText != null) {
                if (statusTag != null && !statusTag.isEmpty()) {
                    holder.statusTagText.setText(statusTag);
                    holder.statusTagText.setVisibility(View.VISIBLE);
                } else {
                    holder.statusTagText.setVisibility(View.GONE);
                }
            }

            Context ctx = holder.itemView.getContext();
            holder.inactiveRadii = computeGridInactiveRadii(ctx, position, checkItems.size());

            int cardBgColor = DesignTokens.color(ctx, R.color.ds_bg_surface_elevated);
            int primaryTextColor = DesignTokens.color(ctx, R.color.ds_text_primary);
            int downloadedBgColor = DesignTokens.color(ctx, R.color.ds_status_success_bg);
            int downloadedFgColor = DesignTokens.color(ctx, R.color.ds_status_success_fg);
            int blueColor = DesignTokens.color(ctx, R.color.ds_text_link);
            int errorBgColor = DesignTokens.color(ctx, R.color.ds_status_danger_bg);
            int errorColor = DesignTokens.color(ctx, R.color.ds_status_danger_fg);
            int neutralRipple = DesignTokens.color(ctx, R.color.ds_ripple);

            int thinStrokePx = Math.max(1, DesignTokens.dimenPx(ctx, R.dimen.ds_stroke_hairline));
            int downloadedStrokeColor = DesignTokens.color(ctx, R.color.ds_status_success_stroke);
            int unavailableStrokeColor = DesignTokens.color(ctx, R.color.ds_status_danger_stroke);
            int neutralStrokeColor = DesignTokens.color(ctx, R.color.ds_border_subtle);

            holder.itemView.setScaleX(1.0f);
            holder.itemView.setScaleY(1.0f);

            if (item.isAlreadyDownloaded) {
                holder.tileShape.setCornerRadii(holder.inactiveRadii);
                holder.tileShape.setColor(downloadedBgColor);
                holder.tileShape.setStroke(thinStrokePx, downloadedStrokeColor);
                holder.tileRipple.setColor(ColorStateList.valueOf(Color.TRANSPARENT));
                holder.tvStatus.setText("Скачано");
                holder.tvStatus.setTextColor(downloadedFgColor);
                holder.tvEpisodeName.setTextColor(downloadedFgColor);
                holder.itemView.setAlpha(0.95f);
                if (holder.ivEpisodeStatus != null) {
                    holder.ivEpisodeStatus.setVisibility(View.VISIBLE);
                    holder.ivEpisodeStatus.setImageResource(R.drawable.ic_check);
                    holder.ivEpisodeStatus.setImageTintList(ColorStateList.valueOf(downloadedFgColor));
                }
            } else if (item.isDownloading) {
                holder.tileShape.setCornerRadii(holder.inactiveRadii);
                holder.tileShape.setColor(cardBgColor);
                holder.tileShape.setStroke(thinStrokePx, neutralStrokeColor);
                holder.tileRipple.setColor(ColorStateList.valueOf(neutralRipple));
                holder.tvStatus.setText("Загрузка");
                holder.tvStatus.setTextColor(blueColor);
                holder.tvEpisodeName.setTextColor(primaryTextColor);
                holder.itemView.setAlpha(0.82f);
                if (holder.ivEpisodeStatus != null) {
                    holder.ivEpisodeStatus.setVisibility(View.VISIBLE);
                    holder.ivEpisodeStatus.setImageResource(R.drawable.ic_download);
                    holder.ivEpisodeStatus.setImageTintList(ColorStateList.valueOf(blueColor));
                }
            } else if (!item.isAvailable) {
                holder.tileShape.setCornerRadii(holder.inactiveRadii);
                holder.tileShape.setColor(errorBgColor);
                holder.tileShape.setStroke(thinStrokePx, unavailableStrokeColor);
                holder.tileRipple.setColor(ColorStateList.valueOf(Color.TRANSPARENT));
                holder.tvStatus.setText("Нет озвучки");
                holder.tvStatus.setTextColor(errorColor);
                holder.tvEpisodeName.setTextColor(primaryTextColor);
                holder.itemView.setAlpha(0.55f);
                if (holder.ivEpisodeStatus != null) {
                    holder.ivEpisodeStatus.setVisibility(View.GONE);
                }
            } else {
                holder.itemView.setAlpha(1.0f);
                applyEpisodeExpressiveState(holder, item.isChecked ? 1f : 0f);
            }

            holder.itemView.setOnClickListener(v -> {
                if (item.isAvailable && !item.isAlreadyDownloaded && !item.isDownloading) {
                    item.isChecked = !item.isChecked;
                    item.isUserManuallyToggled = true;
                    animateEpisodeState(holder, item.isChecked);
                    updateDownloadButtonText();
                } else if (!item.isAvailable) {
                    com.example.animelib.util.CustomToast.showWarning(
                            ctx,
                            title + " отсутствует в выбранной озвучке"
                    );
                }
            });
        }

        @Override
        public int getItemCount() {
            return checkItems.size();
        }

        class ViewHolder extends RecyclerView.ViewHolder {
            View itemContainer;
            TextView tvEpisodeName;
            TextView statusTagText;
            ImageView ivEpisodeStatus;
            TextView tvStatus;
            final GradientDrawable tileShape;
            final RippleDrawable tileRipple;
            final float activePillRadius;
            float[] inactiveRadii = new float[8];
            float progress = 0f;
            ValueAnimator morphAnimator;

            ViewHolder(@NonNull View itemView) {
                super(itemView);
                itemContainer = itemView.findViewById(R.id.itemContainer);
                tvEpisodeName = itemView.findViewById(R.id.tvEpisodeName);
                statusTagText = itemView.findViewById(R.id.statusTagText);
                ivEpisodeStatus = itemView.findViewById(R.id.ivEpisodeStatus);
                tvStatus = itemView.findViewById(R.id.tvStatus);

                Context ctx = itemView.getContext();
                activePillRadius = EPISODE_CORNER_ACTIVE_PILL_DP * ctx.getResources().getDisplayMetrics().density;
                tileShape = new GradientDrawable();
                tileShape.setShape(GradientDrawable.RECTANGLE);
                tileRipple = new RippleDrawable(
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.ds_ripple)),
                        tileShape,
                        null
                );
                itemView.setBackground(tileRipple);
            }
        }
    }
}
