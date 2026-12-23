#!/usr/bin/env python3
"""Compile production preference/controller methods against a restartable host store.

Android theme animation and native palette compilation are observable test doubles;
the decisions, preference reads/writes and color bridge calls are production code.
"""
import argparse
from pathlib import Path
import subprocess
import tempfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--kotlinc', required=True)
parser.add_argument('--stdlib', required=True)
args = parser.parse_args()
java = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java'
controller = (java / 'me/s0nd3r/rustgram/core/RustThemeController.kt').read_text()
config = (java / 'uz/unnarsx/cherrygram/core/configs/CherrygramAppearanceConfig.kt').read_text()


def method(source, signature):
    start = source.index(signature)
    opening = source.index('{', start)
    depth, end = 1, opening + 1
    while depth:
        depth += (source[end] == '{') - (source[end] == '}')
        end += 1
    return source[start:end]


prefs = config[config.index('    private val paletteStyle'):config.index('    var customFont:')]
font = config[config.index('    var customFont:'):config.index('    var emojiPack')]
methods = '\n'.join(method(controller, signature) for signature in (
    'private fun baseForPalette()', 'fun resolveStartupDarkOverride()', 'fun hasCustomRustScheme()', 'fun hasFixedRustScheme()',
    'fun clearCustomSchemeForStockTheme()', 'fun prepareForDayNightToggle()',
    'fun applyColorScheme(presetId: String, fragment: BaseFragment?, anchorView:',
    'fun applyActiveColorSchemeToSparseArray(',
))
selected = controller[controller.index('    fun selectedPickerId()'):controller.index('    private fun family')]

