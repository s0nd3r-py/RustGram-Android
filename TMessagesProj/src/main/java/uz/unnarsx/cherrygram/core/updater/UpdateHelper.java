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

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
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

    private static final int DOWNLOAD_BUFFER_SIZE = 256 * 1024;
    private static final long MIN_PARALLEL_SIZE = 4L * 1024L * 1024L;
    private static final int PARALLEL_CHUNKS = 6;
    private static final int MAX_CHUNK_RETRIES = 3;

    private final Dispatcher httpDispatcher = createDispatcher();
    private final OkHttpClient httpClient = new OkHttpClient.Builder()
            .dispatcher(httpDispatcher)
            .connectionPool(new ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build();
    private final ExecutorService downloadExecutor = Executors.newFixedThreadPool(PARALLEL_CHUNKS + 1);

    private static Dispatcher createDispatcher() {
        Dispatcher d = new Dispatcher();
        d.setMaxRequests(16);
        d.setMaxRequestsPerHost(8);
        return d;
    }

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
                                int q = tagName.indexOf('?');
                                if (q != -1) tagName = tagName.substring(0, q);
                                int hash = tagName.indexOf('#');
                                if (hash != -1) tagName = tagName.substring(0, hash);
                                if (tagName.endsWith("/")) tagName = tagName.substring(0, tagName.length() - 1);
                                htmlUrl = finalUrl;
                                assets = fetchAssetsFromExpandedPage(tagName);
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
                    .setContentTitle("RustGram " + update.version)
                    .setContentText(!TextUtils.isEmpty(update.text) ? ChangelogRichFormatter.toPlainText(update.text) : "Доступно обновление RustGram")
                    .setContentIntent(pi)
                    .setAutoCancel(true);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                builder.setSmallIcon(CGResourcesHelper.getNotificationSmallIcon());
            } else {
                builder.setSmallIcon(CGResourcesHelper.getProperNotificationIcon());
            }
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

    private JSONArray fetchAssetsFromExpandedPage(String tagName) {
        if (TextUtils.isEmpty(tagName) || !tagName.matches("[a-zA-Z0-9._-]+")) {
            return null;
        }
        String url = GITHUB_RELEASES_URL + "/expanded_assets/" + tagName;
        Request req = new Request.Builder()
                .url(url)
                .header("User-Agent", "RustGram-Android")
                .build();
        try (Response resp = httpClient.newCall(req).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) {
                return null;
            }
            String html = readBoundedUtf8(resp.body().byteStream(), 1024 * 1024);
            if (TextUtils.isEmpty(html)) {
                return null;
            }
            String prefix = "/s0nd3r-py/RustGram-Android/releases/download/" + tagName + "/";
            JSONArray result = new JSONArray();
            java.util.HashSet<String> seen = new java.util.HashSet<>();
            int from = 0;
            while (true) {
                int idx = html.indexOf(prefix, from);
                if (idx == -1) break;
                int end = html.indexOf('"', idx);
                if (end == -1) break;
                String relPath = html.substring(idx, end);
                from = end + 1;
                if (!relPath.endsWith(".apk") || !seen.add(relPath)) continue;
                String name = relPath.substring(prefix.length());
                if (name.contains("/") || name.contains("?")) continue;
                JSONObject obj = new JSONObject();
                obj.put("name", name);
                obj.put("browser_download_url", "https://github.com" + relPath);
                result.put(obj);
            }
            return result.length() > 0 ? result : null;
        } catch (Exception e) {
            FileLog.e(e);
            return null;
        }
    }

    private static String readBoundedUtf8(InputStream in, int maxBytes) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1 && total < maxBytes) {
            int keep = Math.min(n, maxBytes - total);
            out.write(buf, 0, keep);
            total += keep;
        }
        return out.toString("UTF-8");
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

        downloadExecutor.execute(() -> {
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
                    String prefix = targetFile.getName();
                    for (File old : oldFiles) {
                        if (!old.equals(targetFile) && !old.getName().startsWith(prefix + ".part")) {
                            old.delete();
                        }
                    }
                }
            }
            File tmpFile = new File(targetFile.getAbsolutePath() + ".tmp");
            List<File> partFiles = new ArrayList<>();
            try {
                // Probe final CDN URL, Content-Length, and Range support once (avoids redirect RTTs per chunk).
                String finalUrl = update.url;
                long totalBytes = -1L;
                boolean supportsRanges = false;
                try {
                    Request headReq = new Request.Builder()
                            .url(update.url)
                            .head()
                            .header("User-Agent", "RustGram-Android")
                            .header("Accept-Encoding", "identity")
                            .build();
                    try (Response headResp = httpClient.newCall(headReq).execute()) {
                        if (headResp.isSuccessful()) {
                            finalUrl = headResp.request().url().toString();
                            String lenHdr = headResp.header("Content-Length");
                            if (lenHdr != null) {
                                try {
                                    totalBytes = Long.parseLong(lenHdr.trim());
                                } catch (NumberFormatException ignored) {}
                            }
                            String rangeHdr = headResp.header("Accept-Ranges");
                            supportsRanges = rangeHdr != null && rangeHdr.toLowerCase(Locale.US).contains("bytes");
                        }
                    }
                } catch (Exception ignored) {
                    // Fall back to byte-range probe below.
                }

                if (totalBytes <= 0L || !supportsRanges) {
                    try {
                        Request probeReq = new Request.Builder()
                                .url(finalUrl)
                                .header("User-Agent", "RustGram-Android")
                                .header("Accept-Encoding", "identity")
                                .header("Range", "bytes=0-0")
                                .build();
                        try (Response probeResp = httpClient.newCall(probeReq).execute()) {
                            if (probeResp.code() == 206) {
                                finalUrl = probeResp.request().url().toString();
                                String contentRange = probeResp.header("Content-Range");
                                if (contentRange != null) {
                                    int slash = contentRange.lastIndexOf('/');
                                    if (slash >= 0 && slash + 1 < contentRange.length()) {
                                        try {
                                            totalBytes = Long.parseLong(contentRange.substring(slash + 1).trim());
                                            supportsRanges = totalBytes > 0L;
                                        } catch (NumberFormatException ignored) {}
                                    }
                                }
                            } else if (probeResp.isSuccessful() && probeResp.body() != null) {
                                finalUrl = probeResp.request().url().toString();
                                totalBytes = probeResp.body().contentLength();
                            }
                        }
                    } catch (Exception ignored) {}
                }

                final AtomicLong downloadedTotal = new AtomicLong(0L);
                final AtomicLong lastNotifyMs = new AtomicLong(0L);
                final int[] lastPercent = new int[]{0};
                final long finalTotal = totalBytes;
                final Runnable reportProgress = () -> {
                    if (finalTotal <= 0L) return;
                    long done = downloadedTotal.get();
                    int percent = (int) Math.min(99, (done * 100L) / finalTotal);
                    long now = System.currentTimeMillis();
                    if (percent > lastPercent[0] && (now - lastNotifyMs.get() >= 80L || percent >= 99)) {
                        lastPercent[0] = percent;
                        lastNotifyMs.set(now);
                        downloadProgress = percent;
                        notifyListeners(true, percent, null, null);
                    }
                };

                if (supportsRanges && totalBytes >= MIN_PARALLEL_SIZE) {
                    int chunks = PARALLEL_CHUNKS;
                    long chunkSize = (totalBytes + chunks - 1) / chunks;
                    List<Future<?>> futures = new ArrayList<>(chunks);
                    final String resolvedUrl = finalUrl;
                    for (int i = 0; i < chunks; i++) {
                        long start = i * chunkSize;
                        if (start >= totalBytes) break;
                        long end = Math.min(totalBytes - 1, start + chunkSize - 1);
                        File partFile = new File(targetFile.getAbsolutePath() + ".part" + i);
                        partFiles.add(partFile);
                        long expectedLen = end - start + 1;
                        long existingLen = partFile.exists() ? Math.min(partFile.length(), expectedLen) : 0L;
                        if (existingLen > 0L) {
                            downloadedTotal.addAndGet(existingLen);
                        }
                        futures.add(downloadExecutor.submit(() -> {
                            downloadChunkWithRetry(resolvedUrl, partFile, start, end, downloadedTotal, reportProgress);
                            return null;
                        }));
                    }
                    reportProgress.run();
                    for (Future<?> f : futures) {
                        f.get();
                    }
                    try (BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(tmpFile), DOWNLOAD_BUFFER_SIZE)) {
                        byte[] mergeBuf = new byte[DOWNLOAD_BUFFER_SIZE];
                        for (File part : partFiles) {
                            try (FileInputStream in = new FileInputStream(part)) {
                                int n;
                                while ((n = in.read(mergeBuf)) != -1) {
                                    out.write(mergeBuf, 0, n);
                                }
                            }
                        }
                        out.flush();
                    }
                } else {
                    downloadSingleWithRetry(finalUrl, tmpFile, totalBytes, downloadedTotal, reportProgress);
                }

                if (totalBytes > 0L && tmpFile.length() != totalBytes) {
                    throw new IllegalStateException("Incomplete APK download (" + tmpFile.length() + "/" + totalBytes + ")");
                }
                if (targetFile.exists()) {
                    targetFile.delete();
                }
                if (!tmpFile.renameTo(targetFile)) {
                    throw new IllegalStateException("Failed to finalize APK");
                }
                for (File part : partFiles) {
                    part.delete();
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

    private void downloadChunkWithRetry(String url, File partFile, long start, long end,
                                        AtomicLong totalCounter, Runnable reportProgress) throws Exception {
        long expectedLen = end - start + 1;
        Exception lastErr = null;
        for (int attempt = 0; attempt < MAX_CHUNK_RETRIES; attempt++) {
            long have = partFile.exists() ? partFile.length() : 0L;
            if (have > expectedLen) {
                partFile.delete();
                have = 0L;
            }
            if (have == expectedLen) return;
            try {
                long reqStart = start + have;
                Request req = new Request.Builder()
                        .url(url)
                        .header("User-Agent", "RustGram-Android")
                        .header("Accept-Encoding", "identity")
                        .header("Range", "bytes=" + reqStart + "-" + end)
                        .build();
                try (Response resp = httpClient.newCall(req).execute()) {
                    if (resp.code() != 206 || resp.body() == null) {
                        if (resp.code() == 404 || resp.code() == 410) {
                            throw new IllegalStateException("HTTP " + resp.code());
                        }
                        throw new IllegalStateException("Range HTTP " + resp.code());
                    }
                    try (InputStream in = resp.body().byteStream();
                         BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(partFile, have > 0L), DOWNLOAD_BUFFER_SIZE)) {
                        byte[] buf = new byte[DOWNLOAD_BUFFER_SIZE];
                        int read;
                        while ((read = in.read(buf)) != -1) {
                            out.write(buf, 0, read);
                            totalCounter.addAndGet(read);
                            reportProgress.run();
                        }
                        out.flush();
                    }
                }
                if (partFile.length() == expectedLen) return;
            } catch (IllegalStateException e) {
                if ("HTTP 404".equals(e.getMessage()) || "HTTP 410".equals(e.getMessage())) {
                    throw e;
                }
                lastErr = e;
                try {
                    Thread.sleep(400L * (attempt + 1));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw ie;
                }
            } catch (Exception e) {
                lastErr = e;
                try {
                    Thread.sleep(400L * (attempt + 1));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw ie;
                }
            }
        }
        throw lastErr != null ? lastErr : new IllegalStateException("Chunk download failed");
    }

    private void downloadSingleWithRetry(String url, File tmpFile, long totalBytes,
                                         AtomicLong totalCounter, Runnable reportProgress) throws Exception {
        Exception lastErr = null;
        for (int attempt = 0; attempt < MAX_CHUNK_RETRIES; attempt++) {
            try {
                Request req = new Request.Builder()
                        .url(url)
                        .header("User-Agent", "RustGram-Android")
                        .header("Accept-Encoding", "identity")
                        .build();
                try (Response resp = httpClient.newCall(req).execute()) {
                    if (!resp.isSuccessful() || resp.body() == null) {
                        throw new IllegalStateException("HTTP " + resp.code());
                    }
                    totalCounter.set(0L);
                    try (InputStream in = resp.body().byteStream();
                         BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(tmpFile), DOWNLOAD_BUFFER_SIZE)) {
                        byte[] buf = new byte[DOWNLOAD_BUFFER_SIZE];
                        int read;
                        while ((read = in.read(buf)) != -1) {
                            out.write(buf, 0, read);
                            totalCounter.addAndGet(read);
                            reportProgress.run();
                        }
                        out.flush();
                    }
                }
                if (totalBytes <= 0L || tmpFile.length() == totalBytes) return;
            } catch (IllegalStateException e) {
                if ("HTTP 404".equals(e.getMessage()) || "HTTP 410".equals(e.getMessage())) {
                    throw e;
                }
                lastErr = e;
                try {
                    Thread.sleep(500L * (attempt + 1));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw ie;
                }
            } catch (Exception e) {
                lastErr = e;
                try {
                    Thread.sleep(500L * (attempt + 1));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw ie;
                }
            }
        }
        throw lastErr != null ? lastErr : new IllegalStateException("Download failed");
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
