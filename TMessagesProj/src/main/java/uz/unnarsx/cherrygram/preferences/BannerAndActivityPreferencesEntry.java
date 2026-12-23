package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.formatString;
import static org.telegram.messenger.LocaleController.getString;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.messenger.SendMessagesHelper;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.CheckBoxCell;
import org.telegram.ui.Components.AnimatedFileDrawable;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.ChatAttachAlert;
import org.telegram.ui.Components.ChatAttachAlertDocumentLayout;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.SeekBarView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

import kotlin.Pair;
import me.s0nd3r.rustgram.cosmetics.RustBannerParticlesView;
import me.s0nd3r.rustgram.cosmetics.RustCosmeticsManager;
import me.s0nd3r.rustgram.cosmetics.RustNameStyleHelper;
import me.s0nd3r.rustgram.cosmetics.UserCosmetics;
import me.s0nd3r.rustgram.presence.RustBannerDecoder;
import me.s0nd3r.rustgram.presence.RustBannerHeaderRenderer;
import me.s0nd3r.rustgram.presence.RustBannerPlayback;
import me.s0nd3r.rustgram.presence.RustPresenceManager;
import me.s0nd3r.rustgram.presence.RustPresenceSync;
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

public abstract class BannerAndActivityPreferencesEntry extends BaseCGPreferencesEntry {

    private static final int REQ_PICK_BANNER = 9411;

    private final int bannerModeRow = 1;
    private final int showOtherBannersRow = 2;
    private final int sharePresenceRow = 3;
    private final int shareVoiceRow = 4;
    private final int shareGamesRow = 5;
    private final int excludedGamesRow = 6;
    private final int shareMusicRow = 7;
    private final int realtimePetSyncRow = 9;
    private final int workerUrlRow = 10;
    private final int checkPingRow = 11;
    private final int excludedMusicRow = 12;
    private final int customizeLayoutRow = 13;

    private BannerPreview previewCard;
    private CherrygramAppearanceConfig.OwnerPreferences owner;
    private boolean resumed;
    private int pendingPermissionRow;
    private String pendingPermissionOrigin;
    private String lastPingText = "";
    private boolean checkingPing;
    private int pingGeneration;

    @Override
    public boolean onFragmentCreate() {
        long uid = getUserConfig().getClientUserId();
        if (uid <= 0 || !super.onFragmentCreate()) return false;
        owner = CherrygramAppearanceConfig.INSTANCE.forOwnerUid(uid);
        return true;
    }

    private boolean ownsScreen() {
        return !isFinished && owner != null && currentAccount == org.telegram.messenger.UserConfig.selectedAccount
                && getUserConfig().getClientUserId() == owner.getOwnerUid();
    }

    protected abstract void fillProfileRows(ArrayList<UItem> items);

    protected void reloadProfilePreview() {
        if (previewCard != null) previewCard.reload(false);
    }

