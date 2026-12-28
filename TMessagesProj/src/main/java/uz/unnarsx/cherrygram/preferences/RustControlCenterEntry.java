package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.LocaleController.getString;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.CheckBoxCell;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import me.s0nd3r.rustgram.features.RustAutomationManager;
import me.s0nd3r.rustgram.features.RustChatOverrideDialog;
import me.s0nd3r.rustgram.features.RustControlCenterConfig;
import me.s0nd3r.rustgram.features.RustFeatureCatalog;
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

public class RustControlCenterEntry extends BaseCGPreferencesEntry {

    private static final int ROW_VANILLA = 1;
    private static final int ROW_PRESET = 2;
    private static final String[] PRESET_IDS = {
            RustControlCenterConfig.PRESET_STOCK, RustControlCenterConfig.PRESET_GHOST,
            RustControlCenterConfig.PRESET_MAX, RustControlCenterConfig.PRESET_ECO,
            RustControlCenterConfig.PRESET_CUSTOM
    };
    private static final int[] PRESET_LABELS = {
            R.string.RG_Preset_Stock, R.string.RG_Preset_Ghost, R.string.RG_Preset_Max,
            R.string.RG_Preset_Eco, R.string.RG_Preset_CustomLoad
    };
    private static final int ROW_PRESET_CUSTOM_SAVE = 7;

    private static final int ROW_FOCUS_TIMER = 10;
    private static final int ROW_AUTO_BATTERY = 11;
    private static final int ROW_AUTO_CELLULAR = 12;
    private static final int ROW_AUTO_QUIET = 13;
    private static final int ROW_AUTO_BATTERY_LEVEL = 14;
    private static final int ROW_AUTO_QUIET_HOURS = 15;

    private static final int ROW_CHAT_OVERRIDES = 20;
    private static final int ROW_TEXT_MACROS = 21;
    private static final int ROW_QUICK_SNIPPETS = 22;
    private static final int ROW_ENABLE_MACROS = 23;

    private static final int ROW_DIAGNOSTICS = 30;
    private static final int ROW_CHANGELOG = 31;
    private static final int ROW_EXPORT_JSON = 32;
    private static final int ROW_IMPORT_JSON = 33;
    private static final int ROW_RESET_SELECTIVE = 34;

    private static final int ROW_CAT_BASE = 100;
    private static final int ROW_FEATURE_BASE = 1000;

