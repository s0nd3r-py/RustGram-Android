#!/usr/bin/env python3
"""Compile the production chat overrides and macro paths and exercise their caches on the JVM."""
import argparse
import json
import subprocess
import tempfile
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument('--kotlinc', default='kotlinc')
args = parser.parse_args()
root = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java'
source = (root / 'me/s0nd3r/rustgram/features/RustControlCenterConfig.kt').read_text()
start = source.index('    data class ChatOverride(')
body = source[start:source.index('    @JvmStatic\n    fun getSnippetsList', start)]
raw = source.split('var textMacrosJson by', 1)[1].split('"""', 2)[1]
assert json.loads(raw)[';shrug'] == '¯\\_(ツ)_/¯'

stubs = '''
package org.json
class JSONException : Exception()
class JSONObject(raw: String? = null) {
    companion object { var reads = 0 }
    private val data = linkedMapOf<String, String>()
    init {
        if (raw != null) {
            reads++
            for (pair in raw.split('|').filter { it.isNotEmpty() }) {
                if ('=' !in pair) throw JSONException()
                data[pair.substringBefore('=')] = pair.substringAfter('=')
            }
        }
    }
    fun keys() = data.keys.iterator()
    fun optString(k: String, fallback: String) = data[k] ?: fallback
    fun optBoolean(k: String, fallback: Boolean) = data[k]?.toBoolean() ?: fallback
    fun put(k: String, v: Any) { data[k] = v.toString() }
    override fun toString() = data.entries.joinToString("|") { it.key + "=" + it.value }
}
class Prefs {
    val data = mutableMapOf<String,Any>("dlg_-80" to "note=hello", "dlg_0" to "note=bad",
        "dlg_2" to "bad", "dlg_3" to "", "other" to "note=unused", "dlg_5" to 42)
    var reads = 0
    var writes = 0
    val all get() = data.toMap().also { reads++ }
    fun edit() = this
    fun remove(key: String) = data.remove(key)
    fun putString(key: String, value: String) = data.put(key, value)
    fun apply() { writes++ }
}
object Config {
    val overridePrefs = Prefs()
    var textMacrosJson = ";ok=Да|;y=👋|;noop=;noop"
    var enableTextMacros = true
    var vanillaModeEnabled = false
    fun recordChange(k: String, t: String, b: String, a: String) = Unit
'''
checks = '''
}
fun main() = with(Config) {
    check(listOverriddenDialogIds() == listOf(-80L))
    check(getChatOverride(-80L).note == "hello")
    for (id in 1L..50000L) check(getChatOverride(id) === getChatOverride(0L))
    check(overrideCount() == 1 && overridePrefs.reads == 1)
    val rule = Config.ChatOverride(dontRead = true, compactMode = true)
    setChatOverride(0L, rule)
    repeat(2) { setChatOverride(80L, rule) }
    check(overrideCount() == 2 && getChatOverride(80L) == rule && overridePrefs.writes == 1)
    check(Config.ChatOverride.fromJson(JSONObject(overridePrefs.data["dlg_80"] as String)) == rule)
    setChatOverride(80L, Config.ChatOverride())
    check(overrideCount() == 1 && !overridePrefs.data.containsKey("dlg_80"))
    val reads = JSONObject.reads
    val macro = checkNotNull(findTextMacro(StringBuilder("Привет 👋 ;ok")))
    check(macro.replacement == "Да")
    repeat(10000) { check(findTextMacro(";ok") === macro) }
    check(findTextMacro("no;ok") == null && findTextMacro(";ok!") == null)
    check(findTextMacro(";noop") == null && findTextMacro(";y")?.replacement == "👋")
    getMacrosMap().clear()
    check(macroCount() == 3 && JSONObject.reads == reads + 1)
    saveMacrosMap(mapOf(" ;ok " to "OK", " " to "bad"))
    check(macroCount() == 1 && findTextMacro(";ok")?.replacement == "OK")
    vanillaModeEnabled = true
    check(findTextMacro(";ok") == null)
    vanillaModeEnabled = false
    enableTextMacros = false
    check(findTextMacro(";ok") == null)
    enableTextMacros = true
    textMacrosJson = "broken"
    check(findTextMacro(";ok") == null && macroCount() == 0)
}
'''
with tempfile.TemporaryDirectory() as tmp:
    test = Path(tmp) / 'ChatSettings.kt'
    jar = test.with_suffix('.jar')
    test.write_text(stubs + body + checks)
    subprocess.run([args.kotlinc, test, '-include-runtime', '-d', jar], check=True)
    subprocess.run(['java', '-jar', jar], check=True)
