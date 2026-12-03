package uz.unnarsx.cherrygram.chats.filters

import android.app.Activity
import android.content.SharedPreferences
import org.telegram.messenger.AccountInstance
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.DialogObject
import org.telegram.messenger.MessageObject
import org.telegram.messenger.UserConfig
import org.telegram.tgnet.TLRPC
import uz.unnarsx.cherrygram.core.configs.CherrygramMessagesConfig
import java.util.Locale

object MessagesFilterHelper {

    private const val PREF_EXCLUDED_KEY = "CP_MsgFiltersExcludedChats"
    private val prefs: SharedPreferences =
        ApplicationLoader.applicationContext.getSharedPreferences("mainconfig", Activity.MODE_PRIVATE)

    fun getExcludedList(): String = PREF_EXCLUDED_KEY

    fun getArrayList(key: String): ArrayList<String> {
        val raw = prefs.getString(key, "") ?: ""
        if (raw.isEmpty()) {
            return ArrayList()
        }
        return raw.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toCollection(ArrayList())
    }

    fun saveArrayList(list: ArrayList<String>, key: String) {
        val joined = list.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")
        prefs.edit().putString(key, joined).apply()
    }

    fun getExcludedChatsCount(): Int = getArrayList(PREF_EXCLUDED_KEY).size

    fun shouldBlockMessage(messageObject: MessageObject?): Boolean {
        if (messageObject == null) {
            return false
        }
        if (CherrygramMessagesConfig.msgFiltersHideFromBlocked) {
            val senderId = messageObject.senderId
            if (senderId > 0) {
                val blocked = AccountInstance.getInstance(UserConfig.selectedAccount).messagesController.blockePeers
                if (blocked != null && blocked.indexOfKey(senderId) >= 0) {
                    return true
                }
            }
        }
        if (!CherrygramMessagesConfig.enableMsgFilters || CherrygramMessagesConfig.msgFiltersHideAllUnderSpoiler) {
            return false
        }
        return !CherrygramMessagesConfig.msgFilterTransparentMsg && matchesFilter(messageObject, null)
    }

    fun addSpoilerEntities(messageObject: MessageObject?): ArrayList<TLRPC.MessageEntity> {
        val existing = messageObject?.messageOwner?.entities ?: ArrayList()
        val text = messageObject?.messageText ?: messageObject?.caption ?: ""
        return addSpoilerEntities(messageObject, existing, text)
    }

    fun addSpoilerEntities(
        messageObject: MessageObject?,
        entities: ArrayList<TLRPC.MessageEntity>?,
        text: CharSequence?
    ): ArrayList<TLRPC.MessageEntity> {
        val result = if (entities != null) ArrayList(entities) else ArrayList()
        if (messageObject == null || !CherrygramMessagesConfig.enableMsgFilters || !CherrygramMessagesConfig.msgFiltersHideAllUnderSpoiler) {
            return result
        }
        val content = text?.toString() ?: ""
        if (content.isEmpty() || !matchesFilter(messageObject, content)) {
            return result
        }
        val spoiler = TLRPC.TL_messageEntitySpoiler()
        spoiler.offset = 0
        spoiler.length = content.length
        result.add(spoiler)
        return result
    }

    fun spoilerText(messageObject: MessageObject?, text: String): String {
        if (messageObject == null || text.isEmpty() || !CherrygramMessagesConfig.enableMsgFilters) {
            return text
        }
        if (matchesFilter(messageObject, text)) {
            return "\u2588".repeat(minOf(text.length, 24))
        }
        return text
    }

    private fun matchesFilter(messageObject: MessageObject, overrideText: String?): Boolean {
        if (isDialogExcluded(messageObject.dialogId)) {
            return false
        }
        val rawKeywords = CherrygramMessagesConfig.msgFiltersElements
        if (rawKeywords.isBlank()) {
            return false
        }
        val tokens = rawKeywords.split("\n", ",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            return false
        }
        val rawBody = buildString {
            if (!overrideText.isNullOrEmpty()) {
                append(overrideText)
            } else {
                if (!messageObject.messageText.isNullOrEmpty()) append(messageObject.messageText).append(' ')
                if (!messageObject.caption.isNullOrEmpty()) append(messageObject.caption)
            }
        }
        if (rawBody.isBlank()) {
            return false
        }
        val body = normalizeText(rawBody)
        val exact = CherrygramMessagesConfig.msgFiltersMatchExactWord
        for (token in tokens) {
            val needle = normalizeText(token)
            if (needle.isEmpty()) continue
            if (exact) {
                val pattern = Regex("\\b${Regex.escape(needle)}\\b")
                if (pattern.containsMatchIn(body)) return true
            } else {
                if (body.contains(needle)) return true
            }
        }
        return false
    }

    private fun isDialogExcluded(dialogId: Long): Boolean {
        if (getArrayList(PREF_EXCLUDED_KEY).contains(dialogId.toString())) {
            return true
        }
        val controller = AccountInstance.getInstance(UserConfig.selectedAccount).messagesController
        if (DialogObject.isUserDialog(dialogId)) {
            val user = controller.getUser(dialogId)
            if (user != null && user.bot && CherrygramMessagesConfig.excludeBots) return true
            if ((user == null || !user.bot) && CherrygramMessagesConfig.excludeUsers) return true
        } else if (DialogObject.isChatDialog(dialogId)) {
            val chat = controller.getChat(-dialogId)
            if (chat != null && chat.broadcast && CherrygramMessagesConfig.excludeChannels) return true
            if ((chat == null || !chat.broadcast) && CherrygramMessagesConfig.excludeGroups) return true
        }
        return false
    }

    private fun normalizeText(input: String): String {
        val lower = input.lowercase(Locale.getDefault())
        if (!CherrygramMessagesConfig.msgFiltersDetectTranslit) {
            return lower
        }
        return buildString(lower.length) {
            for (ch in lower) {
                append(
                    when (ch) {
                        '\u0430' -> 'a'
                        '\u0432' -> 'b'
                        '\u0435' -> 'e'
                        '\u043a' -> 'k'
                        '\u043c' -> 'm'
                        '\u043d' -> 'h'
                        '\u043e' -> 'o'
                        '\u0440' -> 'p'
                        '\u0441' -> 'c'
                        '\u0442' -> 't'
                        '\u0443' -> 'y'
                        '\u0445' -> 'x'
                        else -> ch
                    }
                )
            }
        }
    }
}
