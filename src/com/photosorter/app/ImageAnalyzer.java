package com.photosorter.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure Java image hashing, bokeh-aware sharpness analysis, and clustering.
 * Kept free of Android UI dependencies so algorithms can be tested on the JVM.
 */
public final class ImageAnalyzer {

    private ImageAnalyzer() {}

    public static final class AnalysisResult {
        public final double rawSharpness;
        public final int clarityScore;
        public final double avgLuminance;
        public final boolean darkOrBlown;

        public AnalysisResult(double rawSharpness, int clarityScore, double avgLuminance, boolean darkOrBlown) {
            this.rawSharpness = rawSharpness;
            this.clarityScore = clarityScore;
            this.avgLuminance = avgLuminance;
            this.darkOrBlown = darkOrBlown;
        }
    }

    /**
     * Computes a 64-bit difference hash (dHash) from a 9x8 ARGB pixel array.
     * Comparing each pixel to its right neighbor makes it robust against slight
     * brightness shifts, resizing, and WhatsApp/JPEG re-compression.
     */
    public static long computeDHash9x8(int[] argb9x8) {
        long hash = 0L;
        int bit = 0;
        for (int y = 0; y < 8; y++) {
            int row = y * 9;
            for (int x = 0; x < 8; x++) {
                double left = luminance(argb9x8[row + x]);
                double right = luminance(argb9x8[row + x + 1]);
                if (left > right) {
                    hash |= (1L << bit);
                }
                bit++;
            }
        }
        return hash;
    }

    public static int hammingDistance(long a, long b) {
        return Long.bitCount(a ^ b);
    }

    public static int similarityPercent(long a, long b) {
        int dist = hammingDistance(a, b);
        return Math.round((64 - dist) * 100f / 64f);
    }

    public static double luminance(int argb) {
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return 0.299 * r + 0.587 * g + 0.114 * b;
    }

    /**
     * Computes a bokeh-aware sharpness score using a 3x3 tiled discrete Laplacian variance.
     * Taking a weighted blend of global variance and the top-3 sharpest tiles prevents
     * nice portraits with blurred backgrounds from being falsely flagged as blurry.
     */
    public static AnalysisResult analyzeSharpness(int[] argb, int width, int height) {
        if (width < 16 || height < 16 || argb == null || argb.length < width * height) {
            return new AnalysisResult(0.0, 0, 0.0, false);
        }

        int n = width * height;
        float[] gray = new float[n];
        double lumSum = 0.0;
        for (int i = 0; i < n; i++) {
            double lum = luminance(argb[i]);
            gray[i] = (float) lum;
            lumSum += lum;
        }
        double avgLum = lumSum / n;
        boolean darkOrBlown = (avgLum < 16.0 || avgLum > 244.0);

        // Compute tile variances in a 3x3 grid
        double[] tileVars = new double[9];
        int[] tileCounts = new int[9];
        double[] tileSums = new double[9];
        double[] tileSqSums = new double[9];

        double globalSum = 0.0;
        double globalSqSum = 0.0;
        int globalCount = 0;

        int tileW = Math.max(1, (width - 2) / 3);
        int tileH = Math.max(1, (height - 2) / 3);

        for (int y = 1; y < height - 1; y++) {
            int row = y * width;
            int ty = Math.min(2, (y - 1) / tileH);
            for (int x = 1; x < width - 1; x++) {
                int idx = row + x;
                // 4-neighbor Laplacian kernel: [0, 1, 0; 1, -4, 1; 0, 1, 0]
                double lap = gray[idx - width] + gray[idx + width] + gray[idx - 1] + gray[idx + 1] - 4.0 * gray[idx];
                double sq = lap * lap;
                globalSum += lap;
                globalSqSum += sq;
                globalCount++;

                int tx = Math.min(2, (x - 1) / tileW);
                int ti = ty * 3 + tx;
                tileSums[ti] += lap;
                tileSqSums[ti] += sq;
                tileCounts[ti]++;
            }
        }

        double globalVar = 0.0;
        if (globalCount > 0) {
            double mean = globalSum / globalCount;
            globalVar = Math.max(0.0, (globalSqSum / globalCount) - mean * mean);
        }

        int validTiles = 0;
        for (int i = 0; i < 9; i++) {
            if (tileCounts[i] > 16) {
                double mean = tileSums[i] / tileCounts[i];
                tileVars[i] = Math.max(0.0, (tileSqSums[i] / tileCounts[i]) - mean * mean);
                validTiles++;
            } else {
                tileVars[i] = 0.0;
            }
        }

        double combined = globalVar;
        if (validTiles >= 3) {
            Arrays.sort(tileVars);
            double top3Avg = (tileVars[8] + tileVars[7] + tileVars[6]) / 3.0;
            // Blend: strongly respects in-focus subject even with soft bokeh background
            combined = 0.45 * globalVar + 0.55 * top3Avg;
        }

        int clarity = normalizeClarity(combined);
        return new AnalysisResult(combined, clarity, avgLum, darkOrBlown);
    }

    /**
     * Smoothly maps raw Laplacian variance (typically 5..2500 on ~256px thumbnails)
     * into a human-friendly 0..100 clarity score.
     */
    public static int normalizeClarity(double rawVariance) {
        if (rawVariance <= 1.0) return 0;
        // log10(10)=1 -> ~5, log10(80)=1.9 -> ~30, log10(250)=2.4 -> ~48,
        // log10(800)=2.9 -> ~67, log10(2500)=3.4 -> ~85, log10(6000)=3.78 -> ~100
        double score = (Math.log10(rawVariance) - 0.9) * 35.0;
        if (score < 0.0) return 0;
        if (score > 100.0) return 100;
        return (int) Math.round(score);
    }

