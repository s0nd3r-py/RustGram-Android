package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.formatString;
import static org.telegram.messenger.LocaleController.getString;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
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
import org.telegram.messenger.ImageReceiver;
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
import me.s0nd3r.rustgram.presence.RustPresenceManager;
import me.s0nd3r.rustgram.presence.RustPresenceSync;
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

public class BannerAndActivityPreferencesEntry extends BaseCGPreferencesEntry {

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

    private BannerPreviewCard previewCard;
    private String lastPingText = "";

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.RG_BannerAndActivity);
    }

    @Override
    protected String getKey() {
        return "rg_banner_and_activity";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(getString(R.string.RG_Banner_Header)));
        if (previewCard == null) {
            previewCard = new BannerPreviewCard(getContext());
        }
        previewCard.refresh();
        items.add(UItem.asCustom(previewCard, LayoutHelper.WRAP_CONTENT));

        items.add(UItem.asButton(bannerModeRow, R.drawable.msg_gallery, getString(R.string.RG_Banner_Mode), getBannerModeLabel())
                .slug("bannerMode"));
        if (CherrygramAppearanceConfig.INSTANCE.getProfileBannerMode() == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM
                && !TextUtils.isEmpty(CherrygramAppearanceConfig.INSTANCE.getBannerLocalCachePath())) {
            int pct = Math.round(CherrygramAppearanceConfig.INSTANCE.getBannerScale() * 100f);
            items.add(UItem.asButton(customizeLayoutRow, R.drawable.msg_photo_cropfix, getString(R.string.RG_Banner_CustomizeLayout), pct + "%")
                    .slug("customizeLayout"));
        }
        items.add(SettingsHelper.asSwitchCG(showOtherBannersRow, getString(R.string.RG_Banner_ShowOthers))
                .setChecked(CherrygramAppearanceConfig.INSTANCE.getShowOtherBannersEnabled())
                .slug("showOtherBanners"));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Presence_Header)));
        items.add(SettingsHelper.asSwitchCG(sharePresenceRow, getString(R.string.RG_Presence_Share))
                .setChecked(CherrygramAppearanceConfig.INSTANCE.getSharePresenceEnabled())
                .slug("sharePresence"));
        items.add(UItem.asShadow(null));

        // These source preferences remain saved when sharing is switched off.
        if (CherrygramAppearanceConfig.INSTANCE.getSharePresenceEnabled()) {
            items.add(SettingsHelper.asSwitchCG(shareVoiceRow, getString(R.string.RG_Presence_ShareVoice), getString(R.string.RG_Presence_ShareVoice_Desc))
                    .setChecked(CherrygramAppearanceConfig.INSTANCE.getPresenceShareVoice())
                    .slug("shareVoice"));
            items.add(UItem.asShadow(null));

            String gameDesc = RustPresenceManager.hasUsageStatsPermission(getContext())
                    ? null
                    : getString(R.string.RG_Presence_ShareGames_NeedPerm);
            items.add(SettingsHelper.asSwitchCG(shareGamesRow, getString(R.string.RG_Presence_ShareGames), gameDesc)
                    .setChecked(CherrygramAppearanceConfig.INSTANCE.getPresenceShareGames())
                    .slug("shareGames"));
            if (CherrygramAppearanceConfig.INSTANCE.getPresenceShareGames()) {
                items.add(UItem.asButton(excludedGamesRow, R.drawable.msg_block, getString(R.string.RG_Presence_GameExclusions))
                        .slug("excludedGames"));
            }
            items.add(UItem.asShadow(null));

            String musicDesc = RustPresenceManager.hasMediaListenerPermission(getContext())
                    ? null
                    : getString(R.string.RG_Presence_ShareMusic_NeedPerm);
            items.add(SettingsHelper.asSwitchCG(shareMusicRow, getString(R.string.RG_Presence_ShareMusic), musicDesc)
                    .setChecked(CherrygramAppearanceConfig.INSTANCE.getPresenceShareMusic())
                    .slug("shareMusic"));
            if (CherrygramAppearanceConfig.INSTANCE.getPresenceShareMusic()) {
                items.add(UItem.asButton(excludedMusicRow, R.drawable.msg_block, getString(R.string.RG_Presence_MusicExclusions))
                        .slug("excludedMusic"));
            }
            items.add(UItem.asShadow(null));
        }

        items.add(UItem.asHeader(getString(R.string.RG_ClawdPet_Header)));
        items.add(SettingsHelper.asSwitchCG(realtimePetSyncRow, getString(R.string.RG_ClawdPet_RealtimeSync), getString(R.string.RG_ClawdPet_RealtimeSync_Desc))
                .setChecked(CherrygramAppearanceConfig.INSTANCE.getPetRealtimeSync())
                .slug("petRealtimeSync"));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Worker_Header)));
        items.add(UItem.asButton(workerUrlRow, R.drawable.msg_link, getString(R.string.RG_Worker_Url), RustPresenceSync.getWorkerUrl())
                .slug("workerUrl"));
        items.add(UItem.asButton(checkPingRow, R.drawable.msg_speed, getString(R.string.RG_Worker_CheckPing), lastPingText)
                .slug("checkPing"));
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == bannerModeRow) {
            showBannerModeDialog(view);
        } else if (item.id == customizeLayoutRow) {
            openBannerLayoutEditor(null);
        } else if (item.id == showOtherBannersRow) {
            boolean next = !CherrygramAppearanceConfig.INSTANCE.getShowOtherBannersEnabled();
            CherrygramAppearanceConfig.INSTANCE.setShowOtherBannersEnabled(next);
            SettingsHelper.updateCheckState(view, next);
        } else if (item.id == sharePresenceRow) {
            boolean next = !CherrygramAppearanceConfig.INSTANCE.getSharePresenceEnabled();
            CherrygramAppearanceConfig.INSTANCE.setSharePresenceEnabled(next);
            SettingsHelper.updateCheckState(view, next);
            RustPresenceManager.detectAndSyncNow(currentAccount);
            updateRows(true);
        } else if (item.id == shareVoiceRow) {
            boolean next = !CherrygramAppearanceConfig.INSTANCE.getPresenceShareVoice();
            CherrygramAppearanceConfig.INSTANCE.setPresenceShareVoice(next);
            SettingsHelper.updateCheckState(view, next);
            RustPresenceManager.detectAndSyncNow(currentAccount);
        } else if (item.id == shareGamesRow) {
            boolean next = !CherrygramAppearanceConfig.INSTANCE.getPresenceShareGames();
            if (next && !RustPresenceManager.hasUsageStatsPermission(getContext())) {
                try {
                    startActivityForResult(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS), 0);
                } catch (Throwable ignored) {
                }
            }
            CherrygramAppearanceConfig.INSTANCE.setPresenceShareGames(next);
            SettingsHelper.updateCheckState(view, next);
            RustPresenceManager.detectAndSyncNow(currentAccount);
            updateRows(true);
        } else if (item.id == excludedGamesRow) {
            showExcludedAppsDialog(true);
        } else if (item.id == excludedMusicRow) {
            showExcludedAppsDialog(false);
        } else if (item.id == shareMusicRow) {
            boolean next = !CherrygramAppearanceConfig.INSTANCE.getPresenceShareMusic();
            if (next && !RustPresenceManager.hasMediaListenerPermission(getContext())) {
                try {
                    startActivityForResult(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), 0);
                } catch (Throwable ignored) {
                }
            }
            CherrygramAppearanceConfig.INSTANCE.setPresenceShareMusic(next);
            SettingsHelper.updateCheckState(view, next);
            RustPresenceManager.detectAndSyncNow(currentAccount);
            updateRows(true);
        } else if (item.id == realtimePetSyncRow) {
            boolean next = !CherrygramAppearanceConfig.INSTANCE.getPetRealtimeSync();
            CherrygramAppearanceConfig.INSTANCE.setPetRealtimeSync(next);
            SettingsHelper.updateCheckState(view, next);
        } else if (item.id == workerUrlRow) {
            showWorkerUrlDialog(view);
        } else if (item.id == checkPingRow) {
            RustPresenceSync.checkWorkerHealthAsync(rtt -> {
                if (getContext() == null) return kotlin.Unit.INSTANCE;
                if (rtt >= 0) {
                    lastPingText = formatString(R.string.RG_Worker_PingOk, rtt.intValue());
                    BulletinFactory.of(this).createSuccessBulletin(lastPingText).show();
                } else {
                    lastPingText = getString(R.string.RG_Worker_PingFail);
                    BulletinFactory.of(this).createErrorBulletin(lastPingText).show();
                }
                SettingsHelper.updateButtonValue(view, lastPingText);
                return kotlin.Unit.INSTANCE;
            });
        }
    }

    private void showBannerModeDialog(View view) {
        ArrayList<String> titles = new ArrayList<>();
        titles.add(getString(R.string.RG_Banner_Mode_Auto));
        titles.add(getString(R.string.RG_Banner_Mode_Custom));
        titles.add(getString(R.string.RG_Banner_Mode_Off));
        PopupHelper.show(titles, getString(R.string.RG_Banner_Mode), CherrygramAppearanceConfig.INSTANCE.getProfileBannerMode(), getContext(), idx -> {
            if (idx == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM) {
                openGalleryPicker();
            } else {
                CherrygramAppearanceConfig.INSTANCE.setProfileBannerMode(idx);
                RustPresenceSync.pushCurrentBannerConfigAsync(currentAccount);
                SettingsHelper.updateButtonValue(view, getBannerModeLabel());
                if (previewCard != null) previewCard.refresh();
                updateRows(true);
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        // Usage access and notification-listener grants return from system settings.
        RustPresenceManager.detectAndSyncNow(currentAccount);
        updateRows(true);
    }

    @Override
    public void onFragmentDestroy() {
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

    private void handlePickedPhotoEntry(MediaController.PhotoEntry entry) {
        if (getParentActivity() == null || entry == null) return;
        AlertDialog progress = new AlertDialog(getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);
        if (entry.isVideo || entry.editedInfo != null) {
            progress.setMessage(getString(R.string.RG_Banner_ProcessingVideo));
        }
        progress.showDelayed(120);
        RustPresenceSync.prepareBannerVideoFromEntryAsync(currentAccount, entry, prepared -> {
            progress.dismiss();
            if (getParentActivity() == null) return kotlin.Unit.INSTANCE;
            if (prepared == null) {
                BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Banner_UploadFailed)).show();
            } else {
                openBannerLayoutEditor(prepared);
            }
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

    private void handlePickedFilePath(String path) {
        if (getParentActivity() == null || TextUtils.isEmpty(path)) return;
        File src = new File(path);
        String lower = path.toLowerCase(Locale.US);
        boolean looksLikeVideo = RustPresenceSync.isVideoFile(src)
                || lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".m4v")
                || lower.endsWith(".mkv") || lower.endsWith(".webm") || lower.endsWith(".avi");
        if (looksLikeVideo) {
            MediaController.PhotoEntry fakeEntry = new MediaController.PhotoEntry(0, 0, 0, path, 0, true, 0, 0, 0);
            handlePickedPhotoEntry(fakeEntry);
            return;
        }
        AlertDialog progress = new AlertDialog(getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER);
        progress.showDelayed(150);
        Utilities.globalQueue.postRunnable(() -> {
            RustPresenceSync.PreparedBanner prepared = RustPresenceSync.prepareBannerDraftSync(path);
            AndroidUtilities.runOnUIThread(() -> {
                progress.dismiss();
                if (getParentActivity() == null) return;
                if (prepared == null) {
                    BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Banner_UploadFailed)).show();
                } else {
                    openBannerLayoutEditor(prepared);
                }
            });
        });
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        super.onActivityResultFragment(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_BANNER && resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            final Context ctx = ApplicationLoader.applicationContext;
            Utilities.globalQueue.postRunnable(() -> {
                File tmp = copyUriToTemp(ctx, uri);
                AndroidUtilities.runOnUIThread(() -> {
                    if (getParentActivity() == null) return;
                    if (tmp == null) {
                        BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Banner_UploadFailed)).show();
                    } else {
                        handlePickedFilePath(tmp.getAbsolutePath());
                    }
                });
            });
        }
    }

    private File copyUriToTemp(Context ctx, Uri uri) {
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) return null;
            File dir = new File(ApplicationLoader.getFilesDirFixed(), "rust_cache");
            if (!dir.exists()) dir.mkdirs();
            String mime = ctx.getContentResolver().getType(uri);
            String ext = "tmp";
            if (mime != null) {
                if (mime.contains("mp4")) ext = "mp4";
                else if (mime.contains("webm")) ext = "webm";
                else if (mime.contains("video")) ext = "mp4";
                else if (mime.contains("gif")) ext = "gif";
                else if (mime.contains("png")) ext = "png";
                else if (mime.contains("jpeg") || mime.contains("jpg")) ext = "jpg";
            }
            File out = new File(dir, "picked_banner_" + System.currentTimeMillis() + "." + ext);
            try (FileOutputStream fos = new FileOutputStream(out)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                }
            }
            return out;
        } catch (Throwable t) {
            android.util.Log.e("RustBanner", "copyUriToTemp failed", t);
            return null;
        }
    }

    private void openBannerLayoutEditor(RustPresenceSync.PreparedBanner draft) {
        Activity act = getParentActivity();
        if (act == null) return;
        String previewPath = draft != null ? draft.getFullFile().getAbsolutePath() : CherrygramAppearanceConfig.INSTANCE.getBannerLocalCachePath();
        if (TextUtils.isEmpty(previewPath) || !new File(previewPath).exists()) {
            BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Banner_UploadFailed)).show();
            return;
        }

        final float[] editScale = new float[]{draft != null ? 1.0f : CherrygramAppearanceConfig.INSTANCE.getBannerScale()};
        final float[] editOx = new float[]{draft != null ? 0.0f : CherrygramAppearanceConfig.INSTANCE.getBannerOffsetX()};
        final float[] editOy = new float[]{draft != null ? 0.0f : CherrygramAppearanceConfig.INSTANCE.getBannerOffsetY()};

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
        hintTv.setText(getString(R.string.RG_Banner_DragHint));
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
        saveBtn.setOnClickListener(v -> {
            saveBtn.setEnabled(false);
            if (draft == null) {
                CherrygramAppearanceConfig.INSTANCE.setBannerScale(editScale[0]);
                CherrygramAppearanceConfig.INSTANCE.setBannerOffsetX(editOx[0]);
                CherrygramAppearanceConfig.INSTANCE.setBannerOffsetY(editOy[0]);
                RustPresenceSync.pushCurrentBannerConfigAsync(currentAccount);
                sheet.dismiss();
                if (previewCard != null) previewCard.refresh();
                updateRows(true);
                BulletinFactory.of(this).createSuccessBulletin(getString(R.string.RG_Banner_Uploaded)).show();
            } else {
                sheet.dismiss();
                BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.RG_Banner_Uploading)).show();
                RustPresenceSync.uploadPreparedBannerFile(currentAccount, draft, editScale[0], editOx[0], editOy[0], ok -> {
                    AndroidUtilities.runOnUIThread(() -> {
                        if (getContext() == null) return;
                        if (ok) {
                            BulletinFactory.of(this).createSuccessBulletin(getString(R.string.RG_Banner_Uploaded)).show();
                            if (previewCard != null) previewCard.refresh();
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

        sheet.setOnDismissListener(d -> editorPreview.release());
        sheet.setCustomView(root);
        showDialog(sheet);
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
        private ImageReceiver videoParent;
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
                avatarView.setImage(ImageLocation.getForUser(me, ImageLocation.TYPE_SMALL), "68_68", new AvatarDrawable(me), me);
            }
            addView(col, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));

            File f = new File(mediaPath);
            boolean isAnim = RustPresenceSync.isVideoFile(f) || isGifMagic(f);
            if (isAnim) {
                try {
                    AnimatedFileDrawable d = new AnimatedFileDrawable(
                            f, true, 0, 0, null, null, null, 0, currentAccount, true, 0, 0, null, 0, true
                    );
                    if (d.getIntrinsicWidth() > 0 && d.getIntrinsicHeight() > 0) {
                        videoParent = new ImageReceiver(this);
                        d.setParentView(this);
                        d.addParent(videoParent);
                        d.setAllowDecodeSingleFrame(true);
                        d.start();
                        videoDrawable = d;
                    } else {
                        d.recycle();
                    }
                } catch (Throwable ignored) {
                }
            }
            if (videoDrawable == null) {
                bmp = BitmapFactory.decodeFile(mediaPath);
            }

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

        void release() {
            if (videoDrawable != null) {
                if (videoParent != null) videoDrawable.removeParent(videoParent);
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
                int c1 = parseHex(CherrygramAppearanceConfig.INSTANCE.getBannerGradientHex1(), 0xFF2C6FB8);
                int c2 = parseHex(CherrygramAppearanceConfig.INSTANCE.getBannerGradientHex2(), 0xFF163B66);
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

        private boolean isGifMagic(File f) {
            try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
                byte[] h = new byte[6];
                return fis.read(h) == 6 && h[0] == 'G' && h[1] == 'I' && h[2] == 'F' && h[3] == '8';
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    private void showExcludedAppsDialog(boolean gamesMode) {
        List<Pair<String, String>> apps = gamesMode
                ? RustPresenceManager.listInstalledGames(getContext())
                : RustPresenceManager.listInstalledMusicApps(getContext());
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

    private void showWorkerUrlDialog(View rowView) {
        EditTextBoldCursor edit = new EditTextBoldCursor(getContext());
        edit.setText(RustPresenceSync.getWorkerUrl());
        edit.setSingleLine(true);
        edit.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, getResourceProvider()));
        FrameLayout wrap = new FrameLayout(getContext());
        wrap.addView(edit, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.FILL_HORIZONTAL, 20, 8, 20, 8));
        AlertDialog.Builder b = new AlertDialog.Builder(getContext(), getResourceProvider());
        b.setTitle(getString(R.string.RG_Worker_Url));
        b.setView(wrap);
        b.setPositiveButton(getString(R.string.OK), (d, w) -> {
            String v = edit.getText() != null ? edit.getText().toString().trim() : "";
            if (!TextUtils.isEmpty(v)) {
                CherrygramAppearanceConfig.INSTANCE.setRustgramWorkerUrl(v);
                CherrygramAppearanceConfig.INSTANCE.setCachedWorkerSessionToken("");
                SettingsHelper.updateButtonValue(rowView, v);
            }
        });
        b.setNegativeButton(getString(R.string.Cancel), null);
        showDialog(b.create());
    }

    private String getBannerModeLabel() {
        return switch (CherrygramAppearanceConfig.INSTANCE.getProfileBannerMode()) {
            case CherrygramAppearanceConfig.BANNER_MODE_CUSTOM -> getString(R.string.RG_Banner_Mode_Custom);
            case CherrygramAppearanceConfig.BANNER_MODE_OFF -> getString(R.string.RG_Banner_Mode_Off);
            default -> getString(R.string.RG_Banner_Mode_Auto);
        };
    }

    private class BannerPreviewCard extends FrameLayout {
        private final BackupImageView avatarView;
        private final TextView nameView;
        private final Paint bannerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bannerRect = new RectF();
        private final RectF cardRect = new RectF();
        private final android.graphics.Path cardClipPath = new android.graphics.Path();
        private LinearGradient gradShader;
        private android.graphics.RadialGradient autoGlowShader;
        private LinearGradient scrimShader;
        private int cachedW, cachedH, cachedC1, cachedC2, cachedBg;
        private boolean cachedDark, cachedHasBmp;
        private Bitmap customBmp;
        private AnimatedFileDrawable customVideoDrawable;
        private ImageReceiver customVideoParent;
        private android.graphics.Movie customMovie;
        private Bitmap customMovieBmp;
        private Canvas customMovieCanvas;
        private long customMovieStartMs;
        private String cachedPath = "";
        private int loadGeneration = 0;

        BannerPreviewCard(Context context) {
            super(context);
            setWillNotDraw(false);
            setMinimumHeight(dp(136));
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setStrokeWidth(dp(1));
            avatarView = new BackupImageView(context);
            avatarView.setRoundRadius(dp(30));
            avatarView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

            LinearLayout col = new LinearLayout(context);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            col.addView(avatarView, LayoutHelper.createLinear(60, 60));

            nameView = new TextView(context);
            nameView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            nameView.setTypeface(AndroidUtilities.bold());
            nameView.setTextColor(Color.WHITE);
            nameView.setSingleLine(true);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            nameView.setGravity(Gravity.CENTER);
            nameView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            col.addView(nameView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));

            addView(col, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER, 32, 12, 32, 12));
            refresh();
        }

        void release() {
            loadGeneration++;
            if (customVideoDrawable != null) {
                try {
                    if (customVideoParent != null) customVideoDrawable.removeParent(customVideoParent);
                    customVideoDrawable.stop();
                    customVideoDrawable.recycle();
                } catch (Throwable ignored) {
                }
                customVideoDrawable = null;
            }
            customMovie = null;
            customMovieCanvas = null;
            if (customMovieBmp != null) {
                if (!customMovieBmp.isRecycled()) customMovieBmp.recycle();
                customMovieBmp = null;
            }
            if (customBmp != null) {
                if (!customBmp.isRecycled()) customBmp.recycle();
                customBmp = null;
            }
            cachedPath = "";
        }

        private Bitmap decodeScaledBitmap(String path, int maxDim) {
            try {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(path, opts);
                if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;
                int sample = 1;
                while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) {
                    sample *= 2;
                }
                opts.inJustDecodeBounds = false;
                opts.inSampleSize = sample;
                return BitmapFactory.decodeFile(path, opts);
            } catch (Throwable ignored) {
                return null;
            }
        }

        void refresh() {
            setContentDescription(getString(R.string.RG_Banner_Header) + ", " + getBannerModeLabel());
            TLRPC.User me = getUserConfig().getCurrentUser();
            if (me != null) {
                nameView.setText(UserObject.getUserName(me));
                AvatarDrawable ad = new AvatarDrawable(me);
                avatarView.setImage(ImageLocation.getForUser(me, ImageLocation.TYPE_SMALL), "60_60", ad, me);
            }
            final String p = CherrygramAppearanceConfig.INSTANCE.getBannerLocalCachePath();
            if (CherrygramAppearanceConfig.INSTANCE.getProfileBannerMode() == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM && !TextUtils.isEmpty(p)) {
                if (!p.equals(cachedPath)) {
                    release();
                    cachedPath = p;
                    final int gen = loadGeneration;
                    final int acc = currentAccount;
                    Utilities.globalQueue.postRunnable(() -> {
                        File f = new File(p);
                        if (!f.isFile()) return;
                        boolean isGif = isGifPath(p);
                        boolean isVid = !isGif && RustPresenceSync.isVideoFile(f);
                        AnimatedFileDrawable decodedVid = null;
                        android.graphics.Movie decodedMovie = null;
                        Bitmap decodedMovieBmp = null;
                        Bitmap decodedBmp = null;
                        if (isGif || isVid) {
                            try {
                                AnimatedFileDrawable d = new AnimatedFileDrawable(
                                        f, true, 0, 0, null, null, null, 0, acc, true, 0, 0, null, 0, true
                                );
                                if (d.getIntrinsicWidth() > 0 && d.getIntrinsicHeight() > 0) {
                                    decodedVid = d;
                                } else {
                                    d.recycle();
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        if (decodedVid == null && isGif) {
                            try {
                                android.graphics.Movie m = android.graphics.Movie.decodeFile(p);
                                if (m != null && m.width() > 0 && m.height() > 0) {
                                    int mw = Math.min(720, m.width());
                                    int mh = Math.max(1, (int) (m.height() * (mw / (float) m.width())));
                                    decodedMovie = m;
                                    decodedMovieBmp = Bitmap.createBitmap(mw, mh, Bitmap.Config.ARGB_8888);
                                }
                            } catch (Throwable ignored) {
                                decodedMovie = null;
                            }
                        }
                        if (decodedVid == null && decodedMovieBmp == null && !isVid) {
                            decodedBmp = decodeScaledBitmap(p, 1080);
                        }
                        final AnimatedFileDrawable finalVid = decodedVid;
                        final android.graphics.Movie finalMovie = decodedMovie;
                        final Bitmap finalMovieBmp = decodedMovieBmp;
                        final Bitmap finalBmp = decodedBmp;
                        AndroidUtilities.runOnUIThread(() -> {
                            if (gen != loadGeneration || !p.equals(cachedPath)) {
                                if (finalVid != null) {
                                    try { finalVid.recycle(); } catch (Throwable ignored) {}
                                }
                                if (finalMovieBmp != null && !finalMovieBmp.isRecycled()) finalMovieBmp.recycle();
                                if (finalBmp != null && !finalBmp.isRecycled()) finalBmp.recycle();
                                return;
                            }
                            if (finalVid != null) {
                                if (customVideoParent == null) customVideoParent = new ImageReceiver(BannerPreviewCard.this);
                                finalVid.setParentView(BannerPreviewCard.this);
                                finalVid.addParent(customVideoParent);
                                finalVid.setAllowDecodeSingleFrame(true);
                                finalVid.start();
                                customVideoDrawable = finalVid;
                            } else if (finalMovie != null && finalMovieBmp != null) {
                                customMovie = finalMovie;
                                customMovieBmp = finalMovieBmp;
                                customMovieCanvas = new Canvas(finalMovieBmp);
                                customMovieStartMs = 0L;
                            } else {
                                customBmp = finalBmp;
                            }
                            boolean hasMedia = (customVideoDrawable != null && customVideoDrawable.getIntrinsicWidth() > 0)
                                    || (customBmp != null && !customBmp.isRecycled())
                                    || (customMovieBmp != null && !customMovieBmp.isRecycled());
                            nameView.setTextColor((hasMedia || Theme.isCurrentThemeDark()) ? Color.WHITE : getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
                            invalidate();
                        });
                    });
                }
            } else {
                release();
            }
            boolean hasBmp = CherrygramAppearanceConfig.INSTANCE.getProfileBannerMode() == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM
                    && ((customVideoDrawable != null && customVideoDrawable.getIntrinsicWidth() > 0)
                        || (customBmp != null && !customBmp.isRecycled())
                        || (customMovieBmp != null && !customMovieBmp.isRecycled()));
            boolean whiteName = hasBmp || Theme.isCurrentThemeDark();
            nameView.setTextColor(whiteName ? Color.WHITE : getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float padX = dp(16);
            float padY = dp(6);
            cardRect.set(padX, padY, w - padX, h - padY);
            float r = dp(16);
            int bgColor = getThemedColor(Theme.key_windowBackgroundWhite);
            boolean isDark = Theme.isCurrentThemeDark();
            int mode = CherrygramAppearanceConfig.INSTANCE.getProfileBannerMode();
            boolean hasVid = customVideoDrawable != null && customVideoDrawable.getIntrinsicWidth() > 0;
            boolean hasMovie = customMovie != null && customMovieBmp != null && customMovieCanvas != null;
            boolean hasBmp = mode == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM && (hasVid || hasMovie || (customBmp != null && !customBmp.isRecycled()));
            int c1 = parseHexColor(CherrygramAppearanceConfig.INSTANCE.getBannerGradientHex1(), 0xFF2C6FB8);
            int c2 = parseHexColor(CherrygramAppearanceConfig.INSTANCE.getBannerGradientHex2(), 0xFF163B66);
            if (gradShader == null || autoGlowShader == null || cachedW != w || cachedH != h || cachedC1 != c1 || cachedC2 != c2 || cachedDark != isDark) {
                gradShader = new LinearGradient(cardRect.left, cardRect.top, cardRect.left + cardRect.width() * 0.45f, cardRect.bottom, c1, c2, Shader.TileMode.CLAMP);
                autoGlowShader = new android.graphics.RadialGradient(
                        cardRect.centerX(), cardRect.top + cardRect.height() * 0.42f, Math.max(cardRect.width() * 0.65f, cardRect.height()),
                        new int[]{
                                ColorUtils.setAlphaComponent(c1, isDark ? 210 : 104),
                                ColorUtils.setAlphaComponent(c2, isDark ? 128 : 44),
                                0x00000000
                        },
                        new float[]{0f, 0.58f, 1f},
                        Shader.TileMode.CLAMP
                );
                cardClipPath.rewind();
                cardClipPath.addRoundRect(cardRect, r, r, android.graphics.Path.Direction.CW);
                cachedC1 = c1;
                cachedC2 = c2;
                cachedDark = isDark;
            }
            if (scrimShader == null || cachedW != w || cachedH != h || cachedBg != bgColor || cachedHasBmp != hasBmp) {
                scrimShader = hasBmp
                        ? new LinearGradient(
                                0, cardRect.top, 0, cardRect.bottom,
                                new int[]{
                                        0x42000000,
                                        0x00000000,
                                        0x00000000,
                                        ColorUtils.setAlphaComponent(bgColor, 12),
                                        ColorUtils.setAlphaComponent(bgColor, 54),
                                        ColorUtils.setAlphaComponent(bgColor, 130),
                                        ColorUtils.setAlphaComponent(bgColor, 206),
                                        bgColor
                                },
                                new float[]{0f, 0.24f, 0.44f, 0.56f, 0.68f, 0.80f, 0.91f, 1f},
                                Shader.TileMode.CLAMP
                        )
                        : new LinearGradient(
                                0, cardRect.top + cardRect.height() * 0.72f, 0, cardRect.bottom,
                                new int[]{ColorUtils.setAlphaComponent(bgColor, 0), bgColor},
                                new float[]{0f, 1f},
                                Shader.TileMode.CLAMP
                        );
                cachedBg = bgColor;
                cachedHasBmp = hasBmp;
            }
            cachedW = w;
            cachedH = h;

            canvas.save();
            canvas.clipPath(cardClipPath);
            bannerPaint.setShader(null);
            bannerPaint.setColor(bgColor);
            canvas.drawRect(cardRect, bannerPaint);
            if (mode == CherrygramAppearanceConfig.BANNER_MODE_OFF) {
                // Keep clean card base
            } else if (hasBmp) {
                bannerPaint.setShader(gradShader);
                canvas.drawRect(cardRect, bannerPaint);
                bannerPaint.setShader(null);
                float uScale = CherrygramAppearanceConfig.INSTANCE.getBannerScale();
                float uOx = CherrygramAppearanceConfig.INSTANCE.getBannerOffsetX();
                float uOy = CherrygramAppearanceConfig.INSTANCE.getBannerOffsetY();
                if (hasVid) {
                    try {
                        RustPresenceSync.computeBannerDrawRect(
                                cardRect.width(), cardRect.height(),
                                customVideoDrawable.getIntrinsicWidth(), customVideoDrawable.getIntrinsicHeight(),
                                uScale, uOx, uOy, 0f, bannerRect
                        );
                        bannerRect.offset(cardRect.left, cardRect.top);
                        customVideoDrawable.setBounds(
                                Math.round(bannerRect.left),
                                Math.round(bannerRect.top),
                                Math.round(bannerRect.right),
                                Math.round(bannerRect.bottom)
                        );
                        customVideoDrawable.draw(canvas);
                    } catch (Throwable ignored) {
                    }
                } else {
                    Bitmap drawBmp = customBmp;
                    if (hasMovie && customMovieBmp != null && !customMovieBmp.isRecycled()) {
                        try {
                            int dur = customMovie.duration();
                            if (dur <= 0) dur = 1000;
                            long now = android.os.SystemClock.uptimeMillis();
                            if (customMovieStartMs == 0L) customMovieStartMs = now;
                            customMovie.setTime((int) ((now - customMovieStartMs) % dur));
                            customMovieCanvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR);
                            customMovieCanvas.save();
                            customMovieCanvas.scale(customMovieBmp.getWidth() / (float) Math.max(1, customMovie.width()), customMovieBmp.getHeight() / (float) Math.max(1, customMovie.height()));
                            customMovie.draw(customMovieCanvas, 0f, 0f);
                            customMovieCanvas.restore();
                            drawBmp = customMovieBmp;
                            postInvalidateOnAnimation();
                        } catch (Throwable ignored) {
                        }
                    }
                    if (drawBmp != null && !drawBmp.isRecycled()) {
                        RustPresenceSync.computeBannerDrawRect(
                                cardRect.width(), cardRect.height(),
                                drawBmp.getWidth(), drawBmp.getHeight(),
                                uScale, uOx, uOy, 0f, bannerRect
                        );
                        bannerRect.offset(cardRect.left, cardRect.top);
                        bannerPaint.setShader(null);
                        bannerPaint.setFilterBitmap(true);
                        canvas.drawBitmap(drawBmp, null, bannerRect, bannerPaint);
                    }
                }
                scrimPaint.setShader(scrimShader);
                canvas.drawRect(cardRect, scrimPaint);
                scrimPaint.setShader(null);
            } else {
                if (isDark) {
                    bannerPaint.setShader(gradShader);
                    bannerPaint.setAlpha(155);
                    canvas.drawRect(cardRect, bannerPaint);
                    bannerPaint.setAlpha(255);
                }
                bannerPaint.setShader(autoGlowShader);
                canvas.drawRect(cardRect, bannerPaint);
                bannerPaint.setShader(null);
                scrimPaint.setShader(scrimShader);
                canvas.drawRect(cardRect.left, cardRect.top + cardRect.height() * 0.72f, cardRect.right, cardRect.bottom, scrimPaint);
                scrimPaint.setShader(null);
            }
            canvas.restore();

            rimPaint.setColor(isDark ? 0x1FFFFFFF : 0x16000000);
            canvas.drawRoundRect(cardRect, r, r, rimPaint);
        }

        private int parseHexColor(String hex, int fallback) {
            try {
                return Color.parseColor(hex);
            } catch (Throwable ignored) {
                return fallback;
            }
        }

        private boolean isGifPath(String path) {
            try (java.io.FileInputStream fis = new java.io.FileInputStream(path)) {
                byte[] h = new byte[6];
                if (fis.read(h) < 6) return false;
                return h[0] == 'G' && h[1] == 'I' && h[2] == 'F' && h[3] == '8' && (h[4] == '7' || h[4] == '9') && h[5] == 'a';
            } catch (Throwable ignored) {
                return false;
            }
        }
    }
}