source = r'''
class Store(val disk: MutableMap<String, Any>) {
 fun getString(k: String, d: String?) = disk[k] as? String ?: d
 fun getInt(k: String, d: Int) = disk[k] as? Int ?: d
 fun getBoolean(k: String, d: Boolean) = disk[k] as? Boolean ?: d
 fun edit() = Editor()
 inner class Editor {
  private val batch = mutableMapOf<String, Any>()
  fun putString(k: String, v: String) = apply { batch[k] = v }
  fun putInt(k: String, v: Int) = apply { batch[k] = v }
  fun putBoolean(k: String, v: Boolean) = apply { batch[k] = v }
  fun apply() { disk.putAll(batch) }
 }
}
class Settings(val sharedPreferences: Store, var uiStyle: Int = 2) {
 companion object {
  const val UI_STYLE_MIUIX = 1; const val UI_STYLE_AIOS = 2; const val UI_STYLE_MATERIAL3 = 3
 }
 PREFS
 FONT
}
lateinit var CherrygramAppearanceConfig: Settings
object RustFontController { const val FONT_DEFAULT = 0; const val FONT_UNBOUNDED = 6 }
object InterfaceStyle {
 fun current() = CherrygramAppearanceConfig.uiStyle
 fun isModern() = current() == 1 || current() == 3
 var bridgeCalls = 0
 var autoCalls = 0
 var pairedCalls = 0
 var bridged = 0
 fun useCustomColors(colors: SparseIntArray, dark: Boolean) { bridgeCalls++; bridged = colors.value }
 fun applyColors(colors: SparseIntArray, dark: Boolean) { autoCalls++; colors.value = 200 }
 fun applyColors(colors: SparseIntArray, dark: Boolean, roles: Int, accent: Int) {
  pairedCalls++; colors.value = if (accent != 0) accent else roles
 }
}
class Family { fun colors(dark: Boolean) = if (dark) 101 else 100 }
class SparseIntArray(var value: Int)
class View { val isAttachedToWindow = true }
class BaseFragment
class Preset(val dark: Boolean)
object RustEventDispatcher {
 fun themePreset(id: String): Preset? = if (id == "oled_black") Preset(true) else null
}
object Build { object VERSION { const val SDK_INT = 35 } }
object Theme {
 class ThemeInfo(val key: String, val pathToFile: String? = null)
 const val AUTO_NIGHT_TYPE_NONE = 0; const val AUTO_NIGHT_TYPE_SYSTEM = 3
 var selectedAutoNightType = 2
 var dark = false
 var active = ThemeInfo("stock")
 var saves = 0
 fun isCurrentThemeNight() = dark
 fun isCurrentThemeDark() = dark
 fun getActiveTheme() = active
 fun getTheme(key: String) = ThemeInfo(key)
 fun resolveTargetThemeForDark(dark: Boolean) = ThemeInfo(if (dark) "night" else "day")
 fun saveAutoNightThemeConfig() { saves++ }
 fun setCurrentDayTheme(theme: ThemeInfo) { error("unexpected day theme replacement") }
 fun refreshThemeColors(a: Boolean, b: Boolean) {}
 fun switchThemeWithReveal(theme: ThemeInfo, night: Boolean, accent: Int, view: View) {
  Controller.lastTheme = theme; Controller.lastDark = night
 }
}
object ApplicationLoader { val applicationContext: Context? = Context() }
class Context {
 fun getSharedPreferences(name: String, mode: Int): Store { error("unexpected last theme write") }
}
object LaunchActivity { val instance: Any? = null }
object Controller {
 const val SCHEME_AUTO_RUST = "rust_auto"
 var lastTheme: Theme.ThemeInfo? = null
 var lastDark = false
 var nativeCalls = 0
 fun family(id: String): Family? = if (id == "paired_" + InterfaceStyle.current()) Family() else null
 SELECTED
 METHODS
 private fun animateSmoothCrossfade(fragment: BaseFragment?, theme: Theme.ThemeInfo?, dark: Boolean) {
  lastTheme = theme; lastDark = dark
 }
 private fun applyRustPalette(colors: SparseIntArray, dark: Boolean) {
  // The native compiler itself is covered by palette_settings.py.
  if (selectedPickerId().isNotEmpty()) { nativeCalls++; colors.value = 300 }
 }
}
fun main() {
 val disk = mutableMapOf<String, Any>("RG_CustomFont_v2" to 4)
 fun restart(style: Int) { CherrygramAppearanceConfig = Settings(Store(disk), style) }
 for (style in listOf(2, 3)) {
  restart(style)
  check(Controller.selectedPickerId() == "rust_auto")
  for (dark in listOf(false, true)) {
   Theme.dark = dark
   val chosen = Theme.ThemeInfo("stock-$style-$dark")
   Theme.active = chosen
   val nightType = Theme.selectedAutoNightType
   for (id in listOf("paired_$style", "rust_auto")) {
    Controller.applyColorScheme(id, null, null, false)
    check(Controller.lastTheme === chosen && Controller.lastDark == dark)
    check(Theme.selectedAutoNightType == nightType && Theme.saves == 0)
    check(CherrygramAppearanceConfig.customFont == 4)
    Theme.active = Theme.ThemeInfo("imported", "local.attheme")
    Controller.applyColorScheme(id, null, null, false)
    check(Controller.lastTheme?.key == if (dark) "Dark Blue" else "Blue")
    check(Theme.selectedAutoNightType == nightType && Theme.saves == 0)
    Theme.active = chosen
   }
  }
  CherrygramAppearanceConfig.savePalette("paired_$style", 456 + style)
  Controller.clearCustomSchemeForStockTheme()
  restart(style)
  check(Controller.selectedPickerId().isEmpty())
  check(!Controller.hasCustomRustScheme() && !Controller.hasFixedRustScheme())
  check(Controller.resolveStartupDarkOverride() == -1)
  Controller.prepareForDayNightToggle()
  check(!CherrygramAppearanceConfig.paletteEnabled)
  val colors = SparseIntArray(999 + style)
  val before = InterfaceStyle.bridgeCalls
  Controller.applyActiveColorSchemeToSparseArray(colors)
  check(colors.value == 999 + style)
  if (style != 2) check(InterfaceStyle.bridgeCalls == before + 1 && InterfaceStyle.bridged == colors.value)
  check(CherrygramAppearanceConfig.customFont == 4)
  Controller.applyColorScheme("paired_$style", null, null, false)
  restart(style)
  check(Controller.selectedPickerId() == "paired_$style")
  check(CherrygramAppearanceConfig.effectiveCustomAccentArgb == 456 + style)
  Controller.applyActiveColorSchemeToSparseArray(colors)
  check(colors.value == 456 + style)
  Controller.applyColorScheme("rust_auto", null, null, false)
  check(Controller.hasCustomRustScheme() && !Controller.hasFixedRustScheme())
 }
 restart(3)
 CherrygramAppearanceConfig.savePalette("oled_black", 5)
 check(Controller.resolveStartupDarkOverride() == 1)
 Controller.clearCustomSchemeForStockTheme()
 restart(3)
 check(Controller.resolveStartupDarkOverride() == -1)
 check(CherrygramAppearanceConfig.colorSchemeId == "oled_black" && CherrygramAppearanceConfig.customAccentArgb == 5)
 println("PASS: production controller/preferences: styles × day/night × paired/Auto, theme identity, night policy, font, suspension/restart/restore and stock color bridge")
}
'''.replace('PREFS', prefs).replace('FONT\n', font + '\n').replace('SELECTED', selected).replace('METHODS', methods)

