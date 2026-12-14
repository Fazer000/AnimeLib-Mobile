package com.example.animelib.api;

import android.util.Log;

import androidx.annotation.NonNull;

import com.example.animelib.BuildConfig;
import com.example.animelib.models.FranchiseResponse;

import org.json.JSONObject;

import java.io.IOException;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Доменный API-сервис для взаимодействия с Shikimori (франшизы, хронология, детали аниме).
 */
public class ShikimoriApi {
    private static final String TAG = "ShikimoriApi";
    private static final int MAX_SAFE_REDIRECTS = 5;
    public static final String SHIKIMORI_PRIMARY_ORIGIN = "https://shikimori.co";
    public static final String SHIKIMORI_SECONDARY_ORIGIN = "sakura.shikimori.site";
    public static final String SHIKIMORI_TERTIARY_ORIGIN = "https://shikimori.io";
    public static final String[] SHIKIMORI_ORIGINS = new String[]{
            SHIKIMORI_PRIMARY_ORIGIN,
            SHIKIMORI_SECONDARY_ORIGIN,
            SHIKIMORI_TERTIARY_ORIGIN
    };
    public static final String SHIKIMORI_USER_AGENT = "AnimeLibMod/" + BuildConfig.VERSION_NAME;

    public static final String ERROR_NOT_FOUND = "Тайтл не найден в API Shikimori";
    public static final String ERROR_EMPTY_FRANCHISE = "В API Shikimori нет данных о хронологии этого тайтла";

    private final ApiClientCore core;

    public ShikimoriApi(ApiClientCore core) {
        this.core = core;
    }

    public static FranchiseResponse getCachedFranchise(long shikimoriId) {
        if (shikimoriId <= 0) return null;
        return ApiCacheManager.FRANCHISE.get(shikimoriId);
    }

    public static void cacheFranchise(long shikimoriId, FranchiseResponse response) {
        if (shikimoriId > 0 && response != null && response.getNodes() != null && !response.getNodes().isEmpty()) {
            ApiCacheManager.FRANCHISE.put(shikimoriId, response);
        }
    }

