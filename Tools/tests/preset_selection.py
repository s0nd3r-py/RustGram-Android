#!/usr/bin/env python3
"""Exercise Control Center preset selection and catalog filtering on a host JDK."""
from pathlib import Path
import subprocess
import tempfile

java = Path(__file__).resolve().parents[2] / "TMessagesProj/src/main/java"
source = (java / "uz/unnarsx/cherrygram/preferences/RustControlCenterEntry.java").read_text()
start = source.index("String active = RustControlCenterConfig.getActivePresetId();")
rows = source[start:source.index("items.add(UItem.asButton(ROW_PRESET_CUSTOM_SAVE", start)]
start = source.index("String q =", source.index("protected void fillItems("))
catalog_filter = source[start:source.index("items.add(UItem.asHeader(", start)]

harness = """
import java.util.Locale;

class PresetSelection {
    static final int ROW_PRESET_STOCK=2, ROW_PRESET_GHOST=3, ROW_PRESET_MAX=4,
        ROW_PRESET_ECO=5, ROW_PRESET_CUSTOM_LOAD=6;
    static class RustControlCenterConfig {
        static final String PRESET_STOCK="stock", PRESET_GHOST="ghost", PRESET_MAX="max",
            PRESET_ECO="eco", PRESET_CUSTOM="custom";
        static String current, snapshot;
        static String getActivePresetId() { return current; }
        static String getCustomPresetSnapshotJson() { return snapshot; }
    }
    static class TextUtils { static boolean isEmpty(String s) { return s == null || s.isEmpty(); } }
    static class R {
        static class string { static int RG_Preset_Stock, RG_Preset_Ghost, RG_Preset_Max,
            RG_Preset_Eco, RG_Preset_CustomLoad; }
        static class drawable { static int msg_reset, msg_secret, msg_reactions2, msg_speed, msg_customize; }
    }
    static String getString(int id) { return ""; }
    record UItem(int id, boolean checked) {
        static UItem asButton(int id, int icon, String label, String mark) {
            return new UItem(id, !mark.isEmpty());
        }
        static UItem asRadio(int id, String label) { return new UItem(id, false); }
        UItem setChecked(boolean selected) { return new UItem(id, selected); }
    }
    static void check(String current, String snapshot, Integer... expected) {
        RustControlCenterConfig.current = current;
        RustControlCenterConfig.snapshot = snapshot;
        var items = new java.util.ArrayList<UItem>();
        PRODUCTION_ROWS
        var selected = items.stream().filter(UItem::checked).map(UItem::id).toList();
        if (items.size() != 5 || !selected.equals(java.util.List.of(expected)))
            throw new AssertionError(current + " / " + snapshot + " selected " + selected);
    }
    static class RustFeatureCatalog {
        record Category(String getTitleRu, String getTitleEn) {}
        record FeatureEntry(String getTitle, String getSubtitle, String getKeywords, Category getCategory) {}
    }
    static void checkSearch(String searchQuery) {
        var category = new RustFeatureCatalog.Category("Чаты, текст и макросы", "Chats & Compose");
        var counter = new RustFeatureCatalog.FeatureEntry("Счётчик символов при вводе сообщения", "", "character counter length", category);
        var other = new RustFeatureCatalog.FeatureEntry("Счётчик непрочитанного на кнопке Назад", "", "unread back badge", category);
        var all = java.util.List.of(other, counter);
        var visibleFeatures = new java.util.ArrayList<RustFeatureCatalog.FeatureEntry>();
        PRODUCTION_FILTER
        if (!visibleFeatures.equals(java.util.List.of(counter)))
            throw new AssertionError(searchQuery + " matched " + visibleFeatures);
    }
    public static void main(String[] args) {
        checkSearch("счетчик символов");
        checkSearch("СЧЁТЧИК СИМВОЛОВ");
        checkSearch("character counter");
        check("custom", "");
        check("custom", "{}", ROW_PRESET_CUSTOM_LOAD);
        check("eco", "{}", ROW_PRESET_ECO);
        check("stock", "", ROW_PRESET_STOCK);
    }
}
"""
with tempfile.TemporaryDirectory() as directory:
    test = Path(directory) / "PresetSelection.java"
    test.write_text(harness.replace("PRODUCTION_ROWS", rows).replace("PRODUCTION_FILTER", catalog_filter))
    subprocess.run(["java", str(test)], check=True)
