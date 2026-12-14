package com.example.animelib.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.preference.PreferenceManager;
import android.util.Log;

import androidx.annotation.NonNull;

import com.example.animelib.api.ApiClientCore;
import com.example.animelib.models.UpdateInfo;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class UpdateManager {
    private static final String TAG = "UpdateManager";
    public static final String PREF_BETA_UPDATES = "pref_beta_updates";
    public static final String GITHUB_RELEASES_LIST_API = "https://api.github.com/repos/Fazer000/AnimeLib-Mobile/releases?per_page=15";
    public static final String GITHUB_RELEASES_LATEST_API = "https://api.github.com/repos/Fazer000/AnimeLib-Mobile/releases/latest";

    private static volatile UpdateInfo cachedLatestStable = null;
    private static volatile UpdateInfo cachedLatestBeta = null;
    private static volatile UpdateInfo cachedCurrentBeta = null;
    private static final java.util.Set<Call> activeCheckCalls =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    public interface CheckUpdateCallback {
        void onUpdateCheckResult(boolean hasUpdate, UpdateInfo updateInfo, String currentVersion);
        void onError(String errorMessage);
    }

    public static void cancelActiveCheck() {
        java.util.List<Call> snapshot = new ArrayList<>(activeCheckCalls);
        activeCheckCalls.clear();
        for (Call call : snapshot) {
            if (call != null) {
                try {
                    call.cancel();
                } catch (Exception ignored) {}
            }
        }
    }

    public static void cancelCall(Call call) {
        if (call == null) return;
        activeCheckCalls.remove(call);
        try {
            call.cancel();
        } catch (Exception ignored) {}
    }

    public static boolean isBetaUpdatesEnabled(Context context) {
        if (context == null) return false;
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext());
        return prefs.getBoolean(PREF_BETA_UPDATES, false);
    }

    public static void setBetaUpdatesEnabled(Context context, boolean enabled) {
        if (context == null) return;
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context.getApplicationContext());
        prefs.edit().putBoolean(PREF_BETA_UPDATES, enabled).apply();
    }

    public static String getCurrentVersion(Context context) {
        if (context != null) {
            try {
                PackageInfo pInfo = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
                if (pInfo.versionName != null && !pInfo.versionName.isEmpty()) {
                    return pInfo.versionName;
                }
            } catch (Exception e) {
                Log.e(TAG, "Error reading package info", e);
            }
        }
        String fallback = com.example.animelib.BuildConfig.VERSION_NAME;
        return (fallback != null && !fallback.isEmpty()) ? fallback : "2.0.0";
    }

    public static boolean isVersionBeta(String version) {
        if (version == null || version.trim().isEmpty()) return false;
        String lower = version.toLowerCase();
        return lower.contains("beta") || lower.contains("alpha") || lower.contains("rc") || lower.contains("preview");
    }

    public static boolean isCurrentVersionBeta(Context context) {
        return isVersionBeta(getCurrentVersion(context));
    }

    public static UpdateInfo getCachedLatestStable() {
        return cachedLatestStable;
    }

    public static UpdateInfo getCachedLatestBeta() {
        return cachedLatestBeta;
    }

    public static UpdateInfo getCachedCurrentBeta() {
        return cachedCurrentBeta != null ? cachedCurrentBeta : cachedLatestBeta;
    }

    public static Call checkForUpdates(Context context, OkHttpClient client, CheckUpdateCallback callback) {
        String currentVersion = getCurrentVersion(context);
        boolean allowBeta = isBetaUpdatesEnabled(context);

        OkHttpClient httpClient = client != null ? client : ApiClientCore.getSharedHttpClient();
        Request request = new Request.Builder()
                .url(GITHUB_RELEASES_LIST_API)
                .header("User-Agent", "AnimeLib-App")
                .header("Accept", "application/vnd.github.v3+json")
                .build();

        Call call = httpClient.newCall(request);
        activeCheckCalls.add(call);
        call.enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                activeCheckCalls.remove(call);
                if (call.isCanceled()) {
                    return;
                }
                Log.e(TAG, "Error fetching releases", e);
                // Fallback attempt with releases/latest
                fallbackToLatest(httpClient, currentVersion, callback);
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                activeCheckCalls.remove(call);
                if (call.isCanceled()) {
                    response.close();
                    return;
                }
                try (Response res = response) {
                    if (!res.isSuccessful()) {
                        if (res.code() == 404) {
                            fallbackToLatest(httpClient, currentVersion, callback);
                        } else if (callback != null) {
                            callback.onError("Ошибка GitHub API (HTTP " + res.code() + ")");
                        }
                        return;
                    }

                    try {
                        String jsonStr = res.body() != null ? res.body().string() : null;
                        if (jsonStr == null || jsonStr.isEmpty()) {
                            if (callback != null) callback.onError("Пустой ответ от сервера");
                            return;
                        }

                        JsonElement parsed = JsonParser.parseString(jsonStr);
                        List<UpdateInfo> releases = new ArrayList<>();

                        if (parsed.isJsonArray()) {
                            JsonArray arr = parsed.getAsJsonArray();
                            for (JsonElement item : arr) {
                                if (item.isJsonObject()) {
                                    JsonObject obj = item.getAsJsonObject();
                                    if (obj.has("draft") && obj.get("draft").getAsBoolean()) {
                                        continue;
                                    }
                                    UpdateInfo info = parseReleaseJsonObject(obj);
                                    if (info != null) {
                                        releases.add(info);
                                    }
                                }
                            }
                        } else if (parsed.isJsonObject()) {
                            UpdateInfo info = parseReleaseJsonObject(parsed.getAsJsonObject());
                            if (info != null) releases.add(info);
                        }

                        if (releases.isEmpty()) {
                            if (callback != null) {
                                callback.onUpdateCheckResult(false, null, currentVersion);
                            }
                            return;
                        }

                        UpdateInfo latestOverall = null;
                        UpdateInfo latestStable = null;
                        UpdateInfo latestBeta = null;
                        UpdateInfo exactCurrentBeta = null;

                        for (UpdateInfo info : releases) {
                            if (info.isBeta()) {
                                if (latestBeta == null || compareVersions(info.getTagName(), latestBeta.getTagName()) > 0) {
                                    latestBeta = info;
                                }
                                if (isVersionBeta(currentVersion)
                                        && compareVersions(info.getTagName(), currentVersion) == 0) {
                                    exactCurrentBeta = info;
                                }
                            } else {
                                if (latestStable == null || compareVersions(info.getTagName(), latestStable.getTagName()) > 0) {
                                    latestStable = info;
                                }
                            }

                            if (latestOverall == null || compareVersions(info.getTagName(), latestOverall.getTagName()) > 0) {
                                latestOverall = info;
                            }
                        }

                        cachedLatestStable = latestStable;
                        cachedLatestBeta = latestBeta;
                        cachedCurrentBeta = exactCurrentBeta != null ? exactCurrentBeta : latestBeta;

                        UpdateInfo targetUpdate;
                        if (allowBeta) {
                            targetUpdate = latestOverall;
                        } else {
                            targetUpdate = latestStable;
                        }

                        if (targetUpdate != null && latestStable != null && targetUpdate != latestStable) {
                            targetUpdate.setStableUpdateInfo(latestStable);
                        }

                        boolean hasUpdate = targetUpdate != null && isUpdateAvailable(currentVersion, targetUpdate.getTagName());

                        if (callback != null && !call.isCanceled()) {
                            callback.onUpdateCheckResult(hasUpdate, targetUpdate, currentVersion);
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Failed to parse releases response", e);
                        if (callback != null && !call.isCanceled()) {
                            callback.onError("Ошибка чтения данных обновления");
                        }
                    }
                }
            }
        });
        return call;
    }

    private static void fallbackToLatest(OkHttpClient client, String currentVersion, CheckUpdateCallback callback) {
        Request request = new Request.Builder()
                .url(GITHUB_RELEASES_LATEST_API)
                .header("User-Agent", "AnimeLib-App")
                .header("Accept", "application/vnd.github.v3+json")
                .build();

        Call fallbackCall = client.newCall(request);
        activeCheckCalls.add(fallbackCall);
        fallbackCall.enqueue(new Callback() {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e) {
                activeCheckCalls.remove(call);
                if (call.isCanceled()) {
                    return;
                }
                if (callback != null) {
                    callback.onError("Ошибка сети при проверке обновлений");
                }
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException {
                activeCheckCalls.remove(call);
                if (call.isCanceled()) {
                    response.close();
                    return;
                }
                try (Response res = response) {
                    if (!res.isSuccessful()) {
                        if (callback != null) {
                            if (res.code() == 404) {
                                callback.onUpdateCheckResult(false, null, currentVersion);
                            } else {
                                callback.onError("Ошибка GitHub API (HTTP " + res.code() + ")");
                            }
                        }
                        return;
                    }

                    try {
                        String jsonStr = res.body() != null ? res.body().string() : null;
                        if (jsonStr == null || jsonStr.isEmpty()) {
                            if (callback != null) callback.onError("Пустой ответ от сервера");
                            return;
                        }

                        JsonObject json = JsonParser.parseString(jsonStr).getAsJsonObject();
                        UpdateInfo updateInfo = parseReleaseJsonObject(json);

                        if (updateInfo != null) {
                            cachedLatestStable = updateInfo;
                            boolean hasUpdate = isUpdateAvailable(currentVersion, updateInfo.getTagName());
                            if (callback != null && !call.isCanceled()) {
                                callback.onUpdateCheckResult(hasUpdate, updateInfo, currentVersion);
                            }
                        } else if (callback != null && !call.isCanceled()) {
                            callback.onUpdateCheckResult(false, null, currentVersion);
                        }
                    } catch (Exception e) {
                        Log.e(TAG, "Error in fallback release parse", e);
                        if (callback != null && !call.isCanceled()) {
                            callback.onError("Ошибка чтения данных обновления");
                        }
                    }
                }
            }
        });
    }

    public static UpdateInfo parseReleaseJsonObject(JsonObject json) {
        if (json == null) return null;

        String tagName = json.has("tag_name") && !json.get("tag_name").isJsonNull() ? json.get("tag_name").getAsString() : "";
        String releaseName = json.has("name") && !json.get("name").isJsonNull() ? json.get("name").getAsString() : tagName;
        String body = json.has("body") && !json.get("body").isJsonNull() ? json.get("body").getAsString() : "Описание изменений отсутствует.";
        String publishedAt = json.has("published_at") && !json.get("published_at").isJsonNull() ? json.get("published_at").getAsString() : "";
        String htmlUrl = json.has("html_url") && !json.get("html_url").isJsonNull() ? json.get("html_url").getAsString() : "https://github.com/Fazer000/AnimeLib-Mobile";
        boolean isPrerelease = json.has("prerelease") && json.get("prerelease").getAsBoolean();

        boolean isBeta = isPrerelease || isVersionBeta(tagName) || isVersionBeta(releaseName);

        String apkUrl = "";
        long apkSize = 0;
        String apkSha256 = null;
        String bestAssetName = "";

        if (json.has("assets") && json.get("assets").isJsonArray()) {
            JsonArray assets = json.getAsJsonArray("assets");
            JsonObject bestAsset = null;
            int bestPriority = 0; // 0: none, 1: any .apk, 2: release .apk, 3: app-release.apk

            for (JsonElement assetElem : assets) {
                if (assetElem.isJsonObject()) {
                    JsonObject asset = assetElem.getAsJsonObject();
                    String name = asset.has("name") && !asset.get("name").isJsonNull() ? asset.get("name").getAsString() : "";
                    String downloadUrl = asset.has("browser_download_url") && !asset.get("browser_download_url").isJsonNull() ? asset.get("browser_download_url").getAsString() : "";

                    if (!isTrustedApkDownloadUrl(downloadUrl)) continue;

                    String lowerName = name.toLowerCase(java.util.Locale.ROOT);
                    if (lowerName.equals("app-release.apk") || downloadUrl.toLowerCase(java.util.Locale.ROOT).endsWith("/app-release.apk")) {
                        bestAsset = asset;
                        bestPriority = 3;
                        break;
                    } else if (lowerName.contains("release") && lowerName.endsWith(".apk") && bestPriority < 2) {
                        bestAsset = asset;
                        bestPriority = 2;
                    } else if (lowerName.endsWith(".apk") && bestPriority < 1) {
                        bestAsset = asset;
                        bestPriority = 1;
                    }
                }
            }

            if (bestAsset != null) {
                String candidateUrl = bestAsset.has("browser_download_url") && !bestAsset.get("browser_download_url").isJsonNull()
                        ? bestAsset.get("browser_download_url").getAsString()
                        : "";
                if (isTrustedApkDownloadUrl(candidateUrl)) {
                    apkUrl = candidateUrl;
                    apkSize = bestAsset.has("size") && !bestAsset.get("size").isJsonNull() ? bestAsset.get("size").getAsLong() : 0;
                    bestAssetName = bestAsset.has("name") && !bestAsset.get("name").isJsonNull() ? bestAsset.get("name").getAsString() : "";
                    if (bestAsset.has("digest") && !bestAsset.get("digest").isJsonNull()) {
                        apkSha256 = normalizeSha256Digest(bestAsset.get("digest").getAsString());
                    }
                }
            }
        }

        if (apkSha256 == null && !apkUrl.isEmpty()) {
            apkSha256 = extractSha256FromReleaseBody(body, bestAssetName);
        }

        UpdateInfo info = new UpdateInfo(tagName, releaseName, body, publishedAt, htmlUrl, apkUrl, apkSize, isBeta);
        info.setApkSha256(apkSha256);
        return info;
    }

    public static boolean isTrustedApkDownloadUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            return false;
        }
        okhttp3.HttpUrl parsed = okhttp3.HttpUrl.parse(url.trim());
        if (parsed == null || !"https".equalsIgnoreCase(parsed.scheme())) {
            return false;
        }
        String host = parsed.host().toLowerCase(java.util.Locale.ROOT);
        String path = parsed.encodedPath().toLowerCase(java.util.Locale.ROOT);
        if ("github.com".equals(host)) {
            return path.startsWith("/fazer000/animelib-mobile/releases/download/") && path.endsWith(".apk");
        }
        return "githubusercontent.com".equals(host) || host.endsWith(".githubusercontent.com");
    }

    public static boolean isTrustedApkRedirectUrl(okhttp3.HttpUrl url) {
        if (url == null || !"https".equalsIgnoreCase(url.scheme())) {
            return false;
        }
        String host = url.host().toLowerCase(java.util.Locale.ROOT);
        return "github.com".equals(host)
                || "githubusercontent.com".equals(host)
                || host.endsWith(".githubusercontent.com");
    }

    public static String normalizeSha256Digest(String raw) {
        if (raw == null) return null;
        String cleaned = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (cleaned.startsWith("sha256:")) {
            cleaned = cleaned.substring("sha256:".length()).trim();
        }
        if (cleaned.length() != 64) return null;
        for (int i = 0; i < 64; i++) {
            char c = cleaned.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) return null;
        }
        return cleaned;
    }

    private static String extractSha256FromReleaseBody(String body, String assetName) {
        if (body == null || body.isEmpty()) return null;
        try {
            if (assetName != null && !assetName.isEmpty()) {
                java.util.regex.Pattern byFile = java.util.regex.Pattern.compile(
                        "(?i)\\b([0-9a-f]{64})\\s+\\*?" + java.util.regex.Pattern.quote(assetName) + "\\b"
                );
                java.util.regex.Matcher m = byFile.matcher(body);
                if (m.find()) {
                    return normalizeSha256Digest(m.group(1));
                }
            }
            java.util.regex.Pattern labeled = java.util.regex.Pattern.compile(
                    "(?i)(?:sha-?256|checksum)\\s*[:=]\\s*`?([0-9a-f]{64})`?"
            );
            java.util.regex.Matcher m2 = labeled.matcher(body);
            if (m2.find()) {
                return normalizeSha256Digest(m2.group(1));
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public static boolean isUpdateAvailable(String currentVersion, String latestTag) {
        if (latestTag == null || latestTag.trim().isEmpty()) return false;
        return compareVersions(currentVersion, latestTag) < 0;
    }

    public static int compareVersions(String v1, String v2) {
        if (v1 == null && v2 == null) return 0;
        if (v1 == null) return -1;
        if (v2 == null) return 1;

        String clean1 = cleanVersion(v1);
        String clean2 = cleanVersion(v2);

        boolean isBeta1 = isVersionBeta(v1);
        boolean isBeta2 = isVersionBeta(v2);

        String numOnly1 = clean1.replaceAll("-.*", "");
        String numOnly2 = clean2.replaceAll("-.*", "");

        String[] parts1 = numOnly1.split("\\.");
        String[] parts2 = numOnly2.split("\\.");

        int maxLength = Math.max(parts1.length, parts2.length);
        for (int i = 0; i < maxLength; i++) {
            int p1 = i < parts1.length ? parseVersionPart(parts1[i]) : 0;
            int p2 = i < parts2.length ? parseVersionPart(parts2[i]) : 0;

            if (p1 != p2) {
                return Integer.compare(p1, p2);
            }
        }

        // Major.Minor.Patch are identical
        if (isBeta1 && !isBeta2) {
            return -1; // 1.0.1-beta is older than 1.0.1 stable
        } else if (!isBeta1 && isBeta2) {
            return 1;  // 1.0.1 stable is newer than 1.0.1-beta
        }

        if (isBeta1 && isBeta2) {
            return comparePrereleaseSuffix(extractPrereleaseSuffix(clean1), extractPrereleaseSuffix(clean2));
        }

        return 0;
    }

    private static String extractPrereleaseSuffix(String cleanVersion) {
        if (cleanVersion == null) return "";
        int dashIdx = cleanVersion.indexOf('-');
        if (dashIdx >= 0 && dashIdx + 1 < cleanVersion.length()) {
            return cleanVersion.substring(dashIdx + 1).trim().toLowerCase(java.util.Locale.ROOT);
        }
        return cleanVersion.replaceAll("^[0-9.]+", "").trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static int getPrereleaseStageRank(String suffix) {
        if (suffix == null || suffix.isEmpty()) return 0;
        if (suffix.contains("alpha")) return 1;
        if (suffix.contains("beta")) return 2;
        if (suffix.contains("preview")) return 3;
        if (suffix.contains("rc")) return 4;
        return 2;
    }

    private static int comparePrereleaseSuffix(String s1, String s2) {
        if (s1.equals(s2)) return 0;
        int rank1 = getPrereleaseStageRank(s1);
        int rank2 = getPrereleaseStageRank(s2);
        if (rank1 != rank2) {
            return Integer.compare(rank1, rank2);
        }
        String[] tokens1 = s1.split("[._\\-]+");
        String[] tokens2 = s2.split("[._\\-]+");
        int maxLen = Math.max(tokens1.length, tokens2.length);
        for (int i = 0; i < maxLen; i++) {
            String t1 = i < tokens1.length ? tokens1[i] : "";
            String t2 = i < tokens2.length ? tokens2[i] : "";
            if (t1.equals(t2)) continue;
            // Handle tokens like "beta1" vs "beta2" or pure numbers "1" vs "2" / "10"
            Integer n1 = extractTrailingOrFullInt(t1);
            Integer n2 = extractTrailingOrFullInt(t2);
            if (n1 != null && n2 != null && stripDigits(t1).equals(stripDigits(t2))) {
                int cmp = Integer.compare(n1, n2);
                if (cmp != 0) return cmp;
            } else if (t1.isEmpty()) {
                return -1;
            } else if (t2.isEmpty()) {
                return 1;
            } else {
                int cmp = t1.compareTo(t2);
                if (cmp != 0) return cmp;
            }
        }
        return 0;
    }

    private static Integer extractTrailingOrFullInt(String token) {
        if (token == null || token.isEmpty()) return null;
        int i = token.length() - 1;
        while (i >= 0 && Character.isDigit(token.charAt(i))) {
            i--;
        }
        if (i == token.length() - 1) return null;
        try {
            return Integer.parseInt(token.substring(i + 1));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String stripDigits(String token) {
        return token == null ? "" : token.replaceAll("[0-9]+$", "");
    }

    public static String cleanVersion(String version) {
        if (version == null) return "0.0.0";
        String clean = version.trim();
        if (clean.startsWith("v") || clean.startsWith("V")) {
            clean = clean.substring(1);
        }
        return clean;
    }

    private static int parseVersionPart(String part) {
        try {
            String num = part.replaceAll("[^0-9].*", "");
            return num.isEmpty() ? 0 : Integer.parseInt(num);
        } catch (Exception e) {
            return 0;
        }
    }
}
