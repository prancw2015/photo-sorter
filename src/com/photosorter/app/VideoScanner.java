package com.photosorter.app;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Size;

import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Scans device videos via MediaStore, fingerprints exact duplicates using
 * exact file size + sampled SHA-256 (head + tail), and clusters duplicate sets.
 */
public class VideoScanner {

    public static final class VideoGroup {
        public final List<VideoItem> items;
        public final VideoItem best;

        public VideoGroup(List<VideoItem> items, VideoItem best) {
            this.items = items;
            this.best = best;
        }

        public long extraBytes() {
            long total = 0;
            for (VideoItem v : items) {
                if (v != best) total += v.sizeBytes;
            }
            return total;
        }
    }

    private final Context context;

    public VideoScanner(Context context) {
        this.context = context.getApplicationContext();
    }

    public List<VideoItem> queryAllVideos() {
        List<VideoItem> list = new ArrayList<>();
        ContentResolver cr = context.getContentResolver();
        Uri collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;

        List<String> proj = new ArrayList<>();
        proj.add(MediaStore.Video.Media._ID);
        proj.add(MediaStore.Video.Media.DISPLAY_NAME);
        proj.add(MediaStore.Video.Media.SIZE);
        proj.add(MediaStore.Video.Media.WIDTH);
        proj.add(MediaStore.Video.Media.HEIGHT);
        proj.add(MediaStore.Video.Media.DURATION);
        proj.add(MediaStore.Video.Media.DATE_ADDED);
        proj.add(MediaStore.Video.Media.DATE_MODIFIED);
        proj.add(MediaStore.Video.Media.BUCKET_DISPLAY_NAME);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            proj.add(MediaStore.Video.Media.RELATIVE_PATH);
        }

        String selection = MediaStore.Video.Media.SIZE + " > 0";
        String sort = MediaStore.Video.Media.SIZE + " DESC";

        try (Cursor c = cr.query(collection, proj.toArray(new String[0]), selection, null, sort)) {
            if (c == null) return list;
            int idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID);
            int nameCol = c.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME);
            int sizeCol = c.getColumnIndex(MediaStore.Video.Media.SIZE);
            int wCol = c.getColumnIndex(MediaStore.Video.Media.WIDTH);
            int hCol = c.getColumnIndex(MediaStore.Video.Media.HEIGHT);
            int durCol = c.getColumnIndex(MediaStore.Video.Media.DURATION);
            int daCol = c.getColumnIndex(MediaStore.Video.Media.DATE_ADDED);
            int dmCol = c.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED);
            int bucketCol = c.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME);
            int relCol = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH) : -1;

            while (c.moveToNext()) {
                long id = c.getLong(idCol);
                Uri uri = ContentUris.withAppendedId(collection, id);
                String name = nameCol >= 0 ? c.getString(nameCol) : null;
                long size = sizeCol >= 0 ? c.getLong(sizeCol) : 0;
                int w = wCol >= 0 ? c.getInt(wCol) : 0;
                int h = hCol >= 0 ? c.getInt(hCol) : 0;
                long dur = durCol >= 0 ? c.getLong(durCol) : 0;
                long da = daCol >= 0 ? c.getLong(daCol) : 0;
                long dm = dmCol >= 0 ? c.getLong(dmCol) : 0;
                String bucket = bucketCol >= 0 ? c.getString(bucketCol) : null;
                String rel = relCol >= 0 ? c.getString(relCol) : "";

                if ((bucket == null || bucket.isEmpty()) && rel != null && !rel.isEmpty()) {
                    String trimmed = rel.endsWith("/") ? rel.substring(0, rel.length() - 1) : rel;
                    int slash = trimmed.lastIndexOf('/');
                    bucket = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
                }

                list.add(new VideoItem(id, uri, name, bucket, rel, size, w, h, dur, da, dm));
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    /**
     * Only hashes videos whose exact byte size appears more than once — making
     * duplicate detection near-instant even with huge 4K videos!
     */
    public List<VideoGroup> findExactDuplicates(List<VideoItem> videos) {
        Map<Long, List<VideoItem>> bySize = new HashMap<>();
        for (VideoItem v : videos) {
            v.exactDuplicate = false;
            v.bestInGroup = false;
            v.groupId = -1;
            List<VideoItem> b = bySize.get(v.sizeBytes);
            if (b == null) {
                b = new ArrayList<>();
                bySize.put(v.sizeBytes, b);
            }
            b.add(v);
        }

        ContentResolver cr = context.getContentResolver();
        List<VideoGroup> groups = new ArrayList<>();
        int gid = 0;

        for (Map.Entry<Long, List<VideoItem>> entry : bySize.entrySet()) {
            List<VideoItem> sameSize = entry.getValue();
            if (sameSize.size() < 2) continue;

            Map<String, List<VideoItem>> byHash = new HashMap<>();
            for (VideoItem v : sameSize) {
                if (v.quickHash == null || v.quickHash.isEmpty()) {
                    v.quickHash = computePartialSha256(cr, v.uri, v.sizeBytes);
                }
                if (v.quickHash.isEmpty()) continue;
                v.analyzed = true;
                List<VideoItem> hList = byHash.get(v.quickHash);
                if (hList == null) {
                    hList = new ArrayList<>();
                    byHash.put(v.quickHash, hList);
                }
                hList.add(v);
            }

            for (List<VideoItem> dupes : byHash.values()) {
                if (dupes.size() < 2) continue;
                // Prefer oldest (original) file as the one to keep
                Collections.sort(dupes, new Comparator<VideoItem>() {
                    @Override
                    public int compare(VideoItem a, VideoItem b) {
                        return Long.compare(a.dateAddedSec, b.dateAddedSec);
                    }
                });
                VideoItem best = dupes.get(0);
                best.bestInGroup = true;
                for (VideoItem d : dupes) {
                    d.exactDuplicate = true;
                    d.groupId = gid;
                }
                gid++;
                groups.add(new VideoGroup(dupes, best));
            }
        }

        Collections.sort(groups, new Comparator<VideoGroup>() {
            @Override
            public int compare(VideoGroup a, VideoGroup b) {
                return Long.compare(b.extraBytes(), a.extraBytes());
            }
        });
        return groups;
    }

    public static Bitmap loadVideoThumb(Context ctx, VideoItem v, int sizePx) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return ctx.getContentResolver().loadThumbnail(v.uri, new Size(sizePx, sizePx), null);
            }
        } catch (Exception ignored) {
        }
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(ctx, v.uri);
            return mmr.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
        } catch (Exception ignored) {
            return null;
        } finally {
            try { mmr.release(); } catch (Exception ignored) {}
        }
    }

    private static String computePartialSha256(ContentResolver cr, Uri uri, long fileSize) {
        try (InputStream is = cr.openInputStream(uri)) {
            if (is == null) return "";
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16384];
            long read = 0;
            int n;
            while (read < 65536 && (n = is.read(buf)) != -1) {
                md.update(buf, 0, n);
                read += n;
            }
            if (fileSize > 131072) {
                long toSkip = Math.max(0, fileSize - read - 32768);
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
            StringBuilder sb = new StringBuilder(24);
            for (int i = 0; i < 12 && i < digest.length; i++) {
                sb.append(String.format(Locale.US, "%02x", digest[i]));
            }
            return sb.toString();
        } catch (Exception ignored) {
            return "";
        }
    }
}
