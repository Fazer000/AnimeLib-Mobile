package com.example.animelib.api;

import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Потокобезопасный менеджер кэширования ответов API с поддержкой TTL,
 * дедупликации параллельных in-flight запросов и fallback на устаревший кэш при HTTP 429.
 */
public class ApiCacheManager {
    private static final String TAG = "ApiCacheManager";

    public interface CallbackNotifier<T> {
        void onSuccess(T data);
        void onError(String error);
    }

    public static class CachedEntry<T> {
        public final T data;
        public final long timestamp;

        public CachedEntry(T data) {
            this.data = data;
            this.timestamp = System.currentTimeMillis();
        }

        public boolean isValid(long maxAgeMs) {
            return (System.currentTimeMillis() - timestamp) < maxAgeMs;
        }
    }

    /**
     * Типизированное хранилище кэша + очередь ожидающих колбэков для одного типа запросов.
     */
    public static class RequestCache<K, V> {
        private static final class PendingGroup<V> {
            final List<CallbackNotifier<V>> listeners = new ArrayList<>(2);
            okhttp3.Call activeCall;
        }

        private final Object lock = new Object();
        private final Map<K, CachedEntry<V>> cache = new ConcurrentHashMap<>();
        private final Map<K, PendingGroup<V>> pending = new ConcurrentHashMap<>();
        private final int maxEntries;

        public static final class GetOrRegisterResult<V> {
            public final V cachedValue;
            public final boolean hasCachedValue;
            public final boolean shouldStartCall;

            public GetOrRegisterResult(V cachedValue, boolean hasCachedValue, boolean shouldStartCall) {
                this.cachedValue = cachedValue;
                this.hasCachedValue = hasCachedValue;
                this.shouldStartCall = shouldStartCall;
            }
        }

        public RequestCache() {
            this(128);
        }

        public RequestCache(int maxEntries) {
            this.maxEntries = Math.max(16, maxEntries);
        }

        public Map<K, CachedEntry<V>> getRawCacheMap() {
            return cache;
        }

        public V getValid(K key, long ttlMs) {
            if (key == null) return null;
            synchronized (lock) {
                CachedEntry<V> entry = cache.get(key);
                if (entry != null && entry.isValid(ttlMs)) {
                    return entry.data;
                }
                return null;
            }
        }

        public V getStale(K key) {
            if (key == null) return null;
            synchronized (lock) {
                CachedEntry<V> entry = cache.get(key);
                return entry != null ? entry.data : null;
            }
        }

        public void put(K key, V value) {
            if (key == null || value == null) return;
            synchronized (lock) {
                if (!cache.containsKey(key) && cache.size() >= maxEntries) {
                    evictOldestLocked();
                }
                cache.put(key, new CachedEntry<>(value));
            }
        }

        private void evictOldestLocked() {
            K oldestKey = null;
            long oldestTs = Long.MAX_VALUE;
            for (Map.Entry<K, CachedEntry<V>> e : cache.entrySet()) {
                if (e.getValue() != null && e.getValue().timestamp < oldestTs) {
                    oldestTs = e.getValue().timestamp;
                    oldestKey = e.getKey();
                }
            }
            if (oldestKey != null) {
                cache.remove(oldestKey);
            }
        }

        public void remove(K key) {
            if (key != null) {
                synchronized (lock) {
                    cache.remove(key);
                }
            }
        }

        public void clear() {
            synchronized (lock) {
                cache.clear();
            }
        }

        /**
         * Атомарно проверяет актуальный кэш и, если записи нет (или запрошен forceRefresh),
         * регистрирует слушатель в очереди in-flight запросов без окна гонки (check-then-act).
         */
        public GetOrRegisterResult<V> getOrRegister(K requestKey, K cacheKey, long ttlMs,
                                                    boolean forceRefresh, CallbackNotifier<V> notifier) {
            synchronized (lock) {
                if (!forceRefresh && ttlMs > 0) {
                    K lookupKey = cacheKey != null ? cacheKey : requestKey;
                    if (lookupKey != null) {
                        CachedEntry<V> entry = cache.get(lookupKey);
                        if (entry != null && entry.isValid(ttlMs)) {
                            return new GetOrRegisterResult<>(entry.data, true, false);
                        }
                    }
                }
                boolean shouldStart = registerOrAttachLocked(requestKey, notifier);
                return new GetOrRegisterResult<>(null, false, shouldStart);
            }
        }

        public GetOrRegisterResult<V> getOrRegister(K requestKey, long ttlMs,
                                                    boolean forceRefresh, CallbackNotifier<V> notifier) {
            return getOrRegister(requestKey, requestKey, ttlMs, forceRefresh, notifier);
        }

        /**
         * Регистрирует слушатель для ключа запроса.
         * @return true, если этот вызов — первый и должен запустить реальный сетевой запрос;
         *         false, если запрос уже выполняется и слушатель прикреплён к очереди ожидания.
         */
        public boolean registerOrAttach(K requestKey, CallbackNotifier<V> notifier) {
            synchronized (lock) {
                return registerOrAttachLocked(requestKey, notifier);
            }
        }

