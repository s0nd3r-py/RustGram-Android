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

package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.LocaleController.formatString;
import static org.telegram.messenger.LocaleController.getString;

import android.os.Build;
import android.view.View;
import android.widget.ImageView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.LauncherIconController;
import org.telegram.ui.ThemeActivity;

import java.util.ArrayList;
import java.util.Set;

import me.s0nd3r.rustgram.core.RustAvatarShapeHelper;
import me.s0nd3r.rustgram.core.RustEmojiManager;
import me.s0nd3r.rustgram.core.RustFontController;
import me.s0nd3r.rustgram.core.RustMotionBlurController;
import me.s0nd3r.rustgram.core.RustThemeController;
import me.s0nd3r.rustgram.pet.ClawdPetPreviewView;
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper;
import uz.unnarsx.cherrygram.preferences.cells.LauncherIconDrawable;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

public class AppearancePreferencesEntry extends BaseCGPreferencesEntry {

    private final int centerTitleRow = 1;
    private final int hideSearchBar = 2;
    private final int snowflakesRow = 3;

    private final int iconPackRow = 4;
    private final int switchColorRow = 5;
    private final int disableDividersRow = 6;
    private final int iconBasedSplashRow = 7;

    private final int foldersRow = 8;
    private final int bottomTabsRow = 9;
    private final int messagesAndProfilesRow = 10;

    private final int glareEffectsSectionRow = 11;
    private final int glareEffectsStyleRow = 12;
    private final int appIconRow = 13;
    private final int appearanceRow = 14;
    private final int uiStyleRow = 15;
    private final int colorSchemeRow = 16;
    private final int emojiPackRow = 17;
    private final int avatarShapeRow = 18;
    private final int motionBlurTypeRow = 19;
    private final int clawdModeRow = 20;
    private final int clawdSizeRow = 21;
    private final int clawdColorRow = 22;
    private final int clawdCompanionRow = 23;
    private final int clawdRealtimeRow = 24;
    private final int particleStyleRow = 25;
    private final int importEmojiRow = 26;
    private final int importFontRow = 27;
    private final int animatedWallpaperRow = 28;
    private final int editAnimatedWallpaperRow = 29;
    private final int customWallpapersRow = 30;
    private final int visualTweaksSectionRow = 32;
    private final int useSystemEmojiRow = 33;
    private final int useSystemFontsRow = 34;
    private final int clawdSectionRow = 35;
    private final int pixelPetsPickerRow = 37;
    private final int pixelPetsSettingsRow = 38;
    private boolean expandedVisualTweaks = false;
    private boolean expandedClawdSection = false;
    private static final int REQ_IMPORT_EMOJI = 7821;
    private static final int REQ_IMPORT_FONT = 7822;
    private static final int REQ_IMPORT_WALLPAPER = 7823;
    private ClawdPetPreviewView clawdPreviewView;
    private LauncherIconController.LauncherIcon cachedLauncherIcon;
    private LauncherIconDrawable cachedLauncherIconDrawable;
    private boolean previewHostResumed;
    private boolean expandedGlareEffectsSectionRow = false;

    private static final Set<String> GLARE_EFFECTS_SECTION_SLUG = Set.of(
            "glareEffectsType"
    );

