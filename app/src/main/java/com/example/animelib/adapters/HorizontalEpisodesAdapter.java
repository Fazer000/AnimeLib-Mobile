package com.example.animelib.adapters;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Resources;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.example.animelib.R;
import com.example.animelib.models.EpisodesListResponse;
import com.example.animelib.util.TvDeviceUtils;

import java.util.List;

public class HorizontalEpisodesAdapter extends RecyclerView.Adapter<HorizontalEpisodesAdapter.EpisodeViewHolder> {

    private final List<EpisodesListResponse.EpisodeItem> episodes;
    private EpisodesListResponse.EpisodeItem currentEpisode;
    private final OnEpisodeSelectedListener listener;
    private final boolean isHorizontalInPlayer;
    private com.example.animelib.models.AnimeBookmarkResponse.BookmarkData animeBookmark;
    private com.example.animelib.managers.PlayerBackdropBlurManager backdropBlurManager;
    private Boolean isTvModeCache;

    private boolean isTvMode(Context context) {
        if (isTvModeCache == null) {
            isTvModeCache = TvDeviceUtils.isTv(context);
        }
        return isTvModeCache;
    }

    public void setBackdropBlurManager(com.example.animelib.managers.PlayerBackdropBlurManager backdropBlurManager) {
        this.backdropBlurManager = backdropBlurManager;
    }

    public interface OnEpisodeSelectedListener {
        void onEpisodeSelected(EpisodesListResponse.EpisodeItem episode);
    }

    public HorizontalEpisodesAdapter(List<EpisodesListResponse.EpisodeItem> episodes,
                                   EpisodesListResponse.EpisodeItem currentEpisode,
                                   OnEpisodeSelectedListener listener) {
        this(episodes, currentEpisode, false, listener);
    }

    public HorizontalEpisodesAdapter(List<EpisodesListResponse.EpisodeItem> episodes,
                                   EpisodesListResponse.EpisodeItem currentEpisode,
                                   boolean isHorizontalInPlayer,
                                   OnEpisodeSelectedListener listener) {
        this.episodes = episodes;
        this.currentEpisode = currentEpisode;
        this.isHorizontalInPlayer = isHorizontalInPlayer;
        this.listener = listener;
    }
    
    private boolean isMatchingEpisode(EpisodesListResponse.EpisodeItem ep1, EpisodesListResponse.EpisodeItem ep2) {
        if (ep1 == null || ep2 == null) return false;
        if (ep1.getId() > 0 && ep2.getId() > 0) {
            return ep1.getId() == ep2.getId();
        }
        String a = ep1.getNumber();
        String b = ep2.getNumber();
        if (a != null && b != null) {
            if (a.equalsIgnoreCase(b)) {
                return true;
            }
            try {
                int ai = Integer.parseInt(a.trim());
                int bi = Integer.parseInt(b.trim());
                return ai == bi;
            } catch (Exception ignore) {
            }
        }
        return false;
    }

