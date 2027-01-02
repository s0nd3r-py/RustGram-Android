package me.s0nd3r.rustgram.core

import android.graphics.BitmapFactory
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.Utilities
import org.telegram.tgnet.ConnectionsManager
import org.telegram.tgnet.TLRPC
import org.telegram.tgnet.tl.TL_account
import org.telegram.ui.ActionBar.Theme
import org.telegram.utils.wallpaper.WallpaperMaskLoader
import java.io.File

/** UI-thread owner of one theme import. A request can only observe its own account and current stage. */
class RustThemeRequest(private val account: Int) {
    interface Listener {
        fun onClose()
        fun onError(unsupported: Boolean)
        fun onPreview(info: Theme.ThemeInfo)
        fun onAccent(theme: TLRPC.TL_theme, settings: TLRPC.ThemeSettings, info: Theme.ThemeInfo)
    }

    private var listener: Listener? = null
    private var stage = 0
    private var networkId = 0
    private var observer: NotificationCenter.NotificationCenterDelegate? = null
    private var timeout: Runnable? = null

    private fun clearStage() {
        stage++
        timeout?.let { AndroidUtilities.cancelRunOnUIThread(it) }
        timeout = null
        observer?.let {
            val center = NotificationCenter.getInstance(account)
            center.removeObserver(it, NotificationCenter.fileLoaded)
            center.removeObserver(it, NotificationCenter.fileLoadFailed)
        }
        observer = null
        if (networkId != 0) {
            ConnectionsManager.getInstance(account).cancelRequest(networkId, true)
            networkId = 0
        }
    }

    private fun begin(millis: Long, onTimeout: () -> Unit): Int {
        clearStage()
        val expected = stage
        val timer = Runnable {
            if (stage == expected) {
                clearStage()
                onTimeout()
            }
        }
        timeout = timer
        AndroidUtilities.runOnUIThread(timer, millis)
        return expected
    }

    private fun accept(expected: Int): Boolean {
        if (stage != expected) return false
        networkId = 0
        clearStage()
        return true
    }

    fun cancel() {
        clearStage()
        val target = listener
        listener = null
        target?.onClose()
    }

    private fun finish(present: (Listener) -> Unit) {
        val target = listener ?: return
        cancel()
        present(target)
    }

    fun start(slug: String, target: Listener): Int {
        listener = target
        val name = slug.trim().trimEnd('/')
        if (!name.matches(Regex("[a-zA-Z0-9_-]{1,256}"))) {
            finish { it.onError(false) }
            return 0
        }
        fetch(name, false)
        return networkId
    }

    private fun fetch(slug: String, ios: Boolean) {
        val expected = begin(20_000) { finish { it.onError(false) } }
        val request = TL_account.getTheme().apply {
            format = if (ios) "ios" else "android"
            theme = TLRPC.TL_inputThemeSlug().also { it.slug = slug }
        }
        networkId = ConnectionsManager.getInstance(account).sendRequest(request) { response, error ->
            AndroidUtilities.runOnUIThread {
                if (!accept(expected)) return@runOnUIThread
                val theme = response as? TLRPC.TL_theme
                val settings = Theme.getThemeSettings(theme, null)
                val base = settings?.let { Theme.getBaseThemeKey(it) }?.let { Theme.getTheme(it) }
                val document = theme?.document?.takeUnless { it is TLRPC.TL_documentEmpty }
                when {
                    theme != null && settings != null && base != null && (!ios || document == null) -> {
                        previewAccent(theme, settings, base)
                    }
                    ios && document != null && document.size > 2 * 1024 * 1024 -> {
                        if (settings != null && base != null) previewAccent(theme, settings, base)
                        else finish { it.onError(true) }
                    }
                    theme != null && document != null -> {
                        // FileLoadOperation reserves TL_theme parents for synchronisation of installed Android themes.
                        // Download a candidate under its document id until the user accepts the preview.
                        download(document, document) { file ->
                            if (file == null) {
                                when {
                                    settings != null && base != null -> previewAccent(theme, settings, base)
                                    !ios -> fetch(slug, true)
                                    else -> finish { it.onError(false) }
                                }
                                return@download
                            }
                            val name = FileLoader.getDocumentFileName(document)
                            parse(file, name, theme, ios) { info ->
                                when {
                                    info != null -> prepareWallpaper(info) { finish { it.onPreview(info) } }
                                    settings != null && base != null -> previewAccent(theme, settings, base)
                                    !ios -> fetch(slug, true)
                                    else -> finish { it.onError(true) }
                                }
                            }
                        }
                    }
                    !ios && (theme != null || error?.text == "THEME_FORMAT_INVALID") -> fetch(slug, true)
                    else -> finish { it.onError(ios || theme != null) }
                }
            }
        }
    }

