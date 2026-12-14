package com.example.animelib.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.net.URI;
import java.util.Locale;

/**
 * Утилита для распознавания страниц блокировки DDoS-Guard (geoblocked),
 * проверки зависшей загрузки WebView и расчёта альтернативного домена AnimeLib.
 */
public final class WebViewAccessHelper {

    public static final long SLOW_LOAD_THRESHOLD_MS = 12_000L;

    public enum AlertReason {
        DDOS_GUARD_BLOCKED,
        SLOW_LOAD
    }

    public static final class DdosGuardInspectResult {
        public final boolean isGeoblocked;
        @Nullable
        public final String blockedOrigin;

        public DdosGuardInspectResult(boolean isGeoblocked, @Nullable String blockedOrigin) {
            this.isGeoblocked = isGeoblocked;
            this.blockedOrigin = blockedOrigin;
        }
    }

    public static final class SwitchSuggestion {
        @NonNull
        public final String currentHost;
        @NonNull
        public final String targetBaseUrl;
        @NonNull
        public final String targetLoadUrl;
        @NonNull
        public final String targetHost;
        public final boolean targetIsOtherRegion;

        public SwitchSuggestion(
                @NonNull String currentHost,
                @NonNull String targetBaseUrl,
                @NonNull String targetLoadUrl,
                @NonNull String targetHost,
                boolean targetIsOtherRegion
        ) {
            this.currentHost = currentHost;
            this.targetBaseUrl = targetBaseUrl;
            this.targetLoadUrl = targetLoadUrl;
            this.targetHost = targetHost;
            this.targetIsOtherRegion = targetIsOtherRegion;
        }
    }

    private WebViewAccessHelper() {}

    /**
     * JS-скрипт для быстрой проверки текущего DOM WebView на страницу блокировки DDoS-Guard.
     * Возвращает строку вида "ddg_geoblock|<origin>" или "none".
     */
    @NonNull
    public static String buildDdosGuardInspectJs() {
        return "(function(){"
                + "try {"
                + "  var title = (document.title || '').trim().toLowerCase();"
                + "  var b = document.body;"
                + "  if (!b) return 'none';"
                + "  var hasDdgAttrs = b.hasAttribute('data-ddg-origin') || b.hasAttribute('data-ddg-l10n');"
                + "  var hasDdgIds = !!(document.getElementById('ddg-l10n-title')"
                + "    || document.getElementById('ddg-l10n-description')"
                + "    || document.getElementById('ddg-l10n-info-title')"
                + "    || document.getElementById('ddg-l10n-info-detail'));"
                + "  var originEl = document.querySelector('.ddg-origin');"
                + "  var originText = originEl ? (originEl.textContent || '').trim() : '';"
                + "  var hasGeoblockAsset = false;"
                + "  var assets = document.querySelectorAll('link[href], script[src]');"
                + "  for (var i = 0; i < assets.length; i++) {"
                + "    var ref = (assets[i].getAttribute('href') || assets[i].getAttribute('src') || '').toLowerCase();"
                + "    if (ref.indexOf('geoblocked.css') !== -1 || ref.indexOf('geoblocked.js') !== -1) {"
                + "      hasGeoblockAsset = true;"
                + "      break;"
                + "    }"
                + "  }"
                + "  var bodyText = (b.innerText || b.textContent || '').toLowerCase();"
                + "  var hasRuBlockText = bodyText.indexOf('владелец сайта запретил доступ из вашей сети') !== -1;"
                + "  var hasEnBlockText = bodyText.indexOf('website owner has restricted access') !== -1"
                + "    || bodyText.indexOf('owner has banned your access') !== -1"
                + "    || bodyText.indexOf('access from your network') !== -1;"
                + "  var hasDdgTitleAndReqInfo = title.indexOf('ddos-guard') !== -1"
                + "    && !!document.getElementById('request-info')"
                + "    && (bodyText.indexOf('недоступен') !== -1 || bodyText.indexOf('unavailable') !== -1"
                + "      || bodyText.indexOf('restricted') !== -1 || bodyText.indexOf('запретил доступ') !== -1);"
                + "  if (hasDdgIds || hasGeoblockAsset || hasRuBlockText || hasEnBlockText || hasDdgTitleAndReqInfo"
                + "      || (hasDdgAttrs && (title.indexOf('ddos-guard') !== -1 || !!originEl))) {"
                + "    return 'ddg_geoblock|' + originText;"
                + "  }"
                + "  return 'none';"
                + "} catch(e) { return 'none'; }"
                + "})();";
    }