# Telegram and legacy shortcuts must reach the same native Appearance page.
appearance = (java / 'uz/unnarsx/cherrygram/preferences/AppearancePreferencesEntry.java').read_text()
theme = (java / 'org/telegram/ui/ThemeActivity.java').read_text()
picker = (java / 'me/s0nd3r/rustgram/core/RustThemePickerActivity.java').read_text()
assert 'new ThemeActivity(ThemeActivity.THEME_TYPE_BASIC)' in appearance
assert 'new RustThemePresetsRowCell(' in theme
assert 'rustPresetsRow = rowCount++' in theme
assert 'currentTheme.currentAccentId != accent.id || me.s0nd3r.rustgram.core.RustThemeController.hasCustomRustScheme()' in theme
assert 'extends ThemeActivity' in picker and 'super(THEME_TYPE_BASIC);' in picker
assert 'new RustThemePickerActivity' not in theme
assert 'showCustomFontDialog' not in appearance
basic = theme[theme.index('textSizeHeaderRow = rowCount++', theme.index('void updateRows')):]
basic = basic[:basic.index('bubbleRadiusInfoRow = rowCount++')]
ordered = ('textSizeHeaderRow', 'textSizeRow', 'bubbleRadiusHeaderRow', 'bubbleRadiusRow', 'backgroundRow',
           'changeUserColor', 'newThemeInfoRow', 'themeHeaderRow', 'rustPresetsRow', 'themeListRow2',
           'createNewThemeRow', 'themeInfoRow', 'appearanceHeaderRow', 'uiStyleRow', 'customFontRow')
