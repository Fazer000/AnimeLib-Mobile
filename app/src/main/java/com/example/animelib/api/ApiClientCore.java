package com.example.animelib.api;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import androidx.annotation.NonNull;

import com.example.animelib.data.DatabaseManager;
import com.example.animelib.data.entity.TokenEntity;
import com.example.animelib.util.VideoUrlHelper;
import com.example.animelib.util.SiteUtils;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import java.util.concurrent.ConcurrentHashMap;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.ConnectionPool;
import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Ядро сетевого клиента API: общие пулы соединений, OkHttp-клиенты, авторизация,
 * генерация заголовков, парсинг ошибок сервера и утилиты URL.
 */
public class ApiClientCore {
    private static final String TAG = "ApiService";

    public static final String API_BASE_CDNLIBS = "https://hapi.hentaicdn.org/api";
    public static final String API_BASE_HAPI = "https://hapi.hentaicdn.org/api";
    public static final MediaType JSON_MEDIA_TYPE = MediaType.get("application/json; charset=utf-8");

    public static final String USER_AGENT_MOBILE =
            "Mozilla/5.0 (Linux; Android 14; SM-G998B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Mobile Safari/537.36";
    private static final String SEC_CH_UA_MOBILE =
            "\"Not)A;Brand\";v=\"8\", \"Chromium\";v=\"138\", \"Android WebView\";v=\"138\"";

    private static final ConnectionPool SHARED_API_POOL = new ConnectionPool(10, 3, TimeUnit.MINUTES);
    private static final ConnectionPool SHARED_SHIKIMORI_POOL = new ConnectionPool(6, 2, TimeUnit.MINUTES);
    private static final Pattern MEDIA_SLUG_PATTERN = Pattern.compile("/anime/([^/\\?#]+)");
    private static final Pattern SHIKIMORI_ANIME_ID_PATTERN = Pattern.compile("/animes/[a-zA-Z]*(\\d+)");
    private static final Pattern DIGITS_PATTERN = Pattern.compile("(\\d+)");

    private static final CookieJar SHIKIMORI_COOKIE_JAR = new CookieJar() {
        private final Map<String, Map<String, Cookie>> store = new ConcurrentHashMap<>();

        @Override
        public void saveFromResponse(@NonNull HttpUrl url, @NonNull List<Cookie> cookies) {
            if (cookies.isEmpty()) return;
            String hostKey = url.host().toLowerCase(Locale.ROOT);
            Map<String, Cookie> hostCookies = store.computeIfAbsent(hostKey, k -> new ConcurrentHashMap<>());
            long now = System.currentTimeMillis();
            for (Cookie cookie : cookies) {
                if (cookie == null) continue;
                if (cookie.expiresAt() < now) {
                    hostCookies.remove(cookie.name());
                } else {
                    hostCookies.put(cookie.name(), cookie);
                }
            }
        }

        @NonNull
        @Override
        public List<Cookie> loadForRequest(@NonNull HttpUrl url) {
            String hostKey = url.host().toLowerCase(Locale.ROOT);
            Map<String, Cookie> hostCookies = store.get(hostKey);
            if (hostCookies == null || hostCookies.isEmpty()) {
                return Collections.emptyList();
            }
            long now = System.currentTimeMillis();
            List<Cookie> valid = new ArrayList<>();
            for (Map.Entry<String, Cookie> entry : hostCookies.entrySet()) {
                Cookie cookie = entry.getValue();
                if (cookie == null || cookie.expiresAt() < now) {
                    hostCookies.remove(entry.getKey());
                } else if (cookie.matches(url)) {
                    valid.add(cookie);
                }
            }
            return valid;
        }
    };

    private static final Map<String, String> KODIK_STREAM_HEADERS_IMMUTABLE;
    static {
        Map<String, String> h = new HashMap<>();
        h.put("Referer", "https://kodik.info/");
        h.put("Origin", "https://kodik.info");
        h.put("User-Agent", USER_AGENT_MOBILE);
        KODIK_STREAM_HEADERS_IMMUTABLE = Collections.unmodifiableMap(h);
    }

