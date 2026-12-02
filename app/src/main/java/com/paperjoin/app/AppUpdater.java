package com.paperjoin.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Public GitHub releases only; Android's installer always asks the user before installing. */
@SuppressWarnings("deprecation")
public final class AppUpdater implements AutoCloseable {
    private static final String PACKAGE = "com.paperjoin.app";
    private static final String API = "https://api.github.com/repos/gujiu502/paperjoin-android/releases/latest";
    private static final String DOWNLOAD = "https://github.com/gujiu502/paperjoin-android/releases/download/";
    private static final long DAY = 24 * 60 * 60 * 1000L;
    static final long MAX_APK = 1536 * 1024 * 1024L;
    private static final Pattern TAG = Pattern.compile("v(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})");
    private final Context context;
    private final WeakReference<Activity> activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean closed, cancelled;
    private volatile HttpURLConnection connection;
    private boolean resumed, busy, downloading, waitingForPermission;
    private AlertDialog dialog;
    private Release offered, pendingInstall;
    private File verifiedApk;
    private String verifiedHash;

    public AppUpdater(Activity activity) {
        this.activity = new WeakReference<>(activity);
        context = activity.getApplicationContext();
    }

    /** Call from Activity.onResume(), before checkAutomatically(). */
    public void onResume() {
        resumed = true;
        if (waitingForPermission) {
            waitingForPermission = false;
            if (canInstall()) installVerified();
            else {
                pendingInstall = null;
                toast("尚未允許安裝更新，可稍後再檢查更新。");
            }
        } else if (pendingInstall != null && !busy) installVerified();
        else if (downloading) showDownload();
        else if (offered != null) showOffer();
    }

    public void onPause() {
        resumed = false;
        dismissDialog();
    }

    public void checkAutomatically() { check(false); }
    public void checkManually() { check(true); }

    private void check(boolean manual) {
        if (closed || busy || waitingForPermission || pendingInstall != null || dialog != null) {
            if (manual && busy) toast("正在檢查或下載更新，請稍候。");
            return;
        }
        SharedPreferences preferences = context.getSharedPreferences("updates", Context.MODE_PRIVATE);
        long now = System.currentTimeMillis(), last = preferences.getLong("last_check", 0);
        if (!manual && last > 0 && now >= last && now - last < DAY) return;
        preferences.edit().putLong("last_check", now).apply();
        busy = true;
        cancelled = false;
        if (manual) toast("正在檢查更新…");
        worker.execute(() -> {
            try {
                Release release = parseRelease(readText(API, 1024 * 1024));
                long current = versionCode(installedPackage());
                post(() -> {
                    busy = false;
                    if (release != null && release.code > current) {
                        offered = release;
                        showOffer();
                    } else if (manual) toast("目前已是最新版本。");
                });
            } catch (Exception error) {
                post(() -> { busy = false; if (manual) toast("無法檢查更新：" + message(error)); });
            }
        });
    }

    private void showOffer() {
        Activity owner = owner();
        if (owner == null || !resumed || dialog != null || offered == null) return;
        Release release = offered;
        dialog = PaperUi.dialog(owner, "發現新版本 " + release.version, R.drawable.pj_save, false)
                .setMessage(String.format(Locale.TAIWAN,
                        "下載大小 %.1f MB。下載並驗證完成後，會開啟 Android 安裝畫面，由你確認更新。", release.size / 1048576.0))
                .setPositiveButton("下載更新", (d, which) -> {
                    dismissDialog();
                    offered = null;
                    download(release);
                })
                .setNegativeButton("稍後", (d, which) -> { offered = null; dismissDialog(); })
                .setOnCancelListener(d -> { offered = null; dismissDialog(); }).create();
        PaperUi.show(dialog);
    }

