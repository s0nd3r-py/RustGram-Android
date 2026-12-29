package me.s0nd3r.rustgram.features

import android.app.Activity
import android.content.SharedPreferences
import me.s0nd3r.rustgram.presence.RustPresenceManager
import me.s0nd3r.rustgram.presence.RustPresenceSync
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.UserConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramExperimentalConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramMessagesConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramPrivacyConfig
import uz.unnarsx.cherrygram.preferences.boolean
import uz.unnarsx.cherrygram.preferences.int
import uz.unnarsx.cherrygram.preferences.long
import uz.unnarsx.cherrygram.preferences.string

/**
 * Central state manager for RustGram Vanilla Mode, 1-tap Presets, Per-Chat Overrides,
 * Text Macros, Quick Snippets, Automation triggers, Focus Timer, and Config Changelog.
 */
object RustControlCenterConfig {

    private val mainPrefs: SharedPreferences =
        ApplicationLoader.applicationContext.getSharedPreferences("mainconfig", Activity.MODE_PRIVATE)
    private val overridePrefs: SharedPreferences =
        ApplicationLoader.applicationContext.getSharedPreferences("rustgram_chat_overrides", Activity.MODE_PRIVATE)

    // Accessed from background avatar rendering as well as the UI thread.
    private const val VANILLA_KEY = "RG_VanillaMode_v1"
    @JvmStatic
    @Volatile
    var vanillaModeEnabled = mainPrefs.getBoolean(VANILLA_KEY, false)
        set(value) {
            if (field == value) return
            field = value
            mainPrefs.edit().putBoolean(VANILLA_KEY, value).apply()
            if (value) stopSharing()
        }

    // Compose, Privacy & Guard Toggles (Section 4.4 - 4.8)
    @JvmStatic
    var showCharCounter by mainPrefs.boolean("RG_ShowCharCounter_v1", false)
    @JvmStatic
    var enableTextMacros by mainPrefs.boolean("RG_EnableTextMacros_v1", false)
    @JvmStatic
    var textMacrosJson by mainPrefs.string(
        "RG_TextMacrosJson_v1",
        """{";shrug":"¯\\_(ツ)_/¯",";ty":"Спасибо!",";ok":"Понял, принято",";omw":"Уже в пути"}"""
    )
    @JvmStatic
    var quickSnippetsJson by mainPrefs.string(
        "RG_QuickSnippetsJson_v1",
        """["Буду через 5 минут","Ок, договорились","Проверю и отпишу"]"""
    )
    @JvmStatic
    var confirmSendLargeChat by mainPrefs.boolean("RG_ConfirmLargeChat_v1", false)
    @JvmStatic
    var largeChatThreshold by mainPrefs.int("RG_LargeChatThreshold_v1", 50)
    @JvmStatic
    var nightSendGuard by mainPrefs.boolean("RG_NightSendGuard_v1", false)
    @JvmStatic
    var streamerPrivacyMode by mainPrefs.boolean("RG_StreamerPrivacy_v1", false)
    @JvmStatic
    var minimalistNoNoiseMode by mainPrefs.boolean("RG_MinimalistMode_v1", false)
    @JvmStatic
    var rememberVoiceSpeed by mainPrefs.boolean("RG_RememberVoiceSpeed_v1", true)
    @JvmStatic
    var savedVoiceSpeed by mainPrefs.int("RG_SavedVoiceSpeedX100_v1", 100)
    @JvmStatic
    var autoPauseMusicOnCall by mainPrefs.boolean("RG_AutoPauseOnCall_v1", true)
    @JvmStatic
    var confirmLargeMediaDownload by mainPrefs.boolean("RG_ConfirmLargeDownload_v1", false)
    @JvmStatic
    var markUnreadOnReply by mainPrefs.boolean("RG_ShowChatNotes_v1", true)
    @JvmStatic
    var autoHidePetOnLowFps by mainPrefs.boolean("RG_AutoHidePetLowFps_v1", true)

