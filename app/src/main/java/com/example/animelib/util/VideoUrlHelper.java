package com.example.animelib.util;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Helper class for extracting video URLs from anime pages and building AnimeLib CDN URLs.
 */
public class VideoUrlHelper {
    private static final String TAG = "VideoUrlHelper";

    public static final String DOMAIN_MAIN = "main";
    public static final String DOMAIN_SECONDARY_1 = "secondary_1";
    public static final String DOMAIN_SECONDARY_2 = "secondary_2";

    public static final String URL_MAIN = "https://video1.cdnlibs.org/.%D0%B0s";
    public static final String URL_SECONDARY_1 = "https://video2.cdnlibs.org";
    public static final String URL_SECONDARY_2 = "https://video1.imglib.info";

    private static final String OBFUSCATED_PATH_PREFIX_ENCODED = "/.%D0%B0s";
    private static final String OBFUSCATED_PATH_PREFIX_UNICODE = "/.\u0430s";

    /**
     * Динамическое описание видеосервера из GET /api/constants?fields[]=videoServers.
     */
    public static final class VideoServerInfo {
        public final String id;
        public final String label;
        public final String url;
        public final boolean trailingSlash;

        public VideoServerInfo(@NonNull String id, @Nullable String label, @NonNull String url) {
            this.id = id.trim();
            this.label = (label != null && !label.trim().isEmpty()) ? label.trim() : this.id;
            String trimmedUrl = url.trim();
            this.trailingSlash = trimmedUrl.endsWith("/");
            while (trimmedUrl.endsWith("/")) {
                trimmedUrl = trimmedUrl.substring(0, trimmedUrl.length() - 1);
            }
            this.url = trimmedUrl;
        }
    }

    private static final Object DYNAMIC_SERVERS_LOCK = new Object();
    private static volatile Map<String, VideoServerInfo> dynamicServers = Collections.emptyMap();

    /**
     * Обновляет кэш видеосерверов, полученных из /api/constants?fields[]=videoServers.
     */
    public static void updateDynamicVideoServers(@Nullable List<VideoServerInfo> servers) {
        if (servers == null || servers.isEmpty()) {
            return;
        }
        Map<String, VideoServerInfo> next = new LinkedHashMap<>();
        for (VideoServerInfo server : servers) {
            if (server == null || server.id.isEmpty() || server.url.isEmpty()) {
                continue;
            }
            if (!server.url.startsWith("http://") && !server.url.startsWith("https://")) {
                continue;
            }
            next.put(server.id.toLowerCase(Locale.ROOT), server);
        }
        if (!next.isEmpty()) {
            synchronized (DYNAMIC_SERVERS_LOCK) {
                dynamicServers = Collections.unmodifiableMap(next);
            }
        }
    }

    public static void clearDynamicVideoServersForTests() {
        synchronized (DYNAMIC_SERVERS_LOCK) {
            dynamicServers = Collections.emptyMap();
        }
    }

    @NonNull
    public static List<VideoServerInfo> getKnownVideoServers() {
        Map<String, VideoServerInfo> dyn = dynamicServers;
        Map<String, VideoServerInfo> merged = new LinkedHashMap<>();
        merged.put(DOMAIN_MAIN, dyn.containsKey(DOMAIN_MAIN)
                ? dyn.get(DOMAIN_MAIN)
                : new VideoServerInfo(DOMAIN_MAIN, "Основной", URL_MAIN + "/"));
        merged.put(DOMAIN_SECONDARY_1, dyn.containsKey(DOMAIN_SECONDARY_1)
                ? dyn.get(DOMAIN_SECONDARY_1)
                : new VideoServerInfo(DOMAIN_SECONDARY_1, "Резервный 1", URL_SECONDARY_1));
        merged.put(DOMAIN_SECONDARY_2, dyn.containsKey(DOMAIN_SECONDARY_2)
                ? dyn.get(DOMAIN_SECONDARY_2)
                : new VideoServerInfo(DOMAIN_SECONDARY_2, "Резервный 2", URL_SECONDARY_2));
        for (Map.Entry<String, VideoServerInfo> entry : dyn.entrySet()) {
            if (!merged.containsKey(entry.getKey())) {
                merged.put(entry.getKey(), entry.getValue());
            }
        }
        return new ArrayList<>(merged.values());
    }

