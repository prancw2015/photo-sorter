package com.photosorter.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Generates a self-contained Arabic RTL HTML report saved locally into Downloads/PhotoSorter/
 * without requiring INTERNET or legacy broad storage permissions on Android 10+.
 */
public final class ReportExporter {

    public static final class ExportResult {
        public final Uri uri;
        public final String displayPath;
        public final String error;

        public ExportResult(Uri uri, String displayPath, String error) {
            this.uri = uri;
            this.displayPath = displayPath;
            this.error = error;
        }
    }

    private ReportExporter() {}

    public static ExportResult exportHtmlReport(
            Context ctx,
            String folderLabel,
            int totalScannedPhotos,
            List<SimilarGroup> similarGroups,
            List<PhotoItem> blurryPhotos,
            List<PhotoItem> screenshots,
            List<VideoItem> allVideos,
            List<VideoScanner.VideoGroup> dupVideoGroups) {

        String stamp = new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(new Date());
        String nowHuman = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
        String fileName = "PhotoSorter_Report_" + stamp + ".html";

        long extraSimBytes = 0;
        int extraSimCount = 0;
        for (SimilarGroup g : similarGroups) {
            extraSimBytes += g.extraBytes();
            extraSimCount += g.extraCount();
        }
        long blurryBytes = 0;
        for (PhotoItem p : blurryPhotos) blurryBytes += p.sizeBytes;
        long screenshotBytes = 0;
        for (PhotoItem p : screenshots) screenshotBytes += p.sizeBytes;
        long dupVidBytes = 0;
        int dupVidCount = 0;
        for (VideoScanner.VideoGroup vg : dupVideoGroups) {
            dupVidBytes += vg.extraBytes();
            dupVidCount += Math.max(0, vg.items.size() - 1);
        }

        StringBuilder html = new StringBuilder(16384);
        html.append("<!DOCTYPE html><html lang=\"ar\" dir=\"rtl\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>تقرير فراز الصور - ").append(esc(nowHuman)).append("</title>")
                .append("<style>")
                .append("body{font-family:system-ui,-apple-system,sans-serif;background:#f1f5f9;color:#0f172a;margin:0;padding:20px;line-height:1.5}")
                .append(".wrap{max-width:960px;margin:auto}")
                .append(".hdr{background:#1d4ed8;color:#fff;padding:20px;border-radius:16px;margin-bottom:16px}")
                .append(".hdr h1{margin:0 0 6px;font-size:22px}.hdr p{margin:0;opacity:.9;font-size:13px}")
                .append(".grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(160px,1fr));gap:10px;margin-bottom:16px}")
                .append(".kpi{background:#fff;padding:14px;border-radius:14px;border:1px solid #e2e8f0}")
                .append(".kpi b{display:block;font-size:22px;color:#0f172a}.kpi span{font-size:12px;color:#64748b}")
                .append(".card{background:#fff;padding:16px;border-radius:14px;border:1px solid #e2e8f0;margin-bottom:14px}")
                .append("h2{margin:0 0 10px;font-size:16px;color:#1e293b}")
                .append("table{width:100%;border-collapse:collapse;font-size:13px}")
                .append("th,td{padding:8px;border-bottom:1px solid #e2e8f0;text-align:right}")
                .append("th{background:#f8fafc;color:#475569}")
                .append(".best{background:#dcfce7;color:#166534;padding:2px 8px;border-radius:99px;font-weight:700;font-size:11px}")
                .append(".dup{background:#ffe4e6;color:#9f1239;padding:2px 8px;border-radius:99px;font-weight:700;font-size:11px}")
                .append(".blur{background:#fef3c7;color:#92400e;padding:2px 8px;border-radius:99px;font-weight:700;font-size:11px}")
                .append("</style></head><body><div class=\"wrap\">");

        html.append("<div class=\"hdr\"><h1>تقرير فرز الصور والفيديوهات — فراز الصور v2.0</h1>")
                .append("<p>تاريخ التقرير: ").append(esc(nowHuman))
                .append(" • النطاق: ").append(esc(folderLabel))
                .append(" • تم التوليد محليًا بدون إنترنت</p></div>");

        html.append("<div class=\"grid\">")
                .append(kpi(String.valueOf(totalScannedPhotos), "صور تم فحصها"))
                .append(kpi(similarGroups.size() + " (" + extraSimCount + " زيادة)", "مجموعات متشابهة • " + fmtBytes(extraSimBytes)))
                .append(kpi(String.valueOf(blurryPhotos.size()), "صور غير واضحة • " + fmtBytes(blurryBytes)))
                .append(kpi(String.valueOf(screenshots.size()), "لقطات شاشة • " + fmtBytes(screenshotBytes)))
                .append(kpi(dupVideoGroups.size() + " (" + dupVidCount + " زيادة)", "فيديوهات مكررة • " + fmtBytes(dupVidBytes)))
                .append("</div>");

        // Similar groups
        html.append("<div class=\"card\"><h2>الصور المتشابهة والمكررة (").append(similarGroups.size()).append(" مجموعة)</h2>");
        if (similarGroups.isEmpty()) {
            html.append("<p>لا توجد مجموعات متشابهة.</p>");
        } else {
            int limit = Math.min(similarGroups.size(), 200);
            for (int i = 0; i < limit; i++) {
                SimilarGroup g = similarGroups.get(i);
                html.append("<p><b>مجموعة #").append(i + 1).append("</b> — ")
                        .append(g.allExact ? "مطابقة تامة" : ("متشابهة " + g.avgSimilarity + "%"))
                        .append(" • مساحة الزيادة: ").append(fmtBytes(g.extraBytes())).append("</p>")
                        .append("<table><tr><th>الحالة</th><th>الملف</th><th>المجلد</th><th>الدقة</th><th>الحجم</th><th>الوضوح</th></tr>");
                for (PhotoItem p : g.items) {
                    html.append("<tr><td>")
                            .append(p.bestInGroup ? "<span class=\"best\">الأفضل</span>" : "<span class=\"dup\">زيادة</span>")
                            .append("</td><td>").append(esc(p.displayName))
                            .append("</td><td>").append(esc(p.folderName))
                            .append("</td><td>").append(esc(p.formattedResolution()))
                            .append("</td><td>").append(esc(p.formattedSize()))
                            .append("</td><td>").append(p.clarityScore).append("/100</td></tr>");
                }
                html.append("</table>");
            }
        }
        html.append("</div>");

        // Blurry photos
        html.append("<div class=\"card\"><h2>الصور غير الواضحة / المهزوزة (").append(blurryPhotos.size()).append(")</h2>");
        if (blurryPhotos.isEmpty()) {
            html.append("<p>لا توجد صور غير واضحة.</p>");
        } else {
            html.append("<table><tr><th>الحالة</th><th>الملف</th><th>المجلد</th><th>الحجم</th><th>الوضوح</th></tr>");
            int limit = Math.min(blurryPhotos.size(), 300);
            for (int i = 0; i < limit; i++) {
                PhotoItem p = blurryPhotos.get(i);
                String tag = p.darkOrBlown ? (p.avgLuminance < 16 ? "مظلمة جدًا" : "ساطعة جدًا") : "غير واضحة";
                html.append("<tr><td><span class=\"blur\">").append(tag).append("</span></td><td>")
                        .append(esc(p.displayName)).append("</td><td>").append(esc(p.folderName))
                        .append("</td><td>").append(esc(p.formattedSize())).append("</td><td>")
                        .append(p.clarityScore).append("/100</td></tr>");
            }
            html.append("</table>");
        }
        html.append("</div>");

        // Duplicate videos
        html.append("<div class=\"card\"><h2>الفيديوهات المكررة (").append(dupVideoGroups.size()).append(" مجموعة)</h2>");
        if (dupVideoGroups.isEmpty()) {
            html.append("<p>لا توجد فيديوهات مكررة.</p>");
        } else {
            for (int i = 0; i < dupVideoGroups.size(); i++) {
                VideoScanner.VideoGroup vg = dupVideoGroups.get(i);
                html.append("<p><b>فيديو مكرر #").append(i + 1).append("</b> — زيادة: ")
                        .append(fmtBytes(vg.extraBytes())).append("</p>")
                        .append("<table><tr><th>الحالة</th><th>الملف</th><th>المجلد</th><th>المدة</th><th>الحجم</th></tr>");
                for (VideoItem v : vg.items) {
                    html.append("<tr><td>")
                            .append(v.bestInGroup ? "<span class=\"best\">الأصل</span>" : "<span class=\"dup\">مكرر</span>")
                            .append("</td><td>").append(esc(v.displayName))
                            .append("</td><td>").append(esc(v.folderName))
                            .append("</td><td>").append(esc(v.formattedDuration()))
                            .append("</td><td>").append(esc(v.formattedSize())).append("</td></tr>");
                }
                html.append("</table>");
            }
        }
        html.append("</div></div></body></html>");

        byte[] bytes = html.toString().getBytes(StandardCharsets.UTF_8);

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver cr = ctx.getContentResolver();
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                values.put(MediaStore.Downloads.MIME_TYPE, "text/html");
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PhotoSorter");
                Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) return new ExportResult(null, null, "تعذر إنشاء ملف التقرير");
                try (OutputStream os = cr.openOutputStream(uri)) {
                    if (os == null) return new ExportResult(null, null, "تعذر الكتابة في ملف التقرير");
                    os.write(bytes);
                }
                return new ExportResult(uri, "Downloads/PhotoSorter/" + fileName, null);
            } else {
                File dir = new File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "PhotoSorter");
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, fileName);
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(bytes);
                }
                return new ExportResult(Uri.fromFile(f), f.getAbsolutePath(), null);
            }
        } catch (Exception e) {
            return new ExportResult(null, null, e.getMessage());
        }
    }

    private static String kpi(String val, String lbl) {
        return "<div class=\"kpi\"><b>" + esc(val) + "</b><span>" + esc(lbl) + "</span></div>";
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String fmtBytes(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        } else if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        } else if (bytes >= 1024L) {
            return String.format(Locale.US, "%d KB", Math.round(bytes / 1024.0));
        }
        return bytes + " B";
    }
}
