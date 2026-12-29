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
style = (java / 'me/s0nd3r/rustgram/design/InterfaceStyle.kt').read_text()
config = (java / 'uz/unnarsx/cherrygram/core/configs/CherrygramAppearanceConfig.kt').read_text()


def method(source, signature):
    start = source.index(signature)
    opening = source.index('{', start)
    depth, end = 1, opening + 1
    while depth:
        depth += (source[end] == '{') - (source[end] == '}')
        end += 1
    return source[start:end]


mapping = method(style, 'private fun mapPalette(')
material = mapping[mapping.index('val base ='):mapping.index('val mi by lazy')]
assert 'effectiveCustomAccentArgb' not in method(controller, 'fun getAutoPickerItem()')
font_start = '    @Volatile private var cachedCustomFont' if '    @Volatile private var cachedCustomFont' in config else '    var customFont:'
prefs = config[config.index('    private val paletteStyle'):config.index(font_start)]
font = config[config.index(font_start):config.index('    var emojiPack')]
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
  const val UI_STYLE_DEFAULT = 0; const val UI_STYLE_MIUIX = 1
  const val UI_STYLE_AIOS = 2; const val UI_STYLE_MATERIAL3 = 3
 }
 PREFS
 FONT
}
lateinit var CherrygramAppearanceConfig: Settings
object RustFontController { const val FONT_DEFAULT = 0; const val FONT_UNBOUNDED = 6 }
object Appearance {
 const val UI_STYLE_DEFAULT = 0; const val UI_STYLE_MIUIX = 1
 const val UI_STYLE_AIOS = 2; const val UI_STYLE_MATERIAL3 = 3
}
object ColorUtils {
 fun blendARGB(color1: Int, color2: Int, ratio: Float): Int {
  val inverseRatio = 1f - ratio
  val a = ((color1 ushr 24 and 0xff) * inverseRatio + (color2 ushr 24 and 0xff) * ratio).toInt()
  val r = ((color1 ushr 16 and 0xff) * inverseRatio + (color2 ushr 16 and 0xff) * ratio).toInt()
  val g = ((color1 ushr 8 and 0xff) * inverseRatio + (color2 ushr 8 and 0xff) * ratio).toInt()
  val b = ((color1 and 0xff) * inverseRatio + (color2 and 0xff) * ratio).toInt()
  return (a shl 24) or (r shl 16) or (g shl 8) or b
 }
}
data class Color(val value: Int) {
 constructor(value: Long) : this(value.toInt())
 companion object { val White = Color(0xffffff) }
 fun readableOn(background: Color) = this
 fun toArgb() = value
}
data class Roles(val surface: Int)
data class Scheme(val surfaceContainerLow: Color, val primary: Color,
                  val onPrimary: Color = Color.White, val surfaceTint: Color = primary,
                  val surfaceContainerHigh: Color = surfaceContainerLow,
                  val surfaceContainerLowest: Color = surfaceContainerLow,
                  val surfaceContainerHighest: Color = surfaceContainerLow,
                  val primaryContainer: Color = primary,
                  val onPrimaryContainer: Color = onPrimary,
                  val secondary: Color = primary,
                  val secondaryContainer: Color = surfaceContainerLow,
                  val onSecondaryContainer: Color = onPrimary,
                  val inversePrimary: Color = primary)
