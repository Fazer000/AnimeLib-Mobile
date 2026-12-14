package com.example.animelib.api;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Dispatcher;
import okhttp3.Dns;

/**
 * Быстрый DNS-резолвер для OkHttp:
 * - Кэширует DNS-ответы в памяти на короткий TTL (60 сек), убирая повторные lookup-ы на сегментах видео.
 * - Упорядочивает IPv4-адреса перед IPv6, устраняя многосекундные зависания на сетях с проблемным IPv6,
 *   сохраняя при этом IPv6-адреса как резервные (IPv6-only хосты продолжают работать).
 * - При сбое системного/VPN DNS автоматически разрешает домены через DNS-over-HTTPS (1.1.1.1 / 8.8.8.8 по прямому IP).
 */
public final class FastDns implements Dns {

    public static final FastDns INSTANCE = new FastDns();

    private static final long DNS_CACHE_TTL_MS = 60_000L;
    private static final long NEGATIVE_CACHE_TTL_MS = 10_000L;
    private static final int MAX_CACHE_ENTRIES = 128;
    private static final Pattern DOH_IPV4_DATA_PATTERN =
            Pattern.compile("\"type\"\\s*:\\s*1\\b[^}]*?\"data\"\\s*:\\s*\"((?:\\d{1,3}\\.){3}\\d{1,3})\"");

    @FunctionalInterface
    interface SystemResolver {
        List<InetAddress> resolve(String hostname) throws UnknownHostException;
    }

    private static final class CacheEntry {
        final List<InetAddress> addresses;
        final long expiresAtMs;

