package com.example.animelib.util;

import com.example.animelib.R;
import com.example.animelib.AnimeLibApplication;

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
import android.widget.ImageView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ImageLoader {
    private static final String NO_AVATAR_TAG = "__no_avatar__";
    private static volatile ImageLoader instance;
    private final LruCache<String, Bitmap> memoryCache;
    private final ExecutorService executor;
    private final ExecutorService avatarExecutor;
    private final Map<String, List<AvatarCallback>> inFlightImages = new HashMap<>();
    private final Map<String, List<AvatarCallback>> inFlightAvatars = new HashMap<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Context appContext;
    private volatile File cachedDiskCacheDir;

    private interface AvatarCallback {
        void onComplete(Bitmap bitmap);
    }

    private ImageLoader() {
        final int maxMemory = (int) (Runtime.getRuntime().maxMemory() / 1024);
        final int cacheSize = maxMemory / 8; // 1/8 памяти под кэш
        memoryCache = new LruCache<String, Bitmap>(cacheSize) {
            @Override
            protected int sizeOf(String key, Bitmap bitmap) {
                return bitmap.getByteCount() / 1024;
            }
        };
        executor = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors());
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
            getInstance().appContext = context.getApplicationContext();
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

    public void loadInto(ImageView imageView, String url, int placeholderResId) {
        if (imageView == null) return;
        int placeholder = placeholderResId != 0 ? placeholderResId : R.drawable.skeleton_placeholder;

        // Check memory cache first
        if (url != null && !url.isEmpty()) {
            Bitmap cached = memoryCache.get(url);
            if (cached != null) {
                stopShimmerIfPresent(imageView);
                imageView.setImageBitmap(cached);
                return;
            }
        }

        if (url == null || url.isEmpty()) {
            stopShimmerIfPresent(imageView);
            imageView.setImageResource(placeholder);
            return;
        }

        // Show animated rounded skeleton shimmer while loading
        try {
            SkeletonHelper.SkeletonShimmerDrawable shimmer = new SkeletonHelper.SkeletonShimmerDrawable(imageView.getContext());
            imageView.setImageDrawable(shimmer);
        } catch (Exception e) {
            imageView.setImageResource(placeholder);
        }

        imageView.setTag(url);

        AvatarCallback uiCallback = bitmap -> {
            Object tag = imageView.getTag();
            if (url.equals(tag)) {
                stopShimmerIfPresent(imageView);
                if (bitmap != null) {
                    imageView.setAlpha(0f);
                    imageView.setImageBitmap(bitmap);
                    imageView.animate()
                            .alpha(1f)
                            .setDuration(DesignTokens.animDuration(imageView.getContext(), com.example.animelib.R.integer.ds_anim_normal))
                            .start();
                } else {
                    imageView.setImageResource(placeholder);
                }
            }
        };

        synchronized (inFlightImages) {
            List<AvatarCallback> listeners = inFlightImages.get(url);
            if (listeners != null) {
                listeners.add(uiCallback);
                return;
            }
            listeners = new ArrayList<>(2);
            listeners.add(uiCallback);
            inFlightImages.put(url, listeners);
        }

        executor.submit(() -> {
            Bitmap bitmap = downloadBitmap(url, 0, false);
            if (bitmap != null) {
                memoryCache.put(url, bitmap);
            }
            final List<AvatarCallback> callbacks;
            synchronized (inFlightImages) {
                callbacks = inFlightImages.remove(url);
            }
            if (callbacks != null && !callbacks.isEmpty()) {
                mainHandler.post(() -> {
                    for (int i = 0, size = callbacks.size(); i < size; i++) {
                        callbacks.get(i).onComplete(bitmap);
                    }
                });
            }
        });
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
        if (imageView.getAlpha() != 1f) {
            imageView.animate().cancel();
            imageView.setAlpha(1f);
        }

        if (url == null || url.isEmpty()) {
            if (!NO_AVATAR_TAG.equals(imageView.getTag()) || imageView.getDrawable() == null) {
                imageView.setTag(NO_AVATAR_TAG);
                imageView.setImageResource(placeholder);
            }
            return;
        }

        final int reqSize = targetSizePx > 0 ? targetSizePx : 96;
        final int roundedKey = cornerRadiusPx > 0f ? Math.round(cornerRadiusPx) : 0;
        final String cacheKey = roundedKey > 0
                ? (url + "#av" + reqSize + "r" + roundedKey)
                : (url + "#av" + reqSize);

        Bitmap cached = memoryCache.get(cacheKey);
        if (cached != null) {
            imageView.setTag(cacheKey);
            imageView.setImageBitmap(cached);
            return;
        }

        if (!cacheKey.equals(imageView.getTag()) || imageView.getDrawable() == null) {
            imageView.setTag(cacheKey);
            imageView.setImageResource(placeholder);
        }

        AvatarCallback uiCallback = bitmap -> {
            Object tag = imageView.getTag();
            if (cacheKey.equals(tag)) {
                if (bitmap != null) {
                    imageView.setImageBitmap(bitmap);
                } else {
                    imageView.setImageResource(placeholder);
                }
            }
        };

        synchronized (inFlightAvatars) {
            List<AvatarCallback> listeners = inFlightAvatars.get(cacheKey);
            if (listeners != null) {
                listeners.add(uiCallback);
                return;
            }
            listeners = new ArrayList<>(2);
            listeners.add(uiCallback);
            inFlightAvatars.put(cacheKey, listeners);
        }

        avatarExecutor.submit(() -> {
            Bitmap raw = downloadBitmap(url, reqSize, true);
            Bitmap result = (raw != null && cornerRadiusPx > 0f)
                    ? createRoundedSquareBitmap(raw, reqSize, cornerRadiusPx)
                    : raw;
            if (result != raw && raw != null && !raw.isRecycled()) {
                raw.recycle();
            }
            if (result != null) {
                memoryCache.put(cacheKey, result);
            }
            final List<AvatarCallback> callbacks;
            synchronized (inFlightAvatars) {
                callbacks = inFlightAvatars.remove(cacheKey);
            }
            if (callbacks != null && !callbacks.isEmpty()) {
                mainHandler.post(() -> {
                    for (int i = 0, size = callbacks.size(); i < size; i++) {
                        callbacks.get(i).onComplete(result);
                    }
                });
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
        if (reqSizePx <= 0) {
            return BitmapFactory.decodeFile(filePath);
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(filePath, bounds);
        int width = bounds.outWidth;
        int height = bounds.outHeight;
        int inSampleSize = 1;
        if (height > reqSizePx || width > reqSizePx) {
            int halfH = height / 2;
            int halfW = width / 2;
            while ((halfH / inSampleSize) >= reqSizePx && (halfW / inSampleSize) >= reqSizePx) {
                inSampleSize *= 2;
            }
        }
        BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
        decodeOpts.inSampleSize = inSampleSize;
        decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap decoded = BitmapFactory.decodeFile(filePath, decodeOpts);
        if (decoded == null) {
            return BitmapFactory.decodeFile(filePath);
        }
        return decoded;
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

    private Bitmap downloadBitmap(String src, int reqSizePx, boolean skipPosterLookup) {
        if (src == null || src.trim().isEmpty()) return null;

        // 1. Direct local file check
        if (src.startsWith("/")) {
            try {
                File f = new File(src);
                if (f.exists() && f.length() > 0) {
                    Bitmap bm = decodeSampledFile(src, reqSizePx);
                    if (bm != null) return bm;
                }
            } catch (Exception ignored) {}
        }
        if (src.startsWith("file://")) {
            try {
                String path = src.substring(7);
                File f = new File(path);
                if (f.exists() && f.length() > 0) {
                    Bitmap bm = decodeSampledFile(path, reqSizePx);
                    if (bm != null) return bm;
                }
            } catch (Exception ignored) {}
        }

        Context context = getAppContext();

        // 2. Poster directory check (skip for comment avatars to avoid unnecessary external storage IPC)
        if (!skipPosterLookup && context != null) {
            File posterFile = findPosterFileInDirs(context, src);
            if (posterFile != null) {
                try {
                    Bitmap bm = decodeSampledFile(posterFile.getAbsolutePath(), reqSizePx);
                    if (bm != null) return bm;
                } catch (Exception ignored) {}
            }
        }

        // 3. Disk Cache check (by URL MD5 hash)
        File diskCacheFile = null;
        if (context != null) {
            try {
                File diskCacheDir = getOrInitDiskCacheDir(context);
                if (diskCacheDir != null) {
                    diskCacheFile = new File(diskCacheDir, hashKeyForDisk(src));
                    if (diskCacheFile.exists() && diskCacheFile.length() > 0) {
                        Bitmap bm = decodeSampledFile(diskCacheFile.getAbsolutePath(), reqSizePx);
                        if (bm != null) return bm;
                    }
                }
            } catch (Exception ignored) {}
        }

        // 4. HTTP Download (if online)
        HttpURLConnection connection = null;
        InputStream input = null;
        FileOutputStream fos = null;
        try {
            String urlStr = src;
            if (urlStr.startsWith("//")) {
                urlStr = "https:" + urlStr;
            } else if (!urlStr.startsWith("http://") && !urlStr.startsWith("https://")) {
                urlStr = "https://animelib.me" + (urlStr.startsWith("/") ? "" : "/") + urlStr;
            }
            URL url = new URL(urlStr);
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(7000);
            connection.setReadTimeout(10000);
            connection.setInstanceFollowRedirects(true);
            connection.connect();
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) return null;

            input = connection.getInputStream();

            if (diskCacheFile != null) {
                File tempFile = new File(
                        diskCacheFile.getParentFile(),
                        diskCacheFile.getName() + "." + Thread.currentThread().getId() + ".tmp"
                );
                fos = new FileOutputStream(tempFile);
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    fos.write(buffer, 0, read);
                }
                fos.flush();
                fos.close();
                fos = null;

                File decodeTarget = diskCacheFile;
                if (!tempFile.renameTo(diskCacheFile)) {
                    if (diskCacheFile.exists() && diskCacheFile.length() > 0) {
                        // Another thread already wrote the cache file; remove our temp file
                        //noinspection ResultOfMethodCallIgnored
                        tempFile.delete();
                        decodeTarget = diskCacheFile;
                    } else {
                        decodeTarget = tempFile;
                    }
                }
                Bitmap decoded = decodeSampledFile(decodeTarget.getAbsolutePath(), reqSizePx);
                if (decodeTarget == tempFile) {
                    //noinspection ResultOfMethodCallIgnored
                    tempFile.delete();
                }
                return decoded;
            } else {
                return BitmapFactory.decodeStream(input);
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            try { if (fos != null) fos.close(); } catch (Exception ignored) {}
            try { if (input != null) input.close(); } catch (Exception ignored) {}
            if (connection != null) connection.disconnect();
        }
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

            for (File dir : dirs) {
                File exact = new File(dir, filename);
                if (exact.exists() && exact.length() > 0) return exact;

                if (!filename.endsWith(".jpg")) {
                    File jpg = new File(dir, filename + ".jpg");
                    if (jpg.exists() && jpg.length() > 0) return jpg;
                }

                String digits = src.replaceAll("[^0-9]", "");
                if (!digits.isEmpty()) {
                    File byId = new File(dir, digits + ".jpg");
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
