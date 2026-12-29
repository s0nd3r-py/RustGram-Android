#!/usr/bin/env python3
"""Run Kotlin preference and native color checks with a restartable store and host Android stubs."""
import argparse
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

parser = argparse.ArgumentParser()
parser.add_argument('--kotlinc', default='kotlinc')
parser.add_argument('--stdlib', type=Path)
args = parser.parse_args()
java = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java'
config = (java / 'uz/unnarsx/cherrygram/core/configs/CherrygramAppearanceConfig.kt').read_text()
controller = (java / 'me/s0nd3r/rustgram/core/RustThemeController.kt').read_text()
catalog = java / 'me/s0nd3r/rustgram/design/StylePalettes.java'
if '    @Volatile private var cachedCustomFont' in config:
    end_marker = '    @Volatile private var cachedCustomFont'
elif '    var customFont by' in config:
    end_marker = '    var customFont by'
else:
    end_marker = '    var customFont: Int'
prefs = config[config.index('    const val UI_STYLE_DEFAULT'):config.index(end_marker)]
toggle = controller[controller.index('    fun clearCustomSchemeForStockTheme'):controller.index('    @JvmStatic\n    fun applyColorScheme')]
source = '''
import me.s0nd3r.rustgram.design.StylePalettes

class Store(val disk: MutableMap<String, Any>) {
    fun getString(k: String, d: String?) = disk[k] as? String ?: d
    fun getInt(k: String, d: Int) = disk[k] as? Int ?: d
    fun getBoolean(k: String, d: Boolean) = disk[k] as? Boolean ?: d
    inner class Editor {
        val batch = mutableMapOf<String, Any>()
        fun putString(k: String, v: String) = apply { batch[k] = v }
        fun putInt(k: String, v: Int) = apply { batch[k] = v }
        fun putBoolean(k: String, v: Boolean) = apply { batch[k] = v }
        fun apply() { check(batch.size == 1 || batch.size == 3); disk.putAll(batch) }
    }
    fun edit() = Editor()
}
class Settings(private val sharedPreferences: Store, var uiStyle: Int) {
    companion object {
''' + prefs[:prefs.index('    var uiStyle by')] + '''
    }
''' + prefs[prefs.index('    private val paletteStyle'):] + '''
    private val CherrygramAppearanceConfig get() = this
    private val SCHEME_AUTO_RUST = "rust_auto"
    private fun selectedPickerId() = effectiveColorSchemeId
    private fun family(id: String) = StylePalettes.find(paletteStyle, id)
''' + toggle.replace('@JvmStatic', '') + '''
}
fun main() {
    val old = mapOf("RG_MaterialMint" to true, "RG_ColorSchemeId_v2" to "rust_auto")
    val disk = old.toMutableMap<String, Any>()
    fun restart(style: Int) = Settings(Store(disk), style)
    check(restart(3).colorSchemeId == "material_mint")
    check(restart(3).paletteEnabled && restart(3).effectiveColorSchemeId == "material_mint")
    check(restart(1).colorSchemeId == "rust_auto")
    disk["RG_CustomAccentArgb_v1"] = 123
    check(restart(3).colorSchemeId == "rust_auto" && restart(3).customAccentArgb == 123)
    val presets = listOf("miuix_jade", "ios_coral", "material_lavender")
    for (i in 1..3) restart(i).savePalette(presets[i-1], if (i == 1) 456 else 0)
    for (i in 3 downTo 1) {
        restart(i).prepareForDayNightToggle()
        val s = restart(i)
        check(s.colorSchemeId == presets[i-1] && s.customAccentArgb == if (i == 1) 456 else 0)
    }
    check(restart(99).colorSchemeId == presets[1])
    check(restart(3).customAccentArgb == 0 && restart(1).customAccentArgb == 456)
    restart(3).clearCustomSchemeForStockTheme()
    check(restart(3).colorSchemeId == presets[2] && restart(3).effectiveColorSchemeId.isEmpty())
    check(!restart(3).paletteEnabled && restart(3).effectiveCustomAccentArgb == 0)
    restart(1).clearCustomSchemeForStockTheme()
    check(restart(1).colorSchemeId == presets[0] && restart(1).customAccentArgb == 456)
    restart(1).prepareForDayNightToggle()
    check(!restart(1).paletteEnabled && restart(1).effectiveCustomAccentArgb == 0)
    check(restart(2).paletteEnabled && restart(2).colorSchemeId == presets[1])
    restart(1).paletteEnabled = true
    check(restart(1).effectiveColorSchemeId == presets[0] && restart(1).effectiveCustomAccentArgb == 456)
    check(old.all { disk[it.key] == it.value } && disk["RG_CustomAccentArgb_v1"] == 123)
    disk.clear()
    check(restart(2).paletteEnabled && restart(2).effectiveColorSchemeId == "rust_auto")
    disk["RG_ColorSchemeId_v2"] = ""
    check(!restart(2).paletteEnabled && restart(2).effectiveColorSchemeId.isEmpty())
    disk["RG_ColorSchemeId_v2"] = "oled_black"
    restart(2).prepareForDayNightToggle()
    check(restart(2).colorSchemeId == "rust_auto" && restart(1).colorSchemeId == "oled_black")
    println("Style isolation, legacy/default migration, suspension, saved accents, explicit restore, restart and day/night passed")
}
'''
with tempfile.TemporaryDirectory() as directory:
    root = Path(directory)
    test = root / 'SettingsTest.kt'
    test.write_text(source)
    native = catalog.with_name('NativePalette.kt')
    keys = set(re.findall(r'\bkey_\w+', native.read_text()))
    theme = (java / 'org/telegram/ui/ActionBar/Theme.java').read_text()
    missing = keys - set(re.findall(r'public static final int (key_\w+)\s*=', theme))
    if missing:
        raise ValueError(f'Unknown theme keys: {sorted(missing)}')
    (root / 'Theme.java').write_text('package org.telegram.ui.ActionBar; public class Theme {\n' + ''.join(
        f'public static final int {key} = {i};\n' for i, key in enumerate(sorted(keys))) + '}')
    (root / 'SparseIntArray.kt').write_text('''package android.util
class SparseIntArray : HashMap<Int, Int>() {
    fun get(key: Int, default: Int) = get(key) ?: default
}
''')
    (root / 'ColorUtils.kt').write_text('''package androidx.core.graphics
import me.s0nd3r.rustgram.design.ratio
object ColorUtils {
    fun calculateContrast(a: Int, b: Int) = ratio(a, b)
    fun setAlphaComponent(c: Int, a: Int) = (c and 0xffffff) or (a shl 24)
    fun blendARGB(a: Int, b: Int, ratio: Float): Int {
        var out = 0
        for (shift in 0..24 step 8) {
            val channel = (a ushr shift and 255) * (1 - ratio) + (b ushr shift and 255) * ratio
            out = out or (channel.toInt() shl shift)
        }
        return out
    }
}
''')
    subprocess.run(['javac', '--release', '17', '-d', root, catalog, root / 'Theme.java'], check=True)
    stdlib = args.stdlib or Path(shutil.which(args.kotlinc)).resolve().parents[1] / 'lib/kotlin-stdlib.jar'
    if not stdlib.is_file():
        parser.error('Pass --stdlib pointing to kotlin-stdlib.jar for this Kotlin installation')
    check = Path(__file__).with_name('NativePaletteCheck.kt')
    subprocess.run([args.kotlinc, *root.glob('*.kt'), native, check, '-no-stdlib', '-classpath',
                    f'{root}:{stdlib}', '-d', root / 'test.jar'], check=True)
    for main in ('SettingsTestKt', 'me.s0nd3r.rustgram.design.NativePaletteCheckKt'):
        subprocess.run(['java', '-cp', f'{root}:{root}/test.jar:{stdlib}', main], check=True)