    private String searchQuery = "";
    private RustFeatureCatalog.Category expandedCategory = null;
    private static final RustFeatureCatalog.Category[] CATEGORIES = RustFeatureCatalog.Category.values();
    private List<RustFeatureCatalog.FeatureEntry> catalog;
    private Locale catalogLocale;
    private String[] searchIndex;

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.RG_ControlCenter_Title);
    }

    @Override
    protected String getKey() {
        return "rg_control_center";
    }

    @Override
    public View createView(Context context) {
        final ActionBar.ActionBarMenuOnItemClick clickListener = new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        };
        final ActionBarMenuItem.ActionBarMenuItemSearchListener searchListener =
                new ActionBarMenuItem.ActionBarMenuItemSearchListener() {
                    @Override
                    public void onSearchCollapse() {
                        if (!searchQuery.isEmpty()) {
                            searchQuery = "";
                            updateRows(true);
                        }
                    }

                    @Override
                    public void onTextChanged(EditText editText) {
                        String next = normalize(editText.getText().toString().trim());
                        if (!searchQuery.equals(next)) {
                            searchQuery = next;
                            updateRows(false);
                        }
                    }
                };
        if (simpleActionBar != null) {
            simpleActionBar.setActionBarMenuOnItemClick(clickListener);
            final org.telegram.ui.ActionBar.SimpleActionBarMenu menu = simpleActionBar.createMenu();
            searchItem = menu.addItem(0, R.drawable.outline_header_search, getResourceProvider())
                    .setIsSearchField(true)
                    .setActionBarMenuItemSearchListener(searchListener);
            searchItem.setSearchFieldHint(getString(R.string.RG_ControlCenter_SearchHint));
        } else if (actionBar != null) {
            actionBar.setActionBarMenuOnItemClick(clickListener);
            final ActionBarMenu menu = actionBar.createMenu();
            searchItem = menu.addItem(0, R.drawable.outline_header_search)
                    .setIsSearchField(true)
                    .setActionBarMenuItemSearchListener(searchListener);
            searchItem.setSearchFieldHint(getString(R.string.RG_ControlCenter_SearchHint));
        }

        return super.createView(context);
    }

    private boolean refreshLinkedSettings;

    @Override
    public void onResume() {
        super.onResume();
        if (refreshLinkedSettings) {
            refreshLinkedSettings = false;
            updateRows(false);
        }
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        if (!searchQuery.isEmpty()) {
            ensureCatalog();
            if (searchIndex == null) {
                searchIndex = new String[catalog.size()];
                for (int i = 0; i < catalog.size(); i++) {
                    searchIndex[i] = searchableText(catalog.get(i));
                }
            }
            int start = items.size();
            for (int i = 0; i < searchIndex.length; i++) {
                if (searchIndex[i].contains(searchQuery)) {
                    items.add(buildFeatureUItem(ROW_FEATURE_BASE + i, catalog.get(i)));
                }
            }
            items.add(UItem.asShadow(items.size() == start ? getString(R.string.NoResult) : null));
            return;
        }

        int selected = selectedPreset();
        items.add(UItem.asButton(ROW_PRESET, R.drawable.msg_photo_settings_solar,
                getString(R.string.RG_Presets_Header), selected < 0 ? "" : getString(PRESET_LABELS[selected]))
                .slug("presets"));
        items.add(UItem.asButton(ROW_PRESET_CUSTOM_SAVE, R.drawable.msg_saved, getString(R.string.RG_Preset_CustomSave))
                .slug("savePreset"));
        items.add(SettingsHelper.asSwitchCG(
                        ROW_VANILLA,
                        getString(R.string.RG_Vanilla_Title)
                )
                .setChecked(RustControlCenterConfig.getVanillaModeEnabled())
                .slug("vanillaMode"));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Automation_Header)));
        items.add(UItem.asButton(ROW_FOCUS_TIMER, R.drawable.msg_autodelete, getString(R.string.RG_Focus_Title), getFocusValueText())
                .slug("focusTimer"));
        items.add(SettingsHelper.asSwitchCG(
                        ROW_AUTO_BATTERY,
                        LocaleController.formatString(R.string.RG_Auto_Battery,
                                RustControlCenterConfig.getBatteryEcoThreshold())
                )
                .setChecked(RustControlCenterConfig.getAutoEcoOnLowBattery())
                .slug("autoBattery"));
        if (RustControlCenterConfig.getAutoEcoOnLowBattery()) {
            items.add(UItem.asButton(ROW_AUTO_BATTERY_LEVEL, R.drawable.msg_speed,
                    getString(R.string.RG_Auto_Battery_Threshold),
                    RustControlCenterConfig.getBatteryEcoThreshold() + "%")
                    .slug("autoBatteryThreshold"));
        }
        items.add(SettingsHelper.asSwitchCG(
                        ROW_AUTO_CELLULAR,
                        getString(R.string.RG_Auto_Cellular)
                )
                .setChecked(RustControlCenterConfig.getPausePresenceOnCellular())
                .slug("autoCellular"));
        items.add(SettingsHelper.asSwitchCG(
                        ROW_AUTO_QUIET,
                        LocaleController.formatString(R.string.RG_Auto_Quiet,
                                RustControlCenterConfig.getQuietStartHour(), RustControlCenterConfig.getQuietEndHour())
                )
                .setChecked(RustControlCenterConfig.getQuietScheduleEnabled())
                .slug("autoQuiet"));
        if (RustControlCenterConfig.getQuietScheduleEnabled()) {
            items.add(UItem.asButton(ROW_AUTO_QUIET_HOURS, R.drawable.msg_notifications,
                    getString(R.string.RG_Auto_Quiet_Hours),
                    String.format(Locale.US, "%02d:00–%02d:00",
                            RustControlCenterConfig.getQuietStartHour(), RustControlCenterConfig.getQuietEndHour()))
                    .slug("autoQuietHours"));
        }
        items.add(UItem.asShadow(null));

        // Per-chat & Compose tools
        items.add(UItem.asHeader(getString(R.string.RG_PerChatAndText_Header)));
        int overrideCount = RustControlCenterConfig.overrideCount();
        items.add(UItem.asButton(ROW_CHAT_OVERRIDES, R.drawable.msg_chats_remove, getString(R.string.RG_PerChat_ListTitle), countLabel(overrideCount))
                .slug("chatOverrides"));
        items.add(SettingsHelper.asSwitchCG(
                ROW_ENABLE_MACROS,
                getString(R.string.RG_Macros_Enabled)
        ).setChecked(RustControlCenterConfig.getEnableTextMacros()).slug("enableMacros"));
        items.add(UItem.asButton(ROW_TEXT_MACROS, R.drawable.msg_edit, getString(R.string.RG_Macros_Title),
                countLabel(RustControlCenterConfig.macroCount())).slug("textMacros"));
        items.add(UItem.asButton(ROW_QUICK_SNIPPETS, R.drawable.msg_forward, getString(R.string.RG_Snippets_Title))
                .slug("quickSnippets"));
        items.add(UItem.asShadow(null));

        // Tools & Diagnostics
        items.add(UItem.asHeader(getString(R.string.RG_Tools_Header)));
        items.add(UItem.asButton(ROW_DIAGNOSTICS, R.drawable.bug_solar, getString(R.string.RG_Diagnostics_Title))
                .slug("diagnostics"));
        items.add(UItem.asButton(ROW_CHANGELOG, R.drawable.msg_log, getString(R.string.RG_Changelog_Title))
                .slug("changelog"));
        items.add(UItem.asButton(ROW_EXPORT_JSON, R.drawable.msg_shareout_solar, getString(R.string.RG_Config_ExportClipboard))
                .slug("exportJson"));
        items.add(UItem.asButton(ROW_IMPORT_JSON, R.drawable.msg_photo_settings_solar, getString(R.string.RG_Config_ImportClipboard))
                .slug("importJson"));
        items.add(UItem.asButton(ROW_RESET_SELECTIVE, R.drawable.msg_reset_solar, getString(R.string.RG_Config_SelectiveReset)).red()
                .slug("selectiveReset"));
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Catalog_Header)));
        for (int cIdx = 0; cIdx < CATEGORIES.length; cIdx++) {
            RustFeatureCatalog.Category cat = CATEGORIES[cIdx];
            boolean isExpanded = expandedCategory == cat;
            items.add(UItem.asButton(ROW_CAT_BASE + cIdx,
                    isExpanded ? R.drawable.arrow_more : R.drawable.msg_folders, cat.getLocalizedTitle()));
            if (isExpanded) {
                ensureCatalog();
                for (int i = 0; i < catalog.size(); i++) {
                    RustFeatureCatalog.FeatureEntry entry = catalog.get(i);
                    if (entry.getCategory() == cat) {
                        items.add(buildFeatureUItem(ROW_FEATURE_BASE + i, entry));
                    }
                }
            }
        }
        items.add(UItem.asShadow(null));
    }

    private void ensureCatalog() {
        Locale current = LocaleController.getInstance().getCurrentLocale();
        if (catalog == null || !current.equals(catalogLocale)) {
            catalogLocale = current;
            catalog = RustFeatureCatalog.getAllFeatures();
            searchIndex = null;
        }
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT).replace('ё', 'е');
    }

    private static String searchableText(RustFeatureCatalog.FeatureEntry entry) {
        return normalize(entry.getTitle() + " " + entry.getSubtitle() + " " + entry.getKeywords() + " "
                + entry.getCategory().getLocalizedTitle() + " " + entry.getId().replace('_', ' '));
    }

    private static int selectedPreset() {
        String active = RustControlCenterConfig.getActivePresetId();
        if (RustControlCenterConfig.PRESET_CUSTOM.equals(active)
                && TextUtils.isEmpty(RustControlCenterConfig.getCustomPresetSnapshotJson())) return -1;
        for (int i = 0; i < PRESET_IDS.length; i++) {
            if (PRESET_IDS[i].equals(active)) return i;
        }
        return -1;
    }

    private static String countLabel(int count) {
        return count > 0 ? String.valueOf(count) : "";
    }

    private UItem buildFeatureUItem(int rowId, RustFeatureCatalog.FeatureEntry entry) {
        if (entry.isToggle() && entry.getGetChecked() != null) {
            UItem item = TextUtils.isEmpty(entry.getSubtitle())
                    ? SettingsHelper.asSwitchCG(rowId, entry.getTitle())
                    : SettingsHelper.asSwitchCG(rowId, entry.getTitle(), entry.getSubtitle());
            item.setChecked(Boolean.TRUE.equals(entry.getGetChecked().invoke()));
            return item;
        }
        String val = entry.getGetValueText() != null ? entry.getGetValueText().invoke() : "";
        return UItem.asButton(rowId, 0, entry.getTitle(), val);
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        int id = item.id;
        if (id == ROW_VANILLA) {
            boolean next = !RustControlCenterConfig.getVanillaModeEnabled();
            RustControlCenterConfig.setVanillaModeEnabled(next);
            RustControlCenterConfig.recordChange("vanilla_mode", getString(R.string.RG_Vanilla_Title), String.valueOf(!next), String.valueOf(next));
            RustControlCenterConfig.notifyUiChanged(true);
            item.checked = next;
            SettingsHelper.updateCheckState(view, next);
            return;
        }
        if (id == ROW_PRESET) {
            ArrayList<String> labels = new ArrayList<>(PRESET_LABELS.length);
            for (int res : PRESET_LABELS) labels.add(getString(res));
            if (TextUtils.isEmpty(RustControlCenterConfig.getCustomPresetSnapshotJson())) {
                labels.remove(labels.size() - 1);
            }
            PopupHelper.show(labels, getString(R.string.RG_Presets_Header), selectedPreset(), getContext(), idx -> {
                if (idx < 0 || idx >= labels.size() || getParentActivity() == null) return;
                if (RustControlCenterConfig.applyPreset(PRESET_IDS[idx])) {
                    updateRows(true);
                } else {
                    BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Config_ImportFail)).show();
                }
            }, getResourceProvider());
            return;
        }
        if (id == ROW_PRESET_CUSTOM_SAVE) {
            RustControlCenterConfig.saveCustomPresetSnapshot();
            BulletinFactory.of(this).createSuccessBulletin(getString(R.string.RG_Preset_CustomSaved)).show();
            updateRows(true);
            return;
        }
        if (id == ROW_FOCUS_TIMER) {
            showFocusTimerDialog(view);
            return;
        }
        if (id == ROW_AUTO_BATTERY) {
            boolean next = !RustControlCenterConfig.getAutoEcoOnLowBattery();
            RustControlCenterConfig.setAutoEcoOnLowBattery(next);
            RustAutomationManager.evaluate(ApplicationLoader.applicationContext);
            item.checked = next;
            SettingsHelper.updateCheckState(view, next);
            updateRows(true);
            return;
        }
        if (id == ROW_AUTO_BATTERY_LEVEL) {
            int[] values = {10, 15, 20, 25, 30, 40, 50};
            ArrayList<String> labels = new ArrayList<>(values.length);
            int cur = RustControlCenterConfig.getBatteryEcoThreshold();
            int selected = 0;
            for (int i = 0; i < values.length; i++) {
                labels.add(values[i] + "%");
                if (values[i] == cur) selected = i;
            }
            PopupHelper.show(labels, getString(R.string.RG_Auto_Battery_Threshold), selected, getContext(), idx -> {
                RustControlCenterConfig.setBatteryEcoThreshold(values[idx]);
                RustAutomationManager.evaluate(ApplicationLoader.applicationContext);
                updateRows(true);
            }, getResourceProvider());
            return;
        }
        if (id == ROW_AUTO_CELLULAR) {
            boolean next = !RustControlCenterConfig.getPausePresenceOnCellular();
            RustControlCenterConfig.setPausePresenceOnCellular(next);
            RustAutomationManager.evaluate(ApplicationLoader.applicationContext);
            item.checked = next;
            SettingsHelper.updateCheckState(view, next);
            return;
        }
        if (id == ROW_AUTO_QUIET) {
            boolean next = !RustControlCenterConfig.getQuietScheduleEnabled();
            RustControlCenterConfig.setQuietScheduleEnabled(next);
            RustAutomationManager.evaluate(ApplicationLoader.applicationContext);
            item.checked = next;
            SettingsHelper.updateCheckState(view, next);
            updateRows(true);
            return;
        }
        if (id == ROW_AUTO_QUIET_HOURS) {
            int[][] ranges = {{22, 6}, {22, 7}, {23, 7}, {23, 8}, {0, 8}, {1, 9}};
            ArrayList<String> labels = new ArrayList<>(ranges.length);
            int s = RustControlCenterConfig.getQuietStartHour();
            int e = RustControlCenterConfig.getQuietEndHour();
            int selected = 2;
            for (int i = 0; i < ranges.length; i++) {
                labels.add(String.format(Locale.US, "%02d:00–%02d:00", ranges[i][0], ranges[i][1]));
                if (ranges[i][0] == s && ranges[i][1] == e) selected = i;
            }
            PopupHelper.show(labels, getString(R.string.RG_Auto_Quiet_Hours), selected, getContext(), idx -> {
                RustControlCenterConfig.setQuietStartHour(ranges[idx][0]);
                RustControlCenterConfig.setQuietEndHour(ranges[idx][1]);
                RustAutomationManager.evaluate(ApplicationLoader.applicationContext);
                updateRows(true);
            }, getResourceProvider());
            return;
        }
        if (id == ROW_CHAT_OVERRIDES) {
            showOverriddenChatsDialog();
            return;
        }
        if (id == ROW_ENABLE_MACROS) {
            boolean next = !RustControlCenterConfig.getEnableTextMacros();
            RustControlCenterConfig.setEnableTextMacros(next);
            item.checked = next;
            SettingsHelper.updateCheckState(view, next);
            return;
        }
        if (id == ROW_TEXT_MACROS) {
            showMacrosEditorDialog();
            return;
        }
        if (id == ROW_QUICK_SNIPPETS) {
            showSnippetsEditorDialog();
            return;
        }
        if (id == ROW_DIAGNOSTICS) {
            presentFragment(new RustDiagnosticsEntry());
            return;
        }
        if (id == ROW_CHANGELOG) {
            showChangelogDialog();
            return;
        }
        if (id == ROW_EXPORT_JSON) {
            String json = RustControlCenterConfig.exportCoreConfigJson().toString();
            AndroidUtilities.addToClipboard(json);
            BulletinFactory.of(this).createSuccessBulletin(getString(R.string.RG_Config_Exported)).show();
            return;
        }
        if (id == ROW_IMPORT_JSON) {
            importJsonFromClipboard();
            return;
        }
        if (id == ROW_RESET_SELECTIVE) {
            showSelectiveResetDialog();
            return;
        }
        if (id >= ROW_CAT_BASE && id < ROW_FEATURE_BASE) {
            int cIdx = id - ROW_CAT_BASE;
            if (cIdx < CATEGORIES.length) {
                expandedCategory = expandedCategory == CATEGORIES[cIdx] ? null : CATEGORIES[cIdx];
                updateRows(true);
            }
            return;
        }
        if (id >= ROW_FEATURE_BASE) {
            int fIdx = id - ROW_FEATURE_BASE;
            if (catalog != null && fIdx < catalog.size()) {
                RustFeatureCatalog.FeatureEntry entry = catalog.get(fIdx);
                if (entry.isToggle() && entry.getGetChecked() != null && entry.getSetChecked() != null) {
                    boolean next = !Boolean.TRUE.equals(entry.getGetChecked().invoke());
                    entry.getSetChecked().invoke(next);
                    item.checked = next;
                    SettingsHelper.updateCheckState(view, next);
                } else if (entry.getOnClick() != null) {
                    refreshLinkedSettings = entry.getGetValueText() != null;
                    entry.getOnClick().invoke(this);
                    if (entry.getGetValueText() != null) {
                        SettingsHelper.updateButtonValue(view, entry.getGetValueText().invoke());
                    }
                }
            }
        }
    }

    private String getFocusValueText() {
        if (!RustControlCenterConfig.isFocusModeActive()) {
            return getString(R.string.RG_Focus_Off);
        }
        long remainingMs = RustControlCenterConfig.getFocusModeUntilMs() - System.currentTimeMillis();
        int mins = (int) Math.min(Integer.MAX_VALUE / 60, Math.max(1L, (remainingMs + 59_999L) / 60_000L));
        return LocaleController.formatTTLString(mins * 60);
    }

    private void showFocusTimerDialog(View view) {
        ArrayList<String> labels = new ArrayList<>();
        labels.add(getString(R.string.RG_Focus_Off));
        int[] mins = {0, 15, 30, 60, 120};
        for (int i = 1; i < mins.length; i++) labels.add(LocaleController.formatTTLString(mins[i] * 60));
        int selected = RustControlCenterConfig.isFocusModeActive() ? -1 : 0;
        PopupHelper.show(labels, getString(R.string.RG_Focus_Title), selected, getContext(), idx -> {
            if (idx < 0 || idx >= mins.length) return;
            RustAutomationManager.startFocusTimerMinutes(mins[idx]);
            SettingsHelper.updateButtonValue(view, getFocusValueText());
        }, getResourceProvider());
    }

    private void showOverriddenChatsDialog() {
        List<Long> ids = RustControlCenterConfig.listOverriddenDialogIds();
        if (ids.isEmpty()) {
            BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.RG_PerChat_Empty)).show();
            return;
        }
        ArrayList<String> titles = new ArrayList<>();
        for (Long did : ids) {
            String title = String.valueOf(did);
            if (did > 0) {
                TLRPC.User u = MessagesController.getInstance(currentAccount).getUser(did);
                if (u != null && !TextUtils.isEmpty(u.first_name)) {
                    title = u.first_name + (TextUtils.isEmpty(u.last_name) ? "" : " " + u.last_name);
                }
            } else {
                TLRPC.Chat c = MessagesController.getInstance(currentAccount).getChat(-did);
                if (c != null && !TextUtils.isEmpty(c.title)) {
                    title = c.title;
                }
            }
            titles.add(title);
        }
        PopupHelper.show(titles, getString(R.string.RG_PerChat_ListTitle), 0, getContext(), idx -> {
            if (idx >= 0 && idx < ids.size()) {
                RustChatOverrideDialog.showForDialog(this, ids.get(idx), () -> updateRows(true));
            }
        });
    }

    private void showMacrosEditorDialog() {
        LinkedHashMap<String, String> map = RustControlCenterConfig.getMacrosMap();
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            sb.append(e.getKey()).append("=").append(e.getValue()).append('\n');
        }
        EditTextBoldCursor edit = new EditTextBoldCursor(getContext());
        edit.setText(sb.toString().trim());
        edit.setSingleLine(false);
        edit.setMinLines(4);
        edit.setMaxLines(10);
        edit.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, getResourceProvider()));
        FrameLayout wrap = new FrameLayout(getContext());
        wrap.addView(edit, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.FILL_HORIZONTAL, 20, 8, 20, 8));
        AlertDialog.Builder b = new AlertDialog.Builder(getContext(), getResourceProvider());
        b.setTitle(getString(R.string.RG_Macros_Title));
        b.setMessage(getString(R.string.RG_Macros_EditHint));
        b.setView(wrap);
        b.setPositiveButton(getString(R.string.OK), (d, w) -> {
            LinkedHashMap<String, String> next = new LinkedHashMap<>();
            String raw = edit.getText() != null ? edit.getText().toString() : "";
            for (String line : raw.split("\\r?\\n")) {
                int eq = line.indexOf('=');
                if (eq > 0 && eq < line.length() - 1) {
                    next.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
                }
            }
            RustControlCenterConfig.saveMacrosMap(next);
            updateRows(true);
        });
        b.setNegativeButton(getString(R.string.Cancel), null);
        showDialog(b.create());
    }

    private void showSnippetsEditorDialog() {
        List<String> cur = RustControlCenterConfig.getSnippetsList();
        EditTextBoldCursor edit = new EditTextBoldCursor(getContext());
        edit.setText(TextUtils.join("\n", cur));
        edit.setSingleLine(false);
        edit.setMinLines(4);
        edit.setMaxLines(10);
        edit.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, getResourceProvider()));
        FrameLayout wrap = new FrameLayout(getContext());
        wrap.addView(edit, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.FILL_HORIZONTAL, 20, 8, 20, 8));
        AlertDialog.Builder b = new AlertDialog.Builder(getContext(), getResourceProvider());
        b.setTitle(getString(R.string.RG_Snippets_Title));
        b.setMessage(getString(R.string.RG_Snippets_EditHint));
        b.setView(wrap);
        b.setPositiveButton(getString(R.string.OK), (d, w) -> {
            String raw = edit.getText() != null ? edit.getText().toString() : "";
            ArrayList<String> next = new ArrayList<>();
            for (String line : raw.split("\\r?\\n")) {
                if (!TextUtils.isEmpty(line.trim())) next.add(line.trim());
            }
            RustControlCenterConfig.saveSnippetsList(next);
            updateRows(true);
        });
        b.setNegativeButton(getString(R.string.Cancel), null);
        showDialog(b.create());
    }

    private void showChangelogDialog() {
        List<RustControlCenterConfig.ChangeEntry> log = RustControlCenterConfig.getChangelog();
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
        if (log.isEmpty()) {
            sb.append(getString(R.string.RG_Changelog_Empty));
        } else {
            for (int i = 0; i < Math.min(log.size(), 25); i++) {
                RustControlCenterConfig.ChangeEntry e = log.get(i);
                sb.append(fmt.format(new Date(e.getTsMs())))
                        .append(" · ").append(e.getLabel())
                        .append(": ").append(e.getOldVal()).append(" -> ").append(e.getNewVal())
                        .append('\n');
            }
        }
        AlertDialog.Builder b = new AlertDialog.Builder(getContext(), getResourceProvider());
        b.setTitle(getString(R.string.RG_Changelog_Title));
        b.setMessage(sb.toString().trim());
        b.setPositiveButton(getString(R.string.OK), null);
        if (!log.isEmpty()) {
            b.setNeutralButton(getString(R.string.Clear), (d, w) -> {
                RustControlCenterConfig.clearChangelog();
                updateRows(true);
            });
        }
        showDialog(b.create());
    }

    private void importJsonFromClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm != null ? cm.getPrimaryClip() : null;
            if (clip == null || clip.getItemCount() == 0) {
                BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Config_ImportFail)).show();
                return;
            }
            CharSequence txt = clip.getItemAt(0).coerceToText(getContext());
            JSONObject obj = new JSONObject(txt.toString());
            int count = RustControlCenterConfig.importCoreConfigJson(obj);
            BulletinFactory.of(this).createSuccessBulletin(getString(R.string.RG_Config_Imported) + " (" + count + ")").show();
            updateRows(true);
        } catch (Throwable t) {
            BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Config_ImportFail)).show();
        }
    }

    private void showSelectiveResetDialog() {
        ArrayList<String> choices = new ArrayList<>();
        choices.add(getString(R.string.RG_Reset_Visuals));
        choices.add(getString(R.string.RG_Reset_Privacy));
        choices.add(getString(R.string.RG_Reset_PetsPresence));
        choices.add(getString(R.string.RG_Reset_All));
        String[] cats = new String[]{"visuals", "privacy", "pets_presence", "all"};
        PopupHelper.show(choices, getString(R.string.RG_Config_SelectiveReset), 0, getContext(), idx -> {
            if (idx >= 0 && idx < cats.length) {
                RustControlCenterConfig.resetCategory(cats[idx]);
                BulletinFactory.of(this).createSuccessBulletin(getString(R.string.RG_Preset_Applied)).show();
                updateRows(true);
            }
        });
    }
}
