package com.photosorter.app;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;

import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Memory-safe asynchronous thumbnail loader with an LRU cache.
 */
public class ThumbLoader {

    private final ContentResolver resolver;
    private final LruCache<Long, Bitmap> cache;
    private final ExecutorService executor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public ThumbLoader(Context context) {
        this.resolver = context.getContentResolver();
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024L);
        int cacheKb = Math.max(8192, Math.min(32768, maxKb / 8));
        this.cache = new LruCache<Long, Bitmap>(cacheKb) {
            @Override
            protected int sizeOf(Long key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };
        this.executor = Executors.newFixedThreadPool(3);
    }

    public void load(final PhotoItem item, final ImageView target, final int sizePx) {
        target.setTag(item.id);
        Bitmap cached = cache.get(item.id);
        if (cached != null && !cached.isRecycled()) {
            target.setImageBitmap(cached);
            return;
        }
        target.setImageDrawable(null);

        executor.execute(new Runnable() {
            @Override
            public void run() {
                if (!Long.valueOf(item.id).equals(target.getTag())) return;
                final Bitmap bmp = decodeThumb(item, sizePx);
                if (bmp != null) {
                    cache.put(item.id, bmp);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (Long.valueOf(item.id).equals(target.getTag())) {
                                target.setImageBitmap(bmp);
                            }
                        }
                    });
                }
            }
        });
    }

    public Bitmap loadFullSync(PhotoItem item, int maxSide) {
        Bitmap bmp = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream is = resolver.openInputStream(item.uri)) {
                if (is == null) return null;
                BitmapFactory.decodeStream(is, null, bounds);
            }
            int sample = 1;
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            while (maxDim / sample > maxSide * 2) sample *= 2;

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            try (InputStream is = resolver.openInputStream(item.uri)) {
                if (is == null) return null;
                bmp = BitmapFactory.decodeStream(is, null, opts);
            }
            if (bmp != null) {
                int rot = PhotoScanner.readExifRotation(resolver, item.uri);
                if (rot != 0) {
                    Matrix m = new Matrix();
                    m.postRotate(rot);
                    Bitmap rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                    if (rotated != bmp) {
                        bmp.recycle();
                        bmp = rotated;
                    }
                }
            }
        } catch (Exception | OutOfMemoryError ignored) {
        }
        return bmp;
    }

    private Bitmap decodeThumb(PhotoItem item, int sizePx) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return resolver.loadThumbnail(item.uri, new Size(sizePx, sizePx), null);
            }
        } catch (Exception ignored) {
        }
        return loadFullSync(item, sizePx);
    }

    public void loadVideo(final Context ctx, final VideoItem item, final ImageView target, final int sizePx) {
        final long key = -item.id - 1000L; // avoid colliding with image IDs
        target.setTag(key);
        Bitmap cached = cache.get(key);
        if (cached != null && !cached.isRecycled()) {
            target.setImageBitmap(cached);
            return;
        }
        target.setImageDrawable(null);
        executor.execute(new Runnable() {
            @Override
            public void run() {
                if (!Long.valueOf(key).equals(target.getTag())) return;
                final Bitmap bmp = VideoScanner.loadVideoThumb(ctx, item, sizePx);
                if (bmp != null) {
                    cache.put(key, bmp);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (Long.valueOf(key).equals(target.getTag())) {
                                target.setImageBitmap(bmp);
                            }
                        }
                    });
                }
            }
        });
    }

    public void shutdown() {
        executor.shutdownNow();
        cache.evictAll();
    }
}
