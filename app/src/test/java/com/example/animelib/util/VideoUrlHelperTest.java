package com.example.animelib.util;

import com.example.animelib.api.AnimeCatalogApi;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class VideoUrlHelperTest {

    @Before
    public void setUp() {
        VideoUrlHelper.clearDynamicVideoServersForTests();
        AnimelibCdnManager.resetState();
    }

    @After
    public void tearDown() {
        VideoUrlHelper.clearDynamicVideoServersForTests();
        AnimelibCdnManager.resetState();
    }

    @Test
    public void toAbsoluteVideoUrl_resolvesRelativeProtocolRelativeAndCdnDomains() {
        assertNull(VideoUrlHelper.toAbsoluteVideoUrl(null, VideoUrlHelper.DOMAIN_MAIN));
        assertNull(VideoUrlHelper.toAbsoluteVideoUrl("   ", VideoUrlHelper.DOMAIN_MAIN));

        assertEquals(
                "https://video1.cdnlibs.org/.%D0%B0s//uploads/v/1080.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("/uploads/v/1080.mp4", VideoUrlHelper.DOMAIN_MAIN)
        );
        assertEquals(
                "https://video1.cdnlibs.org/.%D0%B0s//uploads/v/1080.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("uploads/v/1080.mp4", VideoUrlHelper.DOMAIN_MAIN)
        );
        assertEquals(
                "https://video1.cdnlibs.org/.%D0%B0s//uploads/v/1080.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("https://video2.cdnlibs.org/uploads/v/1080.mp4", VideoUrlHelper.DOMAIN_MAIN)
        );
        assertEquals(
                "https://video1.cdnlibs.org/.%D0%B0s//uploads/v/1080.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("https://video1.cdnlibs.org/.%D0%B0s/uploads/v/1080.mp4", VideoUrlHelper.DOMAIN_MAIN)
        );
        assertEquals(
                "https://video2.cdnlibs.org/uploads/v/1080.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("uploads/v/1080.mp4", VideoUrlHelper.DOMAIN_SECONDARY_1)
        );
        assertEquals(
                "https://video1.imglib.info/uploads/v/1080.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("//video2.cdnlibs.org/uploads/v/1080.mp4", VideoUrlHelper.DOMAIN_SECONDARY_2)
        );
        assertEquals(
                "https://external.cdn.example/video.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("//external.cdn.example/video.mp4", VideoUrlHelper.DOMAIN_MAIN)
        );
        assertEquals(
                "https://video2.cdnlibs.org/uploads/v/720.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("https://video1.cdnlibs.org/.%D0%B0s//uploads/v/720.mp4", VideoUrlHelper.DOMAIN_SECONDARY_1)
        );
    }

    @Test
    public void toAbsoluteVideoUrl_doesNotTreatDoubleSlashRelativePathsAsProtocolRelativeHosts() {
        assertEquals(
                "https://video1.cdnlibs.org/.%D0%B0s//uploads/converted_videos/anime/26685/ep_1080.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("//uploads/converted_videos/anime/26685/ep_1080.mp4", VideoUrlHelper.DOMAIN_MAIN)
        );
        assertEquals(
                "https://video2.cdnlibs.org/anime/26685/players/173991/video_720.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("//anime/26685/players/173991/video_720.mp4", VideoUrlHelper.DOMAIN_SECONDARY_1)
        );
    }

    @Test
    public void buildAnimelibCandidateUrls_includesPrimaryPathVariantsAndFallbackServersWithoutDuplicates() {
        String rawHref = "/uploads/converted_videos/anime/26685/players/173991/video_1080.mp4";
        List<String> candidates = VideoUrlHelper.buildAnimelibCandidateUrls(rawHref, VideoUrlHelper.DOMAIN_MAIN);

        assertFalse(candidates.isEmpty());
        assertEquals(
                "https://video1.cdnlibs.org/.%D0%B0s//uploads/converted_videos/anime/26685/players/173991/video_1080.mp4",
                candidates.get(0)
        );
        // Primary server path variants
        assertTrue(candidates.contains(
                "https://video1.cdnlibs.org/.%D0%B0s/uploads/converted_videos/anime/26685/players/173991/video_1080.mp4"));
        assertTrue(candidates.contains(
                "https://video1.cdnlibs.org/uploads/converted_videos/anime/26685/players/173991/video_1080.mp4"));
        // Fallback servers with and without obfuscated prefix
        assertTrue(candidates.contains(
                "https://video2.cdnlibs.org/uploads/converted_videos/anime/26685/players/173991/video_1080.mp4"));
        assertTrue(candidates.contains(
                "https://video2.cdnlibs.org/.%D0%B0s//uploads/converted_videos/anime/26685/players/173991/video_1080.mp4"));
        assertTrue(candidates.contains(
                "https://video1.imglib.info/uploads/converted_videos/anime/26685/players/173991/video_1080.mp4"));
        assertTrue(candidates.contains(
                "https://video1.imglib.info/.%D0%B0s//uploads/converted_videos/anime/26685/players/173991/video_1080.mp4"));

        // Ensure deduplication
        Set<String> unique = new LinkedHashSet<>(candidates);
        assertEquals(candidates.size(), unique.size());
    }

    @Test
    public void parseVideoServersJson_andUpdateDynamicVideoServers_filtersSiteIdsAndRoutesCustomServer() {
        String json = "{"
                + "\"data\": {"
                + "  \"videoServers\": ["
                + "    {\"id\": \"main\", \"label\": \"Основной\", \"url\": \"https://video1.cdnlibs.org/.%D0%B0s/\", \"site_ids\": [5]},"
                + "    {\"id\": \"secondary_3\", \"label\": \"Резервный 3\", \"url\": \"https://video3.cdnlibs.org/.%D0%B0s/\", \"site_ids\": [5]},"
                + "    {\"id\": \"manga_only\", \"label\": \"Manga\", \"url\": \"https://manga.cdnlibs.org/\", \"site_ids\": [1, 2]}"
                + "  ]"
                + "}"
                + "}";

        List<VideoUrlHelper.VideoServerInfo> parsed = AnimeCatalogApi.parseVideoServersJson(json);
        assertEquals(2, parsed.size());
        assertEquals("main", parsed.get(0).id);
        assertTrue(parsed.get(0).trailingSlash);
        assertEquals("secondary_3", parsed.get(1).id);

        VideoUrlHelper.updateDynamicVideoServers(parsed);
        assertEquals(
                "https://video3.cdnlibs.org/.%D0%B0s//uploads/ep/1080.mp4",
                VideoUrlHelper.toAbsoluteVideoUrl("/uploads/ep/1080.mp4", "secondary_3")
        );
        assertEquals("secondary_3", VideoUrlHelper.findDynamicDomainKey("https://video3.cdnlibs.org/.%D0%B0s//uploads/ep/1080.mp4"));
        assertTrue(VideoUrlHelper.isKnownDynamicCdnUrl("https://video3.cdnlibs.org/uploads/ep/1080.mp4"));
        assertTrue(VideoUrlHelper.getOrderedDomainKeys().containsAll(
                Arrays.asList("main", "secondary_1", "secondary_2", "secondary_3")));
    }
}

