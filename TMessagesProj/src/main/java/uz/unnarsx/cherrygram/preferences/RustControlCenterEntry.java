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
    private static final int ROW_PRESET_STOCK = 2;
    private static final int ROW_PRESET_GHOST = 3;
    private static final int ROW_PRESET_MAX = 4;
    private static final int ROW_PRESET_ECO = 5;
    private static final int ROW_PRESET_CUSTOM_LOAD = 6;
    private static final int ROW_PRESET_CUSTOM_SAVE = 7;

    private static final int ROW_FOCUS_TIMER = 10;
    private static final int ROW_AUTO_BATTERY = 11;
    private static final int ROW_AUTO_CELLULAR = 12;
    private static final int ROW_AUTO_QUIET = 13;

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
    private List<RustFeatureCatalog.FeatureEntry> visibleFeatures = new ArrayList<>();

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
                    public void onSearchExpand() {
                        updateRows(true);
                    }

                    @Override
                    public void onSearchCollapse() {
                        searchQuery = "";
                        updateRows(true);
                    }

                    @Override
                    public void onTextChanged(EditText editText) {
                        searchQuery = editText.getText() != null ? editText.getText().toString().trim() : "";
                        updateRows(false);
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
        List<RustFeatureCatalog.FeatureEntry> all = RustFeatureCatalog.getAllFeatures();
        visibleFeatures = new ArrayList<>();

        if (!TextUtils.isEmpty(searchQuery)) {
            String q = searchQuery.toLowerCase(Locale.ROOT).replace('ё', 'е');
            for (RustFeatureCatalog.FeatureEntry entry : all) {
                String hay = (entry.getTitle() + " " + entry.getSubtitle() + " " + entry.getKeywords() + " "
                        + entry.getCategory().getTitleRu() + " " + entry.getCategory().getTitleEn())
                        .toLowerCase(Locale.ROOT).replace('ё', 'е');
                if (hay.contains(q)) {
                    visibleFeatures.add(entry);
                }
            }
            items.add(UItem.asHeader(getString(R.string.Search) + " (" + visibleFeatures.size() + ")"));
            if (visibleFeatures.isEmpty()) {
                items.add(UItem.asShadow(getString(R.string.NoResult)));
                return;
            }
            for (int i = 0; i < visibleFeatures.size(); i++) {
                items.add(buildFeatureUItem(ROW_FEATURE_BASE + i, visibleFeatures.get(i)));
            }
            items.add(UItem.asShadow(null));
            return;
        }

        // Master Switch: Vanilla Mode
        items.add(UItem.asHeader(getString(R.string.RG_Vanilla_Header)));
        items.add(SettingsHelper.asSwitchCG(
                        ROW_VANILLA,
                        getString(R.string.RG_Vanilla_Title)
                )
                .setChecked(RustControlCenterConfig.getVanillaModeEnabled())
                .slug("vanillaMode"));
        items.add(UItem.asShadow(null));

        // 1-Tap Presets
        items.add(UItem.asHeader(getString(R.string.RG_Presets_Header)));
        String active = RustControlCenterConfig.getActivePresetId();
        items.add(UItem.asRadio(ROW_PRESET_STOCK, getString(R.string.RG_Preset_Stock))
                .setChecked(RustControlCenterConfig.PRESET_STOCK.equals(active)));
        items.add(UItem.asRadio(ROW_PRESET_GHOST, getString(R.string.RG_Preset_Ghost))
                .setChecked(RustControlCenterConfig.PRESET_GHOST.equals(active)));
        items.add(UItem.asRadio(ROW_PRESET_MAX, getString(R.string.RG_Preset_Max))
                .setChecked(RustControlCenterConfig.PRESET_MAX.equals(active)));
        items.add(UItem.asRadio(ROW_PRESET_ECO, getString(R.string.RG_Preset_Eco))
                .setChecked(RustControlCenterConfig.PRESET_ECO.equals(active)));
        items.add(UItem.asRadio(ROW_PRESET_CUSTOM_LOAD, getString(R.string.RG_Preset_CustomLoad))
                .setChecked(RustControlCenterConfig.PRESET_CUSTOM.equals(active)
                        && !TextUtils.isEmpty(RustControlCenterConfig.getCustomPresetSnapshotJson())));
        items.add(UItem.asButton(ROW_PRESET_CUSTOM_SAVE, R.drawable.msg_saved, getString(R.string.RG_Preset_CustomSave)));
        items.add(UItem.asShadow(null));

        // Automation & Focus Mode
        items.add(UItem.asHeader(getString(R.string.RG_Automation_Header)));
        items.add(UItem.asButton(ROW_FOCUS_TIMER, R.drawable.msg_autodelete, getString(R.string.RG_Focus_Title), getFocusValueText()));
        items.add(SettingsHelper.asSwitchCG(
                        ROW_AUTO_BATTERY,
                        getString(R.string.RG_Auto_Battery)
                )
                .setChecked(RustControlCenterConfig.getAutoEcoOnLowBattery()));
        items.add(SettingsHelper.asSwitchCG(
                        ROW_AUTO_CELLULAR,
                        getString(R.string.RG_Auto_Cellular)
                )
                .setChecked(RustControlCenterConfig.getPausePresenceOnCellular()));
        items.add(SettingsHelper.asSwitchCG(
                        ROW_AUTO_QUIET,
                        getString(R.string.RG_Auto_Quiet)
                )
                .setChecked(RustControlCenterConfig.getQuietScheduleEnabled()));
        items.add(UItem.asShadow(null));

        // Per-chat & Compose tools
        items.add(UItem.asHeader(getString(R.string.RG_PerChatAndText_Header)));
        int overrideCount = RustControlCenterConfig.listOverriddenDialogIds().size();
        items.add(UItem.asButton(ROW_CHAT_OVERRIDES, R.drawable.msg_chats_remove, getString(R.string.RG_PerChat_ListTitle), overrideCount > 0 ? String.valueOf(overrideCount) : ""));
        items.add(SettingsHelper.asSwitchCG(
                ROW_ENABLE_MACROS,
                "Text Macros"
        ).setChecked(RustControlCenterConfig.getEnableTextMacros()));
        items.add(UItem.asButton(ROW_TEXT_MACROS, R.drawable.msg_edit, getString(R.string.RG_Macros_Title), String.valueOf(RustControlCenterConfig.getMacrosMap().size())));
        items.add(UItem.asButton(ROW_QUICK_SNIPPETS, R.drawable.msg_forward, getString(R.string.RG_Snippets_Title), String.valueOf(RustControlCenterConfig.getSnippetsList().size())));
        items.add(UItem.asShadow(null));

        // Tools & Diagnostics
        items.add(UItem.asHeader(getString(R.string.RG_Tools_Header)));
        items.add(UItem.asButton(ROW_DIAGNOSTICS, R.drawable.bug_solar, getString(R.string.RG_Diagnostics_Title)));
        items.add(UItem.asButton(ROW_CHANGELOG, R.drawable.msg_log, getString(R.string.RG_Changelog_Title), String.valueOf(RustControlCenterConfig.getChangelog().size())));
        items.add(UItem.asButton(ROW_EXPORT_JSON, R.drawable.msg_shareout_solar, getString(R.string.RG_Config_ExportClipboard)));
        items.add(UItem.asButton(ROW_IMPORT_JSON, R.drawable.msg_photo_settings_solar, getString(R.string.RG_Config_ImportClipboard)));
        items.add(UItem.asButton(ROW_RESET_SELECTIVE, R.drawable.msg_reset_solar, getString(R.string.RG_Config_SelectiveReset)).red());
        items.add(UItem.asShadow(null));

        // 130+ Modular Feature Catalog grouped by Category
        items.add(UItem.asHeader(getString(R.string.RG_Catalog_Header) + " (" + all.size() + ")"));
        boolean isRussian = "ru".equals(LocaleController.getInstance().getCurrentLocale().getLanguage());
        RustFeatureCatalog.Category[] cats = RustFeatureCatalog.Category.values();
        for (int cIdx = 0; cIdx < cats.length; cIdx++) {
            RustFeatureCatalog.Category cat = cats[cIdx];
            int countInCat = 0;
            for (RustFeatureCatalog.FeatureEntry e : all) {
                if (e.getCategory() == cat) countInCat++;
            }
            boolean isExpanded = expandedCategory == cat;
            items.add(UItem.asButton(
                    ROW_CAT_BASE + cIdx,
                    isExpanded ? R.drawable.arrow_more : R.drawable.msg_folders,
                    cat.localizedTitle(isRussian),
                    String.valueOf(countInCat)
            ));
            if (isExpanded) {
                for (RustFeatureCatalog.FeatureEntry e : all) {
                    if (e.getCategory() == cat) {
                        int idx = visibleFeatures.size();
                        visibleFeatures.add(e);
                        items.add(buildFeatureUItem(ROW_FEATURE_BASE + idx, e));
                    }
                }
            }
        }
        items.add(UItem.asShadow(null));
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
            RustControlCenterConfig.recordChange("vanilla_mode", "Vanilla Mode", String.valueOf(!next), String.valueOf(next));
            RustControlCenterConfig.notifyUiChanged(true);
            item.checked = next;
            SettingsHelper.updateCheckState(view, next);
            BulletinFactory.of(this).createSimpleBulletin(
                    R.raw.info,
                    getString(next ? R.string.RG_Vanilla_EnabledMsg : R.string.RG_Vanilla_DisabledMsg)
            ).show();
            return;
        }
        if (id == ROW_PRESET_STOCK || id == ROW_PRESET_GHOST || id == ROW_PRESET_MAX || id == ROW_PRESET_ECO || id == ROW_PRESET_CUSTOM_LOAD) {
            String preset = switch (id) {
                case ROW_PRESET_STOCK -> RustControlCenterConfig.PRESET_STOCK;
                case ROW_PRESET_GHOST -> RustControlCenterConfig.PRESET_GHOST;
                case ROW_PRESET_MAX -> RustControlCenterConfig.PRESET_MAX;
                case ROW_PRESET_ECO -> RustControlCenterConfig.PRESET_ECO;
                default -> RustControlCenterConfig.PRESET_CUSTOM;
            };
            if (id == ROW_PRESET_CUSTOM_LOAD && TextUtils.isEmpty(RustControlCenterConfig.getCustomPresetSnapshotJson())) {
                BulletinFactory.of(this).createErrorBulletin(getString(R.string.RG_Preset_CustomEmpty)).show();
                return;
            }
            RustControlCenterConfig.applyPreset(preset);
            BulletinFactory.of(this).createSuccessBulletin(getString(R.string.RG_Preset_Applied)).show();
            updateRows(true);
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
            RustFeatureCatalog.Category[] cats = RustFeatureCatalog.Category.values();
            if (cIdx >= 0 && cIdx < cats.length) {
                expandedCategory = expandedCategory == cats[cIdx] ? null : cats[cIdx];
                updateRows(true);
            }
            return;
        }
        if (id >= ROW_FEATURE_BASE) {
            int fIdx = id - ROW_FEATURE_BASE;
            if (fIdx >= 0 && fIdx < visibleFeatures.size()) {
                RustFeatureCatalog.FeatureEntry entry = visibleFeatures.get(fIdx);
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
        long mins = Math.max(1L, (RustControlCenterConfig.getFocusModeUntilMs() - System.currentTimeMillis()) / 60_000L);
        return mins + "m";
    }

    private void showFocusTimerDialog(View view) {
        ArrayList<String> labels = new ArrayList<>();
        labels.add(getString(R.string.RG_Focus_Off));
        labels.add("15 min");
        labels.add("30 min");
        labels.add("1 h");
        labels.add("2 h");
        int[] mins = new int[]{0, 15, 30, 60, 120};
        PopupHelper.show(labels, getString(R.string.RG_Focus_Title), 0, getContext(), idx -> {
            RustAutomationManager.startFocusTimerMinutes(mins[Math.max(0, Math.min(idx, mins.length - 1))]);
            SettingsHelper.updateButtonValue(view, getFocusValueText());
            BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.RG_Focus_Title) + ": " + getFocusValueText()).show();
        });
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
