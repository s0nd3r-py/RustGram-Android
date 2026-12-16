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

package uz.unnarsx.cherrygram.preferences.tabs;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.util.ArrayList;

import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;
import uz.unnarsx.cherrygram.core.firebase.FirebaseAnalyticsHelper;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.core.ui.mainTabs.MainTabsManager;
import uz.unnarsx.cherrygram.preferences.BaseCGPreferencesEntry;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

public class MainTabsPreferencesEntry extends BaseCGPreferencesEntry {

    private final int enableTabsRow = 1;
    private final int tabsPreviewRow = 2;
    private final int openSettingsBySwipeRow = 3;
    private final int showTabTitleRow = 4;
    private final int forceOpenChats = 5;
    private final int iosPresetRow = 6;
    private final int resetTabsRow = 7;
    private static final int TAB_ROW_BASE_ID = 100;

    private MainTabsPreviewCell tabsView;
    private ArrayList<MainTabsManager.Tab> tabs;
    private boolean tabsChanged;
    private int tabsOrderId;

    @Override
    protected CharSequence getTitle() {
        FirebaseAnalyticsHelper.INSTANCE.trackEventWithEmptyBundle("tabs_preferences_screen");
        return getString(R.string.CP_MainTabs_Header);
    }

    @Override
    protected String getKey() {
        return DeeplinkHelper.DeepLinksRepo.CG_Tabs;
    }