object InterfaceStyle {
 fun current() = CherrygramAppearanceConfig.uiStyle
 fun materialColors(context: Context?, dark: Boolean, dynamic: Boolean): Scheme {
  check(dynamic)
  return Scheme(Color(if (dark) 101 else 100), Color(200))
 }
 fun materialPalette(roles: Roles, dark: Boolean) = Scheme(Color(roles.surface), Color(201))
 private fun automaticMiuix(dark: Boolean, accent: Int = 0) = Scheme(
  Color(if (dark) 101 else 100), Color(if (accent != 0) accent else 200)
 )
 fun mapped(dark: Boolean, accent: Int, roles: Roles? = null): Scheme {
  val style = current()
  MATERIAL_MAPPING
  return requireNotNull(scheme)
 }
 fun isModern() = current() == 3
 var bridgeCalls = 0
 var autoCalls = 0
 var pairedCalls = 0
 var bridged = 0
 fun useCustomColors(colors: SparseIntArray, dark: Boolean) { bridgeCalls++; bridged = colors.value }
 fun applyColors(colors: SparseIntArray, dark: Boolean, accent: Int = 0) {
  autoCalls++; colors.value = mapped(dark, accent).primary.value
 }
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
 const val UI_STYLE_DEFAULT = 0; const val UI_STYLE_MIUIX = 1
 const val UI_STYLE_AIOS = 2; const val UI_STYLE_MATERIAL3 = 3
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
 val disk = mutableMapOf<String, Any>("RG_CustomFont_v3" to 4)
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
 for (dark in listOf(false, true)) {
  Theme.dark = dark
  val table = SparseIntArray(0)
  val before = Controller.nativeCalls
  val auto = InterfaceStyle.mapped(dark, 0)
  val custom = InterfaceStyle.mapped(dark, 411)
  check(custom.surfaceContainerLow == auto.surfaceContainerLow && custom.primary == Color(411))
  check(custom.surfaceTint == custom.primary && auto.primary == Color(200))
  check(InterfaceStyle.mapped(dark, 412, Roles(310)).surfaceContainerLow == Color(310))
  for (accent in listOf(0, 411, 0)) {
   CherrygramAppearanceConfig.savePalette("rust_auto", accent)
   Controller.applyActiveColorSchemeToSparseArray(table)
   check(table.value == if (accent == 0) 200 else accent)
   check(Controller.nativeCalls == before)
  }
 }
 CherrygramAppearanceConfig.savePalette("oled_black", 5)
 check(Controller.resolveStartupDarkOverride() == 1)
 Controller.clearCustomSchemeForStockTheme()
 restart(3)
 check(Controller.resolveStartupDarkOverride() == -1)
 check(CherrygramAppearanceConfig.colorSchemeId == "oled_black" && CherrygramAppearanceConfig.customAccentArgb == 5)
 println("PASS: production controller/preferences: styles × day/night × paired/Auto, theme identity, night policy, font, suspension/restart/restore and stock color bridge")
}
'''.replace('PREFS', prefs).replace('FONT\n', font + '\n').replace('SELECTED', selected).replace('METHODS', methods)
source = source.replace('MATERIAL_MAPPING', material)

# Telegram and legacy shortcuts must reach the same native Appearance page.
appearance = (java / 'uz/unnarsx/cherrygram/preferences/AppearancePreferencesEntry.java').read_text()
theme = (java / 'org/telegram/ui/ThemeActivity.java').read_text()
picker = (java / 'me/s0nd3r/rustgram/core/RustThemePickerActivity.java').read_text()
assert 'new ThemeActivity(ThemeActivity.THEME_TYPE_BASIC)' in appearance
assert 'RustThemePresetsRowCell' not in theme
assert 'rustPresetsRow' not in theme
assert 'themeListRow2 = rowCount++' in theme
assert 'new DefaultThemesPreviewCell(mContext, ThemeActivity.this, currentType, defaultThemes, darkThemes,' in ' '.join(theme.split())
assert 'currentTheme.currentAccentId != accent.id || me.s0nd3r.rustgram.core.RustThemeController.hasCustomRustScheme()' in theme
assert 'extends ThemeActivity' in picker and 'super(THEME_TYPE_BASIC);' in picker
assert 'new RustThemePickerActivity' not in theme
assert 'showCustomFontDialog' not in appearance
basic = theme[theme.index('textSizeHeaderRow = rowCount++', theme.index('void updateRows')):]
basic = basic[:basic.index('bubbleRadiusInfoRow = rowCount++')]
ordered = ('textSizeHeaderRow', 'textSizeRow', 'bubbleRadiusHeaderRow', 'bubbleRadiusRow', 'backgroundRow',
           'changeUserColor', 'newThemeInfoRow', 'themeHeaderRow', 'themeListRow2',
           'createNewThemeRow', 'themeInfoRow', 'appearanceHeaderRow', 'uiStyleRow', 'customFontRow')
assert basic.count('themeListRow2 = rowCount++') == 1 and 'themeListRow = rowCount++' not in basic
assert 'appearanceHeaderRow = -1' in theme
assert 'headerCell.setText(getString(R.string.AP_Header_Appearance))' in theme
assert 'position == appearanceHeaderRow || position == textSizeHeaderRow' in theme
assert 'RustFontController.getFontTitle(CherrygramAppearanceConfig.INSTANCE.getCustomFont()), false)' in theme
assert 'private static final int endRadius = 24;' in theme
radius = theme[theme.index('private boolean radiusPending;'):theme.index('private void updateRows(')]
slider = method(theme, 'private abstract class MessageSizeCell ')
for lifecycle in ('onPause', 'onFragmentDestroy'):
    assert 'flushMessageSizes();' in method(theme, 'public void ' + lifecycle + '()')
for cell in ('TextSizeCell', 'BubbleRadiusCell'):
    assert 'updateValue(stop);' in method(method(theme, 'private class ' + cell + ' '), 'public void onSeekBarDrag(')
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
  static int refreshes;
  static void createCommonMessageResources() { refreshes++; }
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
      themeAccentListRow != (show ? themeListRow2 + 1 : -1) || editThemeRow != (show ? themeListRow2 + 2 : -1))
   throw new AssertionError("mixed stock and Rust controls");
  int next = 0;
  for (int index : new int[] {FIELDS}) {
   if (index != next++) throw new AssertionError("unexpected row " + index);
   if (show && index == themeListRow2) next += 2;
  }
  if (next != rowCount) throw new AssertionError("unexpected extra rows");
 }
 static class SharedConfig {
  static int bubbleRadius = 17, fontSize = 16;
  static boolean fontSizeIsDefault = true;
 }
 static class SharedPreferences {
  static class Editor {
   Editor putInt(String key, int value) {
    if (key.equals("bubbleRadius")) MessagesController.radius = value;
    else if (key.equals("fons_size")) MessagesController.font = value;
    else throw new AssertionError(key);
    return this;
   }
   Editor remove(String key) {
    if (!key.equals("fons_size")) throw new AssertionError(key);
    MessagesController.font = null;
    return this;
   }
   void apply() { MessagesController.writes++; }
  }
 }
 static class MessagesController {
  static int writes, radius;
  static Integer font;
  static MessagesController getGlobalMainSettings() { return new MessagesController(); }
  SharedPreferences.Editor edit() { return new SharedPreferences.Editor(); }
 }
 static class AndroidUtilities {
  static boolean tablet, fold;
  static boolean isTablet() { return tablet; }
  static boolean isFold() { return fold; }
 }
 static class ChatMessageCell {
  int invalidations, resets, layouts;
  ChatMessageCell getMessageObject() { return this; }
  void resetLayout() { resets++; }
  void requestLayout() { layouts++; }
  void invalidate() { invalidations++; }
 }
 static class View {
  int invalidations;
  float progress = -1;
  void setProgress(float value) { progress = value; }
  void invalidate() { invalidations++; }
 }
 abstract class MessageSizeCell extends View {
  int min, max, displayedValue = Integer.MIN_VALUE;
  String label;
  View sizeBar = new View();
  MessageSizeCell(int min, int max) { this.min = min; this.max = max; }
  abstract int currentValue();
  VALUE_FOR
  UPDATE_VALUE
  PRESSED
 }
 class TextSizeCell extends MessageSizeCell {
  class Messages {
   ChatMessageCell[] cells = {new ChatMessageCell(), new ChatMessageCell()};
   ChatMessageCell[] getCells() { return cells; }
   void invalidate() { throw new AssertionError("wallpaper invalidated"); }
  }
  Messages messagesCell = new Messages();
  TextSizeCell() { super(12, 30); }
  int currentValue() { return SharedConfig.fontSize; }
  FONT_DRAG
 }
 class BubbleRadiusCell extends MessageSizeCell {
  BubbleRadiusCell() { super(0, 24); }
  int currentValue() { return SharedConfig.bubbleRadius; }
  BUBBLE_DRAG
 }
 class RecyclerView {
  class ViewHolder {
   View itemView;
   ViewHolder(View view) { itemView = view; }
  }
  ViewHolder findViewHolderForAdapterPosition(int i) {
   if (i == textSizeRow) return previewVisible ? new ViewHolder(textCell) : null;
   if (i == bubbleRadiusRow) return new ViewHolder(bubbleCell);
   throw new AssertionError("unexpected lookup: " + i);
  }
 }
 RecyclerView listView = new RecyclerView();
 TextSizeCell textCell = new TextSizeCell();
 BubbleRadiusCell bubbleCell = new BubbleRadiusCell();
 boolean previewVisible = true;
 int menuUpdates;
 void updateMenuItem() { menuUpdates++; }
 RADIUS
 void checkRadius() {
  textSizeRow = 1;
  bubbleRadiusRow = 3;
  for (int i = 0; i <= 24; i++) {
   bubbleCell.onSeekBarDrag(false, i / 24f);
   bubbleCell.onSeekBarDrag(false, i / 24f);
   if (!Integer.toString(i).equals(bubbleCell.label)) throw new AssertionError("stale radius label");
  }
  if (MessagesController.writes != 0 || !radiusPending || SharedConfig.bubbleRadius != 24 ||
      menuUpdates != 3 || bubbleCell.invalidations != 25 || bubbleCell.sizeBar.progress != -1)
   throw new AssertionError("drag wrote, changed the menu, snapped or redrew a repeated step");
  bubbleCell.onSeekBarDrag(true, 0.991f);
  bubbleCell.onSeekBarPressed(false);
  if (MessagesController.writes != 1 || MessagesController.radius != 24 || bubbleCell.sizeBar.progress != 1)
   throw new AssertionError("drag end lost its final value");
  for (ChatMessageCell message : textCell.messagesCell.cells) {
   if (message.invalidations != 25 || message.resets != 0 || message.layouts != 0)
    throw new AssertionError("radius must repaint each message once, without layout");
  }
  previewVisible = false;
  bubbleCell.onSeekBarDrag(false, -0.2f);
  bubbleCell.onSeekBarPressed(false);
  flushMessageSizes();
  if (MessagesController.writes != 2 || MessagesController.radius != 0 || bubbleCell.sizeBar.progress != 0)
   throw new AssertionError("cancel with offscreen preview");
  previewVisible = true;
  for (int i = 12; i <= 30; i++) {
   textCell.onSeekBarDrag(false, (i - 12) / 18f);
   textCell.onSeekBarDrag(false, (i - 12) / 18f);
  }
  if (MessagesController.writes != 2 || Theme.refreshes != 19 || textCell.invalidations != 19 || menuUpdates != 6)
   throw new AssertionError("font slider did duplicate work");
  for (ChatMessageCell message : textCell.messagesCell.cells) {
   if (message.invalidations != 25 || message.resets != 19 || message.layouts != 19)
    throw new AssertionError("font preview did not reflow once per step");
  }
  flushMessageSizes();
  flushMessageSizes();
  if (MessagesController.writes != 3 || MessagesController.font != 30 || SharedConfig.fontSizeIsDefault)
   throw new AssertionError("pause flush");
  AndroidUtilities.tablet = AndroidUtilities.fold = true;
  resetMessageSizes();
  if (MessagesController.writes != 4 || MessagesController.font != null || !SharedConfig.fontSizeIsDefault ||
      MessagesController.radius != 17 || !"17".equals(bubbleCell.label) || !"16".equals(textCell.label) ||
      textCell.sizeBar.progress != 4f/18 || bubbleCell.sizeBar.progress != 17f/24)
   throw new AssertionError("reset defaults on foldable, including both thumbs");
  resetMessageSizes();
  if (MessagesController.writes != 4) throw new AssertionError("idempotent reset");
  AndroidUtilities.fold = false;
  textCell.onSeekBarDrag(true, 1.2f);
  if (MessagesController.font != 30 || textCell.sizeBar.progress != 1) throw new AssertionError("font upper bound");
  resetMessageSizes();
  if (SharedConfig.fontSize != 18 || !SharedConfig.fontSizeIsDefault) throw new AssertionError("tablet default");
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
 static double contrast(int foreground, int background) {
  double ratio = luminance(foreground) / luminance(background);
  return Math.max(ratio, 1 / ratio);
 }
 static void verifyBubble(int fill, int background, int accent, int preferred) {
  int ink = ThemeHairline.readableText(preferred, fill);
  int link = ThemeHairline.readableText(accent, fill);
  int selected = ThemeHairline.selectedBubble(fill, accent, ink);
  if ((ink >>> 24) != 255 || (link >>> 24) != 255 || (selected >>> 24) != 255
      || contrast(ink, fill) < 4.49999 || contrast(link, fill) < 4.49999 || contrast(ink, selected) < 4.49999)
   throw new AssertionError("Unreadable bubble " + Integer.toHexString(fill));
  if (contrast(preferred, fill) >= 4.50001 && ink != preferred)
   throw new AssertionError("Already legible text was changed");
  verifyOutline(fill, background);
 }
 static void verifyOutline(int fill, int background) {
  int expected = contrast(fill, background) >= 1.25 ? 0 : luminance(background) < .42 ? 0x1effffff : 0x15000000;
  if (ThemeHairline.between(fill, background) != expected
      || ThemeHairline.onWallpaper(fill, 0, 0, 0, background) != expected)
   throw new AssertionError("Incorrect surface/gradient outline on " + Integer.toHexString(background));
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
     verifyBubble(c.incoming, c.background, c.primary, c.onIncoming);
     verifyBubble(c.outgoing, c.background, c.primary, c.onOutgoing);
     verifyOutline(c.surface, c.background);
     verifyOutline(c.container, c.background);
     verifyOutline(c.selected, c.container);
     verifyOutline(c.primary, c.surface);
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
  for (int gray = 0; gray <= 255; gray++) {
   int color = 0xff000000 | gray * 0x010101;
   verifyBubble(color, 0xff8b8b8b, 0xff777777, color);
   int ink = ThemeHairline.readableText(gray << 24 | 0xffffff, color);
   if ((ink >>> 24) != 255 || contrast(ink, color) < 4.49999) throw new AssertionError("alpha=" + gray);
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
  System.out.println("PASS: unified rows, live sliders, coalesced writes and reset, wallpaper texture caps, 256 alpha values and 84 palette variants");
 }
}
'''.replace('FIELDS', ', '.join(ordered)).replace('ROWS', basic).replace('RADIUS', radius).replace('OUTLINE', outline).replace('BITMAP_SAMPLE_SIZE', sample_size)
row_test = (row_test.replace('VALUE_FOR', method(slider, 'final int valueFor('))
            .replace('UPDATE_VALUE', method(slider, 'final void updateValue('))
            .replace('PRESSED', method(slider, 'public void onSeekBarPressed('))
            .replace('FONT_DRAG', method(method(theme, 'private class TextSizeCell '), 'public void onSeekBarDrag('))
            .replace('BUBBLE_DRAG', method(method(theme, 'private class BubbleRadiusCell '), 'public void onSeekBarDrag(')))

