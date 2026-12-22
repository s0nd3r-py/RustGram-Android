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
    'fun resolveStartupDarkOverride()', 'fun hasCustomRustScheme()', 'fun hasFixedRustScheme()',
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
 class ThemeInfo(val key: String)
 const val AUTO_NIGHT_TYPE_NONE = 0; const val AUTO_NIGHT_TYPE_SYSTEM = 3
 var selectedAutoNightType = 2
 var dark = false
 var active = ThemeInfo("user-imported")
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
   val chosen = Theme.active
   val nightType = Theme.selectedAutoNightType
   for (id in listOf("paired_$style", "rust_auto")) {
    Controller.applyColorScheme(id, null, null, false)
    check(Controller.lastTheme === chosen && Controller.lastDark == dark)
    check(Theme.selectedAutoNightType == nightType && Theme.saves == 0)
    check(CherrygramAppearanceConfig.customFont == 4)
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

# Verify the real navigation invokes the shared root/subsection and keeps disabled rows absent.
appearance = (java / 'uz/unnarsx/cherrygram/preferences/AppearancePreferencesEntry.java').read_text()
theme = (java / 'org/telegram/ui/ThemeActivity.java').read_text()
picker = (java / 'me/s0nd3r/rustgram/core/RustThemePickerActivity.java').read_text()
assert 'new ThemeActivity(ThemeActivity.THEME_TYPE_BASIC)' in appearance
assert 'new RustThemePresetsRowCell(' in theme
assert 'rustPresetsRow = rowCount++' in theme
assert 'currentTheme.currentAccentId != accent.id || me.s0nd3r.rustgram.core.RustThemeController.hasCustomRustScheme()' in theme
assert 'if (listAdapter != null && autoNightRow >= 0)' in picker
assert 'uiStyleRow = subsection ? -1 : rowCount++' in picker
assert 'autoNightRow = subsection ? -1 : rowCount++' in picker
assert 'showCustomFontDialog' not in appearance
basic = theme[theme.index('} else if (currentType == THEME_TYPE_BASIC) {', theme.index('void updateRows')):]
ordered = ('textSizeHeaderRow', 'textSizeRow', 'backgroundRow', 'changeUserColor', 'newThemeInfoRow',
           'themeHeaderRow', 'rustPresetsRow', 'themeListRow2', 'themeInfoRow',
           'appearanceHeaderRow', 'uiStyleRow', 'customFontRow')
positions = [basic.index(f'{row} = rowCount++') for row in ordered]
assert positions == sorted(positions)
assert 'appearanceHeaderRow = -1' in theme
assert 'headerCell.setText(getString(R.string.AP_Header_Appearance))' in theme
assert 'position == appearanceHeaderRow || position == textSizeHeaderRow' in theme
assert 'RustFontController.getFontTitle(CherrygramAppearanceConfig.INSTANCE.getCustomFont()), false)' in theme

rows = method(picker, 'private void updateRows(boolean notify)')
row_fields = ('previewRow, presetsRow, accentHeaderRow, accentsRow, schemeInfoRow, optionsHeaderRow, '
              'uiStyleRow, browseTelegramThemesRow, autoNightRow, lastShadowRow, rowCount')
row_test = '''
class PickerRows {
 final boolean subsection;
 int FIELDS;
 static class Adapter { int changes; void notifyDataSetChanged() { changes++; } }
 final Adapter listAdapter = new Adapter();
 PickerRows(boolean subsection) { this.subsection = subsection; }
 ROWS
 public static void main(String[] args) {
  PickerRows full = new PickerRows(false), colors = new PickerRows(true);
  full.updateRows(true); colors.updateRows(true);
  if (full.rowCount != 10 || full.uiStyleRow != 0 || full.autoNightRow != 8) throw new AssertionError();
  if (colors.rowCount != 5 || colors.previewRow != 0 || colors.schemeInfoRow != 4) throw new AssertionError();
  if (colors.uiStyleRow != -1 || colors.optionsHeaderRow != -1 || colors.browseTelegramThemesRow != -1 ||
      colors.autoNightRow != -1 || colors.lastShadowRow != -1) throw new AssertionError();
  if (full.listAdapter.changes != 1 || colors.listAdapter.changes != 1) throw new AssertionError();
  System.out.println("PASS: production picker row allocation: full root and colors subsection");
 }
}
'''.replace('FIELDS', row_fields).replace('ROWS', rows)

with tempfile.TemporaryDirectory(prefix='theme-actual-state-') as directory:
    root = Path(directory)
    (root / 'ThemeState.kt').write_text(source)
    (root / 'Context.kt').write_text('package android.content\nobject Context { const val MODE_PRIVATE = 0 }')
    (root / 'Dialogs.kt').write_text('package org.telegram.ui\nobject DialogsActivity { var switchingTheme = false }')
    subprocess.run([args.kotlinc, *root.glob('*.kt'), '-no-stdlib', '-no-reflect', '-nowarn',
                    '-classpath', args.stdlib, '-jvm-target', '17', '-d', root / 'test.jar'], check=True)
    subprocess.run(['java', '-cp', f'{root}/test.jar:{args.stdlib}', 'ThemeStateKt'], check=True)
    (root / 'PickerRows.java').write_text(row_test)
    subprocess.run(['java', str(root / 'PickerRows.java')], check=True)
print('PASS: shared appearance navigation and subsection source checks')
