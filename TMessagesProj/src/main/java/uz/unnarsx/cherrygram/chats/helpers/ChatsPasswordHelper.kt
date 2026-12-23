/**
 * This is the source code of Cherrygram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright github.com/arsLan4k1390, 2022-2026.
 *
 * Licensed under the GNU GPL v. 3 or later, with the additional terms
 * in ADDITIONAL_TERMS.md at the root of the repository.
 *
 * Modified for RustGram: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.chats.helpers

import android.text.SpannableStringBuilder
import android.text.Spanned
import androidx.core.content.edit
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import org.telegram.messenger.BaseController
import org.telegram.messenger.DialogObject
import org.telegram.messenger.FingerprintController
import org.telegram.messenger.MessageObject
import org.telegram.messenger.UserConfig
import org.telegram.tgnet.TLRPC.MessageEntity
import org.telegram.tgnet.TLRPC.TL_messageEntitySpoiler
import org.telegram.ui.Components.TextStyleSpan
import uz.unnarsx.cherrygram.core.CGBiometricPrompt
import uz.unnarsx.cherrygram.core.configs.CherrygramFirebaseConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramPrivacyConfig
import kotlin.random.Random

class ChatsPasswordHelper private constructor(num: Int) : BaseController(num) {

    companion object {
        private val instances = arrayOfNulls<ChatsPasswordHelper>(UserConfig.MAX_ACCOUNT_COUNT)

        @JvmStatic
        fun getInstance(num: Int): ChatsPasswordHelper {
            return instances[num] ?: synchronized(ChatsPasswordHelper::class.java) {
                instances[num] ?: ChatsPasswordHelper(num).also { instances[num] = it }
            }
        }
    }

    private var lockedChatsCache: HashSet<String>? = null

    fun getPasscodeArray(): String = "locked_chats_list"

    fun saveArrayList(list: ArrayList<String>, key: String) {
        if (key == getPasscodeArray()) {
            lockedChatsCache = HashSet(list)
        }

        messagesController.mainSettings
            .edit {
                putString(key, Gson().toJson(list))
            }
    }

    fun getArrayList(key: String): ArrayList<String> {
        if (key == getPasscodeArray() && lockedChatsCache != null) {
            return ArrayList(lockedChatsCache!!)
        }

        val json = messagesController.mainSettings.getString(key, null)
        val list: ArrayList<String> = Gson().fromJson(json, object : TypeToken<ArrayList<String>>() {}.type)
            ?: arrayListOf(userConfig.clientUserId.toString())

        if (key == getPasscodeArray()) {
            lockedChatsCache = HashSet(list)
        }

        return list
    }

    fun isChatLocked(chatId: Long): Boolean {
        if (chatId == 0L || !CherrygramPrivacyConfig.askBiometricsToOpenChat) return false

        if (lockedChatsCache == null) {
            getArrayList(getPasscodeArray())
        }

        val idStr = chatId.toString()
        return lockedChatsCache?.contains(idStr) == true || lockedChatsCache?.contains("-$idStr") == true
    }

    fun isChatLocked(messageObject: MessageObject): Boolean {
        return CherrygramPrivacyConfig.askBiometricsToOpenChat && messageObject.messageOwner.message != null
                && !messageObject.isStoryReactionPush && !messageObject.isStoryPush
                && !messageObject.isStoryMentionPush && !messageObject.isStoryPushHidden
                && isChatLocked(messageObject.chatId)
    }

    fun isEncryptedChat(chatId: Long): Boolean {
        if (CherrygramPrivacyConfig.askBiometricsToOpenEncrypted) {
            val encID = DialogObject.getEncryptedChatId(chatId)
            val encryptedChat = messagesController.getEncryptedChat(encID)
            return encryptedChat != null
        } else {
            return false
        }
    }

    fun isEncryptedChat(messageObject: MessageObject): Boolean {
        if (CherrygramPrivacyConfig.askBiometricsToOpenEncrypted) {
            val encID = DialogObject.getEncryptedChatId(messageObject.dialogId)
            val encryptedChat = messagesController.getEncryptedChat(encID)
            return messageObject.messageOwner.message != null
                    && !messageObject.isStoryReactionPush && !messageObject.isStoryPush
                    && !messageObject.isStoryMentionPush && !messageObject.isStoryPushHidden
                    && encryptedChat != null
        } else {
            return false
        }
    }

    fun checkLockedChatsEntities(messageObject: MessageObject): ArrayList<MessageEntity>? {
        return checkLockedChatsEntities(messageObject, messageObject.messageOwner.entities)
    }

    fun checkLockedChatsEntities(messageObject: MessageObject, original: ArrayList<MessageEntity>?): ArrayList<MessageEntity>? {
        return if (isChatLocked(messageObject) || isEncryptedChat(messageObject)) {
            val entities = original?.let { ArrayList(it) }
            val spoiler = TL_messageEntitySpoiler()
            spoiler.offset = 0
            spoiler.length = messageObject.messageOwner.message.length
            entities?.add(spoiler)
            entities
        } else {
            original
        }
    }

    private var spoilerChars: CharArray = charArrayOf(
        '⠌', '⡢', '⢑', '⠨', '⠥', '⠮', '⡑'
    )

    fun replaceStringToSpoilers(originalText: String?, force: Boolean): String? {
        if (originalText == null) {
            return null
        }
        return if (CherrygramPrivacyConfig.askBiometricsToOpenArchive || force) {
            val useRandomBraille = /*Random.nextBoolean()*/ false
            if (CherrygramFirebaseConfig.useBrailleSpoiler && useRandomBraille) {
                toBrailleSpoiler(originalText)
            } else {
                val stringBuilder = StringBuilder(originalText)
                for (i in originalText.indices) {
                    stringBuilder.setCharAt(i, spoilerChars[i % spoilerChars.size])
                }
                stringBuilder.toString()
            }
        } else {
            originalText
        }
    }

    private fun toBrailleSpoiler(input: String?): String {
        if (input.isNullOrEmpty()) return ""

        val sb = StringBuilder(input.length)
        for (char in input) {
            if (char.isWhitespace()) {
                sb.append(char)
            } else {
                val brailleCode = 0x2801 + Random.nextInt(255)
                sb.append(brailleCode.toChar())
            }
        }
        return sb.toString()
    }

    fun replaceStringToSpoilers(originalText: CharSequence?): SpannableStringBuilder {
        if (originalText == null) {
            return SpannableStringBuilder("")
        }

        val spannable = SpannableStringBuilder(originalText)

        val run = TextStyleSpan.TextStyleRun()
        run.flags = run.flags or TextStyleSpan.FLAG_STYLE_SPOILER
        run.start = 0
        run.end = spannable.length

        spannable.setSpan(
            TextStyleSpan(run),
            0,
            spannable.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )

        return spannable
    }

    fun getLockedChatsCount(): Int {
        return getArrayList(getPasscodeArray()).size
    }

    fun shouldRequireBiometrics(userID: Long, chatID: Long, encID: Long): Boolean {
        val lockedChat = (userID != 0L && isChatLocked(userID)) || (chatID != 0L && isChatLocked(chatID))

        val encryptedChat = encID != 0L && isEncryptedChat(encID)

        return (lockedChat && shouldRequireBiometricsToOpenChats()) || (encryptedChat && shouldRequireBiometricsToOpenEncryptedChats())
    }

    fun shouldRequireBiometricsToOpenChats(): Boolean {
        return CherrygramPrivacyConfig.askBiometricsToOpenChat && checkBiometricAvailable()
    }

    fun shouldRequireBiometricsToOpenEncryptedChats(): Boolean {
        return CherrygramPrivacyConfig.askBiometricsToOpenEncrypted && checkBiometricAvailable()
    }

    fun askPasscodeBeforeDelete(): Boolean {
        return CherrygramPrivacyConfig.askPasscodeBeforeDelete && checkBiometricAvailable()
    }

    fun checkBiometricAvailable(): Boolean {
        val hasBiometrics = CGBiometricPrompt.hasBiometricEnrolled()
        if (!hasBiometrics) return false

        val hasFingerprints = CGBiometricPrompt.hasEnrolledFingerprints()
        return if (hasFingerprints) {
            FingerprintController.isKeyReady() && !FingerprintController.checkDeviceFingerprintsChanged()
        } else {
            true
        }
    }

}