    private static volatile OkHttpClient sharedHttpClient;
    private static volatile OkHttpClient sharedShikimoriClient;
    private static volatile OkHttpClient sharedShikimoriHttp1Client;
    private static volatile Gson sharedGson;
    private static volatile ExecutorService sharedKodikExecutor;
    private static volatile ExecutorService sharedApiExecutor;

    private final Context context;
    private final java.lang.ref.WeakReference<Activity> hostActivityRef;
    private final AtomicBoolean isShutdown = new AtomicBoolean(false);
    private final OkHttpClient httpClient;
    private final OkHttpClient shikimoriHttpClient;
    private final Gson gson;
    private final ExecutorService executor;
    private final ExecutorService kodikExecutor;
    private final DatabaseManager databaseManager;
    private final KodikLinksExtractor kodikLinksExtractor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile String cachedVideoHeadersToken = null;
    private volatile Map<String, String> cachedVideoHeadersMap = null;

    private static final long AUTH_META_CACHE_TTL_MS = 1500L;
    private volatile String cachedSiteUrl = null;
    private volatile long cachedSiteUrlAtMs = 0L;
    private volatile TokenEntity cachedTokenEntity = null;
    private volatile boolean hasCachedTokenEntity = false;
    private volatile long cachedTokenAtMs = 0L;

    public ApiClientCore(Context context) {
        Context appCtx = (context != null && context.getApplicationContext() != null)
                ? context.getApplicationContext()
                : context;
        this.context = appCtx;
        this.hostActivityRef = (context instanceof Activity)
                ? new java.lang.ref.WeakReference<>((Activity) context)
                : null;
        this.httpClient = getOrCreateHttpClient();
        this.shikimoriHttpClient = getOrCreateShikimoriClient();
        this.gson = getOrCreateGson();
        this.kodikExecutor = getOrCreateKodikExecutor();
        this.kodikLinksExtractor = new KodikLinksExtractor(this.httpClient, this.gson);
        this.executor = getOrCreateApiExecutor();
        this.databaseManager = appCtx != null ? DatabaseManager.getInstance(appCtx) : null;
    }

    public static OkHttpClient getSharedHttpClient() {
        return getOrCreateHttpClient();
    }

    public static Gson getSharedGson() {
        return getOrCreateGson();
    }

    private static OkHttpClient getOrCreateHttpClient() {
        if (sharedHttpClient == null) {
            synchronized (ApiClientCore.class) {
                if (sharedHttpClient == null) {
                    sharedHttpClient = new OkHttpClient.Builder()
                            .connectionPool(SHARED_API_POOL)
                            .dispatcher(FastDns.createDispatcher(48, 12))
                            .dns(FastDns.INSTANCE)
                            .connectTimeout(8, TimeUnit.SECONDS)
                            .readTimeout(12, TimeUnit.SECONDS)
                            .writeTimeout(10, TimeUnit.SECONDS)
                            .followRedirects(true)
                            .followSslRedirects(true)
                            .retryOnConnectionFailure(true)
                            .build();
                }
            }
        }
        return sharedHttpClient;
    }

    public static OkHttpClient getSharedShikimoriClient() {
        return getOrCreateShikimoriClient();
    }

    public static OkHttpClient getSharedShikimoriHttp1Client() {
        return getOrCreateShikimoriHttp1Client();
    }

    private static OkHttpClient getOrCreateShikimoriClient() {
        if (sharedShikimoriClient == null) {
            synchronized (ApiClientCore.class) {
                if (sharedShikimoriClient == null) {
                    sharedShikimoriClient = new OkHttpClient.Builder()
                            .connectionPool(SHARED_SHIKIMORI_POOL)
                            .dns(FastDns.INSTANCE)
                            .cookieJar(SHIKIMORI_COOKIE_JAR)
                            .connectTimeout(8, TimeUnit.SECONDS)
                            .readTimeout(10, TimeUnit.SECONDS)
                            .callTimeout(15, TimeUnit.SECONDS)
                            .followRedirects(false)
                            .followSslRedirects(false)
                            .retryOnConnectionFailure(true)
                            .build();
                }
            }
        }
        return sharedShikimoriClient;
    }

