package com.example.animelib.models;

import java.io.Serializable;

public class DownloadTask implements Serializable {
    private String animeId;
    private String animeTitle;
    private String posterUrl;
    private int episodeId;
    private String episodeNumber;
    private String episodeName;
    private String teamName;
    private int teamId;
    private int playerId;
    private int translationTypeId;
    private String playerType; // "animelib" or "kodik"
    private String quality; // "1080", "720", "480", "360"

    public DownloadTask(String animeId, String animeTitle, String posterUrl, int episodeId,
                        String episodeNumber, String episodeName, String teamName, int teamId,
                        String playerType, String quality) {
        this(animeId, animeTitle, posterUrl, episodeId, episodeNumber, episodeName,
                teamName, teamId, 0, 0, playerType, quality);
    }

    public DownloadTask(String animeId, String animeTitle, String posterUrl, int episodeId,
                        String episodeNumber, String episodeName, String teamName, int teamId,
                        int playerId, String playerType, String quality) {
        this(animeId, animeTitle, posterUrl, episodeId, episodeNumber, episodeName,
                teamName, teamId, playerId, 0, playerType, quality);
    }

    public DownloadTask(String animeId, String animeTitle, String posterUrl, int episodeId,
                        String episodeNumber, String episodeName, String teamName, int teamId,
                        int playerId, int translationTypeId, String playerType, String quality) {
        this.animeId = animeId;
        this.animeTitle = animeTitle;
        this.posterUrl = posterUrl;
        this.episodeId = episodeId;
        this.episodeNumber = episodeNumber;
        this.episodeName = episodeName;
        this.teamName = teamName;
        this.teamId = teamId;
        this.playerId = playerId;
        this.translationTypeId = translationTypeId;
        this.playerType = playerType;
        this.quality = quality;
    }

    public String getAnimeId() { return animeId; }
    public String getAnimeTitle() { return animeTitle; }
    public void setAnimeTitle(String animeTitle) { this.animeTitle = animeTitle; }
    public String getPosterUrl() { return posterUrl; }
    public void setPosterUrl(String posterUrl) { this.posterUrl = posterUrl; }
    public int getEpisodeId() { return episodeId; }
    public String getEpisodeNumber() { return episodeNumber; }
    public String getEpisodeName() { return episodeName; }
    public String getTeamName() { return teamName; }
    public int getTeamId() { return teamId; }
    public int getPlayerId() { return playerId; }
    public int getTranslationTypeId() { return translationTypeId; }
    public String getPlayerType() { return playerType; }
    public String getQuality() { return quality; }
}
