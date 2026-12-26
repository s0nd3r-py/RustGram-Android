#!/usr/bin/env python3
"""Execute production presence publish/cache and detection slices with offline fakes.

Uses existing Kotlin compiler jars only. No Android runtime, credentials or network.
Android compilation, renderer activation and device behavior require parent checks.
"""
import argparse
from pathlib import Path
import re
import subprocess
import tempfile

HERE = Path(__file__).resolve().parents[1]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--compiler-classpath', required=True)
parser.add_argument('--stdlib', required=True)
args = parser.parse_args()


def function(source, name):
    start = re.search(r'    (?:private )?fun ' + name + r'\(', source).start()
    opening = source.index('{', start)
    depth, end = 1, opening + 1
    while depth:
        depth += (source[end] == '{') - (source[end] == '}')
        end += 1
    return source[start:end]


sync = (HERE / 'RustPresenceSync.kt').read_text()
manager = (HERE / 'RustPresenceManager.kt').read_text()
models = sync[sync.index('data class RemoteBannerInfo('):sync.index('object RustPresenceSync {')]
room_fields = sync[sync.index('    private var activeRoomKey:'):sync.index('    private val bannerBitmapCache')]
room_transport = sync[sync.index('    @Volatile\n    var lastRoomRttMs'):sync.index('    private fun parsePresence(')]
production = models + '''
object RustPresenceSync {
 const val TAG = "test"
 val lock = Any()
 const val ROOM_RECONNECT_COOLDOWN_MS = 2500L
''' + room_fields + room_transport + '''
 val profileMemCache = LruCache<Long, RemoteProfileData>()
 val partialProfileCache = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
 val lastProfileForceFetchMs = LruCache<Long, Long>()
 val lastProfileFetchMs = LruCache<Long, Long>()
 val inFlightProfileCallbacks = HashMap<Pair<String, Long>, MutableList<(RemoteProfileData?) -> Unit>>()
 val transportQueue = Utilities.globalQueue
 var origin = "https://offline.invalid"
 fun getWorkerUrl() = origin
 var token: String? = "fake"
 var fallbackSuccess = false
 fun ensureSessionTokenForOwnerBlocking(uid: Long, origin: String) = token
 fun httpFallback(method: String, path: String, json: String? = null, token: String? = null,
                  origin: String = "", retryOn401OwnerUid: Long = 0L, stillAllowed: (() -> Boolean)? = null): String? =
  if (fallbackSuccess && stillAllowed?.invoke() != false) "ok" else null
 fun ensureBadgePrefsLoaded() = Unit
 fun parseProfileJson(uid: Long, raw: String?, origin: String): RemoteProfileData? =
  if (raw == "full") RemoteProfileData(uid, RemoteBannerInfo(userId = uid, bannerType = "custom"), null) else null
 fun getCachedBadge(uid: Long) = RemoteBadgeInfo("gift", "test")
''' + '\n'.join(function(sync, name) for name in [
    'getCachedProfileFast', 'fetchProfileAsync', 'syncPresenceAsync', 'onPresencePublished'
]) + '''
}
object RustPresenceManager {
 const val DEDUP_HEARTBEAT_MS = 45000L
 const val MUSIC_PAUSE_GRACE_MS = 6000L
 val presenceLock = Any()
 var started = true
 var detectionOwnerUid = 0L
 var pendingWorkerDetectRunnable: Runnable? = null
 var lastSubmittedDedup = ""
 var lastSubmittedAtMs = 0L
 var activeVoiceChatId = 0L
 var voiceStartedAtSec = 0L
 var lastGamePackage = ""
 var gameStartedAtSec = 0L
 var lastMusicKey = ""
 var musicStartedAtSec = 0L
 var lastMusicActiveMs = 0L
 var lastMusicArtKey = ""
 var lastMusicArtB64 = ""
 val pendingPauseClearRunnable = Runnable {}
 val pollRunnable = Runnable {}
 fun unregisterObservers() {}
 var game: Triple<String, String, Long>? = null
 data class DetectedMusic(val title: String, val artist: String, val pkg: String, val artB64: String)
 var music: DetectedMusic? = null
 fun hasUsageStatsPermission(ctx: Any) = true
 fun detectRecentForegroundGame(ctx: Any, now: Long) = game
 fun detectActiveMusic(ctx: Any) = music
''' + '\n'.join(function(manager, name) for name in [
    'detectAndSyncNow', 'detectBackgroundPresenceSynchronized', 'stopPolling'
]) + '\n}\n'

