#!/usr/bin/env python3
"""Exercise Control Center preset selection and catalog filtering on a host JDK."""
from pathlib import Path
import subprocess
import tempfile

java = Path(__file__).resolve().parents[2] / "TMessagesProj/src/main/java"
source = (java / "uz/unnarsx/cherrygram/preferences/RustControlCenterEntry.java").read_text()
ids = source[source.index("private static final String[] PRESET_IDS"):source.index("private static final int[] PRESET_LABELS")]
methods = source[source.index("private static String normalize("):source.index("private static String countLabel(")]
harness = """
import java.util.Locale;
public class PresetSelection {
    static class RustControlCenterConfig {
        static final String PRESET_STOCK="stock", PRESET_GHOST="ghost", PRESET_MAX="max", PRESET_ECO="eco", PRESET_CUSTOM="custom";
        static String id, snapshot;
        static String getActivePresetId(){ return id; }
        static String getCustomPresetSnapshotJson(){ return snapshot; }
    }
    static class TextUtils { static boolean isEmpty(String s){ return s == null || s.isEmpty(); } }
    static class RustFeatureCatalog {
        record Category(String getLocalizedTitle) {}
        record FeatureEntry(String getTitle, String getSubtitle, String getKeywords, Category getCategory, String getId) {}
    }
    PRODUCTION_IDS
    PRODUCTION_METHODS
    static void check(String id, String snapshot, int expected) {
        RustControlCenterConfig.id = id;
        RustControlCenterConfig.snapshot = snapshot;
        if (selectedPreset() != expected) throw new AssertionError(id + ": " + selectedPreset());
    }
    public static void main(String[] args) {
        check("custom", "", -1);
        check("custom", null, -1);
        check("custom", "{}", 4);
        check("stock", "", 0);
        check("ghost", "", 1);
        check("max", "", 2);
        check("eco", "{}", 3);
        check("unknown", "{}", -1);
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        var category = new RustFeatureCatalog.Category("Чаты и сообщения");
        String index = searchableText(new RustFeatureCatalog.FeatureEntry(
                "Счётчик символов", "Длина", "character counter", category, "char_counter"));
        for (String query : new String[]{"СЧЁТЧИК СИМВОЛОВ", "счетчик символов", "длина", "CHARACTER COUNTER", "Чаты", "char counter"}) {
            if (!index.contains(normalize(query))) throw new AssertionError(query);
        }
        if (index.contains(normalize("Уведомления"))) throw new AssertionError(index);
    }
}
"""
with tempfile.TemporaryDirectory() as directory:
    test = Path(directory) / "PresetSelection.java"
    test.write_text(harness.replace("PRODUCTION_IDS", ids).replace("PRODUCTION_METHODS", methods))
    subprocess.run(["java", str(test)], check=True)