# The preview, wallpaper lookup and background sync must all resolve the same variant.
cloud_methods = '\n'.join(method(theme_engine, signature) for signature in (
    'public static TLRPC.ThemeSettings getThemeSettings(', 'public static String getBaseThemeKey(',
    'public static int getWallpaperColor(', 'private static long wallpaperOverride(',
    'public static boolean accentEquals(', 'public static void fillAccentValues(',
    'private static boolean updateAccentValues(', 'public static void applyPreviousTheme('))
launch = (java / 'org/telegram/ui/LaunchActivity.java').read_text()
assert launch.count('wallPaper = parseWallpaperLink(data, ') == 2
links = (java / 'org/telegram/ui/LinkManager.java').read_text()
web_app = method(links, 'public static boolean isWebAppLink(')
for route in ('bg', 'addtheme'):
    assert f'case "{route}":' in web_app
    assert f'isThemeRoute(url, "{route}")' in launch
cloud_methods += '\n' + method(launch, 'private static boolean isThemeRoute(')
cloud_methods += '\n' + method(launch, 'private static TLRPC.TL_wallPaper parseWallpaperLink(')
cloud_test = '''
import java.util.*;
class ThemeCloud {
 static class Uri extends HashMap<String, String> { String getQueryParameter(String key) { return get(key); } }
 static class TLRPC {
  static class TL_theme { List<ThemeSettings> settings = new ArrayList<>(); }
  static class TL_baseThemeClassic {} static class TL_baseThemeDay {} static class TL_baseThemeArctic {}
  static class TL_baseThemeNight {} static class TL_baseThemeTinted {}
  static class ThemeSettings {
   Object base_theme; int accent_color, outbox_accent_color; boolean message_colors_animated;
   List<Integer> message_colors = new ArrayList<>(); WallPaper wallpaper;
   ThemeSettings(Object base) { base_theme = base; }
  }
  static class WallPaper { String slug; boolean pattern; WallPaperSettings settings; }
  static class TL_wallPaperNoFile extends WallPaper {}
  static class TL_wallPaper extends WallPaper {}
  static class TL_wallPaperSettings extends WallPaperSettings {}
  static class WallPaperSettings {
   int flags, background_color, second_background_color, third_background_color, fourth_background_color;
   int intensity, rotation; boolean motion, blur;
  }
 }
 static class ThemeInfo {
  String name; boolean dark; Object themeAccents = new Object();
  ThemeInfo(String name, boolean dark) { this.name = name; this.dark = dark; }
  String getKey() { return name; } boolean isDark() { return dark; }
 }
 static class ThemeAccent {
  int accentColor, accentColor2, myMessagesAccentColor, myMessagesGradientAccentColor1,
      myMessagesGradientAccentColor2, myMessagesGradientAccentColor3, backgroundRotation = 45;
  boolean myMessagesAnimated, patternMotion; float patternIntensity; String patternSlug = "";
  long backgroundOverrideColor, backgroundGradientOverrideColor1, backgroundGradientOverrideColor2, backgroundGradientOverrideColor3;
  TLRPC.WallPaper pattern;
 }
 static class AndroidUtilities { static int getWallpaperRotation(int value, boolean reverse) { return value + 45; } }
 static class TextUtils { static boolean equals(String a, String b) { return Objects.equals(a,b); } }
 static Map<String,ThemeInfo> catalog = new HashMap<>(); static ThemeInfo active;
 static ThemeInfo getActiveTheme() { return active; } static ThemeInfo getTheme(String key) { return catalog.get(key); }
 static ThemeInfo previousTheme, currentTheme, currentNightTheme;
 static boolean hasPreviousTheme, isApplyingAccent, isInNigthMode; static int restores;
 static void applyTheme(ThemeInfo info, boolean save, boolean remove, boolean night) {
  if (save || remove || night != isInNigthMode) throw new AssertionError();
  currentTheme = info; restores++;
 }
 static void checkAutoNightThemeConditions() {}
 METHODS
 static void require(boolean value) { if (!value) throw new AssertionError(); }
 public static void main(String[] args) {
  ThemeInfo night = new ThemeInfo("Night", true), day = new ThemeInfo("Day", false);
  catalog.put("Night", night); catalog.put("Day", day); catalog.put("Dark Blue", new ThemeInfo("Dark Blue", true));
  var theme = new TLRPC.TL_theme(); var light = new TLRPC.ThemeSettings(new TLRPC.TL_baseThemeDay());
  var dark = new TLRPC.ThemeSettings(new TLRPC.TL_baseThemeNight());
  var tinted = new TLRPC.ThemeSettings(new TLRPC.TL_baseThemeTinted());
  theme.settings.add(new TLRPC.ThemeSettings(new Object())); theme.settings.add(light);
  theme.settings.add(tinted); theme.settings.add(dark); active = night;
  currentTheme = night; previousTheme = day; hasPreviousTheme = isApplyingAccent = true;
  applyPreviousTheme();
  require(currentTheme == day && restores == 1 && previousTheme == null && !hasPreviousTheme && !isApplyingAccent);
  previousTheme = day; isApplyingAccent = true; applyPreviousTheme();
  require(restores == 1 && !isApplyingAccent);
  previousTheme = day; currentNightTheme = night; isInNigthMode = true; applyPreviousTheme();
  require(currentTheme == night && restores == 2 && previousTheme == null);
  require(getThemeSettings(null, null) == null && getThemeSettings(theme, null) == dark);
  require(getThemeSettings(theme, day) == light);
  active = new ThemeInfo("Custom", true); require(getThemeSettings(theme, null) == tinted);
  theme.settings.remove(tinted); theme.settings.remove(dark);
  require(getThemeSettings(theme, null) == light && getThemeSettings(theme, night) == null);
  day.themeAccents = null; require(getThemeSettings(theme, null) == null);
  ThemeAccent accent = new ThemeAccent(); dark.accent_color = 12;
  dark.message_colors.addAll(List.of(0xffaa55, 0xffaa55, 1, 2));
  require(!accentEquals(accent, dark) && accent.accentColor == 0);
  fillAccentValues(accent, dark);
  require(accentEquals(accent, dark) && accent.myMessagesGradientAccentColor1 == 0);
  dark.wallpaper = new TLRPC.WallPaper(); dark.wallpaper.slug = "midnight"; dark.wallpaper.pattern = true;
  var bg = dark.wallpaper.settings = new TLRPC.WallPaperSettings();
  bg.intensity = -50; bg.rotation = 90; bg.background_color = 0x123456; bg.fourth_background_color = 0x444444;
  for (int flags = 0; flags < 128; flags += 16) {
   bg.flags = flags; bg.motion = !bg.motion;
   require(updateAccentValues(accent, dark, true) && !updateAccentValues(accent, dark, true));
   require(accent.backgroundGradientOverrideColor1 == ((flags & 16) == 0 ? 0 : 0x100000000L));
   require(accent.backgroundGradientOverrideColor2 == ((flags & 32) == 0 ? 0 : 0x100000000L));
   require(accent.patternIntensity == -0.5f && accent.patternMotion == bg.motion && accent.backgroundRotation == 135);
  }
  accent.pattern = dark.wallpaper; dark.wallpaper = null; fillAccentValues(accent, dark);
  require(accentEquals(accent, dark) && accent.pattern == null && accent.patternSlug.isEmpty());
  require(accent.backgroundOverrideColor == 0 && accent.backgroundGradientOverrideColor3 == 0);
  for (String route : List.of("addtheme", "bg")) {
   for (String prefix : List.of("tg:", "tg://")) {
    require(isThemeRoute(prefix + route + "?slug=name", route));
    require(isThemeRoute(prefix + route.toUpperCase(Locale.ROOT) + "/?slug=name", route));
    require(!isThemeRoute(prefix + route + "_other?slug=other", route));
    require(!isThemeRoute(prefix + route + "/other?slug=other", route));
    require(!isThemeRoute(prefix + route, route));
   }
  }
  Uri link = new Uri(); require(parseWallpaperLink(link, null) == null);
  link.put("rotation", "-90");
  String stops = "112233~aabbcc~334455~ffeedd";
  var web = parseWallpaperLink(link, stops + "/");
  link.put("gradient", stops); var tg = parseWallpaperLink(link, null);
  for (var wallpaper : List.of(web, tg)) {
   var settings = wallpaper.settings;
   require(wallpaper.slug == null && settings.rotation == 270 && settings.background_color == 0xff112233);
   require(settings.second_background_color == 0xffaabbcc && settings.third_background_color == 0xff334455);
   require(settings.fourth_background_color == 0xffffeedd);
  }
  link.put("gradient", "112233-44556X"); require(parseWallpaperLink(link, null) == null);
  link.clear(); link.put("color", "000000");
  require(parseWallpaperLink(link, null).settings.background_color == 0xff000000);
  link.put("slug", "pattern-A_11"); require(parseWallpaperLink(link, null) == null);
  link.remove("color"); require(parseWallpaperLink(link, null).settings.intensity == 50);
  link.put("bg_color", "010101-ff1234"); link.put("mode", "blur+motion"); link.put("intensity", "-80");
  var pattern = parseWallpaperLink(link, null);
  require(pattern.slug.equals("pattern-A_11") && pattern.settings.second_background_color == 0xffff1234);
  require(pattern.settings.intensity == -80 && pattern.settings.blur && pattern.settings.motion);
  link.put("bg_color", "bad"); require(parseWallpaperLink(link, null) == null);
  System.out.println("PASS: theme variants, stable resync, pattern removal, web and tg wallpaper links");
 }
}
'''.replace('METHODS', cloud_methods)

