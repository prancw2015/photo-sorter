package com.photosorter.app;

import android.net.Uri;

public class PhotoItem {
    public final long id;
    public final Uri uri;
    public final String displayName;
    public final String folderName;
    public final String relativePath;
    public final long sizeBytes;
    public final int width;
    public final int height;
    public final long dateAddedSec;
    public final long dateModifiedSec;

    public long dHash;
    public String quickHash;
    public double blurRawScore;
    public int clarityScore; // 0..100
    public double avgLuminance; // 0..255
    public boolean darkOrBlown;
    public boolean analyzed;

    // UI / grouping state
    public boolean selected;
    public boolean bestInGroup;
    public boolean exactDuplicate;
    public int similarityToBest;

    public PhotoItem(
            long id,
            Uri uri,
            String displayName,
            String folderName,
            String relativePath,
            long sizeBytes,
            int width,
            int height,
            long dateAddedSec,
            long dateModifiedSec) {
        this.id = id;
        this.uri = uri;
        this.displayName = displayName != null ? displayName : ("IMG_" + id);
        this.folderName = folderName != null && !folderName.isEmpty() ? folderName : "أخرى";
        this.relativePath = relativePath != null ? relativePath : "";
        this.sizeBytes = sizeBytes;
        this.width = width;
        this.height = height;
        this.dateAddedSec = dateAddedSec;
        this.dateModifiedSec = dateModifiedSec;
    }

    public long pixelCount() {
        return (long) Math.max(width, 0) * (long) Math.max(height, 0);
    }

    public double aspectRatio() {
        if (width <= 0 || height <= 0) return 0.0;
        return (double) width / (double) height;
    }

    public String formattedSize() {
        if (sizeBytes >= 1024L * 1024L * 1024L) {
            return String.format(java.util.Locale.US, "%.2f GB", sizeBytes / (1024.0 * 1024.0 * 1024.0));
        } else if (sizeBytes >= 1024L * 1024L) {
            return String.format(java.util.Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0));
        } else if (sizeBytes >= 1024L) {
            return String.format(java.util.Locale.US, "%d KB", Math.round(sizeBytes / 1024.0));
        }
        return sizeBytes + " B";
    }

    public String formattedResolution() {
        if (width <= 0 || height <= 0) return "غير معروف";
        return width + "×" + height;
    }

    public boolean isScreenshot() {
        String f = folderName.toLowerCase(java.util.Locale.US);
        String r = relativePath.toLowerCase(java.util.Locale.US);
        String n = displayName.toLowerCase(java.util.Locale.US);
        return f.contains("screenshot") || f.contains("screen_shot") || f.contains("لقط")
                || r.contains("screenshot") || n.startsWith("screenshot");
    }
}
