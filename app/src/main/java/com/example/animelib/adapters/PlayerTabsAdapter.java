package com.example.animelib.adapters;

import android.annotation.SuppressLint;
import android.content.Context;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.example.animelib.R;
import com.example.animelib.data.DatabaseManager;
import com.example.animelib.data.entity.DownloadedEpisodeEntity;
import com.example.animelib.data.entity.TokenEntity;
import com.example.animelib.models.EpisodeResponse;
import com.example.animelib.models.EpisodesListResponse;
import com.example.animelib.util.TvDeviceUtils;

import java.util.List;

public class PlayerTabsAdapter extends RecyclerView.Adapter<PlayerTabsAdapter.PlayerTabViewHolder> {
    private static final String TAG = "PlayerTabsAdapter";

    public interface OnEpisodeSelectedListener {
        void onEpisodeSelected(EpisodesListResponse.EpisodeItem episode);
    }

    private List<EpisodeResponse.PlayerData> animelibPlayers;
    private List<EpisodeResponse.PlayerData> kodikPlayers;
    private EpisodeResponse.PlayerData currentPlayer;
    private EpisodesListResponse.EpisodeItem currentEpisode;
    private List<DownloadedEpisodeEntity> downloadedEpisodes;
    private final PlayerOptionsAdapter.OnPlayerSelectedListener playerListener;
    public static final String SORT_NAME_ASC = "name_asc";
    public static final String SORT_NAME_DESC = "name_desc";
    public static final String SORT_QUALITY_DESC = "quality_desc";
    public static final String SORT_SUBTITLES_FIRST = "subtitles_first";

    private String filterQuery = "";
    private String sortType = SORT_NAME_ASC;

    // Список активных вкладок (только с озвучками)
    private List<String> activeTabs;
    private String activePlayerType = "animelib";
    private final java.util.Map<String, PlayerTabViewHolder> boundHolders = new java.util.HashMap<>();

    public PlayerTabsAdapter(List<EpisodeResponse.PlayerData> animelibPlayers,
                           List<EpisodeResponse.PlayerData> kodikPlayers,
                           EpisodeResponse.PlayerData currentPlayer,
                           PlayerOptionsAdapter.OnPlayerSelectedListener playerListener) {
        this(animelibPlayers, kodikPlayers, currentPlayer, null, null, playerListener);
    }

    public PlayerTabsAdapter(List<EpisodeResponse.PlayerData> animelibPlayers,
                           List<EpisodeResponse.PlayerData> kodikPlayers,
                           EpisodeResponse.PlayerData currentPlayer,
                           EpisodesListResponse.EpisodeItem currentEpisode,
                           List<DownloadedEpisodeEntity> downloadedEpisodes,
                           PlayerOptionsAdapter.OnPlayerSelectedListener playerListener) {
        this.animelibPlayers = animelibPlayers;
        this.kodikPlayers = kodikPlayers;
        this.currentPlayer = currentPlayer;
        this.currentEpisode = currentEpisode;
        this.downloadedEpisodes = downloadedEpisodes;
        this.playerListener = playerListener;
        updateActiveTabs();
    }

    @SuppressLint("NotifyDataSetChanged")
    public void updateData(List<EpisodeResponse.PlayerData> animelibPlayers,
                          List<EpisodeResponse.PlayerData> kodikPlayers,
                          EpisodeResponse.PlayerData currentPlayer) {
        updateData(animelibPlayers, kodikPlayers, currentPlayer, this.currentEpisode, this.downloadedEpisodes);
    }

    @SuppressLint("NotifyDataSetChanged")
    public void updateData(List<EpisodeResponse.PlayerData> animelibPlayers,
                          List<EpisodeResponse.PlayerData> kodikPlayers,
                          EpisodeResponse.PlayerData currentPlayer,
                          EpisodesListResponse.EpisodeItem currentEpisode,
                          List<DownloadedEpisodeEntity> downloadedEpisodes) {
        Log.d(TAG, "updateData called - AnimeLib: " + (animelibPlayers != null ? animelibPlayers.size() : "null") + 
              ", Kodik: " + (kodikPlayers != null ? kodikPlayers.size() : "null"));
        
        this.animelibPlayers = animelibPlayers;
        this.kodikPlayers = kodikPlayers;
        this.currentPlayer = currentPlayer;
        this.currentEpisode = currentEpisode;
        this.downloadedEpisodes = downloadedEpisodes;
        updateActiveTabs();

        if (!boundHolders.isEmpty()) {
            refreshBoundTabs();
        } else {
            notifyDataSetChanged();
        }
    }

