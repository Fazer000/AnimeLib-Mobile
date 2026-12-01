package com.example.animelib.data.entity;

import androidx.annotation.NonNull;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "downloaded_anime")
public class DownloadedAnimeEntity {
    @PrimaryKey
    @NonNull
    private String animeId;
    private String title;
    private String posterUrl;
    private long savedAt;
    private String description;
    private String releaseYear;
    private String animeType;
    private String rating;
    private int totalEpisodes;
    private long shikimoriId;
    private String franchiseKey;
    private String franchiseName;
    private long franchiseOrder;

    public DownloadedAnimeEntity(@NonNull String animeId, String title, String posterUrl, long savedAt,
                                 String description, String releaseYear, String animeType,
                                 String rating, int totalEpisodes,
                                 long shikimoriId, String franchiseKey, String franchiseName, long franchiseOrder) {
        this.animeId = animeId;
        this.title = title;
        this.posterUrl = posterUrl;
        this.savedAt = savedAt;
        this.description = description;
        this.releaseYear = releaseYear;
        this.animeType = animeType;
        this.rating = rating;
        this.totalEpisodes = totalEpisodes;
        this.shikimoriId = shikimoriId;
        this.franchiseKey = franchiseKey;
        this.franchiseName = franchiseName;
        this.franchiseOrder = franchiseOrder;
    }

    @androidx.room.Ignore
    public DownloadedAnimeEntity(@NonNull String animeId, String title, String posterUrl, long savedAt,
                                 String description, String releaseYear, String animeType,
                                 String rating, int totalEpisodes) {
        this(animeId, title, posterUrl, savedAt, description, releaseYear, animeType, rating, totalEpisodes,
                0L, null, null, 0L);
    }

    @androidx.room.Ignore
    public DownloadedAnimeEntity(@NonNull String animeId, String title, String posterUrl, long savedAt) {
        this(animeId, title, posterUrl, savedAt, null, null, null, null, 0,
                0L, null, null, 0L);
    }

    @NonNull
    public String getAnimeId() { return animeId; }
    public void setAnimeId(@NonNull String animeId) { this.animeId = animeId; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getPosterUrl() { return posterUrl; }
    public void setPosterUrl(String posterUrl) { this.posterUrl = posterUrl; }

    public long getSavedAt() { return savedAt; }
    public void setSavedAt(long savedAt) { this.savedAt = savedAt; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public String getReleaseYear() { return releaseYear; }
    public void setReleaseYear(String releaseYear) { this.releaseYear = releaseYear; }

    public String getAnimeType() { return animeType; }
    public void setAnimeType(String animeType) { this.animeType = animeType; }

    public String getRating() { return rating; }
    public void setRating(String rating) { this.rating = rating; }

    public int getTotalEpisodes() { return totalEpisodes; }
    public void setTotalEpisodes(int totalEpisodes) { this.totalEpisodes = totalEpisodes; }

    public long getShikimoriId() { return shikimoriId; }
    public void setShikimoriId(long shikimoriId) { this.shikimoriId = shikimoriId; }

    public String getFranchiseKey() { return franchiseKey; }
    public void setFranchiseKey(String franchiseKey) { this.franchiseKey = franchiseKey; }

    public String getFranchiseName() { return franchiseName; }
    public void setFranchiseName(String franchiseName) { this.franchiseName = franchiseName; }

    public long getFranchiseOrder() { return franchiseOrder; }
    public void setFranchiseOrder(long franchiseOrder) { this.franchiseOrder = franchiseOrder; }
}
