#!/usr/bin/env python3
"""Run the Kotlin preference and day/night paths against a restartable preference store."""
import argparse
from pathlib import Path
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
prefs = config[config.index('    const val UI_STYLE_DEFAULT'):config.index('    var customFont by')]
toggle = controller[controller.index('    fun clearCustomSchemeForStockTheme'):controller.index('    private fun isSystemDark')]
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
        fun apply() { check(batch.size == 2); disk.putAll(batch) }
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
    private fun family(id: String) = StylePalettes.find(paletteStyle, id)
''' + toggle.replace('@JvmStatic', '') + '''
}
fun main() {
    val old = mapOf("RG_MaterialMint" to true, "RG_ColorSchemeId_v2" to "rust_auto")
    val disk = old.toMutableMap<String, Any>()
    fun restart(style: Int) = Settings(Store(disk), style)
    check(restart(3).colorSchemeId == "material_mint")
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
    check(restart(3).colorSchemeId.isEmpty() && restart(2).colorSchemeId == presets[1])
    check(old.all { disk[it.key] == it.value } && disk["RG_CustomAccentArgb_v1"] == 123)
    disk.clear()
    disk["RG_ColorSchemeId_v2"] = "oled_black"
    restart(2).prepareForDayNightToggle()
    check(restart(2).colorSchemeId == "rust_auto" && restart(1).colorSchemeId == "oled_black")
    println("Style isolation, legacy Mint, custom accents, restart and day/night passed")
}
'''
with tempfile.TemporaryDirectory() as directory:
    root = Path(directory)
    test = root / 'SettingsTest.kt'
    test.write_text(source)
    subprocess.run(['javac', '--release', '17', '-d', root, catalog], check=True)
    stdlib = args.stdlib or Path(shutil.which(args.kotlinc)).resolve().parents[1] / 'lib/kotlin-stdlib.jar'
    if not stdlib.is_file():
        parser.error('Pass --stdlib pointing to kotlin-stdlib.jar for this Kotlin installation')
    subprocess.run([args.kotlinc, test, '-no-stdlib', '-classpath', f'{root}:{stdlib}', '-d', root / 'test.jar'], check=True)
    subprocess.run(['java', '-cp', f'{root}:{root}/test.jar:{stdlib}', 'SettingsTestKt'], check=True)