    @Override
    protected String getKey() {
        return "rg_banner_and_activity";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        if (!ownsScreen()) return;
        if (previewCard == null || previewCard.getContext() != getContext()) {
            if (previewCard != null) previewCard.release();
            previewCard = new BannerPreview(getContext());
            previewCard.setActive(resumed);
        }
        previewCard.refresh();
        items.add(UItem.asCustom(previewCard, LayoutHelper.WRAP_CONTENT));
        fillProfileRows(items);
        items.add(UItem.asHeader(getString(R.string.RG_Banner_Header)));

        items.add(UItem.asButton(bannerModeRow, R.drawable.msg_gallery, getString(R.string.RG_Banner_Mode), getBannerModeLabel())
                .slug("bannerMode"));
        if (owner.getProfileBannerMode() == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM
                && !TextUtils.isEmpty(owner.getBannerLocalCachePath())) {
            int pct = Math.round(owner.getBannerScale() * 100f);
            items.add(UItem.asButton(customizeLayoutRow, R.drawable.msg_photo_cropfix, getString(R.string.RG_Banner_CustomizeLayout), pct + "%")
                    .slug("customizeLayout"));
        }
        items.add(SettingsHelper.asSwitchCG(showOtherBannersRow, getString(R.string.RG_Banner_ShowOthers))
                .setChecked(owner.getShowOtherBannersEnabled())
                .slug("showOtherBanners"));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Presence_Header)));
        items.add(SettingsHelper.asSwitchCG(sharePresenceRow, getString(R.string.RG_Presence_Share))
                .setChecked(owner.getSharePresenceEnabled())
                .slug("sharePresence"));

        // These source preferences remain saved when sharing is switched off.
        if (owner.getSharePresenceEnabled()) {
            items.add(SettingsHelper.asSwitchCG(shareVoiceRow, getString(R.string.RG_Presence_ShareVoice), getString(R.string.RG_Presence_ShareVoice_Desc))
                    .setChecked(owner.getPresenceShareVoice())
                    .slug("shareVoice"));

            String gameDesc = RustPresenceManager.hasUsageStatsPermission(getContext())
                    ? null
                    : getString(R.string.RG_Presence_ShareGames_NeedPerm);
            items.add(SettingsHelper.asSwitchCG(shareGamesRow, getString(R.string.RG_Presence_ShareGames), gameDesc)
                    .setChecked(owner.getPresenceShareGames())
                    .slug("shareGames"));
            if (owner.getPresenceShareGames()) {
                items.add(UItem.asButton(excludedGamesRow, R.drawable.msg_block, getString(R.string.RG_Presence_GameExclusions))
                        .slug("excludedGames"));
            }

            String musicDesc = RustPresenceManager.hasMediaListenerPermission(getContext())
                    ? null
                    : getString(R.string.RG_Presence_ShareMusic_NeedPerm);
            items.add(SettingsHelper.asSwitchCG(shareMusicRow, getString(R.string.RG_Presence_ShareMusic), musicDesc)
                    .setChecked(owner.getPresenceShareMusic())
                    .slug("shareMusic"));
            if (owner.getPresenceShareMusic()) {
                items.add(UItem.asButton(excludedMusicRow, R.drawable.msg_block, getString(R.string.RG_Presence_MusicExclusions))
                        .slug("excludedMusic"));
            }
        }
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_ClawdPet_Header)));
        if (RustPresenceSync.petSupportsSync() || owner.getPetRealtimeSync()) {
            items.add(SettingsHelper.asSwitchCG(realtimePetSyncRow, getString(R.string.RG_ClawdPet_RealtimeSync),
                            getString(R.string.RG_ClawdPet_RealtimeSync_Desc))
                    .setChecked(owner.getPetRealtimeSync()).slug("petRealtimeSync"));
        } else {
            items.add(UItem.asButton(realtimePetSyncRow, R.drawable.msg_contact,
                            getString(R.string.RG_ClawdPet_RealtimeSync), getString(R.string.RG_ClawdPet_Mode_Off))
                    .slug("petRealtimeSync"));
        }
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Worker_Header)));
        items.add(UItem.asButton(workerUrlRow, R.drawable.msg_link, getString(R.string.RG_Worker_Url), RustPresenceSync.getWorkerUrl())
                .slug("workerUrl"));
        items.add(UItem.asButton(checkPingRow, R.drawable.msg_speed, getString(R.string.RG_Worker_CheckPing), lastPingText)
                .slug("checkPing"));
        items.add(UItem.asShadow(null));
    }

    @Override
    public void scrollToRow(String key, Runnable unknown) {
        if (owner != null && key != null) {
            if ("excludedGames".equals(key) && !owner.getPresenceShareGames()) key = "shareGames";
            if ("excludedMusic".equals(key) && !owner.getPresenceShareMusic()) key = "shareMusic";
            if (!owner.getSharePresenceEnabled() && ("shareGames".equals(key) || "shareMusic".equals(key)
                    || "shareVoice".equals(key) || "excludedGames".equals(key) || "excludedMusic".equals(key))) key = "sharePresence";
        }
        super.scrollToRow(key, unknown);
    }

    private void confirmSharing(int title, int message, String sources, java.util.function.Consumer<String> grant) {
        if (!ownsScreen() || getContext() == null) return;
        String origin = RustPresenceSync.getWorkerUrl();
        if (origin.isEmpty()) {
            BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_CompactServerMissing)).show();
            scrollToRow("workerUrl", null);
            return;
        }
        String explanation = formatString(message, origin);
        if (!TextUtils.isEmpty(sources)) explanation += "\n\n" + sources;
        AlertDialog.Builder builder = new AlertDialog.Builder(getContext(), getResourceProvider());
        builder.setTitle(getString(title));
        builder.setMessage(explanation);
        builder.setPositiveButton(getString(R.string.ShareFile), (dialog, which) -> {
            if (!resumed || !ownsScreen() || !origin.equals(RustPresenceSync.getWorkerUrl())) return;
            grant.accept(origin);
            updateRows(true);
        });
        builder.setNegativeButton(getString(R.string.Cancel), null);
        showDialog(builder.create());
    }

    private void togglePresence() {
        if (owner.getSharePresenceEnabled()) {
            owner.approvePresence(null);
            RustPresenceManager.detectAndSyncNow(currentAccount);
            updateRows(true);
            return;
        }
        ArrayList<String> sources = new ArrayList<>();
        if (owner.getPresenceShareVoice()) sources.add(getString(R.string.RG_Presence_ShareVoice));
        boolean games = owner.getPresenceShareGames() && RustPresenceManager.hasUsageStatsPermission(getContext());
        boolean music = owner.getPresenceShareMusic() && RustPresenceManager.hasMediaListenerPermission(getContext());
        if (games) sources.add(getString(R.string.RG_Presence_ShareGames));
        if (music) sources.add(getString(R.string.RG_Presence_ShareMusic));
        confirmSharing(R.string.RG_Presence_Share, R.string.RG_CompactShareActivity, TextUtils.join("\n", sources), origin -> {
            if (!games) owner.setPresenceShareGames(false);
            if (!music) owner.setPresenceShareMusic(false);
            owner.approvePresence(origin);
            RustPresenceManager.detectAndSyncNow(currentAccount);
        });
    }

    private boolean hasSourcePermission(int row) {
        return row == shareGamesRow ? RustPresenceManager.hasUsageStatsPermission(getContext())
                : RustPresenceManager.hasMediaListenerPermission(getContext());
    }

    private void toggleActivitySource(int row) {
        if (!owner.getSharePresenceEnabled()) return;
        boolean games = row == shareGamesRow;
        boolean next = games ? !owner.getPresenceShareGames() : !owner.getPresenceShareMusic();
        if (next && !hasSourcePermission(row)) {
            pendingPermissionRow = row;
            pendingPermissionOrigin = RustPresenceSync.getWorkerUrl();
            try {
                startActivityForResult(new Intent(games ? Settings.ACTION_USAGE_ACCESS_SETTINGS
                        : Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), 0);
            } catch (RuntimeException ignored) {
                pendingPermissionRow = 0;
                pendingPermissionOrigin = null;
                BulletinFactory.of(this).createErrorBulletin(getString(games
                        ? R.string.RG_Presence_ShareGames_NeedPerm : R.string.RG_Presence_ShareMusic_NeedPerm)).show();
            }
            return;
        }
        if (games) owner.setPresenceShareGames(next);
        else owner.setPresenceShareMusic(next);
        RustPresenceManager.detectAndSyncNow(currentAccount);
        updateRows(true);
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (!ownsScreen()) return;
        if (item.id == bannerModeRow) {
            showBannerModeDialog();
        } else if (item.id == customizeLayoutRow) {
            openBannerLayoutEditor(null);
        } else if (item.id == showOtherBannersRow) {
            boolean next = !owner.getShowOtherBannersEnabled();
            owner.setShowOtherBannersEnabled(next);
            SettingsHelper.updateCheckState(view, next);
        } else if (item.id == sharePresenceRow) {
            togglePresence();
        } else if (item.id == shareVoiceRow && owner.getSharePresenceEnabled()) {
            boolean next = !owner.getPresenceShareVoice();
            owner.setPresenceShareVoice(next);
            SettingsHelper.updateCheckState(view, next);
            RustPresenceManager.detectAndSyncNow(currentAccount);
        } else if (item.id == shareGamesRow || item.id == shareMusicRow) {
            toggleActivitySource(item.id);
        } else if (item.id == excludedGamesRow) {
            showExcludedAppsDialog(true);
        } else if (item.id == excludedMusicRow) {
            showExcludedAppsDialog(false);
        } else if (item.id == realtimePetSyncRow) {
            if (owner.getPetRealtimeSync()) {
                owner.approvePetSync(null);
                RustPresenceSync.disconnectPetRoom(null);
                updateRows(true);
            } else if (!RustPresenceSync.petSupportsSync()) {
                BaseCGPreferencesEntry appearance = (BaseCGPreferencesEntry) CherrygramPreferencesNavigator.INSTANCE.createAppearance(this);
                appearance.scrollToRow(RustPresenceSync.petSupportsChat() ? "clawdCompanionMode" : "clawdPetMode", null);
            } else {
                confirmSharing(R.string.RG_ClawdPet_RealtimeSync, R.string.RG_CompactSyncPets, null, origin -> {
                    if (RustPresenceSync.petSupportsSync()) owner.approvePetSync(origin);
                });
            }
        } else if (item.id == workerUrlRow) {
            showWorkerUrlDialog();
        } else if (item.id == checkPingRow) {
            String origin = RustPresenceSync.getWorkerUrl();
            if (origin.isEmpty()) {
                showWorkerUrlDialog();
                return;
            }
            if (checkingPing) return;
            checkingPing = true;
            int generation = ++pingGeneration;
            RustPresenceSync.checkWorkerHealthAsync(rtt -> {
                if (generation != pingGeneration) return kotlin.Unit.INSTANCE;
                checkingPing = false;
                if (!resumed || !ownsScreen() || !origin.equals(RustPresenceSync.getWorkerUrl()) || getContext() == null) {
                    return kotlin.Unit.INSTANCE;
                }
                if (rtt >= 0) {
                    lastPingText = formatString(R.string.RG_Worker_PingOk, rtt.intValue());
                    BulletinFactory.of(this).createSuccessBulletin(lastPingText).show();
                } else {
                    lastPingText = getString(R.string.RG_Worker_PingFail);
                    BulletinFactory.of(this).createErrorBulletin(lastPingText).show();
                }
                updateRows(false);
                return kotlin.Unit.INSTANCE;
            });
        }
    }

    private void showBannerModeDialog() {
        ArrayList<String> titles = new ArrayList<>();
        titles.add(getString(R.string.RG_Banner_Mode_Auto));
        titles.add(getString(R.string.RG_Banner_Mode_Custom));
        titles.add(getString(R.string.RG_Banner_Mode_Off));
        PopupHelper.show(titles, getString(R.string.RG_Banner_Mode), owner.getProfileBannerMode(), getContext(), idx -> {
            if (!ownsScreen()) return;
            if (idx == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM) {
                openGalleryPicker();
            } else if (idx == CherrygramAppearanceConfig.BANNER_MODE_AUTO && !RustPresenceSync.getWorkerUrl().isEmpty()) {
                confirmSharing(R.string.RG_Banner_Mode_Auto, R.string.RG_CompactSyncBanner, null, origin -> {
                    owner.approveAutoBanner(origin);
                    owner.setProfileBannerMode(idx);
                    if (previewCard != null) previewCard.reload(true);
                });
            } else {
                owner.approveAutoBanner(null);
                owner.setProfileBannerMode(idx);
                RustPresenceSync.pushCurrentBannerConfigAsync(currentAccount);
                if (previewCard != null) previewCard.reload(true);
                updateRows(true);
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!ownsScreen()) return;
        resumed = true;
        // Grant only the requested source when Android confirmed access for this user and host.
        int requested = pendingPermissionRow;
        String origin = pendingPermissionOrigin;
        pendingPermissionRow = 0;
        pendingPermissionOrigin = null;
        if (requested != 0 && owner.getSharePresenceEnabled() && RustPresenceSync.getWorkerUrl().equals(origin)
                && hasSourcePermission(requested)) {
            if (requested == shareGamesRow) owner.setPresenceShareGames(true);
            else if (requested == shareMusicRow) owner.setPresenceShareMusic(true);
        }
        RustPresenceManager.detectAndSyncNow(currentAccount);
        updateRows(true);
        if (previewCard != null) {
            previewCard.setActive(true);
            previewCard.reload(false);
        }
    }

    @Override
    public void onPause() {
        resumed = false;
        pingGeneration++;
        checkingPing = false;
        if (previewCard != null) previewCard.setActive(false);
        super.onPause();
    }

    @Override
    public void onFragmentDestroy() {
        cancelBannerImport();
        if (previewCard != null) {
            previewCard.release();
        }
        super.onFragmentDestroy();
    }

    private void openGalleryPicker() {
        if (getParentActivity() == null) return;
        try {
            ChatAttachAlert chatAttachAlert = new ChatAttachAlert(getParentActivity(), this, false, false, true, getResourceProvider());
            chatAttachAlert.getPhotoLayout().loadGalleryPhotos();
            chatAttachAlert.setMaxSelectedPhotos(1, true);
            chatAttachAlert.enablePollAttachMode(
                    (1 << ChatAttachAlert.LAYOUT_TYPE_PHOTO) | (1 << ChatAttachAlert.LAYOUT_TYPE_DOCUMENTS)
            );
            chatAttachAlert.setDelegate(new ChatAttachAlert.ChatAttachViewDelegate() {
                @Override
                public void didPressedButton(int button, boolean arg, boolean notify, int scheduleDate, int scheduleRepeatPeriod, long effectId, boolean invertMedia, boolean forceDocument, long payStars) {
                    if (button == 7 || button == 8) {
                        HashMap<Object, Object> photos = chatAttachAlert.getPhotoLayout().getSelectedPhotos();
                        ArrayList<Object> order = chatAttachAlert.getPhotoLayout().getSelectedPhotosOrder();
                        if (!order.isEmpty()) {
                            Object obj = photos.get(order.get(0));
                            if (obj instanceof MediaController.PhotoEntry) {
                                handlePickedPhotoEntry((MediaController.PhotoEntry) obj);
                            } else if (obj instanceof MediaController.SearchImage) {
                                handlePickedSearchImage((MediaController.SearchImage) obj);
                            }
                        }
                    }
                    chatAttachAlert.dismiss(true);
                }

                @Override
                public void didSelectBot(TLRPC.User user) {
                }

                @Override
                public void onCameraOpened() {
                }

                @Override
                public boolean needEnterComment() {
                    return false;
                }

                @Override
                public void doOnIdle(Runnable runnable) {
                    if (runnable != null) runnable.run();
                }
            });
            chatAttachAlert.setDocumentsDelegate(new ChatAttachAlertDocumentLayout.DocumentSelectActivityDelegate() {
                @Override
                public void didSelectFiles(ArrayList<String> files, String caption, ArrayList<TLRPC.MessageEntity> captionEntities, ArrayList<MessageObject> fmessages, boolean notify, int scheduleDate, int scheduleRepeatPeriod, long effectId, boolean invertMedia, long payStars) {
                    if (files != null && !files.isEmpty()) {
                        handlePickedFilePath(files.get(0));
                    }
                    chatAttachAlert.dismiss(true);
                }

                @Override
                public void didSelectPhotos(ArrayList<SendMessagesHelper.SendingMediaInfo> photos, boolean notify, int scheduleDate, int scheduleRepeatPeriod, long payStars) {
                    if (photos != null && !photos.isEmpty()) {
                        SendMessagesHelper.SendingMediaInfo info = photos.get(0);
                        if (info.originalPhotoEntry != null) {
                            handlePickedPhotoEntry(info.originalPhotoEntry);
                        } else if (!TextUtils.isEmpty(info.path)) {
                            handlePickedFilePath(info.path);
                        }
                    }
                    chatAttachAlert.dismiss(true);
                }

                @Override
                public void startDocumentSelectActivity() {
                    chatAttachAlert.dismiss(true);
                    openSystemDocumentPicker();
                }
            });
            chatAttachAlert.init();
            chatAttachAlert.setFocusable(true);
            chatAttachAlert.show();
        } catch (Throwable t) {
            android.util.Log.e("RustBanner", "ChatAttachAlert picker failed, falling back to system picker", t);
            openSystemDocumentPicker();
        }
    }

    private void openSystemDocumentPicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(intent, REQ_PICK_BANNER);
        } catch (Throwable t) {
            try {
                Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                fallback.setType("*/*");
                fallback.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
                fallback.addCategory(Intent.CATEGORY_OPENABLE);
                startActivityForResult(Intent.createChooser(fallback, getString(R.string.RG_Banner_Mode_Custom)), REQ_PICK_BANNER);
            } catch (Throwable t2) {
                android.util.Log.e("RustBanner", "openSystemDocumentPicker failed", t2);
            }
        }
    }

    private static final long MAX_IMPORT_BYTES = 128L * 1024 * 1024;
    private volatile long importGeneration;
    private AlertDialog importProgress;

    private void cancelBannerImport() {
        importGeneration++;
        if (importProgress != null) {
            importProgress.dismiss();
            importProgress = null;
        }
    }

    private long beginBannerImport(boolean video) {
        cancelBannerImport();
        long generation = importGeneration;
        importProgress = new AlertDialog(getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);
        if (video) importProgress.setMessage(getString(R.string.RG_Banner_ProcessingVideo));
        importProgress.setOnCancelListener(dialog -> {
            if (generation == importGeneration) cancelBannerImport();
        });
        importProgress.showDelayed(120);
        return generation;
    }

    private static void deleteTemporaryFile(File file) {
        if (file != null) Utilities.themeQueue.postRunnable(file::delete);
    }

    private void finishBannerImport(long generation, RustPresenceSync.PreparedBanner prepared) {
        boolean current = generation == importGeneration;
        if (current) cancelBannerImport();
        if (!current || !ownsScreen() || getParentActivity() == null) {
            if (prepared != null) deleteTemporaryFile(prepared.getFullFile());
            return;
        }
        if (prepared == null) {
            BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Banner_UploadFailed)).show();
        } else {
            openBannerLayoutEditor(prepared);
        }
    }

    private void handlePickedPhotoEntry(MediaController.PhotoEntry entry) {
        if (!ownsScreen() || getParentActivity() == null || entry == null) return;
        prepareBannerEntry(entry, beginBannerImport(entry.isVideo || entry.editedInfo != null), null);
    }

    private void prepareBannerEntry(MediaController.PhotoEntry entry, long generation, File temporarySource) {
        RustPresenceSync.prepareBannerVideoFromEntryAsync(currentAccount, entry, prepared -> {
            deleteTemporaryFile(temporarySource);
            finishBannerImport(generation, prepared);
            return kotlin.Unit.INSTANCE;
        });
    }

    private void handlePickedSearchImage(MediaController.SearchImage img) {
        if (getParentActivity() == null || img == null) return;
        String path = img.imagePath != null ? img.imagePath : img.getPath();
        if (!TextUtils.isEmpty(path) && new File(path).exists()) {
            handlePickedFilePath(path);
            return;
        }
        if (img.photo != null) {
            TLRPC.PhotoSize size = FileLoader.getClosestPhotoSizeWithSize(img.photo.sizes, AndroidUtilities.getPhotoSize());
            if (size != null) {
                File f = FileLoader.getInstance(currentAccount).getPathToAttach(size, true);
                if (f != null && f.exists()) {
                    handlePickedFilePath(f.getAbsolutePath());
                    return;
                }
            }
        }
        BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Banner_UploadFailed)).show();
    }

    private MediaController.PhotoEntry bannerEntry(String path) {
        String lower = path.toLowerCase(Locale.US);
        boolean video = lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".m4v")
                || lower.endsWith(".mkv") || lower.endsWith(".webm") || lower.endsWith(".avi");
        return new MediaController.PhotoEntry(0, 0, 0, path, 0, video, 0, 0, 0);
    }

    private void handlePickedFilePath(String path) {
        if (!TextUtils.isEmpty(path)) handlePickedPhotoEntry(bannerEntry(path));
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        super.onActivityResultFragment(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_BANNER || resultCode != Activity.RESULT_OK || data == null
                || data.getData() == null || !ownsScreen() || getParentActivity() == null) return;
        Uri uri = data.getData();
        long generation = beginBannerImport(false);
        Utilities.themeQueue.postRunnable(() -> {
            File source = copyUriToTemp(ApplicationLoader.applicationContext, uri, generation);
            AndroidUtilities.runOnUIThread(() -> {
                if (generation != importGeneration || source == null || !ownsScreen() || getParentActivity() == null) {
                    deleteTemporaryFile(source);
                    finishBannerImport(generation, null);
                    return;
                }
                prepareBannerEntry(bannerEntry(source.getAbsolutePath()), generation, source);
            });
        });
    }

    private File copyUriToTemp(Context ctx, Uri uri, long generation) {
        if (!"content".equals(uri.getScheme()) || AndroidUtilities.isInternalUri(uri)) return null;
        File out = null;
        boolean copied = false;
        try (android.os.ParcelFileDescriptor descriptor = ctx.getContentResolver().openFileDescriptor(uri, "r")) {
            if (descriptor == null || AndroidUtilities.isInternalUri(descriptor.getFd())
                    || descriptor.getStatSize() > MAX_IMPORT_BYTES || generation != importGeneration) return null;
            String mime = ctx.getContentResolver().getType(uri);
            String ext = "video/webm".equals(mime) ? ".webm" :
                    mime != null && mime.startsWith("video/") ? ".mp4" : ".tmp";
            out = File.createTempFile("picked_banner_", ext, ctx.getCacheDir());
            try (InputStream stream = new android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor);
                 FileOutputStream output = new FileOutputStream(out)) {
                byte[] buf = new byte[32768];
                long copiedBytes = 0;
                int n;
                while ((n = stream.read(buf)) != -1) {
                    copiedBytes += n;
                    if (n == 0 || copiedBytes > MAX_IMPORT_BYTES || generation != importGeneration) return null;
                    output.write(buf, 0, n);
                }
                if (copiedBytes == 0) return null;
            }
            copied = true;
            return out;
        } catch (Exception ignored) {
            return null;
        } finally {
            if (!copied && out != null) out.delete();
        }
    }

    private void openBannerLayoutEditor(RustPresenceSync.PreparedBanner draft) {
        Activity act = getParentActivity();
        if (act == null || !ownsScreen()) {
            if (draft != null) deleteTemporaryFile(draft.getFullFile());
            return;
        }
        String previewPath = draft != null ? draft.getFullFile().getAbsolutePath() : owner.getBannerLocalCachePath();
        if (TextUtils.isEmpty(previewPath) || !new File(previewPath).exists()) {
            BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Banner_UploadFailed)).show();
            return;
        }

        final float[] editScale = new float[]{draft != null ? 1.0f : owner.getBannerScale()};
        final float[] editOx = new float[]{draft != null ? 0.0f : owner.getBannerOffsetX()};
        final float[] editOy = new float[]{draft != null ? 0.0f : owner.getBannerOffsetY()};

        BottomSheet sheet = new BottomSheet(act, false, getResourceProvider());

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(8), dp(16), dp(16));

        TextView titleTv = new TextView(act);
        titleTv.setText(getString(R.string.RG_Banner_CustomizeLayout));
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 19);
        titleTv.setTypeface(AndroidUtilities.bold());
        titleTv.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
        root.addView(titleTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 10));

        BannerEditorPreviewView editorPreview = new BannerEditorPreviewView(act, previewPath, editScale, editOx, editOy);
        root.addView(editorPreview, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 232, 0, 0, 0, 8));

        TextView hintTv = new TextView(act);
        String uploadOrigin = RustPresenceSync.getWorkerUrl();
        hintTv.setText(getString(R.string.RG_Banner_DragHint) + (uploadOrigin.isEmpty() ? ""
                : "\n" + formatString(R.string.RG_CompactServerTarget, uploadOrigin)));
        hintTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        hintTv.setGravity(Gravity.CENTER);
        hintTv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText3, getResourceProvider()));
        root.addView(hintTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 10));

        LinearLayout scaleHeaderRow = new LinearLayout(act);
        scaleHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        scaleHeaderRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView scaleLabel = new TextView(act);
        scaleLabel.setText(formatString(R.string.RG_Banner_Scale, Math.round(editScale[0] * 100f)));
        scaleLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        scaleLabel.setTypeface(AndroidUtilities.bold());
        scaleLabel.setTextColor(Theme.getColor(Theme.key_dialogTextBlack, getResourceProvider()));
        scaleHeaderRow.addView(scaleLabel, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

        TextView resetBtn = new TextView(act);
        resetBtn.setText(getString(R.string.RG_Banner_ResetPosition));
        resetBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        resetBtn.setTypeface(AndroidUtilities.bold());
        resetBtn.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4, getResourceProvider()));
        resetBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        resetBtn.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(8), 0, ColorUtils.setAlphaComponent(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4, getResourceProvider()), 24)));
        scaleHeaderRow.addView(resetBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        root.addView(scaleHeaderRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 2));

        SeekBarView scaleSeekBar = new SeekBarView(act, getResourceProvider());
        scaleSeekBar.setReportChanges(true);
        scaleSeekBar.setProgress((editScale[0] - 0.5f) / 2.0f);
        scaleSeekBar.setDelegate(new SeekBarView.SeekBarViewDelegate() {
            @Override
            public void onSeekBarDrag(boolean stop, float progress) {
                float s = 0.5f + Utilities.clamp01(progress) * 2.0f;
                if (Math.abs(s - 1.0f) < 0.04f) {
                    s = 1.0f;
                }
                editScale[0] = s;
                scaleLabel.setText(formatString(R.string.RG_Banner_Scale, Math.round(s * 100f)));
                editorPreview.invalidate();
            }
        });
        root.addView(scaleSeekBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 38, 0, 0, 0, 12));

        editorPreview.setOnTransformListener(() -> {
            scaleLabel.setText(formatString(R.string.RG_Banner_Scale, Math.round(editScale[0] * 100f)));
            scaleSeekBar.setProgress((editScale[0] - 0.5f) / 2.0f);
        });

        resetBtn.setOnClickListener(v -> {
            editScale[0] = 1.0f;
            editOx[0] = 0.0f;
            editOy[0] = 0.0f;
            scaleSeekBar.setProgress((1.0f - 0.5f) / 2.0f, true);
            scaleLabel.setText(formatString(R.string.RG_Banner_Scale, 100));
            editorPreview.invalidate();
        });

        TextView saveBtn = new TextView(act);
        saveBtn.setText(getString(draft != null ? R.string.RG_Banner_SaveAndUpload : R.string.Save));
        saveBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        saveBtn.setTypeface(AndroidUtilities.bold());
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setTextColor(Theme.getColor(Theme.key_featuredStickers_buttonText, getResourceProvider()));
        saveBtn.setBackground(Theme.createSimpleSelectorRoundRectDrawable(
                dp(12),
                Theme.getColor(Theme.key_featuredStickers_addButton, getResourceProvider()),
                Theme.getColor(Theme.key_featuredStickers_addButtonPressed, getResourceProvider())
        ));
        boolean[] uploading = {false};
        saveBtn.setOnClickListener(v -> {
            if (!ownsScreen() || uploading[0]) return;
            if (!uploadOrigin.equals(RustPresenceSync.getWorkerUrl())) {
                sheet.dismiss();
                BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Banner_UploadFailed)).show();
                return;
            }
            saveBtn.setEnabled(false);
            if (draft == null) {
                owner.setBannerScale(editScale[0]);
                owner.setBannerOffsetX(editOx[0]);
                owner.setBannerOffsetY(editOy[0]);
                RustPresenceSync.pushCurrentBannerConfigAsync(currentAccount);
                sheet.dismiss();
                if (previewCard != null) previewCard.reload(true);
                updateRows(true);
                BulletinFactory.of(this).createSuccessBulletin(getString(R.string.RG_Banner_Uploaded)).show();
            } else {
                uploading[0] = true;
                sheet.dismiss();
                BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.RG_Banner_Uploading)).show();
                RustPresenceSync.uploadPreparedBannerFile(currentAccount, draft, editScale[0], editOx[0], editOy[0], ok -> {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (!ok) deleteTemporaryFile(draft.getFullFile());
                        if (!ownsScreen() || getContext() == null) return;
                        if (ok) {
                            BulletinFactory.of(this).createSuccessBulletin(getString(R.string.RG_Banner_Uploaded)).show();
                            if (previewCard != null) previewCard.reload(true);
                            updateRows(true);
                        } else {
                            BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Banner_UploadFailed)).show();
                        }
                    });
                    return kotlin.Unit.INSTANCE;
                });
            }
        });
        root.addView(saveBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48));

        sheet.setCustomView(root);
        Runnable closeEditor = () -> {
            editorPreview.release();
            if (draft != null && !uploading[0]) deleteTemporaryFile(draft.getFullFile());
        };
        if (showDialog(sheet, d -> closeEditor.run()) == null) closeEditor.run();
        sheet.setAllowNestedScroll(false);
    }

    private class BannerEditorPreviewView extends FrameLayout {
        private final float[] scaleRef;
        private final float[] oxRef;
        private final float[] oyRef;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bannerRect = new RectF();
        private final RectF cardRect = new RectF();
        private final android.graphics.Path clipPath = new android.graphics.Path();
        private final ScaleGestureDetector scaleDetector;
        private final BackupImageView avatarView;
        private final TextView nameView;
        private Bitmap bmp;
        private AnimatedFileDrawable videoDrawable;
        private RustBannerPlayback playback;
        private boolean released;
        private LinearGradient gradShader;
        private LinearGradient bottomScrimShader;
        private int cachedW, cachedH;
        private float lastX, lastY;
        private boolean dragging;
        private Runnable onTransformListener;

        BannerEditorPreviewView(Context context, String mediaPath, float[] scaleRef, float[] oxRef, float[] oyRef) {
            super(context);
            this.scaleRef = scaleRef;
            this.oxRef = oxRef;
            this.oyRef = oyRef;
            setWillNotDraw(false);
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(dp(1));
            gridPaint.setStyle(Paint.Style.STROKE);
            gridPaint.setStrokeWidth(1f);
            gridPaint.setColor(0x28FFFFFF);

            avatarView = new BackupImageView(context);
            avatarView.setRoundRadius(dp(34));
            LinearLayout col = new LinearLayout(context);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            col.addView(avatarView, LayoutHelper.createLinear(68, 68));
            nameView = new TextView(context);
            nameView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
            nameView.setTypeface(AndroidUtilities.bold());
            nameView.setTextColor(Color.WHITE);
            nameView.setSingleLine(true);
            col.addView(nameView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));
            TLRPC.User me = getUserConfig().getCurrentUser();
            if (me != null) {
                nameView.setText(UserObject.getUserName(me));
                RustNameStyleHelper.applyToTextView(nameView, RustCosmeticsManager.getSelfCosmetics(currentAccount),
                        Color.WHITE, AndroidUtilities.bold());
                avatarView.setImage(ImageLocation.getForUser(me, ImageLocation.TYPE_SMALL), "68_68", new AvatarDrawable(me), me);
            }
            addView(col, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));

            RustBannerDecoder.open(new File(mediaPath), currentAccount, true, media -> {
                if (released || !ownsScreen()) {
                    media.discard();
                    return;
                }
                if (media.drawable != null) {
                    videoDrawable = media.drawable;
                    videoDrawable.setParentView(this);
                    videoDrawable.setAllowDecodeSingleFrame(true);
                    playback = new RustBannerPlayback(this, videoDrawable);
                    updatePlayback();
                } else {
                    bmp = media.bitmap;
                }
                invalidate();
            });

            scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScale(ScaleGestureDetector detector) {
                    float next = scaleRef[0] * detector.getScaleFactor();
                    scaleRef[0] = Math.max(0.5f, Math.min(2.5f, next));
                    if (onTransformListener != null) onTransformListener.run();
                    invalidate();
                    return true;
                }
            });
        }

        void setOnTransformListener(Runnable r) {
            this.onTransformListener = r;
        }

        private void updatePlayback() {
            if (playback != null) playback.setVisible(!released && hasWindowFocus()
                    && getWindowVisibility() == VISIBLE && isShown());
        }

        @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
            super.onWindowFocusChanged(hasWindowFocus);
            updatePlayback();
        }

        @Override protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            updatePlayback();
        }

        void release() {
            if (released) return;
            released = true;
            if (playback != null) {
                playback.release();
                playback = null;
            }
            if (videoDrawable != null) {
                videoDrawable.stop();
                videoDrawable.recycle();
                videoDrawable = null;
            }
            if (bmp != null) {
                bmp.recycle();
                bmp = null;
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            getParent().requestDisallowInterceptTouchEvent(true);
            scaleDetector.onTouchEvent(event);
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                lastX = event.getX();
                lastY = event.getY();
                dragging = true;
                return true;
            } else if (action == MotionEvent.ACTION_MOVE) {
                if (dragging && !scaleDetector.isInProgress() && event.getPointerCount() == 1) {
                    float dx = event.getX() - lastX;
                    float dy = event.getY() - lastY;
                    lastX = event.getX();
                    lastY = event.getY();
                    float panW = Math.max(1f, Math.max(Math.abs(bannerRect.width() - cardRect.width()) * 0.5f, cardRect.width() * 0.35f));
                    float panH = Math.max(1f, Math.max(Math.abs(bannerRect.height() - cardRect.height()) * 0.5f, cardRect.height() * 0.35f));
                    oxRef[0] = Math.max(-1f, Math.min(1f, oxRef[0] + dx / panW));
                    oyRef[0] = Math.max(-1f, Math.min(1f, oyRef[0] + dy / panH));
                    invalidate();
                } else {
                    lastX = event.getX();
                    lastY = event.getY();
                }
                return true;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                return true;
            }
            return super.onTouchEvent(event);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            cardRect.set(0, 0, w, h);
            float r = dp(16);
            int bgTarget = Theme.getColor(Theme.key_windowBackgroundWhite, getResourceProvider());
            if (cachedW != w || cachedH != h || gradShader == null) {
                int c1 = parseHex(owner.getBannerGradientHex1(), 0xFF2C6FB8);
                int c2 = parseHex(owner.getBannerGradientHex2(), 0xFF163B66);
                gradShader = new LinearGradient(0, 0, w * 0.5f, h, c1, c2, Shader.TileMode.CLAMP);
                bottomScrimShader = new LinearGradient(
                        0, h * 0.42f, 0, h,
                        new int[]{
                                ColorUtils.setAlphaComponent(bgTarget, 0),
                                ColorUtils.setAlphaComponent(bgTarget, 30),
                                ColorUtils.setAlphaComponent(bgTarget, 120),
                                ColorUtils.setAlphaComponent(bgTarget, 210),
                                bgTarget
                        },
                        new float[]{0f, 0.3f, 0.6f, 0.85f, 1f},
                        Shader.TileMode.CLAMP
                );
                clipPath.rewind();
                clipPath.addRoundRect(cardRect, r, r, android.graphics.Path.Direction.CW);
                cachedW = w;
                cachedH = h;
            }
            canvas.save();
            canvas.clipPath(clipPath);
            paint.setShader(gradShader);
            canvas.drawRect(cardRect, paint);
            paint.setShader(null);

            if (videoDrawable != null && videoDrawable.getIntrinsicWidth() > 0) {
                RustPresenceSync.computeBannerDrawRect(
                        w, h,
                        videoDrawable.getIntrinsicWidth(),
                        videoDrawable.getIntrinsicHeight(),
                        scaleRef[0], oxRef[0], oyRef[0], 0f, bannerRect
                );
                videoDrawable.setBounds(
                        Math.round(bannerRect.left),
                        Math.round(bannerRect.top),
                        Math.round(bannerRect.right),
                        Math.round(bannerRect.bottom)
                );
                videoDrawable.draw(canvas);
            } else if (bmp != null && !bmp.isRecycled()) {
                RustPresenceSync.computeBannerDrawRect(
                        w, h,
                        bmp.getWidth(), bmp.getHeight(),
                        scaleRef[0], oxRef[0], oyRef[0], 0f, bannerRect
                );
                paint.setFilterBitmap(true);
                canvas.drawBitmap(bmp, null, bannerRect, paint);
            }

            scrimPaint.setShader(bottomScrimShader);
            canvas.drawRect(0, h * 0.42f, w, h, scrimPaint);
            scrimPaint.setShader(null);

            canvas.drawLine(w / 3f, 0, w / 3f, h, gridPaint);
            canvas.drawLine(2f * w / 3f, 0, 2f * w / 3f, h, gridPaint);
            canvas.drawLine(0, h / 3f, w, h / 3f, gridPaint);
            canvas.drawLine(0, 2f * h / 3f, w, 2f * h / 3f, gridPaint);
            canvas.restore();

            rimPaint.setColor(Theme.isCurrentThemeDark() ? 0x2FFFFFFF : 0x22000000);
            canvas.drawRoundRect(cardRect, r, r, rimPaint);
        }

        private int parseHex(String hex, int fallback) {
            try {
                return Color.parseColor(hex);
            } catch (Throwable ignored) {
                return fallback;
            }
        }

    }

    private void showExcludedAppsDialog(boolean gamesMode) {
        if (!ownsScreen() || getParentActivity() == null) return;
        Context app = ApplicationLoader.applicationContext;
        AlertDialog progress = new AlertDialog(getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);
        final boolean[] canceled = {false};
        progress.setOnCancelListener(d -> canceled[0] = true);
        progress.showDelayed(150);
        Utilities.themeQueue.postRunnable(() -> {
            try {
                List<Pair<String, String>> apps = gamesMode
                        ? RustPresenceManager.listInstalledGames(app)
                        : RustPresenceManager.listInstalledMusicApps(app);
                AndroidUtilities.runOnUIThread(() -> {
                    progress.dismiss();
                    if (!canceled[0] && resumed && ownsScreen() && getContext() != null) {
                        presentExcludedApps(gamesMode, apps);
                    }
                });
            } catch (RuntimeException ex) {
                AndroidUtilities.runOnUIThread(() -> {
                    progress.dismiss();
                    if (!canceled[0] && resumed && ownsScreen() && getContext() != null) {
                        BulletinFactory.of(this).createErrorBulletin(getString(R.string.UnknownError)).show();
                    }
                });
            }
        });
    }

    private void presentExcludedApps(boolean gamesMode, List<Pair<String, String>> apps) {
        if (apps.isEmpty()) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.NoResult)).show();
            return;
        }
        LinearLayout list = new LinearLayout(getContext());
        list.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < apps.size(); i++) {
            final String pkg = apps.get(i).getFirst();
            final String label = apps.get(i).getSecond();
            final boolean divider = i < apps.size() - 1;
            final boolean[] checked = new boolean[]{
                    gamesMode ? RustPresenceManager.isGameExcluded(pkg) : RustPresenceManager.isMusicExcluded(pkg)
            };
            CheckBoxCell cell = new CheckBoxCell(getContext(), CheckBoxCell.TYPE_CHECK_BOX_DEFAULT, 21, getResourceProvider());
            cell.setBackground(Theme.getSelectorDrawable(false));
            cell.setText(label, "", checked[0], divider);
            cell.setOnClickListener(v -> {
                if (gamesMode) {
                    RustPresenceManager.toggleGameExcluded(pkg);
                    checked[0] = RustPresenceManager.isGameExcluded(pkg);
                } else {
                    RustPresenceManager.toggleMusicExcluded(pkg);
                    checked[0] = RustPresenceManager.isMusicExcluded(pkg);
                }
                cell.setText(label, "", checked[0], divider, true);
            });
            list.addView(cell, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48));
        }
        ScrollView scroll = new ScrollView(getContext());
        scroll.addView(list);
        AlertDialog.Builder builder = new AlertDialog.Builder(getContext(), getResourceProvider());
        builder.setTitle(getString(gamesMode ? R.string.RG_Presence_GameExclusions : R.string.RG_Presence_MusicExclusions));
        builder.setView(scroll);
        builder.setPositiveButton(getString(R.string.OK), null);
        showDialog(builder.create());
    }

    private void showWorkerUrlDialog() {
        EditTextBoldCursor edit = new EditTextBoldCursor(getContext());
        edit.setText(RustPresenceSync.getWorkerUrl());
        edit.setSingleLine(true);
        edit.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, getResourceProvider()));
        FrameLayout wrap = new FrameLayout(getContext());
        wrap.addView(edit, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.FILL_HORIZONTAL, 20, 8, 20, 8));
        AlertDialog.Builder b = new AlertDialog.Builder(getContext(), getResourceProvider());
        b.setTitle(getString(R.string.RG_Worker_Url));
        b.setMessage(getString(R.string.RG_CompactServerChanged));
        b.setView(wrap);
        b.setPositiveButton(getString(R.string.OK), null);
        b.setNegativeButton(getString(R.string.Cancel), null);
        AlertDialog dialog = b.create();
        if (showDialog(dialog) == null) return;
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            String origin = RustPresenceSync.normalizeWorkerUrl(edit.getText().toString());
            if (origin == null) {
                edit.setError(getString(R.string.RG_CosmeticsWorkerInvalid));
                return;
            }
            if (!ownsScreen()) return;
            if (!origin.equals(RustPresenceSync.getWorkerUrl())) {
                RustPresenceSync.setWorkerUrl(origin);
                pingGeneration++;
                checkingPing = false;
                lastPingText = "";
                updateRows(true);
            }
            dialog.dismiss();
        });
    }

    private String getBannerModeLabel() {
        return switch (owner.getProfileBannerMode()) {
            case CherrygramAppearanceConfig.BANNER_MODE_CUSTOM -> getString(R.string.RG_Banner_Mode_Custom);
            case CherrygramAppearanceConfig.BANNER_MODE_OFF -> getString(R.string.RG_Banner_Mode_Off);
            default -> getString(R.string.RG_Banner_Mode_Auto);
        };
    }

    /** Uses the same crop, playback and palette as the Settings header. */
    private final class BannerPreview extends FrameLayout {
        private final RustBannerHeaderRenderer renderer = new RustBannerHeaderRenderer();
        private final RustBannerParticlesView particles;
        private final BackupImageView avatar;
        private final TextView name;
        private boolean active;
        private boolean released;
        private boolean assigningAvatar;
        private UserCosmetics previousStyle;
        private long styleRevision = -1;
        private int previousTextColor;

        BannerPreview(Context context) {
            super(context);
            setWillNotDraw(false);
            setMinimumHeight(dp(152));
            setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite, getResourceProvider()));
            renderer.setActive(false);
            particles = new RustBannerParticlesView(context);
            particles.setPaused(true);
            addView(particles, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
            LinearLayout column = new LinearLayout(context);
            column.setOrientation(LinearLayout.VERTICAL);
            column.setGravity(Gravity.CENTER_HORIZONTAL);
            avatar = new BackupImageView(context);
            avatar.getImageReceiver().setCurrentAccount(currentAccount);
            avatar.getImageReceiver().setDelegate((receiver, set, thumb, inMemory) -> {
                if (set && !thumb && !assigningAvatar && refreshAutoPalette()) {
                    renderer.bindSelf(currentAccount, this, false, this::refresh);
                    refresh();
                }
            });
            avatar.setRoundRadius(dp(34));
            avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            column.addView(avatar, LayoutHelper.createLinear(68, 68));
            name = new TextView(context);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setGravity(Gravity.CENTER);
            column.addView(name, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));
            addView(column, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT,
                    Gravity.CENTER, 24, 16, 24, 16));
        }

        void refresh() {
            if (released || !ownsScreen()) return;
            TLRPC.User me = getUserConfig().getCurrentUser();
            if (me == null) return;
            UserCosmetics style = RustCosmeticsManager.getSelfCosmetics(currentAccount);
            String displayName = UserObject.getUserName(me);
            boolean renamed = !TextUtils.equals(name.getText(), displayName);
            if (renamed) name.setText(displayName);
            int color = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, getResourceProvider());
            long revision = RustCosmeticsManager.currentRevision();
            if (renamed || !style.equals(previousStyle) || revision != styleRevision || color != previousTextColor) {
                RustNameStyleHelper.applyToTextView(name, style, color, AndroidUtilities.bold());
                styleRevision = revision;
                previousTextColor = color;
            }
            if (previousStyle == null || !style.getAvatarShape().equals(previousStyle.getAvatarShape())) {
                avatar.invalidate();
            }
            previousStyle = style;
            particles.setEffect(style.getBannerEffect());
            particles.setBannerHeight(renderer.getBannerVisible() ? getHeight() : 0);
            invalidate();
        }

        private boolean refreshAutoPalette() {
            if (released || !active || !ownsScreen() || !avatar.getImageReceiver().hasImageLoaded()
                    || owner.getProfileBannerMode() != CherrygramAppearanceConfig.BANNER_MODE_AUTO
                    || me.s0nd3r.rustgram.features.RustControlCenterConfig.isVanillaMode()) return false;
            return RustPresenceSync.syncAutoBannerFromAvatar(currentAccount, avatar.getImageReceiver().getBitmap()) != null;
        }

        void reload(boolean force) {
            if (released || !ownsScreen()) return;
            TLRPC.User me = getUserConfig().getCurrentUser();
            if (me != null) {
                assigningAvatar = true;
                try {
                    avatar.setForUserOrChat(me, new AvatarDrawable(me));
                } finally {
                    assigningAvatar = false;
                }
                refreshAutoPalette();
            }
            renderer.bindSelf(currentAccount, this, force, this::refresh);
            refresh();
        }

        void setActive(boolean value) {
            active = value && !released;
            renderer.setActive(active);
            updateVisibility();
        }

        private void updateVisibility() {
            boolean visible = active && isAttachedToWindow() && isShown() && hasWindowFocus() && getWindowVisibility() == VISIBLE;
            renderer.setDrawingVisible(visible);
            particles.setPaused(!visible);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            updateVisibility();
        }

        @Override protected void onDetachedFromWindow() {
            particles.setPaused(true);
            renderer.setDrawingVisible(false);
            super.onDetachedFromWindow();
        }

        @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
            super.onWindowFocusChanged(hasWindowFocus);
            updateVisibility();
        }

        @Override protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (renderer != null && particles != null) updateVisibility();
        }

        @Override protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (renderer != null && particles != null) updateVisibility();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            boolean visible = renderer.getBannerVisible();
            particles.setBannerHeight(visible ? getHeight() : 0);
            if (visible) {
                renderer.draw(canvas, getWidth(), getHeight(), Theme.getColor(Theme.key_windowBackgroundWhite, getResourceProvider()), 1f);
                if (renderer.getNeedsAnimationFrame()) postInvalidateOnAnimation();
            }
        }

        void release() {
            released = true;
            setActive(false);
            avatar.getImageReceiver().setDelegate(null);
            renderer.release();
        }
    }
}