    public void updateCurrentPlayer(EpisodeResponse.PlayerData currentPlayer, boolean animate) {
        this.currentPlayer = currentPlayer;
        for (PlayerTabViewHolder holder : boundHolders.values()) {
            if (holder != null && holder.playersRecyclerView != null) {
                RecyclerView.Adapter<?> adapter = holder.playersRecyclerView.getAdapter();
                if (adapter instanceof PlayerOptionsAdapter) {
                    ((PlayerOptionsAdapter) adapter).updateCurrentPlayer(currentPlayer, animate);
                }
            }
        }
    }

    private void refreshBoundTabs() {
        PlayerTabViewHolder animelibHolder = boundHolders.get("animelib");
        if (animelibHolder != null) {
            setupPlayerTab(animelibHolder, animelibPlayers, "animelib");
        }
        PlayerTabViewHolder kodikHolder = boundHolders.get("kodik");
        if (kodikHolder != null) {
            setupPlayerTab(kodikHolder, kodikPlayers, "kodik");
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    public void updateDownloadedState(EpisodesListResponse.EpisodeItem currentEpisode,
                                      List<DownloadedEpisodeEntity> downloadedEpisodes) {
        this.currentEpisode = currentEpisode;
        this.downloadedEpisodes = downloadedEpisodes;
        if (!boundHolders.isEmpty()) {
            refreshBoundTabs();
        } else {
            notifyDataSetChanged();
        }
    }
    
    /**
     * Обновляет список активных вкладок (только с озвучками)
     */
    private void updateActiveTabs() {
        activeTabs = new java.util.ArrayList<>();
        // Вкладки плееров
        activeTabs.add("animelib");
        activeTabs.add("kodik");
    }
    
    /**
     * Получает тип плеера по позиции
     */
    public String getPlayerTypeAtPosition(int position) {
        if (position >= 0 && position < activeTabs.size()) {
            return activeTabs.get(position);
        }
        return null;
    }

    /**
     * Получает позицию по типу плеера
     */
    public int getPositionForPlayerType(String playerType) {
        if (activeTabs != null && playerType != null) {
            for (int i = 0; i < activeTabs.size(); i++) {
                if (playerType.equalsIgnoreCase(activeTabs.get(i))) {
                    return i;
                }
            }
        }
        return -1;
    }

    @SuppressLint("NotifyDataSetChanged")
    public void updatePlayers(List<EpisodeResponse.PlayerData> animelibPlayers,
                              List<EpisodeResponse.PlayerData> kodikPlayers,
                              EpisodeResponse.PlayerData currentPlayer) {
        this.animelibPlayers = animelibPlayers;
        this.kodikPlayers = kodikPlayers;
        this.currentPlayer = currentPlayer;
        updateActiveTabs();
        if (!boundHolders.isEmpty()) {
            refreshBoundTabs();
        } else {
            notifyDataSetChanged();
        }
    }

    @NonNull
    @Override
    public PlayerTabViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.tab_player_options, parent, false);
        return new PlayerTabViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull PlayerTabViewHolder holder, int position) {
        String playerType = getPlayerTypeAtPosition(position);
        Log.d(TAG, "onBindViewHolder position=" + position + ", playerType=" + playerType);

        if (playerType != null) {
            holder.boundPlayerType = playerType;
            boundHolders.put(playerType, holder);
        }

        if ("animelib".equals(playerType)) {
            Log.d(TAG, "Setting up AnimeLib tab with " + (animelibPlayers != null ? animelibPlayers.size() : "null") + " players");
            setupPlayerTab(holder, animelibPlayers, "animelib");
        } else if ("kodik".equals(playerType)) {
            Log.d(TAG, "Setting up Kodik tab with " + (kodikPlayers != null ? kodikPlayers.size() : "null") + " players");
            setupPlayerTab(holder, kodikPlayers, "kodik");
        }
        applyActiveTabFocusability();
    }

