package com.example.animelib.util;

import com.example.animelib.R;
import com.example.animelib.AnimeLibApplication;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import com.example.animelib.api.ApiClientCore;
import com.example.animelib.api.ShikimoriApi;
import com.example.animelib.data.DatabaseManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class ImageLoader {
    private static final String NO_AVATAR_TAG = "__no_avatar__";
    private static final String NO_IMAGE_TAG = "__no_image__";
    private static final String DEFAULT_COVER_ORIGIN = "https://cover.imglib.info";
    private static final String DEFAULT_REFERER_CIS = "https://v5.animelib.org/";
    private static final String DEFAULT_REFERER_OTHER = "https://animelib.org/";
    public static final String IMAGE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; SM-G998B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
    public static final String IMAGE_ACCEPT_HEADER =
            "image/webp,image/png,image/jpeg,image/gif,*/*;q=0.8";
    private static final int DEFAULT_MAX_IMAGE_PX = 1280;
    private static final long MAX_DISK_CACHE_BYTES = 150L * 1024L * 1024L;
    private static final long TARGET_DISK_CACHE_BYTES = 120L * 1024L * 1024L;
    private static final long DISK_CACHE_TTL_MS = 14L * 24L * 60L * 60L * 1000L;
    private static final long TOUCH_INTERVAL_MS = 24L * 60L * 60L * 1000L;
    private static final int PRUNE_EVERY_N_WRITES = 40;
    private static final Pattern POSTER_NUMERIC_ID_PATTERN = Pattern.compile(
            "(?:^|/)(?:covers?|posters?|anime|titles?)/(\\d+)(?:[./_-]|$)"
    );
    private static final Pattern PURE_NUMERIC_FILE_PATTERN = Pattern.compile(
            "^(\\d+)(?:\\.(?:jpg|jpeg|png|webp))?$", Pattern.CASE_INSENSITIVE
    );

    private static volatile ImageLoader instance;
    private final LruCache<String, Bitmap> memoryCache;
    private final ExecutorService executor;
    private final ExecutorService avatarExecutor;
    private final ExecutorService diskMaintenanceExecutor;
    private final Map<String, List<ViewWaiter>> inFlightImages = new HashMap<>();
    private final Map<String, List<ViewWaiter>> inFlightAvatars = new HashMap<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile Context appContext;
    private volatile File cachedDiskCacheDir;
    private final AtomicInteger diskWritesSincePrune = new AtomicInteger(0);
    private final AtomicBoolean isPruningDiskCache = new AtomicBoolean(false);
    private final AtomicBoolean initialPruneScheduled = new AtomicBoolean(false);

    private static final View.OnAttachStateChangeListener IMAGE_SHIMMER_ATTACH_LISTENER =
            new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    if (v instanceof ImageView) {
                        ImageView iv = (ImageView) v;
                        if (iv.getDrawable() instanceof SkeletonHelper.SkeletonShimmerDrawable) {
                            ((SkeletonHelper.SkeletonShimmerDrawable) iv.getDrawable()).ensureStarted();
                        }
                    }
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    if (v instanceof ImageView) {
                        ImageView iv = (ImageView) v;
                        if (iv.getDrawable() instanceof SkeletonHelper.SkeletonShimmerDrawable) {
                            ((SkeletonHelper.SkeletonShimmerDrawable) iv.getDrawable()).stopAnimation();
                        }
                    }
                }
            };

    private interface AvatarCallback {
        void onComplete(Bitmap bitmap);
    }

    private static final class ViewWaiter {
        final WeakReference<ImageView> viewRef;
        final String expectedTag;
        final AvatarCallback callback;

        ViewWaiter(ImageView view, String expectedTag, AvatarCallback callback) {
            this.viewRef = new WeakReference<>(view);
            this.expectedTag = expectedTag;
            this.callback = callback;
        }

        boolean isStillRelevant() {
            ImageView iv = viewRef.get();
            if (iv == null) return false;
            Object currentTag = iv.getTag();
            return expectedTag.equals(currentTag);
        }
    }

    private ImageLoader() {
        final int maxMemory = (int) (Runtime.getRuntime().maxMemory() / 1024);
        final int cacheSize = Math.max(4096, maxMemory / 8); // 1/8 памяти под кэш
        memoryCache = new LruCache<String, Bitmap>(cacheSize) {
            @Override
            protected int sizeOf(String key, Bitmap bitmap) {
                return bitmap.getByteCount() / 1024;
            }
        };
        executor = Executors.newFixedThreadPool(Math.max(2, Runtime.getRuntime().availableProcessors()));
        avatarExecutor = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(() -> {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                } catch (Throwable ignored) {}
                r.run();
            }, "CommentAvatarLoader");
            t.setDaemon(true);
            return t;
        });
        diskMaintenanceExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(() -> {
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST);
                } catch (Throwable ignored) {}
                r.run();
            }, "ImageDiskCachePruner");
            t.setDaemon(true);
            return t;
        });
    }

    public static ImageLoader getInstance() {
        if (instance == null) {
            synchronized (ImageLoader.class) {
                if (instance == null) instance = new ImageLoader();
            }
        }
        return instance;
    }

    public static void init(Context context) {
        if (context != null) {
            ImageLoader loader = getInstance();
            loader.appContext = context.getApplicationContext();
            if (loader.initialPruneScheduled.compareAndSet(false, true)) {
                loader.scheduleDiskCachePruneIfNeeded(true);
            }
        }
    }

    private Context getAppContext() {
        if (appContext == null) {
            try {
                appContext = AnimeLibApplication.getInstance();
            } catch (Exception ignored) {}
        }
        return appContext;
    }

    private static void resetAlphaAndCancelAnimation(ImageView imageView) {
        imageView.animate().setListener(null).cancel();
        if (imageView.getAlpha() != 1f) {
            imageView.setAlpha(1f);
        }
    }

    public void loadInto(ImageView imageView, String url, int placeholderResId) {
        if (imageView == null) return;
        int placeholder = placeholderResId != 0 ? placeholderResId : R.drawable.skeleton_placeholder;
        String cleanUrl = url != null ? url.trim() : null;

        resetAlphaAndCancelAnimation(imageView);

        if (cleanUrl == null || cleanUrl.isEmpty()) {
            stopShimmerIfPresent(imageView);
            imageView.removeOnAttachStateChangeListener(IMAGE_SHIMMER_ATTACH_LISTENER);
            imageView.setTag(NO_IMAGE_TAG);
            imageView.setImageResource(placeholder);
            return;
        }

        // Check memory cache first
        Bitmap cached = memoryCache.get(cleanUrl);
        if (cached != null && !cached.isRecycled()) {
            stopShimmerIfPresent(imageView);
            imageView.removeOnAttachStateChangeListener(IMAGE_SHIMMER_ATTACH_LISTENER);
            imageView.setTag(cleanUrl);
            imageView.setImageBitmap(cached);
            return;
        }

        // Show animated rounded skeleton shimmer while loading
        stopShimmerIfPresent(imageView);
        try {
            SkeletonHelper.SkeletonShimmerDrawable shimmer = new SkeletonHelper.SkeletonShimmerDrawable(imageView.getContext());
            if (!imageView.isAttachedToWindow()) {
                shimmer.stopAnimation();
            }
            imageView.removeOnAttachStateChangeListener(IMAGE_SHIMMER_ATTACH_LISTENER);
            imageView.addOnAttachStateChangeListener(IMAGE_SHIMMER_ATTACH_LISTENER);
            imageView.setImageDrawable(shimmer);
        } catch (Exception e) {
            imageView.setImageResource(placeholder);
        }

        imageView.setTag(cleanUrl);

        final int maxTargetPx = resolveTargetMaxPx(imageView);

        final WeakReference<ImageView> imageViewRef = new WeakReference<>(imageView);
        AvatarCallback uiCallback = bitmap -> {
            ImageView targetView = imageViewRef.get();
            if (targetView == null) return;
            Object tag = targetView.getTag();
            if (cleanUrl.equals(tag)) {
                stopShimmerIfPresent(targetView);
                targetView.removeOnAttachStateChangeListener(IMAGE_SHIMMER_ATTACH_LISTENER);
                targetView.animate().setListener(null).cancel();
                if (bitmap != null && !bitmap.isRecycled()) {
                    targetView.setImageBitmap(bitmap);
                    long animDuration = 0L;
                    try {
                        animDuration = DesignTokens.animDuration(targetView.getContext(), R.integer.ds_anim_normal);
                    } catch (Exception ignored) {}
                    if (targetView.isAttachedToWindow() && targetView.isShown() && animDuration > 0L) {
                        targetView.setAlpha(0f);
                        targetView.animate()
                                .alpha(1f)
                                .setDuration(animDuration)
                                .setListener(new AnimatorListenerAdapter() {
                                    @Override
                                    public void onAnimationEnd(Animator animation) {
                                        ImageView iv = imageViewRef.get();
                                        if (iv != null) {
                                            iv.animate().setListener(null);
                                            iv.setAlpha(1f);
                                        }
                                    }

                                    @Override
                                    public void onAnimationCancel(Animator animation) {
                                        ImageView iv = imageViewRef.get();
                                        if (iv != null) {
                                            iv.animate().setListener(null);
                                            iv.setAlpha(1f);
                                        }
                                    }
                                })
                                .start();
                    } else {
                        targetView.setAlpha(1f);
                    }
                } else {
                    targetView.setAlpha(1f);
                    targetView.setImageResource(placeholder);
                }
            }
        };

        ViewWaiter waiter = new ViewWaiter(imageView, cleanUrl, uiCallback);
        synchronized (inFlightImages) {
            List<ViewWaiter> listeners = inFlightImages.get(cleanUrl);
            if (listeners != null) {
                listeners.add(waiter);
                return;
            }
            listeners = new ArrayList<>(2);
            listeners.add(waiter);
            inFlightImages.put(cleanUrl, listeners);
        }

        executor.submit(() -> {
            Bitmap bitmap = null;
            try {
                bitmap = downloadBitmap(cleanUrl, maxTargetPx, false, inFlightImages, cleanUrl);
                if (bitmap != null && !bitmap.isRecycled()) {
                    memoryCache.put(cleanUrl, bitmap);
                }
            } catch (Throwable ignored) {
            } finally {
                final Bitmap resultBitmap = bitmap;
                final List<ViewWaiter> callbacks;
                synchronized (inFlightImages) {
                    callbacks = inFlightImages.remove(cleanUrl);
                }
                if (callbacks != null && !callbacks.isEmpty()) {
                    mainHandler.post(() -> {
                        for (int i = 0, size = callbacks.size(); i < size; i++) {
                            callbacks.get(i).callback.onComplete(resultBitmap);
                        }
                    });
                }
            }
        });
    }

    private static int resolveTargetMaxPx(ImageView imageView) {
        if (imageView == null) return DEFAULT_MAX_IMAGE_PX;
        int w = imageView.getWidth();
        int h = imageView.getHeight();
        int max = Math.max(w, h);
        if (max <= 0 && imageView.getLayoutParams() != null) {
            max = Math.max(imageView.getLayoutParams().width, imageView.getLayoutParams().height);
        }
        if (max > 0) {
            return Math.max(256, Math.min(max * 2, DEFAULT_MAX_IMAGE_PX));
        }
        return DEFAULT_MAX_IMAGE_PX;
    }

    /**
     * Облегчённая загрузка маленьких аватарок (например, в комментариях) на выделенном фоновом пуле
     * с дедупликацией одинаковых URL и пониженным приоритетом потока, чтобы не конкурировать с плеером.
     */
    public void loadAvatarInto(ImageView imageView, String url, int placeholderResId, int targetSizePx) {
        loadAvatarInto(imageView, url, placeholderResId, targetSizePx, 0f);
    }

    /**
     * Облегчённая загрузка маленьких аватарок с однократным фоновым скруглением углов в Bitmap,
     * чтобы при скролле не включать тяжёлое аппаратное обрезание clipToOutline на каждом кадре.
     */
    public void loadAvatarInto(ImageView imageView, String url, int placeholderResId, int targetSizePx, float cornerRadiusPx) {
        if (imageView == null) return;
        int placeholder = placeholderResId != 0 ? placeholderResId : R.drawable.ic_avatar_placeholder;
        resetAlphaAndCancelAnimation(imageView);

        String cleanUrl = url != null ? url.trim() : null;
        if (cleanUrl == null || cleanUrl.isEmpty()) {
            if (!NO_AVATAR_TAG.equals(imageView.getTag()) || imageView.getDrawable() == null) {
                imageView.setTag(NO_AVATAR_TAG);
                imageView.setImageResource(placeholder);
            }
            return;
        }

        final int reqSize = targetSizePx > 0 ? targetSizePx : 96;
        final int roundedKey = cornerRadiusPx > 0f ? Math.round(cornerRadiusPx) : 0;
        final String cacheKey = roundedKey > 0
                ? (cleanUrl + "#av" + reqSize + "r" + roundedKey)
                : (cleanUrl + "#av" + reqSize);

        Bitmap cached = memoryCache.get(cacheKey);
        if (cached != null && !cached.isRecycled()) {
            imageView.setTag(cacheKey);
            imageView.setImageBitmap(cached);
            return;
        }

        if (!cacheKey.equals(imageView.getTag()) || imageView.getDrawable() == null) {
            imageView.setTag(cacheKey);
            imageView.setImageResource(placeholder);
        }

        final WeakReference<ImageView> avatarViewRef = new WeakReference<>(imageView);
        AvatarCallback uiCallback = bitmap -> {
            ImageView targetView = avatarViewRef.get();
            if (targetView == null) return;
            Object tag = targetView.getTag();
            if (cacheKey.equals(tag)) {
                if (bitmap != null && !bitmap.isRecycled()) {
                    targetView.setImageBitmap(bitmap);
                } else {
                    targetView.setImageResource(placeholder);
                }
            }
        };

        ViewWaiter waiter = new ViewWaiter(imageView, cacheKey, uiCallback);
        synchronized (inFlightAvatars) {
            List<ViewWaiter> listeners = inFlightAvatars.get(cacheKey);
            if (listeners != null) {
                listeners.add(waiter);
                return;
            }
            listeners = new ArrayList<>(2);
            listeners.add(waiter);
            inFlightAvatars.put(cacheKey, listeners);
        }

        avatarExecutor.submit(() -> {
            Bitmap result = null;
            try {
                Bitmap raw = downloadBitmap(cleanUrl, reqSize, true, inFlightAvatars, cacheKey);
                result = (raw != null && cornerRadiusPx > 0f)
                        ? createRoundedSquareBitmap(raw, reqSize, cornerRadiusPx)
                        : raw;
                if (result != raw && raw != null && !raw.isRecycled()) {
                    raw.recycle();
                }
                if (result != null && !result.isRecycled()) {
                    memoryCache.put(cacheKey, result);
                }
            } catch (Throwable ignored) {
            } finally {
                final Bitmap finalResult = result;
                final List<ViewWaiter> callbacks;
                synchronized (inFlightAvatars) {
                    callbacks = inFlightAvatars.remove(cacheKey);
                }
                if (callbacks != null && !callbacks.isEmpty()) {
                    mainHandler.post(() -> {
                        for (int i = 0, size = callbacks.size(); i < size; i++) {
                            callbacks.get(i).callback.onComplete(finalResult);
                        }
                    });
                }
            }
        });
    }

    private static Bitmap createRoundedSquareBitmap(Bitmap src, int targetSize, float cornerRadiusPx) {
        if (src == null || src.isRecycled() || targetSize <= 0) {
            return src;
        }
        int srcW = src.getWidth();
        int srcH = src.getHeight();
        if (srcW <= 0 || srcH <= 0) {
            return src;
        }
        try {
            Bitmap out = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(out);
            BitmapShader shader = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);

            float scale = Math.max((float) targetSize / srcW, (float) targetSize / srcH);
            float dx = (targetSize - srcW * scale) * 0.5f;
            float dy = (targetSize - srcH * scale) * 0.5f;
            Matrix matrix = new Matrix();
            matrix.setScale(scale, scale);
            matrix.postTranslate(dx, dy);
            shader.setLocalMatrix(matrix);

            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            paint.setShader(shader);
            float radius = Math.min(cornerRadiusPx, targetSize * 0.5f);
            canvas.drawRoundRect(new RectF(0f, 0f, targetSize, targetSize), radius, radius, paint);
            return out;
        } catch (OutOfMemoryError | RuntimeException e) {
            return src;
        }
    }

    private void stopShimmerIfPresent(ImageView imageView) {
        if (imageView != null && imageView.getDrawable() instanceof SkeletonHelper.SkeletonShimmerDrawable) {
            ((SkeletonHelper.SkeletonShimmerDrawable) imageView.getDrawable()).stopAnimation();
        }
    }

    private static Bitmap decodeSampledFile(String filePath, int reqSizePx) {
        if (filePath == null || filePath.isEmpty()) return null;
        int inSampleSize = 1;
        if (reqSizePx > 0) {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(filePath, bounds);
            int width = bounds.outWidth;
            int height = bounds.outHeight;
            if (height > reqSizePx || width > reqSizePx) {
                int halfH = height / 2;
                int halfW = width / 2;
                while ((halfH / inSampleSize) >= reqSizePx && (halfW / inSampleSize) >= reqSizePx) {
                    inSampleSize *= 2;
                }
            }
        }
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
                decodeOpts.inSampleSize = inSampleSize;
                decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                Bitmap decoded = BitmapFactory.decodeFile(filePath, decodeOpts);
                if (decoded != null) {
                    return decoded;
                }
                if (inSampleSize > 1) {
                    return BitmapFactory.decodeFile(filePath);
                }
                return null;
            } catch (OutOfMemoryError oom) {
                inSampleSize *= 2;
            }
        }
        return null;
    }

    private File getOrInitDiskCacheDir(Context context) {
        File dir = cachedDiskCacheDir;
        if (dir != null) {
            return dir;
        }
        if (context == null) return null;
        File created = new File(context.getCacheDir(), "image_disk_cache");
        if (!created.exists()) {
            //noinspection ResultOfMethodCallIgnored
            created.mkdirs();
        }
        cachedDiskCacheDir = created;
        return created;
    }

    public static String normalizeImageUrl(String src) {
        if (src == null) return null;
        String trimmed = src.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.startsWith("//")) {
            return "https:" + trimmed;
        }
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed;
        }
        return DEFAULT_COVER_ORIGIN + (trimmed.startsWith("/") ? "" : "/") + trimmed;
    }

    private static String extractOriginReferer(String rawUrl) {
        if (rawUrl == null) return null;
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) return null;
        int schemeIdx = trimmed.indexOf("://");
        if (schemeIdx <= 0) return null;
        int slashIdx = trimmed.indexOf('/', schemeIdx + 3);
        String origin = slashIdx > 0 ? trimmed.substring(0, slashIdx) : trimmed;
        if (origin.length() <= schemeIdx + 3) return null;
        return origin + "/";
    }

    private static boolean isLibImageHost(String lowerUrl) {
        return lowerUrl.contains("imglib.info")
                || lowerUrl.contains("cdnlibs.org")
                || lowerUrl.contains("lib.social")
                || lowerUrl.contains("animelib.")
                || lowerUrl.contains("anilib.")
                || lowerUrl.contains("mangalib.")
                || lowerUrl.contains("ranobelib.")
                || lowerUrl.contains("hentailib.")
                || lowerUrl.contains("slashlib.");
    }

    public static List<String> buildCandidateReferers(String urlStr, String rawSiteUrl, boolean isOtherRegion) {
        Set<String> candidates = new LinkedHashSet<>();
        String lower = urlStr != null ? urlStr.toLowerCase(Locale.ROOT) : "";

        if (ShikimoriApi.isShikimoriUrl(urlStr)) {
            candidates.add("");
        } else {
            String primary = isOtherRegion ? DEFAULT_REFERER_OTHER : DEFAULT_REFERER_CIS;
            String alternate = isOtherRegion ? DEFAULT_REFERER_CIS : DEFAULT_REFERER_OTHER;
            candidates.add(primary);
            String siteOriginReferer = extractOriginReferer(rawSiteUrl);
            if (siteOriginReferer != null) {
                candidates.add(siteOriginReferer);
            }
            candidates.add(alternate);
            if (!isLibImageHost(lower)) {
                candidates.add("");
            }
        }
        return new ArrayList<>(candidates);
    }

    static String resolveUserAgentForUrl(String urlStr) {
        if (ShikimoriApi.isShikimoriUrl(urlStr)) {
            return ShikimoriApi.SHIKIMORI_USER_AGENT;
        }
        return IMAGE_USER_AGENT;
    }

    static List<String> buildCandidateUserAgents(String urlStr) {
        if (ShikimoriApi.isShikimoriUrl(urlStr)) {
            return Arrays.asList(ShikimoriApi.SHIKIMORI_USER_AGENT, IMAGE_USER_AGENT);
        }
        return Arrays.asList(IMAGE_USER_AGENT);
    }

    static List<String> buildShikimoriTargetUrls(String primaryUrl) {
        List<String> targetUrls = new ArrayList<>(ShikimoriApi.SHIKIMORI_ORIGINS.length);
        if (primaryUrl == null || primaryUrl.isEmpty()) {
            return targetUrls;
        }
        if (ShikimoriApi.isShikimoriUrl(primaryUrl)) {
            int schemeEnd = primaryUrl.indexOf("://");
            if (schemeEnd >= 0) {
                int pathStart = primaryUrl.indexOf('/', schemeEnd + 3);
                String path = pathStart >= 0 ? primaryUrl.substring(pathStart) : "/";
                for (String origin : ShikimoriApi.SHIKIMORI_ORIGINS) {
                    targetUrls.add(origin + path);
                }
                return targetUrls;
            }
        }
        targetUrls.add(primaryUrl);
        return targetUrls;
    }

    private static List<String> resolveCandidateReferers(Context context, String urlStr) {
        String rawSiteUrl = null;
        boolean isOtherRegion = false;
        if (context != null) {
            try {
                DatabaseManager db = DatabaseManager.getInstance(context);
                rawSiteUrl = db.getCachedSiteUrlOrNull();
                if (rawSiteUrl == null || rawSiteUrl.trim().isEmpty()) {
                    rawSiteUrl = db.getSiteUrl();
                }
            } catch (Throwable ignored) {}
            try {
                isOtherRegion = SiteUtils.isOtherRegion(rawSiteUrl, context);
            } catch (Throwable ignored) {}
        }
        return buildCandidateReferers(urlStr, rawSiteUrl, isOtherRegion);
    }

    public static String resolveDefaultReferer(Context context, String urlStr) {
        if (ShikimoriApi.isShikimoriUrl(urlStr)) {
            return "";
        }
        List<String> candidates = resolveCandidateReferers(context, urlStr);
        for (int i = 0; i < candidates.size(); i++) {
            String candidate = candidates.get(i);
            if (candidate != null && !candidate.isEmpty()) {
                return candidate;
            }
        }
        return DEFAULT_REFERER_CIS;
    }

    private boolean hasLiveWaiter(Map<String, List<ViewWaiter>> inFlightMap, String requestKey) {
        if (inFlightMap == null || requestKey == null) return true;
        synchronized (inFlightMap) {
            List<ViewWaiter> list = inFlightMap.get(requestKey);
            if (list == null || list.isEmpty()) {
                return false;
            }
            for (int i = 0, size = list.size(); i < size; i++) {
                if (list.get(i).isStillRelevant()) {
                    return true;
                }
            }
            return false;
        }
    }

    private Bitmap downloadBitmap(String src, int reqSizePx, boolean skipPosterLookup,
                                  Map<String, List<ViewWaiter>> inFlightMap, String requestKey) {
        if (src == null || src.trim().isEmpty()) return null;
        if (!hasLiveWaiter(inFlightMap, requestKey)) return null;
        String cleanSrc = src.trim();

        // 1. Direct local file check
        if (cleanSrc.startsWith("/")) {
            try {
                File f = new File(cleanSrc);
                if (f.exists() && f.length() > 0) {
                    Bitmap bm = decodeSampledFile(cleanSrc, reqSizePx);
                    if (bm != null) return bm;
                }
            } catch (Throwable ignored) {}
        }
        if (cleanSrc.startsWith("file://")) {
            try {
                String path = cleanSrc.substring(7);
                File f = new File(path);
                if (f.exists() && f.length() > 0) {
                    Bitmap bm = decodeSampledFile(path, reqSizePx);
                    if (bm != null) return bm;
                }
            } catch (Throwable ignored) {}
        }

        Context context = getAppContext();

        // 2. Poster directory check (skip for comment avatars to avoid unnecessary external storage IPC)
        if (!skipPosterLookup && context != null) {
            File posterFile = findPosterFileInDirs(context, cleanSrc);
            if (posterFile != null) {
                try {
                    Bitmap bm = decodeSampledFile(posterFile.getAbsolutePath(), reqSizePx);
                    if (bm != null) return bm;
                } catch (Throwable ignored) {}
            }
        }

        // 3. Disk Cache check (by URL MD5 hash)
        File diskCacheFile = null;
        if (context != null) {
            try {
                File diskCacheDir = getOrInitDiskCacheDir(context);
                if (diskCacheDir != null) {
                    diskCacheFile = new File(diskCacheDir, hashKeyForDisk(cleanSrc));
                    if (diskCacheFile.exists() && diskCacheFile.length() > 0) {
                        Bitmap bm = decodeSampledFile(diskCacheFile.getAbsolutePath(), reqSizePx);
                        if (bm != null) {
                            long now = System.currentTimeMillis();
                            if (now - diskCacheFile.lastModified() > TOUCH_INTERVAL_MS) {
                                //noinspection ResultOfMethodCallIgnored
                                diskCacheFile.setLastModified(now);
                            }
                            return bm;
                        }
                        //noinspection ResultOfMethodCallIgnored
                        diskCacheFile.delete();
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 4. HTTP Download via shared OkHttpClient (FastDns DoH + IPv4-first + SSL redirects + Referer)
        String primaryUrl = normalizeImageUrl(cleanSrc);
        if (primaryUrl == null) return null;

        List<String> targetUrls = buildShikimoriTargetUrls(primaryUrl);

        for (int u = 0; u < targetUrls.size(); u++) {
            if (!hasLiveWaiter(inFlightMap, requestKey)) return null;
            String targetUrl = targetUrls.get(u);
            List<String> referers = resolveCandidateReferers(context, targetUrl);
            List<String> userAgents = buildCandidateUserAgents(targetUrl);
            for (int uaIdx = 0; uaIdx < userAgents.size(); uaIdx++) {
                String ua = userAgents.get(uaIdx);
                boolean useHttp1Fallback = uaIdx > 0 && ShikimoriApi.isShikimoriUrl(targetUrl);
                for (int r = 0; r < referers.size(); r++) {
                    if (!hasLiveWaiter(inFlightMap, requestKey)) return null;
                    Bitmap downloaded = fetchViaOkHttp(targetUrl, referers.get(r), ua, useHttp1Fallback, diskCacheFile, reqSizePx);
                    if (downloaded != null) return downloaded;
                }
            }
        }

        if (!hasLiveWaiter(inFlightMap, requestKey)) return null;
        // Final fallback via HttpURLConnection if OkHttp fails unexpectedly
        for (int u = 0; u < targetUrls.size(); u++) {
            if (!hasLiveWaiter(inFlightMap, requestKey)) return null;
            String targetUrl = targetUrls.get(u);
            String fallbackReferer = resolveDefaultReferer(context, targetUrl);
            Bitmap downloaded = fetchViaHttpUrlConnection(targetUrl, fallbackReferer, diskCacheFile, reqSizePx);
            if (downloaded != null) return downloaded;
        }
        return null;
    }

    private Bitmap fetchViaOkHttp(String urlStr, String referer, String userAgent, boolean useShikimoriHttp1,
                                  File diskCacheFile, int reqSizePx) {
        try {
            boolean isShikimori = ShikimoriApi.isShikimoriUrl(urlStr);
            OkHttpClient client = isShikimori
                    ? (useShikimoriHttp1 ? ApiClientCore.getSharedShikimoriHttp1Client() : ApiClientCore.getSharedShikimoriClient())
                    : ApiClientCore.getSharedHttpClient();
            boolean isBrowserUa = IMAGE_USER_AGENT.equals(userAgent);
            String currentUrl = urlStr;

            for (int redirectCount = 0; redirectCount <= 5; redirectCount++) {
                Request.Builder reqBuilder = new Request.Builder()
                        .url(currentUrl)
                        .header("User-Agent", userAgent)
                        .header("Accept", IMAGE_ACCEPT_HEADER)
                        .header("Accept-Language", "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7");

                if (isBrowserUa) {
                    reqBuilder.header("Sec-Fetch-Dest", "image")
                            .header("Sec-Fetch-Mode", "no-cors")
                            .header("Sec-Fetch-Site", "cross-site");
                }

                if (referer != null && !referer.isEmpty()) {
                    reqBuilder.header("Referer", referer);
                }

                try (Response response = client.newCall(reqBuilder.build()).execute()) {
                    int code = response.code();
                    if (isShikimori && (code == 301 || code == 302 || code == 303 || code == 307 || code == 308)) {
                        String nextUrl = ShikimoriApi.resolveSafeRedirectUrl(currentUrl, response.header("Location"));
                        if (nextUrl == null) {
                            return null;
                        }
                        currentUrl = nextUrl;
                        continue;
                    }
                    if (!response.isSuccessful() || response.body() == null) {
                        return null;
                    }
                    try (InputStream input = response.body().byteStream()) {
                        return decodeFromStreamWithDiskCache(input, diskCacheFile, reqSizePx);
                    }
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Bitmap fetchViaHttpUrlConnection(String urlStr, String referer, File diskCacheFile, int reqSizePx) {
        HttpURLConnection connection = null;
        InputStream input = null;
        try {
            URL url = new URL(urlStr);
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(7000);
            connection.setReadTimeout(10000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", resolveUserAgentForUrl(urlStr));
            connection.setRequestProperty("Accept", IMAGE_ACCEPT_HEADER);
            connection.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7");
            if (referer != null && !referer.isEmpty()) {
                connection.setRequestProperty("Referer", referer);
            }
            connection.connect();
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) return null;

            input = connection.getInputStream();
            return decodeFromStreamWithDiskCache(input, diskCacheFile, reqSizePx);
        } catch (Throwable ignored) {
            return null;
        } finally {
            try { if (input != null) input.close(); } catch (Exception ignored) {}
            if (connection != null) connection.disconnect();
        }
    }

    private Bitmap decodeFromStreamWithDiskCache(InputStream input, File diskCacheFile, int reqSizePx) {
        if (input == null) return null;
        if (diskCacheFile != null) {
            File tempFile = new File(
                    diskCacheFile.getParentFile(),
                    diskCacheFile.getName() + "." + Thread.currentThread().getId() + ".tmp"
            );
            FileOutputStream fos = null;
            long totalBytes = 0L;
            try {
                fos = new FileOutputStream(tempFile);
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    fos.write(buffer, 0, read);
                    totalBytes += read;
                }
                fos.flush();
                fos.close();
                fos = null;

                if (totalBytes <= 0L) {
                    //noinspection ResultOfMethodCallIgnored
                    tempFile.delete();
                    return null;
                }

                Bitmap decoded = decodeSampledFile(tempFile.getAbsolutePath(), reqSizePx);
                if (decoded == null) {
                    // Do not persist corrupt or HTML error responses to disk cache
                    //noinspection ResultOfMethodCallIgnored
                    tempFile.delete();
                    return null;
                }

                if (!tempFile.renameTo(diskCacheFile)) {
                    //noinspection ResultOfMethodCallIgnored
                    tempFile.delete();
                } else {
                    scheduleDiskCachePruneIfNeeded(false);
                }
                return decoded;
            } catch (Throwable ignored) {
                //noinspection ResultOfMethodCallIgnored
                tempFile.delete();
                return null;
            } finally {
                try { if (fos != null) fos.close(); } catch (Exception ignored) {}
            }
        } else {
            try {
                return BitmapFactory.decodeStream(input);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private void scheduleDiskCachePruneIfNeeded(boolean force) {
        if (!force && diskWritesSincePrune.incrementAndGet() < PRUNE_EVERY_N_WRITES) {
            return;
        }
        diskWritesSincePrune.set(0);
        if (!isPruningDiskCache.compareAndSet(false, true)) {
            return;
        }
        diskMaintenanceExecutor.execute(() -> {
            try {
                pruneDiskCacheBlocking();
            } catch (Throwable ignored) {
            } finally {
                isPruningDiskCache.set(false);
            }
        });
    }

    private void pruneDiskCacheBlocking() {
        Context ctx = getAppContext();
        File dir = getOrInitDiskCacheDir(ctx);
        if (dir == null || !dir.exists() || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return;

        long now = System.currentTimeMillis();
        List<File> survivors = new ArrayList<>(files.length);
        long totalBytes = 0L;

        for (File f : files) {
            if (f == null || !f.isFile()) continue;
            String name = f.getName();
            long ageMs = now - f.lastModified();
            if (name.endsWith(".tmp") && ageMs > 60_000L) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                continue;
            }
            if (ageMs > DISK_CACHE_TTL_MS) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                continue;
            }
            totalBytes += f.length();
            survivors.add(f);
        }

        if (totalBytes <= MAX_DISK_CACHE_BYTES) {
            return;
        }

        survivors.sort(Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < survivors.size() && totalBytes > TARGET_DISK_CACHE_BYTES; i++) {
            File f = survivors.get(i);
            long len = f.length();
            if (f.delete()) {
                totalBytes -= len;
            }
        }
    }

    private static String extractRecognizedPosterAnimeId(String src, String filename) {
        if (filename != null && !filename.isEmpty()) {
            Matcher mFile = PURE_NUMERIC_FILE_PATTERN.matcher(filename);
            if (mFile.matches()) {
                return mFile.group(1);
            }
        }
        if (src != null && !src.isEmpty()) {
            String withoutQuery = src;
            int qIdx = withoutQuery.indexOf('?');
            if (qIdx >= 0) withoutQuery = withoutQuery.substring(0, qIdx);
            Matcher mPath = POSTER_NUMERIC_ID_PATTERN.matcher(withoutQuery);
            if (mPath.find()) {
                return mPath.group(1);
            }
        }
        return null;
    }

    private File findPosterFileInDirs(Context context, String src) {
        if (context == null || src == null) return null;
        try {
            String filename = src;
            int lastSlash = src.lastIndexOf('/');
            if (lastSlash >= 0 && lastSlash < src.length() - 1) {
                filename = src.substring(lastSlash + 1);
            }
            int qIdx = filename.indexOf('?');
            if (qIdx > 0) filename = filename.substring(0, qIdx);

            File internalDir = new File(context.getFilesDir(), "cached_posters");
            File externalDir = context.getExternalFilesDir("cached_posters");

            List<File> dirs = new ArrayList<>();
            if (internalDir.exists()) dirs.add(internalDir);
            if (externalDir != null && externalDir.exists()) dirs.add(externalDir);

            String recognizedId = extractRecognizedPosterAnimeId(src, filename);

            for (File dir : dirs) {
                File exact = new File(dir, filename);
                if (exact.exists() && exact.length() > 0) return exact;

                if (!filename.endsWith(".jpg")) {
                    File jpg = new File(dir, filename + ".jpg");
                    if (jpg.exists() && jpg.length() > 0) return jpg;
                }

                if (recognizedId != null && !recognizedId.isEmpty()) {
                    File byId = new File(dir, recognizedId + ".jpg");
                    if (byId.exists() && byId.length() > 0) return byId;
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private String hashKeyForDisk(String key) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("MD5");
            digest.update(key.getBytes("UTF-8"));
            byte[] bytes = digest.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(key.hashCode());
        }
    }
}