    @NonNull
    public static List<String> getOrderedDomainKeys() {
        List<VideoServerInfo> servers = getKnownVideoServers();
        List<String> keys = new ArrayList<>(servers.size());
        for (VideoServerInfo s : servers) {
            keys.add(s.id.toLowerCase(Locale.ROOT));
        }
        return keys;
    }

    @Nullable
    public static String findDynamicDomainKey(@Nullable String domainOrUrl) {
        if (domainOrUrl == null) return null;
        String lower = domainOrUrl.trim().toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) return null;
        Map<String, VideoServerInfo> dyn = dynamicServers;
        if (dyn.isEmpty()) return null;
        if (dyn.containsKey(lower)) {
            return lower;
        }
        for (Map.Entry<String, VideoServerInfo> entry : dyn.entrySet()) {
            VideoServerInfo info = entry.getValue();
            if (info == null || info.url.isEmpty()) continue;
            String infoUrlLower = info.url.toLowerCase(Locale.ROOT);
            if (lower.startsWith(infoUrlLower)) {
                return entry.getKey();
            }
            String host = extractHostLower(info.url);
            if (host != null && !host.isEmpty() && lower.contains(host)) {
                return entry.getKey();
            }
        }
        return null;
    }

    public static boolean isKnownDynamicCdnUrl(@Nullable String url) {
        return findDynamicDomainKey(url) != null;
    }

    @Nullable
    private static String extractHostLower(@Nullable String url) {
        if (url == null || url.isEmpty()) return null;
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            return host != null ? host.toLowerCase(Locale.ROOT) : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    @Nullable
    private static VideoServerInfo getDynamicServer(@Nullable String domain) {
        if (domain == null) return null;
        String key = domain.trim().toLowerCase(Locale.ROOT);
        if (key.isEmpty()) return null;
        return dynamicServers.get(key);
    }

    public static String getBaseUrlForDomain(String domain) {
        if (domain == null || domain.trim().isEmpty()) {
            VideoServerInfo dynMain = getDynamicServer(DOMAIN_MAIN);
            return dynMain != null ? dynMain.url : URL_MAIN;
        }
        String trimmed = domain.trim();
        VideoServerInfo dyn = getDynamicServer(trimmed);
        if (dyn != null && !dyn.url.isEmpty()) {
            return dyn.url;
        }
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            String clean = trimmed;
            while (clean.endsWith("/")) {
                clean = clean.substring(0, clean.length() - 1);
            }
            return clean;
        }
        switch (trimmed.toLowerCase(Locale.ROOT)) {
            case DOMAIN_SECONDARY_1:
                return URL_SECONDARY_1;
            case DOMAIN_SECONDARY_2:
                return URL_SECONDARY_2;
            case DOMAIN_MAIN:
            default:
                VideoServerInfo dynMain = getDynamicServer(DOMAIN_MAIN);
                return dynMain != null ? dynMain.url : URL_MAIN;
        }
    }

    public static String getDomainDisplayName(String domain) {
        if (domain == null) return "Основной";
        VideoServerInfo dyn = getDynamicServer(domain);
        if (dyn != null && dyn.label != null && !dyn.label.isEmpty() && !dyn.label.equalsIgnoreCase(dyn.id)) {
            return dyn.label;
        }
        switch (domain.trim().toLowerCase(Locale.ROOT)) {
            case DOMAIN_SECONDARY_1:
                return "Резервный 1";
            case DOMAIN_SECONDARY_2:
                return "Резервный 2";
            case DOMAIN_MAIN:
                return "Основной";
            default:
                return dyn != null ? dyn.label : "Основной";
        }
    }

    public static String getDomainFullDescription(String domain) {
        String baseUrl = getBaseUrlForDomain(domain);
        String hostAndPath = baseUrl.replaceFirst("^https?://", "");
        return getDomainDisplayName(domain) + " (" + hostAndPath + ")";
    }

    /**
     * Достраивает относительную ссылку на видео доменом CDN
     */
    public static String toAbsoluteVideoUrl(String href) {
        return toAbsoluteVideoUrl(href, DOMAIN_MAIN);
    }

    /**
     * Достраивает относительную или меняет домен абсолютной ссылки в зависимости от сервера
     */
    public static String toAbsoluteVideoUrl(String href, String domain) {
        if (href == null) {
            return null;
        }
        String trimmed = href.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String baseUrl = getBaseUrlForDomain(domain);
        VideoServerInfo dyn = getDynamicServer(domain != null ? domain : DOMAIN_MAIN);
        boolean preserveDoubleSlash = shouldUseDoubleSlash(baseUrl, dyn);

        if (isProtocolRelativeUrl(trimmed)) {
            trimmed = "https:" + trimmed;
        }

        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            String relativePath = extractRelativePathFromCdnUrl(trimmed);
            if (relativePath != null) {
                return appendPathToCdnBase(baseUrl, relativePath, preserveDoubleSlash);
            }
            return trimmed;
        }

        return appendPathToCdnBase(baseUrl, trimmed, preserveDoubleSlash);
    }

    /**
     * Отличает protocol-relative URL (//video2.cdnlibs.org/path.mp4) от относительного пути
     * с двойным слэшем в начале (//uploads/converted_videos/... или //anime/...).
     */
    static boolean isProtocolRelativeUrl(@Nullable String value) {
        if (value == null || !value.startsWith("//") || value.length() <= 2) {
            return false;
        }
        String rest = value.substring(2);
        int end = rest.length();
        int slash = rest.indexOf('/');
        if (slash >= 0 && slash < end) end = slash;
        int query = rest.indexOf('?');
        if (query >= 0 && query < end) end = query;
        int hash = rest.indexOf('#');
        if (hash >= 0 && hash < end) end = hash;
        String authority = rest.substring(0, end).trim();
        if (authority.isEmpty()) {
            return false;
        }
        String host = authority;
        int atIdx = host.lastIndexOf('@');
        if (atIdx >= 0) host = host.substring(atIdx + 1);
        int colonIdx = host.indexOf(':');
        if (colonIdx >= 0) host = host.substring(0, colonIdx);
        return host.contains(".") || "localhost".equalsIgnoreCase(host);
    }

    private static boolean shouldUseDoubleSlash(@NonNull String baseUrl, @Nullable VideoServerInfo dyn) {
        if (dyn != null) {
            return dyn.trailingSlash
                    || baseUrl.contains(OBFUSCATED_PATH_PREFIX_ENCODED)
                    || baseUrl.contains(OBFUSCATED_PATH_PREFIX_UNICODE);
        }
        return URL_MAIN.equals(baseUrl)
                || baseUrl.contains(OBFUSCATED_PATH_PREFIX_ENCODED)
                || baseUrl.contains(OBFUSCATED_PATH_PREFIX_UNICODE);
    }

    private static String appendPathToCdnBase(String baseUrl, String rawPath, boolean doubleSlash) {
        String path = rawPath != null ? rawPath : "";
        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        if (doubleSlash) {
            return baseUrl + "//" + path;
        }
        return baseUrl + "/" + path;
    }

    /**
     * Формирует упорядоченный дедуплицированный список кандидат-URL для AnimeLib CDN
     * (основной формат выбранного сервера -> альтернативные варианты пути на том же сервере ->
     * резервные CDN-серверы и их варианты пути).
     *
     * Нужен для автоматического восстановления при HTTP 404/403 на отдельных эпизодах и озвучках,
     * когда файл лежит на сервере с/без префикса /.аs или с одинарным/двойным слэшем, либо на другом зеркале.
     */
    @NonNull
    public static List<String> buildAnimelibCandidateUrls(@Nullable String rawHref, @Nullable String preferredDomain) {
        List<String> result = new ArrayList<>();
        if (rawHref == null) return result;
        String trimmed = rawHref.trim();
        if (trimmed.isEmpty()) return result;

        // Внешний не-CDN абсолютный URL — возвращаем как есть без переписывания домена
        String normalizedHref = isProtocolRelativeUrl(trimmed) ? ("https:" + trimmed) : trimmed;
        if (normalizedHref.startsWith("http://") || normalizedHref.startsWith("https://")) {
            String rel = extractRelativePathFromCdnUrl(normalizedHref);
            if (rel == null) {
                result.add(normalizedHref);
                return result;
            }
        }

        Set<String> orderedDomains = new LinkedHashSet<>();
        String prefKey = AnimelibCdnManager.normalizeDomainKey(preferredDomain);
        if (prefKey != null) {
            orderedDomains.add(prefKey);
        } else if (preferredDomain != null && !preferredDomain.trim().isEmpty()) {
            orderedDomains.add(preferredDomain.trim());
        }
        for (String domain : getOrderedDomainKeys()) {
            orderedDomains.add(domain);
        }

        Set<String> uniqueUrls = new LinkedHashSet<>();

        // 1. Сначала основной URL выбранного домена
        String firstDomain = orderedDomains.iterator().hasNext() ? orderedDomains.iterator().next() : DOMAIN_MAIN;
        String primaryUrl = toAbsoluteVideoUrl(trimmed, firstDomain);
        if (primaryUrl != null) {
            uniqueUrls.add(primaryUrl);
        }

        // 2. Альтернативные варианты пути на выбранном домене (одинарный/двойной слэш, с/без /.%D0%B0s)
        addPathVariantsForDomain(uniqueUrls, trimmed, firstDomain);

        // 3. Основные URL всех остальных доменов (предпочитая здоровые серверы вне cooldown)
        List<String> healthyFallbacks = new ArrayList<>();
        List<String> cooldownFallbacks = new ArrayList<>();
        for (String domain : orderedDomains) {
            if (domain.equals(firstDomain)) continue;
            if (AnimelibCdnManager.isDomainInCooldown(domain)) {
                cooldownFallbacks.add(domain);
            } else {
                healthyFallbacks.add(domain);
            }
        }

        List<String> fallbackDomains = new ArrayList<>(healthyFallbacks.size() + cooldownFallbacks.size());
        fallbackDomains.addAll(healthyFallbacks);
        fallbackDomains.addAll(cooldownFallbacks);

        for (String domain : fallbackDomains) {
            String fallbackPrimary = toAbsoluteVideoUrl(trimmed, domain);
            if (fallbackPrimary != null) {
                uniqueUrls.add(fallbackPrimary);
            }
            addPathVariantsForDomain(uniqueUrls, trimmed, domain);
        }

        result.addAll(uniqueUrls);
        return result;
    }

    private static void addPathVariantsForDomain(
            @NonNull Set<String> target,
            @NonNull String rawHref,
            @NonNull String domain) {
        String relativePath = extractNormalizedRelativePath(rawHref);
        if (relativePath == null || relativePath.isEmpty()) {
            return;
        }
        String baseUrl = getBaseUrlForDomain(domain);
        String origin = extractOrigin(baseUrl);
        if (origin == null || origin.isEmpty()) {
            return;
        }

        boolean baseHasPrefix = baseUrl.length() > origin.length();
        if (baseHasPrefix) {
            // 1) baseUrl + "//" + rel (например https://video1.cdnlibs.org/.%D0%B0s//uploads/...)
            target.add(baseUrl + "//" + relativePath);
            // 2) baseUrl + "/" + rel (одинарный слэш: https://video1.cdnlibs.org/.%D0%B0s/uploads/...)
            target.add(baseUrl + "/" + relativePath);
            // 3) origin + "/" + rel (без префикса: https://video1.cdnlibs.org/uploads/...)
            target.add(origin + "/" + relativePath);
        } else {
            // 1) origin + "/" + rel (например https://video2.cdnlibs.org/uploads/...)
            target.add(origin + "/" + relativePath);
            // 2) origin + "/.%D0%B0s//" + rel (если резервный сервер тоже использует префикс /.аs)
            target.add(origin + OBFUSCATED_PATH_PREFIX_ENCODED + "//" + relativePath);
            // 3) origin + "/.%D0%B0s/" + rel
            target.add(origin + OBFUSCATED_PATH_PREFIX_ENCODED + "/" + relativePath);
        }
    }

    @Nullable
    private static String extractNormalizedRelativePath(@NonNull String rawHref) {
        String trimmed = rawHref.trim();
        if (isProtocolRelativeUrl(trimmed)) {
            trimmed = "https:" + trimmed;
        }
        String path;
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            path = extractRelativePathFromCdnUrl(trimmed);
            if (path == null) return null;
        } else {
            path = trimmed;
        }
        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        return path;
    }

    @Nullable
    private static String extractOrigin(@Nullable String url) {
        if (url == null || url.isEmpty()) return null;
        try {
            URI uri = URI.create(url);
            if (uri.getScheme() == null || uri.getHost() == null) return null;
            int port = uri.getPort();
            return uri.getScheme() + "://" + uri.getHost() + (port > 0 ? (":" + port) : "");
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * Извлекает относительный путь из известного URL видеосервера AnimeLib
     */
    public static String extractRelativePathFromCdnUrl(String fullUrl) {
        if (fullUrl == null) return null;

        List<String> prefixes = new ArrayList<>();
        // Динамические серверы (с полным путём и origin) имеют наивысший приоритет
        for (VideoServerInfo info : dynamicServers.values()) {
            if (info == null || info.url.isEmpty()) continue;
            prefixes.add(info.url);
            String origin = extractOrigin(info.url);
            if (origin != null && !origin.equals(info.url)) {
                prefixes.add(origin);
            }
        }

        Collections.addAll(prefixes,
                "https://video1.cdnlibs.org/.%D0%B0s",
                "https://video1.cdnlibs.org/.\u0430s",
                "http://video1.cdnlibs.org/.%D0%B0s",
                "http://video1.cdnlibs.org/.\u0430s",
                "https://video2.cdnlibs.org/.%D0%B0s",
                "https://video2.cdnlibs.org/.\u0430s",
                "http://video2.cdnlibs.org/.%D0%B0s",
                "http://video2.cdnlibs.org/.\u0430s",
                "https://video1.imglib.info/.%D0%B0s",
                "https://video1.imglib.info/.\u0430s",
                "http://video1.imglib.info/.%D0%B0s",
                "http://video1.imglib.info/.\u0430s",
                "https://video1.cdnlibs.org",
                "http://video1.cdnlibs.org",
                "https://video2.cdnlibs.org",
                "http://video2.cdnlibs.org",
                "https://video1.imglib.info",
                "http://video1.imglib.info"
        );

        // Проверяем более длинные префиксы раньше более коротких (origin)
        prefixes.sort((a, b) -> Integer.compare(b.length(), a.length()));

        for (String prefix : prefixes) {
            if (fullUrl.startsWith(prefix)) {
                String path = fullUrl.substring(prefix.length());
                if (path.startsWith(OBFUSCATED_PATH_PREFIX_ENCODED)) {
                    path = path.substring(OBFUSCATED_PATH_PREFIX_ENCODED.length());
                } else if (path.startsWith(OBFUSCATED_PATH_PREFIX_UNICODE)) {
                    path = path.substring(OBFUSCATED_PATH_PREFIX_UNICODE.length());
                } else if (path.startsWith("/.%D0%B0")) {
                    path = path.substring("/.%D0%B0".length());
                }
                while (path.startsWith("//")) {
                    path = path.substring(1);
                }
                return path;
            }
        }
        return null;
    }

    /**
     * Extract anime identifier from href (including slug)
     * @param href The href attribute from the anime button
     * @return Anime identifier like "24653--sakamoto-days-part-2-anime" or null
     */
    public static String extractAnimeIdentifier(String href) {
        if (href == null || href.isEmpty()) {
            return null;
        }

        Pattern pattern = Pattern.compile("(?:/ru)?/anime/([^/?#]+)");
        Matcher matcher = pattern.matcher(href);

        if (matcher.find()) {
            String animeIdentifier = matcher.group(1);
            safeLogDebug("Found anime identifier: " + animeIdentifier);
            return animeIdentifier;
        }

        if (href.contains("--")) {
            String[] parts = href.split("/");
            for (String part : parts) {
                if (part.contains("--")) {
                    if (part.contains("?")) part = part.substring(0, part.indexOf("?"));
                    if (part.contains("#")) part = part.substring(0, part.indexOf("#"));
                    return part;
                }
            }
        }

        safeLogWarn("Could not extract anime identifier from href: " + href);
        return null;
    }

    /**
     * Extract numeric anime ID from full identifier
     * @param animeIdentifier Full identifier like "24653--sakamoto-days-part-2-anime"
     * @return Numeric ID like "24653" or null
     */
    public static String extractAnimeId(String animeIdentifier) {
        if (animeIdentifier == null || animeIdentifier.isEmpty()) {
            return null;
        }

        Pattern pattern = Pattern.compile("^(\\d+)");
        Matcher matcher = pattern.matcher(animeIdentifier);

        if (matcher.find()) {
            String animeId = matcher.group(1);
            safeLogDebug("Extracted numeric anime ID: " + animeId);
            return animeId;
        }

        return animeIdentifier.trim();
    }

    private static String getBaseDomainFromContext(String currentUrl) {
        if (currentUrl != null && (currentUrl.startsWith("http://") || currentUrl.startsWith("https://"))) {
            try {
                java.net.URI uri = new java.net.URI(currentUrl);
                return uri.getScheme() + "://" + uri.getHost();
            } catch (Exception ignored) {}
        }
        return "https://v5.animelib.org";
    }

    /**
     * Resolves an anime URL from a clicked link/href and current page context.
     * Guarantees that the resulting URL contains the anime slug/ID if available in currentUrl.
     */
    public static String resolveAnimeUrl(String href, String currentUrl) {
        if (href == null || href.isEmpty()) {
            return currentUrl != null ? currentUrl : "";
        }

        String cleanHref = href.trim();
        String fallbackDomain = getBaseDomainFromContext(currentUrl);

        // 1. If href itself contains an anime identifier (e.g. contains "--" or "/anime/")
        String hrefIdentifier = extractAnimeIdentifier(cleanHref);
        if (hrefIdentifier != null) {
            if (cleanHref.startsWith("http://") || cleanHref.startsWith("https://")) {
                return cleanHref;
            } else if (cleanHref.startsWith("/")) {
                return fallbackDomain + cleanHref;
            } else {
                return fallbackDomain + "/" + cleanHref;
            }
        }

        // 2. If href does NOT contain anime identifier, try to get base anime URL from currentUrl
        String currentIdentifier = currentUrl != null ? extractAnimeIdentifier(currentUrl) : null;
        if (currentIdentifier != null && currentUrl != null) {
            String cleanCurrent = currentUrl.trim();
            if (cleanCurrent.contains("?")) {
                cleanCurrent = cleanCurrent.substring(0, cleanCurrent.indexOf("?"));
            }
            if (cleanCurrent.contains("#")) {
                cleanCurrent = cleanCurrent.substring(0, cleanCurrent.indexOf("#"));
            }
            if (cleanCurrent.endsWith("/watch")) {
                cleanCurrent = cleanCurrent.substring(0, cleanCurrent.length() - "/watch".length());
            } else if (cleanCurrent.endsWith("/watch/")) {
                cleanCurrent = cleanCurrent.substring(0, cleanCurrent.length() - "/watch/".length());
            }
            if (cleanCurrent.endsWith("/")) {
                cleanCurrent = cleanCurrent.substring(0, cleanCurrent.length() - 1);
            }

            String baseAnimeUrl;
            if (cleanCurrent.startsWith("http://") || cleanCurrent.startsWith("https://")) {
                baseAnimeUrl = cleanCurrent;
            } else if (cleanCurrent.startsWith("/")) {
                baseAnimeUrl = fallbackDomain + cleanCurrent;
            } else {
                baseAnimeUrl = fallbackDomain + "/" + cleanCurrent;
            }

            String targetWatchUrl = baseAnimeUrl.endsWith("/watch") ? baseAnimeUrl : baseAnimeUrl + "/watch";
            if (cleanHref.contains("?")) {
                String query = cleanHref.substring(cleanHref.indexOf("?"));
                return targetWatchUrl + query;
            }
            return targetWatchUrl;
        }

        // Fallback: make href absolute
        if (cleanHref.startsWith("http://") || cleanHref.startsWith("https://")) {
            return cleanHref;
        } else if (cleanHref.startsWith("/")) {
            return fallbackDomain + cleanHref;
        } else {
            return fallbackDomain + "/" + cleanHref;
        }
    }

    /**
     * Extract video URL from anime watch page href
     * @param href The href attribute from the anime button
     * @param currentUrl Current page URL for context
     * @return Video URL or null if not found
     */
    public static String extractVideoUrl(String href, String currentUrl) {
        String animeIdentifier = extractAnimeIdentifier(href);
        if (animeIdentifier != null) {
            String animeId = extractAnimeId(animeIdentifier);
            safeLogDebug("Anime identifier: " + animeIdentifier + ", Numeric ID: " + animeId);
            // Return null for now - actual video URL will be fetched via API
            return null;
        }
        return null;
    }

    /**
     * Get video headers for the request
     * @param referer The referer URL
     * @return Map of headers
     */
    public static java.util.Map<String, String> getVideoHeaders(String referer) {
        java.util.Map<String, String> headers = new java.util.HashMap<>();
        if (referer != null) {
            headers.put("Referer", referer);
        }
        headers.put("User-Agent", getRandomUserAgent());
        return headers;
    }

    /**
     * Get a random user agent for video requests
     * @return Random user agent string
     */
    public static String getRandomUserAgent() {
        String[] userAgents = {
            "Mozilla/5.0 (Linux; Android 10; SM-G975F) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.114 Mobile Safari/537.36",
            "Mozilla/5.0 (Linux; Android 11; Pixel 5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/92.0.4515.159 Mobile Safari/537.36",
            "Mozilla/5.0 (Linux; Android 12; SM-A525F) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/93.0.4577.62 Mobile Safari/537.36",
            "Mozilla/5.0 (Linux; Android 13; SM-N986B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/94.0.4606.71 Mobile Safari/537.36"
        };
        return userAgents[(int) (Math.random() * userAgents.length)];
    }

    /**
     * Validate if URL is a supported video format
     * @param url Video URL
     * @return true if supported
     */
    public static boolean isSupportedVideoFormat(String url) {
        if (url == null) return false;

        String lowerUrl = url.toLowerCase();
        return lowerUrl.endsWith(".mp4") ||
               lowerUrl.endsWith(".webm") ||
               lowerUrl.endsWith(".m3u8") ||
               lowerUrl.endsWith(".mpd") ||
               lowerUrl.contains(".m3u8") ||
               lowerUrl.contains(".mpd");
    }

    private static void safeLogDebug(String msg) {
        try {
            Log.d(TAG, msg);
        } catch (RuntimeException ignored) {}
    }

    private static void safeLogWarn(String msg) {
        try {
            Log.w(TAG, msg);
        } catch (RuntimeException ignored) {}
    }
}
