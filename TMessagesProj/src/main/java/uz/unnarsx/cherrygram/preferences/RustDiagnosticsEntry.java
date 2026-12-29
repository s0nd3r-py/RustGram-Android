package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.LocaleController.getString;
import static org.telegram.messenger.LocaleController.formatString;

import android.content.Intent;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.view.View;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.LaunchActivity;

import java.io.File;
import java.util.ArrayList;

import me.s0nd3r.rustgram.features.RustAutomationManager;
import me.s0nd3r.rustgram.presence.RustPresenceManager;
import me.s0nd3r.rustgram.presence.RustPresenceSync;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

/**
 * Diagnostics, Session Safety Inspector, Worker/WebSocket telemetry,
 * Permissions status, and Category Cache Inspector/Cleaner.
 */
public class RustDiagnosticsEntry extends BaseCGPreferencesEntry {

    private static final int ROW_PING_WORKER = 1;
    private static final int ROW_PERM_USAGE = 2;
    private static final int ROW_PERM_NOTIF = 3;
    private static final int ROW_CLEAN_RUST_CACHE = 4;
    private static final int ROW_CLEAN_IMAGES = 5;
    private static final int ROW_CLEAN_VIDEO = 6;
    private static final int ROW_CLEAN_AUDIO = 7;
    private static final int ROW_CLEAN_DOCS = 8;
    private static final int ROW_NOTIFICATION_PREVIEW = 9;

