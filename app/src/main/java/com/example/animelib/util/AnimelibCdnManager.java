package com.example.animelib.util;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.animelib.api.FastDns;

import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Управляет выбором, кэшированием работоспособности, автоматическим переключением
 * и DNS-прогревом CDN-серверов плеера AnimeLib (video1.cdnlibs.org / video2.cdnlibs.org / video1.imglib.info).
 *
 * Аналогично KodikLinksExtractor запоминает последний быстрый рабочий сервер на время сессии
 * и отправляет сбойные/тормозящие серверы на cooldown (3 минуты), чтобы каждая новая серия
 * не тратила секунды на мёртвый узел.
 */
public final class AnimelibCdnManager {

    private static final String TAG = "AnimelibCdnManager";
    static final long DOMAIN_FAILURE_COOLDOWN_MS = 3 * 60 * 1000L;

    static final List<String> ORDERED_DOMAINS = Collections.unmodifiableList(Arrays.asList(
            VideoUrlHelper.DOMAIN_MAIN,
            VideoUrlHelper.DOMAIN_SECONDARY_1,
            VideoUrlHelper.DOMAIN_SECONDARY_2
    ));

    @FunctionalInterface
    interface Clock {
        long nowMs();
    }

    private static volatile Clock clock = System::currentTimeMillis;
    private static volatile String lastWorkingDomain = null;
    private static volatile Boolean preferDirectOverVpn = null;
    private static final Map<String, Long> FAILED_DOMAINS = new ConcurrentHashMap<>();

