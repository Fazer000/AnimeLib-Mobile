package com.example.animelib.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WebViewAccessHelperTest {

    private static final String ATTACHED_DDOS_GUARD_HTML =
            "<!DOCTYPE html>"
                    + "<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\">"
                    + "<title>DDoS-Guard</title>"
                    + "<link rel=\"stylesheet\" href=\"./DDoS-Guard_files/geoblocked.css\"></head>"
                    + "<body data-ddg-origin=\"true\" data-ddg-l10n=\"true\">"
                    + "<div class=\"container\"><div class=\"top\">"
                    + "<h1 id=\"ddg-l10n-title\"><span class=\"ddg-origin\">v5.animelib.org</span> недоступен</h1>"
                    + "<p id=\"ddg-l10n-description\">Владелец сайта запретил доступ из вашей сети</p>"
                    + "<div class=\"accordion\"><button class=\"accordion-header\">"
                    + "<span id=\"ddg-l10n-info-title\">Почему это произошло и что можно сделать</span>"
                    + "</button><div class=\"accordion-collapse show\"><div id=\"ddg-l10n-info-detail\">...</div></div></div></div>"
                    + "<footer class=\"bottom\"><div id=\"request-info\" class=\"bottom-text\">Request ID: RcWc0hIYPDseZy6l</div></footer>"
                    + "</div><script src=\"./DDoS-Guard_files/geoblocked.js\"></script></body></html>";

    @Test
    public void detectsAttachedDdosGuardGeoblockPage() {
        assertTrue(WebViewAccessHelper.isDdosGuardGeoblockHtml(ATTACHED_DDOS_GUARD_HTML));
    }

    @Test
    public void ignoresNormalAnimelibPage() {
        String normalHtml = "<!DOCTYPE html><html><head><title>AnimeLib — смотреть аниме онлайн</title></head>"
                + "<body><header><a href=\"/ru\">AnimeLib</a></header><main><h1>Каталог аниме</h1></main></body></html>";
        assertFalse(WebViewAccessHelper.isDdosGuardGeoblockHtml(normalHtml));
    }

    @Test
    public void ignoresGenericNonGeoblockDdosGuardChallenge() {
        String challengeHtml = "<!DOCTYPE html><html><head><title>DDoS-Guard</title></head>"
                + "<body><div>Checking your browser before accessing the site...</div></body></html>";
        assertFalse(WebViewAccessHelper.isDdosGuardGeoblockHtml(challengeHtml));
    }

    @Test
    public void parsesJsDdosGuardResultCorrectly() {
        WebViewAccessHelper.DdosGuardInspectResult detected =
                WebViewAccessHelper.parseDdosGuardInspectResult("\"ddg_geoblock|v5.animelib.org\"");
        assertTrue(detected.isGeoblocked);
        assertEquals("v5.animelib.org", detected.blockedOrigin);

        WebViewAccessHelper.DdosGuardInspectResult detectedNoOrigin =
                WebViewAccessHelper.parseDdosGuardInspectResult("\"ddg_geoblock|\"");
        assertTrue(detectedNoOrigin.isGeoblocked);
        assertNull(detectedNoOrigin.blockedOrigin);

        WebViewAccessHelper.DdosGuardInspectResult none =
                WebViewAccessHelper.parseDdosGuardInspectResult("\"none\"");
        assertFalse(none.isGeoblocked);
        assertNull(none.blockedOrigin);

        WebViewAccessHelper.DdosGuardInspectResult nullRes =
                WebViewAccessHelper.parseDdosGuardInspectResult("null");
        assertFalse(nullRes.isGeoblocked);
    }

    @Test
    public void detectsSlowLoadStuckStateCorrectly() {
        assertTrue(WebViewAccessHelper.isSlowLoadStillStuck("\"still_loading\""));
        assertTrue(WebViewAccessHelper.isSlowLoadStillStuck("null"));
        assertTrue(WebViewAccessHelper.isSlowLoadStillStuck("\"ddg_geoblock|v5.animelib.org\""));
        assertFalse(WebViewAccessHelper.isSlowLoadStillStuck("\"content_ready\""));
    }

    @Test
    public void resolvesAlternateAnimelibDomainAndPreservesPath() {
        WebViewAccessHelper.SwitchSuggestion fromCis = WebViewAccessHelper.resolveSwitchSuggestion(
                "https://v5.animelib.org/ru?section=home-updates-9439321", false);
        assertEquals("v5.animelib.org", fromCis.currentHost);
        assertEquals("https://animelib.org", fromCis.targetBaseUrl);
        assertEquals("https://animelib.org/ru?section=home-updates-9439321", fromCis.targetLoadUrl);
        assertEquals("animelib.org", fromCis.targetHost);
        assertTrue(fromCis.targetIsOtherRegion);

        WebViewAccessHelper.SwitchSuggestion fromOther = WebViewAccessHelper.resolveSwitchSuggestion(
                "https://animelib.org/ru/anime/12345", true);
        assertEquals("animelib.org", fromOther.currentHost);
        assertEquals("https://v5.animelib.org", fromOther.targetBaseUrl);
        assertEquals("https://v5.animelib.org/ru/anime/12345", fromOther.targetLoadUrl);
        assertEquals("v5.animelib.org", fromOther.targetHost);
        assertFalse(fromOther.targetIsOtherRegion);
    }

    @Test
    public void resolvesRanobelibFallbackToAnimelib() {
        WebViewAccessHelper.SwitchSuggestion fromRanobe = WebViewAccessHelper.resolveSwitchSuggestion(
                "https://ranobelib.me/ru/book/123", false);
        assertEquals("https://animelib.org", fromRanobe.targetBaseUrl);
        assertEquals("https://animelib.org", fromRanobe.targetLoadUrl);
        assertTrue(fromRanobe.targetIsOtherRegion);
    }

    @Test
    public void monitorsAnimelibAndConfiguredDomainsOnly() {
        assertTrue(WebViewAccessHelper.isMonitoredSiteUrl("https://v5.animelib.org/ru", null));
        assertTrue(WebViewAccessHelper.isMonitoredSiteUrl("https://animelib.org/ru/catalog", null));
        assertTrue(WebViewAccessHelper.isMonitoredSiteUrl("https://custom.mirror.example/ru", "https://custom.mirror.example"));
        assertFalse(WebViewAccessHelper.isMonitoredSiteUrl("https://kodik.info/seria/123", "https://v5.animelib.org"));
        assertFalse(WebViewAccessHelper.isMonitoredSiteUrl("https://www.youtube.com/embed/abc", "https://v5.animelib.org"));
        assertFalse(WebViewAccessHelper.isMonitoredSiteUrl("about:blank", "https://v5.animelib.org"));
    }
}
