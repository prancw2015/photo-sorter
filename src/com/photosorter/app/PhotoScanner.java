package com.photosorter.app;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Queries device photos via MediaStore, computes hashes and sharpness scores on a
 * background thread with EXIF orientation support and bounded memory usage.
 */
public class PhotoScanner {

    public interface ProgressCallback {
        void onProgress(int done, int total, int cachedHits);
    }

    public static final class FolderInfo {
        public final String name;
        public final int count;

        public FolderInfo(String name, int count) {
            this.name = name;
            this.count = count;
        }
    }

    private final Context context;
    private volatile boolean cancelled;

    public PhotoScanner(Context context) {
        this.context = context.getApplicationContext();
    }

    public void cancel() {
        cancelled = true;
    }

    public List<PhotoItem> queryAllPhotos() {
        List<PhotoItem> list = new ArrayList<>();
        ContentResolver cr = context.getContentResolver();

        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        List<String> proj = new ArrayList<>();
        proj.add(MediaStore.Images.Media._ID);
        proj.add(MediaStore.Images.Media.DISPLAY_NAME);
        proj.add(MediaStore.Images.Media.SIZE);
        proj.add(MediaStore.Images.Media.WIDTH);
        proj.add(MediaStore.Images.Media.HEIGHT);
        proj.add(MediaStore.Images.Media.DATE_ADDED);
        proj.add(MediaStore.Images.Media.DATE_MODIFIED);
        proj.add(MediaStore.Images.Media.BUCKET_DISPLAY_NAME);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            proj.add(MediaStore.Images.Media.RELATIVE_PATH);
        }

        String selection = MediaStore.Images.Media.SIZE + " > 0";
        String sort = MediaStore.Images.Media.DATE_ADDED + " DESC";