    private static OkHttpClient getOrCreateShikimoriHttp1Client() {
        if (sharedShikimoriHttp1Client == null) {
            synchronized (ApiClientCore.class) {
                if (sharedShikimoriHttp1Client == null) {
                    sharedShikimoriHttp1Client = new OkHttpClient.Builder()
                            .connectionPool(SHARED_SHIKIMORI_POOL)
                            .dns(FastDns.INSTANCE)
                            .cookieJar(SHIKIMORI_COOKIE_JAR)
                            .protocols(Collections.singletonList(Protocol.HTTP_1_1))
                            .connectTimeout(8, TimeUnit.SECONDS)
                            .readTimeout(10, TimeUnit.SECONDS)
                            .callTimeout(15, TimeUnit.SECONDS)
                            .followRedirects(false)
                            .followSslRedirects(false)
                            .retryOnConnectionFailure(true)
                            .build();
                }
            }
        }
        return sharedShikimoriHttp1Client;
    }

    private static Gson getOrCreateGson() {
        if (sharedGson == null) {
            synchronized (ApiClientCore.class) {
                if (sharedGson == null) {
                    sharedGson = new Gson();
                }
            }
        }
        return sharedGson;
    }

    private static ExecutorService getOrCreateKodikExecutor() {
        if (sharedKodikExecutor == null || sharedKodikExecutor.isShutdown()) {
            synchronized (ApiClientCore.class) {
                if (sharedKodikExecutor == null || sharedKodikExecutor.isShutdown()) {
                    sharedKodikExecutor = Executors.newFixedThreadPool(4, r -> {
                        Thread t = new Thread(r, "kodik-extractor");
                        t.setDaemon(true);
                        return t;
                    });
                }
            }
        }
        return sharedKodikExecutor;
    }

    private static ExecutorService getOrCreateApiExecutor() {
        if (sharedApiExecutor == null || sharedApiExecutor.isShutdown()) {
            synchronized (ApiClientCore.class) {
                if (sharedApiExecutor == null || sharedApiExecutor.isShutdown()) {
                    sharedApiExecutor = Executors.newFixedThreadPool(4, r -> {
                        Thread t = new Thread(r, "api-client-worker");
                        t.setDaemon(true);
                        return t;
                    });
                }
            }
        }
        return sharedApiExecutor;
    }

    public Context getContext() {
        return context;
    }

    public OkHttpClient getHttpClient() {
        return httpClient;
    }

    public OkHttpClient getShikimoriHttpClient() {
        return shikimoriHttpClient;
    }

    public OkHttpClient getShikimoriHttp1Client() {
        return getOrCreateShikimoriHttp1Client();
    }

    public Gson getGson() {
        return gson;
    }

    public DatabaseManager getDatabaseManager() {
        return databaseManager;
    }

    public KodikLinksExtractor getKodikLinksExtractor() {
        return kodikLinksExtractor;
    }

    public ExecutorService getKodikExecutor() {
        return kodikExecutor;
    }

    public RequestBody createJsonRequestBody(Object payload) {
        String json = (payload instanceof String) ? (String) payload : gson.toJson(payload);
        return RequestBody.create(json, JSON_MEDIA_TYPE);
    }

    public Request.Builder buildApiRequest(String url) {
        return buildApiRequest(url, true);
    }

    public Request.Builder buildSearchApiRequest(String url) {
        return buildApiRequest(url, false);
    }

    public String resolveSiteUrl() {
        long now = System.currentTimeMillis();
        String cached = cachedSiteUrl;
        if (cached != null && (now - cachedSiteUrlAtMs) < AUTH_META_CACHE_TTL_MS) {
            return cached;
        }
        String rawSiteUrl = databaseManager != null ? databaseManager.getSiteUrl() : null;
        boolean isOtherRegion = SiteUtils.isOtherRegion(rawSiteUrl, context);
        String siteUrl = isOtherRegion ? "https://animelib.org" : "https://v5.animelib.org";
        cachedSiteUrl = siteUrl;
        cachedSiteUrlAtMs = now;
        return siteUrl;
    }

    public String getRefererUrl() {
        return resolveSiteUrl() + "/";
    }

