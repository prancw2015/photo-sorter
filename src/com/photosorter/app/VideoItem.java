package com.photosorter.app;

import android.net.Uri;
import java.util.Locale;

public class VideoItem {
    public final long id;
    public final Uri uri;
    public final String displayName;
    public final String folderName;
    public final String relativePath;
    public final long sizeBytes;
    public final int width;
    public final int height;
    public final long durationMs;
    public final long dateAddedSec;
    public final long dateModifiedSec;

    public String quickHash = "";
    public boolean analyzed;
    public boolean exactDuplicate;
    public boolean bestInGroup;
    public int groupId = -1;
    public boolean selected;

    public VideoItem(long id, Uri uri, String displayName, String folderName, String relativePath,
                     long sizeBytes, int width, int height, long durationMs,
                     long dateAddedSec, long dateModifiedSec) {
        this.id = id;
        this.uri = uri;
        this.displayName = displayName != null ? displayName : ("VID_" + id);
        this.folderName = folderName != null && !folderName.isEmpty() ? folderName : "أخرى";
        this.relativePath = relativePath != null ? relativePath : "";
        this.sizeBytes = sizeBytes;
        this.width = width;
        this.height = height;
        this.durationMs = durationMs;
        this.dateAddedSec = dateAddedSec;
        this.dateModifiedSec = dateModifiedSec;
    }

    public String formattedSize() {
        if (sizeBytes >= 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f GB", sizeBytes / (1024.0 * 1024.0 * 1024.0));
        } else if (sizeBytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0));
        } else if (sizeBytes >= 1024L) {
            return String.format(Locale.US, "%d KB", Math.round(sizeBytes / 1024.0));
        }
        return sizeBytes + " B";
    }

    public String formattedDuration() {
        long totalSec = Math.max(0L, durationMs / 1000L);
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        if (h > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        }
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    public String formattedResolution() {
        if (width <= 0 || height <= 0) return "غير معروف";
        return width + "×" + height;
    }
}