    public static boolean isShikimoriUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        int schemeEnd = lower.indexOf("://");
        String hostAndRest = schemeEnd >= 0 ? lower.substring(schemeEnd + 3) : lower;
        int slashIdx = hostAndRest.indexOf('/');
        String host = slashIdx >= 0 ? hostAndRest.substring(0, slashIdx) : hostAndRest;
        int portIdx = host.indexOf(':');
        if (portIdx >= 0) {
            host = host.substring(0, portIdx);
        }
        return host.equals("sakura.shikimori.site")
                || host.equals("shikimori.io")
                || host.equals("shikimori.rip")
                || host.equals("shikimori.co")
                || host.equals("shiki.one")
                || host.startsWith("shikimori.")
                || host.contains(".shikimori.");
    }

    /**
     * Безопасно разрешает HTTP-редирект, не позволяя зеркалу увести запрос на заблокированный
     * основной домен Shikimori (например, shikimori.one / shikimori.io).
     */
    @androidx.annotation.Nullable
    public static String resolveSafeRedirectUrl(String currentUrl, String location) {
        if (currentUrl == null || currentUrl.isEmpty() || location == null || location.trim().isEmpty()) {
            return null;
        }
        HttpUrl base = HttpUrl.parse(currentUrl);
        if (base == null) {
            return null;
        }
        HttpUrl target = base.resolve(location.trim());
        if (target == null) {
            return null;
        }
        if (target.host().equalsIgnoreCase(base.host())) {
            String nextUrl = target.toString();
            return nextUrl.equals(currentUrl) ? null : nextUrl;
        }
        if (isShikimoriUrl(base.toString()) && isShikimoriUrl(target.toString())) {
            HttpUrl rewritten = target.newBuilder()
                    .scheme(base.scheme())
                    .host(base.host())
                    .port(base.port())
                    .build();
            String rewrittenUrl = rewritten.toString();
            return rewrittenUrl.equals(currentUrl) ? null : rewrittenUrl;
        }
        return target.toString();
    }

    static String[] buildAnimeEndpoints(long animeId, String suffix) {
        String safeSuffix = suffix != null ? suffix : "";
        String[] endpoints = new String[SHIKIMORI_ORIGINS.length];
        for (int i = 0; i < SHIKIMORI_ORIGINS.length; i++) {
            endpoints[i] = SHIKIMORI_ORIGINS[i] + "/api/animes/" + animeId + safeSuffix;
        }
        return endpoints;
    }

    static Request buildShikimoriRequest(String url) {
        return buildShikimoriRequest(url, SHIKIMORI_USER_AGENT);
    }

    static Request buildShikimoriRequest(String url, String userAgent) {
        String effectiveUa = (userAgent != null && !userAgent.trim().isEmpty())
                ? userAgent
                : SHIKIMORI_USER_AGENT;
        return new Request.Builder()
                .url(url)
                .header("User-Agent", effectiveUa)
                .header("Accept", "application/json, text/plain, */*")
                .header("Accept-Language", "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7")
                .get()
                .build();
    }

    private static final class RawHttpResult {
        final int httpCode;
        final String body;
        final String contentType;
        final String errorDetail;
        final boolean isNetworkError;

        RawHttpResult(int httpCode, String body, String contentType, String errorDetail, boolean isNetworkError) {
            this.httpCode = httpCode;
            this.body = body;
            this.contentType = contentType != null ? contentType : "";
            this.errorDetail = errorDetail;
            this.isNetworkError = isNetworkError;
        }

        boolean looksLikeJson() {
            if (body == null) return false;
            String trimmed = body.trim();
            return trimmed.startsWith("{") || trimmed.startsWith("[");
        }

        boolean isSuccessfulJson() {
            return httpCode >= 200 && httpCode < 300 && looksLikeJson();
        }

        boolean isAuthoritativeNotFound() {
            return (httpCode == 404 || httpCode == 410)
                    && (looksLikeJson() || contentType.toLowerCase(java.util.Locale.ROOT).contains("json"));
        }
    }

    private static boolean isRedirectCode(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    private static String extractHostLabel(String url) {
        HttpUrl parsed = url != null ? HttpUrl.parse(url) : null;
        return parsed != null ? parsed.host() : "shikimori";
    }

    private static String formatExceptionSummary(IOException e) {
        if (e == null) return "ошибка сети";
        if (e instanceof java.net.SocketTimeoutException) {
            return "таймаут";
        }
        if (e instanceof java.net.UnknownHostException) {
            return "DNS недоступен";
        }
        if (e instanceof javax.net.ssl.SSLException) {
            return "SSL ошибка";
        }
        String msg = e.getMessage();
        if (msg != null && !msg.trim().isEmpty()) {
            String compact = msg.trim();
            return compact.length() > 48 ? compact.substring(0, 48) + "…" : compact;
        }
        return e.getClass().getSimpleName();
    }

    private RawHttpResult executeGetFollowingSafeRedirects(OkHttpClient client, String initialUrl, String userAgent) {
        String currentUrl = initialUrl;
        for (int redirectCount = 0; redirectCount <= MAX_SAFE_REDIRECTS; redirectCount++) {
            Request request = buildShikimoriRequest(currentUrl, userAgent);
            try (Response response = client.newCall(request).execute()) {
                int code = response.code();
                if (isRedirectCode(code)) {
                    String location = response.header("Location");
                    String nextUrl = resolveSafeRedirectUrl(currentUrl, location);
                    if (nextUrl == null) {
                        Log.w(TAG, "Blocked/unsafe redirect (" + code + ") for " + currentUrl + " -> " + location);
                        return new RawHttpResult(code, null, response.header("Content-Type"),
                                "редирект HTTP " + code, false);
                    }
                    currentUrl = nextUrl;
                    continue;
                }
                String contentType = response.header("Content-Type");
                String body = response.body() != null ? response.body().string() : "";
                if (!response.isSuccessful()) {
                    Log.w(TAG, "Shikimori HTTP " + code + " for " + currentUrl + " (UA=" + userAgent + ")");
                    return new RawHttpResult(code, body, contentType, "HTTP " + code, false);
                }
                return new RawHttpResult(code, body, contentType, null, false);
            } catch (IOException e) {
                Log.w(TAG, "Shikimori request IO failure for " + currentUrl + " (UA=" + userAgent + "): "
                        + e.getClass().getSimpleName() + ": " + e.getMessage());
                return new RawHttpResult(0, null, null, formatExceptionSummary(e), true);
            } catch (Exception e) {
                Log.w(TAG, "Shikimori unexpected error for " + currentUrl + ": " + e.getMessage());
                return new RawHttpResult(0, null, null, e.getClass().getSimpleName(), false);
            }
        }
        return new RawHttpResult(0, null, null, "слишком много редиректов", false);
    }

    /**
     * Выполняет GET к конкретному зеркалу Shikimori.
     * Сначала пробует основной клиент с {@link #SHIKIMORI_USER_AGENT}, а при блокировке/WAF (403/406/429/503,
     * HTML вместо JSON) или сетевом/HTTP2-сбое повторяет запрос на том же зеркале через HTTP/1.1 и мобильный UA
     * (без Referer).
     */
    private RawHttpResult fetchEndpointJsonWithRetry(String endpointUrl) {
        RawHttpResult primary = executeGetFollowingSafeRedirects(
                core.getShikimoriHttpClient(),
                endpointUrl,
                SHIKIMORI_USER_AGENT
        );
        if (primary.isSuccessfulJson() || primary.isAuthoritativeNotFound()) {
            return primary;
        }

        if (primary.isNetworkError) {
            HttpUrl parsed = HttpUrl.parse(endpointUrl);
            if (parsed != null) {
                FastDns.INSTANCE.invalidate(parsed.host());
            }
        }

        RawHttpResult fallback = executeGetFollowingSafeRedirects(
                core.getShikimoriHttp1Client(),
                endpointUrl,
                ApiClientCore.USER_AGENT_MOBILE
        );
        if (fallback.isSuccessfulJson() || fallback.isAuthoritativeNotFound()) {
            return fallback;
        }
        return (fallback.httpCode > 0 || primary.errorDetail == null) ? fallback : primary;
    }

    public void getFranchise(long shikimoriId, ApiService.FranchiseCallback callback) {
        if (shikimoriId <= 0) {
            if (callback != null) callback.onError("Invalid Shikimori ID");
            return;
        }

        FranchiseResponse cached = getCachedFranchise(shikimoriId);
        if (cached != null && cached.getNodes() != null && !cached.getNodes().isEmpty()) {
            if (callback != null) callback.onFranchiseReceived(cached);
            return;
        }

        core.safeExecute(() -> {
            try {
                String[] endpoints = buildAnimeEndpoints(shikimoriId, "/franchise");
                boolean sawNotFound = false;
                boolean sawEmptyFranchise = false;
                String primaryDiagnostic = null;

                for (String url : endpoints) {
                    RawHttpResult result = fetchEndpointJsonWithRetry(url);
                    if (result.isSuccessfulJson()) {
                        try {
                            FranchiseResponse franchiseResponse = core.getGson().fromJson(result.body, FranchiseResponse.class);
                            if (franchiseResponse != null && franchiseResponse.getNodes() != null) {
                                if (!franchiseResponse.getNodes().isEmpty()) {
                                    cacheFranchise(shikimoriId, franchiseResponse);
                                    if (callback != null) {
                                        callback.onFranchiseReceived(franchiseResponse);
                                    }
                                    return;
                                }
                                sawEmptyFranchise = true;
                                if (callback != null) {
                                    callback.onError(ERROR_EMPTY_FRANCHISE);
                                }
                                return;
                            }
                        } catch (Exception e) {
                            Log.w(TAG, "Error parsing franchise response from: " + url + " -> " + e.getMessage());
                            if (primaryDiagnostic == null) {
                                primaryDiagnostic = extractHostLabel(url) + ": ошибка JSON";
                            }
                        }
                    } else if (result.isAuthoritativeNotFound()) {
                        sawNotFound = true;
                        if (callback != null) {
                            callback.onError(ERROR_NOT_FOUND);
                        }
                        return;
                    } else {
                        if (result.httpCode == 404 || result.httpCode == 410) {
                            sawNotFound = true;
                        }
                        if (primaryDiagnostic == null) {
                            String detail = result.errorDetail != null
                                    ? result.errorDetail
                                    : (result.httpCode > 0 ? "HTTP " + result.httpCode : "некорректный ответ");
                            primaryDiagnostic = extractHostLabel(url) + ": " + detail;
                        }
                    }
                }

                if (callback != null) {
                    if (sawEmptyFranchise) {
                        callback.onError(ERROR_EMPTY_FRANCHISE);
                    } else if (sawNotFound) {
                        callback.onError(ERROR_NOT_FOUND);
                    } else if (primaryDiagnostic != null) {
                        callback.onError("Сервер Shikimori недоступен (" + primaryDiagnostic + ")");
                    } else {
                        callback.onError("Сервер Shikimori недоступен");
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Error in getFranchise: " + e.getMessage());
                if (callback != null) callback.onError("Request error: " + e.getMessage());
            }
        });
    }

    public void fetchShikimoriAnimeDetails(long animeId, ApiService.ShikimoriAnimeDetailsCallback callback) {
        if (animeId <= 0) {
            if (callback != null) callback.onError("Invalid Shikimori ID");
            return;
        }

        core.safeExecute(() -> {
            try {
                String[] endpoints = buildAnimeEndpoints(animeId, "");
                for (String url : endpoints) {
                    RawHttpResult result = fetchEndpointJsonWithRetry(url);
                    if (result.isSuccessfulJson()) {
                        try {
                            JSONObject json = new JSONObject(result.body);
                            String name = json.optString("name", null);
                            String russian = json.optString("russian", null);
                            if (callback != null) {
                                callback.onSuccess(name, russian);
                            }
                            return;
                        } catch (Exception e) {
                            Log.w(TAG, "Error parsing Shikimori details JSON from: " + url + " -> " + e.getMessage());
                        }
                    } else if (result.isAuthoritativeNotFound()) {
                        if (callback != null) {
                            callback.onError(ERROR_NOT_FOUND);
                        }
                        return;
                    }
                }
                if (callback != null) {
                    callback.onError("Сервер Shikimori недоступен");
                }
            } catch (Exception e) {
                Log.w(TAG, "Error in fetchShikimoriAnimeDetails: " + e.getMessage());
                if (callback != null) callback.onError("Request error: " + e.getMessage());
            }
        });
    }

    /**
     * Нормализованные метаданные франшизы с Shikimori для офлайн-группировки.
     */
    public static final class FranchiseMeta {
        public final long shikimoriId;
        /** Непустой ключ — принадлежит франшизе; "" — подтверждённо одиночный тайтл. */
        public final String franchiseKey;
        public final String franchiseName;
        public final long franchiseOrder;

        public FranchiseMeta(long shikimoriId, String franchiseKey, String franchiseName, long franchiseOrder) {
            this.shikimoriId = shikimoriId;
            this.franchiseKey = franchiseKey;
            this.franchiseName = franchiseName;
            this.franchiseOrder = franchiseOrder;
        }
    }

    /**
     * Синхронно получает канонический ключ франшизы, её русское название и хронологический порядок тайтла с Shikimori.
     * Возвращает {@code null}, если Shikimori недоступен (чтобы можно было повторить попытку позже).
     */
    @androidx.annotation.Nullable
    public FranchiseMeta fetchFranchiseMetadataSync(long shikimoriId) {
        if (shikimoriId <= 0) return null;

        boolean anyNetworkSuccess = false;
        String franchiseSlug = null;
        String fallbackRussianTitle = null;

        // 1. Запрашиваем /api/animes/{id} для получения официального slug-а "franchise" (sakura.shikimori.site -> shikimori.io -> shikimori.rip)
        for (String detailsUrl : buildAnimeEndpoints(shikimoriId, "")) {
            try {
                RawHttpResult resp = fetchEndpointJsonWithRetry(detailsUrl);
                if (resp.isSuccessfulJson()) {
                    anyNetworkSuccess = true;
                    JSONObject json = new JSONObject(resp.body);
                    if (!json.isNull("franchise")) {
                        String rawSlug = json.optString("franchise", "").trim();
                        if (!rawSlug.isEmpty() && !"null".equalsIgnoreCase(rawSlug)) {
                            franchiseSlug = rawSlug;
                        }
                    }
                    String rus = json.optString("russian", "").trim();
                    String eng = json.optString("name", "").trim();
                    if (!rus.isEmpty() && !"null".equalsIgnoreCase(rus)) {
                        fallbackRussianTitle = rus;
                    } else if (!eng.isEmpty() && !"null".equalsIgnoreCase(eng)) {
                        fallbackRussianTitle = eng;
                    }
                    break;
                } else if (resp.isAuthoritativeNotFound()) {
                    break;
                }
            } catch (Exception e) {
                Log.w(TAG, "fetchFranchiseMetadataSync details failed for " + detailsUrl + ": " + e.getMessage());
            }
        }

        // 2. Получаем граф /api/animes/{id}/franchise (сначала из in-memory кэша, затем sakura.shikimori.site -> shikimori.io -> shikimori.rip)
        FranchiseResponse franchiseGraph = getCachedFranchise(shikimoriId);
        if (franchiseGraph != null && franchiseGraph.getNodes() != null && !franchiseGraph.getNodes().isEmpty()) {
            anyNetworkSuccess = true;
        } else {
            for (String graphUrl : buildAnimeEndpoints(shikimoriId, "/franchise")) {
                try {
                    RawHttpResult resp = fetchEndpointJsonWithRetry(graphUrl);
                    if (resp.isSuccessfulJson()) {
                        anyNetworkSuccess = true;
                        FranchiseResponse parsed = core.getGson().fromJson(resp.body, FranchiseResponse.class);
                        if (parsed != null && parsed.getNodes() != null) {
                            if (!parsed.getNodes().isEmpty()) {
                                cacheFranchise(shikimoriId, parsed);
                                franchiseGraph = parsed;
                            }
                            break;
                        }
                    } else if (resp.isAuthoritativeNotFound()) {
                        break;
                    }
                } catch (Exception e) {
                    Log.w(TAG, "fetchFranchiseMetadataSync graph failed for " + graphUrl + ": " + e.getMessage());
                }
            }
        }

        if (!anyNetworkSuccess) {
            return null;
        }

        java.util.List<FranchiseResponse.NodeItem> nodes =
                (franchiseGraph != null && franchiseGraph.getNodes() != null)
                        ? franchiseGraph.getNodes()
                        : java.util.Collections.emptyList();

        // 3. Определяем канонический ключ франшизы
        String franchiseKey = "";
        if (franchiseSlug != null && !franchiseSlug.isEmpty()) {
            franchiseKey = "shiki:" + franchiseSlug.toLowerCase(java.util.Locale.ROOT);
        } else if (nodes.size() >= 2) {
            long minNodeId = Long.MAX_VALUE;
            for (FranchiseResponse.NodeItem node : nodes) {
                if (node != null && node.getId() > 0 && node.getId() < minNodeId) {
                    minNodeId = node.getId();
                }
            }
            if (minNodeId != Long.MAX_VALUE) {
                franchiseKey = "shiki_graph:" + minNodeId;
            }
        }

        // 4. Определяем хронологический порядок текущего тайтла и человекочитаемое имя франшизы
        long franchiseOrder = 0L;
        String franchiseName = null;

        if (!nodes.isEmpty()) {
            FranchiseResponse.NodeItem rootNode = pickCanonicalRootNode(nodes);
            if (rootNode != null && !rootNode.getName().trim().isEmpty()) {
                franchiseName = rootNode.getName().trim();
            }

            for (FranchiseResponse.NodeItem node : nodes) {
                if (node != null && node.getId() == shikimoriId) {
                    if (node.getDate() > 0) {
                        franchiseOrder = node.getDate();
                    } else if (node.getYear() > 0) {
                        franchiseOrder = node.getYear() * 10000L;
                    }
                    break;
                }
            }
        }

        if ((franchiseName == null || franchiseName.isEmpty()) && !franchiseKey.isEmpty()) {
            if (fallbackRussianTitle != null && !fallbackRussianTitle.isEmpty()) {
                franchiseName = fallbackRussianTitle;
            } else if (franchiseSlug != null && !franchiseSlug.isEmpty()) {
                franchiseName = prettifyFranchiseSlug(franchiseSlug);
            }
        }

        return new FranchiseMeta(shikimoriId, franchiseKey, franchiseName, franchiseOrder);
    }

    @androidx.annotation.Nullable
    private static FranchiseResponse.NodeItem pickCanonicalRootNode(java.util.List<FranchiseResponse.NodeItem> nodes) {
        FranchiseResponse.NodeItem bestTv = null;
        FranchiseResponse.NodeItem bestAny = null;

        for (FranchiseResponse.NodeItem node : nodes) {
            if (node == null || node.getName().trim().isEmpty()) continue;
            if (isBetterRootCandidate(node, bestAny)) {
                bestAny = node;
            }
            String kind = node.getKind().toLowerCase(java.util.Locale.ROOT).trim();
            if ("tv".equals(kind) || "tv сериал".equals(kind)) {
                if (isBetterRootCandidate(node, bestTv)) {
                    bestTv = node;
                }
            }
        }

        return bestTv != null ? bestTv : bestAny;
    }

    private static boolean isBetterRootCandidate(FranchiseResponse.NodeItem candidate,
                                                 @androidx.annotation.Nullable FranchiseResponse.NodeItem current) {
        if (current == null) return true;
        long candKey = resolveNodeChronoKey(candidate);
        long currKey = resolveNodeChronoKey(current);
        if (candKey != currKey) {
            return candKey < currKey;
        }
        return candidate.getId() < current.getId();
    }

    private static long resolveNodeChronoKey(FranchiseResponse.NodeItem node) {
        if (node.getDate() > 0) return node.getDate();
        if (node.getYear() > 0) return node.getYear() * 31536000L;
        return Long.MAX_VALUE;
    }

    private static String prettifyFranchiseSlug(String slug) {
        String[] words = slug.replace('_', ' ').replace('-', ' ').trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String w : words) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0)));
            if (w.length() > 1) {
                sb.append(w.substring(1));
            }
        }
        return sb.toString();
    }
}