    // Automation & Focus Mode (Section 4.1 & 4.7)
    @JvmStatic
    var autoEcoOnLowBattery by mainPrefs.boolean("RG_AutoEcoBattery_v1", false)
    @JvmStatic
    var batteryEcoThreshold by mainPrefs.int("RG_BatteryThreshold_v1", 20)
    @JvmStatic
    var pausePresenceOnCellular by mainPrefs.boolean("RG_PausePresenceCellular_v1", false)
    @JvmStatic
    var quietScheduleEnabled by mainPrefs.boolean("RG_QuietScheduleEnabled_v1", false)
    @JvmStatic
    var quietStartHour by mainPrefs.int("RG_QuietStartHour_v1", 23)
    @JvmStatic
    var quietEndHour by mainPrefs.int("RG_QuietEndHour_v1", 7)
    @JvmStatic
    var focusModeUntilMs by mainPrefs.long("RG_FocusModeUntilMs_v1", 0L)

    // Custom Preset & Changelog
    @JvmStatic
    var activePresetId by mainPrefs.string("RG_ActivePreset_v1", "custom")
    @JvmStatic
    var customPresetSnapshotJson by mainPrefs.string("RG_CustomPresetSnapshot_v1", "")
    @JvmStatic
    var changelogJson by mainPrefs.string("RG_ChangelogJson_v1", "[]")

    // Experimental sandbox toggles
    @JvmStatic
    var expVerboseDiagnostics by mainPrefs.boolean("RG_ExpVerboseDiag_v1", false)
    @JvmStatic
    var expPetHighBounce by mainPrefs.boolean("RG_ExpPetBounce_v1", false)

    // Non-persistent runtime flags controlled by Automation / Focus Mode
    @Volatile
    @JvmField
    var runtimeBatteryEcoActive: Boolean = false

    @Volatile
    @JvmField
    var runtimeCellularSuppressed: Boolean = false

    @Volatile
    @JvmField
    var runtimeQuietScheduleActive: Boolean = false

    @JvmStatic
    fun isVanillaMode(): Boolean = vanillaModeEnabled

    @JvmStatic
    fun isFocusModeActive(): Boolean {
        val until = focusModeUntilMs
        if (until <= 0L) return false
        if (System.currentTimeMillis() >= until) {
            focusModeUntilMs = 0L
            return false
        }
        return true
    }

    @JvmStatic
    fun isPresenceSuppressedByAutomation(): Boolean {
        if (vanillaModeEnabled || isFocusModeActive()) return true
        if (runtimeBatteryEcoActive && autoEcoOnLowBattery) return true
        if (runtimeCellularSuppressed && pausePresenceOnCellular) return true
        if (runtimeQuietScheduleActive && quietScheduleEnabled) return true
        return false
    }

    @JvmStatic
    fun isPetSuppressed(dialogId: Long): Boolean {
        if (vanillaModeEnabled) return true
        if (runtimeBatteryEcoActive && autoEcoOnLowBattery) return true
        if (dialogId != 0L && getChatOverride(dialogId).disablePet) return true
        return false
    }

    // ---- Per-Chat Overrides ----

    data class ChatOverride(
        val disablePet: Boolean = false,
        val dontRead: Boolean = false,
        val dontSendTyping: Boolean = false,
        val confirmBeforeSend: Boolean = false,
        val inputLocked: Boolean = false,
        val compactMode: Boolean = false,
        val noAutoDownload: Boolean = false,
        val note: String = ""
    ) {
        fun isDefault(): Boolean =
            !disablePet && !dontRead && !dontSendTyping && !confirmBeforeSend &&
                !inputLocked && !compactMode && !noAutoDownload && note.isEmpty()

        fun toJson(): JSONObject = JSONObject().apply {
            if (disablePet) put("disablePet", true)
            if (dontRead) put("dontRead", true)
            if (dontSendTyping) put("dontSendTyping", true)
            if (confirmBeforeSend) put("confirmBeforeSend", true)
            if (inputLocked) put("inputLocked", true)
            if (compactMode) put("compactMode", true)
            if (noAutoDownload) put("noAutoDownload", true)
            if (note.isNotEmpty()) put("note", note)
        }

        companion object {
            fun fromJson(obj: JSONObject): ChatOverride = ChatOverride(
                disablePet = obj.optBoolean("disablePet", false),
                dontRead = obj.optBoolean("dontRead", false),
                dontSendTyping = obj.optBoolean("dontSendTyping", false),
                confirmBeforeSend = obj.optBoolean("confirmBeforeSend", false),
                inputLocked = obj.optBoolean("inputLocked", false),
                compactMode = obj.optBoolean("compactMode", false),
                noAutoDownload = obj.optBoolean("noAutoDownload", false),
                note = obj.optString("note", "")
            )
        }
    }