# Exercise the actual copy, commit and cancellation branches on a private directory.
preview_activity = (java / 'org/telegram/ui/ThemePreviewActivity.java').read_text()
back_methods = '\n'.join(method(preview_activity, signature) for signature in (
    'public boolean onBackPressed(boolean invoked)', 'private void restorePreview('))
installer = '\n'.join(method(theme_engine, signature) for signature in (
    'private static ThemeInfo prepareThemeInstall(', 'private static ThemeInfo commitThemeInstall(',
    'public static void installThemePreview(')).replace('me.s0nd3r.rustgram.core.', '')
sync_methods = '\n'.join(method(theme_engine, signature) for signature in (
    'public void fetchThemeDocument(', 'private void cancelThemeDocument(', 'private void loadThemeDocument(',
    'private final class ThemeDownload {')).replace('me.s0nd3r.rustgram.core.', '')
install_test = '''
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
class ThemeInstall {
 static File dir, source;
 static Runnable onUi;
 static boolean truncate;
 static int applyThemeGeneration, saves, invalidations, clears;
 static ThemeInfo currentTheme, previousTheme, result;
 static ArrayList<ThemeInfo> themes = new ArrayList<>(), otherThemes = new ArrayList<>();
 static HashMap<String, ThemeInfo> themesDict = new HashMap<>();
 static class TLRPC {
  static class Document { long id = 2, size = 3; }
  static class TL_documentEmpty extends Document {}
  static class TL_theme { long id = 314; String title = "Blue"; Document document = new Document(); }
 }
 static class ThemeInfo {
  String pathToFile, name, preparedWallpaperLink; boolean loaded, isDark; int account; Integer preparedColors;
  TLRPC.TL_theme info;
  ThemeDownload pendingDocument;
  int preview;
  void copyPreviewFrom(ThemeInfo staged) { preview = staged.preview; }
  SYNC_METHODS
  String getKey() { return info == null ? name : "remote" + info.id; }
 }
 static class Base {
  boolean overlay;
  public boolean onBackPressed(boolean invoked) { return !overlay; }
 }
 static class Preview extends Base {
  boolean deleteOnCancel, unsaved, background;
  Object accent;
  ThemeInfo applyingTheme = currentTheme;
  boolean isSwipeBackEnabled(Object event) { return background; }
  boolean checkDiscard(boolean invoked) { return !unsaved; }
  void cancelThemeApply(boolean back) { restorePreview(); }
  BACK_METHODS
 }
 static class Theme {
  static int restores, rollbacks;
  static ThemeInfo getPreviousTheme() { return previousTheme; }
  static ThemeInfo getActiveTheme() { return currentTheme; }
  static boolean isThemeInstalled(ThemeInfo item) { return themes.contains(item); }
  static void applyPreviousTheme() { restores++; currentTheme = previousTheme; previousTheme = null; }
  static void saveThemeAccents(ThemeInfo item, boolean save, boolean remove, boolean index, boolean upload) {
   if (save || index || upload || !remove) throw new AssertionError();
   rollbacks++;
  }
 }
 static void checkPreviewBack() {
  ThemeInfo original = previousTheme = new ThemeInfo(), file = currentTheme = new ThemeInfo();
  Preview page = new Preview();
  if (page.onBackPressed(false) || currentTheme != file || previousTheme != original)
   throw new AssertionError("predictive back probe dismissed a live preview");
  page.overlay = true;
  if (page.onBackPressed(true) || currentTheme != file) throw new AssertionError("overlay dismissed the preview");
  page.overlay = false; page.unsaved = true;
  if (page.onBackPressed(true) || currentTheme != file) throw new AssertionError("discard was bypassed");
  page.unsaved = false;
  if (!page.onBackPressed(true) || currentTheme != original) throw new AssertionError("preview was not dismissed");
  page.restorePreview();
  previousTheme = original; currentTheme = new ThemeInfo();
  page.restorePreview();
  if (Theme.restores != 1 || previousTheme != original) throw new AssertionError("stale preview changed a newer one");
  Preview replacement = new Preview();
  replacement.accent = new Object(); replacement.deleteOnCancel = true;
  replacement.restorePreview(); replacement.restorePreview();
  if (Theme.restores != 2 || Theme.rollbacks != 1) throw new AssertionError("wrong temporary accent rollback count");
  page.background = true;
  if (!page.onBackPressed(false)) throw new AssertionError("wallpaper slide disabled");
 }
 static int requests, refreshes, switches, callbacks, wallpapers, cancellations;
 static ThemeInfo currentNightTheme;
 static Runnable onWallpaper;
 static Utilities.Callback<File> downloaded;
 static class RustThemeRequest {
  RustThemeRequest(int owner) { if (owner != 2) throw new AssertionError(); }
  void downloadTheme(TLRPC.Document document, Utilities.Callback<File> done) { requests++; downloaded = done; }
  void prepareWallpaper(ThemeInfo theme, Runnable done) { wallpapers++; onWallpaper = done; }
  void cancel() { cancellations++; }
 }
 static class NotificationCenter {
  static int themeListUpdated = 1;
  static NotificationCenter getGlobalInstance() { return new NotificationCenter(); }
  void postNotificationName(int id) { refreshes++; }
 }
 static void switchThemeWithReveal(ThemeInfo info, boolean night, int accent, Object view) { switches++; }
 static class Utilities {
  interface Callback<T> { void run(T value); }
  static Utilities themeQueue = new Utilities();
  void postRunnable(Runnable task) { task.run(); }
 }
 static class UserConfig { static int selectedAccount = 2; }
 static class ApplicationLoader { static File getFilesDirFixed() { return dir; } }
 static class RustIosThemeBridge {
  static String normalizeThemeName(String title) { return title; }
 }
 static class RustThemeController {
  static void clearCustomSchemeForStockTheme() { clears++; }
  static boolean hasCustomRustScheme() { return false; }
 }
 static class RustThemePreview { static void invalidate(ThemeInfo info) { invalidations++; } }
 static class FileLog { static void e(Exception e) { throw new AssertionError(e); } }
 static class AndroidUtilities {
  static void runOnUIThread(Runnable task) { onUi = task; }
  static boolean copyFile(File src, File dst) throws Exception {
   Files.write(dst.toPath(), truncate ? new byte[]{1} : Files.readAllBytes(src.toPath()));
   return true;
  }
 }
 static ThemeInfo fillThemeValues(File file, String name, TLRPC.TL_theme remote) throws Exception {
  byte first = Files.readAllBytes(file.toPath())[0];
  if (first == 0) return null;
  ThemeInfo info = new ThemeInfo();
  info.pathToFile = file.getAbsolutePath(); info.name = name; info.info = remote;
  info.preparedColors = (int) first; info.preview = first; info.isDark = first == 3;
  return info;
 }
 static void sortThemes() {}
 static void saveOtherThemes(boolean full) { saves++; }
 static void clearPreviousTheme() { previousTheme = null; }
 static void applyTheme(ThemeInfo info, boolean save, boolean reset, boolean night) { currentTheme = info; applyThemeGeneration++; }
 INSTALLER
 static void start(int color, boolean remote) throws Exception {
  Files.write(source.toPath(), new byte[]{(byte) color, 11, 12});
  previousTheme = new ThemeInfo(); currentTheme = new ThemeInfo();
  currentTheme.account = UserConfig.selectedAccount; currentTheme.name = "remote314.attheme";
  currentTheme.pathToFile = source.getAbsolutePath();
  if (remote) currentTheme.info = new TLRPC.TL_theme();
  onUi = null; result = currentTheme;
  installThemePreview(currentTheme, info -> result = info);
 }
 static void checkFailure() {
  ThemeInfo preview = currentTheme;
  onUi.run();
  if (result != null || currentTheme != preview || previousTheme == null || saves != 0 || clears != 0 || !themes.isEmpty())
   throw new AssertionError("invalid or cancelled import was persisted");
 }
 public static void main(String[] args) throws Exception {
  dir = new File(args[0], "files"); dir.mkdirs(); source = new File(dir, "source.attheme");
  File remote = new File(dir, "remote314.attheme"), local = new File(dir, "imported_themes/remote314.attheme");
  checkPreviewBack();
  Files.write(remote.toPath(), new byte[]{8});
  truncate = true; start(1, false); checkFailure(); truncate = false;
  start(0, false); checkFailure();
  start(2, false); applyThemeGeneration++; checkFailure();
  start(2, false); UserConfig.selectedAccount++; checkFailure(); UserConfig.selectedAccount--;
  if (!local.mkdir()) throw new AssertionError("missing import directory");
  start(2, false); checkFailure(); local.delete();
  start(2, false); onUi.run(); ThemeInfo installed = result;
  if (result != currentTheme || result.account != 2 || result.preparedColors != 2 || saves != 1 || clears != 1 ||
      Files.readAllBytes(local.toPath())[0] != 2 || Files.readAllBytes(remote.toPath())[0] != 8)
   throw new AssertionError("local import replaced a remote file");
  start(3, false); onUi.run();
  if (result != installed || invalidations != 1 || result.preparedColors != 3 || result.preview != 3 || !result.isDark || themes.size() != 1)
   throw new AssertionError("stale preview on replacement");
  start(4, true); onUi.run();
  if (result == installed || themes.size() != 2 || saves != 3 || clears != 3 || previousTheme != null ||
      Files.readAllBytes(remote.toPath())[0] != 4 || Files.readAllBytes(local.toPath())[0] != 3 ||
      local.getParentFile().list().length != 1 || dir.list().length != 3)
   throw new AssertionError("remote install or temporary file cleanup");
  ThemeInfo active = currentTheme;
  TLRPC.TL_theme original = active.info, replacement = new TLRPC.TL_theme();
  replacement.document.id = 3;
  active.loadThemeDocument(replacement); downloaded.run(null);
  if (active.pendingDocument != null || active.info != original) throw new AssertionError("failed transfer persisted");
  Files.write(source.toPath(), new byte[]{7});
  active.loadThemeDocument(replacement); downloaded.run(source); onUi.run();
  if (active.pendingDocument != null || active.info != original) throw new AssertionError("short file persisted");
  Files.write(source.toPath(), new byte[]{7, 8, 9});
  active.loadThemeDocument(replacement); downloaded.run(source); onUi.run();
  active.cancelThemeDocument();
  if (dir.list().length != 3 || cancellations != 3) throw new AssertionError("cancelled theme retained pending file or request");
  onWallpaper.run();
  if (active.info != original || Files.readAllBytes(remote.toPath())[0] != 4 || dir.list().length != 3)
   throw new AssertionError("late wallpaper callback replaced a cancelled update");
  active.loadThemeDocument(replacement); downloaded.run(source); onUi.run();
  themesDict.remove(active.getKey()); onWallpaper.run(); themesDict.put(active.getKey(), active);
  if (active.info != original || Files.readAllBytes(remote.toPath())[0] != 4 || dir.list().length != 3)
   throw new AssertionError("removed theme was reinstated");
  active.loadThemeDocument(replacement);
  Utilities.Callback<File> subscribed = file -> {
   if (!remote.equals(file) || active.preview != 7) throw new AssertionError("preview was not published before completion");
   callbacks++;
  };
  active.fetchThemeDocument(subscribed); active.fetchThemeDocument(subscribed);
  downloaded.run(source); onUi.run(); onWallpaper.run();
  if (requests != 5 || callbacks != 2 || wallpapers != 3 || cancellations != 5 ||
      switches != 1 || refreshes != 1 || active.info != replacement ||
      active.preparedColors != 7 || Files.readAllBytes(remote.toPath())[0] != 7 || dir.list().length != 3)
   throw new AssertionError("failed shared download or atomic theme replacement");
  System.out.println("PASS: remote theme sync, short download, removal, late wallpaper and shared subscribers");
  System.out.println("PASS: atomic import, short copy, validation, cancellation, accounts, collisions and replacement");
 }
}
'''.replace('INSTALLER', installer).replace('SYNC_METHODS', sync_methods).replace('BACK_METHODS', back_methods)