    private String pingValue = null;
    private long sizeRustCache = -1L;
    private long sizeImages = -1L;
    private long sizeVideo = -1L;
    private long sizeAudio = -1L;
    private long sizeDocs = -1L;
    private boolean scanningCache = false;

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.RG_Diagnostics_Title);
    }

    @Override
    protected String getKey() {
        return "rg_diagnostics";
    }

    @Override
    public boolean onFragmentCreate() {
        scanCacheAsync();
        return super.onFragmentCreate();
    }

    @Override
    public void onResume() {
        super.onResume();
        // Android permission screens can change these values while paused.
        if (listView != null) updateRows(false);
    }

    private void scanCacheAsync() {
        if (scanningCache) return;
        scanningCache = true;
        Utilities.globalQueue.postRunnable(() -> {
            long rc = dirSize(new File(ApplicationLoader.getFilesDirFixed(), "rust_cache"));
            File tgRoot = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "../Telegram");
            File cacheRoot = ApplicationLoader.applicationContext.getExternalCacheDir();
            long im = dirSize(new File(cacheRoot, "Telegram Images")) + dirSize(new File(tgRoot, "Telegram Images"));
            long vi = dirSize(new File(cacheRoot, "Telegram Video")) + dirSize(new File(tgRoot, "Telegram Video"));
            long au = dirSize(new File(cacheRoot, "Telegram Audio")) + dirSize(new File(tgRoot, "Telegram Audio"));
            long dc = dirSize(new File(cacheRoot, "Telegram Documents")) + dirSize(new File(tgRoot, "Telegram Documents"));
            AndroidUtilities.runOnUIThread(() -> {
                sizeRustCache = rc;
                sizeImages = im;
                sizeVideo = vi;
                sizeAudio = au;
                sizeDocs = dc;
                scanningCache = false;
                if (listView != null) updateRows(false);
            });
        });
    }

    private static long dirSize(File f) {
        if (f == null || !f.exists()) return 0L;
        if (f.isFile()) return f.length();
        File[] children = f.listFiles();
        if (children == null) return 0L;
        long total = 0L;
        for (File c : children) {
            total += dirSize(c);
        }
        return total;
    }

    private static void wipeDir(File f) {
        if (f == null || !f.exists()) return;
        if (f.isFile()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            return;
        }
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) wipeDir(c);
        }
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(getString(R.string.RG_Diag_SessionHeader)));
        items.add(SettingsHelper.asTextDetail(10, R.drawable.msg_openprofile, getString(R.string.RG_Diag_DeviceModel), Build.MANUFACTURER + " " + Build.MODEL)
                .slug("deviceModel"));
        items.add(UItem.asButton(ROW_NOTIFICATION_PREVIEW, R.drawable.msg_notifications, getString(R.string.RG_NotificationPreview))
                .slug("notificationPreview"));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Worker_Header)));
        String wsState = RustPresenceSync.isRoomConnected()
                ? formatString("RG_Diag_Connected", R.string.RG_Diag_Connected, RustPresenceSync.INSTANCE.getLastRoomRttMs())
                : getString(R.string.RG_Diag_Standby);
        items.add(SettingsHelper.asTextDetail(11, R.drawable.msg_speed, getString(R.string.RG_Diag_WorkerState), wsState)
                .slug("workerState"));
        items.add(UItem.asButton(ROW_PING_WORKER, R.drawable.msg_retry_solar, getString(R.string.RG_Worker_CheckPing),
                pingValue != null ? pingValue : getString(R.string.RG_Diag_NotChecked))
                .slug("workerPing"));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Diag_PermHeader)));
        boolean hasUsage = RustPresenceManager.hasUsageStatsPermission(getContext());
        boolean hasNotif = RustPresenceManager.hasMediaListenerPermission(getContext());
        items.add(UItem.asButton(ROW_PERM_USAGE, R.drawable.msg_bots, getString(R.string.RG_Diag_GameActivity), getString(hasUsage ? R.string.RG_Diag_AccessAllowed : R.string.RG_Diag_AccessNeeded))
                .slug("permUsage"));
        items.add(UItem.asButton(ROW_PERM_NOTIF, R.drawable.files_music, getString(R.string.RG_Diag_MusicActivity), getString(hasNotif ? R.string.RG_Diag_AccessAllowed : R.string.RG_Diag_AccessNeeded))
                .slug("permNotif"));
        items.add(SettingsHelper.asTextDetail(
                12,
                R.drawable.msg_speed,
                getString(R.string.RG_Diag_DeviceState),
                formatString("RG_Diag_Battery", R.string.RG_Diag_Battery, RustAutomationManager.INSTANCE.getLastBatteryPct()) +
                        (RustAutomationManager.INSTANCE.isCharging() ? " · " + getString(R.string.RG_Diag_Charging) : "") +
                        " · " + getString(RustAutomationManager.INSTANCE.isCellularMetered() ? R.string.RG_Diag_Metered : R.string.RG_Diag_Unmetered)
        ).slug("deviceState"));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Diag_CacheHeader)));
        items.add(UItem.asButton(ROW_CLEAN_RUST_CACHE, R.drawable.msg_delete, getString(R.string.RG_Diag_RustCache), fmtSize(sizeRustCache))
                .slug("cleanRustCache"));
        items.add(UItem.asButton(ROW_CLEAN_IMAGES, R.drawable.msg_photos, getString(R.string.LocalPhotoCache), fmtSize(sizeImages))
                .slug("cleanImages"));
        items.add(UItem.asButton(ROW_CLEAN_VIDEO, R.drawable.msg_video, getString(R.string.LocalVideoCache), fmtSize(sizeVideo))
                .slug("cleanVideo"));
        items.add(UItem.asButton(ROW_CLEAN_AUDIO, R.drawable.msg_voice_unmuted, getString(R.string.LocalAudioCache), fmtSize(sizeAudio))
                .slug("cleanAudio"));
        items.add(UItem.asButton(ROW_CLEAN_DOCS, R.drawable.msg_filled_data_files, getString(R.string.LocalDocumentCache), fmtSize(sizeDocs))
                .slug("cleanDocs"));
        items.add(UItem.asShadow(null));
    }

    private String fmtSize(long bytes) {
        if (bytes < 0) return getString(R.string.RG_Diag_Loading);
        return AndroidUtilities.formatFileSize(bytes);
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        int id = item.id;
        if (id == ROW_NOTIFICATION_PREVIEW) {
            LaunchActivity.showInAppNotificationBanner(
                    currentAccount, 0L, 0L, 0,
                    getString(R.string.RG_NotificationPreview_Title),
                    getString(R.string.RG_NotificationPreview_Body),
                    getUserConfig().getCurrentUser(), null
            );
        } else if (id == ROW_PING_WORKER) {
            pingValue = getString(R.string.RG_Diag_Loading);
            SettingsHelper.updateButtonValue(view, pingValue);
            RustPresenceSync.checkWorkerHealthAsync(rtt -> {
                if (getContext() == null) return kotlin.Unit.INSTANCE;
                pingValue = rtt >= 0
                        ? formatString("RG_Engine_LatencyValue", R.string.RG_Engine_LatencyValue, String.valueOf(rtt))
                        : getString(R.string.RG_Worker_PingFail);
                SettingsHelper.updateButtonValue(view, pingValue);
                return kotlin.Unit.INSTANCE;
            });
        } else if (id == ROW_PERM_USAGE) {
            try {
                startActivityForResult(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS), 0);
            } catch (Throwable ignored) {
            }
        } else if (id == ROW_PERM_NOTIF) {
            try {
                startActivityForResult(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), 0);
            } catch (Throwable ignored) {
            }
        } else if (id == ROW_CLEAN_RUST_CACHE || id == ROW_CLEAN_IMAGES || id == ROW_CLEAN_VIDEO || id == ROW_CLEAN_AUDIO || id == ROW_CLEAN_DOCS) {
            if (getContext() == null) return;
            CharSequence label = item.text != null ? item.text : getString(R.string.ClearCache);
            new org.telegram.ui.ActionBar.AlertDialog.Builder(getContext(), getResourceProvider())
                    .setTitle(getString(R.string.ClearCache))
                    .setMessage(label)
                    .setNegativeButton(getString(R.string.Cancel), null)
                    .setPositiveButton(getString(R.string.ClearCache), (d, w) -> performCacheClean(id))
                    .show();
        }
    }

    private void performCacheClean(int id) {
        Utilities.globalQueue.postRunnable(() -> {
            File cacheRoot = ApplicationLoader.applicationContext.getExternalCacheDir();
            File tgRoot = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "../Telegram");
            if (id == ROW_CLEAN_RUST_CACHE) {
                wipeDir(new File(ApplicationLoader.getFilesDirFixed(), "rust_cache"));
            } else if (id == ROW_CLEAN_IMAGES) {
                wipeDir(new File(cacheRoot, "Telegram Images"));
                wipeDir(new File(tgRoot, "Telegram Images"));
            } else if (id == ROW_CLEAN_VIDEO) {
                wipeDir(new File(cacheRoot, "Telegram Video"));
                wipeDir(new File(tgRoot, "Telegram Video"));
            } else if (id == ROW_CLEAN_AUDIO) {
                wipeDir(new File(cacheRoot, "Telegram Audio"));
                wipeDir(new File(tgRoot, "Telegram Audio"));
            } else if (id == ROW_CLEAN_DOCS) {
                wipeDir(new File(cacheRoot, "Telegram Documents"));
                wipeDir(new File(tgRoot, "Telegram Documents"));
            }
            AndroidUtilities.runOnUIThread(() -> {
                if (isFinished || getParentActivity() == null || getContext() == null) return;
                BulletinFactory.of(this).createSuccessBulletin(getString(R.string.ClearCache)).show();
                scanCacheAsync();
            });
        });
    }
}