assert basic.count('rustPresetsRow = rowCount++') == 1 and 'themeListRow = rowCount++' not in basic
assert 'appearanceHeaderRow = -1' in theme
assert 'headerCell.setText(getString(R.string.AP_Header_Appearance))' in theme
assert 'position == appearanceHeaderRow || position == textSizeHeaderRow' in theme
assert 'RustFontController.getFontTitle(CherrygramAppearanceConfig.INSTANCE.getCustomFont()), false)' in theme
assert 'private static final int endRadius = 24;' in theme
radius = theme[theme.index('private boolean radiusPending;'):theme.index('private boolean setFontSize(')]
theme_engine = (java / 'org/telegram/ui/ActionBar/Theme.java').read_text()
sample_size = theme_engine[theme_engine.index('private static int wallpaperSampleSize('):theme_engine.index('private static Bitmap loadWallpaperBitmap(')]
message = (java / 'org/telegram/ui/ActionBar/MessageDrawable.java').read_text()
outline = message[message.index('private int outlineBubble,'):message.index('public Path makePath()')]
assert 'ThemeHairline.onWallpaper(' in outline and 'calculateContrast(' not in outline
row_test = '''
import me.s0nd3r.rustgram.design.StylePalettes;
import me.s0nd3r.rustgram.design.ThemeHairline;
class PickerRows {
 int FIELDS, rowCount, editThemeRow = -1, themeAccentListRow = -1;
 boolean hasThemeAccents;
 static class Theme {
  static final int key_chat_wallpaper = 0, key_chat_wallpaper_gradient_to1 = 1,
    key_chat_wallpaper_gradient_to2 = 2, key_chat_wallpaper_gradient_to3 = 3;
  static class ThemeAccent { int id = 120; }
  static class ThemeInfo {
   boolean hasAccentColors() { return accent != null; }
   ThemeAccent getAccent(boolean create) { return accent; }
  }
  static ThemeAccent accent;
  static ThemeInfo getCurrentTheme() { return new ThemeInfo(); }
 }
 static class RustThemeController {
  static boolean custom;
  static boolean hasCustomRustScheme() { return custom; }
 }
 static class Strip { boolean divider; void setDrawDivider(boolean enabled) { divider = enabled; } }
 Strip themesHorizontalListCell = new Strip();
 void updateRows() { ROWS }
 void checkRows(boolean rust, boolean accent) {
  RustThemeController.custom = rust;
  Theme.accent = accent ? new Theme.ThemeAccent() : null;
  updateRows();
  boolean show = !rust && accent;
  if (hasThemeAccents != show || themesHorizontalListCell.divider != show ||
      themeAccentListRow != (show ? rustPresetsRow + 1 : -1) || editThemeRow != (show ? themeListRow2 + 1 : -1))
   throw new AssertionError("mixed stock and Rust controls");
  int next = 0;
  for (int index : new int[] {FIELDS}) {
   if (index != next++) throw new AssertionError("unexpected row " + index);
   if (show && (index == rustPresetsRow || index == themeListRow2)) next++;
  }
  if (next != rowCount) throw new AssertionError("unexpected extra rows");
 }
 static class SharedConfig { static int bubbleRadius = 17; }
 static class MessagesController {
  static int writes, stored;
  static MessagesController getGlobalMainSettings() { return new MessagesController(); }
  MessagesController edit() { return this; }
  MessagesController putInt(String key, int value) {
   if (!key.equals("bubbleRadius")) throw new AssertionError();
   stored = value; return this;
  }
  void apply() { writes++; }
 }
 static class AndroidUtilities {
  static Runnable task;
  static void cancelRunOnUIThread(Runnable r) { if (task == r) task = null; }
  static void runOnUIThread(Runnable r, int delay) {
   if (task != null || delay <= 0) throw new AssertionError();
   task = r;
  }
 }
 static class RecyclerView {
  static class ViewHolder { Object itemView; }
  ViewHolder findViewHolderForAdapterPosition(int i) { return null; }
 }
 static class ChatMessageCell { void invalidate() {} }
 static class TextSizeCell {
  static class Messages { ChatMessageCell[] getCells() { return new ChatMessageCell[0]; } void invalidate() {} }
  Messages messagesCell = new Messages();
 }
 static class BubbleRadiusCell { void requestLayout() {} void invalidate() {} }
 RecyclerView listView = new RecyclerView();
 void updateMenuItem() {}
 RADIUS
 void checkRadius() {
  for (int i = 0; i <= 24; i++) setBubbleRadius(i, false);
  if (MessagesController.writes != 0 || AndroidUtilities.task == null || SharedConfig.bubbleRadius != 24)
   throw new AssertionError("slider drag wrote to disk");
  setBubbleRadius(24, true);
  if (MessagesController.writes != 1 || MessagesController.stored != 24 || AndroidUtilities.task != null)
   throw new AssertionError("drag end lost its final value");
  setBubbleRadius(0, false);
  flushBubbleRadius(); flushBubbleRadius();
  if (MessagesController.writes != 2 || MessagesController.stored != 0) throw new AssertionError("pause flush");
 }
 final int[] wallpaperColors = new int[4];
 int getColor(int key) { return wallpaperColors[key]; }
 OUTLINE
 BITMAP_SAMPLE_SIZE
 void checkAnimatedWallpaper() {
  // AVD regression: one frame before the transition completes, the background is #fef5efef.
  for (int alpha = 0; alpha <= 255; alpha++) {
   wallpaperColors[0] = (alpha << 24) | 0xf5efef;
   int expected = alpha < 48 ? 0 : 0x15000000;
   if (resolveLiquidGlassHairlineColor(0xfff5efef) != expected ||
       resolveLiquidGlassHairlineColor(0xfff5efef) != expected ||
       resolveLiquidGlassHairlineColor(0xff000000) != 0)
    throw new AssertionError("wallpaper alpha " + alpha);
  }
  wallpaperColors[1] = 0xfe000000;
  if (resolveLiquidGlassHairlineColor(0xff000000) != 0x1effffff)
   throw new AssertionError("gradient transition did not update bubble outline");
  wallpaperColors[1] = 0;
  if (resolveLiquidGlassHairlineColor(0xff000000) != 0) throw new AssertionError("stale gradient");
 }
 static double linear(int channel) {
  double value = (channel & 255) / 255.0;
  return value <= .04045 ? value / 12.92 : Math.pow((value + .055) / 1.055, 2.4);
 }
 static double luminance(int color) {
  return .2126 * linear(color >>> 16) + .7152 * linear(color >>> 8) + .0722 * linear(color) + .05;
 }
 static void verifySelection(int outgoing, int accent, int background) {
  int ink = ThemeHairline.selectionMark(outgoing, accent, background);
  double ratio = luminance(ink) / luminance(background);
  if ((ink >>> 24) != 255 || Math.max(ratio, 1 / ratio) < 2.99999) {
   throw new AssertionError("Low contrast theme selection on " + Integer.toHexString(background));
  }
 }
 static void checkWallpaperSize() {
  long cap = 8_388_608L;
  if (wallpaperSampleSize(0, 800, cap) != 0 || wallpaperSampleSize(400, -1, cap) != 0
      || wallpaperSampleSize(1, 1, 0) != 0 || wallpaperSampleSize(1080, 2400, cap) != 1
      || wallpaperSampleSize(4097, 1, cap) != 2 || wallpaperSampleSize(1, 4097, cap) != 2
      || wallpaperSampleSize(4096, 2048, cap) != 1 || wallpaperSampleSize(4096, 2049, cap) != 2
      || wallpaperSampleSize(8191, 4097, cap) != 4 || wallpaperSampleSize(3, 3, 3) != 4
      || wallpaperSampleSize(Integer.MAX_VALUE, 1, cap) != 524288
      || wallpaperSampleSize(Integer.MAX_VALUE, Integer.MAX_VALUE, cap) != 1048576) {
   throw new AssertionError("Wallpaper texture size or pixel cap");
  }
 }
 static void checkContrast() {
  // Auto's peach outgoing bubble and pale canvas used to produce a nearly invisible selection ring.
  verifySelection(0xfffbe2cf, 0xffc75310, 0xfee5e6ea);
  if (ThemeHairline.selectionMark(0xff0067bd, 0xff000000, 0xfff7f7f7) != 0xff0067bd)
   throw new AssertionError("Readable native selection was replaced");
  int count = 0;
  for (int style = 1; style <= 3; style++) {
   for (var preset : StylePalettes.forStyle(style)) {
    for (boolean dark : new boolean[] {false, true}) {
     var c = preset.colors(dark);
     for (int color : new int[] {c.surface, c.container, c.incoming, c.outgoing, c.primary}) {
      verifySelection(c.outgoing, c.primary, color);
      verifySelection(0, 0, color);
      int line = ThemeHairline.between(color, color);
      if (line == 0 || (line >>> 24) > 32 || ThemeHairline.onWallpaper(color, 0, 0, 0, color) != line
          || ThemeHairline.between(color & 0xffffff, color) != 0) throw new AssertionError(preset.id);
     }
     count++;
    }
   }
  }
  if (count != 84 || ThemeHairline.between(0xffffffff, 0xff000000) != 0 ||
      ThemeHairline.between(0x40ffffff, 0xffeeeeee) == 0) throw new AssertionError("contrast gate");
 }
 public static void main(String[] args) {
  for (boolean rust : new boolean[]{true, false}) for (boolean accent : new boolean[]{true, false})
   new PickerRows().checkRows(rust, accent);
  new PickerRows().checkRadius();
  new PickerRows().checkAnimatedWallpaper();
  checkContrast();
  checkWallpaperSize();
  System.out.println("PASS: unified rows, coalesced radius writes, wallpaper texture caps, 256 alpha values and 84 palette variants");
 }
}
'''.replace('FIELDS', ', '.join(ordered)).replace('ROWS', basic).replace('RADIUS', radius).replace('OUTLINE', outline).replace('BITMAP_SAMPLE_SIZE', sample_size)

with tempfile.TemporaryDirectory(prefix='theme-actual-state-') as directory:
    root = Path(directory)
    (root / 'ThemeState.kt').write_text(source)
    (root / 'Context.kt').write_text('package android.content\nobject Context { const val MODE_PRIVATE = 0 }')
    (root / 'Dialogs.kt').write_text('package org.telegram.ui\nobject DialogsActivity { var switchingTheme = false }')
    subprocess.run([args.kotlinc, *root.glob('*.kt'), '-no-stdlib', '-no-reflect', '-nowarn',
                    '-classpath', args.stdlib, '-jvm-target', '17', '-d', root / 'test.jar'], check=True)
    subprocess.run(['java', '-cp', f'{root}/test.jar:{args.stdlib}', 'ThemeStateKt'], check=True)
    (root / 'PickerRows.java').write_text(row_test)
    design = java / 'me/s0nd3r/rustgram/design'
    subprocess.run(['javac', '-d', root, root / 'PickerRows.java', design / 'StylePalettes.java',
                    design / 'ThemeHairline.java'], check=True)
    subprocess.run(['java', '-cp', root, 'PickerRows'], check=True)
print('PASS: native appearance navigation and legacy shortcuts')