    /**
     * JS-скрипт для проверки, действительно ли страница застряла на медленной загрузке
     * (или уже отрисовала полноценный контент сайта, а догружается лишь фоновый ресурс).
     * Возвращает "ddg_geoblock|<origin>", "content_ready" или "still_loading".
     */
    @NonNull
    public static String buildSlowLoadContentCheckJs() {
        return "(function(){"
                + "try {"
                + "  var ddg = " + buildDdosGuardInspectJs() + ";"
                + "  if (ddg && ddg.indexOf('ddg_geoblock|') === 0) return ddg;"
                + "  var b = document.body;"
                + "  if (!b) return 'still_loading';"
                + "  var textLen = (b.innerText || '').replace(/\\s+/g, '').length;"
                + "  var mediaCount = b.querySelectorAll('img, picture, canvas, video, [style*=\"background-image\"]').length;"
                + "  var linkCount = b.querySelectorAll('a[href]').length;"
                + "  var formCount = b.querySelectorAll('input, button, form').length;"
                + "  var hasRichContent = (textLen >= 160 && (mediaCount >= 2 || linkCount >= 6))"
                + "    || mediaCount >= 5 || (formCount >= 2 && textLen >= 60);"
                + "  return hasRichContent ? 'content_ready' : 'still_loading';"
                + "} catch(e) { return 'still_loading'; }"
                + "})();";
    }

    /**
     * Разбирает строковый ответ WebView.evaluateJavascript(...) от buildDdosGuardInspectJs().
     */
    @NonNull
    public static DdosGuardInspectResult parseDdosGuardInspectResult(@Nullable String rawJsResult) {
        String value = unquoteJsString(rawJsResult);
        if (value == null || !value.startsWith("ddg_geoblock|")) {
            return new DdosGuardInspectResult(false, null);
        }
        String origin = value.substring("ddg_geoblock|".length()).trim();
        return new DdosGuardInspectResult(true, origin.isEmpty() ? null : origin);
    }

    /**
     * Проверяет, считается ли страница по результату buildSlowLoadContentCheckJs() всё ещё зависшей.
     */
    public static boolean isSlowLoadStillStuck(@Nullable String rawJsResult) {
        String value = unquoteJsString(rawJsResult);
        if (value == null) {
            return true;
        }
        return !"content_ready".equals(value);
    }

    /**
     * Pure-Java проверка HTML-документа на признаки страницы блокировки DDoS-Guard
     * (удобно для модульных тестов и серверного/сырого HTML анализа).
     */
    public static boolean isDdosGuardGeoblockHtml(@Nullable String html) {
        if (html == null || html.isEmpty()) {
            return false;
        }
        String lower = html.toLowerCase(Locale.ROOT);
        boolean hasDdgTitle = lower.contains("<title>ddos-guard</title>")
                || (lower.contains("<title>") && lower.contains("ddos-guard"));
        boolean hasDdgAttrs = lower.contains("data-ddg-origin") || lower.contains("data-ddg-l10n");
        boolean hasDdgIds = lower.contains("id=\"ddg-l10n-title\"")
                || lower.contains("id='ddg-l10n-title'")
                || lower.contains("id=\"ddg-l10n-description\"")
                || lower.contains("id='ddg-l10n-description'")
                || lower.contains("id=\"ddg-l10n-info-title\"")
                || lower.contains("id=\"ddg-l10n-info-detail\"");
        boolean hasGeoblockAssets = lower.contains("geoblocked.css") || lower.contains("geoblocked.js");
        boolean hasBlockPhrase = lower.contains("владелец сайта запретил доступ из вашей сети")
                || lower.contains("website owner has restricted access")
                || lower.contains("owner has banned your access");
        boolean hasOriginSpan = lower.contains("class=\"ddg-origin\"") || lower.contains("class='ddg-origin'");
        boolean hasRequestInfoBlock = hasDdgTitle && lower.contains("id=\"request-info\"")
                && (lower.contains("недоступен") || lower.contains("unavailable") || lower.contains("restricted"));

        return hasDdgIds
                || hasGeoblockAssets
                || hasBlockPhrase
                || hasRequestInfoBlock
                || (hasDdgAttrs && (hasDdgTitle || hasOriginSpan));
    }

    /**
     * Проверяет, нужно ли отслеживать данную ссылку на медленную загрузку / DDoS-Guard.
     * Исключает служебные URL, сторонние видеоплееры и страницы OAuth.
     */
    public static boolean isMonitoredSiteUrl(@Nullable String url, @Nullable String configuredSiteUrl) {
        if (url == null) {
            return false;
        }
        String trimmed = url.trim();
        if (trimmed.isEmpty() || "about:blank".equalsIgnoreCase(trimmed)
                || trimmed.startsWith("javascript:") || trimmed.startsWith("data:")) {
            return false;
        }

        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.contains("kodik") || lower.contains("rutube") || lower.contains("youtube")
                || lower.contains("youtu.be") || lower.contains("alloha") || lower.contains("/player")
                || lower.contains("iframe")) {
            return false;
        }

        String host = extractHost(trimmed);
        if (host.isEmpty()) {
            return false;
        }

        if (host.contains("animelib") || host.contains("anilib") || host.contains("mangalib")
                || host.contains("ranobelib") || host.contains("hentailib") || host.contains("slashlib")) {
            return true;
        }