    @Override
    public boolean onFragmentCreate() {
        tabs = new ArrayList<>(MainTabsManager.INSTANCE.getAllTabs());
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        if (tabsChanged) {
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.cgTabsUpdated);
        }
    }

    @Override
    public View createView(Context context) {
        View view = super.createView(context);
        if (listView != null) {
            listView.listenReorder(this::whenTabsReordered);
            listView.allowReorder(true);
        }
        return view;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(getString(R.string.CP_MainTabs_Layout)));
        if (CherrygramAppearanceConfig.INSTANCE.getShowMainTabs()) {
            UItem enableTabs = SettingsHelper.asSwitchCG(
                    enableTabsRow,
                    getString(R.string.CP_MainTabs_ShowTabs),
                    getString(R.string.CP_MainTabs_DoubleTap_Desc)
            ).setChecked(CherrygramAppearanceConfig.INSTANCE.getShowMainTabs()).slug("enableTabs");
            enableTabs.hideDivider = true;
            items.add(enableTabs);
        } else {
            items.add(SettingsHelper.asSwitchCG(enableTabsRow, getString(R.string.CP_MainTabs_ShowTabs))
                    .setChecked(CherrygramAppearanceConfig.INSTANCE.getShowMainTabs())
                    .slug("enableTabs")
            );
            items.add(SettingsHelper.asSwitchCG(openSettingsBySwipeRow, getString(R.string.CP_MainTabs_OpenSettings), getString(R.string.CP_MainTabs_OpenSettings_Desc))
                    .setChecked(CherrygramAppearanceConfig.INSTANCE.getOpenSettingsBySwipe())
                    .slug("openSettings")
            );
        }

        PreviewCell previewContainer = new PreviewCell(getContext());

        tabsView = new MainTabsPreviewCell(getContext());
        tabsView.setEditMode(true);
        tabsView.setOnTabsChangedListener(() -> {
            onTabsChanged();
            updateRows(true);
        });
        tabsView.setTabs(tabs, getContext(), getResourceProvider(), currentAccount, true, true);

        // createFrame converts dp to pixels itself. Keep the existing inset in the other styles.
        int previewInset = me.s0nd3r.rustgram.design.InterfaceStyle.isMaterial() ? 8 : dp(6);
        previewContainer.addView(tabsView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 58, Gravity.CENTER, previewInset, 0, previewInset, 0));

        if (CherrygramAppearanceConfig.INSTANCE.getShowMainTabs()) {
            items.add(UItem.asShadow(null));
            items.add(UItem.asHeader(getString(R.string.AP_Header_Appearance)));
            UItem space = SettingsHelper.asSpaceCG(dp(8));
            space.id = -1;
            space.transparent = true;
            items.add(space);
            items.add(SettingsHelper.asCustomWithBackground(tabsPreviewRow, previewContainer, 68));
            items.add(SettingsHelper.asSwitchCG(showTabTitleRow, getString(R.string.CP_MainTabs_ShowTabsTitle))
                    .setChecked(CherrygramAppearanceConfig.INSTANCE.getShowMainTabsTitle())
                    .slug("showTitles")
            );
            items.add(UItem.asShadow(getString(R.string.CP_MainTabs_Layout_Desc)));

            items.add(UItem.asHeader(getString(R.string.RG_TabsOrganizer_Order)));
            tabsOrderId = adapter.reorderSectionStart();
            for (int i = 0; i < tabs.size(); i++) {
                MainTabsManager.Tab tab = tabs.get(i);
                boolean isChats = tab.getType() == MainTabsManager.TabType.CHATS;
                UItem tabItem = SettingsHelper.asSwitchCG(
                                TAB_ROW_BASE_ID + tab.getType().ordinal(),
                                getTabTitle(tab.getType())
                        )
                        .setChecked(tab.enabled)
                        .setEnabled(!isChats)
                        .setReordering(true);
                tabItem.object = tab;
                items.add(tabItem);
            }
            adapter.reorderSectionEnd();
            items.add(UItem.asShadow(getString(R.string.RG_TabsOrganizer_Hint)));

            items.add(UItem.asHeader(getString(R.string.ActionsChartTitle)));
            items.add(SettingsHelper.asSwitchCG(forceOpenChats, getString(R.string.CP_MainTabs_ForceOpenChats), getString(R.string.CP_MainTabs_ForceOpenChats_Desc))
                    .setChecked(CherrygramAppearanceConfig.INSTANCE.getMainTabsForceOpenChats())
                    .slug("search")
            );
            items.add(UItem.asButton(iosPresetRow, R.drawable.tabs_reorder, "iOS Preset (Calls · Contacts · Chats · Settings)"));
            items.add(UItem.asButton(resetTabsRow, R.drawable.msg_reset, getString(R.string.ThemeResetToDefaults)));
        }
    }

    private void whenTabsReordered(int id, ArrayList<UItem> reorderedItems) {
        if (id != tabsOrderId || reorderedItems == null || reorderedItems.isEmpty()) {
            return;
        }
        ArrayList<MainTabsManager.Tab> newOrder = new ArrayList<>();
        for (int i = 0; i < reorderedItems.size(); i++) {
            Object obj = reorderedItems.get(i).object;
            if (obj instanceof MainTabsManager.Tab) {
                newOrder.add((MainTabsManager.Tab) obj);
            }
        }
        if (newOrder.size() == tabs.size()) {
            tabs.clear();
            tabs.addAll(newOrder);
            onTabsChanged();
        }
    }

    private static class PreviewCell extends FrameLayout {
        private final Paint backgroundPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        public PreviewCell(Context context) {
            super(context);
            setWillNotDraw(false);

            int color = Theme.getColor(Theme.key_switchTrack);
            backgroundPaint.setColor(ColorUtils.setAlphaComponent(color, 20));

            outlinePaint.setStyle(Paint.Style.STROKE);
            outlinePaint.setStrokeWidth(Math.max(2, dp(1f)));
            outlinePaint.setColor(ColorUtils.setAlphaComponent(color, 0x3F));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getMeasuredWidth();
            float h = getMeasuredHeight();

            float radius = dp(50);

            float stroke = outlinePaint.getStrokeWidth() / 2;
            rect.set(stroke + dp(8), stroke, w - stroke - dp(8), h - stroke);

            canvas.drawRoundRect(rect, radius, radius, backgroundPaint);
            canvas.drawRoundRect(rect, radius, radius, outlinePaint);
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == enableTabsRow) {
            CherrygramAppearanceConfig.INSTANCE.setShowMainTabs(!CherrygramAppearanceConfig.INSTANCE.getShowMainTabs());
            SettingsHelper.updateCheckState(view, CherrygramAppearanceConfig.INSTANCE.getShowMainTabs());

            if (!CherrygramAppearanceConfig.INSTANCE.getShowMainTabs()) {
                resetMainTabsOrder();
            } else {
                onTabsChanged();
            }
            updateRows(true);
        } else if (item.id == tabsPreviewRow) {
            /*if (MainTabsManager.getEnabledTabs().size() > 5) {
                CherrygramAppearanceConfig.INSTANCE.setShowMainTabsTitle(false);
                updateRows(true);
            }*/
        } else if (item.id == openSettingsBySwipeRow) {
            CherrygramAppearanceConfig.INSTANCE.setOpenSettingsBySwipe(!CherrygramAppearanceConfig.INSTANCE.getOpenSettingsBySwipe());
            SettingsHelper.updateCheckState(view, CherrygramAppearanceConfig.INSTANCE.getOpenSettingsBySwipe());

            resetMainTabsOrder();
        } else if (item.id == showTabTitleRow) {
            CherrygramAppearanceConfig.INSTANCE.setShowMainTabsTitle(!CherrygramAppearanceConfig.INSTANCE.getShowMainTabsTitle());
            SettingsHelper.updateCheckState(view, CherrygramAppearanceConfig.INSTANCE.getShowMainTabsTitle());

            tabsView.setTabs(tabs, getContext(), getResourceProvider(), currentAccount, true, true);

            onTabsChanged();
        } else if (item.id == forceOpenChats) {
            CherrygramAppearanceConfig.INSTANCE.setMainTabsForceOpenChats(!CherrygramAppearanceConfig.INSTANCE.getMainTabsForceOpenChats());
            SettingsHelper.updateCheckState(view, CherrygramAppearanceConfig.INSTANCE.getMainTabsForceOpenChats());
        } else if (item.id == iosPresetRow) {
            CherrygramAppearanceConfig.INSTANCE.setMainTabsOrder("CALLS,CONTACTS,CHATS,SETTINGS,!PROFILE,!SEARCH");
            CherrygramAppearanceConfig.INSTANCE.setShowSearchInTabs(false);
            CherrygramAppearanceConfig.INSTANCE.setShowMainTabsTitle(true);
            tabs.clear();
            tabs.addAll(MainTabsManager.INSTANCE.getAllTabs());
            onTabsChanged();
            updateRows(true);
        } else if (item.id == resetTabsRow) {
            resetMainTabsOrder();
            updateRows(true);
        } else if (item.object instanceof MainTabsManager.Tab) {
            MainTabsManager.Tab tab = (MainTabsManager.Tab) item.object;
            if (tab.getType() != MainTabsManager.TabType.CHATS) {
                tab.enabled = !tab.enabled;
                SettingsHelper.updateCheckState(view, tab.enabled);
                onTabsChanged();
            }
        }
    }

    private String getTabTitle(MainTabsManager.TabType type) {
        switch (type) {
            case CHATS: return getString(R.string.MainTabsChats);
            case CONTACTS: return getString(R.string.MainTabsContacts);
            case CALLS: return getString(R.string.Calls);
            case SETTINGS: return getString(R.string.Settings);
            case PROFILE: return getString(R.string.MainTabsProfile);
            case SEARCH: return getString(R.string.Search);
            default: return type.name();
        }
    }

    private void resetMainTabsOrder() {
        CherrygramAppearanceConfig.INSTANCE.setMainTabsOrder("SETTINGS,CHATS,!PROFILE,!CONTACTS,!CALLS,SEARCH");
        CherrygramAppearanceConfig.INSTANCE.setShowSearchInTabs(true);
        tabs.clear();
        tabs.addAll(MainTabsManager.INSTANCE.getAllTabs());
        onTabsChanged();
    }

    private void onTabsChanged() {
        MainTabsManager.INSTANCE.saveTabs(tabs);
        tabsChanged = true;
        if (tabsView != null && getContext() != null) {
            tabsView.setTabs(tabs, getContext(), getResourceProvider(), currentAccount, true, true);
        }
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.cgTabsUpdated);
        if (getParentLayout() != null) {
            getParentLayout().rebuildAllFragmentViews(false, false);
        }
    }

}
