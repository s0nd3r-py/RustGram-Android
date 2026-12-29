#!/usr/bin/env python3
"""Compile production banner/token slices against offline account/queue/HTTP fakes.

No Android runtime, real account, phone, native library or network is used.
Pass existing compiler jars and stdlib; no downloads or full build are performed.
"""
import argparse
import os
from pathlib import Path
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
CONFIG = JAVA / "uz/unnarsx/cherrygram/core/configs/CherrygramAppearanceConfig.kt"
SYNC = JAVA / "me/s0nd3r/rustgram/presence/RustPresenceSync.kt"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--compiler-classpath", required=True)
parser.add_argument("--stdlib", required=True)
args = parser.parse_args()


def function(source, name):
    match = re.search(r"    (?:private )?fun " + name + r"\(", source)
    if not match:
        raise AssertionError(f"Missing production function {name}")
    opening = source.index("{", match.start())
    depth = 1
    end = opening + 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[match.start():end]


models = (JAVA / "me/s0nd3r/rustgram/cosmetics/RustCosmeticsModels.kt").read_text()
cosmetics = models[models.index("data class UserCosmetics("):models.index("object CosmeticsDefaults")]
control = (JAVA / "me/s0nd3r/rustgram/features/RustControlCenterConfig.kt").read_text()
for operation in ("importCoreConfigJson", "exportCoreConfigJson"):
    assert "if (!isPortableCoreSetting(k)) continue" in function(control, operation)
portable_setting = function(control, "isPortableCoreSetting").replace("private fun", "fun")
config = CONFIG.read_text()
sync = SYNC.read_text()
ownership = config[config.index("    private fun activeAccountUid"):config.index("    /** Header start */")]
legacy = config[config.index("    var cachedWorkerTokenUid:", config.index("    /** Profile Banner & Live Presence start")):config.index("    /** Profile Banner & Live Presence finish */")]
font_start = "    @Volatile private var cachedCustomFont" if "    @Volatile private var cachedCustomFont" in config else "    var customFont:"
style_slices = [
    config[config.index("    var centerTitle:"):config.index("    var hideSearchFiled")],
    config[config.index("    var oneUI_SwitchStyle:"):config.index("    const val UI_STYLE_DEFAULT")],
    config[config.index(font_start):config.index("    var emojiPack")],
]
functions = ["httpFallback", "httpFallbackBytes", "invalidateSessionToken", "invalidateSessionTokenForOwner",
             "normalizeWorkerUrl", "validBannerVersion", "getWorkerUrl", "ensureSessionTokenBlocking", "ensureSessionTokenForOwnerBlocking",
             "syncAutoBannerFromAvatar", "pushCurrentBannerConfigAsync", "pushBannerConfigForOwnerAsync",
             "uploadCustomBannerFromPath", "uploadPreparedBannerFile", "bannerPreferencesForAccount",
             "uploadPreparedBannerInternal"]
prepared = sync[sync.index("    data class PreparedBanner("):sync.index("    private fun isGifBytes")]
# PreparedBanner is followed by unrelated utility functions in some revisions.
prepared = prepared[:prepared.index("\n    )") + len("\n    )")]
production = """
import java.io.*
import java.net.*
""" + portable_setting + "\n" + cosmetics + """
object RustAvatarShapeHelper { fun shapeKeyFromId(id: Int) = if (id == 2) "squircle" else "circle" }
object CherrygramAppearanceConfig {
 val avatarShape = 2
 val sharedPreferences = FakePrefs()
 const val BANNER_MODE_AUTO = 0
 const val BANNER_MODE_CUSTOM = 1
 const val BANNER_MODE_OFF = 2
 const val UI_STYLE_DEFAULT = 0
 const val UI_STYLE_MIUIX = 1
 const val UI_STYLE_AIOS = 2
 const val UI_STYLE_MATERIAL3 = 3
 var rustgramWorkerUrl = "https://offline.invalid"
""" + ownership + legacy + "\n".join(style_slices) + "\n}\nobject RustPresenceSync {\n const val TAG = \"test\"\n" + prepared + "\n" + "\n".join(function(sync, name) for name in functions) + """
 @Volatile private var normalizedWorker: Pair<String, String>? = null
 val transportQueue = Utilities.globalQueue
 val bannerQueue = Utilities.globalQueue
 val bannerTransportQueue = Utilities.globalQueue
 fun isVideoBytes(bytes: ByteArray) = false
 fun prepareCompressedBannerFile(path: String): PreparedBanner? = draft
 var draft: PreparedBanner? = null
}
"""
# The selected-account-free preparation contract must cover GIF, video and JPEG.
preparation = function(sync, "prepareCompressedBannerFile")
assert "CherrygramAppearanceConfig" not in preparation
assert preparation.count("gradientHex1 = gradientHex1, gradientHex2 = gradientHex2") == 3
assert sync.count("ensureSessionTokenBlocking(account)") == 0
assert "retryOn401Account" not in sync

