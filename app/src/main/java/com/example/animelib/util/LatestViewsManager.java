package com.example.animelib.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import android.webkit.WebView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.animelib.api.ApiCacheManager;
import com.example.animelib.api.ApiService;
import com.example.animelib.managers.OfflineSyncManager;
import com.example.animelib.models.AnimeInfoResponse;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class LatestViewsManager {
    private static final String TAG = "LatestViewsManager";
    private static final String PREF_NAME = "latest_views_pref";
    private static final String KEY_LATEST_VIEWS = "latest_views_json";
    private static final String KEY_MEDIA_CACHE = "media_metadata_cache_json";
    private static final int MAX_LATEST_VIEWS = 50;
    private static final int MAX_MEDIA_CACHE = 200;

    public interface AnimeInfoFetcher {
        @Nullable
        AnimeInfoResponse.Data fetchAnimeInfoSync(@NonNull String animeIdOrSlug);
    }

    private static String cachedJson = null;
    private static JsonArray cachedMediaMetadata = null;
    private static volatile WeakReference<WebView> lastAttachedWebViewRef = null;

    private static final ExecutorService ENRICH_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "latest-views-enricher");
        t.setDaemon(true);
        return t;
    });
    private static final Set<String> IN_FLIGHT_IDENTIFIERS = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean IS_ENRICHING = new AtomicBoolean(false);

    /**
     * Сохраняет или обновляет объект аниме в latest-views.
     * Если аниме уже есть в списке (совпадение по media.id, числовому ID из slug или slug_url),
     * существующие полные метаданные (постер, названия, канонический slug_url) бережно сохраняются.
     */
    public static synchronized void saveLatestView(Context context, JsonObject newEntry) {
        if (context == null || newEntry == null) return;
        try {
            Context appCtx = context.getApplicationContext();
            JsonObject preparedEntry = newEntry.deepCopy();
            JsonObject incomingMedia = getMediaObject(preparedEntry);
            if (incomingMedia != null) {
                if (hasValidCover(incomingMedia)) {
                    cacheMediaObjectInternal(appCtx, incomingMedia);
                } else {
                    JsonObject cachedMedia = findCachedMediaInternal(appCtx, incomingMedia);
                    if (cachedMedia != null) {
                        preparedEntry.add("media", mergeMediaObjects(incomingMedia, cachedMedia));
                    }
                }
            }

            SharedPreferences prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            String existingJson = prefs.getString(KEY_LATEST_VIEWS, "[]");
            JsonArray currentArray = parseJsonArraySafe(existingJson);

            JsonArray updatedArray = mergeIntoLatestViewsArray(currentArray, preparedEntry, MAX_LATEST_VIEWS);
            if (updatedArray.size() > 0 && updatedArray.get(0).isJsonObject()) {
                JsonObject savedTopMedia = getMediaObject(updatedArray.get(0).getAsJsonObject());
                if (hasValidCover(savedTopMedia)) {
                    cacheMediaObjectInternal(appCtx, savedTopMedia);
                }
            }

            String updatedJson = updatedArray.toString();
            prefs.edit().putString(KEY_LATEST_VIEWS, updatedJson).apply();
            cachedJson = updatedJson;

            pushToLastAttachedWebViewIfPossible(updatedJson);
            safeLogDebug("Saved latest-view entry successfully. Total items in list: " + updatedArray.size());
        } catch (Exception e) {
            safeLogError("Failed to save latest view", e);
        }
    }

    /**
     * Обновляет локальное хранилище из JavaScript (если сайт сам изменил latest-views).
     * Если сайт прислал запись со старыми/неполными данными для уже обогащённого тайтла,
     * сохранённые полные поля media не затираются (при этом удаление пользователем на сайте уважается).
     */
    public static synchronized void updateFromJS(Context context, String jsonFromJS) {
        if (context == null || jsonFromJS == null || jsonFromJS.trim().isEmpty() || "null".equals(jsonFromJS)) {
            return;
        }
        try {
            Context appCtx = context.getApplicationContext();
            String trimmed = jsonFromJS.trim();
            SharedPreferences prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            JsonArray existingArray = parseJsonArraySafe(prefs.getString(KEY_LATEST_VIEWS, "[]"));
            JsonArray jsArray = parseJsonArraySafe(trimmed);

            String finalJson;
            if ("[]".equals(trimmed)) {
                finalJson = "[]";
            } else {
                JsonArray merged = mergeArrayFromJs(existingArray, jsArray, MAX_LATEST_VIEWS);
                for (int i = 0; i < merged.size(); i++) {
                    JsonElement el = merged.get(i);
                    if (el == null || !el.isJsonObject()) continue;
                    JsonObject entry = el.getAsJsonObject();
                    JsonObject media = getMediaObject(entry);
                    if (media == null) continue;
                    if (hasValidCover(media)) {
                        cacheMediaObjectInternal(appCtx, media);
                    } else {
                        JsonObject cachedMedia = findCachedMediaInternal(appCtx, media);
                        if (cachedMedia != null) {
                            entry.add("media", mergeMediaObjects(media, cachedMedia));
                        }
                    }
                }
                finalJson = merged.toString();
            }

            prefs.edit().putString(KEY_LATEST_VIEWS, finalJson).apply();
            cachedJson = finalJson;
            safeLogDebug("Updated latest-views from JS");
        } catch (Exception e) {
            safeLogError("Failed to update latest-views from JS", e);
        }
    }

    // ==================== Persistent Remote Media/Cover Cache ====================

    public static synchronized void cacheMediaObject(@Nullable Context context, @Nullable JsonObject media) {
        if (context == null || media == null) return;
        cacheMediaObjectInternal(context.getApplicationContext(), media);
    }

    public static void cacheMediaFromAnimeInfo(@Nullable Context context, @Nullable AnimeInfoResponse.Data data) {
        if (context == null || data == null) return;
        JsonObject media = buildMediaObjectFromAnimeInfo(data);
        if (hasValidCover(media)) {
            cacheMediaObject(context, media);
        }
    }

    public static void cacheMediaFromAnimeJson(@Nullable Context context,
                                               @Nullable String animeIdOrSlug,
                                               @Nullable JsonObject rawData) {
        if (context == null || rawData == null) return;
        JsonObject media = buildMediaObjectFromAnimeJson(animeIdOrSlug, rawData);
        if (media != null && hasValidCover(media)) {
            cacheMediaObject(context, media);
        }
    }

    public static void cacheMediaFromPosterUrl(@Nullable Context context,
                                               @Nullable String animeIdOrSlug,
                                               @Nullable String title,
                                               @Nullable String remotePosterUrl) {
        if (context == null || !isValidRemoteCoverUrl(remotePosterUrl)) return;
        JsonObject media = buildMediaObjectFromPosterUrl(animeIdOrSlug, title, remotePosterUrl);
        if (media != null && hasValidCover(media)) {
            cacheMediaObject(context, media);
        }
    }

    @Nullable
    public static synchronized JsonObject findCachedMedia(@Nullable Context context, String... identifiers) {
        if (identifiers == null || identifiers.length == 0) return null;
        JsonObject probe = buildProbeMediaFromIdentifiers(identifiers);
        if (probe == null) return null;
        Context appCtx = context != null ? context.getApplicationContext() : null;
        return findCachedMediaInternal(appCtx, probe);
    }

    public static boolean hasCachedRemoteCover(@Nullable Context context, String... identifiers) {
        return hasValidCover(findCachedMedia(context, identifiers));
    }

    private static JsonArray getMediaCacheArrayLocked(@NonNull Context appCtx) {
        if (cachedMediaMetadata == null) {
            SharedPreferences prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            cachedMediaMetadata = parseJsonArraySafe(prefs.getString(KEY_MEDIA_CACHE, "[]"));
        }
        return cachedMediaMetadata;
    }

    private static void cacheMediaObjectInternal(@NonNull Context appCtx, @Nullable JsonObject media) {
        if (media == null || !hasValidCover(media)) return;
        if (extractNumericId(media) <= 0 && isGenericOrEmptySlug(getString(media, "slug_url"))
                && isGenericOrEmptySlug(getString(media, "slug"))) {
            return;
        }
        try {
            JsonArray cache = getMediaCacheArrayLocked(appCtx);
            JsonObject probeWrapper = wrapMedia(media);
            JsonObject matchedExisting = null;
            JsonArray remaining = new JsonArray();

            for (int i = 0; i < cache.size(); i++) {
                JsonElement el = cache.get(i);
                if (el == null || !el.isJsonObject()) continue;
                JsonObject existing = el.getAsJsonObject();
                if (isSameMediaEntry(probeWrapper, wrapMedia(existing))) {
                    matchedExisting = matchedExisting == null
                            ? existing
                            : mergeMediaObjects(matchedExisting, existing);
                } else {
                    remaining.add(existing);
                }
            }

            JsonObject mergedMedia = mergeMediaObjects(media, matchedExisting);
            if (!hasValidCover(mergedMedia)) return;

            JsonArray updated = new JsonArray();
            updated.add(mergedMedia);
            for (int i = 0; i < remaining.size() && updated.size() < MAX_MEDIA_CACHE; i++) {
                updated.add(remaining.get(i));
            }
            cachedMediaMetadata = updated;
            SharedPreferences prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            prefs.edit().putString(KEY_MEDIA_CACHE, updated.toString()).apply();
        } catch (Exception e) {
            safeLogError("Failed to persist media metadata cache", e);
        }
    }

    @Nullable
    private static JsonObject findCachedMediaInternal(@Nullable Context appCtx, @Nullable JsonObject probeMedia) {
        if (probeMedia == null) return null;

        // 1. Сначала пробуем RAM-кэш AnimeInfoResponse (если открывали онлайн в этой сессии)
        AnimeInfoResponse.Data ramData = findCachedAnimeInfoData(probeMedia);
        JsonObject ramMedia = ramData != null ? buildMediaObjectFromAnimeInfo(ramData) : null;

        // 2. Затем пробуем постоянный кэш метаданных в SharedPreferences (переживает перезапуск и офлайн)
        JsonObject diskMedia = null;
        if (appCtx != null) {
            JsonArray cache = getMediaCacheArrayLocked(appCtx);
            JsonObject probeWrapper = wrapMedia(probeMedia);
            for (int i = 0; i < cache.size(); i++) {
                JsonElement el = cache.get(i);
                if (el == null || !el.isJsonObject()) continue;
                JsonObject candidate = el.getAsJsonObject();
                if (isSameMediaEntry(probeWrapper, wrapMedia(candidate))) {
                    diskMedia = candidate.deepCopy();
                    break;
                }
            }
        }

        if (ramMedia != null && diskMedia != null) {
            return mergeMediaObjects(ramMedia, diskMedia);
        }
        if (ramMedia != null) return ramMedia;
        return diskMedia;
    }

    @Nullable
    private static JsonObject buildProbeMediaFromIdentifiers(String... identifiers) {
        if (identifiers == null) return null;
        JsonObject probe = new JsonObject();
        int numericId = 0;
        String slugUrl = "";
        String slug = "";
        for (String raw : identifiers) {
            if (raw == null) continue;
            String val = raw.trim();
            if (val.isEmpty()) continue;
            if (numericId <= 0) {
                String extracted = OfflineSyncManager.extractNumericAnimeId(val);
                if (extracted != null) {
                    try { numericId = Integer.parseInt(extracted); } catch (NumberFormatException ignored) {}
                }
            }
            if (isCanonicalSlugUrl(val)) {
                slugUrl = val;
                slug = extractSlugSuffix(val);
            } else if (slugUrl.isEmpty() && !isGenericOrEmptySlug(val)) {
                slugUrl = val;
            }
            if (slug.isEmpty() && !isGenericOrEmptySlug(val) && !val.matches("^\\d+$")) {
                slug = extractSlugSuffix(val);
            }
        }
        if (numericId <= 0 && slugUrl.isEmpty() && slug.isEmpty()) {
            return null;
        }
        if (numericId > 0) probe.addProperty("id", numericId);
        if (!slugUrl.isEmpty()) probe.addProperty("slug_url", slugUrl);
        if (!slug.isEmpty()) probe.addProperty("slug", slug);
        return probe;
    }

    private static JsonObject wrapMedia(@NonNull JsonObject media) {
        JsonObject wrapper = new JsonObject();
        wrapper.add("media", media);
        return wrapper;
    }

    /**
     * Возвращает сохранённую строку JSON массива latest-views
     */
    public static synchronized String getLatestViewsJson(Context context) {
        if (cachedJson != null) return cachedJson;
        if (context == null) return "[]";
        SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        cachedJson = prefs.getString(KEY_LATEST_VIEWS, "[]");
        return cachedJson;
    }

    /**
     * Проверяет, есть ли в latest-views записи без постера, канонического slug_url или названия.
     */
    public static synchronized boolean hasIncompleteEntries(@Nullable Context context) {
        if (context == null) return false;
        JsonArray array = parseJsonArraySafe(getLatestViewsJson(context));
        for (int i = 0; i < array.size(); i++) {
            JsonElement el = array.get(i);
            if (el != null && el.isJsonObject()) {
                JsonObject obj = el.getAsJsonObject();
                JsonObject media = getMediaObject(obj);
                if (isIncompleteMedia(media) && resolveEnrichmentIdentifier(media) != null) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Внедряет объект latest-views в localStorage сайта в WebView.
     * Если среди сохранённых записей есть неполные (например, после офлайн-просмотра),
     * дополнительно запускает фоновое дообогащение через кэш/API и повторно синхронизирует WebView.
     */
    public static void injectLatestViewsToWebView(WebView webView) {
        injectLatestViewsToWebViewInternal(webView, true);
    }

    private static void injectLatestViewsToWebViewInternal(@Nullable WebView webView, boolean allowBackgroundEnrich) {
        if (webView == null) return;
        lastAttachedWebViewRef = new WeakReference<>(webView);
        String currentUrl = webView.getUrl();
        if (!isAnimeLibUrl(currentUrl)) {
            safeLogDebug("Skipping latest-views injection for non-animelib domain page: " + currentUrl);
            return;
        }
        final Context appContext = webView.getContext().getApplicationContext();

        // Быстро применяем кэш AnimeInfo и постоянный кэш обложек, чтобы не отправлять в WebView пустышку
        enrichFromCacheOnly(appContext);

        final String latestViewsJson = getLatestViewsJson(appContext);
        if (latestViewsJson != null && !latestViewsJson.isEmpty()
                && !"[]".equals(latestViewsJson) && !"null".equals(latestViewsJson)) {
            postLatestViewsToWebView(webView, latestViewsJson);
        }

        if (allowBackgroundEnrich && (hasIncompleteEntries(appContext) || IS_ENRICHING.get())) {
            enrichIncompleteLatestViewsAsync(appContext, webView, latestViewsJson);
        }
    }

    private static boolean isAnimeLibUrl(@Nullable String url) {
        if (url == null || url.isEmpty()) return true;
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.contains("animelib") || lower.contains("anilib");
    }

    private static void postLatestViewsToWebView(@NonNull WebView webView, @NonNull String latestViewsJson) {
        webView.post(() -> {
            try {
                if (!webView.isAttachedToWindow()) return;
                String liveUrl = webView.getUrl();
                if (!isAnimeLibUrl(liveUrl)) return;
                String jsScript = buildWebViewMergeScript(latestViewsJson);
                webView.evaluateJavascript(jsScript, null);
            } catch (Exception e) {
                safeLogError("Error injecting latest-views into WebView", e);
            }
        });
    }

    private static void pushToLastAttachedWebViewIfPossible(@Nullable String latestViewsJson) {
        if (latestViewsJson == null || latestViewsJson.isEmpty()
                || "[]".equals(latestViewsJson) || "null".equals(latestViewsJson)) {
            return;
        }
        WeakReference<WebView> ref = lastAttachedWebViewRef;
        WebView target = ref != null ? ref.get() : null;
        if (target != null && target.isAttachedToWindow()) {
            postLatestViewsToWebView(target, latestViewsJson);
        }
    }

    public static void enrichIncompleteLatestViewsAsync(@Nullable Context context, @Nullable WebView webViewToRefresh) {
        enrichIncompleteLatestViewsAsync(context, webViewToRefresh, null);
    }

    private static void enrichIncompleteLatestViewsAsync(@Nullable Context context,
                                                         @Nullable WebView webViewToRefresh,
                                                         @Nullable String previouslyInjectedJson) {
        if (context == null) return;
        final Context appContext = context.getApplicationContext();
        if (webViewToRefresh != null) {
            lastAttachedWebViewRef = new WeakReference<>(webViewToRefresh);
        }
        final WeakReference<WebView> explicitWebViewRef = webViewToRefresh != null
                ? new WeakReference<>(webViewToRefresh)
                : null;
        ENRICH_EXECUTOR.execute(() -> {
            boolean updated = enrichIncompleteLatestViewsSync(appContext);
            String latestNow = getLatestViewsJson(appContext);
            boolean changedSinceInject = previouslyInjectedJson != null
                    && latestNow != null
                    && !latestNow.equals(previouslyInjectedJson);
            if (!updated && !changedSinceInject) {
                return;
            }
            WebView target = explicitWebViewRef != null ? explicitWebViewRef.get() : null;
            if (target == null) {
                WeakReference<WebView> fallbackRef = lastAttachedWebViewRef;
                target = fallbackRef != null ? fallbackRef.get() : null;
            }
            if (target != null && target.isAttachedToWindow() && latestNow != null
                    && !latestNow.isEmpty() && !"[]".equals(latestNow) && !"null".equals(latestNow)) {
                postLatestViewsToWebView(target, latestNow);
            }
        });
    }

    public static boolean enrichIncompleteLatestViewsSync(@Nullable Context context) {
        if (context == null) return false;
        final Context appContext = context.getApplicationContext();
        if (!IS_ENRICHING.compareAndSet(false, true)) {
            return false;
        }
        try {
            // 1. Всегда сначала пробуем обогатить из in-memory кэша (работает даже без сети)
            boolean updated = enrichFromCacheOnly(appContext);

            // 2. Если остались неполные записи и сеть доступна — подтягиваем полную карточку тайтла с API
            if (hasIncompleteEntries(appContext) && OfflineSyncManager.isNetworkAvailable(appContext)) {
                ApiService apiService = new ApiService(appContext);
                try {
                    boolean remoteUpdated = enrichIncompleteEntriesWithFetcher(
                            appContext,
                            animeIdOrSlug -> {
                                ApiService.AnimeInfoSyncResult res = apiService.fetchAnimeInfoSync(animeIdOrSlug);
                                if (res != null && res.success && res.response != null) {
                                    return res.response.getData();
                                }
                                return null;
                            }
                    );
                    updated = updated || remoteUpdated;
                } finally {
                    apiService.shutdown();
                }
            }
            return updated;
        } catch (Exception e) {
            safeLogError("Error enriching incomplete latest-views", e);
            return false;
        } finally {
            IS_ENRICHING.set(false);
        }
    }

    private static synchronized boolean enrichFromCacheOnly(@NonNull Context appContext) {
        String existingJson = getLatestViewsJson(appContext);
        JsonArray array = parseJsonArraySafe(existingJson);
        boolean changed = false;

        for (int i = 0; i < array.size(); i++) {
            JsonElement el = array.get(i);
            if (el == null || !el.isJsonObject()) continue;
            JsonObject entry = el.getAsJsonObject();
            JsonObject media = getMediaObject(entry);
            if (!isIncompleteMedia(media)) continue;

            JsonObject richMedia = findCachedMediaInternal(appContext, media);
            if (richMedia != null) {
                JsonObject merged = mergeMediaObjects(richMedia, media);
                if (!merged.equals(media)) {
                    entry.add("media", merged);
                    changed = true;
                }
            }
        }

        if (changed) {
            String updatedJson = array.toString();
            SharedPreferences prefs = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            prefs.edit().putString(KEY_LATEST_VIEWS, updatedJson).apply();
            cachedJson = updatedJson;
            safeLogDebug("Enriched incomplete latest-views entry from cached media metadata");
        }
        return changed;
    }

    public static boolean enrichIncompleteEntriesWithFetcher(@NonNull Context context,
                                                             @NonNull AnimeInfoFetcher fetcher) {
        final Context appContext = context.getApplicationContext();
        JsonArray snapshot;
        synchronized (LatestViewsManager.class) {
            snapshot = parseJsonArraySafe(getLatestViewsJson(appContext));
        }
        if (snapshot.size() == 0) return false;

        boolean anyUpdated = false;
        for (int i = 0; i < snapshot.size(); i++) {
            JsonElement el = snapshot.get(i);
            if (el == null || !el.isJsonObject()) continue;
            JsonObject entry = el.getAsJsonObject();
            JsonObject media = getMediaObject(entry);
            if (!isIncompleteMedia(media)) continue;

            String identifier = resolveEnrichmentIdentifier(media);
            if (identifier == null) continue;
            String flightKey = identifier.toLowerCase(Locale.ROOT);
            if (!IN_FLIGHT_IDENTIFIERS.add(flightKey)) {
                continue;
            }
            try {
                AnimeInfoResponse.Data data = fetcher.fetchAnimeInfoSync(identifier);
                if (data != null) {
                    JsonObject richMedia = buildMediaObjectFromAnimeInfo(data);
                    synchronized (LatestViewsManager.class) {
                        if (hasValidCover(richMedia)) {
                            cacheMediaObjectInternal(appContext, richMedia);
                        }
                        SharedPreferences prefs = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
                        JsonArray current = parseJsonArraySafe(prefs.getString(KEY_LATEST_VIEWS, "[]"));
                        boolean patched = applyEnrichedMediaToArray(current, media, richMedia);
                        if (patched) {
                            String updatedJson = current.toString();
                            prefs.edit().putString(KEY_LATEST_VIEWS, updatedJson).apply();
                            cachedJson = updatedJson;
                            anyUpdated = true;
                            safeLogDebug("Enriched latest-views entry from API for identifier=" + identifier);
                        }
                    }
                }
            } catch (Exception e) {
                safeLogError("Failed to fetch AnimeInfo for latest-views enrichment: " + identifier, e);
            } finally {
                IN_FLIGHT_IDENTIFIERS.remove(flightKey);
            }
        }
        return anyUpdated;
    }

    // ==================== Pure Testable Helpers ====================

    public static JsonArray mergeIntoLatestViewsArray(@Nullable JsonArray existingArray,
                                                      @NonNull JsonObject newEntry,
                                                      int maxItems) {
        JsonArray source = existingArray != null ? existingArray : new JsonArray();
        JsonObject candidate = newEntry.deepCopy();
        JsonObject matchedExisting = null;
        JsonArray remaining = new JsonArray();

        for (int i = 0; i < source.size(); i++) {
            JsonElement el = source.get(i);
            if (el == null || !el.isJsonObject()) continue;
            JsonObject existing = el.getAsJsonObject();
            if (isSameMediaEntry(candidate, existing)) {
                if (matchedExisting == null) {
                    matchedExisting = existing;
                } else {
                    // Если ранее накопились дубли — сливаем их тоже, не теряя обложку/название
                    matchedExisting = mergeEntries(matchedExisting, existing);
                }
            } else {
                remaining.add(existing);
            }
        }

        JsonObject finalEntry = matchedExisting != null
                ? mergeEntries(candidate, matchedExisting)
                : normalizeSingleEntry(candidate);

        JsonArray updatedArray = new JsonArray();
        updatedArray.add(finalEntry);
        int limit = maxItems > 0 ? maxItems : MAX_LATEST_VIEWS;
        for (int i = 0; i < remaining.size() && updatedArray.size() < limit; i++) {
            updatedArray.add(remaining.get(i));
        }
        return updatedArray;
    }

    public static JsonArray mergeArrayFromJs(@Nullable JsonArray existingArray,
                                             @Nullable JsonArray jsArray,
                                             int maxItems) {
        JsonArray srcJs = jsArray != null ? jsArray : new JsonArray();
        JsonArray srcExisting = existingArray != null ? existingArray : new JsonArray();
        JsonArray result = new JsonArray();
        int limit = maxItems > 0 ? maxItems : MAX_LATEST_VIEWS;

        for (int i = 0; i < srcJs.size() && result.size() < limit; i++) {
            JsonElement el = srcJs.get(i);
            if (el == null || !el.isJsonObject()) continue;
            JsonObject jsItem = el.getAsJsonObject();

            JsonObject matchedExisting = null;
            for (int j = 0; j < srcExisting.size(); j++) {
                JsonElement exEl = srcExisting.get(j);
                if (exEl != null && exEl.isJsonObject()) {
                    JsonObject exItem = exEl.getAsJsonObject();
                    if (isSameMediaEntry(jsItem, exItem)) {
                        matchedExisting = exItem;
                        break;
                    }
                }
            }

            if (matchedExisting != null) {
                result.add(mergeEntries(jsItem, matchedExisting));
            } else {
                result.add(normalizeSingleEntry(jsItem));
            }
        }
        return result;
    }

    public static boolean applyEnrichedMediaToArray(@Nullable JsonArray array,
                                                    @Nullable JsonObject lookupMedia,
                                                    @NonNull JsonObject richMedia) {
        if (array == null) return false;
        JsonObject lookupWrapper = new JsonObject();
        lookupWrapper.add("media", lookupMedia != null ? lookupMedia : richMedia);
        JsonObject richWrapper = new JsonObject();
        richWrapper.add("media", richMedia);

        boolean changed = false;
        for (int i = 0; i < array.size(); i++) {
            JsonElement el = array.get(i);
            if (el == null || !el.isJsonObject()) continue;
            JsonObject entry = el.getAsJsonObject();
            if (isSameMediaEntry(entry, richWrapper) || isSameMediaEntry(entry, lookupWrapper)) {
                JsonObject currentMedia = getMediaObject(entry);
                entry.add("media", mergeMediaObjects(richMedia, currentMedia));
                changed = true;
            }
        }
        return changed;
    }

    @NonNull
    public static JsonObject mergeEntries(@NonNull JsonObject newerEntry, @Nullable JsonObject existingEntry) {
        if (existingEntry == null) {
            return normalizeSingleEntry(newerEntry);
        }
        JsonObject result = newerEntry.deepCopy();

        JsonObject newerMedia = getMediaObject(newerEntry);
        JsonObject existingMedia = getMediaObject(existingEntry);
        result.add("media", mergeMediaObjects(newerMedia, existingMedia));

        // Если в офлайн-записи item.id неизвестен (<= 0), а в предыдущей записи есть реальный ID той же серии — сохраняем его
        JsonObject newerItem = getChildObject(result, "item");
        JsonObject existingItem = getChildObject(existingEntry, "item");
        if (newerItem != null && existingItem != null) {
            int newEpId = getInt(newerItem, "id");
            int oldEpId = getInt(existingItem, "id");
            String newNum = getString(newerItem, "number");
            String oldNum = getString(existingItem, "number");
            if (newEpId <= 0 && oldEpId > 0 && !newNum.isEmpty() && newNum.equals(oldNum)) {
                newerItem.addProperty("id", oldEpId);
                JsonObject meta = getChildObject(result, "meta");
                if (meta != null && getInt(meta, "episode") <= 0) {
                    meta.addProperty("episode", oldEpId);
                }
            }
        }

        return result;
    }

    @NonNull
    private static JsonObject normalizeSingleEntry(@NonNull JsonObject entry) {
        JsonObject copy = entry.deepCopy();
        JsonObject media = getMediaObject(copy);
        if (media != null) {
            copy.add("media", mergeMediaObjects(media, null));
        }
        return copy;
    }

    @NonNull
    public static JsonObject mergeMediaObjects(@Nullable JsonObject preferredIncoming, @Nullable JsonObject existingMedia) {
        JsonObject inc = preferredIncoming != null ? preferredIncoming : new JsonObject();
        JsonObject ex = existingMedia != null ? existingMedia : new JsonObject();

        JsonObject out = ex.deepCopy();
        for (String key : inc.keySet()) {
            if ("cover".equals(key) || "name".equals(key) || "rus_name".equals(key)
                    || "eng_name".equals(key) || "slug".equals(key) || "slug_url".equals(key) || "id".equals(key)) {
                continue;
            }
            JsonElement val = inc.get(key);
            if (val != null && !val.isJsonNull()) {
                out.add(key, val.deepCopy());
            }
        }

        // 1. ID
        int incId = getInt(inc, "id");
        int exId = getInt(ex, "id");
        int extractedNumId = Math.max(extractNumericId(inc), extractNumericId(ex));
        int finalId = incId > 0 ? incId : (exId > 0 ? exId : extractedNumId);
        out.addProperty("id", finalId);

        // 2. Cover (никогда не заменяем рабочий постер пустым {} или локальным путём)
        boolean incHasCover = hasValidCover(inc);
        boolean exHasCover = hasValidCover(ex);
        JsonObject mergedCover = new JsonObject();
        mergeCoverFieldsInto(mergedCover, getChildObject(ex, "cover"));
        mergeCoverFieldsInto(mergedCover, getChildObject(inc, "cover"));
        out.add("cover", mergedCover);

        // 3. slug_url и slug
        String incSlugUrl = getString(inc, "slug_url");
        String exSlugUrl = getString(ex, "slug_url");
        String finalSlugUrl;
        if (isCanonicalSlugUrl(incSlugUrl)) {
            finalSlugUrl = incSlugUrl;
        } else if (isCanonicalSlugUrl(exSlugUrl)) {
            finalSlugUrl = exSlugUrl;
        } else if (!isGenericOrEmptySlug(incSlugUrl)) {
            finalSlugUrl = incSlugUrl;
        } else if (!isGenericOrEmptySlug(exSlugUrl)) {
            finalSlugUrl = exSlugUrl;
        } else {
            finalSlugUrl = finalId > 0 ? String.valueOf(finalId) : (!incSlugUrl.isEmpty() ? incSlugUrl : exSlugUrl);
        }
        out.addProperty("slug_url", finalSlugUrl);

        String incSlug = getString(inc, "slug");
        String exSlug = getString(ex, "slug");
        String finalSlug = extractSlugSuffix(finalSlugUrl);
        if (finalSlug.isEmpty()) {
            if (!isGenericOrEmptySlug(incSlug) && !incSlug.matches("^\\d+$")) {
                finalSlug = incSlug;
            } else if (!isGenericOrEmptySlug(exSlug) && !exSlug.matches("^\\d+$")) {
                finalSlug = exSlug;
            } else if (!incSlug.isEmpty() && !"anime".equalsIgnoreCase(incSlug)) {
                finalSlug = incSlug;
            } else {
                finalSlug = exSlug;
            }
        }
        out.addProperty("slug", finalSlug);

        // 4. Названия (name, rus_name, eng_name)
        boolean preserveExistingRichTitles = !incHasCover && exHasCover;
        out.addProperty("name", pickBestTitle(getString(inc, "name"), getString(ex, "name"), preserveExistingRichTitles));
        out.addProperty("rus_name", pickBestTitle(getString(inc, "rus_name"), getString(ex, "rus_name"), preserveExistingRichTitles));
        out.addProperty("eng_name", pickBestTitle(getString(inc, "eng_name"), getString(ex, "eng_name"), preserveExistingRichTitles));

        if (!out.has("site") || out.get("site").isJsonNull()) {
            out.addProperty("site", 5);
        }
        if (!out.has("model") || out.get("model").isJsonNull()) {
            out.addProperty("model", "anime");
        }

        return out;
    }

    @NonNull
    public static JsonObject buildMediaObjectFromAnimeInfo(@NonNull AnimeInfoResponse.Data data) {
        JsonObject mediaObj = new JsonObject();
        mediaObj.addProperty("id", data.getId());

        String name = data.getName() != null ? data.getName().trim() : "";
        String rusName = data.getRus_name() != null ? data.getRus_name().trim() : "";
        String engName = data.getEng_name() != null ? data.getEng_name().trim() : "";
        if (name.isEmpty() && !rusName.isEmpty()) {
            name = rusName;
        }

        mediaObj.addProperty("name", name);
        mediaObj.addProperty("rus_name", rusName);
        mediaObj.addProperty("eng_name", engName);

        String slugUrl = data.getSlug_url() != null ? data.getSlug_url().trim() : "";
        if (slugUrl.isEmpty() && data.getId() > 0) {
            slugUrl = String.valueOf(data.getId());
        }
        mediaObj.addProperty("slug_url", slugUrl);
        mediaObj.addProperty("slug", extractSlugSuffix(slugUrl));

        JsonObject coverObj = new JsonObject();
        if (data.getCover() != null) {
            AnimeInfoResponse.Cover c = data.getCover();
            if (isValidRemoteCoverValue(c.getFilename())) coverObj.addProperty("filename", c.getFilename().trim());
            String thumb = normalizeRemoteCoverUrl(c.getThumbnail());
            String def = normalizeRemoteCoverUrl(c.getDefaultUrl());
            String md = normalizeRemoteCoverUrl(c.getMd());
            if (thumb != null) coverObj.addProperty("thumbnail", thumb);
            if (def != null) coverObj.addProperty("default", def);
            if (md != null) coverObj.addProperty("md", md);
        }
        mediaObj.add("cover", coverObj);
        mediaObj.addProperty("site", 5);
        mediaObj.addProperty("model", "anime");
        return mediaObj;
    }

    @Nullable
    public static JsonObject buildMediaObjectFromAnimeJson(@Nullable String fallbackIdOrSlug,
                                                           @Nullable JsonObject rawData) {
        if (rawData == null) return null;
        JsonObject mediaObj = new JsonObject();
        int id = getInt(rawData, "id");
        String slugUrl = getString(rawData, "slug_url");
        if (slugUrl.isEmpty() && fallbackIdOrSlug != null) {
            slugUrl = fallbackIdOrSlug.trim();
        }
        if (id <= 0) {
            String extracted = OfflineSyncManager.extractNumericAnimeId(
                    !slugUrl.isEmpty() ? slugUrl : fallbackIdOrSlug
            );
            if (extracted != null) {
                try { id = Integer.parseInt(extracted); } catch (NumberFormatException ignored) {}
            }
        }
        if (slugUrl.isEmpty() && id > 0) {
            slugUrl = String.valueOf(id);
        }
        mediaObj.addProperty("id", id);

        String name = getString(rawData, "name");
        String rusName = getString(rawData, "rus_name");
        String engName = getString(rawData, "eng_name");
        if (name.isEmpty() && !rusName.isEmpty()) {
            name = rusName;
        }
        mediaObj.addProperty("name", name);
        mediaObj.addProperty("rus_name", rusName);
        mediaObj.addProperty("eng_name", engName);
        mediaObj.addProperty("slug_url", slugUrl);
        mediaObj.addProperty("slug", extractSlugSuffix(slugUrl));

        JsonObject coverObj = new JsonObject();
        JsonObject rawCover = getChildObject(rawData, "cover");
        if (rawCover == null) rawCover = getChildObject(rawData, "poster");
        if (rawCover != null) {
            mergeCoverFieldsInto(coverObj, rawCover);
        }
        mediaObj.add("cover", coverObj);
        mediaObj.addProperty("site", 5);
        mediaObj.addProperty("model", "anime");
        return mediaObj;
    }

    @Nullable
    public static JsonObject buildMediaObjectFromPosterUrl(@Nullable String animeIdOrSlug,
                                                           @Nullable String title,
                                                           @Nullable String remotePosterUrl) {
        String normalized = normalizeRemoteCoverUrl(remotePosterUrl);
        if (normalized == null) return null;
        JsonObject mediaObj = new JsonObject();
        String safeSlugUrl = animeIdOrSlug != null ? animeIdOrSlug.trim() : "";
        int id = 0;
        String extracted = OfflineSyncManager.extractNumericAnimeId(safeSlugUrl);
        if (extracted != null) {
            try { id = Integer.parseInt(extracted); } catch (NumberFormatException ignored) {}
        }
        if (id <= 0 && isGenericOrEmptySlug(safeSlugUrl)) {
            return null;
        }
        mediaObj.addProperty("id", id);
        String cleanTitle = !isPlaceholderTitle(title) ? title.trim() : "";
        mediaObj.addProperty("name", cleanTitle);
        mediaObj.addProperty("rus_name", cleanTitle);
        mediaObj.addProperty("eng_name", "");
        mediaObj.addProperty("slug_url", safeSlugUrl);
        mediaObj.addProperty("slug", extractSlugSuffix(safeSlugUrl));

        JsonObject coverObj = new JsonObject();
        coverObj.addProperty("default", normalized);
        coverObj.addProperty("md", normalized);
        coverObj.addProperty("thumbnail", normalized);
        mediaObj.add("cover", coverObj);
        mediaObj.addProperty("site", 5);
        mediaObj.addProperty("model", "anime");
        return mediaObj;
    }

    private static void mergeCoverFieldsInto(@NonNull JsonObject targetCover, @Nullable JsonObject sourceCover) {
        if (sourceCover == null) return;
        for (String k : sourceCover.keySet()) {
            String raw = getString(sourceCover, k);
            if (raw.isEmpty()) continue;
            if ("filename".equals(k)) {
                if (isValidRemoteCoverValue(raw)) {
                    targetCover.addProperty(k, raw);
                }
            } else {
                String normalized = normalizeRemoteCoverUrl(raw);
                if (normalized != null) {
                    targetCover.addProperty(k, normalized);
                }
            }
        }
        // Если пришли поля url/main (из некоторых ответов), продублируем в default/md/thumbnail
        String fallbackUrl = normalizeRemoteCoverUrl(getString(targetCover, "default"));
        if (fallbackUrl == null) fallbackUrl = normalizeRemoteCoverUrl(getString(targetCover, "md"));
        if (fallbackUrl == null) fallbackUrl = normalizeRemoteCoverUrl(getString(targetCover, "thumbnail"));
        if (fallbackUrl == null) fallbackUrl = normalizeRemoteCoverUrl(getString(sourceCover, "url"));
        if (fallbackUrl == null) fallbackUrl = normalizeRemoteCoverUrl(getString(sourceCover, "main"));
        if (fallbackUrl != null) {
            if (!isValidRemoteCoverUrl(getString(targetCover, "default"))) {
                targetCover.addProperty("default", fallbackUrl);
            }
            if (!isValidRemoteCoverUrl(getString(targetCover, "md"))) {
                targetCover.addProperty("md", fallbackUrl);
            }
            if (!isValidRemoteCoverUrl(getString(targetCover, "thumbnail"))) {
                targetCover.addProperty("thumbnail", fallbackUrl);
            }
        }
    }

    public static boolean isSameMediaEntry(@Nullable JsonObject entryA, @Nullable JsonObject entryB) {
        if (entryA == null || entryB == null) return false;
        JsonObject mediaA = getMediaObject(entryA);
        JsonObject mediaB = getMediaObject(entryB);
        if (mediaA == null || mediaB == null) return false;

        int idA = extractNumericId(mediaA);
        int idB = extractNumericId(mediaB);
        if (idA > 0 && idB > 0 && idA == idB) {
            return true;
        }

        String slugUrlA = getString(mediaA, "slug_url");
        String slugUrlB = getString(mediaB, "slug_url");
        if (!isGenericOrEmptySlug(slugUrlA) && !isGenericOrEmptySlug(slugUrlB)
                && slugUrlA.equalsIgnoreCase(slugUrlB)) {
            return true;
        }

        String slugA = getString(mediaA, "slug");
        String slugB = getString(mediaB, "slug");
        if (!isGenericOrEmptySlug(slugA) && !isGenericOrEmptySlug(slugB)
                && !slugA.matches("^\\d+$") && !slugB.matches("^\\d+$")
                && slugA.equalsIgnoreCase(slugB)) {
            return true;
        }
        return false;
    }

    public static boolean isIncompleteMedia(@Nullable JsonObject media) {
        if (media == null) return true;
        if (!hasValidCover(media)) return true;
        if (extractNumericId(media) <= 0) return true;
        String name = getString(media, "name");
        String rusName = getString(media, "rus_name");
        if (isPlaceholderTitle(name) && isPlaceholderTitle(rusName)) return true;
        String slugUrl = getString(media, "slug_url");
        return !isCanonicalSlugUrl(slugUrl);
    }

    public static boolean hasValidCover(@Nullable JsonObject media) {
        if (media == null) return false;
        JsonObject cover = getChildObject(media, "cover");
        if (cover == null) return false;
        return isValidRemoteCoverUrl(getString(cover, "default"))
                || isValidRemoteCoverUrl(getString(cover, "md"))
                || isValidRemoteCoverUrl(getString(cover, "thumbnail"));
    }

    public static boolean isValidRemoteCoverUrl(@Nullable String value) {
        if (!isValidRemoteCoverValue(value)) return false;
        String v = value.trim();
        String lower = v.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://")
                || lower.startsWith("https://")
                || lower.startsWith("//")
                || lower.startsWith("/uploads/");
    }

    @Nullable
    public static String normalizeRemoteCoverUrl(@Nullable String value) {
        if (!isValidRemoteCoverUrl(value)) return null;
        String v = value.trim();
        if (v.startsWith("//")) {
            return "https:" + v;
        }
        if (v.startsWith("/uploads/")) {
            return "https://cover.imglib.info" + v;
        }
        return v;
    }

    public static boolean isValidRemoteCoverValue(@Nullable String value) {
        if (value == null) return false;
        String v = value.trim();
        if (v.isEmpty()) return false;
        String lower = v.toLowerCase(Locale.ROOT);
        if (lower.startsWith("file://")
                || lower.startsWith("content://")
                || lower.startsWith("/data/")
                || lower.startsWith("/storage/")
                || lower.startsWith("/sdcard/")
                || lower.contains("placeholder")) {
            return false;
        }
        return true;
    }

    public static boolean isPlaceholderTitle(@Nullable String title) {
        if (title == null) return true;
        String t = title.trim();
        if (t.isEmpty() || "—".equals(t) || "-".equals(t)) return true;
        String lower = t.toLowerCase(Locale.ROOT);
        if ("anime".equals(lower) || "аниме".equals(lower)
                || "загрузка".equals(lower) || "загрузка...".equals(lower)) {
            return true;
        }
        return lower.matches("^(аниме|anime)\\s*#\\d+$");
    }

    @Nullable
    public static String resolveEnrichmentIdentifier(@Nullable JsonObject media) {
        if (media == null) return null;
        String slugUrl = getString(media, "slug_url");
        if (!isGenericOrEmptySlug(slugUrl)) {
            return slugUrl;
        }
        int numId = extractNumericId(media);
        if (numId > 0) {
            return String.valueOf(numId);
        }
        String slug = getString(media, "slug");
        if (!isGenericOrEmptySlug(slug)) {
            return slug;
        }
        return null;
    }

    @Nullable
    public static AnimeInfoResponse.Data findCachedAnimeInfoData(@Nullable JsonObject media) {
        if (media == null) return null;
        String slugUrl = getString(media, "slug_url");
        if (!isGenericOrEmptySlug(slugUrl)) {
            AnimeInfoResponse resp = ApiCacheManager.ANIME_INFO.getStale(slugUrl.toLowerCase(Locale.ROOT));
            if (resp != null && resp.getData() != null) return resp.getData();
        }
        int numId = extractNumericId(media);
        if (numId > 0) {
            AnimeInfoResponse resp = ApiCacheManager.ANIME_INFO.getStale(String.valueOf(numId));
            if (resp != null && resp.getData() != null) return resp.getData();
        }
        String slug = getString(media, "slug");
        if (!isGenericOrEmptySlug(slug)) {
            AnimeInfoResponse resp = ApiCacheManager.ANIME_INFO.getStale(slug.toLowerCase(Locale.ROOT));
            if (resp != null && resp.getData() != null) return resp.getData();
        }
        return null;
    }

    @NonNull
    public static String buildWebViewMergeScript(@NonNull String latestViewsJson) {
        return "(function() {" +
            "  try {" +
            "    var newViews = " + latestViewsJson + ";" +
            "    if (!Array.isArray(newViews) || newViews.length === 0) return;" +
            "    var existingStr = localStorage.getItem('latest-views');" +
            "    var list = [];" +
            "    if (existingStr) { try { list = JSON.parse(existingStr); } catch(e) {} }" +
            "    if (!Array.isArray(list)) list = [];" +
            "    function isPlaceholderTitle(s) {" +
            "      if (!s || typeof s !== 'string') return true;" +
            "      var t = s.trim();" +
            "      if (!t || t === '-' || t === '—') return true;" +
            "      return /^(anime|аниме|загрузка\\.{0,3}|аниме\\s*#\\d+|anime\\s*#\\d+)$/i.test(t);" +
            "    }" +
            "    function isValidRemoteCoverUrl(v) {" +
            "      if (typeof v !== 'string') return false;" +
            "      v = v.trim();" +
            "      if (!v) return false;" +
            "      var low = v.toLowerCase();" +
            "      if (low.indexOf('file://') === 0 || low.indexOf('content://') === 0 ||" +
            "          low.indexOf('/data/') === 0 || low.indexOf('/storage/') === 0 ||" +
            "          low.indexOf('/sdcard/') === 0 || low.indexOf('placeholder') !== -1) return false;" +
            "      return low.indexOf('http://') === 0 || low.indexOf('https://') === 0 || low.indexOf('//') === 0 || low.indexOf('/uploads/') === 0;" +
            "    }" +
            "    function hasValidCover(c) {" +
            "      if (!c || typeof c !== 'object') return false;" +
            "      return isValidRemoteCoverUrl(c.default) || isValidRemoteCoverUrl(c.md) || isValidRemoteCoverUrl(c.thumbnail);" +
            "    }" +
            "    function mergeCovers(incCover, exCover) {" +
            "      var out = {};" +
            "      [exCover, incCover].forEach(function(src) {" +
            "        if (!src || typeof src !== 'object') return;" +
            "        Object.keys(src).forEach(function(k) {" +
            "          var v = src[k];" +
            "          if (typeof v !== 'string') return;" +
            "          v = v.trim();" +
            "          if (!v) return;" +
            "          if (k === 'filename') { if (v.toLowerCase().indexOf('placeholder') === -1) out[k] = v; }" +
            "          else if (isValidRemoteCoverUrl(v)) { out[k] = v.indexOf('//') === 0 ? ('https:' + v) : (v.indexOf('/uploads/') === 0 ? ('https://cover.imglib.info' + v) : v); }" +
            "        });" +
            "      });" +
            "      return out;" +
            "    }" +
            "    function extractNumericId(m) {" +
            "      if (!m) return 0;" +
            "      if (m.id && parseInt(m.id, 10) > 0) return parseInt(m.id, 10);" +
            "      var s = m.slug_url || m.slug || '';" +
            "      var match = String(s).match(/^(\\d+)/);" +
            "      return match ? parseInt(match[1], 10) : 0;" +
            "    }" +
            "    function isSameMedia(a, b) {" +
            "      if (!a || !b) return false;" +
            "      var idA = extractNumericId(a), idB = extractNumericId(b);" +
            "      if (idA > 0 && idB > 0 && idA === idB) return true;" +
            "      var suA = (a.slug_url || '').toLowerCase(), suB = (b.slug_url || '').toLowerCase();" +
            "      if (suA && suB && suA !== 'anime' && suB !== 'anime' && suA === suB) return true;" +
            "      var sA = (a.slug || '').toLowerCase(), sB = (b.slug || '').toLowerCase();" +
            "      if (sA && sB && sA !== 'anime' && sB !== 'anime' && !/^\\d+$/.test(sA) && sA === sB) return true;" +
            "      return false;" +
            "    }" +
            "    function mergeMedia(incoming, existing) {" +
            "      if (!existing) {" +
            "        var single = Object.assign({}, incoming);" +
            "        single.cover = mergeCovers(incoming.cover, null);" +
            "        return single;" +
            "      }" +
            "      var out = Object.assign({}, existing, incoming);" +
            "      var incCov = hasValidCover(incoming.cover);" +
            "      var exCov = hasValidCover(existing.cover);" +
            "      out.cover = mergeCovers(incCov ? incoming.cover : null, exCov ? existing.cover : null);" +
            "      var incId = (incoming.id && parseInt(incoming.id, 10) > 0) ? parseInt(incoming.id, 10) : 0;" +
            "      var exId = (existing.id && parseInt(existing.id, 10) > 0) ? parseInt(existing.id, 10) : 0;" +
            "      out.id = incId > 0 ? incId : (exId > 0 ? exId : extractNumericId(out));" +
            "      var incSu = incoming.slug_url || '', exSu = existing.slug_url || '';" +
            "      if (incSu.indexOf('--') === -1 && exSu.indexOf('--') !== -1) { out.slug_url = exSu; }" +
            "      else if ((!incSu || incSu === 'anime') && exSu) { out.slug_url = exSu; }" +
            "      var fSu = out.slug_url || '';" +
            "      if (fSu.indexOf('--') !== -1) {" +
            "        out.slug = fSu.split('--').slice(1).join('--') || existing.slug || incoming.slug || '';" +
            "      } else if ((!incoming.slug || incoming.slug === 'anime' || /^\\d+$/.test(incoming.slug)) && existing.slug && existing.slug !== 'anime' && !/^\\d+$/.test(existing.slug)) {" +
            "        out.slug = existing.slug;" +
            "      }" +
            "      ['name', 'rus_name', 'eng_name'].forEach(function(k) {" +
            "        var incV = incoming[k] || '', exV = existing[k] || '';" +
            "        if (exV && !isPlaceholderTitle(exV)) {" +
            "          if (isPlaceholderTitle(incV) || (!incCov && exCov)) { out[k] = exV; }" +
            "        } else if (isPlaceholderTitle(incV)) { out[k] = ''; }" +
            "      });" +
            "      if (!out.site) out.site = 5;" +
            "      if (!out.model) out.model = 'anime';" +
            "      return out;" +
            "    }" +
            "    var updated = false;" +
            "    for (var k = newViews.length - 1; k >= 0; k--) {" +
            "      var newItem = newViews[k];" +
            "      if (!newItem || !newItem.media) continue;" +
            "      var idx = -1;" +
            "      for (var i = 0; i < list.length; i++) {" +
            "        if (list[i] && list[i].media && isSameMedia(newItem.media, list[i].media)) {" +
            "          idx = i; break;" +
            "        }" +
            "      }" +
            "      if (idx !== -1) {" +
            "        var mergedEntry = Object.assign({}, list[idx], newItem);" +
            "        mergedEntry.media = mergeMedia(newItem.media, list[idx].media);" +
            "        if (mergedEntry.item && list[idx].item && (!(mergedEntry.item.id > 0)) && list[idx].item.id > 0 && mergedEntry.item.number === list[idx].item.number) {" +
            "          mergedEntry.item.id = list[idx].item.id;" +
            "          if (mergedEntry.meta && !(mergedEntry.meta.episode > 0)) mergedEntry.meta.episode = list[idx].item.id;" +
            "        }" +
            "        list[idx] = mergedEntry;" +
            "        updated = true;" +
            "      } else {" +
            "        var cleanItem = Object.assign({}, newItem);" +
            "        cleanItem.media = mergeMedia(newItem.media, null);" +
            "        list.unshift(cleanItem);" +
            "        updated = true;" +
            "      }" +
            "    }" +
            "    if (updated) {" +
            "      if (list.length > 50) list = list.slice(0, 50);" +
            "      var serialized = JSON.stringify(list);" +
            "      if (serialized !== existingStr) {" +
            "        localStorage.setItem('latest-views', serialized);" +
            "        try {" +
            "          window.dispatchEvent(new StorageEvent('storage', { key: 'latest-views', oldValue: existingStr, newValue: serialized, storageArea: localStorage }));" +
            "        } catch(_se) {}" +
            "        console.log('[LatestViewsManager] Synced latest-views into localStorage');" +
            "      }" +
            "    }" +
            "  } catch(e) {" +
            "    console.error('[LatestViewsManager] Error injecting latest-views:', e);" +
            "  }" +
            "})();";
    }

    private static String pickBestTitle(String incVal, String exVal, boolean preferExistingRich) {
        boolean incPlaceholder = isPlaceholderTitle(incVal);
        boolean exPlaceholder = isPlaceholderTitle(exVal);
        if (!exPlaceholder) {
            if (incPlaceholder || preferExistingRich) {
                return exVal.trim();
            }
            return incVal.trim();
        }
        return !incPlaceholder ? incVal.trim() : "";
    }

    private static boolean isCanonicalSlugUrl(@Nullable String slugUrl) {
        if (slugUrl == null) return false;
        String s = slugUrl.trim();
        int idx = s.indexOf("--");
        return idx > 0 && idx + 2 < s.length();
    }

    private static boolean isGenericOrEmptySlug(@Nullable String slug) {
        if (slug == null) return true;
        String s = slug.trim();
        return s.isEmpty() || "anime".equalsIgnoreCase(s);
    }

    @NonNull
    private static String extractSlugSuffix(@Nullable String slugUrlOrSlug) {
        if (slugUrlOrSlug == null) return "";
        String s = slugUrlOrSlug.trim();
        int idx = s.indexOf("--");
        if (idx >= 0 && idx + 2 < s.length()) {
            return s.substring(idx + 2).trim();
        }
        if (!s.isEmpty() && !"anime".equalsIgnoreCase(s) && !s.matches("^\\d+$")) {
            return s;
        }
        return "";
    }

    public static int extractNumericId(@Nullable JsonObject media) {
        if (media == null) return 0;
        int directId = getInt(media, "id");
        if (directId > 0) return directId;

        String slugUrl = getString(media, "slug_url");
        String numFromSlugUrl = OfflineSyncManager.extractNumericAnimeId(slugUrl);
        if (numFromSlugUrl != null) {
            try { return Integer.parseInt(numFromSlugUrl); } catch (NumberFormatException ignored) {}
        }

        String slug = getString(media, "slug");
        String numFromSlug = OfflineSyncManager.extractNumericAnimeId(slug);
        if (numFromSlug != null) {
            try { return Integer.parseInt(numFromSlug); } catch (NumberFormatException ignored) {}
        }
        return 0;
    }

    @NonNull
    public static JsonArray parseJsonArraySafe(@Nullable String json) {
        if (json == null || json.trim().isEmpty() || "null".equals(json.trim())) {
            return new JsonArray();
        }
        try {
            JsonElement elem = JsonParser.parseString(json);
            if (elem != null && elem.isJsonArray()) {
                return elem.getAsJsonArray();
            }
        } catch (Exception ignored) {}
        return new JsonArray();
    }

    @Nullable
    private static JsonObject getMediaObject(@Nullable JsonObject obj) {
        return getChildObject(obj, "media");
    }

    @Nullable
    private static JsonObject getChildObject(@Nullable JsonObject obj, @NonNull String key) {
        try {
            if (obj != null && obj.has(key) && obj.get(key) != null && obj.get(key).isJsonObject()) {
                return obj.getAsJsonObject(key);
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static int getInt(@Nullable JsonObject obj, @NonNull String key) {
        try {
            if (obj != null && obj.has(key) && obj.get(key) != null && !obj.get(key).isJsonNull()) {
                return obj.get(key).getAsInt();
            }
        } catch (Exception ignored) {}
        return 0;
    }

    @NonNull
    private static String getString(@Nullable JsonObject obj, @NonNull String key) {
        try {
            if (obj != null && obj.has(key) && obj.get(key) != null && !obj.get(key).isJsonNull()) {
                return obj.get(key).getAsString().trim();
            }
        } catch (Exception ignored) {}
        return "";
    }

    private static void safeLogDebug(String msg) {
        try { Log.d(TAG, msg); } catch (RuntimeException ignored) {}
    }

    private static void safeLogError(String msg, @Nullable Throwable t) {
        try {
            if (t != null) Log.e(TAG, msg, t);
            else Log.e(TAG, msg);
        } catch (RuntimeException ignored) {}
    }
}
