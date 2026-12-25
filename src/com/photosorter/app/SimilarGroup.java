package com.photosorter.app;

import java.util.List;

public class SimilarGroup {
    public final List<PhotoItem> items;
    public final PhotoItem best;
    public final boolean allExact;
    public final int avgSimilarity;

    public SimilarGroup(List<PhotoItem> items, PhotoItem best, boolean allExact, int avgSimilarity) {
        this.items = items;
        this.best = best;
        this.allExact = allExact;
        this.avgSimilarity = avgSimilarity;
    }

    public long extraBytes() {
        long total = 0;
        for (PhotoItem item : items) {
            if (item != best) {
                total += item.sizeBytes;
            }
        }
        return total;
    }

    public int extraCount() {
        return Math.max(0, items.size() - 1);
    }

    public String signature() {
        long[] ids = new long[items.size()];
        for (int i = 0; i < items.size(); i++) ids[i] = items.get(i).id;
        java.util.Arrays.sort(ids);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ids.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(ids[i]);
        }
        return sb.toString();
    }
}