    private fun previewAccent(theme: TLRPC.TL_theme, settings: TLRPC.ThemeSettings, base: Theme.ThemeInfo) {
        val pattern = settings.wallpaper as? TLRPC.TL_wallPaper
        val document = pattern?.document
        if (pattern == null || document == null || document is TLRPC.TL_documentEmpty) {
            finish { it.onAccent(theme, settings, base) }
        } else {
            download(document, pattern) { finish { it.onAccent(theme, settings, base) } }
        }
    }

    fun downloadTheme(document: TLRPC.Document, callback: Utilities.Callback<File?>) {
        download(document, document) { callback.run(it) }
    }

    /** FileLoader owns shared transfers. Only detach our subscription when a preview is cancelled. */
    internal fun download(document: TLRPC.Document, parent: Any, done: (File?) -> Unit) {
        val name = FileLoader.getAttachFileName(document)
        if (name.isNullOrEmpty() || RustIosThemeBridge.isIosThemeFileName(FileLoader.getDocumentFileName(document)) && document.size > 2 * 1024 * 1024) {
            done(null)
            return
        }
        val expected = begin(30_000) { done(null) }
        val center = NotificationCenter.getInstance(account)
        val delegate = NotificationCenter.NotificationCenterDelegate { id, owner, args ->
            if (owner == account && name == args.firstOrNull() && accept(expected)) {
                done(if (id == NotificationCenter.fileLoaded) args.getOrNull(1) as? File else null)
            }
        }
        observer = delegate
        center.addObserver(delegate, NotificationCenter.fileLoaded)
        center.addObserver(delegate, NotificationCenter.fileLoadFailed)
        FileLoader.getInstance(account).loadFile(document, parent, FileLoader.PRIORITY_NORMAL, 1)
    }

    internal fun openFile(file: File?, name: String?, done: (Theme.ThemeInfo?) -> Unit) {
        parse(file, name, null, false) { info ->
            if (info == null) done(null) else prepareWallpaper(info) { done(info) }
        }
    }

    private fun parse(file: File?, name: String?, theme: TLRPC.TL_theme?, ios: Boolean, done: (Theme.ThemeInfo?) -> Unit) {
        val expected = begin(15_000) { done(null) }
        Utilities.themeQueue.postRunnable {
            val info = try {
                RustIosThemeBridge.parse(file, name, theme, ios)?.also { it.account = account }
            } catch (e: Exception) {
                FileLog.e(e)
                null
            }
            AndroidUtilities.runOnUIThread { if (accept(expected)) done(info) }
        }
    }

    /** A missing wallpaper must never prevent opening a valid palette. Patterns keep their gradient. */
    fun prepareWallpaper(info: Theme.ThemeInfo, onDone: Runnable) {
        val done = onDone::run
        val slug = info.slug
        if (slug.isNullOrBlank()) {
            done()
            return
        }
        if (info.patternBgColor != 0) {
            if (info.patternIntensity == 0) {
                done()
                return
            }
            val expected = begin(8_000, done)
            WallpaperMaskLoader.load(account, slug, null, null) {
                if (accept(expected)) done()
            }
            return
        }
        val path = info.pathToWallpaper
        if (path.isNullOrBlank()) {
            done()
            return
        }
        val expected = begin(10_000, done)
        Utilities.themeQueue.postRunnable {
            val cached = try {
                if (!File(path).isFile) false else {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(path, bounds)
                    bounds.outWidth > 0 && bounds.outHeight > 0
                }
            } catch (_: Exception) {
                false
            }
            AndroidUtilities.runOnUIThread {
                if (!accept(expected)) return@runOnUIThread
                if (cached) done() else fetchPhoto(info, slug, path, done)
            }
        }
    }

    private fun fetchPhoto(info: Theme.ThemeInfo, slug: String, path: String, done: () -> Unit) {
        val expected = begin(15_000, done)
        val request = TL_account.getWallPaper().apply {
            wallpaper = TLRPC.TL_inputWallPaperSlug().also { it.slug = slug }
        }
        networkId = ConnectionsManager.getInstance(account).sendRequest(request) { response, _ ->
            AndroidUtilities.runOnUIThread {
                if (!accept(expected)) return@runOnUIThread
                val wallpaper = response as? TLRPC.TL_wallPaper
                val document = wallpaper?.document
                if (wallpaper == null || document == null || document is TLRPC.TL_documentEmpty) {
                    done()
                    return@runOnUIThread
                }
                download(document, wallpaper) { file ->
                    if (file == null) {
                        done()
                        return@download
                    }
                    val decoding = begin(15_000, done)
                    Utilities.themeQueue.postRunnable {
                        info.createBackground(file, path)
                        AndroidUtilities.runOnUIThread { if (accept(decoding)) done() }
                    }
                }
            }
        }
    }
}
