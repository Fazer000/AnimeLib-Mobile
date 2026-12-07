package com.example.animelib.controllers;

import androidx.media3.common.PlaybackException;
import androidx.media3.datasource.FileDataSource;

import com.example.animelib.adapters.PlayerOptionsAdapter;
import com.example.animelib.data.entity.DownloadedEpisodeEntity;
import com.example.animelib.models.EpisodeResponse;
import com.example.animelib.models.EpisodesListResponse;

import org.junit.Test;

import java.io.IOException;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class PlayerDownloadControllerTest {

    @Test
    public void findDownloadedEpisodeForVoiceover_returnsNullWhenSelectedTeamNotDownloaded() {
        EpisodesListResponse.EpisodeItem ep1 = createEpisode(101, "1");
        DownloadedEpisodeEntity dlAnilib = createDownloaded("1_101_AniLiberty", 101, "1", "AniLiberty", "animelib");
        List<DownloadedEpisodeEntity> downloads = Collections.singletonList(dlAnilib);

        EpisodeResponse.PlayerData shiza = createPlayer("animelib", "SHIZA Project");
        assertNull(PlayerDownloadController.findDownloadedEpisodeForVoiceover(downloads, ep1, shiza));
    }

    @Test
    public void findDownloadedEpisodeForVoiceover_prefersExactTeamAndPlayerType() {
        EpisodesListResponse.EpisodeItem ep1 = createEpisode(101, "1");
        DownloadedEpisodeEntity dlKodik = createDownloaded("1_101_kodik", 101, "1", "AniLibria", "kodik");
        DownloadedEpisodeEntity dlAnimelib = createDownloaded("1_101_animelib", 101, "1", "AniLibria", "animelib");
        List<DownloadedEpisodeEntity> downloads = Arrays.asList(dlKodik, dlAnimelib);

        EpisodeResponse.PlayerData animelibPlayer = createPlayer("animelib", " anilibria ");
        EpisodeResponse.PlayerData kodikPlayer = createPlayer("kodik", "AniLibria");

        assertSame(dlAnimelib, PlayerDownloadController.findDownloadedEpisodeForVoiceover(downloads, ep1, animelibPlayer));
        assertSame(dlKodik, PlayerDownloadController.findDownloadedEpisodeForVoiceover(downloads, ep1, kodikPlayer));

        List<DownloadedEpisodeEntity> animelibOnly = Collections.singletonList(dlAnimelib);
        assertNull(PlayerDownloadController.findDownloadedEpisodeForVoiceover(animelibOnly, ep1, kodikPlayer));
    }

    @Test
    public void findDownloadedEpisodeForVoiceover_returnsFirstMatchWhenPlayerDataIsNull() {
        EpisodesListResponse.EpisodeItem ep1 = createEpisode(101, "1");
        EpisodesListResponse.EpisodeItem ep2 = createEpisode(102, "2");
        DownloadedEpisodeEntity dlEp1 = createDownloaded("1_101_AniLiberty", 101, "1", "AniLiberty", "animelib");
        List<DownloadedEpisodeEntity> downloads = Collections.singletonList(dlEp1);

        assertSame(dlEp1, PlayerDownloadController.findDownloadedEpisodeForVoiceover(downloads, ep1, null));
        assertNull(PlayerDownloadController.findDownloadedEpisodeForVoiceover(downloads, ep2, null));
    }

    @Test
    public void isVoiceoverDownloaded_matchesSpecificEpisodeTeamAndPlayerType() {
        EpisodesListResponse.EpisodeItem ep1 = createEpisode(101, "1");
        EpisodesListResponse.EpisodeItem ep2 = createEpisode(102, "2");
        DownloadedEpisodeEntity dlAnimelib = createDownloaded("1_101_animelib", 101, "1", "AniLibria", "animelib");
        List<DownloadedEpisodeEntity> downloads = Collections.singletonList(dlAnimelib);

        EpisodeResponse.PlayerData animelibAnilibria = createPlayer("animelib", "AniLibria");
        EpisodeResponse.PlayerData kodikAnilibria = createPlayer("kodik", "AniLibria");
        EpisodeResponse.PlayerData animelibShiza = createPlayer("animelib", "SHIZA Project");

        assertTrue(PlayerOptionsAdapter.isVoiceoverDownloaded(animelibAnilibria, ep1, downloads));
        assertFalse(PlayerOptionsAdapter.isVoiceoverDownloaded(kodikAnilibria, ep1, downloads));
        assertFalse(PlayerOptionsAdapter.isVoiceoverDownloaded(animelibShiza, ep1, downloads));
        assertFalse(PlayerOptionsAdapter.isVoiceoverDownloaded(animelibAnilibria, ep2, downloads));
        assertFalse(PlayerOptionsAdapter.isVoiceoverDownloaded(null, ep1, downloads));
        assertFalse(PlayerOptionsAdapter.isVoiceoverDownloaded(animelibAnilibria, null, downloads));
        assertFalse(PlayerOptionsAdapter.isVoiceoverDownloaded(animelibAnilibria, ep1, null));
    }

    @Test
    public void isVoiceoverDownloaded_differentiatesSameTeamNameByPlayerIdAndTeamId() {
        EpisodesListResponse.EpisodeItem ep1 = createEpisode(101, "1");
        DownloadedEpisodeEntity dlFirst = createDownloadedWithIds(
                "1_101_p5001_animelib", 101, "1", "AniLibria", "animelib", 5001, 10, "Озвучка");
        List<DownloadedEpisodeEntity> downloads = Collections.singletonList(dlFirst);

        EpisodeResponse.PlayerData downloadedVoiceover = createPlayerWithIds("animelib", "AniLibria", 5001, 10, 2, "Озвучка");
        EpisodeResponse.PlayerData sameNameDifferentIds = createPlayerWithIds("animelib", "AniLibria", 5002, 20, 2, "Озвучка");
        EpisodeResponse.PlayerData sameNameAndTeamDifferentPlayerId = createPlayerWithIds("animelib", "AniLibria", 5003, 10, 1, "Субтитры");

        assertTrue(PlayerOptionsAdapter.isVoiceoverDownloaded(downloadedVoiceover, ep1, downloads));
        assertFalse(PlayerOptionsAdapter.isVoiceoverDownloaded(sameNameDifferentIds, ep1, downloads));
        assertFalse(PlayerOptionsAdapter.isVoiceoverDownloaded(sameNameAndTeamDifferentPlayerId, ep1, downloads));
    }

    @Test
    public void findDownloadedEpisodeForVoiceoverIds_supportsLegacyRowsAndMatchesByTeamIdAcrossEpisodes() {
        EpisodesListResponse.EpisodeItem ep1 = createEpisode(101, "1");
        DownloadedEpisodeEntity legacyRow = createDownloaded("legacy_101", 101, "1", "AniLibria", "animelib");
        EpisodeResponse.PlayerData modernQuery = createPlayerWithIds("animelib", "AniLibria", 5001, 10, 2, "Озвучка");

        // Legacy rows (playerId=0, teamId=0) still match by name + type for backwards compatibility
        assertSame(legacyRow, PlayerDownloadController.findDownloadedEpisodeForVoiceover(
                Collections.singletonList(legacyRow), ep1, modernQuery));

        // Cross-episode lookup (playerId=0, teamId=10) matches downloaded row with teamId=10 but not teamId=20
        DownloadedEpisodeEntity dlTeam10 = createDownloadedWithIds(
                "ep2_t10", 102, "2", "AniLibria", "animelib", 6001, 10, "Озвучка");
        assertSame(dlTeam10, PlayerDownloadController.findDownloadedEpisodeForVoiceoverIds(
                Collections.singletonList(dlTeam10), 102, "2", 0, 10, "AniLibria", "animelib", "Озвучка"));
        assertNull(PlayerDownloadController.findDownloadedEpisodeForVoiceoverIds(
                Collections.singletonList(dlTeam10), 102, "2", 0, 20, "AniLibria", "animelib", "Озвучка"));
    }

    @Test
    public void isMatchingPlayer_doesNotCollideOnSameTeamNameWithDifferentTeamIds() {
        EpisodeResponse.PlayerData p1 = createPlayerWithIds("animelib", "AniLibria", 5001, 10, 2, "Озвучка");
        EpisodeResponse.PlayerData p2 = createPlayerWithIds("animelib", "AniLibria", 5002, 20, 2, "Озвучка");
        EpisodeResponse.PlayerData p1NextEp = createPlayerWithIds("animelib", "AniLibria", 6001, 10, 2, "Озвучка");

        assertFalse(PlayerOptionsAdapter.isMatchingPlayer(p1, p2));
        assertTrue(PlayerOptionsAdapter.isMatchingPlayer(p1, p1NextEp));
    }

    @Test
    public void isCorruptedDownloadedFileError_detectsOutOfRangeAndFileDataSourceErrorsOnLocalFile() {
        FileDataSource.FileDataSourceException fileCause = new FileDataSource.FileDataSourceException(
                new IOException("eof"),
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
        );

        String localUri = "file:///storage/emulated/0/Android/data/com.aistudio.animelib.mgyxza/files/cached_episodes/15460/ep_81349_12_AniLibria_TV_t32412_animelib.mp4";
        assertTrue(PlayerVideoResolverController.isCorruptedDownloadedFileError(
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, fileCause, localUri, true));
        assertTrue(PlayerVideoResolverController.isCorruptedDownloadedFileError(
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, fileCause, localUri, false));
        assertTrue(PlayerVideoResolverController.isCorruptedDownloadedFileError(
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED, fileCause, localUri, false));

        // Never triggers for online HTTP URLs even if error code matches
        assertFalse(PlayerVideoResolverController.isCorruptedDownloadedFileError(
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, fileCause, "https://cdn.example.com/video.mp4", false));
        assertFalse(PlayerVideoResolverController.isCorruptedDownloadedFileError(
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, fileCause, "https://cdn.example.com/video.mp4", true));
        assertFalse(PlayerVideoResolverController.isCorruptedDownloadedFileError(
                null, localUri, true));
    }

    private static EpisodesListResponse.EpisodeItem createEpisode(int id, String number) {
        EpisodesListResponse.EpisodeItem item = new EpisodesListResponse.EpisodeItem();
        item.setId(id);
        item.setNumber(number);
        return item;
    }

    private static DownloadedEpisodeEntity createDownloaded(
            String id, int epId, String epNum, String teamName, String playerType) {
        return new DownloadedEpisodeEntity(
                id, "1", "Anime", epId, epNum, "Episode " + epNum,
                teamName, playerType, "/tmp/" + id + ".mp4", 1024L, 1000L, "1080p"
        );
    }

    private static DownloadedEpisodeEntity createDownloadedWithIds(
            String id, int epId, String epNum, String teamName, String playerType,
            int playerId, int teamId, String translationType) {
        return new DownloadedEpisodeEntity(
                id, "1", "Anime", epId, epNum, "Episode " + epNum,
                teamName, playerType, "/tmp/" + id + ".mp4", 1024L, 1000L, "1080p",
                null, null, "1", translationType, 1440000L, playerId, teamId
        );
    }

    private static EpisodeResponse.PlayerData createPlayer(String playerType, String teamName) {
        EpisodeResponse.PlayerData pd = new EpisodeResponse.PlayerData();
        pd.setPlayer(playerType);
        EpisodeResponse.Team team = new EpisodeResponse.Team();
        team.setName(teamName);
        pd.setTeam(team);
        return pd;
    }

    private static EpisodeResponse.PlayerData createPlayerWithIds(
            String playerType, String teamName, int playerId, int teamId, int transId, String transLabel) {
        EpisodeResponse.PlayerData pd = createPlayer(playerType, teamName);
        pd.setId(playerId);
        pd.getTeam().setId(teamId);
        EpisodeResponse.TranslationType tt = new EpisodeResponse.TranslationType();
        tt.setId(transId);
        tt.setLabel(transLabel);
        pd.setTranslationType(tt);
        return pd;
    }
}