    /**
     * Clusters exact duplicates and visually similar photos while preventing
     * transitive drift (new items must match the group anchor within maxHammingDist).
     */
    public static List<SimilarGroup> clusterSimilar(List<PhotoItem> analyzedItems, int maxHammingDist) {
        List<PhotoItem> valid = new ArrayList<>();
        for (PhotoItem p : analyzedItems) {
            p.bestInGroup = false;
            p.exactDuplicate = false;
            p.similarityToBest = 0;
            if (p.analyzed) {
                valid.add(p);
            }
        }

        // First track exact duplicates by (sizeBytes + quickHash)
        Map<String, List<PhotoItem>> exactBuckets = new HashMap<>();
        for (PhotoItem p : valid) {
            if (p.quickHash != null && !p.quickHash.isEmpty()) {
                String key = p.sizeBytes + ":" + p.quickHash;
                List<PhotoItem> bucket = exactBuckets.get(key);
                if (bucket == null) {
                    bucket = new ArrayList<>();
                    exactBuckets.put(key, bucket);
                }
                bucket.add(p);
            }
        }

        // Mark exact duplicate flag for any bucket with >= 2 items
        Map<Long, String> idToExactKey = new HashMap<>();
        for (Map.Entry<String, List<PhotoItem>> e : exactBuckets.entrySet()) {
            if (e.getValue().size() >= 2) {
                for (PhotoItem p : e.getValue()) {
                    p.exactDuplicate = true;
                    idToExactKey.put(p.id, e.getKey());
                }
            }
        }

        // Sort newest / highest quality first so anchors are strong representatives
        valid.sort(new Comparator<PhotoItem>() {
            @Override
            public int compare(PhotoItem a, PhotoItem b) {
                return Double.compare(qualityScore(b), qualityScore(a));
            }
        });

        boolean[] assigned = new boolean[valid.size()];
        List<SimilarGroup> groups = new ArrayList<>();

        for (int i = 0; i < valid.size(); i++) {
            if (assigned[i]) continue;
            PhotoItem anchor = valid.get(i);
            List<PhotoItem> members = new ArrayList<>();
            members.add(anchor);
            assigned[i] = true;

            String anchorExact = idToExactKey.get(anchor.id);
            double anchorAR = anchor.aspectRatio();

            for (int j = i + 1; j < valid.size(); j++) {
                if (assigned[j]) continue;
                PhotoItem candidate = valid.get(j);

                String candExact = idToExactKey.get(candidate.id);
                boolean isExactPair = (anchorExact != null && anchorExact.equals(candExact));

                if (!isExactPair) {
                    // Reject wildly different aspect ratios (e.g. screenshot vs photo)
                    double candAR = candidate.aspectRatio();
                    if (anchorAR > 0.0 && candAR > 0.0) {
                        double ratioDiff = Math.abs(anchorAR - candAR) / Math.max(anchorAR, candAR);
                        if (ratioDiff > 0.20) continue;
                    }
                    int dist = hammingDistance(anchor.dHash, candidate.dHash);
                    if (dist > maxHammingDist) continue;
                }

                members.add(candidate);
                assigned[j] = true;
            }

            if (members.size() >= 2) {
                PhotoItem best = members.get(0);
                double bestQuality = qualityScore(best);
                for (int k = 1; k < members.size(); k++) {
                    PhotoItem m = members.get(k);
                    double q = qualityScore(m);
                    if (q > bestQuality) {
                        best = m;
                        bestQuality = q;
                    }
                }
                best.bestInGroup = true;
                best.similarityToBest = 100;

                boolean allExact = true;
                String bestExact = idToExactKey.get(best.id);
                int simSum = 0;
                int simCount = 0;

                for (PhotoItem m : members) {
                    if (m == best) continue;
                    String mExact = idToExactKey.get(m.id);
                    boolean exactWithBest = (bestExact != null && bestExact.equals(mExact));
                    if (!exactWithBest) {
                        allExact = false;
                        m.exactDuplicate = false;
                        m.similarityToBest = similarityPercent(best.dHash, m.dHash);
                    } else {
                        m.exactDuplicate = true;
                        m.similarityToBest = 100;
                    }
                    simSum += m.similarityToBest;
                    simCount++;
                }

                // Put best first in the group list for easy comparison
                members.remove(best);
                members.sort(new Comparator<PhotoItem>() {
                    @Override
                    public int compare(PhotoItem a, PhotoItem b) {
                        return Integer.compare(b.similarityToBest, a.similarityToBest);
                    }
                });
                members.add(0, best);

                int avgSim = simCount > 0 ? Math.round((float) simSum / simCount) : 100;
                groups.add(new SimilarGroup(members, best, allExact, avgSim));
            } else {
                anchor.exactDuplicate = false;
            }
        }

        // Sort groups: exact duplicates and largest recoverable space first
        Collections.sort(groups, new Comparator<SimilarGroup>() {
            @Override
            public int compare(SimilarGroup a, SimilarGroup b) {
                if (a.allExact != b.allExact) return a.allExact ? -1 : 1;
                return Long.compare(b.extraBytes(), a.extraBytes());
            }
        });

        return groups;
    }

    /**
     * Weighted quality metric to suggest the single best photo in a similar group:
     * combines sharpness (clarity), resolution (megapixels), and file size tie-breaker.
     */
    public static double qualityScore(PhotoItem p) {
        double mp = p.pixelCount() / 1_000_000.0;
        double cappedMp = Math.min(mp, 50.0);
        double sizeMb = Math.min(p.sizeBytes / (1024.0 * 1024.0), 30.0);
        return (p.clarityScore * 1.6) + (cappedMp * 3.0) + (sizeMb * 1.2);
    }
}
