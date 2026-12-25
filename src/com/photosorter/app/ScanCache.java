package com.photosorter.app;

import android.content.Context;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.HashMap;
import java.util.Map;

/**
 * Lightweight persistent cache in app-private storage so re-scanning a large
 * gallery only re-analyzes new or modified photos.
 */
public class ScanCache {

    private static final String CACHE_FILE = "scan_cache_v1.tsv";

    public static final class Entry {
        public final long dateModifiedSec;
        public final long sizeBytes;
        public final long dHash;
        public final String quickHash;
        public final double blurRawScore;
        public final int clarityScore;
        public final double avgLuminance;
        public final boolean darkOrBlown;

        public Entry(long dateModifiedSec, long sizeBytes, long dHash, String quickHash,
                     double blurRawScore, int clarityScore, double avgLuminance, boolean darkOrBlown) {
            this.dateModifiedSec = dateModifiedSec;
            this.sizeBytes = sizeBytes;
            this.dHash = dHash;
            this.quickHash = quickHash;
            this.blurRawScore = blurRawScore;
            this.clarityScore = clarityScore;
            this.avgLuminance = avgLuminance;
            this.darkOrBlown = darkOrBlown;
        }
    }

    private final File file;
    private final Map<Long, Entry> map = new HashMap<>();

    public ScanCache(Context context) {
        this.file = new File(context.getFilesDir(), CACHE_FILE);
    }

    public synchronized void load() {
        map.clear();
        if (!file.exists()) return;
        try (BufferedReader br = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = br.readLine()) != null) {
                String[] parts = line.split("\t");
                if (parts.length < 9) continue;
                try {
                    long id = Long.parseLong(parts[0]);
                    long dateMod = Long.parseLong(parts[1]);
                    long size = Long.parseLong(parts[2]);
                    long dHash = Long.parseLong(parts[3]);
                    String qHash = parts[4];
                    double raw = Double.parseDouble(parts[5]);
                    int clarity = Integer.parseInt(parts[6]);
                    double lum = Double.parseDouble(parts[7]);
                    boolean dark = "1".equals(parts[8]);
                    map.put(id, new Entry(dateMod, size, dHash, qHash, raw, clarity, lum, dark));
                } catch (NumberFormatException ignored) {
                }
            }
        } catch (Exception ignored) {
        }
    }

    public synchronized Entry getValid(PhotoItem p) {
        Entry e = map.get(p.id);
        if (e != null && e.dateModifiedSec == p.dateModifiedSec && e.sizeBytes == p.sizeBytes) {
            return e;
        }
        return null;
    }

    public synchronized void put(PhotoItem p) {
        String qh = p.quickHash != null ? p.quickHash.replace('\t', '_') : "";
        map.put(p.id, new Entry(
                p.dateModifiedSec,
                p.sizeBytes,
                p.dHash,
                qh,
                p.blurRawScore,
                p.clarityScore,
                p.avgLuminance,
                p.darkOrBlown));
    }

    public synchronized void save() {
        try (BufferedWriter bw = new BufferedWriter(new FileWriter(file))) {
            for (Map.Entry<Long, Entry> me : map.entrySet()) {
                Entry e = me.getValue();
                bw.write(me.getKey() + "\t"
                        + e.dateModifiedSec + "\t"
                        + e.sizeBytes + "\t"
                        + e.dHash + "\t"
                        + e.quickHash + "\t"
                        + e.blurRawScore + "\t"
                        + e.clarityScore + "\t"
                        + e.avgLuminance + "\t"
                        + (e.darkOrBlown ? "1" : "0"));
                bw.newLine();
            }
        } catch (Exception ignored) {
        }
    }
}