stubs = r'''
class UserConfig(var clientUserId: Long) {
 companion object {
  var selectedAccount = 0
  val accounts = arrayOf(UserConfig(101), UserConfig(202))
  fun getInstance(account: Int) = accounts[account]
 }
}
class Queue {
 val work = mutableListOf<Runnable>()
 fun postRunnable(r: Runnable) { work.add(r) }
 fun postRunnable(r: Runnable, delay: Long) { work.add(r) }
 fun cancelRunnable(r: Runnable) { work.removeAll { it === r } }
 fun drain() { while(work.isNotEmpty()) work.removeAt(0).run() }
}
object Utilities { val globalQueue = Queue() }
object AndroidUtilities {
 val ui = Queue()
 fun runOnUIThread(r: Runnable) { ui.postRunnable(r) }
 fun runOnUIThread(r: Runnable, delay: Long) { ui.postRunnable(r, delay) }
 fun cancelRunOnUIThread(r: Runnable) { ui.cancelRunnable(r) }
}
object Looper {
 val main = Any()
 fun myLooper() = main
 fun getMainLooper() = main
}
object CherrygramAppearanceConfig {
 const val CLAWD_MODE_OFF = 0
 const val CLAWD_MODE_EVERYWHERE = 1
 const val CLAWD_MODE_CHATS_ONLY = 2
 const val CLAWD_COMPANION_AUTO = 0
 const val CLAWD_COMPANION_DM_ALWAYS = 1
 const val CLAWD_COMPANION_OFF = 2
 var clawdCompanionMode = CLAWD_COMPANION_AUTO
 var clawdPetMode = CLAWD_MODE_EVERYWHERE
 var petRealtimeSync = true
 var sharePresenceEnabled = true
 var presenceShareVoice = false
 var presenceShareGames = false
 var presenceShareMusic = true
 fun forOwnerUid(uid: Long) = this
 fun canPublishPresence(kind: String, origin: String): Boolean = sharePresenceEnabled && when (kind) {
  "voice" -> presenceShareVoice
  "game" -> presenceShareGames
  "music" -> presenceShareMusic
  "none" -> true
  else -> false
 }
 fun finishPresenceClear(origin: String) {}
}
object RustControlCenterConfig {
 var suppressed = false
 fun isPetSuppressed(dialog: Long) = suppressed
 fun isPresenceSuppressedByAutomation() = suppressed
}
class Chat(val id: Long = 44, val title: String? = "Voice", val username: String? = "public")
class VoIPService {
 val groupCall: Any? = Any()
 fun getChat(): Chat? = Chat()
 fun isMicMute() = false
 companion object {
  var instance: VoIPService? = null
  fun getSharedInstance() = instance
 }
}
object TextUtils { fun isEmpty(text: String?) = text.isNullOrEmpty() }
object ApplicationLoader { val applicationContext = Any() }
object LocaleController { fun getString(id: Int) = "status" }
object R { object string {
 const val RG_Presence_VoiceSpeaking = 1
 const val RG_Presence_VoiceListening = 2
 const val RG_Presence_PlayingGame = 3
 const val RG_Presence_ListeningMusic = 4
} }
class LruCache<K, V> {
 val entries = mutableMapOf<K, V>()
 fun get(key: K) = entries[key]
 fun put(key: K, value: V) { entries[key] = value }
}
object NotificationCenter {
 const val updateInterfaces = 1
 data class Event(val account: Int, val args: List<Any>)
 val events = mutableListOf<Event>()
 class Center(val account: Int) {
  fun postNotificationName(id: Int, vararg args: Any) {
   val uid = args[1] as Long
   check(RustPresenceSync.getCachedProfileFast(uid)?.presence?.copy(startedAtSec = 0) == expectedPresence?.copy(startedAtSec = 0))
   events.add(Event(account, args.toList()))
  }
 }
 var expectedPresence: RemotePresenceInfo? = null
 fun getInstance(account: Int) = Center(account)
}
object MessagesController { const val UPDATE_MASK_STATUS = 4 }
object Log {
 fun i(tag: String, text: String) {}
 fun w(tag: String, text: String, t: Throwable) {}
}
class WebSocketFrame
class WebSocketException
abstract class WebSocketAdapter {
 abstract fun onConnected(websocket: WebSocket?, headers: MutableMap<String, MutableList<String>>?)
 abstract fun onTextMessage(websocket: WebSocket?, text: String?)
 abstract fun onBinaryMessage(websocket: WebSocket?, binary: ByteArray?)
 abstract fun onDisconnected(websocket: WebSocket?, serverCloseFrame: WebSocketFrame?, clientCloseFrame: WebSocketFrame?, closedByServer: Boolean)
 abstract fun onError(websocket: WebSocket?, cause: WebSocketException?)
}
class WebSocketFactory {
 companion object { val created = mutableListOf<WebSocket>() }
 fun setConnectionTimeout(timeout: Int) = this
 fun createSocket(url: String) = WebSocket().also { created.add(it) }
}
class WebSocket {
 lateinit var listener: WebSocketAdapter
 var pingInterval = 0L
 var isOpen = false
 var outgoing = 0
 fun addListener(adapter: WebSocketAdapter) { listener = adapter }
 fun connect() { isOpen = true; listener.onConnected(this, null) }
 fun disconnect() { isOpen = false; listener.onDisconnected(this, null, null, false) }
 fun sendText(packet: String) { outgoing++ }
 fun sendBinary(packet: ByteArray) { outgoing++ }
}
class ChatPetOverlayView {
 var isAttachedToWindow = true
 var present = false
 var incoming = 0
 var sender: ((String) -> Unit)? = null
 var binarySender: ((ByteArray) -> Unit)? = null
 fun setRemotePeerPresence(value: Boolean) { present = value }
 fun setRealtimeTransport(enabled: Boolean, text: ((String) -> Unit)?, binary: ((ByteArray) -> Unit)?) {
  sender = text
  binarySender = binary
 }
 fun applyRemoteBinary(bytes: ByteArray) { incoming++ }
 fun applyRemotePacket(packet: String) { incoming++ }
}
class JSONObject(private val source: String = "") {
 fun optString(key: String) = if (key == "type") source.substringBefore(':') else source.substringAfter(':', "")
 fun optLong(key: String, fallback: Long): Long = fallback
 fun put(key: String, value: Any) = this
 override fun toString() = "fake-json"
}
object RustNativeBridge {
 var success = true
 var requests = 0
 var fetches = 0
 fun nativePresenceBuildWsUrl(url: String, uid: Long, peer: Long, token: String) = "wss://offline.invalid/room"
 fun nativeProfileFetchCached(url: String, uid: Long, force: Boolean): String {
  fetches++
  return "full"
 }
 fun nativePresenceSyncDedup(url: String, uid: Long, token: String, key: String, json: String): Boolean {
  requests++
  return success
 }
}
'''

