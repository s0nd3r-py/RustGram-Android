/**
 * This is the source code of Cherrygram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright github.com/arsLan4k1390, 2022-2026.
 *
 * Licensed under the GNU GPL v. 3 or later, with the additional terms
 * in ADDITIONAL_TERMS.md at the root of the repository.
 *
 * Modified for RustGram: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.core.updater;

import android.os.Build;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig;
import uz.unnarsx.cherrygram.core.helpers.CGResourcesHelper;

public class UpdateHelper extends BaseRemoteHelper {

    public static final String GITHUB_RELEASES_API = "https://api.github.com/repos/s0nd3r-py/RustGram-Android/releases/latest";
    public static final String GITHUB_RELEASES_URL = "https://github.com/s0nd3r-py/RustGram-Android/releases";
    public static final long updateCheckInterval = 3600000L; // 1 hour

    public interface DownloadListener {
        void onDownloadStateChanged(boolean downloading, int progress, File downloadedFile, String error);
    }

    private final OkHttpClient httpClient = new OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build();

    private final CopyOnWriteArraySet<DownloadListener> listeners = new CopyOnWriteArraySet<>();
    private final AtomicBoolean downloading = new AtomicBoolean(false);
    private volatile int downloadProgress = 0;

    public static UpdateHelper getInstance() {
        return InstanceHolder.instance;
    }

    @Override
    protected void onError(String text, Delegate delegate) {
        if (delegate != null) {
            AndroidUtilities.runOnUIThread(() -> delegate.onTLResponse(null, text));
        }
    }

    @Override
    protected String getTag() {
        return CherrygramCoreConfig.INSTANCE.getInstallBetas() ? "updateBeta" : "updateRelease";
    }

    public static boolean isNew(String currentVersion, String newVersion) {
        if (TextUtils.isEmpty(currentVersion) || TextUtils.isEmpty(newVersion)) {
            return false;
        }
        String[] current = currentVersion.split("\\.");
        String[] latest = newVersion.split("\\.");
        int cmp = compareVersions(current, latest);
        return cmp < 0;
    }

    private static int compareVersions(String[] a, String[] b) {
        int length = Math.max(a.length, b.length);
        for (int i = 0; i < length; i++) {
            int v1 = i < a.length ? Utilities.parseInt(a[i]) : 0;
            int v2 = i < b.length ? Utilities.parseInt(b[i]) : 0;
            if (v1 != v2) {
                return Integer.compare(v1, v2);
            }
        }
        return 0;
    }

    public void checkNewVersionAvailable(Delegate delegate) {
        checkNewVersionAvailable(delegate, false);
    }

    public void checkNewVersionAvailable(Delegate delegate, boolean updateAlways) {
        if (delegate == null) {
            return;
        }
        Utilities.globalQueue.postRunnable(() -> {
            try {
                Request request = new Request.Builder()
                        .url(GITHUB_RELEASES_API)
                        .header("Accept", "application/vnd.github+json")
                        .header("User-Agent", "RustGram-Android")
                        .build();

                try (Response response = httpClient.newCall(request).execute()) {
                    String tagName = "";
                    JSONArray assets = null;
                    String body = "";
                    String releaseDate = "";
                    String htmlUrl = GITHUB_RELEASES_URL;
                    if (response.isSuccessful() && response.body() != null) {
                        JSONObject json = new JSONObject(response.body().string());
                        tagName = json.optString("tag_name", "");
                        assets = json.optJSONArray("assets");
                        body = json.optString("body", "").trim();
                        releaseDate = formatReleaseDate(json.optString("published_at", ""));
                        htmlUrl = json.optString("html_url", GITHUB_RELEASES_URL);
                    } else {
                        // Fallback directly to GitHub release redirect when REST API hits 403 rate limits.
                        Request redirectReq = new Request.Builder()
                                .url(GITHUB_RELEASES_URL + "/latest")
                                .head()
                                .header("User-Agent", "RustGram-Android")
                                .build();
                        try (Response rResp = httpClient.newCall(redirectReq).execute()) {
                            String finalUrl = rResp.request().url().toString();
                            int tagIdx = finalUrl.indexOf("/releases/tag/");
                            if (tagIdx != -1) {
                                tagName = finalUrl.substring(tagIdx + "/releases/tag/".length());
                                htmlUrl = finalUrl;
                            } else if (!response.isSuccessful()) {
                                onError("HTTP " + response.code(), delegate);
                                return;
                            }
                        }
                    }

                    int remoteBuild = parseBuildNumber(tagName);
                    if (remoteBuild <= 0) {
                        onError(null, delegate);
                        return;
                    }

                    int currentBuild = BuildConfig.RUSTGRAM_BUILD_NUMBER;
                    if (currentBuild <= 0) {
                        currentBuild = Math.max(0, (org.telegram.messenger.SharedConfig.buildVersion() / 10) - 7304);
                    }
                    boolean shouldUpdate = updateAlways || (currentBuild > 0 && remoteBuild > currentBuild);
                    if (!shouldUpdate) {
                        AndroidUtilities.runOnUIThread(() -> delegate.onTLResponse(null, null));
                        return;
                    }

                    String downloadUrl = selectBestApkAsset(assets);
                    if (TextUtils.isEmpty(downloadUrl) && !TextUtils.isEmpty(tagName)) {
                        String versionStr = CGResourcesHelper.getCherryVersion();
                        String abi = selectPrimaryAbi();
                        downloadUrl = GITHUB_RELEASES_URL + "/download/" + tagName + "/RustGram-" + versionStr + "-" + abi + ".apk";
                    }
                    if (TextUtils.isEmpty(downloadUrl)) {
                        downloadUrl = htmlUrl;
                    }
                    String remoteVersion = extractRemoteVersion(assets, CGResourcesHelper.getCherryVersion());

                    TLRPC.TL_help_appUpdate appUpdate = new TLRPC.TL_help_appUpdate();
                    appUpdate.version = "v" + remoteVersion + " (#" + remoteBuild + ")";
                    appUpdate.build_flavor = CGResourcesHelper.getBuildType();
                    appUpdate.release_date = releaseDate;
                    appUpdate.text = !TextUtils.isEmpty(body) ? body : ("RustGram Build #" + remoteBuild);
                    appUpdate.url = downloadUrl;
                    appUpdate.flags |= 4;
                    appUpdate.can_not_skip = false;

                    AndroidUtilities.runOnUIThread(() -> delegate.onTLResponse(appUpdate, null));
                }
            } catch (Exception e) {
                FileLog.e(e);
                onError(e.getMessage() != null ? e.getMessage() : "Network error", delegate);
            }
        });
    }

    private static int parseBuildNumber(String tagName) {
        if (TextUtils.isEmpty(tagName)) {
            return 0;
        }
        String digits = tagName.replaceAll("[^0-9]", "");
        return Utilities.parseInt(digits);
    }

    private static String extractRemoteVersion(JSONArray assets, String fallback) {
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset == null) continue;
                String name = asset.optString("name", "");
                if (name.startsWith("RustGram-") && name.endsWith(".apk")) {
                    String rest = name.substring("RustGram-".length(), name.length() - ".apk".length());
                    int dash = rest.indexOf('-');
                    if (dash > 0) {
                        return rest.substring(0, dash);
                    }
                }
            }
        }
        return fallback;
    }

    public void postUpdateNotification(android.content.Context context, TLRPC.TL_help_appUpdate update) {
        if (context == null || update == null || TextUtils.isEmpty(update.version)) {
            return;
        }
        try {
            android.content.SharedPreferences prefs = context.getSharedPreferences("rustgram_updater", android.content.Context.MODE_PRIVATE);
            String lastNotified = prefs.getString("last_notified_version", "");
            if (update.version.equals(lastNotified)) {
                return;
            }
            if (Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                return;
            }
            android.app.NotificationManager nm = (android.app.NotificationManager) context.getSystemService(android.content.Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                android.app.NotificationChannel ch = new android.app.NotificationChannel(
                        "rustgram_app_updates",
                        "App Updates",
                        android.app.NotificationManager.IMPORTANCE_DEFAULT
                );
                nm.createNotificationChannel(ch);
            }
            android.content.Intent intent = new android.content.Intent(context, org.telegram.ui.LaunchActivity.class);
            intent.setAction("me.s0nd3r.rustgram.OPEN_UPDATE");
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int piFlags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                    ? android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE
                    : android.app.PendingIntent.FLAG_UPDATE_CURRENT;
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(context, 4901, intent, piFlags);
            androidx.core.app.NotificationCompat.Builder builder = new androidx.core.app.NotificationCompat.Builder(context, "rustgram_app_updates")
                    .setSmallIcon(CGResourcesHelper.getProperNotificationIcon())
                    .setContentTitle("RustGram " + update.version)
                    .setContentText(!TextUtils.isEmpty(update.text) ? ChangelogRichFormatter.toPlainText(update.text) : "Доступно обновление RustGram")
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            nm.notify(4901, builder.build());
            prefs.edit().putString("last_notified_version", update.version).apply();
        } catch (Throwable ignored) {
        }
    }

    private static String formatReleaseDate(String isoDate) {
        if (!TextUtils.isEmpty(isoDate) && isoDate.length() >= 10) {
            String[] parts = isoDate.substring(0, 10).split("-");
            if (parts.length == 3) {
                return parts[2] + "." + parts[1] + "." + parts[0];
            }
        }
        return CGResourcesHelper.getBuildDate();
    }

    private static String selectBestApkAsset(JSONArray assets) {
        if (assets == null || assets.length() == 0) {
            return null;
        }
        Map<String, String> byAbi = new HashMap<>();
        String anyApk = null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null) continue;
            String name = asset.optString("name", "");
            String url = asset.optString("browser_download_url", "");
            if (!name.endsWith(".apk") || TextUtils.isEmpty(url)) {
                continue;
            }
            if (anyApk == null) {
                anyApk = url;
            }
            String lower = name.toLowerCase(Locale.US);
            if (lower.contains("arm64-v8a")) {
                byAbi.put("arm64-v8a", url);
            } else if (lower.contains("armeabi-v7a")) {
                byAbi.put("armeabi-v7a", url);
            } else if (lower.contains("universal")) {
                byAbi.put("universal", url);
            }
        }
        for (String abi : Build.SUPPORTED_ABIS) {
            if (byAbi.containsKey(abi)) {
                return byAbi.get(abi);
            }
        }
        if (byAbi.containsKey("universal")) {
            return byAbi.get("universal");
        }
        return anyApk;
    }

    private static String selectPrimaryAbi() {
        for (String abi : Build.SUPPORTED_ABIS) {
            if ("arm64-v8a".equals(abi) || "armeabi-v7a".equals(abi)) {
                return abi;
            }
        }
        return "universal";
    }

    public boolean isDownloading() {
        return downloading.get();
    }

    public int getDownloadProgress() {
        return downloadProgress;
    }

    public File getDownloadedUpdateFile(TLRPC.TL_help_appUpdate update) {
        if (update == null || TextUtils.isEmpty(update.url)) {
            return null;
        }
        File target = getUpdateApkFile(update);
        return (target != null && target.exists() && target.length() > 1024 * 1024) ? target : null;
    }

    private File getUpdateApkFile(TLRPC.TL_help_appUpdate update) {
        if (ApplicationLoader.applicationContext == null || update == null) {
            return null;
        }
        String key = !TextUtils.isEmpty(update.version) ? update.version : "latest";
        String safe = key.replaceAll("[^a-zA-Z0-9._-]", "_");
        File dir = new File(ApplicationLoader.applicationContext.getCacheDir(), "updates");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return new File(dir, "rustgram-update-" + safe + ".apk");
    }

    public void addDownloadListener(DownloadListener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void removeDownloadListener(DownloadListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    private void notifyListeners(boolean isDownloading, int progress, File downloadedFile, String error) {
        AndroidUtilities.runOnUIThread(() -> {
            for (DownloadListener listener : listeners) {
                listener.onDownloadStateChanged(isDownloading, progress, downloadedFile, error);
            }
        });
    }

    public void downloadUpdateApk(TLRPC.TL_help_appUpdate update) {
        if (update == null || TextUtils.isEmpty(update.url)) {
            return;
        }
        File already = getDownloadedUpdateFile(update);
        if (already != null) {
            notifyListeners(false, 100, already, null);
            return;
        }
        if (!downloading.compareAndSet(false, true)) {
            return;
        }
        downloadProgress = 0;
        notifyListeners(true, 0, null, null);

        Utilities.globalQueue.postRunnable(() -> {
            File targetFile = getUpdateApkFile(update);
            if (targetFile == null) {
                downloading.set(false);
                notifyListeners(false, 0, null, "Storage unavailable");
                return;
            }
            File parentDir = targetFile.getParentFile();
            if (parentDir != null) {
                File[] oldFiles = parentDir.listFiles();
                if (oldFiles != null) {
                    for (File old : oldFiles) {
                        if (!old.equals(targetFile)) {
                            old.delete();
                        }
                    }
                }
            }
            File tmpFile = new File(targetFile.getAbsolutePath() + ".tmp");
            try {
                Request request = new Request.Builder()
                        .url(update.url)
                        .header("User-Agent", "RustGram-Android")
                        .build();

                try (Response response = httpClient.newCall(request).execute()) {
                    if (!response.isSuccessful() || response.body() == null) {
                        throw new IllegalStateException("HTTP " + response.code());
                    }
                    ResponseBody body = response.body();
                    long totalBytes = body.contentLength();
                    long downloadedBytes = 0;
                    int lastPercent = 0;

                    try (InputStream in = body.byteStream();
                         FileOutputStream out = new FileOutputStream(tmpFile)) {
                        byte[] buf = new byte[32 * 1024];
                        int read;
                        while ((read = in.read(buf)) != -1) {
                            out.write(buf, 0, read);
                            downloadedBytes += read;
                            if (totalBytes > 0) {
                                int percent = (int) Math.min(100, (downloadedBytes * 100L) / totalBytes);
                                if (percent != lastPercent) {
                                    lastPercent = percent;
                                    downloadProgress = percent;
                                    notifyListeners(true, percent, null, null);
                                }
                            }
                        }
                        out.flush();
                    }
                }

                if (targetFile.exists()) {
                    targetFile.delete();
                }
                if (!tmpFile.renameTo(targetFile)) {
                    throw new IllegalStateException("Failed to finalize APK");
                }
                downloading.set(false);
                downloadProgress = 100;
                notifyListeners(false, 100, targetFile, null);
            } catch (Exception e) {
                FileLog.e(e);
                tmpFile.delete();
                downloading.set(false);
                downloadProgress = 0;
                notifyListeners(false, 0, null, e.getMessage() != null ? e.getMessage() : "Download failed");
            }
        });
    }

    private static final class InstanceHolder {
        private static final UpdateHelper instance = new UpdateHelper();
    }

    public static class Update {
        public String build_flavor;
        public String release_date;
        public Boolean canNotSkip;
        public String version;
        public Integer versionCode;
        public Integer sticker;
        public Integer message;
        public Map<String, Integer> document;
        public String url;

        public Update(String build_flavor, String release_date, Boolean canNotSkip, String version, int versionCode, int sticker, int message, Map<String, Integer> document, String url) {
            this.build_flavor = build_flavor;
            this.release_date = release_date;
            this.canNotSkip = canNotSkip;
            this.version = version;
            this.versionCode = versionCode;
            this.sticker = sticker;
            this.message = message;
            this.document = document;
            this.url = url;
        }
    }
}