stubs = r'''
import java.io.*
import java.net.*
class FakePrefs {
 val all = linkedMapOf<String, Any>()
 var durable = true
 var commits = 0
 fun contains(key: String) = all.containsKey(key)
 fun getString(k: String, d: String?) = all[k] as String? ?: d
 fun getInt(k: String, d: Int) = all[k] as Int? ?: d
 fun getLong(k: String, d: Long) = all[k] as Long? ?: d
 fun getFloat(k: String, d: Float) = all[k] as Float? ?: d
 fun getBoolean(k: String, d: Boolean) = all[k] as Boolean? ?: d
 fun edit() = Editor()
 inner class Editor {
  val pending = linkedMapOf<String, Any?>()
  fun putString(k: String, v: String?) = apply { pending[k] = v }
  fun putInt(k: String, v: Int) = apply { pending[k] = v }
  fun putLong(k: String, v: Long) = apply { pending[k] = v }
  fun putFloat(k: String, v: Float) = apply { pending[k] = v }
  fun putBoolean(k: String, v: Boolean) = apply { pending[k] = v }
  fun commit(): Boolean { commits++; apply(); return durable }
  fun apply() { pending.forEach { (key, value) -> if (value == null) all.remove(key) else all[key] = value } }
 }
}
class UserConfig(@get:JvmName("clientUid") var clientUserId: Long) {
 fun getClientUserId() = clientUserId
 companion object {
  var selectedAccount = 0
  val accounts = arrayOf(UserConfig(101), UserConfig(202), UserConfig(0))
  fun getInstance(account: Int) = accounts[account]
 }
}
object Utilities { val globalQueue = Queue() }
class Queue {
 val work = ArrayDeque<() -> Unit>()
 fun postRunnable(r: () -> Unit) { work.addLast(r) }
 fun drain() { while(work.isNotEmpty()) work.removeFirst()() }
}
object AndroidUtilities { fun runOnUIThread(r: () -> Unit) { r() } }
object ApplicationLoader { lateinit var dir: File; fun getFilesDirFixed() = dir }
object BuildVars { const val RUSTGRAM_WORKER_URL = "https://offline.invalid" }
object RustFontController { const val FONT_DEFAULT = 0; const val FONT_UNBOUNDED = 6 }
object InterfaceStyle {
 var style = 2
 fun current() = style
 fun isMiuix() = style == 1
 fun isModern() = style == 1 || style == 3
}
object Log {
 fun i(tag: String, s: String) = Unit
 fun w(tag: String, s: String, t: Throwable? = null) = Unit
 fun e(tag: String, s: String, t: Throwable? = null) = Unit
}
class Bitmap(val isRecycled: Boolean = false)
class JSONObject(raw: String = "") {
 val values = linkedMapOf<String, Any>()
 fun put(k: String, v: Any): JSONObject { values[k] = v; return this }
 fun optString(k: String, d: String) = values[k] as String? ?: d
 fun optJSONObject(k: String): JSONObject? = null
 override fun toString() = values.toString()
}
object RustNativeBridge {
 var registerHook: (Long, String) -> String? = { uid, _ -> "token-$uid" }
 var uploadHook: (Long) -> String? = { "version-$it" }
 var syncHook: (Long, String, String) -> Boolean = { _, _, _ -> true }
 var invalidated: Triple<String, Long, String>? = null
 fun nativePresenceInvalidateSession(url: String, uid: Long, token: String) { invalidated = Triple(url, uid, token) }
 fun nativePresenceRegisterSession(url: String, uid: Long, cached: String) = registerHook(uid, cached)
 fun nativeBannerUploadImage(url: String, uid: Long, token: String, g1: String, g2: String, bytes: ByteArray) = uploadHook(uid)
 fun nativeBannerSyncIfChanged(url: String, uid: Long, token: String, json: String) = syncHook(uid, token, json)
 fun nativeExtractBannerGradient(bitmap: Bitmap) = "#111111|#222222"
}
object OfflineHttp : URLStreamHandler() {
 var requests = 0
 val bearers = mutableListOf<String?>()
 var onUnauthorized: () -> Unit = { UserConfig.selectedAccount = 1 }
 override fun openConnection(url: URL): URLConnection = object : HttpURLConnection(url) {
  val bytes = ByteArrayOutputStream()
  override fun connect() = Unit
  override fun disconnect() = Unit
  override fun usingProxy() = false
  override fun getOutputStream(): OutputStream = bytes
  override fun getResponseCode(): Int {
   requests++; bearers.add(getRequestProperty("Authorization"))
   if (requests % 2 == 1) {
    onUnauthorized()
    return 401
   }
   return 200
  }
  override fun getInputStream(): InputStream = ByteArrayInputStream("{}".toByteArray())
  override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
 }
}
'''