    private static final Set<String> VISUAL_TWEAKS_SECTION_SLUGS = Set.of(
            "centerTitle", "hideSearchBar", "avatarShape", "snowflakes",
            "particleStyle", "motionBlur", "switchColor", "dividers"
    );

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.AP_Header_Appearance);
    }

    @Override
    protected String getKey() {
        return DeeplinkHelper.DeepLinksRepo.CG_Appearance;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        // 1. Theme, Style & Icons
        items.add(UItem.asHeader(getString(R.string.RG_Header_StyleAndTheme)));
        items.add(UItem.asButton(uiStyleRow, R.drawable.msg_theme, getString(R.string.RG_UiStyle),
                        RustThemeController.getUiStyleTitle(CherrygramAppearanceConfig.INSTANCE.getUiStyle()))
                .slug("chatUiStyle")
        );
        items.add(UItem.asButton(colorSchemeRow, R.drawable.msg_colors, getString(R.string.RG_ColorScheme),
                        RustThemeController.getActiveSchemeName())
                .slug("chatColorScheme")
        );
        items.add(UItem.asButton(appearanceRow, R.drawable.msg_palette, getString(R.string.RG_ThemeAndColors))
                .slug("appearance")
        );
        LauncherIconController.LauncherIcon activeIcon = LauncherIconController.getCurrentIcon();
        if (cachedLauncherIconDrawable == null || cachedLauncherIcon != activeIcon) {
            cachedLauncherIcon = activeIcon;
            cachedLauncherIconDrawable = new LauncherIconDrawable(getContext(), activeIcon, AndroidUtilities.dp(30));
        }
        final android.graphics.Bitmap customIconBitmap = me.s0nd3r.rustgram.core.RustCustomIconManager.isCustomIconActive()
                ? me.s0nd3r.rustgram.core.RustCustomIconManager.loadBitmap(128) : null;
        final android.graphics.drawable.Drawable appIconDrawable = customIconBitmap != null && !customIconBitmap.isRecycled()
                ? new android.graphics.drawable.BitmapDrawable(getContext().getResources(), customIconBitmap)
                : cachedLauncherIconDrawable;
        items.add(UItem.asButton(appIconRow, R.drawable.msg_gallery, getString(R.string.AppIcon))
                .onBind(view -> {
                    TextCell cell = (TextCell) view;
                    boolean modern = me.s0nd3r.rustgram.design.InterfaceStyle.isModern();
                    cell.setImageLeft(modern ? 16 : 18);
                    cell.setOffsetFromImage(modern ? 56 : 71);
                    ImageView valueImageView = cell.getValueImageView();
                    valueImageView.setImageDrawable(appIconDrawable);
                    valueImageView.setVisibility(View.VISIBLE);
                    cell.requestLayout();
                    cell.invalidate();
                })
                .slug(DeeplinkHelper.DeepLinksRepo.CG_App_Icon)
        );
        items.add(UItem.asButton(iconPackRow, R.drawable.msg_customize, getString(R.string.AP_IconReplacements), getIconPackValueText())
                .slug("iconPack")
        );
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            items.add(
                    SettingsHelper.asSwitchCG(
                            iconBasedSplashRow,
                            getString(R.string.AP_IconBasedSplash)
                    )
                    .setChecked(CherrygramAppearanceConfig.INSTANCE.getIconBasedSplash())
                    .slug("iconBasedSplash")
            );
        }
        items.add(UItem.asShadow(null));

        // 2. Navigation & Layout
        items.add(UItem.asHeader(getString(R.string.RG_Header_Layout)));
        items.add(UItem.asButton(foldersRow, R.drawable.msg_folders, getString(R.string.CP_Filters_Header))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Folders)
        );
        items.add(UItem.asButton(bottomTabsRow, R.drawable.msg_list, getString(R.string.CP_MainTabs_Header))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Tabs)
        );
        items.add(UItem.asButton(messagesAndProfilesRow, R.drawable.msg_discussion, getString(R.string.CP_ProfileReplyBackground))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Messages_And_Profiles)
        );
        items.add(UItem.asButton(avatarShapeRow, R.drawable.msg_openprofile, getString(R.string.RG_CosmeticsDefaultShape), RustAvatarShapeHelper.getShapeTitle(CherrygramAppearanceConfig.INSTANCE.getAvatarShape()))
                .slug("avatarShape")
        );
        items.add(UItem.asShadow(null));

        // 3. Fonts & Emoji (switches and packs grouped together)
        items.add(UItem.asHeader(getString(R.string.RG_Header_FontsAndEmoji)));
        items.add(SettingsHelper.asSwitchCG(useSystemFontsRow, getString(R.string.AP_SystemFonts))
                .setChecked(CherrygramCoreConfig.INSTANCE.getSystemFonts())
                .slug("systemFonts")
        );
        items.add(UItem.asButton(importFontRow, R.drawable.msg_edit, getString(R.string.RG_ImportFont), RustFontController.getFontTitle(CherrygramAppearanceConfig.INSTANCE.getCustomFont()))
                .slug("importFont")
        );
        items.add(SettingsHelper.asSwitchCG(useSystemEmojiRow, getString(R.string.AP_SystemEmoji))
                .setChecked(CherrygramCoreConfig.INSTANCE.getSystemEmoji())
                .slug("systemEmoji")
        );
        items.add(UItem.asButton(emojiPackRow, R.drawable.msg_reactions2, getString(R.string.RG_EmojiPack), RustEmojiManager.getActivePackTitle())
                .slug("emojiPack")
        );
        items.add(UItem.asButton(importEmojiRow, R.drawable.msg_addfolder, getString(R.string.RG_ImportEmoji), ".ttf")
                .slug("importEmoji")
        );
        items.add(UItem.asShadow(null));

        // 4. Wallpapers
        items.add(UItem.asHeader(getString(R.string.RG_Header_Wallpapers)));
        items.add(UItem.asButton(animatedWallpaperRow, R.drawable.msg_gallery, getString(R.string.RG_VideoWallpaper),
                        me.s0nd3r.rustgram.core.RustAnimatedWallpaper.isEnabled()
                                ? getString(R.string.RG_StateOn)
                                : getString(R.string.RG_StateOff))
                .slug("animatedWallpaper")
        );
        if (me.s0nd3r.rustgram.core.RustAnimatedWallpaper.hasWallpaperFile()) {
            items.add(UItem.asButton(editAnimatedWallpaperRow, R.drawable.msg_photo_cropfix, getString(R.string.RG_WallpaperFraming))
                    .slug("editAnimatedWallpaper")
            );
        }
        items.add(SettingsHelper.asSwitchCG(customWallpapersRow, getString(R.string.CP_CustomWallpapers))
                .setChecked(CherrygramChatsConfig.INSTANCE.getCustomWallpapers())
                .slug("customBackground")
        );
        items.add(UItem.asShadow(null));

        // 5. Interface & Header (collapsible accordion keeps screen short & clean)
        items.add(
                SettingsHelper.asExpandableSwitch(
                        visualTweaksSectionRow,
                        R.drawable.msg_settings,
                        getString(R.string.RG_InterfaceTweaks),
                        getVisualTweaksSummary()
                )
                .setCollapsed(!expandedVisualTweaks)
                .setClickCallback(v -> {
                    expandedVisualTweaks = !expandedVisualTweaks;
                    updateRows(true);
                })
                .hideCheckbox(true)
                .slug("interfaceTweaks")
        );
        if (expandedVisualTweaks) {
            items.add(SettingsHelper.asSwitchCG(centerTitleRow, getString(R.string.AP_CenterTitle))
                    .setChecked(CherrygramAppearanceConfig.INSTANCE.getCenterTitle())
                    .slug("centerTitle")
            );
            items.add(SettingsHelper.asSwitchCG(hideSearchBar, getString(R.string.AP_HideSearchBar))
                    .setChecked(CherrygramAppearanceConfig.INSTANCE.getHideSearchFiled())
                    .slug("hideSearchBar")
            );
            items.add(UItem.asButton(snowflakesRow, getString(R.string.CP_Snowflakes_Header), getSnowflakesValueText())
                    .slug("snowflakes")
            );
            items.add(UItem.asButton(particleStyleRow, getString(R.string.RG_ParticleStyle_Title), getParticleStyleValueText())
                    .slug("particleStyle")
            );
            items.add(UItem.asButton(motionBlurTypeRow, getString(R.string.RG_MotionBlur), RustMotionBlurController.getTypeTitle(CherrygramAppearanceConfig.INSTANCE.getMotionBlurType()))
                    .slug("motionBlur")
            );
            if (CherrygramAppearanceConfig.INSTANCE.getMotionBlurType() != RustMotionBlurController.TYPE_OFF) {
                items.add(UItem.asIntSlideView(
                        36,
                        0,
                        CherrygramAppearanceConfig.INSTANCE.getMotionBlurIntensity(),
                        100,
                        val -> val + "%",
                        val -> CherrygramAppearanceConfig.INSTANCE.setMotionBlurIntensity(val)
                ).slug("motionBlurIntensity"));
            }
            items.add(UItem.asButton(switchColorRow, getString(R.string.RG_SwitchColor), getSwitchColorTitle(CherrygramAppearanceConfig.INSTANCE.getSwitchColorPreset()))
                    .slug("switchColor")
            );
            items.add(SettingsHelper.asSwitchCG(disableDividersRow, getString(R.string.AP_DisableDividers))
                    .setChecked(CherrygramAppearanceConfig.INSTANCE.getDisableDividers())
                    .slug("dividers")
            );
        }
        items.add(UItem.asShadow(null));

        // 6. Clawd Pet (collapsible accordion to keep Appearance concise)
        items.add(
                SettingsHelper.asExpandableSwitch(
                        clawdSectionRow,
                        R.drawable.msg_openprofile,
                        getString(R.string.RG_ClawdPet_Header),
                        getClawdModeValueText()
                )
                .setCollapsed(!expandedClawdSection)
                .setClickCallback(v -> {
                    expandedClawdSection = !expandedClawdSection;
                    updateRows(true);
                })
                .hideCheckbox(true)
                .slug("clawdPetSection")
        );
        if (expandedClawdSection) {
            if (clawdPreviewView == null && getContext() != null) {
                clawdPreviewView = new ClawdPetPreviewView(getContext(), getParentLayout(), getResourceProvider());
                clawdPreviewView.setHostActive(previewHostResumed);
            }
            if (clawdPreviewView != null) {
                clawdPreviewView.updateState();
                items.add(UItem.asCustom(clawdPreviewView, 168));
            }
            items.add(UItem.asButton(pixelPetsPickerRow, R.drawable.msg_openprofile, getString(R.string.RG_Pets_Title),
                            me.s0nd3r.rustgram.pet.PetRegistry.localizedName(me.s0nd3r.rustgram.pet.PetSyncManager.getSelfPet(currentAccount)))
                    .slug("pixelPetsPicker")
            );
            items.add(UItem.asButton(pixelPetsSettingsRow, R.drawable.msg_settings, getString(R.string.RG_Pets_Settings), "")
                    .slug("pixelPetsSettings")
            );
            items.add(UItem.asButton(clawdModeRow, R.drawable.msg_openprofile, getString(R.string.RG_ClawdPet_Mode), getClawdModeValueText())
                    .slug("clawdPetMode")
            );
            items.add(UItem.asButton(clawdSizeRow, R.drawable.msg_zoomin, getString(R.string.RG_ClawdPet_Size), getClawdSizeValueText())
                    .slug("clawdPetSize")
            );
            items.add(UItem.asButton(clawdColorRow, R.drawable.msg_colors, getString(R.string.RG_ClawdPet_Color), getClawdColorValueText())
                    .slug("clawdPetColor")
            );
            items.add(UItem.asButton(clawdCompanionRow, R.drawable.msg_contact, getString(R.string.RG_ClawdPet_Companion), getClawdCompanionValueText())
                    .slug("clawdCompanionMode")
            );
            items.add(UItem.asButton(clawdRealtimeRow, R.drawable.msg_retry_solar, getString(R.string.RG_ClawdPet_RealtimeSync),
                            getString(CherrygramAppearanceConfig.INSTANCE.getPetRealtimeSync() ? R.string.NotificationsOn : R.string.NotificationsOff))
                    .slug("clawdRealtimeSync")
            );
        }
        items.add(UItem.asShadow(null));

        items.add(
                SettingsHelper.asExpandableSwitch(
                        glareEffectsSectionRow,
                        R.drawable.msg_photo_settings_solar,
                        getString(R.string.CP_StrokeOnViews),
                        getGlareEffectsValueText()
                )
                .setCollapsed(!expandedGlareEffectsSectionRow)
                .setClickCallback(v -> {
                    expandedGlareEffectsSectionRow = !expandedGlareEffectsSectionRow;
                    updateRows(true);
                })
                .hideCheckbox(true)
                .slug("glareEffects")
        );
        if (expandedGlareEffectsSectionRow) {
            items.add(UItem.asButton(glareEffectsStyleRow, getString(R.string.AP_StrokeOnViews_Type), getGlareEffectsValueText())
                    .slug("glareEffectsType")
            );
        }
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == uiStyleRow) {
            RustThemeController.showUiStyleDialog(this, view, () -> updateRows(true));
            return;
        } else if (item.id == colorSchemeRow) {
            RustThemeController.showColorSchemeDialog(this, view, () -> updateRows(true));
            return;
        } else if (item.id == customWallpapersRow) {
            CherrygramChatsConfig.INSTANCE.setCustomWallpapers(!CherrygramChatsConfig.INSTANCE.getCustomWallpapers());
            SettingsHelper.updateCheckState(view, CherrygramChatsConfig.INSTANCE.getCustomWallpapers());
            return;
        } else if (item.id == visualTweaksSectionRow) {
            expandedVisualTweaks = !expandedVisualTweaks;
            item.collapsed = !expandedVisualTweaks;
            updateRows(true);
            return;
        } else if (item.id == clawdSectionRow) {
            expandedClawdSection = !expandedClawdSection;
            item.collapsed = !expandedClawdSection;
            updateRows(true);
            return;
        } else if (item.id == useSystemEmojiRow) {
            boolean next = !CherrygramCoreConfig.INSTANCE.getSystemEmoji();
            CherrygramCoreConfig.INSTANCE.setSystemEmoji(next);
            SettingsHelper.updateCheckState(view, next);
            return;
        } else if (item.id == useSystemFontsRow) {
            boolean next = !CherrygramCoreConfig.INSTANCE.getSystemFonts();
            CherrygramCoreConfig.INSTANCE.setSystemFonts(next);
            SettingsHelper.updateCheckState(view, next);
            showRestartBulletin();
            return;
        }
        if (item.id == glareEffectsSectionRow) {
            expandedGlareEffectsSectionRow = !expandedGlareEffectsSectionRow;
            item.collapsed = !item.collapsed;

            updateRows(true);
        } else if (item.id == glareEffectsStyleRow) {
            ArrayList<String> configStringKeys = new ArrayList<>();
            ArrayList<Integer> configValues = new ArrayList<>();

            configStringKeys.add(getString(R.string.Disable));
            configValues.add(CherrygramAppearanceConfig.GLARE_EFFECTS_DISABLE);

            configStringKeys.add(getString(R.string.Default));
            configValues.add(CherrygramAppearanceConfig.GLARE_EFFECTS_DEFAULT);

            configStringKeys.add(getString(R.string.AP_StrokeOnViews_Stroke));
            configValues.add(CherrygramAppearanceConfig.GLARE_EFFECTS_STROKE);

            PopupHelper.show(configStringKeys, getString(R.string.CP_StrokeOnViews), configValues.indexOf(CherrygramAppearanceConfig.INSTANCE.getGlareEffectsType()), getContext(), i -> {
                CherrygramAppearanceConfig.INSTANCE.setGlareEffectsType(configValues.get(i));
                SettingsHelper.updateButtonValue(view, getGlareEffectsValueText());

                updateRows(true);
            });
        } else if (item.id == centerTitleRow) {
            CherrygramAppearanceConfig.INSTANCE.setCenterTitle(!CherrygramAppearanceConfig.INSTANCE.getCenterTitle());
            SettingsHelper.updateCheckState(view, CherrygramAppearanceConfig.INSTANCE.getCenterTitle());

            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.cgUpdateCenterTitle);
        } else  if (item.id == hideSearchBar) {
            CherrygramAppearanceConfig.INSTANCE.setHideSearchFiled(!CherrygramAppearanceConfig.INSTANCE.getHideSearchFiled());
            SettingsHelper.updateCheckState(view, CherrygramAppearanceConfig.INSTANCE.getHideSearchFiled());

            getNotificationCenter().postNotificationName(NotificationCenter.cgUpdateSearchFiledVisibility);
        } else if (item.id == snowflakesRow) {
            ArrayList<String> modes = new ArrayList<>();
            modes.add(getString(R.string.RG_Snowflakes_Off));
            modes.add(getString(R.string.RG_Snowflakes_Everywhere));
            modes.add(getString(R.string.RG_Snowflakes_HeaderOnly));
            modes.add(getString(R.string.RG_Snowflakes_ChatsOnly));
            PopupHelper.show(modes, getString(R.string.CP_Snowflakes_Header), getSnowflakesModeIndex(), getContext(), i -> {
                CherrygramAppearanceConfig.INSTANCE.setDrawSnowInActionBar(i == 1 || i == 2);
                CherrygramChatsConfig.INSTANCE.setDrawSnowInChat(i == 1 || i == 3);
                SettingsHelper.updateButtonValue(view, getSnowflakesValueText());
                getParentLayout().rebuildAllFragmentViews(false, false);
            });
        } else if (item.id == particleStyleRow) {
            ArrayList<String> styles = new ArrayList<>();
            styles.add(getString(R.string.RG_ParticleStyle_Snow));
            styles.add(getString(R.string.RG_ParticleStyle_Sakura));
            styles.add(getString(R.string.RG_ParticleStyle_Leaves));
            styles.add(getString(R.string.RG_ParticleStyle_Rain));
            styles.add(getString(R.string.RG_ParticleStyle_Stars));
            styles.add(getString(R.string.RG_ParticleStyle_Hearts));
            int curStyle = CherrygramAppearanceConfig.INSTANCE.getFallingParticleStyle();
            if (curStyle < 0 || curStyle >= styles.size()) {
                curStyle = 0;
            }
            PopupHelper.show(styles, getString(R.string.RG_ParticleStyle_Title), curStyle, getContext(), i -> {
                CherrygramAppearanceConfig.INSTANCE.setFallingParticleStyle(i);
                SettingsHelper.updateButtonValue(view, getParticleStyleValueText());
                getParentLayout().rebuildAllFragmentViews(false, false);
            });
        } else if (item.id == iconBasedSplashRow) {
            CherrygramAppearanceConfig.INSTANCE.setIconBasedSplash(!CherrygramAppearanceConfig.INSTANCE.getIconBasedSplash());
            SettingsHelper.updateCheckState(view, CherrygramAppearanceConfig.INSTANCE.getIconBasedSplash());

            LauncherIconController.applySplashTheme(getParentActivity(), LauncherIconController.getCurrentIcon());
        } else if (item.id == iconPackRow) {
            presentFragment(new IconPacksPreferencesEntry());
        } else if (item.id == switchColorRow) {
            showSwitchColorDialog(view);
        } else if (item.id == disableDividersRow) {
            CherrygramAppearanceConfig.INSTANCE.setDisableDividers(!CherrygramAppearanceConfig.INSTANCE.getDisableDividers());
            SettingsHelper.updateCheckState(view, CherrygramAppearanceConfig.INSTANCE.getDisableDividers());

            Theme.applyCommonTheme();
            updateRows(true);
        } else if (item.id == appIconRow) {
            CherrygramPreferencesNavigator.INSTANCE.createAppIcons(this);
        } else if (item.id == foldersRow) {
            CherrygramPreferencesNavigator.INSTANCE.createFoldersPrefs(this);
        } else if (item.id == bottomTabsRow) {
            CherrygramPreferencesNavigator.INSTANCE.createTabs(this);
        } else if (item.id == messagesAndProfilesRow) {
            CherrygramPreferencesNavigator.INSTANCE.createMessagesAndProfiles(this);
        } else if (item.id == appearanceRow) {
            presentFragment(new ThemeActivity(ThemeActivity.THEME_TYPE_BASIC));
        } else if (item.id == emojiPackRow) {
            RustEmojiManager.selectOrInstallPack(this, view, () -> updateRows(true));
        } else if (item.id == importEmojiRow) {
            openAssetFilePicker(REQ_IMPORT_EMOJI);
        } else if (item.id == importFontRow) {
            RustFontController.showFontPickerDialog(this, () -> openAssetFilePicker(REQ_IMPORT_FONT), () -> updateRows(true));
        } else if (item.id == animatedWallpaperRow) {
            openAssetFilePicker(REQ_IMPORT_WALLPAPER);
        } else if (item.id == editAnimatedWallpaperRow) {
            presentFragment(new me.s0nd3r.rustgram.core.AnimatedWallpaperEditorActivity());
        } else if (item.id == avatarShapeRow) {
            showAvatarShapeDialog(view);
        } else if (item.id == motionBlurTypeRow) {
            showMotionBlurDialog(view);
        } else if (item.id == pixelPetsPickerRow) {
            presentFragment(new me.s0nd3r.rustgram.pet.PixelPetsActivity());
        } else if (item.id == pixelPetsSettingsRow) {
            presentFragment(new me.s0nd3r.rustgram.pet.PixelPetsSettingsActivity());
        } else if (item.id == clawdModeRow) {
            showClawdModeDialog(view);
        } else if (item.id == clawdSizeRow) {
            showClawdSizeDialog(view);
        } else if (item.id == clawdColorRow) {
            showClawdColorDialog(view);
        } else if (item.id == clawdCompanionRow) {
            showClawdCompanionDialog(view);
        } else if (item.id == clawdRealtimeRow) {
            if (!me.s0nd3r.rustgram.presence.RustPresenceSync.petSupportsSync()
                    && !CherrygramAppearanceConfig.INSTANCE.getPetRealtimeSync()) {
                scrollToRow(me.s0nd3r.rustgram.presence.RustPresenceSync.petSupportsChat()
                        ? "clawdCompanionMode" : "clawdPetMode", null);
                return;
            }
            BaseCGPreferencesEntry screen = (BaseCGPreferencesEntry) CherrygramPreferencesNavigator.INSTANCE.createProfileCustomization(this);
            screen.scrollToRow("petRealtimeSync", null);
        }
    }

    private void openAssetFilePicker(int requestCode) {
        if (getParentActivity() == null) return;
        try {
            android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            startActivityForResult(intent, requestCode);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, android.content.Intent data) {
        if (resultCode != android.app.Activity.RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        if (requestCode == REQ_IMPORT_WALLPAPER) {
            final android.net.Uri wpUri = data.getData();
            final android.content.Context wpCtx = getContext();
            if (wpCtx == null) return;
            org.telegram.messenger.Utilities.globalQueue.postRunnable(() -> {
                final boolean imported = me.s0nd3r.rustgram.core.RustAnimatedWallpaper.importFromUri(wpCtx, wpUri, null);
                AndroidUtilities.runOnUIThread(() -> {
                    if (imported) {
                        updateRows(true);
                        presentFragment(new me.s0nd3r.rustgram.core.AnimatedWallpaperEditorActivity());
                    } else {
                        org.telegram.ui.Components.BulletinFactory.of(this)
                                .createErrorBulletin(getString(R.string.RGWallpaperReadError))
                                .show();
                    }
                });
            });
            return;
        }
        if (requestCode != REQ_IMPORT_EMOJI && requestCode != REQ_IMPORT_FONT) {
            return;
        }
        final android.net.Uri uri = data.getData();
        final android.content.Context ctx = getContext();
        if (ctx == null) return;
        org.telegram.messenger.Utilities.globalQueue.postRunnable(() -> {
            java.io.File temp = new java.io.File(ctx.getCacheDir(), requestCode == REQ_IMPORT_EMOJI ? "import_emoji.ttf" : "import_font.ttf");
            boolean ok = false;
            try (java.io.InputStream is = ctx.getContentResolver().openInputStream(uri);
                 java.io.FileOutputStream os = new java.io.FileOutputStream(temp)) {
                if (is != null) {
                    byte[] buf = new byte[16 * 1024];
                    int n;
                    long total = 0;
                    while ((n = is.read(buf)) > 0 && total < 64L * 1024L * 1024L) {
                        os.write(buf, 0, n);
                        total += n;
                    }
                    os.flush();
                    ok = requestCode == REQ_IMPORT_EMOJI
                            ? RustEmojiManager.importCustomEmojiFile(temp)
                            : RustFontController.importCustomFontFile(temp);
                }
            } catch (Throwable ignored) {
                ok = false;
            } finally {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
            final boolean imported = ok;
            AndroidUtilities.runOnUIThread(() -> {
                if (imported) {
                    org.telegram.ui.Components.BulletinFactory.of(this)
                            .createSuccessBulletin(requestCode == REQ_IMPORT_EMOJI ? getString(R.string.RGEmojiImported) : getString(R.string.RGFontImported))
                            .show();
                    updateRows(true);
                } else {
                    org.telegram.ui.Components.BulletinFactory.of(this)
                            .createErrorBulletin(getString(R.string.RGFontReadError))
                            .show();
                }
            });
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        previewHostResumed = true;
        if (clawdPreviewView != null) clawdPreviewView.setHostActive(true);
        updateRows(true);
    }

    @Override
    public void onPause() {
        previewHostResumed = false;
        if (clawdPreviewView != null) clawdPreviewView.setHostActive(false);
        super.onPause();
    }

    private void syncClawdPetState() {
        if (clawdPreviewView != null) {
            clawdPreviewView.updateState();
        }
        if (getParentActivity() instanceof LaunchActivity) {
            ((LaunchActivity) getParentActivity()).refreshGlobalPetOverlay();
        }
    }

    private void showClawdModeDialog(View view) {
        ArrayList<String> titles = new ArrayList<>();
        ArrayList<Integer> modes = new ArrayList<>();
        titles.add(getString(R.string.RG_ClawdPet_Mode_Off));
        modes.add(CherrygramAppearanceConfig.CLAWD_MODE_OFF);
        titles.add(getString(R.string.RG_ClawdPet_Mode_ChatsOnly));
        modes.add(CherrygramAppearanceConfig.CLAWD_MODE_CHATS_ONLY);
        titles.add(getString(R.string.RG_ClawdPet_Mode_Everywhere));
        modes.add(CherrygramAppearanceConfig.CLAWD_MODE_EVERYWHERE);
        int curMode = CherrygramAppearanceConfig.INSTANCE.getClawdPetMode();
        int curIdx = Math.max(0, modes.indexOf(curMode));
        PopupHelper.show(titles, getString(R.string.RG_ClawdPet_Mode), curIdx, getContext(), idx -> {
            CherrygramAppearanceConfig.INSTANCE.setClawdPetMode(modes.get(idx));
            if (modes.get(idx) == CherrygramAppearanceConfig.CLAWD_MODE_OFF) {
                stopPetSharing();
            }
            SettingsHelper.updateButtonValue(view, getClawdModeValueText());
            syncClawdPetState();
            updateRows(true);
        });
    }

    private void showClawdSizeDialog(View view) {
        ArrayList<String> titles = new ArrayList<>();
        titles.add(getString(R.string.RG_ClawdPet_Size_Compact));
        titles.add(getString(R.string.RG_ClawdPet_Size_Medium));
        titles.add(getString(R.string.RG_ClawdPet_Size_Large));
        PopupHelper.show(titles, getString(R.string.RG_ClawdPet_Size), CherrygramAppearanceConfig.INSTANCE.getClawdPetSize(), getContext(), idx -> {
            CherrygramAppearanceConfig.INSTANCE.setClawdPetSize(idx);
            SettingsHelper.updateButtonValue(view, getClawdSizeValueText());
            syncClawdPetState();
            updateRows(true);
        });
    }

    private void showClawdColorDialog(View view) {
        ArrayList<String> titles = new ArrayList<>();
        titles.add(getString(R.string.RG_ClawdPet_Color_Classic));
        titles.add(getString(R.string.RG_ClawdPet_Color_RustOrange));
        titles.add(getString(R.string.RG_ClawdPet_Color_ThemeAccent));
        PopupHelper.show(titles, getString(R.string.RG_ClawdPet_Color), CherrygramAppearanceConfig.INSTANCE.getClawdPetColor(), getContext(), idx -> {
            CherrygramAppearanceConfig.INSTANCE.setClawdPetColor(idx);
            SettingsHelper.updateButtonValue(view, getClawdColorValueText());
            syncClawdPetState();
            updateRows(true);
        });
    }

    private static void stopPetSharing() {
        CherrygramAppearanceConfig.INSTANCE.revokePublishingApprovals(null, true);
        me.s0nd3r.rustgram.presence.RustPresenceSync.disconnectPetRoom(null);
    }

    private void showClawdCompanionDialog(View view) {
        ArrayList<String> titles = new ArrayList<>();
        titles.add(getString(R.string.RG_ClawdPet_Companion_Auto));
        titles.add(getString(R.string.RG_ClawdPet_Companion_Always));
        titles.add(getString(R.string.RG_ClawdPet_Companion_Off));
        PopupHelper.show(titles, getString(R.string.RG_ClawdPet_Companion), CherrygramAppearanceConfig.INSTANCE.getClawdCompanionMode(), getContext(), idx -> {
            CherrygramAppearanceConfig.INSTANCE.setClawdCompanionMode(idx);
            if (idx == CherrygramAppearanceConfig.CLAWD_COMPANION_OFF) {
                stopPetSharing();
            }
            SettingsHelper.updateButtonValue(view, getClawdCompanionValueText());
            syncClawdPetState();
            updateRows(true);
        });
    }

    private void showAvatarShapeDialog(View view) {
        ArrayList<String> titles = new ArrayList<>();
        for (int i = 0; i <= 11; i++) {
            titles.add(RustAvatarShapeHelper.getShapeTitle(i));
        }
        PopupHelper.show(titles, getString(R.string.RG_CosmeticsDefaultShape), CherrygramAppearanceConfig.INSTANCE.getAvatarShape(), getContext(), idx -> {
            CherrygramAppearanceConfig.INSTANCE.setAvatarShape(idx);
            SettingsHelper.updateButtonValue(view, RustAvatarShapeHelper.getShapeTitle(idx));
            getParentLayout().rebuildAllFragmentViews(false, false);
            updateRows(true);
        });
    }

    private void showMotionBlurDialog(View view) {
        ArrayList<String> titles = new ArrayList<>();
        for (int i = 0; i <= 3; i++) {
            titles.add(RustMotionBlurController.getTypeTitle(i));
        }
        PopupHelper.show(titles, getString(R.string.RG_MotionBlur), CherrygramAppearanceConfig.INSTANCE.getMotionBlurType(), getContext(), idx -> {
            CherrygramAppearanceConfig.INSTANCE.setMotionBlurType(idx);
            SettingsHelper.updateButtonValue(view, RustMotionBlurController.getTypeTitle(idx));
            updateRows(true);
        });
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        if (clawdPreviewView != null) {
            clawdPreviewView.setHostActive(false);
            clawdPreviewView = null;
        }
        cachedLauncherIconDrawable = null;
        cachedLauncherIcon = null;
    }

    @Override
    public void scrollToRow(String slug, Runnable unknown) {
        boolean needsExpand = false;
        if (slug != null && VISUAL_TWEAKS_SECTION_SLUGS.contains(slug) && !expandedVisualTweaks) {
            expandedVisualTweaks = true;
            needsExpand = true;
        }
        if (slug != null && slug.startsWith("clawd") && !expandedClawdSection) {
            expandedClawdSection = true;
            needsExpand = true;
        }
        if (slug != null && GLARE_EFFECTS_SECTION_SLUG.contains(slug) && !expandedGlareEffectsSectionRow) {
            expandedGlareEffectsSectionRow = true;
            needsExpand = true;
        }
        if (needsExpand) {
            updateRows(true);
        }
        super.scrollToRow(slug, unknown);
    }

    private String getVisualTweaksSummary() {
        int active = 0;
        if (CherrygramAppearanceConfig.INSTANCE.getCenterTitle()) active++;
        if (CherrygramAppearanceConfig.INSTANCE.getHideSearchFiled()) active++;
        if (getSnowflakesModeIndex() != 0) active++;
        if (CherrygramAppearanceConfig.INSTANCE.getMotionBlurType() != RustMotionBlurController.TYPE_OFF) active++;
        if (CherrygramAppearanceConfig.INSTANCE.getSwitchColorPreset() != 0) active++;
        if (CherrygramAppearanceConfig.INSTANCE.getDisableDividers()) active++;
        if (active == 0) return getString(R.string.RG_Summary_Off);
        return formatString("RG_Summary_CountRatio", R.string.RG_Summary_CountRatio, active, 6);
    }

    private String getSwitchColorTitle(int preset) {
        return switch (preset) {
            case 1 -> getString(R.string.RG_SwitchColor_Blue);
            case 2 -> getString(R.string.RG_SwitchColor_Green);
            case 3 -> getString(R.string.RG_SwitchColor_Orange);
            case 4 -> getString(R.string.RG_SwitchColor_Purple);
            case 5 -> getString(R.string.RG_SwitchColor_Red);
            case 6 -> getString(R.string.RG_SwitchColor_Pink);
            case 7 -> getString(R.string.RG_SwitchColor_Teal);
            case 8 -> getString(R.string.RG_SwitchColor_Mono);
            default -> getString(R.string.RG_SwitchColor_Accent);
        };
    }

    private void showSwitchColorDialog(View rowView) {
        if (getContext() == null) return;
        int cur = CherrygramAppearanceConfig.INSTANCE.getSwitchColorPreset();
        int accent = Theme.getColor(Theme.key_featuredStickers_addButton, getResourceProvider());
        boolean dark = Theme.isCurrentThemeDark();
        org.telegram.ui.ActionBar.AlertDialog.Builder builder = new org.telegram.ui.ActionBar.AlertDialog.Builder(getContext(), getResourceProvider());
        builder.setTitle(getString(R.string.RG_SwitchColor));
        android.widget.ScrollView scroll = new android.widget.ScrollView(getContext());
        android.widget.LinearLayout list = new android.widget.LinearLayout(getContext());
        list.setOrientation(android.widget.LinearLayout.VERTICAL);
        scroll.addView(list);
        builder.setView(scroll);
        for (int i = 0; i <= 8; i++) {
            final int preset = i;
            int prev = CherrygramAppearanceConfig.INSTANCE.getSwitchColorPreset();
            int swatch;
            if (preset == 0) {
                swatch = accent;
            } else {
                swatch = switch (preset) {
                    case 1 -> 0xFF2196F3;
                    case 2 -> 0xFF34C759;
                    case 3 -> 0xFFF48444;
                    case 4 -> 0xFFAF52DE;
                    case 5 -> 0xFFFF3B30;
                    case 6 -> 0xFFFF2D55;
                    case 7 -> 0xFF00C7BE;
                    default -> dark ? 0xFFFFFFFF : 0xFF1C1C1E;
                };
            }
            org.telegram.ui.Cells.RadioColorCell cell = new org.telegram.ui.Cells.RadioColorCell(getContext(), getResourceProvider());
            cell.setPadding(AndroidUtilities.dp(4), 0, AndroidUtilities.dp(4), 0);
            cell.setCheckColor(swatch, swatch);
            cell.setTextAndValue(getSwitchColorTitle(preset), cur == preset);
            cell.setOnClickListener(v -> {
                builder.getDismissRunnable().run();
                if (prev == preset) return;
                CherrygramAppearanceConfig.INSTANCE.setSwitchColorPreset(preset);
                Theme.applyCommonTheme();
                me.s0nd3r.rustgram.design.InterfaceStyle.changed();
                SettingsHelper.updateButtonValue(rowView, getSwitchColorTitle(preset));
                if (getParentLayout() != null) {
                    getParentLayout().rebuildAllFragmentViews(false, false);
                }
                updateRows(true);
            });
            list.addView(cell);
        }
        builder.setNegativeButton(getString(R.string.Cancel), null);
        showDialog(builder.create());
    }

    private int getSnowflakesModeIndex() {
        boolean bar = CherrygramAppearanceConfig.INSTANCE.getDrawSnowInActionBar();
        boolean chat = CherrygramChatsConfig.INSTANCE.getDrawSnowInChat();
        if (bar && chat) return 1;
        if (bar) return 2;
        if (chat) return 3;
        return 0;
    }

    private String getSnowflakesValueText() {
        return switch (getSnowflakesModeIndex()) {
            case 1 -> getString(R.string.RG_Snowflakes_Everywhere);
            case 2 -> getString(R.string.RG_Snowflakes_HeaderOnly);
            case 3 -> getString(R.string.RG_Snowflakes_ChatsOnly);
            default -> getString(R.string.RG_Snowflakes_Off);
        };
    }

    private String getParticleStyleValueText() {
        return switch (CherrygramAppearanceConfig.INSTANCE.getFallingParticleStyle()) {
            case CherrygramAppearanceConfig.PARTICLE_STYLE_SAKURA -> getString(R.string.RG_ParticleStyle_Sakura);
            case CherrygramAppearanceConfig.PARTICLE_STYLE_LEAVES -> getString(R.string.RG_ParticleStyle_Leaves);
            case CherrygramAppearanceConfig.PARTICLE_STYLE_RAIN -> getString(R.string.RG_ParticleStyle_Rain);
            case CherrygramAppearanceConfig.PARTICLE_STYLE_STARS -> getString(R.string.RG_ParticleStyle_Stars);
            case CherrygramAppearanceConfig.PARTICLE_STYLE_HEARTS -> getString(R.string.RG_ParticleStyle_Hearts);
            default -> getString(R.string.RG_ParticleStyle_Snow);
        };
    }

    private String getIconPackValueText() {
        String pack = me.s0nd3r.rustgram.plugins.IconPacks.getActiveName();
        if (pack != null) return pack;
        return switch (CherrygramAppearanceConfig.INSTANCE.getIconReplacement()) {
            case CherrygramAppearanceConfig.ICON_REPLACE_SOLAR -> getString(R.string.AP_IconReplacement_Solar);
            case CherrygramAppearanceConfig.ICON_REPLACE_MATERIAL_ROUNDED -> "Material Rounded";
            case CherrygramAppearanceConfig.ICON_REPLACE_MATERIAL_FILLED -> "Material Filled";
            default -> getString(R.string.Default);
        };
    }

    private String getGlareEffectsValueText()  {
        return switch (CherrygramAppearanceConfig.INSTANCE.getGlareEffectsType()) {
            case CherrygramAppearanceConfig.GLARE_EFFECTS_DISABLE -> getString(R.string.Disable);
            case CherrygramAppearanceConfig.GLARE_EFFECTS_STROKE -> getString(R.string.AP_StrokeOnViews_Stroke);
            default -> getString(R.string.Default);
        };
    }

    private String getClawdModeValueText() {
        return switch (CherrygramAppearanceConfig.INSTANCE.getClawdPetMode()) {
            case CherrygramAppearanceConfig.CLAWD_MODE_OFF -> getString(R.string.RG_ClawdPet_Mode_Off);
            case CherrygramAppearanceConfig.CLAWD_MODE_EVERYWHERE -> getString(R.string.RG_ClawdPet_Mode_Everywhere);
            default -> getString(R.string.RG_ClawdPet_Mode_ChatsOnly);
        };
    }

    private String getClawdSizeValueText() {
        return switch (CherrygramAppearanceConfig.INSTANCE.getClawdPetSize()) {
            case CherrygramAppearanceConfig.CLAWD_SIZE_COMPACT -> getString(R.string.RG_ClawdPet_Size_Compact);
            case CherrygramAppearanceConfig.CLAWD_SIZE_LARGE -> getString(R.string.RG_ClawdPet_Size_Large);
            default -> getString(R.string.RG_ClawdPet_Size_Medium);
        };
    }

    private String getClawdColorValueText() {
        return switch (CherrygramAppearanceConfig.INSTANCE.getClawdPetColor()) {
            case CherrygramAppearanceConfig.CLAWD_COLOR_RUST_ORANGE -> getString(R.string.RG_ClawdPet_Color_RustOrange);
            case CherrygramAppearanceConfig.CLAWD_COLOR_THEME_ACCENT -> getString(R.string.RG_ClawdPet_Color_ThemeAccent);
            default -> getString(R.string.RG_ClawdPet_Color_Classic);
        };
    }

    private String getClawdCompanionValueText() {
        return switch (CherrygramAppearanceConfig.INSTANCE.getClawdCompanionMode()) {
            case CherrygramAppearanceConfig.CLAWD_COMPANION_DM_ALWAYS -> getString(R.string.RG_ClawdPet_Companion_Always);
            case CherrygramAppearanceConfig.CLAWD_COMPANION_OFF -> getString(R.string.RG_ClawdPet_Companion_Off);
            default -> getString(R.string.RG_ClawdPet_Companion_Auto);
        };
    }

}
