package me.s0nd3r.rustgram.core

import android.app.Activity
import android.graphics.Typeface
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.Emoji
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Components.BulletinFactory
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class EmojiPackOption(
    val id: String,
    val title: String,
    val url: String,
    val sizeHint: String
)

object RustEmojiManager {

    private val cachedPackId = AtomicReference<String?>(null)
    private val cachedTypeface = AtomicReference<Typeface?>(null)
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    @JvmStatic
    val packs = listOf(
        EmojiPackOption("default", "Telegram (Default)", "", "Built-in"),
        EmojiPackOption(
            "apple",
            "Apple iOS 17",
            "https://raw.githubusercontent.com/Keinta15/Magisk-iOS-Emoji/main/system/fonts/NotoColorEmoji.ttf",
            "34 MB"
        ),
        EmojiPackOption(
            "discord",
            "Discord (Twemoji)",
            "https://raw.githubusercontent.com/o-t-w/color-font-palette/main/TwemojiMozilla.ttf",
            "1.4 MB"
        ),
        EmojiPackOption(
            "windows",
            "Windows 11 (Fluent)",
            "https://raw.githubusercontent.com/tetunori/fluent-emoji-webfont/main/dist/FluentEmojiFlat.ttf",
            "26 MB"
        ),
        EmojiPackOption(
            "android",
            "Android (Noto Color)",
            "https://github.com/google/fonts/raw/main/ofl/notocoloremoji/NotoColorEmoji-Regular.ttf",
            "24 MB"
        ),
        EmojiPackOption(
            "blobmoji",
            "Blobmoji",
            "https://raw.githubusercontent.com/C1710/blobmoji/main/fonts/Blobmoji.ttf",
            "12 MB"
        ),
        EmojiPackOption(
            "emojione",
            "Joy / EmojiOne",
            "https://raw.githubusercontent.com/STRML/emojione_minimal/master/assets/fonts/emojione-android.ttf",
            "3.0 MB"
        )
    )

    @JvmStatic
    fun getActivePackTitle(): String {
        val active = CherrygramAppearanceConfig.emojiPack
        if (active == "custom") return "Custom (.ttf)"
        return packs.firstOrNull { it.id == active }?.title ?: "Telegram"
    }