    @Override
    public void onViewRecycled(@NonNull PlayerTabViewHolder holder) {
        super.onViewRecycled(holder);
        if (holder.boundPlayerType != null && boundHolders.get(holder.boundPlayerType) == holder) {
            boundHolders.remove(holder.boundPlayerType);
        }
        holder.boundPlayerType = null;
    }

    @SuppressLint("NotifyDataSetChanged")
    public void setFilterQuery(String query) {
        this.filterQuery = query != null ? query : "";
        if (!boundHolders.isEmpty()) {
            refreshBoundTabs();
        } else {
            notifyDataSetChanged();
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    public void setSortType(String sortType) {
        if (sortType != null) {
            this.sortType = sortType;
            if (!boundHolders.isEmpty()) {
                refreshBoundTabs();
            } else {
                notifyDataSetChanged();
            }
        }
    }

    public String getSortType() {
        return sortType != null ? sortType : SORT_NAME_ASC;
    }

    private String getPlayerName(EpisodeResponse.PlayerData p) {
        if (p == null) return "";
        if (p.getTeam() != null && p.getTeam().getName() != null && !p.getTeam().getName().trim().isEmpty()) {
            return p.getTeam().getName().trim();
        }
        if (p.getTranslationType() != null && p.getTranslationType().getLabel() != null && !p.getTranslationType().getLabel().trim().isEmpty()) {
            return p.getTranslationType().getLabel().trim();
        }
        return "";
    }

    private int getMaxQuality(EpisodeResponse.PlayerData p) {
        if (p == null || p.getVideo() == null || p.getVideo().getQuality() == null) return 0;
        int max = 0;
        for (EpisodeResponse.QualityData qd : p.getVideo().getQuality()) {
            if (qd != null && qd.getQuality() > max) {
                max = qd.getQuality();
            }
        }
        return max;
    }

    private boolean hasSubtitles(EpisodeResponse.PlayerData p) {
        return p != null && p.isSubtitles();
    }

    private List<EpisodeResponse.PlayerData> filterAndSortPlayers(List<EpisodeResponse.PlayerData> originalList) {
        if (originalList == null) return new java.util.ArrayList<>();
        List<EpisodeResponse.PlayerData> result = new java.util.ArrayList<>();
        String query = filterQuery != null ? filterQuery.trim().toLowerCase() : "";

        for (EpisodeResponse.PlayerData player : originalList) {
            if (player == null) continue;
            if (query.isEmpty()) {
                result.add(player);
            } else {
                String teamName = (player.getTeam() != null && player.getTeam().getName() != null) ? player.getTeam().getName().toLowerCase() : "";
                String transLabel = (player.getTranslationType() != null && player.getTranslationType().getLabel() != null) ? player.getTranslationType().getLabel().toLowerCase() : "";
                if (teamName.contains(query) || transLabel.contains(query)) {
                    result.add(player);
                }
            }
        }

        if (SORT_NAME_DESC.equals(sortType)) {
            java.util.Collections.sort(result, (p1, p2) -> getPlayerName(p2).compareToIgnoreCase(getPlayerName(p1)));
        } else if (SORT_QUALITY_DESC.equals(sortType)) {
            java.util.Collections.sort(result, (p1, p2) -> Integer.compare(getMaxQuality(p2), getMaxQuality(p1)));
        } else if (SORT_SUBTITLES_FIRST.equals(sortType)) {
            java.util.Collections.sort(result, (p1, p2) -> {
                boolean sub1 = hasSubtitles(p1);
                boolean sub2 = hasSubtitles(p2);
                if (sub1 != sub2) return sub1 ? -1 : 1;
                return getPlayerName(p1).compareToIgnoreCase(getPlayerName(p2));
            });
        } else { // default SORT_NAME_ASC
            java.util.Collections.sort(result, (p1, p2) -> getPlayerName(p1).compareToIgnoreCase(getPlayerName(p2)));
        }

        return result;
    }

    private boolean isUserAuthorized(Context context) {
        if (context == null) return false;
        try {
            DatabaseManager db = DatabaseManager.getInstance(context);
            if (db != null) {
                TokenEntity token = db.getToken();
                return token != null && token.getAccessToken() != null && !token.getAccessToken().trim().isEmpty();
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to check authorization in PlayerTabsAdapter", e);
        }
        return false;
    }

    @SuppressLint("SetTextI18n")
    private void setupPlayerTab(PlayerTabViewHolder holder,
                                List<EpisodeResponse.PlayerData> players,
                                String playerType) {
        Log.d(TAG, "setupPlayerTab for " + playerType + " with " + (players != null ? players.size() : "null") + " players");
        
        Context context = holder.itemView.getContext();
        if ("animelib".equalsIgnoreCase(playerType) && !isUserAuthorized(context)) {
            if (holder.tvEmptyVoiceovers != null) {
                holder.tvEmptyVoiceovers.setText(R.string.player_unavailable_without_auth);
                holder.tvEmptyVoiceovers.setVisibility(View.VISIBLE);
            }
            if (holder.playersRecyclerView != null) {
                holder.playersRecyclerView.setVisibility(View.GONE);
            }
            return;
        }

        List<EpisodeResponse.PlayerData> processedPlayers = filterAndSortPlayers(players);
        boolean isEmpty = processedPlayers.isEmpty();

        if (holder.tvEmptyVoiceovers != null) {
            if (players != null && !players.isEmpty() && processedPlayers.isEmpty() && !filterQuery.isEmpty()) {
                holder.tvEmptyVoiceovers.setText("Ничего не найдено по запросу \"" + filterQuery + "\"");
            } else {
                holder.tvEmptyVoiceovers.setText("Нет доступных озвучек");
            }
            holder.tvEmptyVoiceovers.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        }
        if (holder.playersRecyclerView != null) {
            holder.playersRecyclerView.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
            if (!isEmpty) {
                if (holder.playersRecyclerView.getLayoutManager() == null) {
                    holder.playersRecyclerView.setLayoutManager(
                        new androidx.recyclerview.widget.LinearLayoutManager(holder.itemView.getContext())
                    );
                }
                RecyclerView.ItemAnimator itemAnimator = holder.playersRecyclerView.getItemAnimator();
                if (itemAnimator instanceof androidx.recyclerview.widget.SimpleItemAnimator) {
                    ((androidx.recyclerview.widget.SimpleItemAnimator) itemAnimator).setSupportsChangeAnimations(false);
                }
                RecyclerView.Adapter<?> existing = holder.playersRecyclerView.getAdapter();
                if (existing instanceof PlayerOptionsAdapter) {
                    PlayerOptionsAdapter optionsAdapter = (PlayerOptionsAdapter) existing;
                    optionsAdapter.setVisualSelectionListener(selected -> syncVisualSelectionAcrossTabs(selected, optionsAdapter));
                    optionsAdapter.updatePlayers(
                            processedPlayers, currentPlayer, currentEpisode, downloadedEpisodes);
                } else {
                    PlayerOptionsAdapter adapter = new PlayerOptionsAdapter(
                            processedPlayers, currentPlayer, currentEpisode, downloadedEpisodes, playerListener);
                    adapter.setVisualSelectionListener(selected -> syncVisualSelectionAcrossTabs(selected, adapter));
                    holder.playersRecyclerView.setAdapter(adapter);
                }
            }
            applyActiveTabFocusability();
        }
    }

    public void setActivePlayerType(@Nullable String playerType) {
        this.activePlayerType = "kodik".equalsIgnoreCase(playerType)
                ? "kodik"
                : "animelib";
        applyActiveTabFocusability();
    }

    private void applyActiveTabFocusability() {
        for (java.util.Map.Entry<String, PlayerTabViewHolder> entry : boundHolders.entrySet()) {
            PlayerTabViewHolder holder = entry.getValue();
            if (holder != null && holder.playersRecyclerView != null
                    && TvDeviceUtils.isTv(holder.playersRecyclerView.getContext())) {
                boolean isActive = activePlayerType.equalsIgnoreCase(entry.getKey());
                holder.playersRecyclerView.setFocusable(false);
                holder.playersRecyclerView.setDescendantFocusability(
                        isActive ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                if (!isActive) {
                    holder.playersRecyclerView.clearFocus();
                }
            }
        }
    }

    public boolean focusActiveTabList(@Nullable EpisodeResponse.PlayerData preferredPlayer) {
        return focusActiveTabListInternal(preferredPlayer, 0);
    }

    private boolean focusActiveTabListInternal(@Nullable EpisodeResponse.PlayerData preferredPlayer, int attempt) {
        PlayerTabViewHolder holder = boundHolders.get(activePlayerType);
        if (holder == null || holder.playersRecyclerView == null) {
            return false;
        }
        RecyclerView rv = holder.playersRecyclerView;
        if (rv.getVisibility() != View.VISIBLE || !TvDeviceUtils.isTv(rv.getContext())) {
            return false;
        }
        RecyclerView.Adapter<?> adapter = rv.getAdapter();
        if (adapter == null || adapter.getItemCount() == 0) {
            return false;
        }
        rv.setFocusable(false);
        rv.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);

        if (rv.getChildCount() > 0) {
            return focusBestChildInRecyclerView(rv, preferredPlayer);
        }

        if (attempt < 3) {
            rv.post(() -> focusActiveTabListInternal(preferredPlayer, attempt + 1));
            return true;
        }
        return false;
    }

    private boolean focusBestChildInRecyclerView(@NonNull RecyclerView rv,
                                                 @Nullable EpisodeResponse.PlayerData preferredPlayer) {
        if (rv.getChildCount() <= 0) {
            return false;
        }
        if (preferredPlayer != null && rv.getAdapter() instanceof PlayerOptionsAdapter) {
            PlayerOptionsAdapter optionsAdapter = (PlayerOptionsAdapter) rv.getAdapter();
            int targetPos = optionsAdapter.findPlayerPosition(preferredPlayer);
            if (targetPos >= 0) {
                RecyclerView.ViewHolder vh = rv.findViewHolderForAdapterPosition(targetPos);
                if (vh != null && vh.itemView.isFocusable() && vh.itemView.requestFocus()) {
                    return true;
                }
                rv.scrollToPosition(targetPos);
                rv.post(() -> {
                    RecyclerView.ViewHolder deferredVh = rv.findViewHolderForAdapterPosition(targetPos);
                    if (deferredVh != null && deferredVh.itemView.isFocusable()) {
                        deferredVh.itemView.requestFocus();
                    } else if (rv.getChildCount() > 0) {
                        for (int i = 0; i < rv.getChildCount(); i++) {
                            View child = rv.getChildAt(i);
                            if (child != null && child.getVisibility() == View.VISIBLE && child.isFocusable() && child.requestFocus()) {
                                break;
                            }
                        }
                    }
                });
                return true;
            }
        }
        for (int i = 0; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            if (child != null && child.getVisibility() == View.VISIBLE && child.isFocusable() && child.requestFocus()) {
                return true;
            }
        }
        return false;
    }

    private void syncVisualSelectionAcrossTabs(EpisodeResponse.PlayerData selected,
                                               PlayerOptionsAdapter sourceAdapter) {
        this.currentPlayer = selected;
        for (PlayerTabViewHolder tabHolder : boundHolders.values()) {
            if (tabHolder != null && tabHolder.playersRecyclerView != null) {
                RecyclerView.Adapter<?> adapter = tabHolder.playersRecyclerView.getAdapter();
                if (adapter instanceof PlayerOptionsAdapter && adapter != sourceAdapter) {
                    ((PlayerOptionsAdapter) adapter).updateCurrentPlayer(selected, true);
                }
            }
        }
    }

    @Override
    public int getItemCount() {
        return activeTabs != null ? activeTabs.size() : 0;
    }

    public static class PlayerTabViewHolder extends RecyclerView.ViewHolder {
        RecyclerView playersRecyclerView;
        TextView tvEmptyVoiceovers;
        String boundPlayerType;

        PlayerTabViewHolder(@NonNull View itemView) {
            super(itemView);
            playersRecyclerView = itemView.findViewById(R.id.playersRecyclerView);
            tvEmptyVoiceovers = itemView.findViewById(R.id.tvEmptyVoiceovers);
            if (playersRecyclerView != null && TvDeviceUtils.isTv(itemView.getContext())) {
                playersRecyclerView.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
                playersRecyclerView.setFocusable(false);
                playersRecyclerView.setClipChildren(false);
            }
        }
    }

}
