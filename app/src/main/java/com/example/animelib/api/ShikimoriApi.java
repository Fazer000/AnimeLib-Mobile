package com.example.animelib.api;

import android.util.Log;

import androidx.annotation.NonNull;

import com.example.animelib.BuildConfig;
import com.example.animelib.models.FranchiseResponse;

import org.json.JSONObject;

import java.io.IOException;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Доменный API-сервис для взаимодействия с Shikimori (франшизы, хронология, детали аниме).
 */
public class ShikimoriApi {
    private static final String TAG = "ShikimoriApi";
    public static final String SHIKIMORI_PRIMARY_ORIGIN = "https://sakura.shikimori.site";
    public static final String SHIKIMORI_SECONDARY_ORIGIN = "https://shikimori.io";
    public static final String SHIKIMORI_TERTIARY_ORIGIN = "https://shikimori.rip";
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
                || host.startsWith("shikimori.")
                || host.contains(".shikimori.");
    }

    static String[] buildAnimeEndpoints(long animeId, String suffix) {
        String safeSuffix = suffix != null ? suffix : "";
        String[] endpoints = new String[SHIKIMORI_ORIGINS.length];
        for (int i = 0; i < SHIKIMORI_ORIGINS.length; i++) {
            endpoints[i] = SHIKIMORI_ORIGINS[i] + "/api/animes/" + animeId + safeSuffix;
        }
        return endpoints;
    }

    private static String resolveRefererForUrl(String url) {
        if (url != null) {
            String lower = url.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("shikimori.io")) {
                return SHIKIMORI_SECONDARY_ORIGIN + "/";
            }
            if (lower.contains("shikimori.rip")) {
                return SHIKIMORI_TERTIARY_ORIGIN + "/";
            }
        }
        return SHIKIMORI_PRIMARY_ORIGIN + "/";
    }

    static Request buildShikimoriRequest(String url) {
        return new Request.Builder()
                .url(url)
                .header("User-Agent", SHIKIMORI_USER_AGENT)
                .header("Accept", "application/json, text/plain, */*")
                .header("Accept-Language", "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7")
                .header("Referer", resolveRefererForUrl(url))
                .get()
                .build();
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
                fetchFranchiseWithFallback(endpoints, 0, shikimoriId, callback);
            } catch (Exception e) {
                Log.w(TAG, "Error in getFranchise: " + e.getMessage());
                if (callback != null) callback.onError("Request error: " + e.getMessage());
            }
        });
    }

    private void fetchFranchiseWithFallback(String[] endpoints, int index, long shikimoriId,
                                            ApiService.FranchiseCallback callback) {
        if (index >= endpoints.length) {
            if (callback != null) callback.onError("Сервер Shikimori недоступен");
            return;
        }

        String url = endpoints[index];
        Request request = buildShikimoriRequest(url);

        core.getShikimoriHttpClient().newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                Log.w(TAG, "Franchise fetch failed for " + url + ": " + e.getMessage());
                fetchFranchiseWithFallback(endpoints, index + 1, shikimoriId, callback);
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) {
                try (response) {
                    int code = response.code();
                    if (response.isSuccessful() && response.body() != null) {
                        String responseBody = response.body().string();
                        FranchiseResponse franchiseResponse = core.getGson().fromJson(responseBody, FranchiseResponse.class);
                        if (franchiseResponse != null && franchiseResponse.getNodes() != null && !franchiseResponse.getNodes().isEmpty()) {
                            cacheFranchise(shikimoriId, franchiseResponse);
                            if (callback != null) {
                                callback.onFranchiseReceived(franchiseResponse);
                            }
                            return;
                        }
                        if (index + 1 >= endpoints.length) {
                            if (callback != null) {
                                callback.onError(ERROR_EMPTY_FRANCHISE);
                            }
                            return;
                        }
                    } else if ((code == 404 || code == 410) && index + 1 >= endpoints.length) {
                        if (callback != null) {
                            callback.onError(ERROR_NOT_FOUND);
                        }
                        return;
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Error parsing franchise response from: " + url + " -> " + e.getMessage());
                }
                fetchFranchiseWithFallback(endpoints, index + 1, shikimoriId, callback);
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
                fetchShikimoriAnimeDetailsWithFallback(endpoints, 0, animeId, callback);
            } catch (Exception e) {
                Log.w(TAG, "Error in fetchShikimoriAnimeDetails: " + e.getMessage());
                if (callback != null) callback.onError("Request error: " + e.getMessage());
            }
        });
    }

    private void fetchShikimoriAnimeDetailsWithFallback(String[] endpoints, int index, long animeId,
                                                        ApiService.ShikimoriAnimeDetailsCallback callback) {
        if (index >= endpoints.length) {
            if (callback != null) callback.onError("Сервер Shikimori недоступен");
            return;
        }

        String url = endpoints[index];
        Request request = buildShikimoriRequest(url);

        core.getShikimoriHttpClient().newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                Log.w(TAG, "Shikimori anime details failed for " + url + ": " + e.getMessage());
                fetchShikimoriAnimeDetailsWithFallback(endpoints, index + 1, animeId, callback);
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) {
                try (response) {
                    if (response.isSuccessful() && response.body() != null) {
                        String responseBody = response.body().string();
                        JSONObject json = new JSONObject(responseBody);
                        String name = json.optString("name", null);
                        String russian = json.optString("russian", null);
                        if (callback != null) {
                            callback.onSuccess(name, russian);
                        }
                        return;
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Error parsing Shikimori details JSON from: " + url + " -> " + e.getMessage());
                }
                fetchShikimoriAnimeDetailsWithFallback(endpoints, index + 1, animeId, callback);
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
                Request detailsReq = buildShikimoriRequest(detailsUrl);
                try (Response resp = core.getShikimoriHttpClient().newCall(detailsReq).execute()) {
                    if (resp.isSuccessful() && resp.body() != null) {
                        anyNetworkSuccess = true;
                        String body = resp.body().string();
                        JSONObject json = new JSONObject(body);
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
                    }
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
                    Request graphReq = buildShikimoriRequest(graphUrl);
                    try (Response resp = core.getShikimoriHttpClient().newCall(graphReq).execute()) {
                        if (resp.isSuccessful() && resp.body() != null) {
                            anyNetworkSuccess = true;
                            String body = resp.body().string();
                            FranchiseResponse parsed = core.getGson().fromJson(body, FranchiseResponse.class);
                            if (parsed != null && parsed.getNodes() != null && !parsed.getNodes().isEmpty()) {
                                cacheFranchise(shikimoriId, parsed);
                                franchiseGraph = parsed;
                                break;
                            }
                        }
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