    @JvmStatic
    fun importCustomEmojiFile(source: File): Boolean {
        if (!source.isFile || !hasValidTtfHeader(source)) {
            return false
        }
        val dest = getPackFile("custom") ?: return false
        return try {
            dest.parentFile?.mkdirs()
            val tmp = File(dest.parentFile, "custom.tmp")
            source.copyTo(tmp, overwrite = true)
            val tf = Typeface.createFromFile(tmp)
            if (tf == null) {
                tmp.delete()
                return false
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            CherrygramAppearanceConfig.emojiPack = "custom"
            CherrygramCoreConfig.systemEmoji = false
            cachedPackId.set("custom")
            cachedTypeface.set(tf)
            reloadEmojiRenderer()
            true
        } catch (t: Throwable) {
            FileLog.e(t)
            false
        }
    }

    @JvmStatic
    fun getPackFile(packId: String): File? {
        val ctx = ApplicationLoader.applicationContext ?: return null
        return File(File(ctx.filesDir, "emoji_packs"), "$packId.ttf")
    }

    @JvmStatic
    fun isPackInstalled(packId: String): Boolean {
        if (packId == "default") return true
        val file = getPackFile(packId) ?: return false
        return file.exists() && file.length() > 100_000L
    }

    @JvmStatic
    fun hasActiveCustomPack(): Boolean {
        val active = CherrygramAppearanceConfig.emojiPack
        return active.isNotEmpty() && active != "default" && isPackInstalled(active)
    }

    @JvmStatic
    fun getActiveEmojiTypeface(): Typeface? {
        val active = CherrygramAppearanceConfig.emojiPack
        if (active.isEmpty() || active == "default") {
            return null
        }
        if (cachedPackId.get() == active) {
            cachedTypeface.get()?.let { return it }
        }
        val file = getPackFile(active) ?: return null
        if (!file.exists() || !hasValidTtfHeader(file)) {
            return null
        }
        return try {
            val tf = Typeface.createFromFile(file)
            cachedTypeface.set(tf)
            cachedPackId.set(active)
            tf
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    private fun hasValidTtfHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 16) return false
        return try {
            FileInputStream(file).use { fis ->
                val b = ByteArray(4)
                if (fis.read(b) != 4) return false
                (b[0] == 0x00.toByte() && b[1] == 0x01.toByte() && b[2] == 0x00.toByte() && b[3] == 0x00.toByte()) ||
                    (b[0] == 'O'.code.toByte() && b[1] == 'T'.code.toByte() && b[2] == 'T'.code.toByte() && b[3] == 'O'.code.toByte()) ||
                    (b[0] == 't'.code.toByte() && b[1] == 't'.code.toByte() && b[2] == 'c'.code.toByte() && b[3] == 'f'.code.toByte())
            }
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun selectOrInstallPack(fragment: BaseFragment, view: android.view.View?, onUpdated: Runnable?) {
        val ctx = fragment.parentActivity ?: fragment.context ?: return
        val labels = ArrayList<String>()
        for (p in packs) {
            val installedTag = if (p.id == "default") "" else if (isPackInstalled(p.id)) " ✓" else " (${p.sizeHint})"
            labels.add("${p.title}$installedTag")
        }
        val currentIdx = packs.indexOfFirst { it.id == CherrygramAppearanceConfig.emojiPack }.coerceAtLeast(0)
        PopupHelper.show(labels, getString(R.string.RG_EmojiPack), currentIdx, ctx) { idx ->
            val selected = packs[idx]
            if (selected.id == "default") {
                CherrygramAppearanceConfig.emojiPack = "default"
                CherrygramCoreConfig.systemEmoji = false
                cachedPackId.set(null)
                cachedTypeface.set(null)
                reloadEmojiRenderer()
                if (view != null) {
                    SettingsHelper.updateButtonValue(view, getActivePackTitle())
                }
                onUpdated?.run()
                return@show
            }
            if (isPackInstalled(selected.id)) {
                activatePack(selected.id, fragment, view, onUpdated)
            } else {
                val act = fragment.parentActivity ?: return@show
                downloadAndActivate(selected, fragment, act, view, onUpdated)
            }
        }
    }

    private fun activatePack(packId: String, fragment: BaseFragment, view: android.view.View?, onUpdated: Runnable?, prepared: Typeface? = null) {
        CherrygramAppearanceConfig.emojiPack = packId
        CherrygramCoreConfig.systemEmoji = false
        cachedPackId.set(null)
        cachedTypeface.set(prepared)
        if (prepared != null) cachedPackId.set(packId) else getActiveEmojiTypeface()
        reloadEmojiRenderer(fragment)
        if (view != null) {
            SettingsHelper.updateButtonValue(view, getActivePackTitle())
        }
        onUpdated?.run()
        BulletinFactory.of(fragment).createSuccessBulletin(getString(R.string.RG_EmojiPackApplied)).show()
    }

    private fun downloadAndActivate(
        pack: EmojiPackOption,
        fragment: BaseFragment,
        activity: Activity,
        view: android.view.View?,
        onUpdated: Runnable?
    ) {
        val destFile = getPackFile(pack.id) ?: return
        val partFile = File(destFile.parentFile, "${pack.id}.ttf.part")
        val progressDialog = AlertDialog(activity, AlertDialog.ALERT_TYPE_SPINNER)
        progressDialog.setMessage("${pack.title} (0%)...")
        progressDialog.setCanCancel(false)
        progressDialog.show()

        // Keep ordinary emoji decoding on globalQueue usable during a slow font download.
        Utilities.externalNetworkQueue.postRunnable {
            var prepared: Typeface? = null
            var lastPct = -1
            try {
                destFile.parentFile?.mkdirs()
                val req = Request.Builder()
                    .url(pack.url)
                    .header("User-Agent", "RustGram-Android/1.0")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body
                        val total = body?.contentLength() ?: -1L
                        val input = body?.byteStream()
                        if (input != null) {
                            FileOutputStream(partFile).use { fos ->
                                val buf = ByteArray(32 * 1024)
                                var written = 0L
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    fos.write(buf, 0, n)
                                    written += n
                                    if (total > 0) {
                                        val pct = ((written * 100L) / total).toInt().coerceIn(0, 100)
                                        if (pct != lastPct && (pct % 5 == 0 || pct == 100)) {
                                            lastPct = pct
                                            AndroidUtilities.runOnUIThread {
                                                try {
                                                    progressDialog.setMessage("${pack.title} ($pct%)...")
                                                } catch (_: Throwable) {
                                                }
                                            }
                                        }
                                    }
                                }
                                fos.flush()
                            }
                            if (partFile.length() > 100_000L && (total < 0 || partFile.length() == total) && hasValidTtfHeader(partFile)) {
                                val typeface = Typeface.createFromFile(partFile)
                                if (partFile.renameTo(destFile)) prepared = typeface
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                FileLog.e(t)
            } finally {
                partFile.delete()
            }
            AndroidUtilities.runOnUIThread {
                try {
                    progressDialog.dismiss()
                } catch (_: Throwable) {
                }
                if (prepared != null) {
                    activatePack(pack.id, fragment, view, onUpdated, prepared)
                } else {
                    BulletinFactory.of(fragment).createErrorBulletin(getString(R.string.RG_EmojiPackDownloadError)).show()
                }
            }
        }
    }

    @JvmStatic
    fun reloadEmojiRenderer(fragment: BaseFragment? = null) {
        Emoji.clearEmojiBitmapCache()
        AndroidUtilities.runOnUIThread {
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.emojiLoaded)
            fragment?.parentLayout?.rebuildAllFragmentViews(false, false)
        }
    }
}