        try (Cursor c = cr.query(collection, proj.toArray(new String[0]), selection, null, sort)) {
            if (c == null) return list;

            int idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID);
            int nameCol = c.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME);
            int sizeCol = c.getColumnIndex(MediaStore.Images.Media.SIZE);
            int wCol = c.getColumnIndex(MediaStore.Images.Media.WIDTH);
            int hCol = c.getColumnIndex(MediaStore.Images.Media.HEIGHT);
            int daCol = c.getColumnIndex(MediaStore.Images.Media.DATE_ADDED);
            int dmCol = c.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED);
            int bucketCol = c.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME);
            int relCol = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? c.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH) : -1;

            while (c.moveToNext()) {
                long id = c.getLong(idCol);
                Uri uri = ContentUris.withAppendedId(collection, id);
                String name = nameCol >= 0 ? c.getString(nameCol) : null;
                long size = sizeCol >= 0 ? c.getLong(sizeCol) : 0;
                int w = wCol >= 0 ? c.getInt(wCol) : 0;
                int h = hCol >= 0 ? c.getInt(hCol) : 0;
                long da = daCol >= 0 ? c.getLong(daCol) : 0;
                long dm = dmCol >= 0 ? c.getLong(dmCol) : 0;
                String bucket = bucketCol >= 0 ? c.getString(bucketCol) : null;
                String rel = relCol >= 0 ? c.getString(relCol) : "";

                if ((bucket == null || bucket.isEmpty()) && rel != null && !rel.isEmpty()) {
                    String trimmed = rel.endsWith("/") ? rel.substring(0, rel.length() - 1) : rel;
                    int slash = trimmed.lastIndexOf('/');
                    bucket = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
                }

                list.add(new PhotoItem(id, uri, name, bucket, rel, size, w, h, da, dm));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public static List<FolderInfo> extractFolders(List<PhotoItem> photos) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (PhotoItem p : photos) {
            Integer prev = counts.get(p.folderName);
            counts.put(p.folderName, prev == null ? 1 : prev + 1);
        }
        List<FolderInfo> folders = new ArrayList<>();
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            folders.add(new FolderInfo(e.getKey(), e.getValue()));
        }
        Collections.sort(folders, new Comparator<FolderInfo>() {
            @Override
            public int compare(FolderInfo a, FolderInfo b) {
                return Integer.compare(b.count, a.count);
            }
        });
        return folders;
    }

    public void analyzePhotos(List<PhotoItem> targets, ProgressCallback cb) {
        cancelled = false;
        ScanCache cache = new ScanCache(context);
        cache.load();

        int total = targets.size();
        int done = 0;
        int cachedHits = 0;
        int newlyAnalyzed = 0;

        ContentResolver cr = context.getContentResolver();

        for (PhotoItem p : targets) {
            if (cancelled) break;

            ScanCache.Entry cached = cache.getValid(p);
            if (cached != null) {
                p.dHash = cached.dHash;
                p.quickHash = cached.quickHash;
                p.blurRawScore = cached.blurRawScore;
                p.clarityScore = cached.clarityScore;
                p.avgLuminance = cached.avgLuminance;
                p.darkOrBlown = cached.darkOrBlown;
                p.analyzed = true;
                cachedHits++;
            } else {
                boolean ok = analyzeSingle(cr, p);
                if (ok) {
                    p.analyzed = true;
                    cache.put(p);
                    newlyAnalyzed++;
                }
            }

            done++;
            if (cb != null && (done == total || done % 3 == 0 || total <= 30)) {
                cb.onProgress(done, total, cachedHits);
            }
        }

        if (newlyAnalyzed > 0) {
            cache.save();
        }
    }

    private boolean analyzeSingle(ContentResolver cr, PhotoItem p) {
        Bitmap bmp = null;
        Bitmap small9x8 = null;
        try {
            // 1. Decode bounds first
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream is = cr.openInputStream(p.uri)) {
                if (is == null) return false;
                BitmapFactory.decodeStream(is, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false;

            // 2. Compute bounded sample size targeting ~256px max dimension
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            int sample = 1;
            while ((maxDim / sample) > 512) {
                sample *= 2;
            }

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            try (InputStream is = cr.openInputStream(p.uri)) {
                if (is == null) return false;
                bmp = BitmapFactory.decodeStream(is, null, opts);
            }
            if (bmp == null) return false;

            // 3. Apply EXIF rotation so dHash matches rotated copies correctly
            int rotation = readExifRotation(cr, p.uri);
            if (rotation != 0) {
                Matrix m = new Matrix();
                m.postRotate(rotation);
                Bitmap rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                if (rotated != bmp) {
                    bmp.recycle();
                    bmp = rotated;
                }
            }

            // Resize down cleanly to max 256px for consistent Laplacian variance across resolutions
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            int targetMax = 256;
            if (Math.max(bw, bh) > targetMax) {
                float scale = (float) targetMax / (float) Math.max(bw, bh);
                int nw = Math.max(16, Math.round(bw * scale));
                int nh = Math.max(16, Math.round(bh * scale));
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true);
                if (scaled != bmp) {
                    bmp.recycle();
                    bmp = scaled;
                }
            }

            int w = bmp.getWidth();
            int h = bmp.getHeight();
            int[] pixels = new int[w * h];
            bmp.getPixels(pixels, 0, w, 0, 0, w, h);

            ImageAnalyzer.AnalysisResult res = ImageAnalyzer.analyzeSharpness(pixels, w, h);
            p.blurRawScore = res.rawSharpness;
            p.clarityScore = res.clarityScore;
            p.avgLuminance = res.avgLuminance;
            p.darkOrBlown = res.darkOrBlown;

            small9x8 = Bitmap.createScaledBitmap(bmp, 9, 8, true);
            int[] p98 = new int[72];
            small9x8.getPixels(p98, 0, 9, 0, 0, 9, 8);
            p.dHash = ImageAnalyzer.computeDHash9x8(p98);

            // 4. Fast partial SHA-256 fingerprint for exact duplicate detection
            p.quickHash = computePartialSha256(cr, p.uri, p.sizeBytes);
            return true;
        } catch (OutOfMemoryError | Exception ignored) {
            return false;
        } finally {
            if (small9x8 != null && !small9x8.isRecycled()) small9x8.recycle();
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
        }
    }

    public static int readExifRotation(ContentResolver cr, Uri uri) {
        try (InputStream is = cr.openInputStream(uri)) {
            if (is == null) return 0;
            ExifInterface exif = new ExifInterface(is);
            int orient = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            switch (orient) {
                case ExifInterface.ORIENTATION_ROTATE_90:
                    return 90;
                case ExifInterface.ORIENTATION_ROTATE_180:
                    return 180;
                case ExifInterface.ORIENTATION_ROTATE_270:
                    return 270;
                default:
                    return 0;
            }
        } catch (Exception ignored) {
            return 0;
        }
    }

    private String computePartialSha256(ContentResolver cr, Uri uri, long fileSize) {
        try (InputStream is = cr.openInputStream(uri)) {
            if (is == null) return "";
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16384];
            long totalRead = 0;
            int n;
            // Read up to first 64KB + tail for ultra-fast exact fingerprinting
            while (totalRead < 65536 && (n = is.read(buf)) != -1) {
                md.update(buf, 0, n);
                totalRead += n;
            }
            if (fileSize > 131072) {
                long toSkip = Math.max(0, fileSize - totalRead - 32768);
                long skipped = 0;
                while (skipped < toSkip) {
                    long s = is.skip(toSkip - skipped);
                    if (s <= 0) break;
                    skipped += s;
                }
                while ((n = is.read(buf)) != -1) {
                    md.update(buf, 0, n);
                }
            }
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8 && i < digest.length; i++) {
                sb.append(String.format(java.util.Locale.US, "%02x", digest[i]));
            }
            return sb.toString();
        } catch (Exception ignored) {
            return "";
        }
    }
}