    private void download(Release release) {
        if (closed || busy) return;
        busy = downloading = true;
        cancelled = false;
        showDownload();
        worker.execute(() -> {
            File file = null;
            try {
                String hash = checksum(readText(release.sumsUrl, 64 * 1024), release.apkName);
                File directory = new File(context.getCacheDir(), "updates");
                if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("無法建立更新暫存目錄");
                file = File.createTempFile("update-" + UUID.randomUUID().toString() + "-", ".apk", directory);
                try (OutputStream output = new FileOutputStream(file)) {
                    long bytes = transfer(release.apkUrl, output, MAX_APK);
                    if (bytes != release.size) throw new IOException("下載檔案大小不符");
                }
                verifyApk(file, release, hash);
                File completed = file;
                post(() -> {
                    busy = downloading = false;
                    dismissDialog();
                    if (cancelled) { completed.delete(); return; }
                    verifiedApk = completed;
                    verifiedHash = hash;
                    pendingInstall = release;
                    if (resumed) installVerified();
                });
            } catch (Exception error) {
                if (file != null) file.delete();
                post(() -> {
                    busy = downloading = false;
                    dismissDialog();
                    if (!cancelled) toast("更新未完成：" + message(error));
                });
            }
        });
    }

    private void showDownload() {
        Activity owner = owner();
        if (owner == null || !resumed || dialog != null) return;
        LinearLayout content = new LinearLayout(owner);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = PaperUi.dp(owner, 22);
        content.setPadding(pad, PaperUi.dp(owner, 10), pad, PaperUi.dp(owner, 12));
        ProgressBar progress = new ProgressBar(owner, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setIndeterminateTintList(ColorStateList.valueOf(PaperUi.TEAL));
        progress.setContentDescription("下載及驗證中");
        content.addView(progress, new LinearLayout.LayoutParams(-1, PaperUi.dp(owner, 12)));
        content.addView(PaperUi.label(owner, "正在下載及驗證更新檔案…", 14, PaperUi.MUTED, false));
        dialog = PaperUi.dialog(owner, "下載更新", R.drawable.pj_save, false)
                .setView(content)
                .setCancelable(false).setNegativeButton("取消", (d, which) -> {
                    cancelled = true;
                    HttpURLConnection active = connection;
                    if (active != null) active.disconnect();
                    dismissDialog();
                }).create();
        PaperUi.show(dialog);
    }

    private void installVerified() {
        Activity owner = owner();
        if (owner == null || !resumed || busy || pendingInstall == null) return;
        if (!canInstall()) {
            dialog = PaperUi.dialog(owner, "允許安裝更新", R.drawable.pj_lock, false)
                    .setMessage("請在下一個系統畫面允許合頁 PDF 安裝應用程式，返回後會繼續安裝確認。")
                    .setPositiveButton("開啟設定", (d, which) -> {
                        dismissDialog();
                        try {
                            waitingForPermission = true;
                            owner.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + context.getPackageName())));
                        } catch (RuntimeException error) {
                            waitingForPermission = false;
                            pendingInstall = null;
                            toast("無法開啟安裝權限設定。");
                        }
                    })
                    .setNegativeButton("取消", (d, which) -> { pendingInstall = null; dismissDialog(); })
                    .setOnCancelListener(d -> { pendingInstall = null; dismissDialog(); }).create();
            PaperUi.show(dialog);
            return;
        }
        busy = true;
        Release release = pendingInstall;
        File file = verifiedApk;
        String hash = verifiedHash;
        worker.execute(() -> {
            try {
                // Recheck after the settings round trip before exposing the file to the installer.
                verifyApk(file, release, hash);
                post(() -> {
                    busy = false;
                    Activity current = owner();
                    if (current == null || !resumed) return;
                    pendingInstall = null;
                    try {
                        Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".files", file);
                        Intent install = new Intent(Intent.ACTION_INSTALL_PACKAGE)
                                .setDataAndType(uri, "application/vnd.android.package-archive")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        install.setClipData(ClipData.newRawUri("PaperJoin update", uri));
                        current.startActivity(install);
                    } catch (RuntimeException error) {
                        toast("無法開啟系統安裝程式：" + message(error));
                    }
                });
            } catch (Exception error) {
                if (file != null) file.delete();
                post(() -> { busy = false; pendingInstall = null; toast("更新驗證失敗：" + message(error)); });
            }
        });
    }

    private boolean canInstall() {
        return Build.VERSION.SDK_INT < 26 || context.getPackageManager().canRequestPackageInstalls();
    }

    private PackageInfo installedPackage() throws PackageManager.NameNotFoundException {
        return context.getPackageManager().getPackageInfo(context.getPackageName(), signatureFlags());
    }

    void verifyApk(File file, Release release, String expectedHash) throws Exception {
        if (file == null || !file.isFile() || file.length() != release.size)
            throw new IOException("更新檔案遺失或大小不符");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                checkCancelled();
                digest.update(buffer, 0, count);
            }
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte value : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", value & 255));
        if (!hex.toString().equalsIgnoreCase(expectedHash)) throw new IOException("SHA-256 校驗不符");
        PackageInfo incoming = context.getPackageManager().getPackageArchiveInfo(file.getAbsolutePath(), signatureFlags());
        PackageInfo installed = installedPackage();
        if (incoming == null || !PACKAGE.equals(incoming.packageName)
                || !PACKAGE.equals(installed.packageName) || versionCode(incoming) != release.code
                || versionCode(incoming) <= versionCode(installed) || !release.version.equals(incoming.versionName))
            throw new IOException("更新套件名稱或版本不符");
        Signature[] before = signatures(installed), after = signatures(incoming);
        if (!sameSigners(before, after)) throw new IOException("更新簽章與目前安裝版本不同");
    }

    static boolean sameSigners(Signature[] first, Signature[] second) {
        return first != null && second != null && first.length > 0 && first.length == second.length
                && !Arrays.asList(first).contains(null) && !Arrays.asList(second).contains(null)
                && new HashSet<>(Arrays.asList(first)).equals(new HashSet<>(Arrays.asList(second)));
    }

    private static Signature[] signatures(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28
                ? (info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners()) : info.signatures;
    }

    private static int signatureFlags() {
        return Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
    }

    private static long versionCode(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    static Release parseRelease(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        if (root.getBoolean("draft") || root.getBoolean("prerelease")) return null;
        String tag = root.getString("tag_name");
        Matcher match = TAG.matcher(tag);
        if (!match.matches()) throw new IOException("版本標籤無效");
        long code = Long.parseLong(match.group(1)) * 1000000 + Long.parseLong(match.group(2)) * 1000
                + Long.parseLong(match.group(3));
        String name = "PaperJoin-" + tag.substring(1) + ".apk";
        String apkUrl = null, sumsUrl = null;
        long size = 0;
        JSONArray assets = root.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            String assetName = asset.getString("name");
            if (!assetName.equals(name) && !assetName.equals("SHA256SUMS")) continue;
            String url = asset.getString("browser_download_url");
            if (!url.equals(DOWNLOAD + tag + "/" + assetName)) throw new IOException("更新下載來源無效");
            long assetSize = asset.getLong("size");
            if (assetName.equals(name)) {
                if (apkUrl != null || assetSize <= 0 || assetSize > MAX_APK) throw new IOException("更新檔案大小或數量無效");
                apkUrl = url;
                size = assetSize;
            } else {
                if (sumsUrl != null || assetSize <= 0 || assetSize > 64 * 1024) throw new IOException("校驗檔案大小或數量無效");
                sumsUrl = url;
            }
        }
        if (apkUrl == null || sumsUrl == null) throw new IOException("此版本尚未提供完整更新檔案");
        return new Release(tag.substring(1), code, name, apkUrl, sumsUrl, size);
    }

    static String checksum(String text, String apkName) throws IOException {
        String result = null;
        Pattern linePattern = Pattern.compile("([a-fA-F0-9]{64}) [ *](.+)");
        for (String line : text.split("\\r?\\n")) {
            Matcher lineMatch = linePattern.matcher(line);
            if (lineMatch.matches() && apkName.equals(lineMatch.group(2))) {
                if (result != null) throw new IOException("校驗檔案包含重複項目");
                result = lineMatch.group(1);
            }
        }
        if (result == null) throw new IOException("找不到 APK 的 SHA-256 校驗值");
        return result;
    }

    private String readText(String url, int limit) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        transfer(url, bytes, limit);
        return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
    }

    private long transfer(String source, OutputStream output, long limit) throws IOException {
        URL url = new URL(source);
        long start = SystemClock.elapsedRealtime();
        for (int redirects = 0; redirects <= 5; redirects++) {
            checkCancelled();
            if (redirects > 0 && !safeRedirect(url, source)) throw new IOException("更新重新導向來源無效");
            HttpURLConnection request = (HttpURLConnection) url.openConnection();
            connection = request;
            request.setInstanceFollowRedirects(false);
            request.setConnectTimeout(15000);
            request.setReadTimeout(20000);
            request.setRequestProperty("User-Agent", "PaperJoin-Android-Updater");
            request.setRequestProperty("Accept", source.equals(API) ? "application/vnd.github+json" : "application/octet-stream");
            request.setRequestProperty("Accept-Encoding", "identity");
            try {
                int status = request.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String next = request.getHeaderField("Location");
                    if (next == null) throw new IOException("更新重新導向缺少位置");
                    url = new URL(url, next);
                    continue;
                }
                if (status != 200) throw new IOException("伺服器回應 HTTP " + status);
                long declared = -1;
                String contentLength = request.getHeaderField("Content-Length");
                if (contentLength != null) {
                    try { declared = Long.parseLong(contentLength); }
                    catch (NumberFormatException error) { throw new IOException("更新檔案長度無效", error); }
                    if (declared < 0) throw new IOException("更新檔案長度無效");
                }
                if (declared > limit) throw new IOException("更新下載超過大小上限");
                long total = 0;
                try (InputStream input = request.getInputStream()) {
                    byte[] buffer = new byte[64 * 1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        checkCancelled();
                        total += count;
                        if (total > limit || SystemClock.elapsedRealtime() - start > 10 * 60 * 1000L)
                            throw new IOException("更新下載超過大小或時間上限");
                        output.write(buffer, 0, count);
                    }
                }
                if (declared >= 0 && total != declared) throw new IOException("更新下載不完整");
                return total;
            } finally {
                request.disconnect();
                if (connection == request) connection = null;
            }
        }
        throw new IOException("更新重新導向次數過多");
    }

    static boolean safeRedirect(URL url, String source) {
        if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null || url.getRef() != null
                || (url.getPort() != -1 && url.getPort() != 443) || source.equals(API)) return false;
        String host = url.getHost();
        return url.toString().equals(source) || host.equals("release-assets.githubusercontent.com")
                || host.equals("objects.githubusercontent.com") || host.equals("github-releases.githubusercontent.com");
    }

    private void checkCancelled() throws IOException {
        if (closed || cancelled || Thread.currentThread().isInterrupted()) throw new IOException("更新已取消");
    }

    private void post(Runnable action) { if (!closed) main.post(() -> { if (!closed) action.run(); }); }
    private Activity owner() {
        Activity owner = activity.get();
        return closed || owner == null || owner.isFinishing() || owner.isDestroyed() ? null : owner;
    }
    private void toast(String text) {
        if (!closed && resumed) Toast.makeText(context, text, Toast.LENGTH_LONG).show();
    }
    private static String message(Exception error) {
        return error.getMessage() == null ? "請檢查網路後重試" : error.getMessage();
    }
    private void dismissDialog() {
        if (dialog != null) { dialog.dismiss(); dialog = null; }
    }

    @Override public void close() {
        closed = true;
        cancelled = true;
        HttpURLConnection active = connection;
        if (active != null) active.disconnect();
        worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
        dismissDialog();
        activity.clear();
    }

    static final class Release {
        final String version, apkName, apkUrl, sumsUrl;
        final long code, size;
        Release(String version, long code, String apkName, String apkUrl, String sumsUrl, long size) {
            this.version = version;
            this.code = code;
            this.apkName = apkName;
            this.apkUrl = apkUrl;
            this.sumsUrl = sumsUrl;
            this.size = size;
        }
    }
}
