package org.telegram.utils.wallpaper;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.LruCache;

import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DispatchQueue;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_account;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.HashMap;

/**
 * Gets a screen sized pattern mask on demand: from {@link WallpaperMaskStore}, or by resolving the pattern by its slug,
 * downloading the SVG and rasterizing it. Requests for the same pattern share one job. Callbacks run on the UI thread.
 */
public final class WallpaperMaskLoader implements NotificationCenter.NotificationCenterDelegate {

    private static final DispatchQueue queue = new DispatchQueue("wallpaperMaskQueue");
    private static final WallpaperMaskLoader[] instances = new WallpaperMaskLoader[32];
    private static final String REJECTED_PREFIX = "rejected_";
    private static final long REJECTED_TIMEOUT = 24 * 60 * 60 * 1000L;
    private static final long RETRY_TIMEOUT = 60 * 1000L;
    private static final long JOB_TIMEOUT = 45_000L;
    private static final LruCache<String, WallpaperBitmapHolder> previews = new LruCache<String, WallpaperBitmapHolder>(2 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, WallpaperBitmapHolder holder) {
            return holder.bitmap.getByteCount();
        }
    };

    private static class Job {
        final WallpaperMaskStore.Key key;
        final String slug;
        // set when the pattern can be requested from the server by its slug
        String wallpaperSlug;
        final ArrayList<Utilities.Callback<WallpaperBitmapHolder>> callbacks = new ArrayList<>();
        TLRPC.Document document;
        Object parentObject;
        boolean requestedBySlug;
        boolean preview;
        int requestId;
        String downloadName;
        Runnable timeout;

        Job(WallpaperMaskStore.Key key, String slug) {
            this.key = key;
            this.slug = slug;
        }
    }

    private final int account;
    private final HashMap<String, Job> jobs = new HashMap<>();
    private final HashMap<String, ArrayList<Job>> downloads = new HashMap<>();
    private final LruCache<String, Long> failedAt = new LruCache<>(128);

    private WallpaperMaskLoader(int account) {
        this.account = account;
    }

    private static WallpaperMaskLoader getInstance(int account) {
        WallpaperMaskLoader instance = instances[account];
        if (instance == null) {
            instance = instances[account] = new WallpaperMaskLoader(account);
        }
        return instance;
    }

    /** Pattern name used as the store key for a server wallpaper. */
    public static String getPatternName(TLRPC.WallPaper wallPaper) {
        if (!TextUtils.isEmpty(wallPaper.slug)) {
            return wallPaper.slug;
        }
        return "id" + wallPaper.id;
    }

    public static void load(int account, TLRPC.WallPaper wallPaper, Utilities.Callback<WallpaperBitmapHolder> callback) {
        final String name = getPatternName(wallPaper);
        final boolean hasSlug = !TextUtils.isEmpty(wallPaper.slug);
        AndroidUtilities.runOnUIThread(() -> getInstance(account).loadInternal(name, hasSlug, wallPaper.document, wallPaper, false, callback));
    }

    /**
     * @param document the pattern SVG document if it is already known, otherwise it is requested by the slug
     * @param callback receives the mask, or null if the pattern could not be loaded
     */
    public static void load(int account, String slug, @Nullable TLRPC.Document document, @Nullable Object parentObject, @Nullable Utilities.Callback<WallpaperBitmapHolder> callback) {
        AndroidUtilities.runOnUIThread(() -> getInstance(account).loadInternal(slug, true, document, parentObject, false, callback));
    }

    /** The small carousel needs a thumbnail, including when the only local source is the bundled SVG. */
    public static void loadPreview(int account, @Nullable String slug, @Nullable TLRPC.WallPaper wallpaper, Utilities.Callback<WallpaperBitmapHolder> callback) {
        String name = !TextUtils.isEmpty(slug) ? slug : wallpaper == null
                ? WallpaperMaskStore.BUNDLED_PATTERN_SLUG : getPatternName(wallpaper);
        boolean hasSlug = !TextUtils.isEmpty(slug) || wallpaper == null || !TextUtils.isEmpty(wallpaper.slug);
        AndroidUtilities.runOnUIThread(() -> getInstance(account).loadInternal(name, hasSlug,
                wallpaper == null ? null : wallpaper.document, wallpaper, true, callback));
    }

    private void loadInternal(String slug, boolean hasSlug, TLRPC.Document document, Object parentObject, boolean preview, Utilities.Callback<WallpaperBitmapHolder> callback) {
        if (TextUtils.isEmpty(slug)) {
            if (callback != null) callback.run(null);
            return;
        }
        final WallpaperMaskStore.Key key = preview ? WallpaperMaskStore.Key.of(slug, Math.min(432, AndroidUtilities.dp(120)))
                : WallpaperMaskStore.Key.of(slug);
        final String name = key.fileName();
        if (preview) {
            WallpaperBitmapHolder cached = previews.get(name);
            if (cached != null && !cached.bitmap.isRecycled()) {
                if (callback != null) callback.run(cached);
                return;
            }
        }
        final Long failed = failedAt.get(name);
        if (failed != null && SystemClock.elapsedRealtime() - failed < RETRY_TIMEOUT) {
            if (callback != null) {
                callback.run(null);
            }
            return;
        }
        Job job = jobs.get(name);
        if (job != null) {
            if (job.document == null && document != null) {
                job.document = document;
                job.parentObject = parentObject;
            }
            if (callback != null) {
                job.callbacks.add(callback);
            }
            return;
        }
        job = new Job(key, slug);
        job.wallpaperSlug = hasSlug ? slug : null;
        job.document = document;
        job.parentObject = parentObject;
        if (callback != null) {
            job.callbacks.add(callback);
        }
        jobs.put(name, job);

        final Job finalJob = job;
        job.preview = preview;
        job.timeout = () -> {
            if (jobs.get(name) != finalJob) return;
            if (finalJob.requestId != 0) ConnectionsManager.getInstance(account).cancelRequest(finalJob.requestId, true);
            finish(finalJob, null);
        };
        AndroidUtilities.runOnUIThread(job.timeout, JOB_TIMEOUT);
        queue.postRunnable(() -> {
            final WallpaperBitmapHolder holder = WallpaperMaskStore.isBundled(slug) ? WallpaperMaskStore.loadBundled(key) : WallpaperMaskStore.load(key);
            AndroidUtilities.runOnUIThread(() -> {
                if (jobs.get(name) != finalJob) return;
                if (holder != null) {
                    finish(finalJob, holder);
                } else if (finalJob.document != null) {
                    loadDocument(finalJob);
                } else {
                    requestWallpaper(finalJob);
                }
            });
        });
    }

    private void requestWallpaper(Job job) {
        if (job.requestedBySlug || !job.slug.equals(job.wallpaperSlug) || isRejected(job.slug)) {
            finish(job, null);
            return;
        }
        job.requestedBySlug = true;
        final TL_account.getWallPaper req = new TL_account.getWallPaper();
        final TLRPC.TL_inputWallPaperSlug inputWallPaper = new TLRPC.TL_inputWallPaperSlug();
        inputWallPaper.slug = job.slug;
        req.wallpaper = inputWallPaper;
        job.requestId = ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (jobs.get(job.key.fileName()) != job) return;
            job.requestId = 0;
            if (response instanceof TLRPC.TL_wallPaper && ((TLRPC.TL_wallPaper) response).document != null) {
                final TLRPC.TL_wallPaper wallPaper = (TLRPC.TL_wallPaper) response;
                job.document = wallPaper.document;
                job.parentObject = wallPaper;
                loadDocument(job);
            } else {
                if (error != null && error.code == 400 && "WALLPAPER_INVALID".equals(error.text)) {
                    setRejected(job.slug);
                }
                finish(job, null);
            }
        }));
    }

    private void loadDocument(Job job) {
        final File file = FileLoader.getInstance(account).getPathToAttach(job.document, true);
        if (file.exists()) {
            rasterize(job, file);
            return;
        }
        final String fileName = FileLoader.getAttachFileName(job.document);
        if (downloads.isEmpty()) {
            NotificationCenter.getInstance(account).addObserver(this, NotificationCenter.fileLoaded);
            NotificationCenter.getInstance(account).addObserver(this, NotificationCenter.fileLoadFailed);
        }
        job.downloadName = fileName;
        ArrayList<Job> waiting = downloads.get(fileName);
        if (waiting != null) {
            waiting.add(job);
            return;
        }
        waiting = new ArrayList<>();
        waiting.add(job);
        downloads.put(fileName, waiting);
        FileLoader.getInstance(account).loadFile(ImageLocation.getForDocument(job.document), job.parentObject != null ? job.parentObject : "wallpaper", null, FileLoader.PRIORITY_NORMAL, 1);
    }

    private void rasterize(Job job, File file) {
        queue.postRunnable(() -> {
            final WallpaperBitmapHolder holder = WallpaperMaskStore.loadOrCreate(job.key, () -> new FileInputStream(file));
            AndroidUtilities.runOnUIThread(() -> finish(job, holder));
        });
    }

    // A pattern the server does not know is not asked for again for a while: otherwise every launch would repeat the request.
    private boolean isRejected(String slug) {
        final long time = getPreferences().getLong(REJECTED_PREFIX + slug, 0);
        return time != 0 && Math.abs(System.currentTimeMillis() - time) < REJECTED_TIMEOUT;
    }

    private void setRejected(String slug) {
        getPreferences().edit().putLong(REJECTED_PREFIX + slug, System.currentTimeMillis()).apply();
    }

    private SharedPreferences getPreferences() {
        final boolean test = ConnectionsManager.getInstance(account).isTestBackend();
        return ApplicationLoader.applicationContext.getSharedPreferences(test ? "wallpaper_patterns_test" : "wallpaper_patterns", Context.MODE_PRIVATE);
    }

    private void removeDownload(String name) {
        downloads.remove(name);
        if (downloads.isEmpty()) {
            NotificationCenter.getInstance(account).removeObserver(this, NotificationCenter.fileLoaded);
            NotificationCenter.getInstance(account).removeObserver(this, NotificationCenter.fileLoadFailed);
        }
    }

    private void finish(Job job, WallpaperBitmapHolder holder) {
        final String name = job.key.fileName();
        if (jobs.get(name) != job) return;
        jobs.remove(name);
        AndroidUtilities.cancelRunOnUIThread(job.timeout);
        if (job.downloadName != null) {
            ArrayList<Job> waiting = downloads.get(job.downloadName);
            if (waiting != null && waiting.remove(job) && waiting.isEmpty()) removeDownload(job.downloadName);
        }
        if (holder == null) {
            failedAt.put(name, SystemClock.elapsedRealtime());
        } else {
            failedAt.remove(name);
            if (job.preview) previews.put(name, holder);
        }
        for (int a = 0, N = job.callbacks.size(); a < N; a++) {
            job.callbacks.get(a).run(holder);
        }
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id != NotificationCenter.fileLoaded && id != NotificationCenter.fileLoadFailed) {
            return;
        }
        if (this.account != account || args.length == 0 || !(args[0] instanceof String)) return;
        String name = (String) args[0];
        ArrayList<Job> waiting = downloads.get(name);
        if (waiting == null) return;
        removeDownload(name);
        for (Job job : waiting) {
            job.downloadName = null;
            if (jobs.get(job.key.fileName()) != job) continue;
            if (id == NotificationCenter.fileLoaded) {
                File file = args.length > 1 && args[1] instanceof File ? (File) args[1]
                        : FileLoader.getInstance(account).getPathToAttach(job.document, true);
                rasterize(job, file);
            } else {
                // The document reference may be stale. Resolve its slug once.
                requestWallpaper(job);
            }
        }
    }
}
