#!/usr/bin/env python3
"""Offline production applyUiStyle + font getter + AndroidUtilities cache regression."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2] / "TMessagesProj/src/main/java"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--compiler-classpath", required=True)
parser.add_argument("--stdlib", required=True)
args = parser.parse_args()


def method(text, signature):
    start = text.index(signature)
    opening = text.index("{", start)
    depth, end = 1, opening + 1
    while depth:
        depth += (text[end] == "{") - (text[end] == "}")
        end += 1
    return text[start:end]


android = (ROOT / "org/telegram/messenger/AndroidUtilities.java").read_text()
controller = (ROOT / "me/s0nd3r/rustgram/core/RustThemeController.kt").read_text()
appearance = (ROOT / "uz/unnarsx/cherrygram/core/configs/CherrygramAppearanceConfig.kt").read_text()
font = (ROOT / "me/s0nd3r/rustgram/core/RustFontController.kt").read_text()
cache_methods = "\n".join(method(android, signature) for signature in
                           ("public static void clearTypefaceCache()", "public static Typeface getTypeface(String assetPath)"))
cache_methods = cache_methods.replace("me.s0nd3r.rustgram.core.RustFontController", "RustFontController")
apply_style = method(controller, "fun applyUiStyle(")
font_start = "    @Volatile private var cachedCustomFont" if "    @Volatile private var cachedCustomFont" in appearance else "    var customFont:"
font_getter = appearance[appearance.index(font_start):appearance.index("    var emojiPack")]
assert "customFont =" not in apply_style and "applyCustomFont(" not in apply_style
assert "AndroidUtilities.clearTypefaceCache()" in method(font, "fun applyCustomFont(")
assert "Theme.reloadAllResources(ctx)" in method(font, "fun applyCustomFont(")

java = r'''
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
public class NativeCache {
 static final ConcurrentHashMap<String, Typeface> typefaceCache = new ConcurrentHashMap<>();
 static Typeface mediumTypeface;
 public static final String TYPEFACE_ROBOTO_REGULAR = "fonts/rregular.ttf";
 static final String TYPEFACE_ROBOTO_MEDIUM = "fonts/rmedium.ttf";
 static final String TYPEFACE_ROBOTO_MEDIUM_ITALIC = "fonts/rmediumitalic.ttf";
 static final String TYPEFACE_ROBOTO_EXTRA_BOLD = "fonts/rextrabold.ttf";
 static final String TYPEFACE_ROBOTO_MONO = "fonts/rmono.ttf";
 public static IntSupplier font = () -> 6;
 public static final class Typeface {
  public final String name;
  Typeface(String name) { this.name = name; }
  static final int BOLD=1, BOLD_ITALIC=3;
  static final Typeface MONOSPACE = new Typeface("mono");
  static Typeface create(String name, int style) { return new Typeface("native"); }
  static Typeface createFromAsset(Object assets, String path) { return new Typeface("native"); }
  static class Builder {
   Builder(Object assets, String path) {}
   void setWeight(int weight) {}
   void setItalic(boolean italic) {}
   Typeface build() { return new Typeface("native"); }
  }
 }
 static class RustFontController {
  static Typeface resolveCustomTypeface(String path) {
   int id = font.getAsInt();
   return id == 0 ? null : new Typeface("custom-" + id);
  }
 }
 static class Build { static class VERSION { static final int SDK_INT=35; } }
 static class FontHelper {
  static boolean isMediumWeightSupported() { return true; }
  static Typeface createTypeface(int weight, boolean italic) { return new Typeface("native"); }
 }
 static class ApplicationLoader { static final Context applicationContext = new Context(); }
 static class Context { Object getAssets() { return null; } }
 static class BuildVars { static final boolean LOGS_ENABLED=false; }
 static class FileLog { static void e(String message) { throw new AssertionError(message); } }
''' + cache_methods + "\n}"

kotlin = r'''
object Prefs {
 val values = mutableMapOf<String, Int>()
 var writes = 0
 fun getInt(key: String, fallback: Int) = values[key] ?: fallback
 fun edit() = Editor()
 class Editor {
  fun putInt(key: String, value: Int) = apply { values[key]=value; writes++ }
  fun apply() {}
 }
}
object RustFontController { const val FONT_DEFAULT=0; const val FONT_UNBOUNDED=6 }
object CherrygramAppearanceConfig {
 const val UI_STYLE_DEFAULT = 0
 const val UI_STYLE_MIUIX = 1
 const val UI_STYLE_AIOS = 2
 const val UI_STYLE_MATERIAL3 = 3
 val sharedPreferences = Prefs
 var uiStyle = 2
''' + font_getter + r'''
}
object InterfaceStyle {
 var active=2
 fun current() = active
 fun normalize(id: Int) = if(id == 1 || id == 3) id else 2
 fun changed() { active = CherrygramAppearanceConfig.uiStyle }
 fun isModern() = active == 1 || active == 3
}
object AndroidUtilities {
 var clears=0
 fun clearTypefaceCache() { clears++; NativeCache.clearTypefaceCache() }
}
object ApplicationLoader { val applicationContext: Any? = Any() }
object GlassEngine { fun getCurrentGlassSettings() {} }
class BaseFragment
object Theme {
 class Info { fun isDark() = false }
 var reloads=0
 var commonTypeface: NativeCache.Typeface? = null
 fun reloadAllResources(context: Any) {
  reloads++; commonTypeface=NativeCache.getTypeface(NativeCache.TYPEFACE_ROBOTO_REGULAR)
 }
 fun getActiveTheme(): Info? = Info()
 fun resolveTargetThemeForDark(dark: Boolean) = Info()
 fun applyTheme(info: Info, save: Boolean, dark: Boolean) {}
 fun isCurrentThemeNight() = false
 fun isCurrentThemeDark() = false
}
object RustThemeController {
 var fixedPolarity = -1
 fun resolveStartupDarkOverride() = fixedPolarity
 fun animateSmoothCrossfade(fragment: BaseFragment?, theme: Theme.Info?, dark: Boolean, alreadyApplied: Boolean=false) {}
''' + apply_style + r'''
}
fun main() {
 NativeCache.font = java.util.function.IntSupplier { CherrygramAppearanceConfig.customFont }
 val path = NativeCache.TYPEFACE_ROBOTO_REGULAR
 fun face() = NativeCache.getTypeface(path)
 check(face().name == "custom-6")
 val warm = face()
 check(warm === face()) { "real native cache was not warmed" }
 RustThemeController.applyUiStyle(1, null)
 check(CherrygramAppearanceConfig.customFont == 6 && face().name == "custom-6")
 check(face() === warm && Theme.commonTypeface === null)
 check(AndroidUtilities.clears == 0 && Theme.reloads == 0 && Prefs.writes == 0)
 RustThemeController.applyUiStyle(2, null)
 check(CherrygramAppearanceConfig.customFont == 6 && face().name == "custom-6")
 check(AndroidUtilities.clears == 0 && Theme.reloads == 0 && Prefs.writes == 0)
 println("PASS absent font: default Unbounded preserved across AIOS <-> MIUIX with no cache churn; no font-pref writes")
 RustThemeController.applyUiStyle(3, null)
 val native = face()
 RustThemeController.applyUiStyle(1, null)
 check(face() === native && AndroidUtilities.clears == 0 && Theme.reloads == 0)
 println("PASS MIUIX <-> Material unchanged effective default preserves cache")
 for(font in listOf(0, 6, 7)) {
  CherrygramAppearanceConfig.customFont = font
  NativeCache.clearTypefaceCache()
  val explicit = face()
  val writes = Prefs.writes
  val clears = AndroidUtilities.clears
  val reloads = Theme.reloads
  for(polarity in listOf(-1, 1)) {
   RustThemeController.fixedPolarity = polarity
   for(style in listOf(2, 1, 3, 2)) {
    RustThemeController.applyUiStyle(style, null)
    check(CherrygramAppearanceConfig.customFont == font && face() === explicit)
    check(Prefs.writes == writes && AndroidUtilities.clears == clears && Theme.reloads == reloads)
   }
  }
 }
 println("PASS explicit native/Unbounded/Lora across all styles and early-return theme route: no extra invalidation, no preference writes")
}
'''

with tempfile.TemporaryDirectory(prefix="rustgram-style-font-") as directory:
    tmp = Path(directory)
    (tmp / "NativeCache.java").write_text(java)
    (tmp / "StyleFont.kt").write_text(kotlin)
    (tmp / "SharedPrefsCache.kt").write_text('package uz.unnarsx.cherrygram.preferences\nobject SharedPrefsCache { @Volatile var generation: Int = 0; fun invalidate() { generation++ } }')
    commands = [
        ["javac", "-d", directory, str(tmp / "NativeCache.java")],
        ["java", "-cp", args.compiler_classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
         "-no-stdlib", "-no-reflect", "-nowarn", "-classpath", os.pathsep.join((directory, args.stdlib)),
         "-jvm-target", "17", "-d", directory, str(tmp / "StyleFont.kt"), str(tmp / "SharedPrefsCache.kt")],
        ["java", "-cp", os.pathsep.join((directory, args.stdlib)), "StyleFontKt"],
    ]
    for label, command in zip(("real cache javac", "style controller kotlinc", "font regression"), commands):
        result = subprocess.run(command)
        print(f"{label} exit={result.returncode}", flush=True)
        result.check_returncode()