        CacheEntry(List<InetAddress> addresses, long expiresAtMs) {
            this.addresses = addresses;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private final SystemResolver systemResolver;
    private final SystemResolver dohResolver;
    private final boolean enableDohFallback;
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();
    private final Map<String, Long> negativeCache = new ConcurrentHashMap<>();
    private volatile android.content.Context appContext;

    private FastDns() {
        this.systemResolver = Dns.SYSTEM::lookup;
        this.dohResolver = FastDns::resolveViaDohFallback;
        this.enableDohFallback = true;
    }

    FastDns(SystemResolver systemResolver) {
        this.systemResolver = systemResolver;
        this.dohResolver = null;
        this.enableDohFallback = false;
    }

    FastDns(SystemResolver systemResolver, SystemResolver dohResolver) {
        this.systemResolver = systemResolver;
        this.dohResolver = dohResolver;
        this.enableDohFallback = dohResolver != null;
    }

    public void attachContext(android.content.Context context) {
        if (context != null) {
            this.appContext = context.getApplicationContext();
        }
    }

    private boolean isNetworkConnected() {
        android.content.Context ctx = this.appContext;
        if (ctx == null) {
            return true;
        }
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) ctx.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                android.net.Network active = cm.getActiveNetwork();
                if (active == null) return false;
                android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                return caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
            } else {
                android.net.NetworkInfo info = cm.getActiveNetworkInfo();
                return info != null && info.isConnected();
            }
        } catch (Throwable ignored) {
            return true;
        }
    }

    static boolean isLocalHostname(String hostname) {
        if (hostname == null) return false;
        String lower = hostname.toLowerCase(java.util.Locale.ROOT);
        return "localhost".equals(lower)
                || lower.endsWith(".localhost")
                || lower.endsWith(".local")
                || "127.0.0.1".equals(lower)
                || "::1".equals(lower);
    }

    static List<InetAddress> filterUsableAddresses(String hostname, List<InetAddress> addresses) {
        if (addresses == null || addresses.isEmpty()) {
            return Collections.emptyList();
        }
        if (isLocalHostname(hostname)) {
            return addresses;
        }
        List<InetAddress> usable = new ArrayList<>(addresses.size());
        for (InetAddress addr : addresses) {
            if (addr == null) continue;
            // Отбрасываем DNS-заглушки провайдеров (0.0.0.0, 127.0.0.1, ::, ::1) для публичных доменов
            if (addr.isAnyLocalAddress() || addr.isLoopbackAddress()) {
                continue;
            }
            usable.add(addr);
        }
        return usable;
    }

    @Override
    public List<InetAddress> lookup(String hostname) throws UnknownHostException {
        if (hostname == null || hostname.isEmpty()) {
            throw new UnknownHostException("hostname is empty");
        }

        long now = System.currentTimeMillis();
        CacheEntry cached = cache.get(hostname);
        if (cached != null && now < cached.expiresAtMs && !cached.addresses.isEmpty()) {
            return cached.addresses;
        }

        Long negExpiresAt = negativeCache.get(hostname);
        if (negExpiresAt != null && now < negExpiresAt) {
            throw new UnknownHostException("Negative DNS cache hit for " + hostname);
        }

        UnknownHostException primaryError = null;
        List<InetAddress> resolved = null;
        try {
            resolved = filterUsableAddresses(hostname, systemResolver.resolve(hostname));
        } catch (UnknownHostException e) {
            primaryError = e;
        }

        if ((resolved == null || resolved.isEmpty()) && enableDohFallback && dohResolver != null && isNetworkConnected()) {
            try {
                resolved = filterUsableAddresses(hostname, dohResolver.resolve(hostname));
            } catch (UnknownHostException ignored) {
                resolved = Collections.emptyList();
            }
        }

        if (resolved == null || resolved.isEmpty()) {
            if (negativeCache.size() >= MAX_CACHE_ENTRIES) {
                negativeCache.clear();
            }
            negativeCache.put(hostname, System.currentTimeMillis() + NEGATIVE_CACHE_TTL_MS);
            if (primaryError != null) {
                throw primaryError;
            }
            throw new UnknownHostException("Unable to resolve host " + hostname);
        }

        negativeCache.remove(hostname);
        List<InetAddress> ordered = orderIpv4First(resolved);
        if (!ordered.isEmpty()) {
            if (cache.size() >= MAX_CACHE_ENTRIES) {
                cache.clear();
            }
            cache.put(hostname, new CacheEntry(ordered, now + DNS_CACHE_TTL_MS));
        }
        return ordered;
    }

    private static List<InetAddress> resolveViaDohFallback(String hostname) {
        String[] dohEndpoints = {
                "https://1.1.1.1/dns-query?name=",
                "https://8.8.8.8/resolve?name=",
                "https://dns.google/resolve?name=",
                "https://cloudflare-dns.com/dns-query?name="
        };
        for (String endpointPrefix : dohEndpoints) {
            HttpURLConnection conn = null;
            try {
                String encodedHost = URLEncoder.encode(hostname, "UTF-8");
                URL url = new URL(endpointPrefix + encodedHost + "&type=A");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("Accept", "application/dns-json");
                conn.setConnectTimeout(2500);
                conn.setReadTimeout(2500);
                if (conn.getResponseCode() == 200) {
                    StringBuilder sb = new StringBuilder();
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            sb.append(line);
                        }
                    }
                    List<InetAddress> parsed = parseDohJsonAddresses(hostname, sb.toString());
                    if (!parsed.isEmpty()) {
                        return parsed;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        return Collections.emptyList();
    }

    static List<InetAddress> parseDohJsonAddresses(String hostname, String json) {
        if (json == null || json.isEmpty()) {
            return Collections.emptyList();
        }
        List<InetAddress> list = new ArrayList<>(4);
        Matcher matcher = DOH_IPV4_DATA_PATTERN.matcher(json);
        while (matcher.find()) {
            String ip = matcher.group(1);
            if (ip != null && !ip.isEmpty()) {
                try {
                    String[] parts = ip.split("\\.");
                    if (parts.length == 4) {
                        byte[] raw = new byte[4];
                        for (int i = 0; i < 4; i++) {
                            raw[i] = (byte) (Integer.parseInt(parts[i]) & 0xFF);
                        }
                        list.add(InetAddress.getByAddress(hostname, raw));
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return list;
    }

    public void invalidate(String hostname) {
        if (hostname == null || hostname.isEmpty()) return;
        cache.remove(hostname);
        negativeCache.remove(hostname);
    }

    public void clearCache() {
        cache.clear();
        negativeCache.clear();
    }

    static List<InetAddress> orderIpv4First(List<InetAddress> input) {
        if (input == null || input.isEmpty()) {
            return Collections.emptyList();
        }
        List<InetAddress> ipv4 = new ArrayList<>(input.size());
        List<InetAddress> others = new ArrayList<>(input.size());
        for (InetAddress addr : input) {
            if (addr instanceof Inet4Address) {
                ipv4.add(addr);
            } else if (addr != null) {
                others.add(addr);
            }
        }
        if (ipv4.isEmpty() || others.isEmpty()) {
            return Collections.unmodifiableList(new ArrayList<>(input));
        }
        List<InetAddress> result = new ArrayList<>(ipv4.size() + others.size());
        result.addAll(ipv4);
        result.addAll(others);
        return Collections.unmodifiableList(result);
    }

    /**
     * Создает OkHttp Dispatcher с повышенным лимитом параллельных запросов на хост
     * (в OkHttp по умолчанию maxRequestsPerHost = 5, чего недостаточно для HLS-сегментов + API).
     */
    public static Dispatcher createDispatcher(int maxRequests, int maxRequestsPerHost) {
        Dispatcher dispatcher = new Dispatcher();
        dispatcher.setMaxRequests(maxRequests);
        dispatcher.setMaxRequestsPerHost(maxRequestsPerHost);
        return dispatcher;
    }
}
