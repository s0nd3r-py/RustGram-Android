#!/usr/bin/env python3
"""Compile real CommandsListener.kt against inert account/UI stubs, offline.

Use kotlinc/KOTLINC, or --compiler-classpath and --stdlib for an existing
embedded compiler. No Android, network, logout, or data-clear API is invoked.
"""
import argparse
import os
from pathlib import Path
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
PRODUCTION = JAVA / "uz/unnarsx/cherrygram/core/helpers/CommandsListener.kt"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--kotlinc", default=os.environ.get("KOTLINC", "kotlinc"))
parser.add_argument("--compiler-classpath", help="Existing compiler jars/classpath; Java wildcard supported")
parser.add_argument("--stdlib", type=Path, required=True, help="Existing kotlin-stdlib.jar")
args = parser.parse_args()
owner = re.search(r"const val RustGram_Owner\s*=\s*(-?\d+L)", (JAVA / "uz/unnarsx/cherrygram/misc/Constants.kt").read_text())
if owner is None:
    raise SystemExit("Cannot extract actual owner constant")
for removed in ("avadakedavra", "checkBlockList", "processBlockList", "clearApplicationUserData", "performLogout"):
    if removed in PRODUCTION.read_text():
        raise SystemExit(f"Removed remote-wipe symbol returned: {removed}")

