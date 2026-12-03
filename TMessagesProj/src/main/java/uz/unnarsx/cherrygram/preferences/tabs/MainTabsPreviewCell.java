package uz.unnarsx.cherrygram.preferences.tabs;

import android.content.Context;
import android.view.Gravity;
import android.widget.LinearLayout;

import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.glass.GlassTabView;

import java.util.List;

import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;
import uz.unnarsx.cherrygram.core.ui.mainTabs.MainTabsManager;

public class MainTabsPreviewCell extends LinearLayout {

    private boolean editMode;
    private Runnable onTabsChangedListener;

    public MainTabsPreviewCell(Context context) {
        super(context);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
    }

    public void setEditMode(boolean editMode) {
        this.editMode = editMode;
    }

    public void setOnTabsChangedListener(Runnable listener) {
        this.onTabsChangedListener = listener;
    }

    public void setTabs(
            List<MainTabsManager.Tab> tabs,
            Context context,
            Theme.ResourcesProvider resourcesProvider,
            int currentAccount,
            boolean fromSettings,
            boolean showSearch
    ) {
        removeAllViews();
        if (tabs == null) {
            return;
        }
        final boolean showTitle = CherrygramAppearanceConfig.INSTANCE.getShowMainTabsTitle();
        for (final MainTabsManager.Tab tab : tabs) {
            if (tab.getType() == MainTabsManager.TabType.SEARCH && !showSearch) {
                continue;
            }
            GlassTabView tabView = MainTabsManager.INSTANCE.createTabView(
                    context,
                    resourcesProvider,
                    currentAccount,
                    tab.getType(),
                    fromSettings,
                    showSearch
            );
            tabView.setSelected(tab.enabled, false);
            tabView.setAlpha(tab.enabled ? 1.0f : 0.45f);
            tabView.setOnClickListener(v -> {
                if (!editMode) {
                    return;
                }
                if (tab.getType() == MainTabsManager.TabType.CHATS) {
                    return;
                }
                tab.enabled = !tab.enabled;
                tabView.setSelected(tab.enabled, true);
                tabView.setAlpha(tab.enabled ? 1.0f : 0.45f);
                if (onTabsChangedListener != null) {
                    onTabsChangedListener.run();
                }
            });
            LayoutParams lp = LayoutHelper.createLinear(0, LayoutHelper.MATCH_PARENT, 1.0f);
            lp.gravity = Gravity.CENTER_VERTICAL;
            if (!showTitle) {
                tabView.setPadding(0, 0, 0, 0);
            }
            addView(tabView, lp);
        }
    }
}
