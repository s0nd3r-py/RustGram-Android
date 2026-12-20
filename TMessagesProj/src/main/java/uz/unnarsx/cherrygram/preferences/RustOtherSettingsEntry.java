package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.LocaleController.getString;

import android.view.View;

import org.telegram.messenger.R;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;

import uz.unnarsx.cherrygram.chats.CGChatMenuInjector;
import uz.unnarsx.cherrygram.core.configs.CherrygramFirebaseConfig;
import uz.unnarsx.cherrygram.core.configs.backup.BackupHelper;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;

public class RustOtherSettingsEntry extends BaseCGPreferencesEntry {

    private final int botStudioRow = 1;
    private final int diagnosticsRow = 2;
    private final int experimentalRow = 3;
    private final int supportRow = 4;
    private final int aboutRow = 5;
    private final int proxyRow = 6;
    private final int exportSettingsRow = 7;
    private final int importSettingsRow = 8;
    private final int resetSettingsRow = 9;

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
        items.add(UItem.asButton(botStudioRow, R.drawable.msg_bot, getString(R.string.RG_BotStudio_Title))
                .slug("rg_bot_studio"));
        items.add(UItem.asButton(diagnosticsRow, R.drawable.bug_solar, getString(R.string.RG_Diagnostics_Title))
                .slug("rg_diagnostics"));
        items.add(UItem.asButton(experimentalRow, R.drawable.msg_settings, getString(R.string.EP_Category_Experimental))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Experimental));
        if (CherrygramFirebaseConfig.INSTANCE.getShowProxyInSettings() && CGChatMenuInjector.INSTANCE.showProxyButton()) {
            items.add(UItem.asButton(proxyRow, R.drawable.settings_language, getString(R.string.Proxy)));
        }
        items.add(UItem.asShadow(null));

        items.add(UItem.asButton(exportSettingsRow, R.drawable.msg_shareout_solar, getString(R.string.CG_ExportSettings)));
        items.add(UItem.asButton(importSettingsRow, R.drawable.msg_photo_settings_solar, getString(R.string.CG_ImportSettings)));
        items.add(UItem.asButton(resetSettingsRow, R.drawable.msg_reset_solar, getString(R.string.CG_ResetSettings)).red());
        items.add(UItem.asShadow(null));

        items.add(UItem.asButton(supportRow, R.drawable.msg_premium_liststar, getString(R.string.DP_Support)));
        items.add(UItem.asButton(aboutRow, R.drawable.msg_info, getString(R.string.CGP_Header_About))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_About));
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == botStudioRow) {
            CherrygramPreferencesNavigator.INSTANCE.createBotStudio(this);
        } else if (item.id == diagnosticsRow) {
            CherrygramPreferencesNavigator.INSTANCE.createDiagnostics(this);
        } else if (item.id == experimentalRow) {
            CherrygramPreferencesNavigator.INSTANCE.createExperimental(this);
        } else if (item.id == exportSettingsRow) {
            BackupHelper.INSTANCE.backupSettings(this);
        } else if (item.id == importSettingsRow) {
            BackupHelper.INSTANCE.importSettings(this);
        } else if (item.id == resetSettingsRow) {
            BackupHelper.INSTANCE.resetSettings(this);
        } else if (item.id == supportRow) {
            CherrygramPreferencesNavigator.INSTANCE.createAlternativeSupport(this);
        } else if (item.id == aboutRow) {
            CherrygramPreferencesNavigator.INSTANCE.createAbout(this);
        } else if (item.id == proxyRow) {
            Browser.openUrl(getContext(), CherrygramFirebaseConfig.INSTANCE.getProxyURL());
        }
    }
}
