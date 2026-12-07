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
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.CheckBoxCell;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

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
    private final int manualStatusRow = 8;
    private final int realtimePetSyncRow = 9;
    private final int workerUrlRow = 10;
    private final int checkPingRow = 11;
    private final int excludedMusicRow = 12;
    private final int manualDurationRow = 13;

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
        if (previewCard == null) {
            previewCard = new BannerPreviewCard(getContext());
        }
        previewCard.refresh();
        items.add(UItem.asCustom(previewCard, 152));

        items.add(UItem.asHeader(getString(R.string.RG_Banner_Header)));
        items.add(UItem.asButton(bannerModeRow, R.drawable.msg_gallery, getString(R.string.RG_Banner_Mode), getBannerModeLabel())
                .slug("bannerMode"));
        items.add(SettingsHelper.asSwitchCG(showOtherBannersRow, getString(R.string.RG_Banner_ShowOthers))
                .setChecked(CherrygramAppearanceConfig.INSTANCE.getShowOtherBannersEnabled())
                .slug("showOtherBanners"));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Presence_Header)));
        items.add(SettingsHelper.asSwitchCG(sharePresenceRow, getString(R.string.RG_Presence_Share))
                .setChecked(CherrygramAppearanceConfig.INSTANCE.getSharePresenceEnabled())
                .slug("sharePresence"));
        items.add(SettingsHelper.asSwitchCG(shareVoiceRow, getString(R.string.RG_Presence_ShareVoice), getString(R.string.RG_Presence_ShareVoice_Desc))
                .setChecked(CherrygramAppearanceConfig.INSTANCE.getPresenceShareVoice())
                .slug("shareVoice"));

        String gameDesc = RustPresenceManager.hasUsageStatsPermission(getContext())
                ? null
                : getString(R.string.RG_Presence_ShareGames_NeedPerm);
        items.add(SettingsHelper.asSwitchCG(shareGamesRow, getString(R.string.RG_Presence_ShareGames), gameDesc)
                .setChecked(CherrygramAppearanceConfig.INSTANCE.getPresenceShareGames())
                .slug("shareGames"));
        items.add(UItem.asButton(excludedGamesRow, R.drawable.msg_block, getString(R.string.RG_Presence_GameExclusions))
                .slug("excludedGames"));

        String musicDesc = RustPresenceManager.hasMediaListenerPermission(getContext())
                ? null
                : getString(R.string.RG_Presence_ShareMusic_NeedPerm);
        items.add(SettingsHelper.asSwitchCG(shareMusicRow, getString(R.string.RG_Presence_ShareMusic), musicDesc)
                .setChecked(CherrygramAppearanceConfig.INSTANCE.getPresenceShareMusic())
                .slug("shareMusic"));
        items.add(UItem.asButton(excludedMusicRow, R.drawable.msg_block, getString(R.string.RG_Presence_MusicExclusions))
                .slug("excludedMusic"));

        String manualVal = CherrygramAppearanceConfig.INSTANCE.getPresenceManualStatus();
        items.add(UItem.asButton(manualStatusRow, R.drawable.msg_edit, getString(R.string.RG_Presence_ManualStatus), TextUtils.isEmpty(manualVal) ? getString(R.string.RG_Presence_Preset_None) : manualVal)
                .slug("manualStatus"));
        items.add(UItem.asButton(manualDurationRow, R.drawable.msg_autodelete, getString(R.string.RG_Presence_ManualDuration), getManualDurationLabel())
                .slug("manualDuration"));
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
        } else if (item.id == showOtherBannersRow) {
            boolean next = !CherrygramAppearanceConfig.INSTANCE.getShowOtherBannersEnabled();
            CherrygramAppearanceConfig.INSTANCE.setShowOtherBannersEnabled(next);
            SettingsHelper.updateCheckState(view, next);
        } else if (item.id == sharePresenceRow) {
            boolean next = !CherrygramAppearanceConfig.INSTANCE.getSharePresenceEnabled();
            CherrygramAppearanceConfig.INSTANCE.setSharePresenceEnabled(next);
            SettingsHelper.updateCheckState(view, next);
            RustPresenceManager.detectAndSyncNow(currentAccount);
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
        } else if (item.id == manualDurationRow) {
            showManualDurationDialog(view);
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
        } else if (item.id == manualStatusRow) {
            showManualStatusDialog(view);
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

    private void openGalleryPicker() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.setType("image/*");
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(intent, REQ_PICK_BANNER);
        } catch (Throwable t) {
            try {
                Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                fallback.setType("image/*");
                fallback.addCategory(Intent.CATEGORY_OPENABLE);
                startActivityForResult(Intent.createChooser(fallback, getString(R.string.RG_Banner_Mode_Custom)), REQ_PICK_BANNER);
            } catch (Throwable t2) {
                android.util.Log.e("RustBanner", "openGalleryPicker failed", t2);
            }
        }
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        super.onActivityResultFragment(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_BANNER && resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            final Context ctx = ApplicationLoader.applicationContext;
            BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.RG_Banner_Uploading)).show();
            Utilities.globalQueue.postRunnable(() -> {
                File tmp = copyUriToTemp(ctx, uri);
                if (tmp != null) {
                    RustPresenceSync.uploadCustomBannerFromPath(currentAccount, tmp.getAbsolutePath(), ok -> {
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
        }
    }

    private File copyUriToTemp(Context ctx, Uri uri) {
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) return null;
            File dir = new File(ApplicationLoader.getFilesDirFixed(), "rust_cache");
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, "picked_banner_src.tmp");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                }
            }
            return out;
        } catch (Throwable ignored) {
            return null;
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

    private void showManualDurationDialog(View view) {
        ArrayList<String> titles = new ArrayList<>();
        titles.add(getString(R.string.RG_Presence_Dur_Unlimited));
        titles.add(getString(R.string.RG_Presence_Dur_15m));
        titles.add(getString(R.string.RG_Presence_Dur_1h));
        titles.add(getString(R.string.RG_Presence_Dur_4h));
        final long[] durations = new long[]{0L, 15 * 60L, 3600L, 4 * 3600L};
        PopupHelper.show(titles, getString(R.string.RG_Presence_ManualDuration), 0, getContext(), idx -> {
            long dur = durations[Math.max(0, Math.min(idx, durations.length - 1))];
            long exp = dur == 0L ? 0L : (System.currentTimeMillis() / 1000L + dur);
            CherrygramAppearanceConfig.INSTANCE.setPresenceManualExpireAtSec(exp);
            SettingsHelper.updateButtonValue(view, getManualDurationLabel());
            RustPresenceManager.detectAndSyncNow(currentAccount);
        });
    }

    private String getManualDurationLabel() {
        long exp = CherrygramAppearanceConfig.INSTANCE.getPresenceManualExpireAtSec();
        if (exp <= 0L) return getString(R.string.RG_Presence_Dur_Unlimited);
        long remMin = Math.max(1L, (exp - System.currentTimeMillis() / 1000L) / 60L);
        return remMin >= 60L ? ((remMin / 60L) + "h") : (remMin + "m");
    }

    private void showManualStatusDialog(View rowView) {
        ArrayList<String> presets = new ArrayList<>();
        presets.add(getString(R.string.RG_Presence_Preset_None));
        presets.add(getString(R.string.RG_Presence_Preset_Code));
        presets.add(getString(R.string.RG_Presence_Preset_Match));
        presets.add(getString(R.string.RG_Presence_Preset_Busy));
        presets.add(getString(R.string.RG_Presence_Preset_Custom));
        PopupHelper.show(presets, getString(R.string.RG_Presence_ManualStatus), 0, getContext(), idx -> {
            if (idx == 0) {
                CherrygramAppearanceConfig.INSTANCE.setPresenceManualStatus("");
                SettingsHelper.updateButtonValue(rowView, getString(R.string.RG_Presence_Preset_None));
                RustPresenceManager.detectAndSyncNow(currentAccount);
            } else if (idx == 4) {
                showCustomStatusInput(rowView);
            } else {
                String chosen = presets.get(idx);
                CherrygramAppearanceConfig.INSTANCE.setPresenceManualStatus(chosen);
                SettingsHelper.updateButtonValue(rowView, chosen);
                RustPresenceManager.detectAndSyncNow(currentAccount);
            }
        });
    }

    private void showCustomStatusInput(View rowView) {
        EditTextBoldCursor edit = new EditTextBoldCursor(getContext());
        edit.setText(CherrygramAppearanceConfig.INSTANCE.getPresenceManualStatus());
        edit.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, getResourceProvider()));
        edit.setHintTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteHintText, getResourceProvider()));
        FrameLayout wrap = new FrameLayout(getContext());
        wrap.addView(edit, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.FILL_HORIZONTAL, 20, 8, 20, 8));
        AlertDialog.Builder b = new AlertDialog.Builder(getContext(), getResourceProvider());
        b.setTitle(getString(R.string.RG_Presence_ManualStatus));
        b.setView(wrap);
        b.setPositiveButton(getString(R.string.OK), (d, w) -> {
            String v = edit.getText() != null ? edit.getText().toString().trim() : "";
            CherrygramAppearanceConfig.INSTANCE.setPresenceManualStatus(v);
            SettingsHelper.updateButtonValue(rowView, TextUtils.isEmpty(v) ? getString(R.string.RG_Presence_Preset_None) : v);
            RustPresenceManager.detectAndSyncNow(currentAccount);
        });
        b.setNegativeButton(getString(R.string.Cancel), null);
        showDialog(b.create());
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
        private Bitmap customBmp;
        private String cachedPath = "";

        BannerPreviewCard(Context context) {
            super(context);
            setWillNotDraw(false);
            avatarView = new BackupImageView(context);
            avatarView.setRoundRadius(dp(30));

            LinearLayout col = new LinearLayout(context);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            col.addView(avatarView, LayoutHelper.createLinear(60, 60));

            nameView = new TextView(context);
            nameView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
            nameView.setTypeface(AndroidUtilities.bold());
            nameView.setTextColor(Color.WHITE);
            nameView.setSingleLine(true);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(nameView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 8, 0, 0));

            addView(col, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER));
            refresh();
        }

        void refresh() {
            TLRPC.User me = getUserConfig().getCurrentUser();
            if (me != null) {
                nameView.setText(UserObject.getUserName(me));
                AvatarDrawable ad = new AvatarDrawable(me);
                avatarView.setImage(ImageLocation.getForUser(me, ImageLocation.TYPE_SMALL), "60_60", ad, me);
            }
            String p = CherrygramAppearanceConfig.INSTANCE.getBannerLocalCachePath();
            if (CherrygramAppearanceConfig.INSTANCE.getProfileBannerMode() == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM && !TextUtils.isEmpty(p)) {
                if (!p.equals(cachedPath)) {
                    cachedPath = p;
                    customBmp = BitmapFactory.decodeFile(p);
                }
            } else {
                cachedPath = "";
                customBmp = null;
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            int mode = CherrygramAppearanceConfig.INSTANCE.getProfileBannerMode();
            if (mode == CherrygramAppearanceConfig.BANNER_MODE_OFF) {
                canvas.drawColor(getThemedColor(Theme.key_windowBackgroundWhite));
                return;
            }
            if (customBmp != null && !customBmp.isRecycled()) {
                float scale = Math.max((float) w / customBmp.getWidth(), (float) h / customBmp.getHeight());
                float dw = customBmp.getWidth() * scale;
                float dh = customBmp.getHeight() * scale;
                float left = (w - dw) * 0.5f;
                float top = (h - dh) * 0.5f;
                canvas.drawBitmap(customBmp, null, new RectF(left, top, left + dw, top + dh), bannerPaint);
            } else {
                int c1 = parseHexColor(CherrygramAppearanceConfig.INSTANCE.getBannerGradientHex1(), 0xFF2C6FB8);
                int c2 = parseHexColor(CherrygramAppearanceConfig.INSTANCE.getBannerGradientHex2(), 0xFF163B66);
                bannerPaint.setShader(new LinearGradient(0, 0, 0, h, c1, c2, Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, w, h, bannerPaint);
            }
            scrimPaint.setShader(new LinearGradient(0, 0, 0, h, new int[]{0x38000000, 0x00000000, getThemedColor(Theme.key_windowBackgroundWhite)}, new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, scrimPaint);
        }

        private int parseHexColor(String hex, int fallback) {
            try {
                return Color.parseColor(hex);
            } catch (Throwable ignored) {
                return fallback;
            }
        }
    }
}