        String configuredHost = extractHost(configuredSiteUrl);
        return !configuredHost.isEmpty() && host.equalsIgnoreCase(configuredHost);
    }

    /**
     * Подбирает рекомендуемый альтернативный домен AnimeLib (или альтернативное зеркало текущего Lib-сайта).
     */
    @NonNull
    public static SwitchSuggestion resolveSwitchSuggestion(@Nullable String currentUrl, boolean isSavedOtherRegion) {
        String currentHost = extractHost(currentUrl);
        String siteKey = SiteUtils.getSiteKey(currentUrl);

        boolean currentlyOtherRegion;
        if (!currentHost.isEmpty()) {
            String lowerHost = currentHost.toLowerCase(Locale.ROOT);
            if (lowerHost.contains("v5.") || lowerHost.endsWith(".me")) {
                currentlyOtherRegion = false;
            } else if (lowerHost.endsWith(".org")) {
                currentlyOtherRegion = true;
            } else {
                currentlyOtherRegion = isSavedOtherRegion;
            }
        } else {
            currentlyOtherRegion = isSavedOtherRegion;
        }

        boolean targetOtherRegion = !currentlyOtherRegion;

        // Для RanobeLib нет .org зеркала — предлагаем сменить ссылку на AnimeLib.
        String effectiveSiteKey = "ranobelib".equalsIgnoreCase(siteKey) ? "animelib" : siteKey;
        String targetBaseUrl = SiteUtils.getUrlForSiteAndRegion(effectiveSiteKey, targetOtherRegion);
        String targetHost = extractHost(targetBaseUrl);

        // Если текущий хост совпадает с целевым (например, пользовательский домен), гарантируем другой домен AnimeLib.
        if (!currentHost.isEmpty() && currentHost.equalsIgnoreCase(targetHost)) {
            targetOtherRegion = !targetOtherRegion;
            targetBaseUrl = SiteUtils.getUrlForSiteAndRegion("animelib", targetOtherRegion);
            targetHost = extractHost(targetBaseUrl);
        }

        String targetLoadUrl = buildUrlWithSwappedHost(currentUrl, targetBaseUrl);
        String displayCurrentHost = currentHost.isEmpty()
                ? extractHost(SiteUtils.getUrlForSiteAndRegion("animelib", currentlyOtherRegion))
                : currentHost;

        return new SwitchSuggestion(
                displayCurrentHost,
                targetBaseUrl,
                targetLoadUrl,
                targetHost,
                targetOtherRegion
        );
    }

    @NonNull
    public static String buildUrlWithSwappedHost(@Nullable String originalUrl, @NonNull String targetBaseUrl) {
        if (originalUrl == null || originalUrl.trim().isEmpty()) {
            return targetBaseUrl;
        }
        try {
            String normalizedOriginal = ensureScheme(originalUrl.trim());
            URI origUri = URI.create(normalizedOriginal);
            String origHost = origUri.getHost();
            if (origHost == null || origHost.isEmpty()) {
                return targetBaseUrl;
            }
            // Сохраняем путь и query только для того же сайта (например, v5.animelib.org -> animelib.org)
            String origKey = SiteUtils.getSiteKey(normalizedOriginal);
            String targetKey = SiteUtils.getSiteKey(targetBaseUrl);
            if (!origKey.equalsIgnoreCase(targetKey)) {
                return targetBaseUrl;
            }

            StringBuilder sb = new StringBuilder(targetBaseUrl);
            while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '/') {
                sb.deleteCharAt(sb.length() - 1);
            }
            String rawPath = origUri.getRawPath();
            if (rawPath != null && !rawPath.isEmpty()) {
                if (!rawPath.startsWith("/")) {
                    sb.append('/');
                }
                sb.append(rawPath);
            }
            String rawQuery = origUri.getRawQuery();
            if (rawQuery != null && !rawQuery.isEmpty()) {
                sb.append('?').append(rawQuery);
            }
            String rawFragment = origUri.getRawFragment();
            if (rawFragment != null && !rawFragment.isEmpty()) {
                sb.append('#').append(rawFragment);
            }
            return sb.toString();
        } catch (Exception ignored) {
            return targetBaseUrl;
        }
    }

    @NonNull
    public static String extractHost(@Nullable String url) {
        if (url == null || url.trim().isEmpty()) {
            return "";
        }
        try {
            URI uri = URI.create(ensureScheme(url.trim()));
            String host = uri.getHost();
            if (host != null && !host.isEmpty()) {
                return host.toLowerCase(Locale.ROOT);
            }
        } catch (Exception ignored) {}
        return SiteUtils.getDomainHost(url).toLowerCase(Locale.ROOT);
    }

    @NonNull
    private static String ensureScheme(@NonNull String url) {
        if (url.startsWith("http://") || url.startsWith("https://")) {
            return url;
        }
        return "https://" + url;
    }

    @Nullable
    public static String unquoteJsString(@Nullable String rawJsResult) {
        if (rawJsResult == null) {
            return null;
        }
        String trimmed = rawJsResult.trim();
        if (trimmed.isEmpty() || "null".equals(trimmed) || "undefined".equals(trimmed)) {
            return null;
        }
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
            trimmed = trimmed.replace("\\\"", "\"")
                    .replace("\\\\", "\\")
                    .replace("\\n", "\n")
                    .replace("\\u003C", "<")
                    .replace("\\u003E", ">");
        }
        return trimmed;
    }
}