# Reproduce startup cache reads and server refreshes on separate fake queues.
media = (java / 'org/telegram/messenger/MediaDataController.java').read_text()
preview_methods = '\n'.join(method(media, signature) for signature in (
    'public void loadEmojiThemes(', 'public void generateEmojiPreviewThemes(', 'private void buildEmojiThemePreviews('))
preview_test = '''
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicInteger;
class PreviewList {
 final int currentAccount = 2;
 final AtomicInteger emojiThemeGeneration = new AtomicInteger();
 final ArrayList<ChatThemeBottomSheet.ChatThemeItem> defaultEmojiThemes = new ArrayList<>();
 static int loads, notices, liveBuffers, malformed;
 static Runnable worker, ui;
 static class ChatThemeController {
  static ChatThemeController chatThemeQueue = new ChatThemeController();
  void postRunnable(Runnable task) { worker = task; }
 }
 static class AndroidUtilities {
  static void runOnUIThread(Runnable task) { if (ui != null) throw new AssertionError(); ui = task; }
 }
 static void publish() { Runnable action = ui; ui = null; action.run(); }
 static class Context { static int MODE_PRIVATE = 0; }
 static class ApplicationLoader {
  static ApplicationLoader applicationContext = new ApplicationLoader();
  static SharedPreferences cache = new SharedPreferences();
  SharedPreferences getSharedPreferences(String key, int mode) {
   if (!key.equals("emojithemes_config_2")) throw new AssertionError();
   return cache;
  }
 }
 static class SharedPreferences {
  int count; HashMap<String, String> values = new HashMap<>();
  int getInt(String key, int fallback) { return count; }
  String getString(String key, String fallback) { return values.getOrDefault(key, fallback); }
  Editor edit() { return new Editor(); }
  class Editor {
   HashMap<String, String> updated = new HashMap<>(); int size;
   Editor clear() { updated.clear(); return this; }
   Editor putString(String key, String value) { updated.put(key, value); return this; }
   Editor putInt(String key, int value) { size = value; return this; }
   void apply() { count = size; values = updated; }
  }
 }
 static class SerializedData {
  int size;
  SerializedData(byte[] bytes) { size = bytes[0]; liveBuffers++; }
  SerializedData(int ignored) { liveBuffers++; }
  int readInt32(boolean checked) { return size; }
  byte[] toByteArray() { return new byte[]{(byte)size}; }
  void cleanup() { liveBuffers--; }
 }
 static class Utilities {
  static byte[] hexToBytes(String text) { return new byte[]{Byte.parseByte(text)}; }
  static String bytesToHex(byte[] bytes) { return Byte.toString(bytes[0]); }
 }
 static class TextUtils { static boolean isEmpty(String text) { return text.isEmpty(); } }
 static class FileLog { static void e(Exception error) { malformed++; } }
 static class TLRPC {
  static class Theme {
   static TL_theme TLdeserialize(SerializedData data, int size, boolean checked) {
    if (size < 0) throw new IllegalArgumentException();
    return new TL_theme(size);
   }
  }
  static class TL_theme {
   ArrayList<Integer> settings = new ArrayList<>();
   TL_theme(int size) { for (int i = 0; i < size; i++) settings.add(i); }
   int getObjectSize() { return 1; }
   void serializeToStream(SerializedData data) { data.size = settings.size(); }
  }
 }
 static class EmojiThemes {
  boolean home;
  static EmojiThemes createPreviewFullTheme(int account, TLRPC.TL_theme theme) { return new EmojiThemes(); }
  static EmojiThemes createHomePreviewTheme(int account) { EmojiThemes item = new EmojiThemes(); item.home = true; return item; }
  void loadPreviewColors(int account) { if (account != 2) throw new AssertionError(); loads++; }
 }
 static class ChatThemeBottomSheet {
  static class ChatThemeItem { EmojiThemes theme; ChatThemeItem(EmojiThemes item) { theme = item; } }
 }
 static class NotificationCenter {
  static int emojiPreviewThemesChanged = 1;
  static NotificationCenter getGlobalInstance() { return new NotificationCenter(); }
  void postNotificationName(int id, int account) { if (id != 1 || account != 2) throw new AssertionError(); notices++; }
 }
 METHODS
 public static void main(String[] args) {
  PreviewList list = new PreviewList();
  SharedPreferences prefs = ApplicationLoader.cache;
  prefs.count = 15;
  for (int i = 0; i < 12; i++) prefs.values.put("theme_" + i, "4");
  prefs.values.put("theme_12", "-1"); prefs.values.put("theme_14", "2");
  list.loadEmojiThemes();
  if (loads != 0 || malformed != 0 || ui != null) throw new AssertionError();
  worker.run();
  if (loads != 13 || malformed != 1 || liveBuffers != 0 || !list.defaultEmojiThemes.isEmpty()) throw new AssertionError();
  publish();
  if (notices != 1 || list.defaultEmojiThemes.size() != 13 || !list.defaultEmojiThemes.get(0).theme.home) throw new AssertionError();
  list.loadEmojiThemes(); worker.run();
  ArrayList<TLRPC.TL_theme> remote = new ArrayList<>();
  remote.add(null); remote.add(new TLRPC.TL_theme(3)); remote.add(new TLRPC.TL_theme(4));
  list.generateEmojiPreviewThemes(remote, 2); remote.clear();
  publish();
  if (notices != 1 || prefs.count != 15) throw new AssertionError();
  worker.run(); publish();
  if (prefs.count != 1 || prefs.values.size() != 1 || notices != 2 || list.defaultEmojiThemes.size() != 2 || liveBuffers != 0) throw new AssertionError();
  list.loadEmojiThemes(); Runnable obsolete = worker;
  list.generateEmojiPreviewThemes(remote, 2); obsolete.run();
  if (ui != null) throw new AssertionError();
  worker.run(); publish();
  if (notices != 3 || !list.defaultEmojiThemes.isEmpty() || prefs.count != 0 || !prefs.values.isEmpty()) throw new AssertionError();
  worker = null; list.generateEmojiPreviewThemes(remote, 0);
  if (worker != null) throw new AssertionError();
  System.out.println("PASS: one color pass per catalog, malformed cache entries, stale callbacks and account isolation");
 }
}
'''.replace('METHODS', preview_methods)