test = r'''
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.net.URL
fun main(args: Array<String>) {
 ApplicationLoader.dir = File(args[0])
 if(args.size > 1) { persistentMigrationFixture(args[1]); return }
 for (key in listOf("RG_WorkerToken_v1_u101", "RG_WorkerTokUid_v1", "RG_WorkerToken_v1",
                    "RG_WorkerOrigin_v2_u202", "RG_WorkerUrl_v1", "RG_CustomPresetSnapshot_v1",
                    "RG_ChangelogJson_v1", "RG_BannerTgRef_v1", "RG_BannerLocalPath_v1_u101",
                    "RG_SharePresence_v1", "RG_LegacyBannerOwnerUid_v1", "RG_PresenceMusic_v1_u101",
                    "CP_GeminiApiKey", "CP_GeminiProxyAddress", "CP_GeminiProxyPassword", "CP_GeminiBaseUrl",
                    "CG_GitLab_Api_Key", "SP_AskBiometricsToOpenChat", "SP_AllowSystemPasscode",
                    "SP_HideArchiveFromChatsList", "CP_VoiceTranscriptionProvider", "CP_CustomChatIDSM",
                    "RG_PetRealtimeSync_v1", "RG_PresenceApproval_v2_u101", "_chatOverrides",
                    "RG_ClawdCompanionDlg_123", "RG_ClawdCompanionMode_v3",
                    "RG_NickFont_v1_u202", "RG_MyAvatarShape_v1", "RG_FutureSetting_v1_u101", "foreign")) {
     check(!isPortableCoreSetting(key)) { "private setting accepted: $key" }
 }
 for (key in listOf("RG_AvatarShape_v2", "RG_VanillaMode_v1", "CP_HideStories", "AP_CustomFont")) {
     check(isPortableCoreSetting(key)) { "portable setting rejected: $key" }
 }
 URL.setURLStreamHandlerFactory { protocol -> if(protocol == "https") OfflineHttp else null }
 val raw = CherrygramAppearanceConfig.sharedPreferences
 raw.edit().putString("RG_BannerGrad1_v1", "legacy-A")
  .putString("RG_BannerGrad2_v1", "legacy-two")
  .putString("RG_BannerGrad1_v1_u101", "explicit-A").apply()
 UserConfig.selectedAccount = 1
 val b = CherrygramAppearanceConfig.forOwnerUid(202)
 check(b.bannerGradientHex1 == "#2C6FB8") { "legacy leaked to nonzero account" }
 val a = CherrygramAppearanceConfig.forOwnerUid(101)
 check(a.bannerGradientHex1 == "explicit-A" && a.bannerGradientHex2 == "legacy-two")
 check(raw.getBoolean("RG_AcctScopedMigrated_v1_u101", false))
 val draft = UserCosmetics(uid = 101, avatarShape = "heart", color = "#123ABC", font = "lora", bannerEffect = "snow")
 a.saveLocalCosmetics(draft)
 check(a.localCosmetics() == draft && b.localCosmetics() == null)
 check(runCatching { b.saveLocalCosmetics(draft) }.exceptionOrNull() is IllegalArgumentException)
 b.saveLocalCosmetics(draft.copy(uid = 202, avatarShape = "circle"))
 a.saveLocalCosmetics(null)
 check(a.localCosmetics() == null && b.localCosmetics()?.avatarShape == "circle")
 println("PASS local cosmetic drafts: separate owners, rejected cross-owner writes, publication clears only A")
 val origin = RustPresenceSync.getWorkerUrl()
 val otherOrigin = "https://other.invalid"
 raw.edit().putBoolean("RG_SharePresence_v1_u101", true).putBoolean("RG_PetRealtimeSync_v1", true).apply()
 check(!a.sharePresenceEnabled && !a.petRealtimeSync && !a.canPublishPresence("none", origin))
 a.approvePresence(otherOrigin)
 check(!a.sharePresenceEnabled)
 a.approvePresence(origin)
 a.approvePetSync(origin)
 a.approveAutoBanner(origin)
 check(a.petRealtimeSync && a.canPublishAutoBanner(origin) && a.canPublishPresence("voice", origin))
 check(!a.canPublishPresence("game", origin) && !a.canPublishPresence("music", origin))
 check(!a.canPublishPresence("voice", otherOrigin) && !b.petRealtimeSync && !b.sharePresenceEnabled)
 a.approvePresence(null)
 check(!a.canPublishPresence("voice", origin) && a.canPublishPresence("none", origin))
 a.finishPresenceClear(origin)
 check(!a.canPublishPresence("none", origin))
 b.approvePresence(origin)
 CherrygramAppearanceConfig.revokePublishingApprovals(newOrigin = otherOrigin)
 check(!a.petRealtimeSync && !b.sharePresenceEnabled && !a.canPublishAutoBanner(origin))
 check(!b.canPublishPresence("none", origin))
 println("PASS publishing requires explicit owner and origin approval, independent of legacy flags")
 b.bannerImageVersion = "B-version"; b.bannerScale = 1.7f
 b.cachedWorkerTokenUid = "202"; b.cachedWorkerSessionToken = "B-token"
 val bBefore = raw.all.filterKeys { it.endsWith("_u202") }
 // Token registration changes selected account while its native call is pending.
 UserConfig.selectedAccount = 0
 RustNativeBridge.registerHook = { uid, cached ->
  check(uid == 101L && cached.isEmpty()); UserConfig.selectedAccount = 1; "A-token"
 }
 check(RustPresenceSync.ensureSessionTokenBlocking(0) == "A-token")
 check(a.cachedWorkerSessionToken == "A-token" && a.cachedWorkerTokenUid == "101")
 check(raw.all.filterKeys { it.endsWith("_u202") } == bBefore)
 println("PASS token registration: A pending -> select B -> only A cache written")
 RustNativeBridge.registerHook = { uid, cached -> check(uid == 101L); cached.ifEmpty { "A-fresh" } }
 val input = File(ApplicationLoader.dir, "fake-banner.jpg").apply { writeBytes(byteArrayOf(1,2,3)) }
 val managed = File(ApplicationLoader.dir, "rust_cache").apply { mkdirs() }
 val retired = File(managed, "profile_banner_123.gif").apply { writeText("previous") }
 a.bannerLocalCachePath = retired.absolutePath
 val prepared = RustPresenceSync.PreparedBanner(input, 2, 2, "preview-A", gradientHex1="#AAAAAA", gradientHex2="#BBBBBB")
 val synced = mutableListOf<Triple<Long, String, String>>()
 RustNativeBridge.syncHook = { uid, token, json -> synced.add(Triple(uid, token, json)); true }
 RustNativeBridge.uploadHook = { uid ->
  check(uid == 101L); UserConfig.selectedAccount = 1; "A-upload"
 }
 var success = false
 UserConfig.selectedAccount = 0
 RustPresenceSync.uploadPreparedBannerFile(0, prepared, 1.2f, .3f, -.2f) { success = it }
 // Account slot changes as well as selectedAccount after queueing: UID must stay A.
 UserConfig.accounts[0].clientUserId = 303
 UserConfig.selectedAccount = 1
 Utilities.globalQueue.drain()
 check(!retired.exists() && raw.commits == 1 && input.isFile)
 check(success && a.bannerImageVersion == "A-upload" && a.bannerPreviewB64 == "preview-A")
 check(a.profileBannerMode == 1 && a.bannerScale == 1.2f && a.bannerOffsetX == .3f && a.bannerOffsetY == -.2f)
 check(a.bannerGradientHex1 == "#AAAAAA" && a.bannerLocalCachePath == input.absolutePath)
 check(synced.single().first == 101L && synced.single().second == "A-token")
 check(synced.single().third.contains("image_version=A-upload"))
 check(raw.all.filterKeys { it.endsWith("_u202") } == bBefore)
 check(raw.all.keys.none { it.endsWith("_u303") })
 println("PASS queued upload: immutable A UID survives selection and account-slot changes; sync payload belongs to A")
 UserConfig.accounts[0].clientUserId = 101
 synced.clear()
 // Explicit account must win even when selected B before push is called.
 RustPresenceSync.pushCurrentBannerConfigAsync(0)
 Utilities.globalQueue.drain()
 check(synced.single().first == 101L && synced.single().third.contains("image_version=A-upload"))
 println("PASS push(account A) while B selected: A banner read and A token used")
 RustNativeBridge.syncHook = { _, _, _ -> false }
 RustNativeBridge.registerHook = { uid, cached -> check(uid == 101L); cached.ifEmpty { "A-refreshed" } }
 RustPresenceSync.pushCurrentBannerConfigAsync(0)
 Utilities.globalQueue.drain()
 check(OfflineHttp.requests == 2 && OfflineHttp.bearers == listOf("Bearer A-token", "Bearer A-refreshed"))
 check(a.cachedWorkerSessionToken == "A-refreshed")
 check(raw.all.filterKeys { it.endsWith("_u202") } == bBefore)
 check(RustNativeBridge.invalidated == Triple("https://offline.invalid", 101L, "A-token"))
 a.clearRejectedToken("https://offline.invalid", "A-token")
 check(a.workerToken("https://offline.invalid") == "A-refreshed")
 println("PASS offline HTTP 401: invalidate/re-register/retry stays A while B selected")
 check(RustPresenceSync.normalizeWorkerUrl("HTTPS://OFFLINE.INVALID:443/") == "https://offline.invalid")
 check(RustPresenceSync.normalizeWorkerUrl("https://offline.invalid:8443") == "https://offline.invalid:8443")
 listOf("http://offline.invalid", "https://name@offline.invalid", "https://offline.invalid/other",
     "https://offline.invalid#url", "https://offline.invalid?src=1", "https://offline.invalid:0").forEach {
   check(RustPresenceSync.normalizeWorkerUrl(it) == null)
 }
 CherrygramAppearanceConfig.rustgramWorkerUrl = "https://other.invalid"
 RustNativeBridge.registerHook = { uid, cached ->
  check(uid == 101L && cached.isEmpty())
  CherrygramAppearanceConfig.rustgramWorkerUrl = "https://offline.invalid"
  "stale-other-session"
 }
 check(RustPresenceSync.ensureSessionTokenBlocking(0) == null)
 check(a.workerToken("https://offline.invalid") == "A-refreshed" && a.workerToken("https://other.invalid").isEmpty())
 RustNativeBridge.registerHook = { uid, cached -> check(uid == 101L); cached.ifEmpty { "A-refreshed" } }
 println("PASS HTTPS origin changes hide old tokens and discard a stale registration response")
 val beforeInvalid = raw.all.toMap()
 RustPresenceSync.uploadPreparedBannerFile(2, prepared, 1f, 0f, 0f) { check(!it) }
 Utilities.globalQueue.drain()
 check(raw.all == beforeInvalid)
 println("PASS inactive account: no banner/token preference writes")
 val tooLarge = File(ApplicationLoader.dir, "oversize-banner.jpg")
 java.io.RandomAccessFile(tooLarge, "rw").use { it.setLength(3L * 1024 * 1024 + 1) }
 var rejections = 0
 val previousUid = UserConfig.accounts[0].clientUserId
 UserConfig.accounts[0].clientUserId = 101L
 RustNativeBridge.uploadHook = { error("invalid upload reached the native bridge") }
 RustPresenceSync.uploadPreparedBannerFile(0, prepared.copy(fullFile = tooLarge), 1f, 0f, 0f) { check(!it); rejections++ }
 RustPresenceSync.uploadPreparedBannerFile(0, prepared, Float.NaN, 0f, 0f) { check(!it); rejections++ }
 Utilities.globalQueue.drain()
 UserConfig.accounts[0].clientUserId = previousUid
 check(rejections == 2 && raw.all == beforeInvalid)
 println("PASS oversized file and non-finite crop do not reach upload or mutate account state")
 // Legacy UI properties remain selected-account based with original defaults.
 check(CherrygramAppearanceConfig.bannerImageVersion == "B-version")
 check(CherrygramAppearanceConfig.bannerScale == 1.7f)
 println("PASS legacy migration preserves explicit A keys; B defaults isolated; legacy UI API preserved")
 val config = CherrygramAppearanceConfig
 val beforeStyles = raw.all.toMap()
 for(style in listOf(2, 1, 3, 2)) {
  InterfaceStyle.style = style
  check(config.centerTitle == (style == 2))
  check(config.disableDividers == (style == 1))
  check(config.oneUI_SwitchStyle == (style == 1))
  check(config.glareEffectsType == (if(style == 2) 1 else 0))
  check(config.customFont == 6)
  check(raw.all == beforeStyles) { "style defaults persisted a derived value" }
 }
 for(style in listOf(1, 3, 2)) {
  InterfaceStyle.style = style
  // Save both boolean directions; a saved value equal to a legacy default is explicit too.
  for(value in listOf(true, false)) {
   config.centerTitle = value; config.disableDividers = value; config.oneUI_SwitchStyle = value
   config.glareEffectsType = 2; config.customFont = 7
   val saved = raw.all.toMap()
   for(readStyle in listOf(1, 3, 2)) {
    InterfaceStyle.style = readStyle
    check(config.centerTitle == value && config.disableDividers == value && config.oneUI_SwitchStyle == value)
    check(config.glareEffectsType == 2 && config.customFont == 7)
    check(raw.all == saved)
   }
  }
 }
 println("PASS style defaults: MIUIX/Material native font and left titles/glare off; explicit true/false/font/glare preserved across styles; reads never write")
 // A failed preference commit must not retire the last durable source.
 a.bannerLocalCachePath = "shared"; b.bannerLocalCachePath = "shared"
 fun replace(path: String) = a.replaceCustomBanner("new", path, "", "#CCCCCC", "#AAAAAA", 1f, 0f, 0f)
 check(replace("first") == null && b.bannerLocalCachePath == "shared")
 raw.durable = false
 check(replace("second") == null)
 raw.durable = true
 check(replace("second") == null)
 check(replace("third") == "second")
 println("PASS source retirement: atomic upload, unchanged/shared references and failed writes preserve old files")
 // An avatar update belongs to the account and server approved when it was queued.
 raw.all.clear()
 UserConfig.accounts[0].clientUserId = 101
 UserConfig.selectedAccount = 0
 RustNativeBridge.registerHook = { uid, _ -> check(uid == 101L); "auto-token" }
 synced.clear()
 RustNativeBridge.syncHook = { uid, token, json -> synced.add(Triple(uid, token, json)); true }
 val avatar = Bitmap()
 check(RustPresenceSync.syncAutoBannerFromAvatar(0, Bitmap(true)) == null)
 check(RustPresenceSync.syncAutoBannerFromAvatar(0, avatar) == "#111111|#222222")
 check(a.autoBannerGradient == "#111111|#222222" && b.autoBannerGradient == null)
 check(a.bannerGradientHex1 == "#2C6FB8" && Utilities.globalQueue.work.isEmpty())
 a.approveAutoBanner(origin)
 RustPresenceSync.syncAutoBannerFromAvatar(0, avatar)
 a.approveAutoBanner(null)
 Utilities.globalQueue.drain()
 check(synced.isEmpty())
 a.approveAutoBanner(origin)
 RustPresenceSync.syncAutoBannerFromAvatar(0, avatar)
 UserConfig.selectedAccount = 1
 Utilities.globalQueue.drain()
 check(synced.isEmpty())
 UserConfig.selectedAccount = 0
 RustPresenceSync.syncAutoBannerFromAvatar(0, avatar)
 CherrygramAppearanceConfig.rustgramWorkerUrl = otherOrigin
 Utilities.globalQueue.drain()
 check(synced.isEmpty() && RustPresenceSync.getWorkerUrl() == otherOrigin)
 CherrygramAppearanceConfig.rustgramWorkerUrl = origin
 repeat(2) { RustPresenceSync.syncAutoBannerFromAvatar(0, avatar) }
 Utilities.globalQueue.drain()
 check(synced.single().first == 101L && synced.single().third.contains("gradient_hex_1=#111111"))
 check(!synced.single().third.contains("image_version") && !synced.single().third.contains("offset_x"))
 RustPresenceSync.syncAutoBannerFromAvatar(0, avatar)
 check(Utilities.globalQueue.work.isEmpty())
 println("PASS automatic palette: one account, no stale or repeated publication, no cross-mode colors")
 // Revocation while a fallback is awaiting HTTP 401 must prevent a second publication.
 a.approveAutoBanner(null)
 a.approveAutoBanner(origin)
 RustNativeBridge.syncHook = { _, _, _ -> false }
 val invalidatedBefore = RustNativeBridge.invalidated
 val publishedBefore = OfflineHttp.requests
 OfflineHttp.onUnauthorized = { a.approveAutoBanner(null) }
 RustPresenceSync.syncAutoBannerFromAvatar(0, avatar)
 Utilities.globalQueue.drain()
 check(OfflineHttp.requests == publishedBefore + 1 && !a.canPublishAutoBanner(origin))
 check(RustNativeBridge.invalidated == invalidatedBefore && a.workerToken(origin) == "auto-token")
 println("PASS revoked automatic palette cannot retry or refresh the account session after HTTP 401")
 // Fresh installations: PUBLIC entrypoints must claim/migrate before their queue runs.
 for(fromPath in listOf(false, true)) {
  raw.all.clear()
  UserConfig.accounts[0].clientUserId = 101
  UserConfig.selectedAccount = 0
  raw.edit().putString("RG_BannerGrad1_v1", "legacy-first")
   .putBoolean("RG_SharePresence_v1", false)
   .putString("RG_PresenceExcludedGames_v1", "legacy-game")
   .putString("RG_BannerGrad2_v1_u101", "explicit-first").apply()
  RustNativeBridge.registerHook = { uid, _ -> check(uid == 101L); "first-token" }
  RustNativeBridge.uploadHook = { uid -> check(uid == 101L); "first-version" }
  RustNativeBridge.syncHook = { uid, _, _ -> check(uid == 101L); true }
  RustPresenceSync.draft = prepared
  if(fromPath) RustPresenceSync.uploadCustomBannerFromPath(0, input.absolutePath, 1f, 0f, 0f) { check(it) }
  else RustPresenceSync.uploadPreparedBannerFile(0, prepared, 1f, 0f, 0f) { check(it) }
  check(raw.getLong("RG_LegacyBannerOwnerUid_v1", 0) == 101L) { "owner not initialized before queue" }
  check(raw.getString("RG_BannerGrad1_v1_u101", "") == "legacy-first")
  check(raw.getString("RG_BannerGrad2_v1_u101", "") == "explicit-first")
  check(!raw.getBoolean("RG_SharePresence_v1_u101", true))
  UserConfig.accounts[0].clientUserId = 303
  UserConfig.selectedAccount = 1
  val replacement = CherrygramAppearanceConfig.forOwnerUid(303)
  check(replacement.bannerGradientHex1 == "#2C6FB8")
  check(raw.all.keys.none { it.endsWith("_u303") })
  Utilities.globalQueue.drain()
  check(raw.getString("RG_BannerImageVer_v1_u101", "") == "first-version")
  check(raw.all.keys.none { it.endsWith("_u303") })
  check(raw.getString("RG_BannerGrad1_v1", "") == "legacy-first")
 }
 println("PASS both public uploads: first migration completes before queue; slot reuse cannot claim legacy banner/token/presence set")
 for(historical in listOf(listOf(101L), listOf(101L, 202L))) {
  raw.all.clear()
  raw.edit().putString("RG_WorkerToken_v1", "legacy-secret")
   .putString("RG_BannerImageVer_v1_u303", "explicit-303").apply()
  historical.forEach { raw.edit().putBoolean("RG_AcctScopedMigrated_v1_u$it", true).apply() }
  UserConfig.accounts[0].clientUserId = 303
  val replacement = CherrygramAppearanceConfig.forOwnerUid(303)
  check(replacement.cachedWorkerSessionToken.isEmpty() && replacement.bannerImageVersion == "explicit-303")
  check(raw.getLong("RG_LegacyBannerOwnerUid_v1", 0) == if(historical.size == 1) 101L else -1L)
  check(raw.getString("RG_WorkerToken_v1", "") == "legacy-secret")
  check(raw.all.keys.filter { it.endsWith("_u303") } == listOf("RG_BannerImageVer_v1_u303"))
 }
 println("PASS historical migration flags: unique owner inferred; ambiguous history consumed without copying; legacy bytes/explicit scoped values preserved")
}

fun persistentMigrationFixture(phase: String) {
 val raw = CherrygramAppearanceConfig.sharedPreferences
 val storage = File(ApplicationLoader.dir, "fake-prefs.ser")
 if(phase == "migration-seed") {
  raw.edit().putString("RG_WorkerToken_v1", "legacy-token-A")
   .putString("RG_BannerGrad1_v1", "legacy-gradient-A")
   .putBoolean("RG_SharePresence_v1", false)
   .putString("RG_BannerGrad1_v1_u101", "explicit-A").apply()
  val a = CherrygramAppearanceConfig.forOwnerUid(101)
  check(a.cachedWorkerSessionToken == "legacy-token-A" && a.bannerGradientHex1 == "explicit-A")
  ObjectOutputStream(storage.outputStream()).use { it.writeObject(HashMap(raw.all)) }
  println("PASS durable migration seed: owner101 consumed once; explicit scoped preference preserved")
 } else {
  @Suppress("UNCHECKED_CAST")
  val persisted = ObjectInputStream(storage.inputStream()).use { it.readObject() as Map<String, Any> }
  raw.all.putAll(persisted)
  UserConfig.accounts[0].clientUserId = 303
  val replacement = CherrygramAppearanceConfig.forOwnerUid(303)
  check(replacement.cachedWorkerSessionToken.isEmpty() && replacement.bannerGradientHex1 == "#2C6FB8")
  check(raw.all.keys.none { it.endsWith("_u303") })
  check(raw.all == persisted)
  println("PASS fresh JVM restart: persistent consumed-owner marker prevents slot0 login303 from inheriting A legacy token/banner/presence")
 }
}
'''

