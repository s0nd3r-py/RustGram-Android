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
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

public class RustOtherSettingsEntry extends BaseCGPreferencesEntry {

    private final int controlCenterRow = 1;
    private final int botStudioRow = 2;
    private final int diagnosticsRow = 3;
    private final int experimentalRow = 4;
    private final int proxyRow = 5;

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
        items.add(UItem.asHeader(getString(R.string.RG_Categories)));
        items.add(SettingsHelper.asTextDetail(controlCenterRow, R.drawable.msg_customize,
                getString(R.string.RG_ControlCenter_Title), getString(R.string.RG_ControlCenter_Desc))
                .slug("rg_control_center"));
        items.add(SettingsHelper.asTextDetail(botStudioRow, R.drawable.msg_bot,
                getString(R.string.RG_BotStudio_Title), getString(R.string.RG_Summary_BotStudioSub))
                .slug("rg_bot_studio"));
        items.add(SettingsHelper.asTextDetail(diagnosticsRow, R.drawable.bug_solar,
                getString(R.string.RG_Diagnostics_Title), getString(R.string.RG_Summary_DiagnosticsSub))
                .slug("rg_diagnostics"));
        items.add(SettingsHelper.asTextDetail(experimentalRow, R.drawable.msg_settings,
                getString(R.string.EP_Category_Experimental), getString(R.string.RG_Summary_ExperimentalSub))
                .slug(DeeplinkHelper.DeepLinksRepo.CG_Experimental));
        if (CherrygramFirebaseConfig.INSTANCE.getShowProxyInSettings() && CGChatMenuInjector.INSTANCE.showProxyButton()) {
            items.add(UItem.asButton(proxyRow, R.drawable.shield_network_solar, getString(R.string.Proxy)));
        }
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == controlCenterRow) {
            CherrygramPreferencesNavigator.INSTANCE.createControlCenter(this);
        } else if (item.id == botStudioRow) {
            CherrygramPreferencesNavigator.INSTANCE.createBotStudio(this);
        } else if (item.id == diagnosticsRow) {
            CherrygramPreferencesNavigator.INSTANCE.createDiagnostics(this);
        } else if (item.id == experimentalRow) {
            CherrygramPreferencesNavigator.INSTANCE.createExperimental(this);
        } else if (item.id == proxyRow) {
            Browser.openUrl(getContext(), CherrygramFirebaseConfig.INSTANCE.getProxyURL());
        }
    }
}
