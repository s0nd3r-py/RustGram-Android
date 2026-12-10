package me.s0nd3r.rustgram.botstudio

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed AES-256-GCM vault for bot tokens and user-supplied AI API keys.
 * Redacts tokens automatically before logs are stored or displayed in UI.
 */
object BotSecretVault {

    private const val PREFS_NAME = "rustgram_bot_vault"
    private const val KEY_ALIAS = "rustgram_bot_vault_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private val TOKEN_REGEX = Regex("""\b\d{6,15}:[A-Za-z0-9_-]{24,80}\b""")

    private fun prefs(): SharedPreferences {
        return ApplicationLoader.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun getOrCreateKey(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            gen.init(spec)
            gen.generateKey()
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    private fun encrypt(plain: String): String {
        val key = getOrCreateKey() ?: return "p:${Base64.encodeToString(plain.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)}"
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val enc = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(1 + iv.size + enc.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(enc, 0, combined, 1 + iv.size, enc.size)
            "k:${Base64.encodeToString(combined, Base64.NO_WRAP)}"
        } catch (t: Throwable) {
            FileLog.e(t)
            "p:${Base64.encodeToString(plain.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)}"
        }
    }

    private fun decrypt(encoded: String?): String {
        if (encoded.isNullOrEmpty()) return ""
        return try {
            if (encoded.startsWith("p:")) {
                return String(Base64.decode(encoded.substring(2), Base64.NO_WRAP), Charsets.UTF_8)
            }
            if (!encoded.startsWith("k:")) return ""
            val key = getOrCreateKey() ?: return ""
            val raw = Base64.decode(encoded.substring(2), Base64.NO_WRAP)
            if (raw.size < 14) return ""
            val ivLen = raw[0].toInt() and 0xFF
            if (raw.size <= 1 + ivLen) return ""
            val iv = raw.copyOfRange(1, 1 + ivLen)
            val enc = raw.copyOfRange(1 + ivLen, raw.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(enc), Charsets.UTF_8)
        } catch (_: Throwable) {
            ""
        }
    }

    @JvmStatic
    fun saveBotToken(botId: String, token: String) {
        if (botId.isEmpty()) return
        val editor = prefs().edit()
        if (token.isBlank()) {
            editor.remove("tok_$botId")
        } else {
            editor.putString("tok_$botId", encrypt(token.trim()))
        }
        editor.apply()
    }

    @JvmStatic
    fun getBotToken(botId: String): String {
        if (botId.isEmpty()) return ""
        return decrypt(prefs().getString("tok_$botId", null))
    }

    @JvmStatic
    fun removeBotToken(botId: String) {
        prefs().edit().remove("tok_$botId").apply()
    }

    @JvmStatic
    fun maskToken(token: String?): String {
        if (token.isNullOrEmpty()) return "••••••••"
        val colon = token.indexOf(':')
        return if (colon > 0 && token.length > colon + 8) {
            token.substring(0, colon + 3) + "••••••••••" + token.substring(token.length - 4)
        } else if (token.length > 8) {
            token.take(4) + "••••••••" + token.takeLast(3)
        } else {
            "••••••••"
        }
    }

    @JvmStatic
    fun redactSecrets(line: String, knownToken: String? = null): String {
        var out = line
        if (!knownToken.isNullOrEmpty() && knownToken.length > 8) {
            out = out.replace(knownToken, "<BOT_TOKEN>")
        }
        return TOKEN_REGEX.replace(out, "<BOT_TOKEN>")
    }

    @JvmStatic
    fun saveAiConfig(provider: AiProviderKind, apiKey: String, model: String, customEndpoint: String) {
        prefs().edit()
            .putString("ai_provider", provider.id)
            .putString("ai_key", if (apiKey.isBlank()) "" else encrypt(apiKey.trim()))
            .putString("ai_model", model.trim())
            .putString("ai_endpoint", customEndpoint.trim())
            .apply()
    }

    @JvmStatic
    fun getAiProvider(): AiProviderKind = AiProviderKind.fromId(prefs().getString("ai_provider", null))

    @JvmStatic
    fun getAiApiKey(): String = decrypt(prefs().getString("ai_key", null))

    @JvmStatic
    fun getAiModel(): String {
        val prov = getAiProvider()
        val m = prefs().getString("ai_model", "")?.trim().orEmpty()
        return m.ifEmpty { prov.defaultModel }
    }

    @JvmStatic
    fun getAiEndpoint(): String {
        val prov = getAiProvider()
        val e = prefs().getString("ai_endpoint", "")?.trim().orEmpty()
        return e.ifEmpty { prov.defaultEndpoint }
    }
}