    private val defaultOverride = ChatOverride()
    // Keep only explicit overrides. Visiting a chat or starting to type must not grow the map.
    @Volatile private var overrides: Map<Long, ChatOverride>? = null

    private fun overridesSnapshot(): Map<Long, ChatOverride> = overrides ?: synchronized(overridePrefs) {
        overrides ?: buildMap<Long, ChatOverride> {
            for ((key, raw) in overridePrefs.all) {
                if (!key.startsWith("dlg_") || raw !is String) continue
                val id = key.substring(4).toLongOrNull() ?: continue
                if (id == 0L) continue
                try {
                    val value = ChatOverride.fromJson(JSONObject(raw))
                    if (!value.isDefault()) put(id, value)
                } catch (_: org.json.JSONException) {
                    // A damaged entry must not hide overrides for other chats.
                }
            }
        }.also { overrides = it }
    }

    @JvmStatic
    fun getChatOverride(dialogId: Long): ChatOverride =
        if (dialogId == 0L) defaultOverride else overridesSnapshot()[dialogId] ?: defaultOverride

    @JvmStatic
    fun setChatOverride(dialogId: Long, value: ChatOverride) {
        if (dialogId == 0L) return
        synchronized(overridePrefs) {
            val current = overridesSnapshot()
            if ((current[dialogId] ?: defaultOverride) == value) return
            overrides = if (value.isDefault()) current - dialogId else current + (dialogId to value)
            overridePrefs.edit().apply {
                if (value.isDefault()) remove("dlg_$dialogId")
                else putString("dlg_$dialogId", value.toJson().toString())
            }.apply()
        }
        recordChange("chat_$dialogId", "Chat override ($dialogId)", "", if (value.isDefault()) "default" else "custom")
    }

    @JvmStatic
    fun listOverriddenDialogIds(): List<Long> = overridesSnapshot().keys.toList()

    @JvmStatic
    fun overrideCount(): Int = overridesSnapshot().size

    // ---- Text Macros & Snippets ----

    class Macro(val trigger: String, val replacement: String)
    private class MacroSnapshot(val raw: String, val entries: Array<Macro>)
    @Volatile private var cachedMacros: MacroSnapshot? = null

    private fun macros(): Array<Macro> {
        val raw = textMacrosJson
        cachedMacros?.let { if (it.raw == raw) return it.entries }
        val entries = try {
            val obj = JSONObject(raw)
            obj.keys().asSequence().filter { it.isNotBlank() }.map { Macro(it, obj.optString(it, "")) }.toList().toTypedArray()
        } catch (_: org.json.JSONException) {
            emptyArray<Macro>()
        }
        cachedMacros = MacroSnapshot(raw, entries)
        return entries
    }

    @JvmStatic
    fun findTextMacro(input: CharSequence): Macro? {
        if (input.isEmpty() || vanillaModeEnabled || !enableTextMacros) return null
        for (macro in macros()) {
            val start = input.length - macro.trigger.length
            if (start < 0 || (start > 0 && !input[start - 1].isWhitespace())) continue
            if (input.endsWith(macro.trigger)) return macro.takeIf { it.trigger != it.replacement }
        }
        return null
    }