    private TokenEntity resolveTokenEntity() {
        if (databaseManager == null) return null;
        long now = System.currentTimeMillis();
        if (hasCachedTokenEntity && (now - cachedTokenAtMs) < AUTH_META_CACHE_TTL_MS) {
            return cachedTokenEntity;
        }
        try {
            TokenEntity token = databaseManager.getToken();
            cachedTokenEntity = token;
            hasCachedTokenEntity = true;
            cachedTokenAtMs = now;
            return token;
        } catch (Exception e) {
            Log.e(TAG, "Failed to read token from database", e);
            return null;
        }
    }

    public void invalidateAuthMetaCache() {
        hasCachedTokenEntity = false;
        cachedTokenEntity = null;
        cachedTokenAtMs = 0L;
        cachedSiteUrl = null;
        cachedSiteUrlAtMs = 0L;
    }

    public Request.Builder buildApiRequest(String url, boolean includeSiteId) {
        String siteUrl = resolveSiteUrl();
        String referer = siteUrl + "/";
        String token = getBearerToken();

        Request.Builder builder = new Request.Builder()
                .url(url)
                .addHeader("Accept", "*/*")
                .addHeader("Accept-Language", "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7")
                .addHeader("Content-Type", "application/json")
                .addHeader("Origin", siteUrl)
                .addHeader("Referer", referer)
                .addHeader("Sec-Ch-Ua", SEC_CH_UA_MOBILE)
                .addHeader("Sec-Ch-Ua-Mobile", "?1")
                .addHeader("Sec-Ch-Ua-Platform", "\"Android\"")
                .addHeader("Sec-Fetch-Dest", "empty")
                .addHeader("Sec-Fetch-Mode", "cors")
                .addHeader("Sec-Fetch-Site", "cross-site");

        if (token != null && !token.isEmpty()) {
            builder.addHeader("Authorization", "Bearer " + token);
        }

        if (includeSiteId) {
            builder.addHeader("Site-Id", "5");
        }

        return builder
                .addHeader("X-Requested-With", "com.unixshells.devbrowser")
                .addHeader("User-Agent", USER_AGENT_MOBILE)
                .addHeader("Client-Time-Zone", "Europe/Moscow")
                .addHeader("Priority", "u=1, i");
    }