STUBS = {
    "Messenger.kt": '''
package org.telegram.messenger
object ApplicationLoader { val applicationContext = Any() }
class Owner(val message: String?)
class MessageObject(val isOut: Boolean, val fromChatId: Long, val messageOwner: Owner?)
class UserConfig(val clientUserId: Long) {
 val isClientActivated = true
 val authKey = "fake-session-$clientUserId"
 val storedMessages = listOf("saved-$clientUserId", "draft-$clientUserId")
 companion object {
  const val MAX_ACCOUNT_COUNT = 3
  val accounts = Array(MAX_ACCOUNT_COUNT) { UserConfig(101L + it) }
  var selectedAccount = 2
  fun getInstance(account: Int) = accounts[account]
 }
}
class NotificationCenter {
 interface NotificationCenterDelegate { fun didReceivedNotification(id: Int, account: Int, vararg args: Any?) }
 val observers = mutableListOf<NotificationCenterDelegate>()
 fun addObserver(observer: NotificationCenterDelegate, id: Int) {
  check(id == didReceiveNewMessages); observers.add(observer)
 }
 fun deliver(account: Int, id: Int, vararg args: Any?) {
  observers.forEach { it.didReceivedNotification(id, account, *args) }
 }
 companion object {
  const val didReceiveNewMessages = 7
  private val instances = Array(UserConfig.MAX_ACCOUNT_COUNT) { NotificationCenter() }
  fun getInstance(account: Int) = instances[account]
 }
}
''',
    "LaunchActivity.kt": '''
package org.telegram.ui
class LaunchActivity {
 fun checkAppUpdate(force: Boolean, unused: Any?) { check(force && unused == null); updates++ }
 companion object { var instance: LaunchActivity? = LaunchActivity(); var updates = 0 }
}
''',
    "AppRestartHelper.kt": '''
package uz.unnarsx.cherrygram.core.helpers
import org.telegram.messenger.ApplicationLoader
object AppRestartHelper {
 var restarts = 0
 var kills = 0
 fun restartApp(context: Any) { check(context === ApplicationLoader.applicationContext); restarts++ }
 fun killApp() { kills++ }
}
''',
    "Constants.kt": f'''
package uz.unnarsx.cherrygram.misc
object Constants {{ const val RustGram_Owner = {owner.group(1)} }}
''',
    "RemoteAccountTest.kt": r'''
import org.telegram.messenger.*
import org.telegram.ui.LaunchActivity
import uz.unnarsx.cherrygram.core.helpers.*
import uz.unnarsx.cherrygram.misc.Constants

private var cases = 0
private fun effects() = listOf(AppRestartHelper.restarts, LaunchActivity.updates, AppRestartHelper.kills)
private fun snapshot() = UserConfig.accounts.map { listOf(it.clientUserId, it.isClientActivated, it.authKey, it.storedMessages) }
private val initial = snapshot()
private fun deliver(text: String?, account: Int = 0, sender: Long = Constants.RustGram_Owner,
                    outgoing: Boolean = false, scheduled: Boolean = false,
                    event: Int = NotificationCenter.didReceiveNewMessages, expected: Int = -1,
                    missingOwner: Boolean = false) {
 val before = effects()
 val message = MessageObject(outgoing, sender, if(missingOwner) null else Owner(text))
 NotificationCenter.getInstance(account).deliver(account, event, 1L, arrayListOf(message), scheduled)
 val delta = effects().zip(before).map { (a,b) -> a-b }
 check(delta == List(3) { if(it == expected) 1 else 0 }) { "unexpected command effect: $text account=$account delta=$delta" }
 check(snapshot() == initial) { "fake account/session/message state changed: $text" }
 cases++
}
fun main() {
 CommandsListener.register(); CommandsListener.register()
 for(account in 0 until UserConfig.MAX_ACCOUNT_COUNT) {
  check(NotificationCenter.getInstance(account).observers.size == 1) { "registration not idempotent/per-account" }
  val id = UserConfig.getInstance(account).clientUserId
  // Old remote wipe commands and block-list-shaped owner payloads cannot affect
  // matching or nonmatching accounts. All operations remain in this fake JVM.
  for(text in listOf("!avadakedavra $id", "!AVADAKEDAVRA@bot $id", "!avadakedavra 999", "$id, 102\n103", "!checkBlockList $id", "!wipe $id", "!logout $id")) {
   deliver(text, account)
  }
  for((effect, command) in listOf("restart", "update", "luck").withIndex()) {
   deliver("!$command $id", account, expected=effect)
   deliver("  !${command.uppercase()}@bot\t$id  ", account, expected=effect)
   deliver("!$command 999", account)
   deliver("!$command $id", account, sender=Constants.RustGram_Owner + 1)
   deliver("!$command $id", account, outgoing=true)
   deliver("!$command $id", account, scheduled=true)
   deliver("!$command $id", account, event=999)
   deliver("$command $id", account)
  }
 }
 for(text in listOf("!restart", "!restart abc", "!restart 9223372036854775808", "!restart 101 extra", "! 101", "!!restart 101", "!unknown 101", "", " ", "!restart@" + "x".repeat(60) + " 101")) deliver(text)
 deliver(null); deliver("!restart 101", missingOwner=true)
 // The length guard is inclusive at 64 UTF-16 units.
 val atLimit = "!restart@" + "x".repeat(51) + " 101"
 check(atLimit.length == 64)
 deliver(atLimit, expected=0); deliver(" $atLimit")
 // Account argument, not globally selected account, determines the target.
 deliver("!restart 103", account=0)
 deliver("!restart 103", account=2, expected=0)
 // Missing/incorrect event payloads must return without an action.
 val before = effects()
 CommandsListener.didReceivedNotification(NotificationCenter.didReceiveNewMessages, 0)
 CommandsListener.didReceivedNotification(NotificationCenter.didReceiveNewMessages, 0, 1L, "not messages", false)
 check(effects() == before && snapshot() == initial)
 LaunchActivity.instance = null
 deliver("!update 101")
 println("PASS real CommandsListener: $cases message cases; guards/registration/explicit commands; all fake account/session/message state preserved; owner=${Constants.RustGram_Owner}")
}
''',
}

with tempfile.TemporaryDirectory(prefix="rustgram-remote-account-") as directory:
    tmp = Path(directory)
    sources = []
    for name, text in STUBS.items():
        path = tmp / name
        path.write_text(text)
        sources.append(str(path))
    compiler = (["java", "-cp", args.compiler_classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler"]
                if args.compiler_classpath else [args.kotlinc])
    subprocess.run([*compiler, "-no-stdlib", "-no-reflect", "-classpath", str(args.stdlib),
                    "-jvm-target", "17", "-d", directory, *sources, str(PRODUCTION)], check=True)
    subprocess.run(["java", "-cp", os.pathsep.join((directory, str(args.stdlib))), "RemoteAccountTestKt"], check=True)
