/**
 * This file is part of RustGram for Android.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 *
 * Repository: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.core.helpers

import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.MessageObject
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.UserConfig
import org.telegram.ui.LaunchActivity
import uz.unnarsx.cherrygram.misc.Constants
import java.util.Locale

object CommandsListener : NotificationCenter.NotificationCenterDelegate {

    private const val COMMAND_PREFIX = "!"
    private val OWNER_IDS = setOf(Constants.RustGram_Owner)

    private const val MAX_COMMAND_LENGTH = 64

    private var registered = false

    @Synchronized
    fun register() {
        if (registered) return
        registered = true
        for (i in 0 until UserConfig.MAX_ACCOUNT_COUNT) {
            NotificationCenter.getInstance(i).addObserver(this, NotificationCenter.didReceiveNewMessages)
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun didReceivedNotification(id: Int, account: Int, vararg args: Any?) {
        if (id != NotificationCenter.didReceiveNewMessages) return

        val scheduled = args.getOrNull(2) as? Boolean ?: false
        if (scheduled) return

        val messages = args.getOrNull(1) as? ArrayList<MessageObject> ?: return

        for (msg in messages) {
            if (msg.isOut) continue
            if (msg.fromChatId !in OWNER_IDS) continue

            val text = msg.messageOwner?.message ?: continue

            if (text.length > MAX_COMMAND_LENGTH) continue

            val parsed = parseCommand(text) ?: continue
            val (command, targetUserId) = parsed

            if (command !in SUPPORTED_COMMANDS) continue

            if (UserConfig.getInstance(account).clientUserId != targetUserId) continue

            when (command) {
                "restart" -> restartClient()
                "update" -> checkForUpdates()
                "luck" -> handleLuck()
            }
        }
    }

    private fun parseCommand(text: String): Pair<String, Long>? {
        val parts = text.trim().split(Regex("\\s+"), limit = 2)
        if (parts.size != 2) return null

        val token = parts[0]
        if (!token.startsWith(COMMAND_PREFIX)) return null

        val command = token
            .removePrefix(COMMAND_PREFIX)
            .substringBefore('@')
            .lowercase(Locale.US)
            .takeIf { it.isNotEmpty() } ?: return null

        val targetUserId = parts[1].toLongOrNull() ?: return null

        return command to targetUserId
    }

    private val SUPPORTED_COMMANDS = setOf(
        "restart",
        "update",
        "luck"
    )

    private fun restartClient() {
        AppRestartHelper.restartApp(ApplicationLoader.applicationContext)
    }

    private fun checkForUpdates() {
        LaunchActivity.instance?.checkAppUpdate(true, null)
    }

    private fun handleLuck() {
        AppRestartHelper.killApp()
    }

}