    public String getBearerToken() {
        try {
            TokenEntity token = resolveTokenEntity();
            if (token != null && token.getAccessToken() != null && !token.getAccessToken().trim().isEmpty()) {
                return stripBearerPrefix(token.getAccessToken());
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed to get token from database", e);
        }

        return "";
    }

    private static String stripBearerPrefix(String rawToken) {
        if (rawToken == null) return "";
        String trimmed = rawToken.trim();
        if (trimmed.toLowerCase(Locale.ROOT).startsWith("bearer ")) {
            return trimmed.substring(7).trim();
        }
        return trimmed;
    }

    public TokenEntity getValidUserTokenEntity() {
        TokenEntity token = resolveTokenEntity();
        if (token != null && token.getAccessToken() != null && !token.getAccessToken().trim().isEmpty()) {
            return token;
        }
        return null;
    }

    public boolean isAuthorized() {
        return getValidUserTokenEntity() != null;
    }

    public static String extractUserIdFromToken(String token) {
        if (token == null || token.trim().isEmpty()) return null;
        try {
            String[] parts = token.split("\\.");
            if (parts.length >= 2) {
                byte[] decoded = Base64.decode(parts[1], Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
                String jsonStr = new String(decoded, StandardCharsets.UTF_8);
                JSONObject json = new JSONObject(jsonStr);
                String[] directKeys = {"sub", "user_id", "id", "nameid", "uid"};
                for (String key : directKeys) {
                    if (json.has(key)) {
                        return json.optString(key);
                    }
                }
                if (json.has("user")) {
                    JSONObject uJson = json.optJSONObject("user");
                    if (uJson != null && uJson.has("id")) {
                        return uJson.optString("id");
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error extracting userId from token", e);
        }
        return null;
    }

    public String getCurrentUserId() {
        try {
            TokenEntity token = databaseManager.getToken();
            if (token != null) {
                if (token.getUserId() != null && !token.getUserId().trim().isEmpty()) {
                    return token.getUserId().trim();
                }
                if (token.getAccessToken() != null && !token.getAccessToken().trim().isEmpty()) {
                    String extracted = extractUserIdFromToken(token.getAccessToken());
                    if (extracted != null && !extracted.trim().isEmpty()) {
                        return extracted.trim();
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error getting current userId", e);
        }
        return null;
    }

    public Map<String, String> getVideoRequestHeaders() {
        String siteUrl = resolveSiteUrl();
        Map<String, String> snapshot = cachedVideoHeadersMap;
        if (snapshot != null && siteUrl.equals(cachedVideoHeadersToken)) {
            return snapshot;
        }

        Map<String, String> headers = new HashMap<>();
        headers.put("Referer", siteUrl + "/");
        headers.put("User-Agent", USER_AGENT_MOBILE);

        Map<String, String> unmodifiable = Collections.unmodifiableMap(headers);
        cachedVideoHeadersToken = siteUrl;
        cachedVideoHeadersMap = unmodifiable;
        return unmodifiable;
    }

    public static boolean isKodikStreamUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.contains("cdnlibs.org") || lower.contains("imglib.info") || lower.contains("animelib")) {
            return false;
        }
        return lower.contains("kodik")
                || lower.contains("aniqit")
                || lower.contains(":hls:")
                || lower.contains(".m3u8");
    }

    public static Map<String, String> buildKodikStreamHeaders() {
        return KODIK_STREAM_HEADERS_IMMUTABLE;
    }

    public Map<String, String> getVideoRequestHeadersForUrl(String url) {
        return isKodikStreamUrl(url) ? buildKodikStreamHeaders() : getVideoRequestHeaders();
    }

    public static String cleanUrlSegment(String raw) {
        if (raw == null) return "";
        String clean = raw.trim();
        int qIdx = clean.indexOf('?');
        if (qIdx >= 0) clean = clean.substring(0, qIdx);
        int hIdx = clean.indexOf('#');
        if (hIdx >= 0) clean = clean.substring(0, hIdx);
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        return clean.trim();
    }

    public static String extractAnimeId(String url) {
        if (url == null || url.trim().isEmpty()) return null;
        try {
            String cleanUrl = url.trim();
            int qIdx = cleanUrl.indexOf('?');
            if (qIdx >= 0) cleanUrl = cleanUrl.substring(0, qIdx);
            int hIdx = cleanUrl.indexOf('#');
            if (hIdx >= 0) cleanUrl = cleanUrl.substring(0, hIdx);

            String[] parts = cleanUrl.split("/");
            for (String part : parts) {
                if (part.contains("--")) {
                    String[] subParts = part.split("--");
                    if (subParts.length > 0 && subParts[0].matches("\\d+")) {
                        return subParts[0];
                    }
                    return cleanUrlSegment(part);
                }
            }
            for (String part : parts) {
                if (part.matches("\\d+")) {
                    return part;
                }
            }
            String identifier = VideoUrlHelper.extractAnimeIdentifier(cleanUrl);
            if (identifier != null) {
                String numericId = VideoUrlHelper.extractAnimeId(identifier);
                if (numericId != null) return numericId;
                return cleanUrlSegment(identifier);
            }
        } catch (Exception e) {
            Log.e(TAG, "Error extracting anime_id from URL: " + url, e);
        }
        return null;
    }

    public static String extractMediaSlugFromUrl(String animeUrl) {
        if (animeUrl == null || animeUrl.isEmpty()) {
            return null;
        }
        try {
            Matcher matcher = MEDIA_SLUG_PATTERN.matcher(animeUrl);
            if (matcher.find()) {
                return matcher.group(1);
            }
            if (!animeUrl.contains("/")) {
                return cleanUrlSegment(animeUrl);
            }
            String[] parts = animeUrl.split("/");
            for (String part : parts) {
                if (part.contains("--")) {
                    return cleanUrlSegment(part);
                }
            }
            return null;
        } catch (Exception e) {
            Log.e(TAG, "Error extracting media slug from URL: " + animeUrl, e);
            return null;
        }
    }

    public static String extractAnimeSlug(String url) {
        if (url == null || url.isEmpty()) return null;
        String mediaSlug = extractMediaSlugFromUrl(url);
        return (mediaSlug != null && !mediaSlug.isEmpty()) ? cleanUrlSegment(mediaSlug) : null;
    }

    public static long extractShikimoriId(String shikimoriHref) {
        if (shikimoriHref == null || shikimoriHref.trim().isEmpty()) {
            return -1;
        }
        String href = shikimoriHref.trim();
        Matcher matcher = SHIKIMORI_ANIME_ID_PATTERN.matcher(href);
        if (matcher.find()) {
            try {
                return Long.parseLong(matcher.group(1));
            } catch (Exception ignored) {}
        }
        Matcher digitsMatcher = DIGITS_PATTERN.matcher(href);
        if (digitsMatcher.find()) {
            try {
                return Long.parseLong(digitsMatcher.group(1));
            } catch (Exception ignored) {}
        }
        return -1;
    }

    public static String formatTimecode(long milliseconds) {
        if (milliseconds < 0) {
            return "00:00";
        }
        long totalSeconds = milliseconds / 1000;
        long minutes = totalSeconds / 60;
        long seconds = totalSeconds % 60;
        return String.format(Locale.US, "%02d:%02d", minutes, seconds);
    }

    public String extractServerErrorMessage(String responseBody, int responseCode) {
        if (responseBody != null && !responseBody.trim().isEmpty()) {
            String trimmed = responseBody.trim();
            if (trimmed.startsWith("<!DOCTYPE") || trimmed.startsWith("<html")) {
                return "Ошибка сервера (" + responseCode + ")";
            }
            try {
                JsonObject errObj = gson.fromJson(trimmed, JsonObject.class);
                if (errObj != null) {
                    // 1. data.toast.message
                    if (errObj.has("data") && errObj.get("data").isJsonObject()) {
                        JsonObject dataObj = errObj.getAsJsonObject("data");
                        String toastMsg = extractToastMessage(dataObj);
                        if (toastMsg != null) return toastMsg;
                    }
                    // 2. toast.message на верхнем уровне
                    String topToastMsg = extractToastMessage(errObj);
                    if (topToastMsg != null) return topToastMsg;

                    // 3. Валидационные ошибки по полям
                    List<String> fieldErrors = new ArrayList<>();
                    if (errObj.has("data") && errObj.get("data").isJsonObject()) {
                        extractFieldErrorsFromObject(errObj.getAsJsonObject("data"), fieldErrors);
                    }
                    if (errObj.has("errors") && errObj.get("errors").isJsonObject()) {
                        extractFieldErrorsFromObject(errObj.getAsJsonObject("errors"), fieldErrors);
                    }
                    if (!fieldErrors.isEmpty()) {
                        return String.join("\n", fieldErrors);
                    }

                    // 4. message и errors
                    String serverMsg = "";
                    if (errObj.has("message") && !errObj.get("message").isJsonNull()) {
                        serverMsg = errObj.get("message").getAsString();
                    }
                    if (errObj.has("errors") && !errObj.get("errors").isJsonNull()) {
                        String errorsStr = errObj.get("errors").toString();
                        if (!serverMsg.contains(errorsStr)) {
                            serverMsg += (serverMsg.isEmpty() ? "" : " | ") + errorsStr;
                        }
                    }
                    if (!serverMsg.isEmpty()) {
                        return serverMsg;
                    }
                }
            } catch (Exception ignored) {
                return trimmed;
            }
        }
        return "Ошибка (" + responseCode + ")";
    }

    private static String extractToastMessage(JsonObject parent) {
        if (parent != null && parent.has("toast") && parent.get("toast").isJsonObject()) {
            JsonObject toastObj = parent.getAsJsonObject("toast");
            if (toastObj.has("message") && !toastObj.get("message").isJsonNull()) {
                String msg = toastObj.get("message").getAsString();
                if (msg != null && !msg.trim().isEmpty()) {
                    return msg;
                }
            }
        }
        return null;
    }

    private static void extractFieldErrorsFromObject(JsonObject container, List<String> resultList) {
        if (container == null) return;
        for (Map.Entry<String, JsonElement> entry : container.entrySet()) {
            if ("toast".equals(entry.getKey())) continue;
            JsonElement val = entry.getValue();
            if (val != null && val.isJsonArray()) {
                JsonArray arr = val.getAsJsonArray();
                for (JsonElement item : arr) {
                    if (item != null && item.isJsonPrimitive()) {
                        String s = item.getAsString();
                        if (s != null && !s.trim().isEmpty() && !resultList.contains(s.trim())) {
                            resultList.add(s.trim());
                        }
                    }
                }
            } else if (val != null && val.isJsonPrimitive()) {
                String s = val.getAsString();
                if (s != null && !s.trim().isEmpty() && !resultList.contains(s.trim())) {
                    resultList.add(s.trim());
                }
            }
        }
    }

    public void safeExecute(Runnable task) {
        try {
            if (executor != null && !executor.isShutdown()) {
                executor.execute(task);
            } else {
                Log.w(TAG, "Executor is shutdown, skipping task execution");
            }
        } catch (Exception e) {
            Log.e(TAG, "Error executing task", e);
        }
    }

    public void safeRunOnUiThread(Runnable runnable) {
        if (runnable == null || isShutdown.get()) return;
        try {
            if (hostActivityRef != null) {
                Activity activity = hostActivityRef.get();
                if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    runnable.run();
                } else {
                    activity.runOnUiThread(() -> {
                        if (!isShutdown.get() && !activity.isFinishing() && !activity.isDestroyed()) {
                            runnable.run();
                        }
                    });
                }
                return;
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                runnable.run();
                return;
            }
            mainHandler.post(() -> {
                if (!isShutdown.get()) {
                    runnable.run();
                }
            });
        } catch (Exception e) {
            Log.e(TAG, "Error calling UI thread callback", e);
        }
    }

    @FunctionalInterface
    public interface CachedResponseHandler<T> {
        T parseAndCache(String responseBody) throws Exception;
    }

    /**
     * Лёгкий токен отмены для сетевых запросов (немедленно отменяет OkHttp Call и подавляет колбэк).
     */
    public static final class RequestHandle {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private volatile Call call;
        private volatile Runnable detachAction;

        public void attachCall(Call call) {
            this.call = call;
            if (cancelled.get() && call != null) {
                try {
                    call.cancel();
                } catch (Exception ignored) {}
            }
        }

        public void setDetachAction(Runnable action) {
            this.detachAction = action;
            if (cancelled.get() && action != null) {
                try {
                    action.run();
                } catch (Exception ignored) {}
            }
        }

        public boolean isCancelled() {
            return cancelled.get();
        }

        public void cancel() {
            if (cancelled.compareAndSet(false, true)) {
                Runnable detach = this.detachAction;
                if (detach != null) {
                    try {
                        detach.run();
                    } catch (Exception ignored) {}
                } else {
                    Call c = this.call;
                    if (c != null) {
                        try {
                            c.cancel();
                        } catch (Exception ignored) {}
                    }
                }
            }
        }
    }

    /**
     * Общий асинхронный GET-исполнитель для кэшируемых API-вызовов с дедупликацией in-flight
     * запросов через {@link ApiCacheManager.RequestCache} и fallback на устаревший кэш при HTTP 429.
     */
    public <K, T> void executeCachedGet(
            ApiCacheManager.RequestCache<K, T> cache,
            K requestKey,
            K staleFallbackKey,
            String apiUrl,
            boolean includeSiteId,
            boolean forceRefresh,
            ApiCacheManager.CallbackNotifier<T> notifier,
            String networkErrorPrefix,
            String httpErrorPrefix,
            String invalidFormatError,
            CachedResponseHandler<T> responseHandler) {
        executeCachedGetWithHandle(
                cache,
                requestKey,
                staleFallbackKey,
                apiUrl,
                includeSiteId,
                forceRefresh,
                notifier,
                networkErrorPrefix,
                httpErrorPrefix,
                invalidFormatError,
                responseHandler
        );
    }

    public <K, T> RequestHandle executeCachedGetWithHandle(
            ApiCacheManager.RequestCache<K, T> cache,
            K requestKey,
            K staleFallbackKey,
            String apiUrl,
            boolean includeSiteId,
            boolean forceRefresh,
            ApiCacheManager.CallbackNotifier<T> notifier,
            String networkErrorPrefix,
            String httpErrorPrefix,
            String invalidFormatError,
            CachedResponseHandler<T> responseHandler) {
        final RequestHandle handle = new RequestHandle();
        final ApiCacheManager.CallbackNotifier<T> guardedNotifier = new ApiCacheManager.CallbackNotifier<T>() {
            @Override
            public void onSuccess(T data) {
                if (!handle.isCancelled() && notifier != null) {
                    notifier.onSuccess(data);
                }
            }

            @Override
            public void onError(String error) {
                if (!handle.isCancelled() && notifier != null) {
                    notifier.onError(error);
                }
            }
        };

        ApiCacheManager.RequestCache.GetOrRegisterResult<T> regResult = cache.getOrRegister(
                requestKey,
                staleFallbackKey,
                1500L,
                forceRefresh,
                guardedNotifier
        );
        if (regResult.hasCachedValue) {
            guardedNotifier.onSuccess(regResult.cachedValue);
            return handle;
        }
        boolean shouldStartCall = regResult.shouldStartCall;
        handle.setDetachAction(() -> {
            Call callToCancel = cache.detachPendingNotifierAndGetCall(requestKey, guardedNotifier);
            if (callToCancel != null) {
                try {
                    callToCancel.cancel();
                } catch (Exception ignored) {}
            }
        });

        if (!shouldStartCall) {
            return handle;
        }

        safeExecute(() -> {
            if (!cache.hasPendingNotifiers(requestKey)) {
                return;
            }
            try {
                Request.Builder reqBuilder = buildApiRequest(apiUrl, includeSiteId);
                if (forceRefresh) {
                    reqBuilder.header("Cache-Control", "no-cache, no-store, max-age=0");
                    reqBuilder.header("Pragma", "no-cache");
                }
                Request request = reqBuilder.build();
                Call call = httpClient.newCall(request);
                if (!cache.attachPendingCall(requestKey, call)) {
                    try {
                        call.cancel();
                    } catch (Exception ignored) {}
                    return;
                }

                call.enqueue(new Callback() {
                    @Override
                    public void onFailure(@NonNull Call call, @NonNull IOException e) {
                        if (call.isCanceled()) {
                            cache.dispatchError(requestKey, "Запрос отменён");
                            return;
                        }
                        cache.dispatchError(requestKey, networkErrorPrefix + e.getMessage());
                    }

                    @Override
                    public void onResponse(@NonNull Call call, @NonNull Response response) {
                        try (response) {
                            if (call.isCanceled()) {
                                cache.dispatchError(requestKey, "Запрос отменён");
                                return;
                            }
                            if (response.isSuccessful() && response.body() != null) {
                                String responseBody = response.body().string();
                                if (call.isCanceled()) {
                                    cache.dispatchError(requestKey, "Запрос отменён");
                                    return;
                                }
                                T parsed = responseHandler.parseAndCache(responseBody);
                                if (parsed != null) {
                                    cache.dispatchSuccess(requestKey, parsed);
                                } else {
                                    cache.dispatchError(requestKey, invalidFormatError);
                                }
                            } else {
                                T stale = staleFallbackKey != null ? cache.getStale(staleFallbackKey) : null;
                                if (response.code() == 429 && stale != null) {
                                    Log.w(TAG, "HTTP 429 for key=" + staleFallbackKey + " — using stale cached data");
                                    cache.dispatchSuccess(requestKey, stale);
                                } else {
                                    cache.dispatchError(requestKey, httpErrorPrefix + response.code());
                                }
                            }
                        } catch (Exception ex) {
                            if (call.isCanceled()) {
                                cache.dispatchError(requestKey, "Запрос отменён");
                                return;
                            }
                            Log.e(TAG, "Error processing cached GET response for " + apiUrl, ex);
                            cache.dispatchError(requestKey, "Ошибка обработки: " + ex.getMessage());
                        }
                    }
                });
            } catch (Exception e) {
                Log.e(TAG, "Error executing cached GET for " + apiUrl, e);
                cache.dispatchError(requestKey, "Ошибка запроса: " + e.getMessage());
            }
        });

        return handle;
    }

    public void shutdown() {
        // Shared daemon executors and DatabaseManager singleton stay alive across callers.
        isShutdown.set(true);
        if (hostActivityRef != null) {
            hostActivityRef.clear();
        }
        mainHandler.removeCallbacksAndMessages(null);
    }
}
