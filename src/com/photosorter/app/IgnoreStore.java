package com.photosorter.app;

import android.content.Context;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.HashSet;
import java.util.Set;

/**
 * Persistent local whitelist for photos, videos, and similar-group signatures
 * that the user chooses to keep/ignore in future scans.
 */
public class IgnoreStore {

    private static final String FILE_NAME = "ignored_whitelist_v2.tsv";

    private final File file;
    private final Set<Long> ignoredPhotos = new HashSet<>();
    private final Set<Long> ignoredVideos = new HashSet<>();
    private final Set<String> ignoredGroups = new HashSet<>();

    public IgnoreStore(Context context) {
        this.file = new File(context.getFilesDir(), FILE_NAME);
        load();
    }

    public synchronized void load() {
        ignoredPhotos.clear();
        ignoredVideos.clear();
        ignoredGroups.clear();
        if (!file.exists()) return;
        try (BufferedReader br = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("P\t")) {
                    ignoredPhotos.add(Long.parseLong(line.substring(2).trim()));
                } else if (line.startsWith("V\t")) {
                    ignoredVideos.add(Long.parseLong(line.substring(2).trim()));
                } else if (line.startsWith("G\t")) {
                    ignoredGroups.add(line.substring(2).trim());
                }
            }
        } catch (Exception ignored) {
        }
    }

    private synchronized void save() {
        try (BufferedWriter bw = new BufferedWriter(new FileWriter(file))) {
            for (Long id : ignoredPhotos) {
                bw.write("P\t" + id);
                bw.newLine();
            }
            for (Long id : ignoredVideos) {
                bw.write("V\t" + id);
                bw.newLine();
            }
            for (String sig : ignoredGroups) {
                bw.write("G\t" + sig);
                bw.newLine();
            }
        } catch (Exception ignored) {
        }
    }

    public synchronized boolean isPhotoIgnored(long id) {
        return ignoredPhotos.contains(id);
    }

    public synchronized boolean isVideoIgnored(long id) {
        return ignoredVideos.contains(id);
    }

    public synchronized boolean isGroupIgnored(String sig) {
        return ignoredGroups.contains(sig);
    }

    public synchronized void ignorePhoto(long id) {
        if (ignoredPhotos.add(id)) save();
    }

    public synchronized void ignoreVideo(long id) {
        if (ignoredVideos.add(id)) save();
    }

    public synchronized void ignoreGroup(String sig) {
        if (sig != null && !sig.isEmpty() && ignoredGroups.add(sig)) save();
    }

    public synchronized void clearAll() {
        ignoredPhotos.clear();
        ignoredVideos.clear();
        ignoredGroups.clear();
        save();
    }

    public synchronized int totalCount() {
        return ignoredPhotos.size() + ignoredVideos.size() + ignoredGroups.size();
    }

    public synchronized int photoCount() { return ignoredPhotos.size(); }
    public synchronized int videoCount() { return ignoredVideos.size(); }
    public synchronized int groupCount() { return ignoredGroups.size(); }
}