        private boolean registerOrAttachLocked(K requestKey, CallbackNotifier<V> notifier) {
            PendingGroup<V> group = pending.get(requestKey);
            if (group != null) {
                if (notifier != null) {
                    group.listeners.add(notifier);
                }
                return false;
            }
            group = new PendingGroup<>();
            if (notifier != null) {
                group.listeners.add(notifier);
            }
            pending.put(requestKey, group);
            return true;
        }

        public boolean hasPendingNotifiers(K requestKey) {
            if (requestKey == null) return false;
            synchronized (lock) {
                PendingGroup<V> group = pending.get(requestKey);
                return group != null && !group.listeners.isEmpty();
            }
        }

        /**
         * Прикрепляет сетевой Call к активной группе ожидающих.
         * Возвращает false, если все слушатели уже отписались (Call нужно немедленно отменить).
         */
        public boolean attachPendingCall(K requestKey, okhttp3.Call call) {
            if (requestKey == null || call == null) return false;
            synchronized (lock) {
                PendingGroup<V> group = pending.get(requestKey);
                if (group == null || group.listeners.isEmpty()) {
                    pending.remove(requestKey);
                    return false;
                }
                group.activeCall = call;
                return true;
            }
        }

        /**
         * Удаляет отменённый колбэк из очереди ожидания.
         * @return true, если после удаления по ключу не осталось ни одного активного слушателя
         */
        public boolean detachPendingNotifier(K requestKey, CallbackNotifier<V> notifier) {
            return detachPendingNotifierAndGetCall(requestKey, notifier) != null || !hasPendingNotifiers(requestKey);
        }

        /**
         * Удаляет отменённый колбэк и возвращает общий Call ТОЛЬКО если не осталось ни одного слушателя.
         */
        public okhttp3.Call detachPendingNotifierAndGetCall(K requestKey, CallbackNotifier<V> notifier) {
            if (requestKey == null || notifier == null) return null;
            synchronized (lock) {
                PendingGroup<V> group = pending.get(requestKey);
                if (group == null) {
                    return null;
                }
                group.listeners.remove(notifier);
                if (group.listeners.isEmpty()) {
                    pending.remove(requestKey);
                    return group.activeCall;
                }
                return null;
            }
        }

        public void dispatchSuccess(K requestKey, V result) {
            PendingGroup<V> group;
            synchronized (lock) {
                group = pending.remove(requestKey);
            }
            if (group != null) {
                for (CallbackNotifier<V> cb : group.listeners) {
                    try {
                        cb.onSuccess(result);
                    } catch (Exception e) {
                        Log.e(TAG, "Error in callback onSuccess for key=" + requestKey, e);
                    }
                }
            }
        }

        public void dispatchError(K requestKey, String error) {
            PendingGroup<V> group;
            synchronized (lock) {
                group = pending.remove(requestKey);
            }
            if (group != null) {
                for (CallbackNotifier<V> cb : group.listeners) {
                    try {
                        cb.onError(error);
                    } catch (Exception e) {
                        Log.e(TAG, "Error in callback onError for key=" + requestKey, e);
                    }
                }
            }
        }
    }

    // Глобальные in-memory кэши для всех доменных сервисов
    public static final RequestCache<String, com.example.animelib.models.AnimeInfoResponse> ANIME_INFO = new RequestCache<>(128);
    public static final RequestCache<String, com.example.animelib.models.EpisodesListResponse> EPISODES_LIST = new RequestCache<>(128);
    public static final RequestCache<Integer, com.example.animelib.models.EpisodeResponse> EPISODE_DATA = new RequestCache<>(256);
    public static final RequestCache<String, com.example.animelib.models.AnimeBookmarkResponse> ANIME_BOOKMARK = new RequestCache<>(128);
    public static final RequestCache<String, com.example.animelib.models.RelatedTitlesResponse> RELATED_TITLES = new RequestCache<>(128);
    public static final RequestCache<String, com.example.animelib.models.KodikResponse> KODIK_LINKS = new RequestCache<>(64);
    public static final RequestCache<String, com.example.animelib.models.CommentsResponse> COMMENTS = new RequestCache<>(128);
    public static final RequestCache<Long, List<com.example.animelib.models.CommentsResponse.CommentItem>> STICKY_COMMENTS = new RequestCache<>(128);
    public static final RequestCache<String, com.example.animelib.models.SearchResponse> SEARCH = new RequestCache<>(64);
    private static final int MAX_FRANCHISE_CACHE_ENTRIES = 128;
    public static final Map<Long, com.example.animelib.models.FranchiseResponse> FRANCHISE =
            java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<Long, com.example.animelib.models.FranchiseResponse>(64, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(Map.Entry<Long, com.example.animelib.models.FranchiseResponse> eldest) {
                            return size() > MAX_FRANCHISE_CACHE_ENTRIES;
                        }
                    }
            );
}