with tempfile.TemporaryDirectory(prefix='theme-actual-state-') as directory:
    root = Path(directory)
    (root / 'ThemeState.kt').write_text(source)
    (root / 'Context.kt').write_text('package android.content\nobject Context { const val MODE_PRIVATE = 0 }')
    (root / 'Dialogs.kt').write_text('package org.telegram.ui\nobject DialogsActivity { var switchingTheme = false }')
    (root / 'SharedPrefsCache.kt').write_text('package uz.unnarsx.cherrygram.preferences\nobject SharedPrefsCache { @Volatile var generation: Int = 0; fun invalidate() { generation++ } }')
    subprocess.run([args.kotlinc, *root.glob('*.kt'), '-no-stdlib', '-no-reflect', '-nowarn',
                    '-classpath', args.stdlib, '-jvm-target', '17', '-d', root / 'test.jar'], check=True)
    subprocess.run(['java', '-cp', f'{root}/test.jar:{args.stdlib}', 'ThemeStateKt'], check=True)
    (root / 'PickerRows.java').write_text(row_test)
    (root / 'ThemeCloud.java').write_text(cloud_test)
    (root / 'ThemeInstall.java').write_text(install_test)
    (root / 'PreviewList.java').write_text(preview_test)
    design = java / 'me/s0nd3r/rustgram/design'
    subprocess.run(['javac', '-d', root, root / 'PickerRows.java', root / 'ThemeInstall.java', root / 'PreviewList.java',
                    root / 'ThemeCloud.java', design / 'StylePalettes.java',
                    design / 'ThemeHairline.java'], check=True)
    subprocess.run(['java', '-cp', root, 'PickerRows'], check=True)
    subprocess.run(['java', '-cp', root, 'ThemeCloud'], check=True)
    subprocess.run(['java', '-cp', root, 'ThemeInstall', root], check=True)
    subprocess.run(['java', '-cp', root, 'PreviewList'], check=True)
print('PASS: native appearance navigation and legacy shortcuts')