    private static final ExecutorService DNS_WARMUP_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "animelib-cdn-dns");
        t.setDaemon(true);
        return t;
    });

    private AnimelibCdnManager() {
    }

    static void setClockForTests(@Nullable Clock customClock) {
        clock = customClock != null ? customClock : System::currentTimeMillis;
    }

    public static void resetState() {
        lastWorkingDomain = null;
        preferDirectOverVpn = null;
        FAILED_DOMAINS.clear();
    }

    public static boolean isAnimelibCdnUrl(@Nullable String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.contains("cdnlibs.org")
                || lower.contains("imglib.info")
                || VideoUrlHelper.isKnownDynamicCdnUrl(url);
    }

    /**
     * Приводит строковый ключ домена или URL к каноническому идентификатору из VideoUrlHelper.
     * Возвращает null, если значение пустое или не распознано.
     */
    @Nullable
    public static String normalizeDomainKey(@Nullable String domainOrUrl) {
        if (domainOrUrl == null) return null;
        String trimmed = domainOrUrl.trim();
        if (trimmed.isEmpty()) return null;

        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (VideoUrlHelper.DOMAIN_MAIN.equals(lower) || lower.contains("video1.cdnlibs.org")) {
            return VideoUrlHelper.DOMAIN_MAIN;
        }
        if (VideoUrlHelper.DOMAIN_SECONDARY_1.equals(lower) || lower.contains("video2.cdnlibs.org")) {
            return VideoUrlHelper.DOMAIN_SECONDARY_1;
        }
        if (VideoUrlHelper.DOMAIN_SECONDARY_2.equals(lower) || lower.contains("video1.imglib.info")) {
            return VideoUrlHelper.DOMAIN_SECONDARY_2;
        }
        String dynamicKey = VideoUrlHelper.findDynamicDomainKey(trimmed);
        if (dynamicKey != null) {
            return dynamicKey;
        }
        return null;
    }

    @Nullable
    public static String extractDomainKeyFromUrl(@Nullable String url) {
        if (!isAnimelibCdnUrl(url)) return null;
        return normalizeDomainKey(url);
    }

    public static boolean isDomainInCooldown(@Nullable String domainKey) {
        String normalized = normalizeDomainKey(domainKey);
        if (normalized == null) return false;
        Long failedAt = FAILED_DOMAINS.get(normalized);
        if (failedAt == null) return false;
        long elapsed = clock.nowMs() - failedAt;
        if (elapsed >= DOMAIN_FAILURE_COOLDOWN_MS || elapsed < 0L) {
            FAILED_DOMAINS.remove(normalized, failedAt);
            return false;
        }
        return true;
    }

    public static void markDomainFailed(@Nullable String domainOrUrl) {
        String normalized = normalizeDomainKey(domainOrUrl);
        if (normalized == null) return;
        FAILED_DOMAINS.put(normalized, clock.nowMs());
        if (normalized.equals(lastWorkingDomain)) {
            lastWorkingDomain = null;
        }
    }

    public static void markDomainSuccess(@Nullable String domainOrUrl) {
        String normalized = normalizeDomainKey(domainOrUrl);
        if (normalized == null) return;
        FAILED_DOMAINS.remove(normalized);
        lastWorkingDomain = normalized;
    }

    public static void clearDomainFailure(@Nullable String domainOrUrl) {
        String normalized = normalizeDomainKey(domainOrUrl);
        if (normalized == null) return;
        FAILED_DOMAINS.remove(normalized);
    }

    /**
     * Сбрасывает lastWorkingDomain, если он указывает на указанный домен,
     * не отправляя сам домен в глобальный cooldown (полезно при точечном HTTP 404).
     */
    public static void clearLastWorkingDomainIfMatches(@Nullable String domainOrUrl) {
        String normalized = normalizeDomainKey(domainOrUrl);
        if (normalized == null) return;
        if (normalized.equals(lastWorkingDomain)) {
            lastWorkingDomain = null;
        }
    }

    @Nullable
    public static String getLastWorkingDomain() {
        String working = lastWorkingDomain;
        if (working != null && isDomainInCooldown(working)) {
            return null;
        }
        return working;
    }

    /**
     * Выбирает оптимальный CDN-сервер AnimeLib для нового запуска (аналогично Desktop orderVideoServers):
     * 1. Ручной выбор пользователя из настроек (если задан и не в cooldown).
     * 2. Сервер, рекомендованный API (player.video_domain, если задан и не в cooldown).
     * 3. Последний подтверждённый рабочий сервер в текущей сессии (fallback если API-домен отсутствует или в cooldown).
     * 4. Первый здоровый сервер из актуального списка серверов (main -> secondary_1 -> secondary_2 -> ...).
     * 5. Fallback на ручной/API/main, если все серверы временно в cooldown.
     */
    @NonNull
    public static String resolvePreferredDomain(
            @Nullable String apiSuggestedDomain,
            @Nullable String userManualDomain
    ) {
        String manual = normalizeDomainKey(userManualDomain);
        if (manual != null && !isDomainInCooldown(manual)) {
            return manual;
        }

        String apiDomain = normalizeDomainKey(apiSuggestedDomain);
        if (apiDomain != null && !isDomainInCooldown(apiDomain)) {
            return apiDomain;
        }

        String working = getLastWorkingDomain();
        if (working != null) {
            return working;
        }

        List<String> knownDomains = VideoUrlHelper.getOrderedDomainKeys();
        for (String candidate : knownDomains) {
            if (!isDomainInCooldown(candidate)) {
                return candidate;
            }
        }

        if (manual != null) return manual;
        if (apiDomain != null) return apiDomain;
        return VideoUrlHelper.DOMAIN_MAIN;
    }

    /**
     * Подбирает следующий резервный CDN-сервер при ошибке или таймауте буферизации.
     * В отличие от линейного перебора, корректно обходит весь цикл доменов,
     * даже если запуск начинался с secondary_1 или secondary_2, и отдаёт приоритет здоровым узлам.
     */
    @Nullable
    public static String findNextFallbackDomain(
            @Nullable String currentVideoUrl,
            @Nullable String currentVideoDomain,
            @Nullable Set<String> triedDomains
    ) {
        if (!isAnimelibCdnUrl(currentVideoUrl)) {
            return null;
        }
        String current = normalizeDomainKey(currentVideoDomain);
        if (current == null) {
            current = extractDomainKeyFromUrl(currentVideoUrl);
        }

        List<String> domains = VideoUrlHelper.getOrderedDomainKeys();
        int startIdx = current != null ? domains.indexOf(current) : -1;
        int total = domains.size();

        // Проход 1: выбираем непробованный сервер НЕ в cooldown
        for (int offset = 1; offset <= total; offset++) {
            String candidate = domains.get((startIdx + offset + total) % total);
            if (candidate.equals(current)) continue;
            if (triedDomains != null && triedDomains.contains(candidate)) continue;
            if (!isDomainInCooldown(candidate)) {
                return candidate;
            }
        }

        // Проход 2: если все остальные в cooldown, всё равно пробуем непробованные в этой попытке
        for (int offset = 1; offset <= total; offset++) {
            String candidate = domains.get((startIdx + offset + total) % total);
            if (candidate.equals(current)) continue;
            if (triedDomains != null && triedDomains.contains(candidate)) continue;
            return candidate;
        }

        return null;
    }

    public static boolean shouldUseDirectNetworkForAnimelib(@Nullable Context context) {
        if (!Boolean.TRUE.equals(preferDirectOverVpn)) {
            return false;
        }
        return VpnNetworkHelper.isVpnActive(context);
    }

    public static void setPreferDirectOverVpnForTests(@Nullable Boolean preferDirect) {
        preferDirectOverVpn = preferDirect;
    }

    public static void resetPreferDirectOverVpn() {
        preferDirectOverVpn = null;
    }

    /**
     * При активном VPN позволяет переключить маршрут AnimeLib CDN между VPN и прямой физической сетью
     * (Wi-Fi / мобильная сеть), если все CDN-серверы не ответили на текущем маршруте.
     */
    public static boolean tryToggleVpnRoute(
            @Nullable Context context,
            @NonNull Set<Boolean> triedDirectRoutes
    ) {
        if (!VpnNetworkHelper.isVpnActive(context)) {
            return false;
        }
        boolean currentDirect = Boolean.TRUE.equals(preferDirectOverVpn);
        triedDirectRoutes.add(currentDirect);
        boolean nextDirect = !currentDirect;
        if (triedDirectRoutes.contains(nextDirect)) {
            return false;
        }
        preferDirectOverVpn = nextDirect;
        triedDirectRoutes.add(nextDirect);
        FAILED_DOMAINS.clear();
        return true;
    }

    /**
     * Асинхронно прогревает DNS-кэш FastDns для выбранного CDN-хоста AnimeLib,
     * чтобы к моменту player.prepare() IP-адрес уже был в памяти.
     */
    public static void prewarmCdnDnsAsync(@Nullable String domainKey) {
        String normalized = normalizeDomainKey(domainKey);
        final String baseUrl = VideoUrlHelper.getBaseUrlForDomain(
                normalized != null ? normalized : VideoUrlHelper.DOMAIN_MAIN);
        DNS_WARMUP_EXECUTOR.execute(() -> {
            try {
                URI uri = URI.create(baseUrl);
                String host = uri.getHost();
                if (host != null && !host.isEmpty()) {
                    FastDns.INSTANCE.lookup(host);
                }
            } catch (Throwable t) {
                try {
                    Log.d(TAG, "CDN DNS prewarm skipped: " + t.getMessage());
                } catch (RuntimeException ignored) {
                }
            }
        });
    }
}