tests = r'''
fun drain() { Utilities.globalQueue.drain(); AndroidUtilities.ui.drain() }
fun main() {
 val sync = RustPresenceSync
 val notifications = NotificationCenter.events
 val banner = RemoteBannerInfo(userId = 101, bannerType = "custom", imageVersion = "keep")
 val badge = RemoteBadgeInfo("gift", "test")
 val old = RemotePresenceInfo("music", "Old", "Artist", "pkg", "", "", 1)
 val next = old.copy(title = "New", artB64 = "art", startedAtSec = 2)
 sync.profileMemCache.put(101, RemoteProfileData(101, banner, old, badge))
 NotificationCenter.expectedPresence = next
 sync.syncPresenceAsync(0, next.kind, next.title, next.subtitle, next.extraId, next.username, next.iconKey, next.startedAtSec, next.artB64)
 check(sync.getCachedProfileFast(101)?.presence == old) { "published before transport success" }
 drain()
 check(sync.getCachedProfileFast(101) == RemoteProfileData(101, banner, next, badge))
 check(notifications.single().account == 0 && notifications.single().args == listOf<Any>(4, 101L))
 sync.syncPresenceAsync(0, next.kind, next.title, next.subtitle, next.extraId, next.username, next.iconKey, next.startedAtSec, next.artB64)
 drain()
 check(notifications.size == 1) { "unchanged heartbeat notified" }
 NotificationCenter.expectedPresence = null
 sync.syncPresenceAsync(0, "none"); drain()
 check(sync.getCachedProfileFast(101) == RemoteProfileData(101, banner, null, badge))
 check(notifications.size == 2) { "clear failed to notify" }
 RustNativeBridge.success = false
 sync.syncPresenceAsync(0, "music", "Failed"); drain()
 check(sync.getCachedProfileFast(101)?.presence == null && notifications.size == 2)
 sync.token = null
 sync.syncPresenceAsync(0, "music", "No token"); drain()
 check(sync.getCachedProfileFast(101)?.presence == null && notifications.size == 2)
 sync.token = "fake"
 sync.fallbackSuccess = true
 NotificationCenter.expectedPresence = next
 sync.syncPresenceAsync(0, next.kind, next.title, next.subtitle, next.extraId, next.username, next.iconKey, next.startedAtSec, next.artB64)
 drain()
 check(sync.getCachedProfileFast(101)?.presence == next && notifications.size == 3)
 RustNativeBridge.success = true
 sync.syncPresenceAsync(0, "none")
 Utilities.globalQueue.drain()
 UserConfig.accounts[0].clientUserId = 999
 AndroidUtilities.ui.drain()
 check(sync.getCachedProfileFast(101)?.presence == next && notifications.size == 3) { "reused slot accepted completion" }
 UserConfig.accounts[0].clientUserId = 101

 // Revocation after dispatch must also block the independent transport queue.
 val dispatched = RustNativeBridge.requests
 sync.syncPresenceAsync(0, "music", "Revoked")
 CherrygramAppearanceConfig.sharePresenceEnabled = false
 drain()
 CherrygramAppearanceConfig.sharePresenceEnabled = true
 sync.syncPresenceAsync(0, "music", "Disabled source")
 CherrygramAppearanceConfig.presenceShareMusic = false
 drain()
 CherrygramAppearanceConfig.presenceShareMusic = true
 sync.syncPresenceAsync(0, "music", "Switched")
 UserConfig.selectedAccount = 1
 drain()
 UserConfig.selectedAccount = 0
 sync.syncPresenceAsync(0, "music", "Suppressed")
 RustControlCenterConfig.suppressed = true
 drain()
 RustControlCenterConfig.suppressed = false
 check(RustNativeBridge.requests == dispatched) { "transport published after revocation" }

 // Queued detection must not run under a newly selected account or after consent/power changes.
 val manager = RustPresenceManager
 manager.music = RustPresenceManager.DetectedMusic("Track", "Artist", "pkg", "")
 var before = RustNativeBridge.requests
 manager.detectAndSyncNow(0)
 UserConfig.selectedAccount = 1
 drain()
 check(RustNativeBridge.requests == before) { "old detection switched owner" }
 UserConfig.selectedAccount = 0
 manager.detectAndSyncNow(0)
 CherrygramAppearanceConfig.sharePresenceEnabled = false
 drain()
 check(RustNativeBridge.requests == before) { "queued work ignored consent revocation" }
 CherrygramAppearanceConfig.sharePresenceEnabled = true
 manager.detectAndSyncNow(0)
 me.s0nd3r.rustgram.core.RustLifecyclePowerObserver.paused = true
 drain()
 check(RustNativeBridge.requests == before) { "queued work ignored pause" }
 me.s0nd3r.rustgram.core.RustLifecyclePowerObserver.paused = false
 manager.detectAndSyncNow(0)
 RustControlCenterConfig.suppressed = true
 drain()
 check(RustNativeBridge.requests == before) { "queued work ignored suppression" }
 RustControlCenterConfig.suppressed = false
 manager.detectAndSyncNow(0)
 CherrygramAppearanceConfig.presenceShareVoice = true
 VoIPService.instance = VoIPService()
 drain()
 check(RustNativeBridge.requests == before) { "queued music overrode voice" }
 CherrygramAppearanceConfig.presenceShareVoice = false
 VoIPService.instance = null
 manager.detectAndSyncNow(0)
 manager.stopPolling()
 drain()
 check(RustNativeBridge.requests == before) { "stopped polling left pending worker" }

 // Same track on another account must not inherit dedup/timing from the previous owner.
 manager.lastSubmittedDedup = "music|Track|Artist|pkg|0"
 manager.lastSubmittedAtMs = System.currentTimeMillis()
 manager.lastMusicKey = "music|Track|Artist|pkg"
 manager.musicStartedAtSec = 1
 UserConfig.selectedAccount = 1
 NotificationCenter.expectedPresence = RemotePresenceInfo("music", "Track", "Artist", "pkg", "", "pkg:pkg", System.currentTimeMillis()/1000)
 manager.detectAndSyncNow(1); drain()
 check(RustNativeBridge.requests == before + 1) { "cross-account dedup suppressed first activity" }
 check(sync.getCachedProfileFast(202)?.presence?.startedAtSec != 1L)

 // Explicitly disabling music bypasses the buffering grace period.
 manager.lastMusicActiveMs = System.currentTimeMillis()
 CherrygramAppearanceConfig.presenceShareMusic = false
 NotificationCenter.expectedPresence = null
 manager.detectAndSyncNow(1); drain()
 check(sync.getCachedProfileFast(202)?.presence == null)
 check(manager.lastMusicKey.isEmpty())

 // A synthetic entry supplies immediate local activity, but cannot replace a full profile.
 check(sync.partialProfileCache.contains(202))
 check(sync.getCachedProfileFast(202)?.banner == null)
 var full: RemoteProfileData? = null
 sync.fetchProfileAsync(202) { full = it }
 drain()
 check(RustNativeBridge.fetches == 1 && full?.banner?.bannerType == "custom")
 check(!sync.partialProfileCache.contains(202))
 sync.fetchProfileAsync(202) { full = it }
 drain()
 check(RustNativeBridge.fetches == 1) { "complete profile stopped using cache" }
 sync.lastProfileFetchMs.put(202, System.currentTimeMillis() - 121_000L)
 sync.fetchProfileAsync(202) { full = it }
 drain()
 check(RustNativeBridge.fetches == 2) { "stale full profile was never refreshed" }
 // Changing Worker while a fetch is in flight must not join a stale wait list.
 var discarded = false
 var latest: RemoteProfileData? = null
 sync.fetchProfileAsync(303) { discarded = it == null }
 sync.origin = "https://second.invalid"
 sync.fetchProfileAsync(303) { latest = it }
 drain()
 check(discarded && latest?.banner?.bannerType == "custom")
 check(sync.inFlightProfileCallbacks.isEmpty())
 check(RustNativeBridge.fetches == 3) { "superseded Worker received a queued profile request" }
 // A clear must also notify an open profile if its cached entry was evicted.
 sync.profileMemCache.entries.remove(202)
 before = notifications.size
 RustNativeBridge.success = false
 sync.syncPresenceAsync(1, "none"); drain()
 check(notifications.size == before + 1 && notifications.last().args[1] == 202L)
 println("PASS: publish success/failure/fallback/clear/heartbeat, cache-before-notify, slot reuse, queued owner/consent/power/voice, stop, account reset, explicit music disable, partial-to-full profile cache")

 val view = ChatPetOverlayView()
 for (mode in listOf(0, 3, -1)) {
   CherrygramAppearanceConfig.clawdPetMode = mode
   check(!sync.canSharePetRoom(1, 202, 101)) { "pet hidden in chats can still join" }
 }
 CherrygramAppearanceConfig.clawdPetMode = CherrygramAppearanceConfig.CLAWD_MODE_CHATS_ONLY
 for (mode in listOf(2, 99)) {
   CherrygramAppearanceConfig.clawdCompanionMode = mode
   check(!sync.canSharePetRoom(1, 202, 101)) { "unavailable companion can still join" }
 }
 CherrygramAppearanceConfig.clawdCompanionMode = CherrygramAppearanceConfig.CLAWD_COMPANION_DM_ALWAYS
 check(sync.canSharePetRoom(1, 202, 101))
 sync.connectPetRoom(1, 202, 101, view)
 CherrygramAppearanceConfig.petRealtimeSync = false
 drain()
 check(WebSocketFactory.created.isEmpty()) { "revoked room opened before connection" }
 sync.disconnectPetRoom(view)
 CherrygramAppearanceConfig.petRealtimeSync = true
 sync.connectPetRoom(1, 202, 101, view)
 drain()
 val first = WebSocketFactory.created.single()
 first.listener.onTextMessage(first, "peer_joined:999")
 first.listener.onBinaryMessage(first, ByteArray(15))
 first.listener.onTextMessage(first, "unknown")
 drain()
 check(!view.present && view.incoming == 0)
 first.listener.onTextMessage(first, "peer_joined:101")
 first.listener.onTextMessage(first, "tap_peer")
 first.listener.onBinaryMessage(first, ByteArray(16))
 drain()
 check(view.present && view.incoming == 2 && sync.isPeerPresentInRoom(202, 101))
 val sent = first.outgoing
 view.sender!!("tap_peer")
 view.binarySender!!(ByteArray(16))
 first.listener.onBinaryMessage(first, ByteArray(16))
 CherrygramAppearanceConfig.petRealtimeSync = false
 drain()
 check(first.outgoing == sent && view.incoming == 2) { "delayed packets ignored revocation" }
 CherrygramAppearanceConfig.petRealtimeSync = true
 first.listener.onBinaryMessage(first, ByteArray(16))
 first.listener.onTextMessage(first, "peer_left:101")
 sync.connectPetRoom(1, 202, 303, view)
 drain()
 check(!first.isOpen && view.incoming == 2 && !view.present) { "old room reached reused view" }
 val second = WebSocketFactory.created.last()
 second.listener.onBinaryMessage(second, ByteArray(16))
 val recreated = ChatPetOverlayView()
 sync.connectPetRoom(1, 202, 303, recreated)
 drain()
 check(view.incoming == 2 && recreated.incoming == 0) { "packet redirected to replacement overlay" }
 sync.disconnectAllPetRoomsForBackground()
 sync.reconnectPausedPetRoomIfAny()
 drain()
 val third = WebSocketFactory.created.last()
 check(!second.isOpen && third.isOpen && recreated.sender != null) { "late background reset broke reconnect" }
 third.listener.onBinaryMessage(third, ByteArray(16))
 drain()
 check(recreated.incoming == 1 && recreated.present)
 third.listener.onError(third, WebSocketException())
 drain()
 check(!third.isOpen && !recreated.present && !sync.isRoomConnected())
 sync.disconnectPetRoom(recreated)
 println("PASS: room switch, stale overlay, background/resume, revoked packets, peer ID and socket cleanup")
}
'''

with tempfile.TemporaryDirectory(prefix='presence-lifecycle-') as directory:
    folder = Path(directory)
    (folder / 'Production.kt').write_text(production)
    (folder / 'Stubs.kt').write_text(stubs)
    (folder / 'Check.kt').write_text(tests)
    (folder / 'Power.kt').write_text('''package me.s0nd3r.rustgram.core
object RustLifecyclePowerObserver {
 var paused = false
 fun isBackgroundPaused() = paused
}
''')
    output = folder / 'classes'
    subprocess.run(['java', '-Dkotlin.colors.enabled=false', '-cp', args.compiler_classpath,
                    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
                    '-classpath', args.stdlib, '-nowarn', '-d', str(output),
                    *map(str, folder.glob('*.kt'))], check=True)
    subprocess.run(['java', '-cp', f'{output}:{args.stdlib}', 'CheckKt'], check=True)