    @SuppressLint("NotifyDataSetChanged")
    public void setAnimeBookmark(com.example.animelib.models.AnimeBookmarkResponse.BookmarkData bookmark) {
        com.example.animelib.models.AnimeBookmarkResponse.BookmarkData previousBookmark = this.animeBookmark;
        this.animeBookmark = bookmark;

        if (episodes == null || episodes.isEmpty()) {
            notifyDataSetChanged();
            return;
        }

        boolean anyChanged = false;
        int matchedNewIndex = -1;
        for (int i = 0; i < episodes.size(); i++) {
            EpisodesListResponse.EpisodeItem ep = episodes.get(i);
            if (ep == null) continue;
            boolean hadBookmark = com.example.animelib.managers.BookmarkManager.isBookmarkForEpisode(previousBookmark, ep);
            boolean hasBookmark = com.example.animelib.managers.BookmarkManager.isBookmarkForEpisode(bookmark, ep);
            if (hasBookmark) {
                matchedNewIndex = i;
            }
            if (hadBookmark != hasBookmark) {
                notifyItemChanged(i);
                anyChanged = true;
            }
        }

        if (!anyChanged) {
            if (matchedNewIndex != -1) {
                notifyItemChanged(matchedNewIndex);
            } else if (previousBookmark != bookmark) {
                notifyDataSetChanged();
            }
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    public void setEpisodes(List<EpisodesListResponse.EpisodeItem> newEpisodes, EpisodesListResponse.EpisodeItem currentEpisode) {
        this.episodes.clear();
        if (newEpisodes != null) {
            this.episodes.addAll(newEpisodes);
        }
        this.currentEpisode = currentEpisode;
        notifyDataSetChanged();
    }
    
    @SuppressLint("NotifyDataSetChanged")
    public void setCurrentEpisode(EpisodesListResponse.EpisodeItem currentEpisode) {
        EpisodesListResponse.EpisodeItem previousEpisode = this.currentEpisode;
        this.currentEpisode = currentEpisode;

        if (episodes == null || episodes.isEmpty()) {
            notifyDataSetChanged();
            return;
        }

        int oldIndex = -1;
        int newIndex = -1;
        for (int i = 0; i < episodes.size(); i++) {
            EpisodesListResponse.EpisodeItem ep = episodes.get(i);
            if (ep != null) {
                if (previousEpisode != null && isMatchingEpisode(ep, previousEpisode)) {
                    oldIndex = i;
                }
                if (currentEpisode != null && isMatchingEpisode(ep, currentEpisode)) {
                    newIndex = i;
                }
            }
        }
        if (oldIndex != -1 && newIndex != -1) {
            notifyItemChanged(oldIndex);
            if (oldIndex != newIndex) notifyItemChanged(newIndex);
        } else if (newIndex != -1) {
            notifyItemChanged(newIndex);
        } else if (oldIndex != -1) {
            notifyItemChanged(oldIndex);
        } else {
            notifyDataSetChanged();
        }
        android.util.Log.d("EpisodesAdapter", "Current episode updated to: " + 
            (currentEpisode != null ? currentEpisode.getNumber() + " (ID: " + currentEpisode.getId() + ")" : "null"));
    }

    @NonNull
    @Override
    public EpisodeViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_horizontal_episode, parent, false);
        return new EpisodeViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull EpisodeViewHolder holder, int position) {
        EpisodesListResponse.EpisodeItem episode = episodes.get(position);

        // Set episode number + "серия"
        String episodeText = episode.getNumber() + " серия";
        holder.episodeText.setText(episodeText);

        // Status tag (e.g. RECAP, SPECIAL)
        String statusTag = EpisodesListResponse.EpisodeItem.Status.getFormattedLabel(episode.getStatus());
        if (holder.statusTagText != null) {
            if (statusTag != null && !statusTag.isEmpty()) {
                holder.statusTagText.setText(statusTag);
                holder.statusTagText.setVisibility(View.VISIBLE);
            } else {
                holder.statusTagText.setVisibility(View.GONE);
            }
        }
        
        // Check if this episode has a bookmark
        boolean hasBookmark = com.example.animelib.managers.BookmarkManager.isBookmarkForEpisode(animeBookmark, episode);
        String bookmarkProgress = hasBookmark ? animeBookmark.getProgress() : null;

        Context context = holder.itemView.getContext();
        // Show/hide bookmark icon
        if (holder.bookmarkIcon != null) {
            holder.bookmarkIcon.setVisibility(hasBookmark ? android.view.View.VISIBLE : android.view.View.GONE);
            if (hasBookmark) {
                holder.bookmarkIcon.setColorFilter(ContextCompat.getColor(context, R.color.ds_bookmark_accent));
            }
        }

        // Check if this is the current episode
        boolean isCurrentEpisode = isMatchingEpisode(episode, currentEpisode);

        // Set selected state and colors
        holder.itemView.setSelected(isCurrentEpisode);

        if (isHorizontalInPlayer) {
            if (isCurrentEpisode) {
                holder.episodeText.setTextColor(ContextCompat.getColor(context, R.color.ds_accent));
            } else {
                holder.episodeText.setTextColor(ContextCompat.getColor(context, R.color.ds_player_text_secondary));
            }
            if (backdropBlurManager != null) {
                backdropBlurManager.applyOrUpdateInteractiveGlass(holder.itemView, 12f, isCurrentEpisode);
            } else if (isCurrentEpisode) {
                holder.itemView.setBackgroundResource(R.drawable.player_episode_item_horizontal_selected);
            } else {
                holder.itemView.setBackgroundResource(R.drawable.player_episode_item_horizontal_normal);
            }
        } else {
            if (isCurrentEpisode) {
                holder.episodeText.setTextColor(ContextCompat.getColor(context, R.color.ds_accent));
                holder.itemView.setBackgroundResource(R.drawable.player_episode_item_selected);
            } else {
                holder.episodeText.setTextColor(ContextCompat.getColor(context, R.color.ds_text_secondary));
                holder.itemView.setBackgroundResource(R.drawable.player_episode_item_normal);
            }
        }

        // Ensure stable view state during scrolling
        holder.itemView.setScaleX(1.0f);
        holder.itemView.setScaleY(1.0f);
        holder.itemView.setAlpha(1.0f);

        if (isTvMode(context)) {
            holder.itemView.setFocusable(true);
            holder.itemView.setFocusableInTouchMode(false);
            holder.itemView.setForeground(ContextCompat.getDrawable(context, R.drawable.bg_tv_episode_focus_stroke));
            holder.itemView.setOnFocusChangeListener((v, hasFocus) -> {
                float targetScale = hasFocus ? 1.03f : 1.0f;
                v.animate().cancel();
                v.animate()
                        .scaleX(targetScale)
                        .scaleY(targetScale)
                        .setDuration(120L)
                        .start();
            });
        } else {
            holder.itemView.setForeground(null);
            holder.itemView.setOnFocusChangeListener(null);
        }

        // Set click listener
        holder.itemView.setOnClickListener(v -> {
            com.example.animelib.util.ItemAnimationUtils.animateItemClick(v, () -> {
                if (listener != null) {
                    listener.onEpisodeSelected(episode);
                }
            });
        });
    }

    @Override
    public int getItemCount() {
        return episodes != null ? episodes.size() : 0;
    }

    public static class EpisodeViewHolder extends RecyclerView.ViewHolder {
        TextView episodeText;
        TextView statusTagText;
        android.widget.ImageView bookmarkIcon;

        EpisodeViewHolder(@NonNull View itemView) {
            super(itemView);
            episodeText = itemView.findViewById(R.id.episodeText);
            statusTagText = itemView.findViewById(R.id.statusTagText);
            bookmarkIcon = itemView.findViewById(R.id.bookmarkIcon);
        }
    }
}