with tempfile.TemporaryDirectory(prefix="rustgram-banner-isolation-") as directory:
    tmp = Path(directory)
    for name, text in {"Production.kt": production, "Stubs.kt": stubs, "Test.kt": test}.items():
        (tmp / name).write_text(text)
    # Production getWorkerUrl references the real BuildVars package only.
    (tmp / "BuildVars.kt").write_text('package org.telegram.messenger\nobject BuildVars { const val RUSTGRAM_WORKER_URL = "https://offline.invalid" }')
    (tmp / "SharedPrefsCache.kt").write_text('package uz.unnarsx.cherrygram.preferences\nobject SharedPrefsCache { @Volatile var generation: Int = 0; fun invalidate() { generation++ } }')
    compile_command = ["java", "-Dorg.fusesource.jansi.Ansi.disable=true", "-cp", args.compiler_classpath, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                       "-no-stdlib", "-no-reflect", "-nowarn", "-classpath", args.stdlib, "-jvm-target", "17",
                       "-d", directory, *map(str, tmp.glob("*.kt"))]
    result = subprocess.run(compile_command)
    print(f"compiler exit={result.returncode}", flush=True)
    result.check_returncode()
    for phase in (None, "migration-seed", "migration-restart"):
        command = ["java", "-cp", os.pathsep.join((directory, args.stdlib)), "TestKt", directory]
        if phase:
            command.append(phase)
        result = subprocess.run(command)
        print(f"{phase or 'regression'} exit={result.returncode}", flush=True)
        result.check_returncode()
