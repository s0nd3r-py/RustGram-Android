package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.LocaleController.getString;

import android.view.View;

import org.telegram.messenger.R;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.Components.IconBackgroundColors;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.SettingsActivity;

import java.util.ArrayList;

import uz.unnarsx.cherrygram.chats.CGChatMenuInjector;
import uz.unnarsx.cherrygram.core.configs.CherrygramFirebaseConfig;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;

public class RustOtherSettingsEntry extends BaseCGPreferencesEntry {

    private final int bannerActivityRow = 1;
    private final int chatEffectsRow = 2;
    private final int cameraRow = 3;
    private final int controlCenterRow = 4;
    private final int privacyRow = 5;
    private final int experimentalRow = 6;
    private final int rustEngineRow = 7;
    private final int botStudioRow = 8;
    private final int diagnosticsRow = 9;
    private final int aboutRow = 10;
    private final int proxyRow = 11;
    private final int supportRow = 12;

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.LocalOther);
    }

    @Override
    protected String getKey() {
        return "rg_other_settings";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(getString(R.string.RG_SettingsGroup_UI)));
        items.add(category(bannerActivityRow, R.drawable.msg_openprofile, getString(R.string.RG_BannerAndActivity), IconBackgroundColors.CYAN)
                .slug("rg_banner_and_activity"));
        items.add(category(chatEffectsRow, R.drawable.msg_premium_liststar, getString(R.string.RG_ChatEffects), IconBackgroundColors.PURPLE));
        items.add(category(cameraRow, R.drawable.settings_camera_filled_solar, getString(R.string.CP_Category_Camera), IconBackgroundColors.RED)
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Camera));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_SettingsGroup_Behavior)));
        items.add(category(controlCenterRow, R.drawable.settings_customize_filled_solar, getString(R.string.RG_ControlCenter_Title), IconBackgroundColors.BLUE)
                .slug("rg_control_center"));
        items.add(category(privacyRow, R.drawable.settings_privacy_solar_filled, getString(R.string.SettingsPrivacySecurity), IconBackgroundColors.GRAY)
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Privacy));
        items.add(category(experimentalRow, R.drawable.settings_tube_filled_solar, getString(R.string.EP_Category_Experimental), IconBackgroundColors.ORANGE)
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Experimental));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_SettingsGroup_Engine)));
        items.add(category(rustEngineRow, R.drawable.settings_filled_solar, getString(R.string.RG_Engine_Title), IconBackgroundColors.ORANGE_DEEP));
        items.add(category(botStudioRow, R.drawable.msg_bot, getString(R.string.RG_BotStudio_Title), IconBackgroundColors.CYAN)
                .slug("rg_bot_studio"));
        items.add(category(diagnosticsRow, R.drawable.bug_solar, getString(R.string.RG_Diagnostics_Title), IconBackgroundColors.GRAY)
                .slug("rg_diagnostics"));
        items.add(UItem.asShadow(null));

        items.add(category(supportRow, R.drawable.msg_premium_liststar, getString(R.string.DP_Support), IconBackgroundColors.ORANGE));
        items.add(category(aboutRow, R.drawable.settings_info_filled_solar, getString(R.string.CGP_Header_About), IconBackgroundColors.BLUE_DEEP)
                .slug(DeeplinkHelper.DeepLinksRepo.CG_About));
        if (CherrygramFirebaseConfig.INSTANCE.getShowProxyInSettings() && CGChatMenuInjector.INSTANCE.showProxyButton()) {
            items.add(category(proxyRow, R.drawable.settings_language, getString(R.string.Proxy), IconBackgroundColors.GREEN));
        }
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == bannerActivityRow) {
            CherrygramPreferencesNavigator.INSTANCE.createBannerAndActivity(this);
        } else if (item.id == chatEffectsRow) {
            presentFragment(new RustChatEffectsEntry());
        } else if (item.id == cameraRow) {
            CherrygramPreferencesNavigator.INSTANCE.createCamera(this);
        } else if (item.id == controlCenterRow) {
            CherrygramPreferencesNavigator.INSTANCE.createControlCenter(this);
        } else if (item.id == privacyRow) {
            CherrygramPreferencesNavigator.INSTANCE.createPrivacy(this);
        } else if (item.id == experimentalRow) {
            CherrygramPreferencesNavigator.INSTANCE.createExperimental(this);
        } else if (item.id == rustEngineRow) {
            CherrygramPreferencesNavigator.INSTANCE.createRustEngine(this);
        } else if (item.id == botStudioRow) {
            CherrygramPreferencesNavigator.INSTANCE.createBotStudio(this);
        } else if (item.id == diagnosticsRow) {
            CherrygramPreferencesNavigator.INSTANCE.createDiagnostics(this);
        } else if (item.id == aboutRow) {
            CherrygramPreferencesNavigator.INSTANCE.createAbout(this);
        } else if (item.id == supportRow) {
            CherrygramPreferencesNavigator.INSTANCE.createAlternativeSupport(this);
        } else if (item.id == proxyRow) {
            Browser.openUrl(getContext(), CherrygramFirebaseConfig.INSTANCE.getProxyURL());
        }
    }

    private static UItem category(int id, int icon, CharSequence title, IconBackgroundColors color) {
        return SettingsActivity.SettingCell.Factory.of(id, color.top, color.bottom, icon, title);
    }
}
