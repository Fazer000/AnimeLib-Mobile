package com.example.animelib.util;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ImageLoaderUrlUnitTest {

    @Test
    public void normalizeImageUrl_handlesNullAndBlank() {
        assertNull(ImageLoader.normalizeImageUrl(null));
        assertNull(ImageLoader.normalizeImageUrl(""));
        assertNull(ImageLoader.normalizeImageUrl("   \t\n "));
    }

    @Test
    public void normalizeImageUrl_prependsHttpsForProtocolRelativeUrls() {
        assertEquals(
                "https://cover.imglib.info/uploads/cover/123.jpg",
                ImageLoader.normalizeImageUrl("//cover.imglib.info/uploads/cover/123.jpg")
        );
        assertEquals(
                "https://cdn.example.org/img.webp",
                ImageLoader.normalizeImageUrl("  //cdn.example.org/img.webp  ")
        );
    }

    @Test
    public void normalizeImageUrl_preservesAbsoluteHttpAndHttpsUrls() {
        assertEquals(
                "https://cover.imglib.info/uploads/anime/poster.jpg",
                ImageLoader.normalizeImageUrl("https://cover.imglib.info/uploads/anime/poster.jpg")
        );
        assertEquals(
                "http://shikimori.io/system/animes/original/1.jpg",
                ImageLoader.normalizeImageUrl(" http://shikimori.io/system/animes/original/1.jpg ")
        );
    }

    @Test
    public void normalizeImageUrl_resolvesRelativePathsToCoverOrigin() {
        assertEquals(
                "https://cover.imglib.info/uploads/cover/foo/cover.jpg",
                ImageLoader.normalizeImageUrl("/uploads/cover/foo/cover.jpg")
        );
        assertEquals(
                "https://cover.imglib.info/uploads/cover/foo/cover.jpg",
                ImageLoader.normalizeImageUrl("uploads/cover/foo/cover.jpg")
        );
    }

    @Test
    public void buildCandidateReferers_usesActiveSiteOriginForImglibAndCdnlibs() {
        List<String> cisReferers = ImageLoader.buildCandidateReferers(
                "https://cover.imglib.info/uploads/cover/foo/cover.jpg",
                "https://v5.animelib.org/ru/anime/1",
                false
        );
        assertEquals(
                Arrays.asList("https://v5.animelib.org/", "https://animelib.org/"),
                cisReferers
        );

        List<String> otherReferers = ImageLoader.buildCandidateReferers(
                "https://cdnlibs.org/uploads/users/1/avatar.jpg",
                "https://animelib.org/ru",
                true
        );
        assertEquals(
                Arrays.asList("https://animelib.org/", "https://v5.animelib.org/"),
                otherReferers
        );
    }

    @Test
    public void buildCandidateReferers_includesCustomLibSiteOriginWithoutDuplicates() {
        List<String> referers = ImageLoader.buildCandidateReferers(
                "https://cover.imglib.info/uploads/cover/manga.jpg",
                "https://mangalib.me/ru/manga/1",
                false
        );
        assertEquals(
                Arrays.asList("https://v5.animelib.org/", "https://mangalib.me/", "https://animelib.org/"),
                referers
        );
    }

    @Test
    public void buildCandidateReferers_omitsRefererForShikimoriHosts() {
        assertEquals(
                Arrays.asList(""),
                ImageLoader.buildCandidateReferers("https://sakura.shikimori.site/system/animes/original/1.jpg", null, false)
        );
        assertEquals(
                Arrays.asList(""),
                ImageLoader.buildCandidateReferers("https://shikimori.io/system/animes/original/1.jpg", null, false)
        );
        assertEquals(
                Arrays.asList(""),
                ImageLoader.buildCandidateReferers("https://shikimori.rip/system/animes/original/1.jpg", null, false)
        );
        assertEquals("", ImageLoader.resolveDefaultReferer(null, "https://sakura.shikimori.site/system/animes/original/1.jpg"));
        assertEquals("", ImageLoader.resolveDefaultReferer(null, "https://shikimori.io/system/animes/original/1.jpg"));
        assertEquals("", ImageLoader.resolveDefaultReferer(null, "https://shikimori.rip/system/animes/original/1.jpg"));
    }

    @Test
    public void buildShikimoriTargetUrls_prioritizesSakuraThenIoThenRip() {
        List<String> expected = Arrays.asList(
                "https://sakura.shikimori.site/system/animes/original/1.jpg",
                "https://shikimori.io/system/animes/original/1.jpg",
                "https://shikimori.rip/system/animes/original/1.jpg"
        );
        assertEquals(expected, ImageLoader.buildShikimoriTargetUrls("https://sakura.shikimori.site/system/animes/original/1.jpg"));
        assertEquals(expected, ImageLoader.buildShikimoriTargetUrls("https://shikimori.io/system/animes/original/1.jpg"));
        assertEquals(expected, ImageLoader.buildShikimoriTargetUrls("https://shikimori.rip/system/animes/original/1.jpg"));
        assertEquals(
                Arrays.asList("https://cover.imglib.info/uploads/cover/1.jpg"),
                ImageLoader.buildShikimoriTargetUrls("https://cover.imglib.info/uploads/cover/1.jpg")
        );
    }

    @Test
    public void buildCandidateReferers_allowsEmptyFallbackForThirdPartyHostsOnly() {
        List<String> thirdParty = ImageLoader.buildCandidateReferers(
                "https://www.gravatar.com/avatar/abc",
                null,
                false
        );
        assertTrue(thirdParty.contains("https://v5.animelib.org/"));
        assertTrue(thirdParty.contains(""));

        List<String> imglib = ImageLoader.buildCandidateReferers(
                "https://cover.imglib.info/uploads/users/1/avatar.jpg",
                null,
                false
        );
        assertFalse(imglib.contains(""));
    }

    @Test
    public void resolveUserAgentForUrl_usesAnimeLibModVersionForShikimoriHosts() {
        String expected = "AnimeLibMod/" + com.example.animelib.BuildConfig.VERSION_NAME;
        assertEquals(expected, com.example.animelib.api.ShikimoriApi.SHIKIMORI_USER_AGENT);
        assertEquals(expected, ImageLoader.resolveUserAgentForUrl("https://sakura.shikimori.site/system/animes/original/1.jpg"));
        assertEquals(expected, ImageLoader.resolveUserAgentForUrl("https://shikimori.io/system/animes/original/1.jpg"));
        assertEquals(expected, ImageLoader.resolveUserAgentForUrl("https://shikimori.rip/system/animes/original/1.jpg"));
        assertFalse(expected.equals(ImageLoader.resolveUserAgentForUrl("https://cover.imglib.info/uploads/cover/1.jpg")));
        assertEquals(
                Arrays.asList(expected, ImageLoader.IMAGE_USER_AGENT),
                ImageLoader.buildCandidateUserAgents("https://sakura.shikimori.site/system/animes/original/1.jpg")
        );
        assertEquals(
                Arrays.asList(ImageLoader.IMAGE_USER_AGENT),
                ImageLoader.buildCandidateUserAgents("https://cover.imglib.info/uploads/cover/1.jpg")
        );
    }
}
