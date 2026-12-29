package com.photosorter.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.PendingIntent;
import android.app.RecoverableSecurityException;
import android.content.ContentResolver;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_MEDIA_PERM = 101;
    private static final int REQ_TRASH = 202;
    private static final int REQ_DELETE_FALLBACK = 203;

    // Similarity & blur thresholds
    private static final int SIM_STRICT = 5;    // ~92%+
    private static final int SIM_BALANCED = 8;  // ~88%+
    private static final int SIM_BROAD = 12;    // ~81%+

    private static final int BLUR_STRICT = 30;
    private static final int BLUR_BALANCED = 42;
    private static final int BLUR_SENSITIVE = 52;

    private static final long LARGE_PHOTO_BYTES = 2L * 1024L * 1024L; // 2 MB

    // Tabs
    private static final int TAB_SUMMARY = 0;
    private static final int TAB_SIMILAR = 1;
    private static final int TAB_BLURRY = 2;
    private static final int TAB_SCREEN_LARGE = 3;
    private static final int TAB_VIDEOS = 4;

    // Sub-filters
    private static final int SL_ALL = 0;
    private static final int SL_SCREENSHOTS = 1;
    private static final int SL_LARGE = 2;

    private static final int VID_ALL = 0;
    private static final int VID_DUPES = 1;
    private static final int VID_LARGE = 2;

    // Sort modes
    private static final int SORT_CLARITY_ASC = 0;
    private static final int SORT_SIZE_DESC = 1;
    private static final int SORT_DATE_DESC = 2;
    private static final int SORT_DATE_ASC = 3;
    private static final int SORT_DURATION_DESC = 4;

    // Theme colors
    private int cBgScreen, cBgSurface, cBgSurfaceAlt, cBorder;
    private int cTextPrimary, cTextSecondary, cTextMuted;
    private int cPrimary, cPrimarySoft, cTeal, cTealSoft;
    private int cSuccess, cSuccessSoft, cWarning, cWarningSoft, cDanger, cDangerSoft;

    private Handler mainHandler;
    private ExecutorService bgExec;
    private ThumbLoader thumbLoader;
    private IgnoreStore ignoreStore;
    private PhotoScanner currentScanner;

    // Data state
    private List<PhotoItem> allDevicePhotos = new ArrayList<>();
    private List<VideoItem> allDeviceVideos = new ArrayList<>();
    private List<PhotoScanner.FolderInfo> folders = new ArrayList<>();
    private List<PhotoItem> scannedPhotos = new ArrayList<>();
    private List<SimilarGroup> similarGroups = new ArrayList<>();
    private List<PhotoItem> blurryPhotos = new ArrayList<>();
    private List<PhotoItem> screenshotPhotos = new ArrayList<>();
    private List<PhotoItem> largePhotos = new ArrayList<>();
    private List<VideoScanner.VideoGroup> dupVideoGroups = new ArrayList<>();

    private List<PhotoItem> pendingTrashPhotos = new ArrayList<>();
    private List<VideoItem> pendingTrashVideos = new ArrayList<>();

    // UI filter state
    private String selectedFolder = null;
    private int maxHamming = SIM_BALANCED;
    private int blurThreshold = BLUR_BALANCED;
    private int currentTab = TAB_SUMMARY;
    private int screenLargeFilter = SL_ALL;
    private int videoFilter = VID_ALL;
    private int photoSort = SORT_SIZE_DESC;
    private int blurrySort = SORT_CLARITY_ASC;
    private int videoSort = SORT_SIZE_DESC;
    private String searchQuery = "";
    private boolean hasScanned = false;
    private boolean isScanning = false;
    private boolean animateNextContent = false;

    // Root views
    private LinearLayout rootLayout;
    private LinearLayout headerContainer;
    private LinearLayout contentContainer;
    private LinearLayout bottomBar;
    private TextView bottomSummaryText;

    // Dynamic widgets
    private ProgressBar progressBar;
    private TextView progressLabel;
    private TextView progressSubLabel;
    private ScrollView resultsScrollView;
    private LinearLayout resultsBody;
    private int savedScrollY = 0;
    private int savedScrollTab = -1;

    // In-app updater state (GitHub-only; no media ever leaves device)
    private volatile boolean checkingUpdate = false;
    private volatile AppUpdater.UpdateInfo availableUpdate = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FirebaseHelper.init(this);

        mainHandler = new Handler(Looper.getMainLooper());
        bgExec = Executors.newSingleThreadExecutor();
        thumbLoader = new ThumbLoader(this);
        ignoreStore = new IgnoreStore(this);

        loadColors();
        buildShell();
        refreshUI();
        checkForAppUpdate(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!isScanning && hasAnyMediaPermission() && allDevicePhotos.isEmpty() && allDeviceVideos.isEmpty()) {
            loadMediaIndexAsync();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (currentScanner != null) currentScanner.cancel();
        if (thumbLoader != null) thumbLoader.shutdown();
        if (bgExec != null) bgExec.shutdownNow();
    }

    private void loadColors() {
        cBgScreen = getColor(R.color.bg_screen);
        cBgSurface = getColor(R.color.bg_surface);
        cBgSurfaceAlt = getColor(R.color.bg_surface_alt);
        cBorder = getColor(R.color.border_subtle);
        cTextPrimary = getColor(R.color.text_primary);
        cTextSecondary = getColor(R.color.text_secondary);
        cTextMuted = getColor(R.color.text_muted);
        cPrimary = getColor(R.color.accent_primary);
        cPrimarySoft = getColor(R.color.accent_primary_soft);
        cTeal = getColor(R.color.accent_teal);
        cTealSoft = getColor(R.color.accent_teal_soft);
        cSuccess = getColor(R.color.accent_success);
        cSuccessSoft = getColor(R.color.accent_success_soft);
        cWarning = getColor(R.color.accent_warning);
        cWarningSoft = getColor(R.color.accent_warning_soft);
        cDanger = getColor(R.color.accent_danger);
        cDangerSoft = getColor(R.color.accent_danger_soft);
    }

    private void buildShell() {
        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        rootLayout.setBackgroundColor(cBgScreen);
        rootLayout.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);

        rootLayout.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top, bottom, left, right;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    android.graphics.Insets sb = insets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    top = sb.top;
                    bottom = sb.bottom;
                    left = sb.left;
                    right = sb.right;
                } else {
                    top = insets.getSystemWindowInsetTop();
                    bottom = insets.getSystemWindowInsetBottom();
                    left = insets.getSystemWindowInsetLeft();
                    right = insets.getSystemWindowInsetRight();
                }
                v.setPadding(left, top, right, bottom);
                return insets;
            }
        });

        headerContainer = new LinearLayout(this);
        headerContainer.setOrientation(LinearLayout.VERTICAL);
        headerContainer.setPadding(dp(16), dp(12), dp(16), dp(8));
        rootLayout.addView(headerContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        contentContainer = new LinearLayout(this);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        rootLayout.addView(contentContainer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Sticky bottom selection bar
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setBackground(UiHelper.roundRectBorder(cBgSurface, cBorder, dp(1), dp(0)));
        bottomBar.setPadding(dp(16), dp(12), dp(16), dp(12));
        bottomBar.setVisibility(View.GONE);
        bottomBar.setElevation(dp(10));

        LinearLayout infoCol = new LinearLayout(this);
        infoCol.setOrientation(LinearLayout.VERTICAL);
        bottomSummaryText = UiHelper.makeText(this, "", cTextPrimary, 13, true);
        TextView safeNote = UiHelper.makeText(this, "نقل آمن لسلة المهملات (استرجاع خلال 30 يوم)", cTextMuted, 11, false);
        infoCol.addView(bottomSummaryText);
        infoCol.addView(safeNote);
        bottomBar.addView(infoCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView clearBtn = UiHelper.makeText(this, "إلغاء", cTextSecondary, 12, true);
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setPadding(dp(12), dp(9), dp(12), dp(9));
        clearBtn.setBackground(UiHelper.rippleRoundRect(cBgSurfaceAlt, UiHelper.withAlpha(cTextMuted, 40), dp(10)));
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearAllSelections();
            }
        });
        LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clearLp.setMarginEnd(dp(8));
        bottomBar.addView(clearBtn, clearLp);

        LinearLayout trashBtn = new LinearLayout(this);
        trashBtn.setOrientation(LinearLayout.HORIZONTAL);
        trashBtn.setGravity(Gravity.CENTER);
        trashBtn.setPadding(dp(14), dp(9), dp(14), dp(9));
        trashBtn.setBackground(UiHelper.rippleRoundRect(cDanger, UiHelper.withAlpha(Color.WHITE, 60), dp(12)));
        trashBtn.addView(UiHelper.makeIcon(this, R.drawable.ic_trash, Color.WHITE, 16));
        TextView trashTxt = UiHelper.makeText(this, " نقل للسلة", Color.WHITE, 13, true);
        trashBtn.addView(trashTxt);
        trashBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmAndTrashSelected();
            }
        });
        bottomBar.addView(trashBtn);

        rootLayout.addView(bottomBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(rootLayout);
    }

    private void renderHeader() {
        headerContainer.removeAllViews();

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        LinearLayout nameRow = new LinearLayout(this);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = UiHelper.makeText(this, getString(R.string.app_name), cTextPrimary, 21, true);
        nameRow.addView(title);
        TextView ver = UiHelper.makePill(this, "v" + AppUpdater.getCurrentVersionName(this), cPrimarySoft, cPrimary, 10);
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vLp.setMarginStart(dp(6));
        nameRow.addView(ver, vLp);
        titleCol.addView(nameRow);

        TextView subtitle = UiHelper.makeText(this, "فرز الصور المتشابهة، المهزوزة، اللقطات والفيديوهات", cTextMuted, 11, false);
        titleCol.addView(subtitle);
        topRow.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // In-app GitHub update button
        boolean hasUpd = availableUpdate != null;
        ImageView updBtn = UiHelper.makeIconButton(
                this, R.drawable.ic_update,
                hasUpd ? cWarning : cPrimary,
                hasUpd ? cWarningSoft : cPrimarySoft,
                36, v -> {
                    if (availableUpdate != null) showUpdateAvailableDialog(availableUpdate);
                    else checkForAppUpdate(true);
                });
        LinearLayout.LayoutParams uLp = (LinearLayout.LayoutParams) updBtn.getLayoutParams();
        uLp.setMarginEnd(dp(6));
        topRow.addView(updBtn, uLp);

        // Ignored whitelist button
        if (ignoreStore.totalCount() > 0) {
            ImageView keepBtn = UiHelper.makeIconButton(this, R.drawable.ic_keep, cTeal, cTealSoft, 36, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openManageIgnoredDialog();
                }
            });
            LinearLayout.LayoutParams kLp = (LinearLayout.LayoutParams) keepBtn.getLayoutParams();
            kLp.setMarginEnd(dp(6));
            topRow.addView(keepBtn, kLp);
        }

        if (hasScanned && !isScanning) {
            ImageView repBtn = UiHelper.makeIconButton(this, R.drawable.ic_report, cPrimary, cPrimarySoft, 36, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    exportReportAsync();
                }
            });
            LinearLayout.LayoutParams rLp = (LinearLayout.LayoutParams) repBtn.getLayoutParams();
            rLp.setMarginEnd(dp(6));
            topRow.addView(repBtn, rLp);

            ImageView rescanBtn = UiHelper.makeIconButton(this, R.drawable.ic_refresh, cTextPrimary, cBgSurface, 36, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    hasScanned = false;
                    searchQuery = "";
                    savedScrollY = 0;
                    loadMediaIndexAsync();
                    refreshUI();
                }
            });
            topRow.addView(rescanBtn);
        }

        headerContainer.addView(topRow);

        // Privacy pill with vector shield
        LinearLayout privacyRow = new LinearLayout(this);
        privacyRow.setOrientation(LinearLayout.HORIZONTAL);
        privacyRow.setGravity(Gravity.CENTER_VERTICAL);
        privacyRow.setPadding(dp(10), dp(4), dp(10), dp(4));
        privacyRow.setBackground(UiHelper.roundRect(cSuccessSoft, dp(99)));
        privacyRow.addView(UiHelper.makeIcon(this, R.drawable.ic_shield, cSuccess, 14));
        TextView pTxt = UiHelper.makeText(this, " " + getString(R.string.privacy_badge), cSuccess, 11, true);
        privacyRow.addView(pTxt);
        LinearLayout.LayoutParams ppLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ppLp.topMargin = dp(8);
        headerContainer.addView(privacyRow, ppLp);
    }

    private void refreshUI() {
        renderHeader();
        contentContainer.removeAllViews();

        if (!hasAnyMediaPermission()) {
            renderPermissionScreen();
            updateBottomBar();
            return;
        }
        if (isScanning) {
            renderScanningScreen();
            updateBottomBar();
            return;
        }
        if (!hasScanned) {
            renderSetupScreen();
            updateBottomBar();
            return;
        }

        renderResultsScreen();
        updateBottomBar();

        if (animateNextContent) {
            animateNextContent = false;
            contentContainer.setAlpha(0f);
            contentContainer.setTranslationY(dp(12));
            contentContainer.animate().alpha(1f).translationY(0f).setDuration(220).start();
        }
    }

    // ==================== PERMISSIONS ====================

    private boolean hasFullMediaPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasVideoPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
                    || hasPartialMediaPermission();
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasPartialMediaPermission() {
        if (Build.VERSION.SDK_INT >= 34) {
            return checkSelfPermission("android.permission.READ_MEDIA_VISUAL_USER_SELECTED") == PackageManager.PERMISSION_GRANTED;
        }
        return false;
    }

    private boolean hasAnyMediaPermission() {
        return hasFullMediaPermission() || hasPartialMediaPermission();
    }

    private void requestMediaPermission() {
        if (Build.VERSION.SDK_INT >= 34) {
            requestPermissions(new String[]{
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO,
                    "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"
            }, REQ_MEDIA_PERM);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(new String[]{
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO
            }, REQ_MEDIA_PERM);
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE
            }, REQ_MEDIA_PERM);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MEDIA_PERM) {
            if (hasAnyMediaPermission()) {
                loadMediaIndexAsync();
            } else {
                Toast.makeText(this, "محتاج صلاحية الصور والفيديوهات للفحص المحلي", Toast.LENGTH_LONG).show();
            }
            refreshUI();
        }
    }

    private void renderPermissionScreen() {
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(20), dp(20), dp(24));

        LinearLayout card = makeCard();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(24), dp(28), dp(24), dp(28));

        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(UiHelper.roundRect(cPrimarySoft, dp(22)));
        ImageView ico = UiHelper.makeIcon(this, R.drawable.ic_shield, cPrimary, 36);
        FrameLayout.LayoutParams iLp = new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER);
        badge.addView(ico, iLp);
        card.addView(badge, new LinearLayout.LayoutParams(dp(72), dp(72)));

        TextView title = UiHelper.makeText(this, "الوصول للصور والفيديوهات", cTextPrimary, 19, true);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(14);
        card.addView(title, tLp);

        TextView desc = UiHelper.makeText(
                this,
                "الفحص يتم 100% داخل جهازك لاكتشاف:\n"
                        + "• الصور المكررة والمتشابهة مع مقارنة جنبًا إلى جنب\n"
                        + "• الصور المهزوزة / غير الواضحة والمظلمة\n"
                        + "• لقطات الشاشة والصور الكبيرة بالحجم\n"
                        + "• الفيديوهات المكررة والكبيرة\n\n"
                        + "بدون إنترنت وبدون حذف تلقائي.",
                cTextSecondary, 13, false);
        desc.setGravity(Gravity.CENTER);
        desc.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = dp(10);
        card.addView(desc, dLp);

        TextView allowBtn = UiHelper.makeText(this, "السماح بالوصول والبدء", Color.WHITE, 15, true);
        allowBtn.setGravity(Gravity.CENTER);
        allowBtn.setPadding(dp(20), dp(14), dp(20), dp(14));
        allowBtn.setBackground(UiHelper.rippleRoundRect(cPrimary, UiHelper.withAlpha(Color.WHITE, 60), dp(14)));
        allowBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestMediaPermission();
            }
        });
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = dp(20);
        card.addView(allowBtn, bLp);

        TextView settingsHint = UiHelper.makeText(this, "فتح إعدادات التطبيق يدويًا", cTextMuted, 12, false);
        settingsHint.setGravity(Gravity.CENTER);
        settingsHint.setPadding(dp(8), dp(12), dp(8), dp(2));
        settingsHint.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                i.setData(Uri.fromParts("package", getPackageName(), null));
                startActivity(i);
            }
        });
        card.addView(settingsHint);

        body.addView(card);
        sv.addView(body);
        contentContainer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    // ==================== INDEXING & SCAN ====================

    private void loadMediaIndexAsync() {
        bgExec.execute(new Runnable() {
            @Override
            public void run() {
                PhotoScanner pScanner = new PhotoScanner(MainActivity.this);
                final List<PhotoItem> queriedPhotos = pScanner.queryAllPhotos();
                final List<PhotoScanner.FolderInfo> extractedFolders = PhotoScanner.extractFolders(queriedPhotos);

                final List<VideoItem> queriedVideos = hasVideoPermission()
                        ? new VideoScanner(MainActivity.this).queryAllVideos()
                        : new ArrayList<VideoItem>();

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        allDevicePhotos = queriedPhotos;
                        allDeviceVideos = queriedVideos;
                        folders = extractedFolders;
                        if (selectedFolder != null) {
                            boolean exists = false;
                            for (PhotoScanner.FolderInfo f : folders) {
                                if (f.name.equals(selectedFolder)) { exists = true; break; }
                            }
                            if (!exists) selectedFolder = null;
                        }
                        if (!isScanning && !hasScanned) {
                            refreshUI();
                        }
                    }
                });
            }
        });
    }

    private void renderSetupScreen() {
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(6), dp(16), dp(24));

        if (!hasFullMediaPermission() && hasPartialMediaPermission()) {
            LinearLayout warn = makeTintedCard(cWarningSoft, cWarning);
            warn.setOrientation(LinearLayout.HORIZONTAL);
            warn.setGravity(Gravity.CENTER_VERTICAL);
            TextView wt = UiHelper.makeText(this, "تم السماح لجزء من الصور فقط. اضغط تعديل للسماح بالكل.", cTextPrimary, 12, false);
            warn.addView(wt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView wb = UiHelper.makeText(this, "تعديل", cWarning, 12, true);
            wb.setPadding(dp(10), dp(6), dp(10), dp(6));
            wb.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) { requestMediaPermission(); }
            });
            warn.addView(wb);
            body.addView(warn, marginBottomLp(10));
        }

        int targetCount = getTargetPhotos().size();
        int vidCount = allDeviceVideos.size();
        LinearLayout hero = makeCard();
        hero.addView(UiHelper.makeText(this,
                allDevicePhotos.isEmpty() && vidCount == 0
                        ? "جارٍ قراءة المكتبة..."
                        : (targetCount + " صورة • " + vidCount + " فيديو جاهز للفحص"),
                cTextPrimary, 19, true));

        TextView heroSub = UiHelper.makeText(this,
                selectedFolder == null ? "من كل المجلدات على الجهاز" : ("الصور من مجلد: " + selectedFolder + " (+ كل الفيديوهات)"),
                cTextSecondary, 12, false);
        heroSub.setPadding(0, dp(4), 0, 0);
        hero.addView(heroSub);

        TextView startBtn = UiHelper.makeText(this, "ابدأ الفحص الشامل الآن", Color.WHITE, 15, true);
        startBtn.setGravity(Gravity.CENTER);
        startBtn.setPadding(dp(20), dp(14), dp(20), dp(14));
        boolean canStart = targetCount > 0 || vidCount > 0;
        startBtn.setBackground(UiHelper.rippleRoundRect(
                canStart ? cPrimary : cTextMuted,
                UiHelper.withAlpha(Color.WHITE, 60), dp(14)));
        startBtn.setEnabled(canStart);
        startBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { startScan(); }
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.topMargin = dp(16);
        hero.addView(startBtn, sbLp);
        body.addView(hero, marginBottomLp(12));

        // Folder selector
        if (!folders.isEmpty()) {
            LinearLayout fCard = makeCard();
            fCard.addView(UiHelper.makeText(this, "نطاق فحص الصور (المجلدات)", cTextPrimary, 14, true));
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(0, dp(10), 0, dp(2));
            row.addView(makeChip("الكل (" + allDevicePhotos.size() + ")", selectedFolder == null, new View.OnClickListener() {
                @Override
                public void onClick(View v) { selectedFolder = null; refreshUI(); }
            }));
            int maxFolders = Math.min(folders.size(), 25);
            for (int i = 0; i < maxFolders; i++) {
                final PhotoScanner.FolderInfo fi = folders.get(i);
                row.addView(makeChip(fi.name + " (" + fi.count + ")", fi.name.equals(selectedFolder), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) { selectedFolder = fi.name; refreshUI(); }
                }));
            }
            fCard.addView(wrapHorizontal(row));
            body.addView(fCard, marginBottomLp(12));
        }

        // Settings card
        LinearLayout sCard = makeCard();
        sCard.addView(UiHelper.makeText(this, "حساسية الفرز (قابلة للتعديل فورًا بعد الفحص)", cTextPrimary, 14, true));

        TextView simLbl = UiHelper.makeText(this, "دقة اكتشاف الصور المتشابهة:", cTextSecondary, 12, true);
        simLbl.setPadding(0, dp(10), 0, dp(4));
        sCard.addView(simLbl);
        LinearLayout simRow = new LinearLayout(this);
        simRow.setOrientation(LinearLayout.HORIZONTAL);
        simRow.addView(makeChip("دقيق جدًا (92%+)", maxHamming == SIM_STRICT, v -> { maxHamming = SIM_STRICT; refreshUI(); }));
        simRow.addView(makeChip("متوازن (88%+)", maxHamming == SIM_BALANCED, v -> { maxHamming = SIM_BALANCED; refreshUI(); }));
        simRow.addView(makeChip("واسع (81%+)", maxHamming == SIM_BROAD, v -> { maxHamming = SIM_BROAD; refreshUI(); }));
        sCard.addView(wrapHorizontal(simRow));

        TextView blurLbl = UiHelper.makeText(this, "حساسية الصور غير الواضحة / المهزوزة:", cTextSecondary, 12, true);
        blurLbl.setPadding(0, dp(12), 0, dp(4));
        sCard.addView(blurLbl);
        LinearLayout blurRow = new LinearLayout(this);
        blurRow.setOrientation(LinearLayout.HORIZONTAL);
        blurRow.addView(makeChip("الشديدة فقط", blurThreshold == BLUR_STRICT, v -> { blurThreshold = BLUR_STRICT; refreshUI(); }));
        blurRow.addView(makeChip("متوازن", blurThreshold == BLUR_BALANCED, v -> { blurThreshold = BLUR_BALANCED; refreshUI(); }));
        blurRow.addView(makeChip("حساس", blurThreshold == BLUR_SENSITIVE, v -> { blurThreshold = BLUR_SENSITIVE; refreshUI(); }));
        sCard.addView(wrapHorizontal(blurRow));
        body.addView(sCard, marginBottomLp(12));

        // What's new in v2.0 card
        LinearLayout news = makeTintedCard(cPrimarySoft, cPrimary);
        news.addView(UiHelper.makeText(this, "جديد في الإصدار v2.0", cPrimary, 13, true));
        TextView nt = UiHelper.makeText(this,
                "• مقارنة صورتين جنبًا إلى جنب مع تكبير باللمس متزامن.\n"
                        + "• قسم خاص بلقطات الشاشة والصور الأكبر حجمًا.\n"
                        + "• فحص الفيديوهات المكررة والكبيرة بالحجم.\n"
                        + "• ميزة تجاهل / احتفاظ دائمة لكل صورة أو مجموعة.\n"
                        + "• بحث فوري + ترتيب + تصدير تقرير HTML محليًا.",
                cTextPrimary, 12, false);
        nt.setLineSpacing(dp(3), 1f);
        nt.setPadding(0, dp(6), 0, 0);
        news.addView(nt);
        body.addView(news);

        sv.addView(body);
        contentContainer.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private List<PhotoItem> getTargetPhotos() {
        if (selectedFolder == null) return new ArrayList<>(allDevicePhotos);
        List<PhotoItem> out = new ArrayList<>();
        for (PhotoItem p : allDevicePhotos) {
            if (selectedFolder.equals(p.folderName)) out.add(p);
        }
        return out;
    }

    private void startScan() {
        final List<PhotoItem> targets = getTargetPhotos();
        final List<VideoItem> videos = new ArrayList<>(allDeviceVideos);
        if (targets.isEmpty() && videos.isEmpty()) return;

        isScanning = true;
        hasScanned = false;
        clearSelectionFlags();
        refreshUI();

        currentScanner = new PhotoScanner(this);
        bgExec.execute(new Runnable() {
            @Override
            public void run() {
                currentScanner.analyzePhotos(targets, new PhotoScanner.ProgressCallback() {
                    @Override
                    public void onProgress(final int done, final int total, final int cachedHits) {
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (progressBar != null) {
                                    progressBar.setMax(Math.max(1, total));
                                    progressBar.setProgress(done);
                                }
                                if (progressLabel != null) {
                                    int pct = Math.round(done * 100f / Math.max(1, total));
                                    progressLabel.setText("تم تحليل " + done + " من " + total + " صورة (" + pct + "%)");
                                }
                                if (progressSubLabel != null && cachedHits > 0) {
                                    progressSubLabel.setText("تم استرجاع " + cachedHits + " صورة فورًا من الكاش المحلي");
                                }
                            }
                        });
                    }
                });

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (progressLabel != null) {
                            progressLabel.setText("جارٍ فحص الفيديوهات المكررة (" + videos.size() + ")...");
                        }
                    }
                });
                final List<VideoScanner.VideoGroup> vGroups = videos.isEmpty()
                        ? new ArrayList<VideoScanner.VideoGroup>()
                        : new VideoScanner(MainActivity.this).findExactDuplicates(videos);

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        isScanning = false;
                        scannedPhotos = targets;
                        dupVideoGroups = vGroups;
                        recomputeResults();
                        hasScanned = true;
                        currentTab = TAB_SUMMARY;
                        animateNextContent = true;
                        refreshUI();
                    }
                });
            }
        });
    }

    private void recomputeResults() {
        // Filter out ignored photos from similarity/blur/screenshot lists
        List<PhotoItem> activePhotos = new ArrayList<>();
        for (PhotoItem p : scannedPhotos) {
            if (!ignoreStore.isPhotoIgnored(p.id)) {
                activePhotos.add(p);
            } else {
                p.selected = false;
            }
        }

        List<SimilarGroup> rawGroups = ImageAnalyzer.clusterSimilar(activePhotos, maxHamming);
        similarGroups = new ArrayList<>();
        for (SimilarGroup g : rawGroups) {
            if (!ignoreStore.isGroupIgnored(g.signature())) {
                similarGroups.add(g);
            }
        }

        blurryPhotos = new ArrayList<>();
        screenshotPhotos = new ArrayList<>();
        largePhotos = new ArrayList<>();

        for (PhotoItem p : activePhotos) {
            if (p.analyzed && (p.clarityScore < blurThreshold || p.darkOrBlown)) {
                blurryPhotos.add(p);
            }
            if (p.isScreenshot()) {
                screenshotPhotos.add(p);
            }
            if (p.sizeBytes >= LARGE_PHOTO_BYTES) {
                largePhotos.add(p);
            }
        }

        sortPhotoList(blurryPhotos, blurrySort);
        sortPhotoList(screenshotPhotos, SORT_SIZE_DESC);
        sortPhotoList(largePhotos, SORT_SIZE_DESC);

        // Rebuild duplicate video group visibility respecting ignoreStore
        List<VideoScanner.VideoGroup> activeVGroups = new ArrayList<>();
        for (VideoScanner.VideoGroup vg : dupVideoGroups) {
            List<VideoItem> kept = new ArrayList<>();
            for (VideoItem v : vg.items) {
                if (!ignoreStore.isVideoIgnored(v.id)) kept.add(v);
            }
            if (kept.size() >= 2) {
                VideoItem best = kept.get(0);
                for (VideoItem kv : kept) kv.bestInGroup = (kv == best);
                activeVGroups.add(new VideoScanner.VideoGroup(kept, best));
            }
        }
        dupVideoGroups = activeVGroups;
    }

    private void renderScanningScreen() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER);
        wrap.setPadding(dp(24), dp(24), dp(24), dp(24));

        LinearLayout card = makeCard();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(24), dp(30), dp(24), dp(28));

        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(UiHelper.roundRect(cPrimarySoft, dp(20)));
        badge.addView(UiHelper.makeIcon(this, R.drawable.ic_search, cPrimary, 32),
                new FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER));
        card.addView(badge, new LinearLayout.LayoutParams(dp(64), dp(64)));

        TextView title = UiHelper.makeText(this, "جارٍ الفحص محليًا على جهازك...", cTextPrimary, 17, true);
        title.setPadding(0, dp(14), 0, 0);
        card.addView(title);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
        pbLp.topMargin = dp(18);
        card.addView(progressBar, pbLp);

        progressLabel = UiHelper.makeText(this, "جارٍ التحضير...", cTextSecondary, 13, true);
        progressLabel.setPadding(0, dp(10), 0, 0);
        card.addView(progressLabel);

        progressSubLabel = UiHelper.makeText(this, "كل العمليات تتم بدون إنترنت", cTextMuted, 12, false);
        progressSubLabel.setPadding(0, dp(4), 0, 0);
        card.addView(progressSubLabel);

        TextView cancelBtn = UiHelper.makeText(this, "إيقاف وعرض النتائج الحالية", cDanger, 13, true);
        cancelBtn.setPadding(dp(18), dp(10), dp(18), dp(10));
        cancelBtn.setBackground(UiHelper.rippleRoundRect(cDangerSoft, UiHelper.withAlpha(cDanger, 50), dp(12)));
        cancelBtn.setOnClickListener(v -> {
            if (currentScanner != null) currentScanner.cancel();
        });
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cbLp.topMargin = dp(20);
        card.addView(cancelBtn, cbLp);

        wrap.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        contentContainer.addView(wrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    // ==================== RESULTS SHELL & TABS ====================

    private void renderResultsScreen() {
        final boolean restoreScroll = (resultsScrollView != null && savedScrollTab == currentTab);
        final int targetScrollY = restoreScroll ? savedScrollY : 0;

        // Scrollable 5-tab pill bar
        LinearLayout tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setPadding(dp(16), dp(4), dp(16), dp(10));

        tabRow.addView(makeTab("ملخص", TAB_SUMMARY));
        tabRow.addView(makeTab("متشابهة (" + similarGroups.size() + ")", TAB_SIMILAR));
        tabRow.addView(makeTab("غير واضحة (" + blurryPhotos.size() + ")", TAB_BLURRY));
        tabRow.addView(makeTab("لقطات وكبيرة (" + getUniqueScreenLargeCount() + ")", TAB_SCREEN_LARGE));
        tabRow.addView(makeTab("فيديوهات (" + getActiveVideoCount() + ")", TAB_VIDEOS));

        contentContainer.addView(wrapHorizontal(tabRow));

        final ScrollView sv = new ScrollView(this);
        resultsScrollView = sv;
        savedScrollTab = currentTab;
        resultsBody = new LinearLayout(this);
        resultsBody.setOrientation(LinearLayout.VERTICAL);
        resultsBody.setPadding(dp(16), dp(2), dp(16), dp(28));

        rebuildResultsBody();

        sv.addView(resultsBody);
        contentContainer.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        if (restoreScroll && targetScrollY > 0) {
            sv.post(() -> sv.scrollTo(0, targetScrollY));
        }
    }

    private void rebuildResultsBody() {
        if (resultsBody == null) return;
        resultsBody.removeAllViews();

        if (currentTab == TAB_SUMMARY) {
            renderSummaryTab(resultsBody);
        } else {
            // Shared live search bar across all list tabs (preserves focus!)
            resultsBody.addView(makeSearchBar(), marginBottomLp(10));
            if (currentTab == TAB_SIMILAR) {
                renderSimilarTab(resultsBody);
            } else if (currentTab == TAB_BLURRY) {
                renderBlurryTab(resultsBody);
            } else if (currentTab == TAB_SCREEN_LARGE) {
                renderScreenLargeTab(resultsBody);
            } else {
                renderVideosTab(resultsBody);
            }
        }
    }

    private View makeSearchBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(4), dp(12), dp(4));
        bar.setBackground(UiHelper.roundRectBorder(cBgSurface, cBorder, dp(1), dp(14)));

        bar.addView(UiHelper.makeIcon(this, R.drawable.ic_search, cTextMuted, 18));

        final EditText et = new EditText(this);
        et.setHint("بحث بالاسم أو اسم المجلد...");
        et.setHintTextColor(cTextMuted);
        et.setTextColor(cTextPrimary);
        et.setTextSize(13);
        et.setBackground(null);
        et.setSingleLine(true);
        et.setPadding(dp(8), dp(8), dp(8), dp(8));
        et.setText(searchQuery);
        et.setSelection(searchQuery.length());

        final TextView clearX = UiHelper.makeText(this, "✕", cTextMuted, 14, true);
        clearX.setPadding(dp(8), dp(4), dp(8), dp(4));
        clearX.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);

        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                searchQuery = s.toString().trim();
                clearX.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);
                // Re-render only below search bar so keyboard stays open
                if (resultsBody != null && resultsBody.getChildCount() > 1) {
                    resultsBody.removeViews(1, resultsBody.getChildCount() - 1);
                }
                if (currentTab == TAB_SIMILAR) renderSimilarListOnly(resultsBody);
                else if (currentTab == TAB_BLURRY) renderBlurryListOnly(resultsBody);
                else if (currentTab == TAB_SCREEN_LARGE) renderScreenLargeListOnly(resultsBody);
                else if (currentTab == TAB_VIDEOS) renderVideosListOnly(resultsBody);
            }
        });

        clearX.setOnClickListener(v -> {
            et.setText("");
            searchQuery = "";
        });

        bar.addView(et, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(clearX);
        return bar;
    }

    private void refreshKeepScroll() {
        if (resultsScrollView != null) {
            savedScrollY = resultsScrollView.getScrollY();
        }
        refreshUI();
    }

    private View makeTab(String label, final int tabIndex) {
        boolean active = (currentTab == tabIndex);
        TextView tv = UiHelper.makeText(this, label, active ? Color.WHITE : cTextSecondary, 12, true);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(dp(14), dp(9), dp(14), dp(9));
        tv.setBackground(UiHelper.rippleRoundRectBorder(
                active ? cPrimary : cBgSurface,
                active ? cPrimary : cBorder,
                dp(1),
                UiHelper.withAlpha(cPrimary, 50),
                dp(99)));
        tv.setOnClickListener(v -> {
            if (currentTab != tabIndex) {
                currentTab = tabIndex;
                savedScrollY = 0;
                animateNextContent = true;
                refreshUI();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(6));
        tv.setLayoutParams(lp);
        return tv;
    }

    // ==================== TAB: SUMMARY ====================

    private void renderSummaryTab(LinearLayout body) {
        int analyzedCount = 0;
        for (PhotoItem p : scannedPhotos) if (p.analyzed) analyzedCount++;

        int extraSimCount = 0;
        long extraSimBytes = 0;
        for (SimilarGroup g : similarGroups) {
            extraSimCount += g.extraCount();
            extraSimBytes += g.extraBytes();
        }
        long blurryBytes = sumPhotoBytes(blurryPhotos);
        long ssBytes = sumPhotoBytes(screenshotPhotos);
        long dupVidBytes = 0;
        int dupVidExtra = 0;
        for (VideoScanner.VideoGroup vg : dupVideoGroups) {
            dupVidBytes += vg.extraBytes();
            dupVidExtra += Math.max(0, vg.items.size() - 1);
        }

        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.addView(makeStatCard("تم فحصها", String.valueOf(analyzedCount),
                selectedFolder == null ? "كل المجلدات" : selectedFolder, cPrimary, cPrimarySoft), weightLp(0, 5));
        r1.addView(makeStatCard("مجموعات متشابهة", String.valueOf(similarGroups.size()),
                extraSimCount + " زيادة • " + formatBytes(extraSimBytes), cSuccess, cSuccessSoft), weightLp(5, 0));
        body.addView(r1, marginBottomLp(10));

        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.addView(makeStatCard("غير واضحة / مظلمة", String.valueOf(blurryPhotos.size()),
                formatBytes(blurryBytes), cWarning, cWarningSoft), weightLp(0, 5));
        r2.addView(makeStatCard("لقطات الشاشة", String.valueOf(screenshotPhotos.size()),
                formatBytes(ssBytes), cTeal, cTealSoft), weightLp(5, 0));
        body.addView(r2, marginBottomLp(10));

        LinearLayout r3 = new LinearLayout(this);
        r3.setOrientation(LinearLayout.HORIZONTAL);
        r3.addView(makeStatCard("فيديوهات مكررة", String.valueOf(dupVideoGroups.size()),
                dupVidExtra + " زيادة • " + formatBytes(dupVidBytes), cDanger, cDangerSoft), weightLp(0, 5));
        r3.addView(makeStatCard("صور كبيرة (≥2MB)", String.valueOf(largePhotos.size()),
                formatBytes(sumPhotoBytes(largePhotos)), cPrimary, cPrimarySoft), weightLp(5, 0));
        body.addView(r3, marginBottomLp(12));

        // Action shortcuts card
        LinearLayout actions = makeCard();
        actions.addView(UiHelper.makeText(this, "إجراءات سريعة", cTextPrimary, 14, true));

        LinearLayout btnRow1 = new LinearLayout(this);
        btnRow1.setOrientation(LinearLayout.HORIZONTAL);
        btnRow1.setPadding(0, dp(10), 0, 0);
        btnRow1.addView(makeActionBtn("مراجعة المتشابهة", cPrimary, v -> { currentTab = TAB_SIMILAR; savedScrollY = 0; animateNextContent = true; refreshUI(); }), weightLp(0, 5));
        btnRow1.addView(makeActionBtn("غير الواضحة", cWarning, v -> { currentTab = TAB_BLURRY; savedScrollY = 0; animateNextContent = true; refreshUI(); }), weightLp(5, 0));
        actions.addView(btnRow1);

        LinearLayout btnRow2 = new LinearLayout(this);
        btnRow2.setOrientation(LinearLayout.HORIZONTAL);
        btnRow2.setPadding(0, dp(8), 0, 0);
        btnRow2.addView(makeActionBtn("لقطات وكبيرة", cTeal, v -> { currentTab = TAB_SCREEN_LARGE; savedScrollY = 0; animateNextContent = true; refreshUI(); }), weightLp(0, 5));
        btnRow2.addView(makeActionBtn("الفيديوهات", cDanger, v -> { currentTab = TAB_VIDEOS; savedScrollY = 0; animateNextContent = true; refreshUI(); }), weightLp(5, 0));
        actions.addView(btnRow2);

        // Export HTML Report button
        LinearLayout expBtn = new LinearLayout(this);
        expBtn.setOrientation(LinearLayout.HORIZONTAL);
        expBtn.setGravity(Gravity.CENTER);
        expBtn.setPadding(dp(14), dp(11), dp(14), dp(11));
        expBtn.setBackground(UiHelper.rippleRoundRect(cPrimarySoft, UiHelper.withAlpha(cPrimary, 50), dp(12)));
        expBtn.addView(UiHelper.makeIcon(this, R.drawable.ic_report, cPrimary, 18));
        expBtn.addView(UiHelper.makeText(this, " تصدير تقرير HTML أوفلاين (Downloads/PhotoSorter)", cPrimary, 12, true));
        expBtn.setOnClickListener(v -> exportReportAsync());
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        eLp.topMargin = dp(10);
        actions.addView(expBtn, eLp);

        if (ignoreStore.totalCount() > 0) {
            TextView manageIgn = UiHelper.makeText(this, "إدارة المستبعدات / المحفوظات (" + ignoreStore.totalCount() + ")", cTeal, 12, true);
            manageIgn.setGravity(Gravity.CENTER);
            manageIgn.setPadding(dp(10), dp(10), dp(10), dp(4));
            manageIgn.setOnClickListener(v -> openManageIgnoredDialog());
            actions.addView(manageIgn);
        }
        body.addView(actions, marginBottomLp(12));

        // Live sensitivity tuner
        LinearLayout tuneCard = makeCard();
        tuneCard.addView(UiHelper.makeText(this, "تعديل الحساسية فورًا (بدون إعادة فحص)", cTextPrimary, 14, true));

        TextView sl = UiHelper.makeText(this, "التشابه:", cTextSecondary, 12, true);
        sl.setPadding(0, dp(10), 0, dp(4));
        tuneCard.addView(sl);
        LinearLayout sr = new LinearLayout(this);
        sr.setOrientation(LinearLayout.HORIZONTAL);
        sr.addView(makeChip("دقيق جدًا", maxHamming == SIM_STRICT, v -> { maxHamming = SIM_STRICT; recomputeResults(); refreshUI(); }));
        sr.addView(makeChip("متوازن", maxHamming == SIM_BALANCED, v -> { maxHamming = SIM_BALANCED; recomputeResults(); refreshUI(); }));
        sr.addView(makeChip("واسع", maxHamming == SIM_BROAD, v -> { maxHamming = SIM_BROAD; recomputeResults(); refreshUI(); }));
        tuneCard.addView(wrapHorizontal(sr));

        TextView bl = UiHelper.makeText(this, "عدم الوضوح:", cTextSecondary, 12, true);
        bl.setPadding(0, dp(10), 0, dp(4));
        tuneCard.addView(bl);
        LinearLayout br = new LinearLayout(this);
        br.setOrientation(LinearLayout.HORIZONTAL);
        br.addView(makeChip("الشديدة فقط", blurThreshold == BLUR_STRICT, v -> { blurThreshold = BLUR_STRICT; recomputeResults(); refreshUI(); }));
        br.addView(makeChip("متوازن", blurThreshold == BLUR_BALANCED, v -> { blurThreshold = BLUR_BALANCED; recomputeResults(); refreshUI(); }));
        br.addView(makeChip("حساس", blurThreshold == BLUR_SENSITIVE, v -> { blurThreshold = BLUR_SENSITIVE; recomputeResults(); refreshUI(); }));
        tuneCard.addView(wrapHorizontal(br));

        body.addView(tuneCard, marginBottomLp(12));

        // Online GitHub in-app update card
        boolean hasUpd = availableUpdate != null;
        LinearLayout updCard = makeCard();
        LinearLayout ucRow = new LinearLayout(this);
        ucRow.setOrientation(LinearLayout.HORIZONTAL);
        ucRow.setGravity(Gravity.CENTER_VERTICAL);
        ucRow.addView(UiHelper.makeIcon(this, R.drawable.ic_update, hasUpd ? cWarning : cPrimary, 22));
        LinearLayout ucTxt = new LinearLayout(this);
        ucTxt.setOrientation(LinearLayout.VERTICAL);
        ucTxt.setPadding(dp(10), 0, dp(8), 0);
        String ucTitle = hasUpd
                ? ("تحديث جديد متاح: v" + availableUpdate.versionName)
                : (checkingUpdate ? "جارٍ البحث عن تحديثات..." : "تحديث التطبيق أونلاين");
        String ucSub = hasUpd
                ? "اضغط للتنزيل والتثبيت المباشر من داخل التطبيق"
                : ("الإصدار الحالي: v" + AppUpdater.getCurrentVersionName(this) + " • عبر GitHub فقط");
        ucTxt.addView(UiHelper.makeText(this, ucTitle, hasUpd ? cWarning : cTextPrimary, 13, true));
        ucTxt.addView(UiHelper.makeText(this, ucSub, cTextMuted, 11, false));
        ucRow.addView(ucTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ucRow.addView(UiHelper.makePill(this,
                hasUpd ? "تحديث الآن" : "فحص",
                hasUpd ? cWarning : cPrimary, Color.WHITE, 11));
        updCard.addView(ucRow);
        updCard.setOnClickListener(v -> {
            if (availableUpdate != null) showUpdateAvailableDialog(availableUpdate);
            else checkForAppUpdate(true);
        });
        body.addView(updCard);
    }

    // ==================== TAB: SIMILAR GROUPS ====================

    private void renderSimilarTab(LinearLayout body) {
        renderSimilarListOnly(body);
    }

    private void renderSimilarListOnly(LinearLayout body) {
        List<SimilarGroup> filtered = new ArrayList<>();
        String q = searchQuery.toLowerCase(Locale.US);
        for (SimilarGroup g : similarGroups) {
            if (q.isEmpty()) {
                filtered.add(g);
            } else {
                for (PhotoItem p : g.items) {
                    if (matchesSearch(p, q)) {
                        filtered.add(g);
                        break;
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            body.addView(makeEmptyCard("لا توجد مجموعات متشابهة مطابقة", "جرّب توسيع التشابه أو مسح البحث"));
            return;
        }

        TextView selectAllExtras = UiHelper.makeText(this, "تحديد كل النسخ الزيادة (الإبقاء على الأفضل)", cPrimary, 12, true);
        selectAllExtras.setGravity(Gravity.CENTER);
        selectAllExtras.setPadding(dp(12), dp(9), dp(12), dp(9));
        selectAllExtras.setBackground(UiHelper.rippleRoundRect(cPrimarySoft, UiHelper.withAlpha(cPrimary, 50), dp(10)));
        selectAllExtras.setOnClickListener(v -> {
            for (SimilarGroup g : filtered) {
                for (PhotoItem p : g.items) p.selected = (p != g.best);
            }
            refreshKeepScroll();
        });
        body.addView(selectAllExtras, marginBottomLp(10));

        int maxShown = Math.min(filtered.size(), 120);
        for (int gi = 0; gi < maxShown; gi++) {
            final SimilarGroup g = filtered.get(gi);
            LinearLayout card = makeCard();

            // Header row
            LinearLayout gh = new LinearLayout(this);
            gh.setOrientation(LinearLayout.HORIZONTAL);
            gh.setGravity(Gravity.CENTER_VERTICAL);

            gh.addView(UiHelper.makePill(
                    this,
                    g.allExact ? "مطابقة تامة" : ("تشابه " + g.avgSimilarity + "%"),
                    g.allExact ? cDangerSoft : cPrimarySoft,
                    g.allExact ? cDanger : cPrimary,
                    11));

            TextView info = UiHelper.makeText(this,
                    "  " + g.items.size() + " صور • زيادة " + formatBytes(g.extraBytes()),
                    cTextSecondary, 11, false);
            gh.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView grpPick = UiHelper.makeText(this, "تحديد الزيادة", cPrimary, 11, true);
            grpPick.setPadding(dp(6), dp(4), dp(6), dp(4));
            grpPick.setOnClickListener(v -> {
                boolean allSel = true;
                for (PhotoItem p : g.items) {
                    if (p != g.best && !p.selected) { allSel = false; break; }
                }
                for (PhotoItem p : g.items) {
                    if (p != g.best) p.selected = !allSel;
                }
                refreshKeepScroll();
            });
            gh.addView(grpPick);
            card.addView(gh);

            // Photo strip
            LinearLayout strip = new LinearLayout(this);
            strip.setOrientation(LinearLayout.HORIZONTAL);
            strip.setPadding(0, dp(10), 0, dp(8));
            for (int pi = 0; pi < g.items.size(); pi++) {
                strip.addView(makeSimilarPhotoTile(g.items.get(pi), g.items, pi));
            }
            card.addView(wrapHorizontal(strip));

            // Group actions: Side-by-side compare + Ignore/Keep all
            LinearLayout gActions = new LinearLayout(this);
            gActions.setOrientation(LinearLayout.HORIZONTAL);
            gActions.setGravity(Gravity.CENTER_VERTICAL);

            LinearLayout cmpBtn = new LinearLayout(this);
            cmpBtn.setOrientation(LinearLayout.HORIZONTAL);
            cmpBtn.setGravity(Gravity.CENTER);
            cmpBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
            cmpBtn.setBackground(UiHelper.rippleRoundRect(cPrimarySoft, UiHelper.withAlpha(cPrimary, 50), dp(10)));
            cmpBtn.addView(UiHelper.makeIcon(this, R.drawable.ic_compare, cPrimary, 15));
            cmpBtn.addView(UiHelper.makeText(this, " مقارنة جنب بعض (Zoom)", cPrimary, 11, true));
            cmpBtn.setOnClickListener(v -> openCompareDialog(g, 1));
            gActions.addView(cmpBtn, weightLp(0, 4));

            LinearLayout keepBtn = new LinearLayout(this);
            keepBtn.setOrientation(LinearLayout.HORIZONTAL);
            keepBtn.setGravity(Gravity.CENTER);
            keepBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
            keepBtn.setBackground(UiHelper.rippleRoundRect(cTealSoft, UiHelper.withAlpha(cTeal, 50), dp(10)));
            keepBtn.addView(UiHelper.makeIcon(this, R.drawable.ic_keep, cTeal, 15));
            keepBtn.addView(UiHelper.makeText(this, " احتفاظ بالكل (تجاهل)", cTeal, 11, true));
            keepBtn.setOnClickListener(v -> {
                ignoreStore.ignoreGroup(g.signature());
                for (PhotoItem p : g.items) p.selected = false;
                recomputeResults();
                refreshKeepScroll();
                Toast.makeText(this, "تم استبعاد المجموعة والاحتفاظ بكل صورها", Toast.LENGTH_SHORT).show();
            });
            gActions.addView(keepBtn, weightLp(4, 0));

            card.addView(gActions);
            body.addView(card, marginBottomLp(10));
        }
    }

    private View makeSimilarPhotoTile(final PhotoItem item, final List<PhotoItem> groupList, final int index) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setPadding(dp(6), dp(6), dp(6), dp(6));
        int bgColor = item.selected ? cDangerSoft : cBgSurfaceAlt;
        int strokeColor = item.selected ? cDanger : (item.bestInGroup ? cSuccess : cBorder);
        tile.setBackground(UiHelper.roundRectBorder(bgColor, strokeColor, dp(item.selected || item.bestInGroup ? 2 : 1), dp(12)));

        FrameLayout imgWrap = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(cBorder);
        imgWrap.addView(iv, new FrameLayout.LayoutParams(dp(124), dp(124)));
        thumbLoader.load(item, iv, 260);

        TextView badge = UiHelper.makePill(
                this,
                item.bestInGroup ? "الأفضل" : (item.exactDuplicate ? "مطابقة" : (item.similarityToBest + "%")),
                item.bestInGroup ? cSuccess : UiHelper.withAlpha(Color.BLACK, 185),
                Color.WHITE, 10);
        FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        bLp.setMargins(dp(5), dp(5), dp(5), dp(5));
        imgWrap.addView(badge, bLp);

        TextView chk = makeCheckPill(item.selected);
        chk.setOnClickListener(v -> {
            item.selected = !item.selected;
            refreshKeepScroll();
        });
        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        cLp.setMargins(dp(5), dp(5), dp(5), dp(5));
        imgWrap.addView(chk, cLp);

        imgWrap.setOnClickListener(v -> openViewer(groupList, index));
        tile.addView(imgWrap);

        TextView m1 = UiHelper.makeText(this, item.formattedSize() + " • وضوح " + item.clarityScore, cTextPrimary, 11, true);
        m1.setSingleLine(true);
        m1.setPadding(dp(2), dp(5), dp(2), 0);
        tile.addView(m1);

        TextView m2 = UiHelper.makeText(this, item.formattedResolution(), cTextMuted, 10, false);
        m2.setSingleLine(true);
        m2.setPadding(dp(2), dp(1), dp(2), 0);
        tile.addView(m2);

        TextView f = UiHelper.makeText(this, item.folderName, cTextMuted, 10, false);
        f.setSingleLine(true);
        f.setEllipsize(TextUtils.TruncateAt.END);
        f.setPadding(dp(2), dp(1), dp(2), 0);
        tile.addView(f);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(136), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(8));
        tile.setLayoutParams(lp);
        return tile;
    }

    // ==================== TAB: BLURRY ====================

    private void renderBlurryTab(LinearLayout body) {
        renderBlurryListOnly(body);
    }

    private void renderBlurryListOnly(LinearLayout body) {
        LinearLayout sortRow = new LinearLayout(this);
        sortRow.setOrientation(LinearLayout.HORIZONTAL);
        sortRow.setPadding(0, 0, 0, dp(8));
        sortRow.addView(makeChip("الأقل وضوحًا", blurrySort == SORT_CLARITY_ASC, v -> { blurrySort = SORT_CLARITY_ASC; refreshKeepScroll(); }));
        sortRow.addView(makeChip("الأكبر حجمًا", blurrySort == SORT_SIZE_DESC, v -> { blurrySort = SORT_SIZE_DESC; refreshKeepScroll(); }));
        sortRow.addView(makeChip("الأحدث", blurrySort == SORT_DATE_DESC, v -> { blurrySort = SORT_DATE_DESC; refreshKeepScroll(); }));
        body.addView(wrapHorizontal(sortRow));

        List<PhotoItem> list = filterPhotosBySearch(blurryPhotos);
        sortPhotoList(list, blurrySort);

        if (list.isEmpty()) {
            body.addView(makeEmptyCard("لا توجد صور غير واضحة", "جرّب الوضع «حساس» أو مسح البحث"));
            return;
        }

        LinearLayout note = makeTintedCard(cWarningSoft, cWarning);
        note.addView(UiHelper.makeText(this, "لم يتم تحديد أي صورة تلقائيًا — اضغط على الصورة للتكبير أو زر الاحتفاظ لإخفائها مستقبلًا.", cTextPrimary, 11, false));
        body.addView(note, marginBottomLp(10));

        renderPhotoGrid(body, list, true);
    }

    // ==================== TAB: SCREENSHOTS & LARGE ====================

    private int getUniqueScreenLargeCount() {
        Set<Long> ids = new HashSet<>();
        for (PhotoItem p : screenshotPhotos) ids.add(p.id);
        for (PhotoItem p : largePhotos) ids.add(p.id);
        return ids.size();
    }

    private void renderScreenLargeTab(LinearLayout body) {
        renderScreenLargeListOnly(body);
    }

    private void renderScreenLargeListOnly(LinearLayout body) {
        LinearLayout fRow = new LinearLayout(this);
        fRow.setOrientation(LinearLayout.HORIZONTAL);
        fRow.setPadding(0, 0, 0, dp(6));
        fRow.addView(makeChip("الكل", screenLargeFilter == SL_ALL, v -> { screenLargeFilter = SL_ALL; refreshKeepScroll(); }));
        fRow.addView(makeChip("لقطات الشاشة (" + screenshotPhotos.size() + ")", screenLargeFilter == SL_SCREENSHOTS, v -> { screenLargeFilter = SL_SCREENSHOTS; refreshKeepScroll(); }));
        fRow.addView(makeChip("كبيرة ≥2MB (" + largePhotos.size() + ")", screenLargeFilter == SL_LARGE, v -> { screenLargeFilter = SL_LARGE; refreshKeepScroll(); }));
        body.addView(wrapHorizontal(fRow));

        LinearLayout sRow = new LinearLayout(this);
        sRow.setOrientation(LinearLayout.HORIZONTAL);
        sRow.setPadding(0, 0, 0, dp(8));
        sRow.addView(makeChip("الأكبر حجمًا", photoSort == SORT_SIZE_DESC, v -> { photoSort = SORT_SIZE_DESC; refreshKeepScroll(); }));
        sRow.addView(makeChip("الأحدث", photoSort == SORT_DATE_DESC, v -> { photoSort = SORT_DATE_DESC; refreshKeepScroll(); }));
        sRow.addView(makeChip("الأقدم", photoSort == SORT_DATE_ASC, v -> { photoSort = SORT_DATE_ASC; refreshKeepScroll(); }));
        body.addView(wrapHorizontal(sRow));

        // Quick helper for old screenshots
        if (screenLargeFilter != SL_LARGE && !screenshotPhotos.isEmpty()) {
            long cutoffSec = (System.currentTimeMillis() / 1000L) - (30L * 86400L);
            int oldCount = 0;
            for (PhotoItem p : screenshotPhotos) if (p.dateAddedSec > 0 && p.dateAddedSec < cutoffSec) oldCount++;
            if (oldCount > 0) {
                final int finalOld = oldCount;
                TextView pickOld = UiHelper.makeText(this, "تحديد لقطات الشاشة الأقدم من 30 يوم (" + finalOld + ")", cTeal, 12, true);
                pickOld.setGravity(Gravity.CENTER);
                pickOld.setPadding(dp(12), dp(9), dp(12), dp(9));
                pickOld.setBackground(UiHelper.rippleRoundRect(cTealSoft, UiHelper.withAlpha(cTeal, 50), dp(10)));
                pickOld.setOnClickListener(v -> {
                    for (PhotoItem p : screenshotPhotos) {
                        if (p.dateAddedSec > 0 && p.dateAddedSec < cutoffSec) p.selected = true;
                    }
                    refreshKeepScroll();
                });
                body.addView(pickOld, marginBottomLp(10));
            }
        }

        List<PhotoItem> base = new ArrayList<>();
        if (screenLargeFilter == SL_SCREENSHOTS) {
            base.addAll(screenshotPhotos);
        } else if (screenLargeFilter == SL_LARGE) {
            base.addAll(largePhotos);
        } else {
            Set<Long> seen = new HashSet<>();
            for (PhotoItem p : screenshotPhotos) if (seen.add(p.id)) base.add(p);
            for (PhotoItem p : largePhotos) if (seen.add(p.id)) base.add(p);
        }

        List<PhotoItem> list = filterPhotosBySearch(base);
        sortPhotoList(list, photoSort);

        if (list.isEmpty()) {
            body.addView(makeEmptyCard("لا توجد صور مطابقة", "مفيش لقطات شاشة أو صور كبيرة حسب الفلتر الحالي"));
            return;
        }
        renderPhotoGrid(body, list, false);
    }

    private void renderPhotoGrid(LinearLayout body, final List<PhotoItem> list, final boolean blurryMode) {
        int maxShown = Math.min(list.size(), 180);
        for (int i = 0; i < maxShown; i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.addView(makeGridPhotoTile(list.get(i), list, i, blurryMode), weightLp(0, 5));
            if (i + 1 < maxShown) {
                row.addView(makeGridPhotoTile(list.get(i + 1), list, i + 1, blurryMode), weightLp(5, 0));
            } else {
                row.addView(new View(this), weightLp(5, 0));
            }
            body.addView(row, marginBottomLp(10));
        }
        if (list.size() > maxShown) {
            TextView more = UiHelper.makeText(this, "تم عرض أول " + maxShown + " من أصل " + list.size() + ".", cTextMuted, 11, false);
            more.setGravity(Gravity.CENTER);
            body.addView(more);
        }
    }

    private View makeGridPhotoTile(final PhotoItem item, final List<PhotoItem> list, final int index, boolean blurryMode) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setPadding(dp(6), dp(6), dp(6), dp(8));
        tile.setBackground(UiHelper.roundRectBorder(
                item.selected ? cDangerSoft : cBgSurface,
                item.selected ? cDanger : cBorder,
                dp(item.selected ? 2 : 1), dp(14)));

        FrameLayout imgWrap = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(cBgSurfaceAlt);
        imgWrap.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(152)));
        thumbLoader.load(item, iv, 300);

        String badgeTxt;
        int badgeBg;
        if (blurryMode) {
            badgeTxt = item.darkOrBlown ? (item.avgLuminance < 16 ? "مظلمة جدًا" : "ساطعة جدًا") : ("وضوح " + item.clarityScore);
            badgeBg = cWarning;
        } else if (item.isScreenshot()) {
            badgeTxt = "لقطة • " + item.formattedSize();
            badgeBg = cTeal;
        } else {
            badgeTxt = item.formattedSize();
            badgeBg = cPrimary;
        }
        TextView badge = UiHelper.makePill(this, badgeTxt, badgeBg, Color.WHITE, 10);
        FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        bLp.setMargins(dp(5), dp(5), dp(5), dp(5));
        imgWrap.addView(badge, bLp);

        TextView chk = makeCheckPill(item.selected);
        chk.setOnClickListener(v -> {
            item.selected = !item.selected;
            refreshKeepScroll();
        });
        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        cLp.setMargins(dp(5), dp(5), dp(5), dp(5));
        imgWrap.addView(chk, cLp);

        imgWrap.setOnClickListener(v -> openViewer(list, index));
        tile.addView(imgWrap);

        TextView name = UiHelper.makeText(this, item.displayName, cTextPrimary, 11, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        name.setPadding(dp(2), dp(6), dp(2), 0);
        tile.addView(name);

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setPadding(dp(2), dp(2), dp(2), 0);

        TextView meta = UiHelper.makeText(this, item.folderName + " • " + item.formattedSize(), cTextMuted, 10, false);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        foot.addView(meta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView ign = UiHelper.makeText(this, "احتفاظ", cTeal, 10, true);
        ign.setPadding(dp(6), dp(2), dp(4), dp(2));
        ign.setOnClickListener(v -> {
            ignoreStore.ignorePhoto(item.id);
            item.selected = false;
            recomputeResults();
            refreshKeepScroll();
            Toast.makeText(this, "تم استبعاد الصورة والاحتفاظ بها", Toast.LENGTH_SHORT).show();
        });
        foot.addView(ign);

        tile.addView(foot);
        return tile;
    }

    // ==================== TAB: VIDEOS ====================

    private int getActiveVideoCount() {
        int c = 0;
        for (VideoItem v : allDeviceVideos) {
            if (!ignoreStore.isVideoIgnored(v.id)) c++;
        }
        return c;
    }

    private void renderVideosTab(LinearLayout body) {
        renderVideosListOnly(body);
    }

    private void renderVideosListOnly(LinearLayout body) {
        if (!hasVideoPermission()) {
            LinearLayout card = makeCard();
            card.addView(UiHelper.makeText(this, "صلاحية الفيديوهات غير مفعّلة", cTextPrimary, 14, true));
            TextView req = UiHelper.makeText(this, "اسمح بقراءة الفيديوهات لفحص المكرر والكبير بالحجم", cTextSecondary, 12, false);
            req.setPadding(0, dp(4), 0, dp(10));
            card.addView(req);
            card.addView(makeActionBtn("تفعيل صلاحية الفيديوهات", cPrimary, v -> requestMediaPermission()));
            body.addView(card);
            return;
        }

        LinearLayout fRow = new LinearLayout(this);
        fRow.setOrientation(LinearLayout.HORIZONTAL);
        fRow.setPadding(0, 0, 0, dp(6));
        fRow.addView(makeChip("الكل", videoFilter == VID_ALL, v -> { videoFilter = VID_ALL; refreshKeepScroll(); }));
        fRow.addView(makeChip("مكررة (" + dupVideoGroups.size() + ")", videoFilter == VID_DUPES, v -> { videoFilter = VID_DUPES; refreshKeepScroll(); }));
        fRow.addView(makeChip("الأكبر حجمًا", videoFilter == VID_LARGE, v -> { videoFilter = VID_LARGE; videoSort = SORT_SIZE_DESC; refreshKeepScroll(); }));
        body.addView(wrapHorizontal(fRow));

        LinearLayout sRow = new LinearLayout(this);
        sRow.setOrientation(LinearLayout.HORIZONTAL);
        sRow.setPadding(0, 0, 0, dp(8));
        sRow.addView(makeChip("الحجم", videoSort == SORT_SIZE_DESC, v -> { videoSort = SORT_SIZE_DESC; refreshKeepScroll(); }));
        sRow.addView(makeChip("المدة", videoSort == SORT_DURATION_DESC, v -> { videoSort = SORT_DURATION_DESC; refreshKeepScroll(); }));
        sRow.addView(makeChip("الأحدث", videoSort == SORT_DATE_DESC, v -> { videoSort = SORT_DATE_DESC; refreshKeepScroll(); }));
        body.addView(wrapHorizontal(sRow));

        String q = searchQuery.toLowerCase(Locale.US);

        if (videoFilter == VID_DUPES) {
            if (dupVideoGroups.isEmpty()) {
                body.addView(makeEmptyCard("مفيش فيديوهات مكررة!", "كل فيديوهاتك فريدة بالحجم والبصمة"));
                return;
            }
            for (int i = 0; i < dupVideoGroups.size(); i++) {
                VideoScanner.VideoGroup vg = dupVideoGroups.get(i);
                if (!q.isEmpty()) {
                    boolean hit = false;
                    for (VideoItem v : vg.items) {
                        if (matchesVideoSearch(v, q)) { hit = true; break; }
                    }
                    if (!hit) continue;
                }
                LinearLayout card = makeCard();
                LinearLayout gh = new LinearLayout(this);
                gh.setOrientation(LinearLayout.HORIZONTAL);
                gh.setGravity(Gravity.CENTER_VERTICAL);
                gh.addView(UiHelper.makePill(this, "فيديو مكرر", cDangerSoft, cDanger, 11));
                gh.addView(UiHelper.makeText(this, "  زيادة " + formatBytes(vg.extraBytes()), cTextSecondary, 12, false));
                card.addView(gh);
                for (VideoItem v : vg.items) {
                    card.addView(makeVideoRow(v, true));
                }
                body.addView(card, marginBottomLp(10));
            }
            return;
        }

        List<VideoItem> list = new ArrayList<>();
        for (VideoItem v : allDeviceVideos) {
            if (ignoreStore.isVideoIgnored(v.id)) continue;
            if (videoFilter == VID_LARGE && v.sizeBytes < 20L * 1024L * 1024L) continue;
            if (!q.isEmpty() && !matchesVideoSearch(v, q)) continue;
            list.add(v);
        }
        Collections.sort(list, (a, b) -> {
            if (videoSort == SORT_DURATION_DESC) return Long.compare(b.durationMs, a.durationMs);
            if (videoSort == SORT_DATE_DESC) return Long.compare(b.dateAddedSec, a.dateAddedSec);
            return Long.compare(b.sizeBytes, a.sizeBytes);
        });

        if (list.isEmpty()) {
            body.addView(makeEmptyCard("لا توجد فيديوهات مطابقة", "جرّب تغيير الفلتر أو مسح البحث"));
            return;
        }

        int maxShown = Math.min(list.size(), 120);
        for (int i = 0; i < maxShown; i++) {
            LinearLayout card = makeCard();
            card.setPadding(dp(10), dp(8), dp(10), dp(8));
            card.addView(makeVideoRow(list.get(i), false));
            body.addView(card, marginBottomLp(8));
        }
    }

    private View makeVideoRow(final VideoItem v, boolean insideGroup) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(6), dp(8), dp(6), dp(8));
        if (v.selected) {
            row.setBackground(UiHelper.roundRectBorder(cDangerSoft, cDanger, dp(1), dp(12)));
        }

        FrameLayout thumb = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(cBgSurfaceAlt);
        thumb.addView(iv, new FrameLayout.LayoutParams(dp(74), dp(74)));
        thumbLoader.loadVideo(this, v, iv, 180);

        TextView dur = UiHelper.makePill(this, v.formattedDuration(), UiHelper.withAlpha(Color.BLACK, 190), Color.WHITE, 9);
        FrameLayout.LayoutParams dLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        dLp.setMargins(dp(4), dp(4), dp(4), dp(4));
        thumb.addView(dur, dLp);
        thumb.setOnClickListener(view -> openVideoPlayer(v));
        row.addView(thumb);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(10), 0, dp(8), 0);
        TextView name = UiHelper.makeText(this, v.displayName, cTextPrimary, 12, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        info.addView(name);

        TextView meta = UiHelper.makeText(this, v.formattedSize() + " • " + v.formattedResolution(), cTextSecondary, 11, false);
        info.addView(meta);

        LinearLayout tags = new LinearLayout(this);
        tags.setOrientation(LinearLayout.HORIZONTAL);
        tags.setGravity(Gravity.CENTER_VERTICAL);
        if (insideGroup) {
            tags.addView(UiHelper.makePill(this, v.bestInGroup ? "الأصل" : "مكرر",
                    v.bestInGroup ? cSuccessSoft : cDangerSoft, v.bestInGroup ? cSuccess : cDanger, 9));
        }
        TextView fld = UiHelper.makeText(this, (insideGroup ? "  " : "") + v.folderName, cTextMuted, 10, false);
        fld.setSingleLine(true);
        fld.setEllipsize(TextUtils.TruncateAt.END);
        tags.addView(fld);
        info.addView(tags);

        info.setOnClickListener(view -> openVideoPlayer(v));
        row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView chk = makeCheckPill(v.selected);
        chk.setOnClickListener(view -> {
            v.selected = !v.selected;
            refreshKeepScroll();
        });
        rightCol.addView(chk);

        TextView ign = UiHelper.makeText(this, "احتفاظ", cTeal, 10, true);
        ign.setPadding(dp(4), dp(8), dp(4), dp(2));
        ign.setOnClickListener(view -> {
            ignoreStore.ignoreVideo(v.id);
            v.selected = false;
            recomputeResults();
            refreshKeepScroll();
            Toast.makeText(this, "تم استبعاد الفيديو من التنبيهات", Toast.LENGTH_SHORT).show();
        });
        rightCol.addView(ign);

        row.addView(rightCol);
        return row;
    }

    private void openVideoPlayer(VideoItem v) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(v.uri, "video/*");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "تعذر تشغيل الفيديو", Toast.LENGTH_SHORT).show();
        }
    }

    // ==================== FULL-SCREEN ZOOM VIEWER ====================

    private void openViewer(final List<PhotoItem> list, final int startIndex) {
        if (list == null || list.isEmpty()) return;

        final Dialog dialog = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        final int[] curIdx = new int[]{Math.max(0, Math.min(startIndex, list.size() - 1))};

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#070B14"));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setPadding(dp(14), dp(18), dp(14), dp(18));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        final TextView counterTv = UiHelper.makeText(this, "", Color.WHITE, 14, true);
        top.addView(counterTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView statusPill = UiHelper.makePill(this, "", cSuccess, Color.WHITE, 11);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.setMarginEnd(dp(8));
        top.addView(statusPill, spLp);
        TextView closeBtn = UiHelper.makeText(this, "إغلاق ✕", Color.WHITE, 13, true);
        closeBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
        closeBtn.setBackground(UiHelper.rippleRoundRect(Color.parseColor("#1E293B"), UiHelper.withAlpha(Color.WHITE, 60), dp(10)));
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        top.addView(closeBtn);
        root.addView(top);

        TextView zoomHint = UiHelper.makeText(this, "اسحب بإصبعين للتكبير أو انقر مرتين (Double-tap Zoom)", Color.parseColor("#94A3B8"), 10, false);
        zoomHint.setGravity(Gravity.CENTER);
        zoomHint.setPadding(0, dp(4), 0, 0);
        root.addView(zoomHint);

        final ZoomImageView iv = new ZoomImageView(this);
        LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        ivLp.topMargin = dp(8);
        ivLp.bottomMargin = dp(8);
        root.addView(iv, ivLp);

        final TextView metaTv = UiHelper.makeText(this, "", Color.parseColor("#E2E8F0"), 12, false);
        metaTv.setGravity(Gravity.CENTER);
        metaTv.setPadding(dp(8), dp(4), dp(8), dp(10));
        root.addView(metaTv);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setPadding(0, 0, 0, dp(8));

        final TextView ignBtn = UiHelper.makeText(this, "احتفاظ / تجاهل", Color.WHITE, 12, true);
        ignBtn.setGravity(Gravity.CENTER);
        ignBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
        ignBtn.setBackground(UiHelper.rippleRoundRect(cTeal, UiHelper.withAlpha(Color.WHITE, 50), dp(12)));
        actionRow.addView(ignBtn, weightLp(0, 5));

        final TextView toggleBtn = UiHelper.makeText(this, "", Color.WHITE, 12, true);
        toggleBtn.setGravity(Gravity.CENTER);
        toggleBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
        actionRow.addView(toggleBtn, weightLp(5, 0));
        root.addView(actionRow);

        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        final TextView prevBtn = UiHelper.makeText(this, "‹ السابقة", Color.WHITE, 13, true);
        prevBtn.setGravity(Gravity.CENTER);
        prevBtn.setPadding(dp(12), dp(11), dp(12), dp(11));
        prevBtn.setBackground(UiHelper.rippleRoundRect(Color.parseColor("#1E293B"), UiHelper.withAlpha(Color.WHITE, 50), dp(12)));
        nav.addView(prevBtn, weightLp(0, 5));

        final TextView nextBtn = UiHelper.makeText(this, "التالية ›", Color.WHITE, 13, true);
        nextBtn.setGravity(Gravity.CENTER);
        nextBtn.setPadding(dp(12), dp(11), dp(12), dp(11));
        nextBtn.setBackground(UiHelper.rippleRoundRect(Color.parseColor("#1E293B"), UiHelper.withAlpha(Color.WHITE, 50), dp(12)));
        nav.addView(nextBtn, weightLp(5, 0));
        root.addView(nav);

        final Runnable[] bind = new Runnable[1];
        bind[0] = () -> {
            final PhotoItem p = list.get(curIdx[0]);
            counterTv.setText((curIdx[0] + 1) + " / " + list.size());
            if (p.bestInGroup) {
                statusPill.setText("الأفضل");
                statusPill.setBackground(UiHelper.roundRect(cSuccess, dp(99)));
            } else if (p.exactDuplicate) {
                statusPill.setText("مطابقة تامة");
                statusPill.setBackground(UiHelper.roundRect(cDanger, dp(99)));
            } else if (p.similarityToBest > 0) {
                statusPill.setText("تشابه " + p.similarityToBest + "%");
                statusPill.setBackground(UiHelper.roundRect(cPrimary, dp(99)));
            } else {
                statusPill.setText("وضوح " + p.clarityScore + "/100");
                statusPill.setBackground(UiHelper.roundRect(cWarning, dp(99)));
            }

            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
            String dateStr = p.dateAddedSec > 0 ? sdf.format(new Date(p.dateAddedSec * 1000L)) : "—";
            metaTv.setText(p.displayName + "\n" + p.formattedResolution() + " • " + p.formattedSize()
                    + " • وضوح: " + p.clarityScore + "/100 • " + p.folderName + " • " + dateStr);

            toggleBtn.setText(p.selected ? "✓ محددة (إلغاء)" : "تحديد للنقل للسلة");
            toggleBtn.setBackground(UiHelper.rippleRoundRect(p.selected ? cDanger : cPrimary, UiHelper.withAlpha(Color.WHITE, 60), dp(12)));

            prevBtn.setEnabled(curIdx[0] > 0);
            prevBtn.setAlpha(curIdx[0] > 0 ? 1f : 0.35f);
            nextBtn.setEnabled(curIdx[0] < list.size() - 1);
            nextBtn.setAlpha(curIdx[0] < list.size() - 1 ? 1f : 0.35f);

            final int req = curIdx[0];
            iv.setImageDrawable(null);
            bgExec.execute(() -> {
                final Bitmap full = thumbLoader.loadFullSync(p, 1600);
                mainHandler.post(() -> {
                    if (curIdx[0] == req && full != null) iv.setImageBitmap(full);
                });
            });
        };

        prevBtn.setOnClickListener(v -> { if (curIdx[0] > 0) { curIdx[0]--; bind[0].run(); } });
        nextBtn.setOnClickListener(v -> { if (curIdx[0] < list.size() - 1) { curIdx[0]++; bind[0].run(); } });
        toggleBtn.setOnClickListener(v -> {
            PhotoItem p = list.get(curIdx[0]);
            p.selected = !p.selected;
            bind[0].run();
            refreshKeepScroll();
        });
        ignBtn.setOnClickListener(v -> {
            PhotoItem p = list.get(curIdx[0]);
            ignoreStore.ignorePhoto(p.id);
            p.selected = false;
            recomputeResults();
            refreshKeepScroll();
            Toast.makeText(this, "تم حفظ الصورة في قائمة الاحتفاظ", Toast.LENGTH_SHORT).show();
            dialog.dismiss();
        });

        dialog.setContentView(root);
        bind[0].run();
        dialog.show();
    }

    // ==================== SIDE-BY-SIDE COMPARE (SYNCED ZOOM) ====================

    private void openCompareDialog(final SimilarGroup group, int initialCandIndex) {
        if (group.items.size() < 2) return;

        final Dialog dialog = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        final PhotoItem leftBest = group.items.get(0);
        final int[] candIdx = new int[]{Math.max(1, Math.min(initialCandIndex, group.items.size() - 1))};
        final boolean[] syncZoom = new boolean[]{true};
        final boolean[] horizontalSplit = new boolean[]{true};

        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#070B14"));
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setPadding(dp(10), dp(14), dp(10), dp(14));

        // Top toolbar
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = UiHelper.makeText(this, "مقارنة جنبًا إلى جنب", Color.WHITE, 14, true);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView syncBtn = UiHelper.makePill(this, "مزامنة: مفعّلة", cSuccess, Color.WHITE, 10);
        LinearLayout.LayoutParams syLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        syLp.setMarginEnd(dp(6));
        top.addView(syncBtn, syLp);

        final TextView orientBtn = UiHelper.makePill(this, "أفقي / رأسي", cPrimary, Color.WHITE, 10);
        LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        oLp.setMarginEnd(dp(6));
        top.addView(orientBtn, oLp);

        TextView closeBtn = UiHelper.makePill(this, "إغلاق ✕", Color.parseColor("#334155"), Color.WHITE, 10);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        top.addView(closeBtn);
        root.addView(top);

        final LinearLayout splitContainer = new LinearLayout(this);
        splitContainer.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scLp.topMargin = dp(8);
        scLp.bottomMargin = dp(8);

        // Pane A (Best)
        final ZoomImageView zA = new ZoomImageView(this);
        final TextView metaA = UiHelper.makeText(this, "", Color.WHITE, 10, false);
        final TextView selA = UiHelper.makeText(this, "", Color.WHITE, 11, true);
        final LinearLayout paneA = buildComparePane(zA, "الأفضل ⭐", cSuccess, metaA, selA);

        // Pane B (Candidate)
        final ZoomImageView zB = new ZoomImageView(this);
        final TextView metaB = UiHelper.makeText(this, "", Color.WHITE, 10, false);
        final TextView selB = UiHelper.makeText(this, "", Color.WHITE, 11, true);
        final LinearLayout paneB = buildComparePane(zB, "النسخة المقارنة", cPrimary, metaB, selB);

        splitContainer.addView(paneA, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        splitContainer.addView(paneB, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        root.addView(splitContainer, scLp);

        // Sync zoom listeners
        zA.setTransformListener((scale, px, py) -> {
            if (syncZoom[0]) zB.applyExternalTransform(scale, px, py);
        });
        zB.setTransformListener((scale, px, py) -> {
            if (syncZoom[0]) zA.applyExternalTransform(scale, px, py);
        });

        // Bottom candidate switcher
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        final TextView prevCand = UiHelper.makeText(this, "‹ النسخة السابقة", Color.WHITE, 12, true);
        prevCand.setGravity(Gravity.CENTER);
        prevCand.setPadding(dp(10), dp(10), dp(10), dp(10));
        prevCand.setBackground(UiHelper.rippleRoundRect(Color.parseColor("#1E293B"), UiHelper.withAlpha(Color.WHITE, 50), dp(10)));
        nav.addView(prevCand, weightLp(0, 5));

        final TextView candLabel = UiHelper.makeText(this, "", Color.parseColor("#CBD5E1"), 11, true);
        candLabel.setGravity(Gravity.CENTER);
        nav.addView(candLabel, weightLp(2, 2));

        final TextView nextCand = UiHelper.makeText(this, "النسخة التالية ›", Color.WHITE, 12, true);
        nextCand.setGravity(Gravity.CENTER);
        nextCand.setPadding(dp(10), dp(10), dp(10), dp(10));
        nextCand.setBackground(UiHelper.rippleRoundRect(Color.parseColor("#1E293B"), UiHelper.withAlpha(Color.WHITE, 50), dp(10)));
        nav.addView(nextCand, weightLp(5, 0));
        root.addView(nav);

        final Runnable[] refreshPaneStates = new Runnable[1];
        refreshPaneStates[0] = () -> {
            final PhotoItem cand = group.items.get(candIdx[0]);
            metaA.setText(leftBest.formattedResolution() + " • " + leftBest.formattedSize() + " • وضوح " + leftBest.clarityScore);
            metaB.setText(cand.formattedResolution() + " • " + cand.formattedSize() + " • وضوح " + cand.clarityScore);

            selA.setText(leftBest.selected ? "✓ محددة للحذف" : "تحديد للحذف");
            selA.setBackground(UiHelper.rippleRoundRect(leftBest.selected ? cDanger : Color.parseColor("#334155"), UiHelper.withAlpha(Color.WHITE, 50), dp(8)));

            selB.setText(cand.selected ? "✓ محددة للحذف" : "تحديد للحذف");
            selB.setBackground(UiHelper.rippleRoundRect(cand.selected ? cDanger : cPrimary, UiHelper.withAlpha(Color.WHITE, 50), dp(8)));

            candLabel.setText("نسخة " + candIdx[0] + " من " + (group.items.size() - 1));
            prevCand.setEnabled(candIdx[0] > 1);
            prevCand.setAlpha(candIdx[0] > 1 ? 1f : 0.35f);
            nextCand.setEnabled(candIdx[0] < group.items.size() - 1);
            nextCand.setAlpha(candIdx[0] < group.items.size() - 1 ? 1f : 0.35f);
        };

        final Runnable loadCandBitmap = () -> {
            final PhotoItem cand = group.items.get(candIdx[0]);
            final int req = candIdx[0];
            zB.setImageDrawable(null);
            bgExec.execute(() -> {
                final Bitmap bmp = thumbLoader.loadFullSync(cand, 1400);
                mainHandler.post(() -> {
                    if (candIdx[0] == req && bmp != null) zB.setImageBitmap(bmp);
                });
            });
        };

        bgExec.execute(() -> {
            final Bitmap bmpA = thumbLoader.loadFullSync(leftBest, 1400);
            mainHandler.post(() -> { if (bmpA != null) zA.setImageBitmap(bmpA); });
        });

        selA.setOnClickListener(v -> { leftBest.selected = !leftBest.selected; refreshPaneStates[0].run(); refreshKeepScroll(); });
        selB.setOnClickListener(v -> { PhotoItem c = group.items.get(candIdx[0]); c.selected = !c.selected; refreshPaneStates[0].run(); refreshKeepScroll(); });

        prevCand.setOnClickListener(v -> { if (candIdx[0] > 1) { candIdx[0]--; refreshPaneStates[0].run(); loadCandBitmap.run(); } });
        nextCand.setOnClickListener(v -> { if (candIdx[0] < group.items.size() - 1) { candIdx[0]++; refreshPaneStates[0].run(); loadCandBitmap.run(); } });

        syncBtn.setOnClickListener(v -> {
            syncZoom[0] = !syncZoom[0];
            syncBtn.setText(syncZoom[0] ? "مزامنة: مفعّلة" : "مزامنة: موقفة");
            syncBtn.setBackground(UiHelper.roundRect(syncZoom[0] ? cSuccess : Color.parseColor("#475569"), dp(99)));
        });

        orientBtn.setOnClickListener(v -> {
            horizontalSplit[0] = !horizontalSplit[0];
            splitContainer.setOrientation(horizontalSplit[0] ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
            LinearLayout.LayoutParams lpA = horizontalSplit[0]
                    ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                    : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            LinearLayout.LayoutParams lpB = horizontalSplit[0]
                    ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                    : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            paneA.setLayoutParams(lpA);
            paneB.setLayoutParams(lpB);
            zA.resetZoom();
            zB.resetZoom();
        });

        dialog.setContentView(root);
        refreshPaneStates[0].run();
        loadCandBitmap.run();
        dialog.show();
    }

    private LinearLayout buildComparePane(ZoomImageView zv, String label, int badgeColor, TextView meta, TextView selBtn) {
        LinearLayout pane = new LinearLayout(this);
        pane.setOrientation(LinearLayout.VERTICAL);
        pane.setPadding(dp(4), dp(4), dp(4), dp(4));

        FrameLayout frame = new FrameLayout(this);
        frame.setBackground(UiHelper.roundRectBorder(Color.parseColor("#0F172A"), Color.parseColor("#334155"), dp(1), dp(10)));
        frame.addView(zv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView pill = UiHelper.makePill(this, label, badgeColor, Color.WHITE, 9);
        FrameLayout.LayoutParams pLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        pLp.setMargins(dp(6), dp(6), dp(6), dp(6));
        frame.addView(pill, pLp);

        pane.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        meta.setGravity(Gravity.CENTER);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        meta.setPadding(dp(2), dp(5), dp(2), dp(5));
        pane.addView(meta);

        selBtn.setGravity(Gravity.CENTER);
        selBtn.setPadding(dp(8), dp(8), dp(8), dp(8));
        pane.addView(selBtn);
        return pane;
    }

    // ==================== MANAGE IGNORED & EXPORT ====================

    private void openManageIgnoredDialog() {
        String msg = "العناصر المستبعدة حاليًا من الفرز:\n"
                + "• صور: " + ignoreStore.photoCount() + "\n"
                + "• مجموعات متشابهة: " + ignoreStore.groupCount() + "\n"
                + "• فيديوهات: " + ignoreStore.videoCount() + "\n\n"
                + "هل تريد استعادتها لتظهر مرة أخرى في نتائج الفرز؟";
        new AlertDialog.Builder(this)
                .setTitle("إدارة المستبعدات / الاحتفاظ")
                .setMessage(msg)
                .setPositiveButton("استعادة الكل", (d, w) -> {
                    ignoreStore.clearAll();
                    recomputeResults();
                    refreshUI();
                    Toast.makeText(this, "تم استعادة كل العناصر المستبعدة", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("إغلاق", null)
                .show();
    }

    private void exportReportAsync() {
        Toast.makeText(this, "جارٍ تجهيز التقرير...", Toast.LENGTH_SHORT).show();
        final String label = selectedFolder == null ? "كل المجلدات" : selectedFolder;
        final int totalPhotos = scannedPhotos.size();
        final List<SimilarGroup> simCopy = new ArrayList<>(similarGroups);
        final List<PhotoItem> blurCopy = new ArrayList<>(blurryPhotos);
        final List<PhotoItem> ssCopy = new ArrayList<>(screenshotPhotos);
        final List<VideoItem> vidCopy = new ArrayList<>(allDeviceVideos);
        final List<VideoScanner.VideoGroup> dvCopy = new ArrayList<>(dupVideoGroups);

        bgExec.execute(() -> {
            final ReportExporter.ExportResult res = ReportExporter.exportHtmlReport(
                    MainActivity.this, label, totalPhotos, simCopy, blurCopy, ssCopy, vidCopy, dvCopy);
            mainHandler.post(() -> {
                if (res.error != null) {
                    Toast.makeText(MainActivity.this, "تعذر التصدير: " + res.error, Toast.LENGTH_LONG).show();
                } else {
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("تم تصدير التقرير بنجاح")
                            .setMessage("تم حفظ التقرير محليًا في:\n" + res.displayPath)
                            .setPositiveButton("فتح التقرير", (d, w) -> {
                                try {
                                    Intent i = new Intent(Intent.ACTION_VIEW);
                                    i.setDataAndType(res.uri, "text/html");
                                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                    startActivity(i);
                                } catch (Exception e) {
                                    Toast.makeText(MainActivity.this, "تقدر تفتحه من تطبيق الملفات في Downloads/PhotoSorter", Toast.LENGTH_LONG).show();
                                }
                            })
                            .setNegativeButton("تم", null)
                            .show();
                }
            });
        });
    }

    // ==================== SELECTION & SAFE TRASH ====================

    private List<PhotoItem> getSelectedPhotos() {
        List<PhotoItem> out = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (PhotoItem p : scannedPhotos) {
            if (p.selected && seen.add(p.id)) out.add(p);
        }
        return out;
    }

    private List<VideoItem> getSelectedVideos() {
        List<VideoItem> out = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (VideoItem v : allDeviceVideos) {
            if (v.selected && seen.add(v.id)) out.add(v);
        }
        return out;
    }

    private void clearSelectionFlags() {
        for (PhotoItem p : allDevicePhotos) p.selected = false;
        for (VideoItem v : allDeviceVideos) v.selected = false;
    }

    private void clearAllSelections() {
        clearSelectionFlags();
        refreshKeepScroll();
    }

    private void updateBottomBar() {
        List<PhotoItem> selP = getSelectedPhotos();
        List<VideoItem> selV = getSelectedVideos();
        if (selP.isEmpty() && selV.isEmpty()) {
            bottomBar.setVisibility(View.GONE);
            return;
        }
        long bytes = sumPhotoBytes(selP);
        for (VideoItem v : selV) bytes += v.sizeBytes;

        StringBuilder sb = new StringBuilder("محدد: ");
        if (!selP.isEmpty()) sb.append(selP.size()).append(" صورة");
        if (!selP.isEmpty() && !selV.isEmpty()) sb.append(" + ");
        if (!selV.isEmpty()) sb.append(selV.size()).append(" فيديو");
        sb.append(" • ").append(formatBytes(bytes));
        bottomSummaryText.setText(sb.toString());

        if (bottomBar.getVisibility() != View.VISIBLE) {
            bottomBar.setVisibility(View.VISIBLE);
            bottomBar.setTranslationY(dp(60));
            bottomBar.animate().translationY(0f).setDuration(180).start();
        }
    }

    private void confirmAndTrashSelected() {
        final List<PhotoItem> selP = getSelectedPhotos();
        final List<VideoItem> selV = getSelectedVideos();
        if (selP.isEmpty() && selV.isEmpty()) return;

        // Safeguard: warn if the user selected ALL copies in any duplicate/similar group
        final List<PhotoItem> bestToKeep = findFullySelectedGroupBestPhotos(selP);
        if (!bestToKeep.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("تنبيه حماية النسخة الأصلية")
                    .setMessage("لقد حددت جميع النسخ داخل " + bestToKeep.size()
                            + " مجموعة صور مكررة أو متشابهة.\nهل تريد الاحتفاظ تلقائياً بأفضل صورة في كل مجموعة ونقل النسخ الزائدة فقط إلى سلة المهملات؟")
                    .setPositiveButton("الاحتفاظ بالأفضل والمتابعة", (d, w) -> {
                        for (PhotoItem best : bestToKeep) {
                            best.selected = false;
                        }
                        updateBottomBar();
                        renderResultsScreen();
                        proceedTrashSelected(getSelectedPhotos(), selV);
                    })
                    .setNeutralButton("نقل الكل", (d, w) -> proceedTrashSelected(selP, selV))
                    .setNegativeButton("إلغاء", null)
                    .show();
            return;
        }
        proceedTrashSelected(selP, selV);
    }

    private List<PhotoItem> findFullySelectedGroupBestPhotos(List<PhotoItem> selP) {
        Set<Long> selIds = new HashSet<>();
        for (PhotoItem p : selP) selIds.add(p.id);
        List<PhotoItem> keep = new ArrayList<>();
        if (similarGroups == null) return keep;
        for (SimilarGroup g : similarGroups) {
            if (g == null || g.items == null || g.items.size() < 2 || g.best == null) continue;
            boolean allSelected = true;
            for (PhotoItem item : g.items) {
                if (!selIds.contains(item.id)) {
                    allSelected = false;
                    break;
                }
            }
            if (allSelected) {
                keep.add(g.best);
            }
        }
        return keep;
    }

    private void proceedTrashSelected(final List<PhotoItem> selP, final List<VideoItem> selV) {
        if (selP.isEmpty() && selV.isEmpty()) return;

        List<Uri> uris = new ArrayList<>();
        for (PhotoItem p : selP) uris.add(p.uri);
        for (VideoItem v : selV) uris.add(v.uri);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pendingTrashPhotos = selP;
            pendingTrashVideos = selV;
            try {
                PendingIntent pi = MediaStore.createTrashRequest(getContentResolver(), uris, true);
                startIntentSenderForResult(pi.getIntentSender(), REQ_TRASH, null, 0, 0, 0);
            } catch (Exception e) {
                Toast.makeText(this, "تعذر فتح طلب سلة المهملات: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        } else {
            long bytes = sumPhotoBytes(selP);
            for (VideoItem v : selV) bytes += v.sizeBytes;
            new AlertDialog.Builder(this)
                    .setTitle("حذف العناصر المحددة؟")
                    .setMessage("هل أنت متأكد من حذف " + uris.size() + " عنصر (" + formatBytes(bytes) + ")؟")
                    .setPositiveButton("حذف", (d, w) -> deleteLegacyItems(selP, selV))
                    .setNegativeButton("إلغاء", null)
                    .show();
        }
    }

    private void deleteLegacyItems(List<PhotoItem> photos, List<VideoItem> videos) {
        ContentResolver cr = getContentResolver();
        List<PhotoItem> remP = new ArrayList<>();
        List<VideoItem> remV = new ArrayList<>();
        for (PhotoItem p : photos) {
            try { if (cr.delete(p.uri, null, null) > 0) remP.add(p); }
            catch (SecurityException se) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && se instanceof RecoverableSecurityException) {
                    try {
                        pendingTrashPhotos = Collections.singletonList(p);
                        pendingTrashVideos = new ArrayList<>();
                        startIntentSenderForResult(((RecoverableSecurityException) se).getUserAction().getActionIntent().getIntentSender(), REQ_DELETE_FALLBACK, null, 0, 0, 0);
                        return;
                    } catch (Exception ignored) {}
                }
            }
        }
        for (VideoItem v : videos) {
            try { if (cr.delete(v.uri, null, null) > 0) remV.add(v); } catch (Exception ignored) {}
        }
        onItemsRemoved(remP, remV);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_TRASH && resultCode == RESULT_OK) {
            int count = pendingTrashPhotos.size() + pendingTrashVideos.size();
            onItemsRemoved(pendingTrashPhotos, pendingTrashVideos);
            Toast.makeText(this, "تم نقل " + count + " عنصر إلى سلة المهملات (يمكنك استرجاعها خلال 30 يوم)", Toast.LENGTH_LONG).show();
        } else if (requestCode == REQ_DELETE_FALLBACK && resultCode == RESULT_OK) {
            onItemsRemoved(pendingTrashPhotos, pendingTrashVideos);
        }
        pendingTrashPhotos = new ArrayList<>();
        pendingTrashVideos = new ArrayList<>();
    }

    private void onItemsRemoved(List<PhotoItem> remP, List<VideoItem> remV) {
        Set<Long> pIds = new HashSet<>();
        for (PhotoItem p : remP) pIds.add(p.id);
        Set<Long> vIds = new HashSet<>();
        for (VideoItem v : remV) vIds.add(v.id);

        if (!pIds.isEmpty()) {
            allDevicePhotos.removeIf(p -> pIds.contains(p.id));
            scannedPhotos.removeIf(p -> pIds.contains(p.id));
            folders = PhotoScanner.extractFolders(allDevicePhotos);
        }
        if (!vIds.isEmpty()) {
            allDeviceVideos.removeIf(v -> vIds.contains(v.id));
            List<VideoScanner.VideoGroup> newVg = new ArrayList<>();
            for (VideoScanner.VideoGroup vg : dupVideoGroups) {
                List<VideoItem> kept = new ArrayList<>();
                for (VideoItem v : vg.items) if (!vIds.contains(v.id)) kept.add(v);
                if (kept.size() >= 2) newVg.add(new VideoScanner.VideoGroup(kept, kept.get(0)));
            }
            dupVideoGroups = newVg;
        }
        recomputeResults();
        refreshKeepScroll();
    }

    // ==================== HELPERS ====================

    private List<PhotoItem> filterPhotosBySearch(List<PhotoItem> src) {
        if (searchQuery.isEmpty()) return new ArrayList<>(src);
        String q = searchQuery.toLowerCase(Locale.US);
        List<PhotoItem> out = new ArrayList<>();
        for (PhotoItem p : src) {
            if (matchesSearch(p, q)) out.add(p);
        }
        return out;
    }

    private boolean matchesSearch(PhotoItem p, String qLower) {
        return p.displayName.toLowerCase(Locale.US).contains(qLower)
                || p.folderName.toLowerCase(Locale.US).contains(qLower);
    }

    private boolean matchesVideoSearch(VideoItem v, String qLower) {
        return v.displayName.toLowerCase(Locale.US).contains(qLower)
                || v.folderName.toLowerCase(Locale.US).contains(qLower);
    }

    private void sortPhotoList(List<PhotoItem> list, int mode) {
        Collections.sort(list, (a, b) -> {
            if (mode == SORT_SIZE_DESC) return Long.compare(b.sizeBytes, a.sizeBytes);
            if (mode == SORT_DATE_DESC) return Long.compare(b.dateAddedSec, a.dateAddedSec);
            if (mode == SORT_DATE_ASC) return Long.compare(a.dateAddedSec, b.dateAddedSec);
            return Integer.compare(a.clarityScore, b.clarityScore);
        });
    }

    private long sumPhotoBytes(List<PhotoItem> list) {
        long s = 0;
        for (PhotoItem p : list) s += p.sizeBytes;
        return s;
    }

    private TextView makeCheckPill(boolean checked) {
        TextView chk = UiHelper.makePill(
                this, checked ? "✓" : " ",
                checked ? cDanger : UiHelper.withAlpha(Color.BLACK, 130),
                Color.WHITE, 11);
        chk.setMinWidth(dp(26));
        chk.setMinimumWidth(dp(26));
        chk.setMinHeight(dp(26));
        chk.setMinimumHeight(dp(26));
        chk.setPadding(dp(4), dp(2), dp(4), dp(2));
        return chk;
    }

    private TextView makeActionBtn(String label, int bgColor, View.OnClickListener onClick) {
        TextView tv = UiHelper.makeText(this, label, Color.WHITE, 12, true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(12), dp(10), dp(12), dp(10));
        tv.setBackground(UiHelper.rippleRoundRect(bgColor, UiHelper.withAlpha(Color.WHITE, 60), dp(12)));
        tv.setOnClickListener(onClick);
        return tv;
    }

    private LinearLayout makeEmptyCard(String title, String sub) {
        LinearLayout empty = makeCard();
        empty.setGravity(Gravity.CENTER_HORIZONTAL);
        empty.setPadding(dp(20), dp(26), dp(20), dp(26));
        empty.addView(UiHelper.makeText(this, title, cTextPrimary, 15, true));
        TextView st = UiHelper.makeText(this, sub, cTextMuted, 12, false);
        st.setPadding(0, dp(4), 0, 0);
        empty.addView(st);
        return empty;
    }

    private LinearLayout makeCard() {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(14), dp(13), dp(14), dp(13));
        ll.setBackground(UiHelper.roundRectBorder(cBgSurface, cBorder, dp(1), dp(16)));
        return ll;
    }

    private LinearLayout makeTintedCard(int bg, int stroke) {
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(dp(14), dp(10), dp(14), dp(10));
        ll.setBackground(UiHelper.roundRectBorder(bg, UiHelper.withAlpha(stroke, 110), dp(1), dp(14)));
        return ll;
    }

    private LinearLayout makeStatCard(String label, String value, String sub, int accent, int softBg) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(13), dp(12), dp(13), dp(12));
        card.setBackground(UiHelper.roundRectBorder(cBgSurface, cBorder, dp(1), dp(16)));
        card.addView(UiHelper.makePill(this, label, softBg, accent, 10),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView val = UiHelper.makeText(this, value, cTextPrimary, 20, true);
        val.setPadding(0, dp(6), 0, 0);
        card.addView(val);
        TextView s = UiHelper.makeText(this, sub, cTextMuted, 11, false);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(s);
        return card;
    }

    private TextView makeChip(String text, boolean selected, View.OnClickListener listener) {
        TextView tv = UiHelper.makeText(this, text, selected ? Color.WHITE : cTextSecondary, 11, selected);
        tv.setSingleLine(true);
        tv.setPadding(dp(11), dp(7), dp(11), dp(7));
        tv.setBackground(UiHelper.rippleRoundRectBorder(
                selected ? cPrimary : cBgSurfaceAlt,
                selected ? cPrimary : cBorder,
                dp(1), UiHelper.withAlpha(cPrimary, 50), dp(99)));
        tv.setOnClickListener(listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(6));
        tv.setLayoutParams(lp);
        return tv;
    }

    private HorizontalScrollView wrapHorizontal(View child) {
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.addView(child);
        return hsv;
    }

    private LinearLayout.LayoutParams marginBottomLp(int bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(bottomDp);
        return lp;
    }

    private LinearLayout.LayoutParams weightLp(int startDp, int endDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMarginStart(dp(startDp));
        lp.setMarginEnd(dp(endDp));
        return lp;
    }

    // ==================== IN-APP UPDATER ====================

    private void checkForAppUpdate(final boolean userInitiated) {
        if (checkingUpdate) {
            if (userInitiated) {
                Toast.makeText(this, "جارٍ فحص التحديثات بالفعل...", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        checkingUpdate = true;
        if (userInitiated) {
            Toast.makeText(this, "جارٍ البحث عن تحديث جديد...", Toast.LENGTH_SHORT).show();
            refreshUI();
        }
        AppUpdater.checkForUpdate(this, new AppUpdater.CheckCallback() {
            @Override
            public void onUpdateAvailable(AppUpdater.UpdateInfo info) {
                checkingUpdate = false;
                availableUpdate = info;
                if (isFinishing() || isDestroyed()) return;
                refreshUI();
                showUpdateAvailableDialog(info);
            }

            @Override
            public void onUpToDate() {
                checkingUpdate = false;
                availableUpdate = null;
                if (isFinishing() || isDestroyed()) return;
                if (userInitiated) {
                    refreshUI();
                    Toast.makeText(MainActivity.this,
                            "لديك أحدث إصدار بالفعل (v" + AppUpdater.getCurrentVersionName(MainActivity.this) + ") ✓",
                            Toast.LENGTH_LONG).show();
                }
            }

            @Override
            public void onError(String message) {
                checkingUpdate = false;
                if (isFinishing() || isDestroyed()) return;
                if (userInitiated) {
                    refreshUI();
                    Toast.makeText(MainActivity.this, "تعذر فحص التحديث: " + message, Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    private void showUpdateAvailableDialog(final AppUpdater.UpdateInfo info) {
        String sizeStr = info.assetSizeBytes > 0 ? formatBytes(info.assetSizeBytes) : "غير معروف";
        String msg = "الإصدار الحالي: v" + AppUpdater.getCurrentVersionName(this)
                + "\nالإصدار الجديد: v" + info.versionName
                + "\nالحجم: " + sizeStr
                + "\n\nأبرز التغييرات:\n" + info.releaseNotes;

        new AlertDialog.Builder(this)
                .setTitle(info.releaseTitle != null && !info.releaseTitle.isEmpty()
                        ? info.releaseTitle
                        : ("تحديث جديد v" + info.versionName))
                .setMessage(msg)
                .setPositiveButton("تنزيل وتثبيت الآن", (d, w) -> startUpdateDownloadDialog(info))
                .setNegativeButton("لاحقًا", null)
                .show();
    }

    private void startUpdateDownloadDialog(final AppUpdater.UpdateInfo info) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(8));

        final ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        box.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));

        final TextView statusTv = UiHelper.makeText(this, "جارٍ الاتصال بخادم GitHub...", cTextSecondary, 12, false);
        statusTv.setPadding(0, dp(10), 0, 0);
        box.addView(statusTv);

        final AlertDialog dlDialog = new AlertDialog.Builder(this)
                .setTitle("تنزيل تحديث فراز الصور v" + info.versionName)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("إلغاء", (d, w) -> AppUpdater.cancelDownload())
                .create();
        dlDialog.show();

        AppUpdater.downloadAndInstall(this, info, new AppUpdater.DownloadCallback() {
            @Override
            public void onProgress(int percent, String detail) {
                if (isFinishing() || isDestroyed()) return;
                bar.setProgress(percent);
                statusTv.setText(detail);
            }

            @Override
            public void onReadyToInstall(java.io.File apkFile) {
                if (isFinishing() || isDestroyed()) return;
                try { dlDialog.dismiss(); } catch (Exception ignored) {}
                Toast.makeText(MainActivity.this, "تم تنزيل التحديث ✓ جارٍ فتح المثبّت...", Toast.LENGTH_LONG).show();
            }

            @Override
            public void onError(String message) {
                if (isFinishing() || isDestroyed()) return;
                try { dlDialog.dismiss(); } catch (Exception ignored) {}
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
            }
        });
    }

    private int dp(float v) { return UiHelper.dp(this, v); }

    private static String formatBytes(long bytes) {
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