    @JvmStatic
    fun getMacrosMap(): LinkedHashMap<String, String> =
        macros().associateTo(LinkedHashMap()) { it.trigger to it.replacement }

    @JvmStatic
    fun macroCount(): Int = macros().size

    @JvmStatic
    fun saveMacrosMap(map: Map<String, String>) {
        val obj = JSONObject()
        for ((k, v) in map) {
            if (k.isNotBlank()) obj.put(k.trim(), v)
        }
        textMacrosJson = obj.toString()
    }

    @JvmStatic
    fun getSnippetsList(): List<String> {
        return try {
            val arr = JSONArray(quickSnippetsJson)
            List(arr.length()) { arr.optString(it, "") }.filter { it.isNotEmpty() }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    @JvmStatic
    fun saveSnippetsList(list: List<String>) {
        val arr = JSONArray()
        list.filter { it.isNotBlank() }.forEach { arr.put(it.trim()) }
        quickSnippetsJson = arr.toString()
    }

    // ---- Presets ----

    const val PRESET_STOCK = "stock"
    const val PRESET_GHOST = "ghost"
    const val PRESET_MAX = "max"
    const val PRESET_ECO = "eco"
    const val PRESET_CUSTOM = "custom"

    private fun stopSharing() {
        CherrygramAppearanceConfig.revokePublishingApprovals()
        RustPresenceSync.disconnectPetRoom()
        RustPresenceManager.detectAndSyncNow()
    }

    @JvmStatic
    fun applyPreset(presetId: String): Boolean {
        val prevPreset = activePresetId
        when (presetId) {
            PRESET_STOCK -> {
                if (vanillaModeEnabled) stopSharing() else vanillaModeEnabled = true
                minimalistNoNoiseMode = false
                CherrygramAppearanceConfig.drawSnowInActionBar = false
                CherrygramChatsConfig.drawSnowInChat = false
                CherrygramAppearanceConfig.clawdPetMode = CherrygramAppearanceConfig.CLAWD_MODE_OFF
                CherrygramMessagesConfig.blurBehindMessage = false
            }
            PRESET_GHOST -> {
                vanillaModeEnabled = false
                minimalistNoNoiseMode = true
                CherrygramPrivacyConfig.setGhostModeEnabled(true)
                CherrygramCoreConfig.hideTypingInDialogs = true
                CherrygramPrivacyConfig.stripUrlTrackers = true
                CherrygramCoreConfig.urlSafetyGuard = true
                CherrygramPrivacyConfig.hideProxySponsor = true
                stopSharing()
                CherrygramAppearanceConfig.drawSnowInActionBar = false
                CherrygramChatsConfig.drawSnowInChat = false
                streamerPrivacyMode = true
            }
            PRESET_MAX -> {
                vanillaModeEnabled = false
                minimalistNoNoiseMode = false
                CherrygramAppearanceConfig.clawdPetMode = CherrygramAppearanceConfig.CLAWD_MODE_EVERYWHERE
                CherrygramAppearanceConfig.petIdleOpacityPct = 100
                CherrygramAppearanceConfig.drawSnowInActionBar = true
                CherrygramChatsConfig.drawSnowInChat = true
                CherrygramMessagesConfig.blurBehindMessage = true
                CherrygramMessagesConfig.msgMenuNativeBlur = true
                CherrygramCoreConfig.rustPerformanceBoost = true
                CherrygramCoreConfig.highRefreshRateUnlock = true
                CherrygramMessagesConfig.disablePremStickAnim = false
                CherrygramMessagesConfig.disableReactionAnim = false
            }
            PRESET_ECO -> {
                vanillaModeEnabled = false
                minimalistNoNoiseMode = true
                CherrygramAppearanceConfig.clawdPetMode = CherrygramAppearanceConfig.CLAWD_MODE_OFF
                stopSharing()
                CherrygramAppearanceConfig.drawSnowInActionBar = false
                CherrygramChatsConfig.drawSnowInChat = false
                CherrygramMessagesConfig.blurBehindMessage = false
                CherrygramMessagesConfig.msgMenuNativeBlur = false
                CherrygramMessagesConfig.disablePremStickAnim = true
                CherrygramMessagesConfig.disablePremStickAutoPlay = true
                CherrygramMessagesConfig.disableReactionAnim = true
                CherrygramCoreConfig.scrollThrottleBackground = true
            }
            PRESET_CUSTOM -> if (!restoreCustomPresetSnapshot()) return false
            else -> return false
        }
        activePresetId = presetId
        recordChange("preset", "Preset", prevPreset, presetId)
        notifyUiChanged(reloadTheme = true)
        return true
    }

    @JvmStatic
    fun saveCustomPresetSnapshot() {
        val snap = exportCoreConfigJson().toString()
        customPresetSnapshotJson = snap
        activePresetId = PRESET_CUSTOM
        recordChange("preset_save", "Custom Preset Snapshot", "", "saved")
    }

    @JvmStatic
    fun restoreCustomPresetSnapshot(): Boolean {
        val raw = customPresetSnapshotJson
        if (raw.isBlank()) return false
        return try {
            importCoreConfigJson(JSONObject(raw), notify = false) > 0
        } catch (_: org.json.JSONException) {
            false
        }
    }

    // ---- Config Export / Import / Selective Reset ----

    // Presets and exported JSON share this boundary, including imports created by older builds.
    // Never copy a session, a per-account preference or the previous snapshot into a new one.
    private fun isPortableCoreSetting(key: String): Boolean {
        if (key.length <= 3 || key[2] != '_') return false
        val scope = key.lastIndexOf("_u")
        if (scope >= 0 && key.substring(scope + 2).toLongOrNull() != null) return false
        return when (key.substring(0, 2)) {
            "CP" -> !key.startsWith("CP_Gemini") && key != "CP_VoiceTranscriptionProvider" &&
                key != "CP_CustomChatIDSM" && key != "CP_CustomChatForSavedMessages"
            "CG" -> key != "CG_GitLab_Api_Key"
            "SP" -> key == "SP_NoProxySponsor"
            "AP", "EP" -> true
            "RG" -> !key.startsWith("RG_Worker") && !key.startsWith("RG_Banner") &&
                !key.startsWith("RG_PetRealtime") && !key.startsWith("RG_ClawdPetMode") &&
                !key.startsWith("RG_ClawdCompanion") &&
                !key.startsWith("RG_Quiet") && !key.startsWith("RG_FocusMode") &&
                !key.startsWith("RG_AutoEco") && !key.startsWith("RG_PausePresence") &&
                !key.startsWith("RG_Ghost") && !key.startsWith("RG_StreamerPrivacy") &&
                !key.startsWith("RG_NightSendGuard") && !key.startsWith("RG_Confirm") &&
                !key.startsWith("RG_TextMacrosJson") &&
                !key.startsWith("RG_Presence") && !key.startsWith("RG_SharePresence") &&
                !key.startsWith("RG_ShowOtherBanners") && !key.startsWith("RG_AcctScopedMigrated") &&
                !key.startsWith("RG_LegacyBannerOwnerUid") && !key.startsWith("RG_CustomPresetSnapshot") &&
                !key.startsWith("RG_ChangelogJson") && !key.startsWith("RG_NickFont") &&
                !key.startsWith("RG_NickColor") && !key.startsWith("RG_MyAvatarShape")
            else -> false
        }
    }

    @JvmStatic
    fun exportCoreConfigJson(): JSONObject {
        val obj = JSONObject()
        val all = mainPrefs.all
        for ((k, v) in all) {
            if (!isPortableCoreSetting(k)) continue
            when (v) {
                is Boolean, is Int, is Long, is Float, is Double, is String -> obj.put(k, v)
            }
        }
        // Dialog identifiers, notes and per-chat privacy choices stay on the device.
        return obj
    }

    @JvmStatic
    fun importCoreConfigJson(obj: JSONObject): Int = importCoreConfigJson(obj, notify = true)

    private fun importCoreConfigJson(obj: JSONObject, notify: Boolean): Int {
        var applied = 0
        val editor = mainPrefs.edit()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            // Older exports may contain _chatOverrides. Never replace local locks and notes.
            if (!isPortableCoreSetting(k)) continue
            if (k == VANILLA_KEY) {
                val enabled = obj.opt(k) as? Boolean ?: continue
                vanillaModeEnabled = enabled
                applied++
                continue
            }
            when (val v = obj.opt(k)) {
                is Boolean -> { editor.putBoolean(k, v); applied++ }
                is Int -> { editor.putInt(k, v); applied++ }
                is Long -> { editor.putLong(k, v); applied++ }
                is Double -> { editor.putFloat(k, v.toFloat()); applied++ }
                is String -> { editor.putString(k, v); applied++ }
            }
        }
        editor.apply()
        uz.unnarsx.cherrygram.preferences.SharedPrefsCache.invalidate()
        if (notify && applied > 0) notifyUiChanged()
        return applied
    }

    @JvmStatic
    fun resetCategory(category: String) {
        when (category) {
            "visuals" -> {
                vanillaModeEnabled = false
                CherrygramAppearanceConfig.drawSnowInActionBar = false
                CherrygramChatsConfig.drawSnowInChat = false
                CherrygramMessagesConfig.blurBehindMessage = true
                minimalistNoNoiseMode = false
            }
            "privacy" -> {
                CherrygramPrivacyConfig.stripUrlTrackers = true
                CherrygramCoreConfig.urlSafetyGuard = true
            }
            "pets_presence" -> {
                CherrygramAppearanceConfig.clawdPetMode = CherrygramAppearanceConfig.CLAWD_MODE_EVERYWHERE
                CherrygramAppearanceConfig.petIdleOpacityPct = 100
            }
            "all" -> {
                resetCategory("visuals")
                resetCategory("privacy")
                resetCategory("pets_presence")
                // Preserve per-chat restrictions, automation windows and personal notes.
            }
        }
        recordChange("reset_$category", "Reset: $category", "", "done")
        notifyUiChanged()
    }

    // ---- Changelog + Undo ----

    data class ChangeEntry(
        val tsMs: Long,
        val id: String,
        val label: String,
        val oldVal: String,
        val newVal: String
    )

    @JvmStatic
    fun recordChange(id: String, label: String, oldVal: String, newVal: String) {
        if (oldVal == newVal && oldVal.isNotEmpty()) return
        try {
            val arr = JSONArray(changelogJson)
            val entry = JSONObject().apply {
                put("ts", System.currentTimeMillis())
                put("id", id)
                put("label", label)
                put("old", oldVal)
                put("new", newVal)
            }
            val next = JSONArray()
            next.put(entry)
            val max = minOf(arr.length(), 49)
            for (i in 0 until max) {
                next.put(arr.get(i))
            }
            changelogJson = next.toString()
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun getChangelog(): List<ChangeEntry> {
        return try {
            val arr = JSONArray(changelogJson)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                ChangeEntry(
                    tsMs = o.optLong("ts", 0L),
                    id = o.optString("id", ""),
                    label = o.optString("label", ""),
                    oldVal = o.optString("old", ""),
                    newVal = o.optString("new", "")
                )
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    @JvmStatic
    fun clearChangelog() {
        changelogJson = "[]"
    }

    @JvmStatic
    @JvmOverloads
    fun notifyUiChanged(reloadTheme: Boolean = false) {
        val acc = UserConfig.selectedAccount
        try {
            NotificationCenter.getInstance(acc).postNotificationName(NotificationCenter.mainUserInfoChanged)
            if (reloadTheme) {
                NotificationCenter.getGlobalInstance().postNotificationName(
                    NotificationCenter.didSetNewTheme,
                    org.telegram.ui.ActionBar.Theme.isCurrentThemeNight()
                )
            }
        } catch (_: Throwable) {
        }
    }
}
