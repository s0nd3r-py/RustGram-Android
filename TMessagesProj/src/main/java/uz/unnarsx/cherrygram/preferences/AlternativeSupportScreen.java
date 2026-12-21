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

import static org.telegram.messenger.LocaleController.getString;

import android.os.Build;
import android.view.View;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;

import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.misc.LogoOverlayView;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

public class AlternativeSupportScreen extends BaseCGPreferencesEntry {

    private final int brandedScreenshotsRow = 1;
    private final int supportStarsRow = 2;

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.AS_Header);
    }

    @Override
    protected String getKey() {
        return DeeplinkHelper.DeepLinksRepo.CG_Alternative_Support;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(getString(R.string.DP_SupportOptions)));
        items.add(UItem.asButton(supportStarsRow, R.drawable.filled_star_plus, getString(R.string.DP_SupportBtn)));
        items.add(UItem.asShadow(null));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            items.add(SettingsHelper.asSwitchCG(brandedScreenshotsRow, getString(R.string.DP_CameraCutoutHeader))
                    .setChecked(CherrygramCoreConfig.INSTANCE.getCgBrandedScreenshots())
                    .slug("logoUnderCamera")
            );
            items.add(UItem.asShadow(null));
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == supportStarsRow) {
            CherrygramPreferencesNavigator.INSTANCE.createDonate(this);
        } else if (item.id == brandedScreenshotsRow) {
            boolean enabled = !CherrygramCoreConfig.INSTANCE.getCgBrandedScreenshots();
            CherrygramCoreConfig.INSTANCE.setCgBrandedScreenshots(enabled);
            SettingsHelper.updateCheckState(view, enabled);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                LogoOverlayView.apply(getParentActivity(), enabled);
            }
        }
    }

}
