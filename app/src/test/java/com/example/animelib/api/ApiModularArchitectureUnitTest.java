package com.example.animelib.api;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class ApiModularArchitectureUnitTest {

    @Test
    public void requestCache_deduplicatesInFlightRequestsAndNotifiesAllListeners() {
        ApiCacheManager.RequestCache<String, String> cache = new ApiCacheManager.RequestCache<>(4);
        List<String> results = new ArrayList<>();

        boolean firstStarted = cache.registerOrAttach("key1", new ApiCacheManager.CallbackNotifier<String>() {
            @Override
            public void onSuccess(String data) {
                results.add("cb1:" + data);
            }

            @Override
            public void onError(String error) {
                fail("Should not error");
            }
        });

        boolean secondStarted = cache.registerOrAttach("key1", new ApiCacheManager.CallbackNotifier<String>() {
            @Override
            public void onSuccess(String data) {
                results.add("cb2:" + data);
            }

            @Override
            public void onError(String error) {
                fail("Should not error");
            }
        });

        assertTrue("First call must start network request", firstStarted);
        assertFalse("Second concurrent call must attach to existing request", secondStarted);

        cache.put("key1", "payload");
        cache.dispatchSuccess("key1", "payload");

        assertEquals(2, results.size());
        assertTrue(results.contains("cb1:payload"));
        assertTrue(results.contains("cb2:payload"));
        assertEquals("payload", cache.getValid("key1", 60_000L));
        assertEquals("payload", cache.getStale("key1"));
    }

    @Test
    public void requestCache_dispatchesErrorsAndAllowsRetryAfterCompletion() {
        ApiCacheManager.RequestCache<String, String> cache = new ApiCacheManager.RequestCache<>(4);
        AtomicInteger errorCount = new AtomicInteger(0);

        assertTrue(cache.registerOrAttach("k_err", new ApiCacheManager.CallbackNotifier<String>() {
            @Override
            public void onSuccess(String data) {}

            @Override
            public void onError(String error) {
                errorCount.incrementAndGet();
            }
        }));
        assertFalse(cache.registerOrAttach("k_err", new ApiCacheManager.CallbackNotifier<String>() {
            @Override
            public void onSuccess(String data) {}

            @Override
            public void onError(String error) {
                errorCount.incrementAndGet();
            }
        }));

        cache.dispatchError("k_err", "HTTP 500");
        assertEquals(2, errorCount.get());

        // Subsequent request with same key should start fresh
        assertTrue(cache.registerOrAttach("k_err", null));
        cache.dispatchError("k_err", "done");
    }

    @Test
    public void apiClientCore_extractsSlugsIdsAndTimecodesCorrectly() {
        assertEquals("24653--sakamoto-days-part-2-anime",
                ApiService.extractMediaSlugFromUrl("https://animelib.org/ru/anime/24653--sakamoto-days-part-2-anime/watch?ep=1#comments"));
        assertEquals("24653",
                ApiClientCore.extractAnimeId("https://animelib.org/ru/anime/24653--sakamoto-days-part-2-anime/watch"));
        assertEquals("24653--sakamoto-days-part-2-anime",
                ApiClientCore.extractAnimeSlug("https://animelib.org/ru/anime/24653--sakamoto-days-part-2-anime?tab=info"));
        assertEquals(52991L,
                ApiService.extractShikimoriId("https://shikimori.io/animes/z52991-sousou-no-frieren"));
        assertEquals("12:05", ApiService.formatTimecode(725_000L));
        assertEquals("00:00", ApiService.formatTimecode(-100L));
    }

    @Test
    public void cacheManager_supportsAliasKeysBetweenSlugAndNumericId() {
        ApiCacheManager.RequestCache<String, String> cache = new ApiCacheManager.RequestCache<>(8);
        String slugKey = "24653--sakamoto-days-part-2-anime";
        String idKey = ApiClientCore.extractAnimeId(slugKey);
        assertEquals("24653", idKey);

        cache.put(slugKey, "AnimeDataPayload");
        cache.put(idKey, "AnimeDataPayload");

        assertEquals("AnimeDataPayload", cache.getValid(slugKey, 60_000L));
        assertEquals("AnimeDataPayload", cache.getValid(idKey, 60_000L));

        cache.remove(slugKey);
        cache.remove(idKey);
        assertNull(cache.getValid(slugKey, 60_000L));
        assertNull(cache.getValid(idKey, 60_000L));
    }

    @Test
    public void apiClientCore_usesUnifiedHapiDomain() {
        assertEquals("https://hapi.hentaicdn.org/api", ApiClientCore.API_BASE_HAPI);
        assertEquals("https://hapi.hentaicdn.org/api", ApiClientCore.API_BASE_CDNLIBS);
    }

    @Test
    public void shikimoriApi_prioritizesSakuraThenIoThenRipWithExpectedHeaders() {
        String[] franchiseEndpoints = ShikimoriApi.buildAnimeEndpoints(52991L, "/franchise");
        assertArrayEquals(
                new String[]{
                        "https://sakura.shikimori.site/api/animes/52991/franchise",
                        "https://shikimori.io/api/animes/52991/franchise",
                        "https://shikimori.rip/api/animes/52991/franchise"
                },
                franchiseEndpoints
        );

        String[] detailsEndpoints = ShikimoriApi.buildAnimeEndpoints(52991L, "");
        assertArrayEquals(
                new String[]{
                        "https://sakura.shikimori.site/api/animes/52991",
                        "https://shikimori.io/api/animes/52991",
                        "https://shikimori.rip/api/animes/52991"
                },
                detailsEndpoints
        );

        okhttp3.Request primaryReq = ShikimoriApi.buildShikimoriRequest(franchiseEndpoints[0]);
        assertNull(primaryReq.header("Referer"));
        assertEquals(ShikimoriApi.SHIKIMORI_USER_AGENT, primaryReq.header("User-Agent"));

        okhttp3.Request secondaryReq = ShikimoriApi.buildShikimoriRequest(franchiseEndpoints[1]);
        assertNull(secondaryReq.header("Referer"));
        assertEquals(ShikimoriApi.SHIKIMORI_USER_AGENT, secondaryReq.header("User-Agent"));

        okhttp3.Request tertiaryReq = ShikimoriApi.buildShikimoriRequest(franchiseEndpoints[2]);
        assertNull(tertiaryReq.header("Referer"));
        assertEquals(ShikimoriApi.SHIKIMORI_USER_AGENT, tertiaryReq.header("User-Agent"));

        okhttp3.Request browserFallbackReq = ShikimoriApi.buildShikimoriRequest(
                franchiseEndpoints[0],
                ApiClientCore.USER_AGENT_MOBILE
        );
        assertNull(browserFallbackReq.header("Referer"));
        assertEquals(ApiClientCore.USER_AGENT_MOBILE, browserFallbackReq.header("User-Agent"));
    }

    @Test
    public void shikimoriApi_resolvesRedirectsSafelyWithoutLeakingToBlockedDomains() {
        assertEquals(
                "https://sakura.shikimori.site/api/animes/52991/franchise/",
                ShikimoriApi.resolveSafeRedirectUrl(
                        "https://sakura.shikimori.site/api/animes/52991/franchise",
                        "https://shikimori.one/api/animes/52991/franchise/"
                )
        );
        assertEquals(
                "https://sakura.shikimori.site/api/animes/52991/franchise?foo=1",
                ShikimoriApi.resolveSafeRedirectUrl(
                        "https://sakura.shikimori.site/api/animes/52991/franchise",
                        "/api/animes/52991/franchise?foo=1"
                )
        );
        assertNull(
                ShikimoriApi.resolveSafeRedirectUrl(
                        "https://sakura.shikimori.site/api/animes/52991/franchise",
                        "https://shikimori.io/api/animes/52991/franchise"
                )
        );
        assertEquals(52991L, ApiService.extractShikimoriId("https://sakura.shikimori.site/animes/y52991-sousou-no-frieren"));
        assertEquals(52991L, ApiService.extractShikimoriId("https://sakura.shikimori.site/animes/x52991-sousou-no-frieren"));
    }
}
