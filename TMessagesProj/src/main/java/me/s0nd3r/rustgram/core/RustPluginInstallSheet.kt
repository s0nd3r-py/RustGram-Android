package me.s0nd3r.rustgram.core

import android.net.Uri
import me.s0nd3r.rustgram.plugins.IconPackSheet
import me.s0nd3r.rustgram.plugins.IconPackZip
import me.s0nd3r.rustgram.plugins.PluginDialogs
import me.s0nd3r.rustgram.plugins.PluginHost
import me.s0nd3r.rustgram.plugins.PluginImport
import me.s0nd3r.rustgram.plugins.PluginStore
import me.s0nd3r.rustgram.plugins.PluginStore.Companion.bounded
import org.telegram.messenger.LocaleController.formatString
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Components.BulletinFactory
import java.io.File

/** Read metadata in a disposable isolated process. Installation never executes plugin source. */
object RustPluginInstallSheet {
    private val extensions = setOf("plugin", "py", "rgplugin", "rgp", "icons")

    @JvmStatic fun isPluginFileName(name: String?): Boolean =
        name?.substringAfterLast('.', "")?.lowercase() in extensions

    @JvmStatic fun showFromFile(fragment: BaseFragment, file: File, displayName: String?, onInstalled: Runnable?) {
        val name = displayName ?: file.name
        if (!isPluginFileName(name)) return
        if (name.endsWith(".icons", true)) {
            PluginImport.bytes(fragment, { file.inputStream().use { it.bounded(IconPackZip.MAX_BYTES) } }) {
                IconPackSheet.preview(fragment, it, onInstalled)
            }
            return
        }
        PluginImport.bytes(fragment, { file.inputStream().use { it.bounded() } }) {
            preview(fragment, it, onInstalled)
        }
    }

    @JvmStatic fun intercept(fragment: BaseFragment?, uri: Uri): Boolean {
        if (fragment?.parentActivity == null || fragment.isFinished || uri.scheme != "https") return false
        if (!isPluginFileName(uri.lastPathSegment) || uri.lastPathSegment?.endsWith(".py", true) == true) return false
        if (uri.lastPathSegment?.endsWith(".icons", true) == true) IconPackSheet.link(fragment, uri.toString())
        else fromLink(fragment, uri.toString())
        return true
    }

    internal fun fromLink(fragment: BaseFragment, url: String? = null) {
        PluginImport.link(fragment, url, PluginStore.MAX_BYTES) { preview(fragment, it) }
    }

    internal fun preview(fragment: BaseFragment, bytes: ByteArray, onInstalled: Runnable? = null) {
        PluginHost.async({ PluginHost.inspect(bytes) }) { preview ->
            val activity = fragment.parentActivity ?: return@async
            if (fragment.isFinished || fragment.isPaused()) return@async
            if (preview == null) {
                PluginDialogs.error(fragment, R.string.RG_Plugins_InstallError)
                return@async
            }
            val data = preview.metadata
            val unsupported = data.optJSONArray("unsupported")
            val details = buildList {
                add(data.getString("id"))
                add(listOf(data.optString("version").take(32), data.optString("author").take(80))
                    .filter { it.isNotBlank() }.joinToString(" · "))
                add(data.optString("description").trim().take(400))
                if (unsupported != null && unsupported.length() > 0) {
                    add(formatString(R.string.RGPluginIncompatible, unsupported.join(", ").take(180)))
                }
                add(getString(R.string.RGPluginAccess))
            }.filter { it.isNotBlank() }.joinToString("\n\n")
            val button = if (preview.replacing) R.string.RGPluginReplace else R.string.RGPluginInstall
            fragment.showDialog(AlertDialog.Builder(activity, fragment.resourceProvider)
                .setTitle(data.getString("name").take(80)).setMessage(details)
                .setPositiveButton(getString(button)) { _, _ -> install(fragment, preview, onInstalled) }
                .setNegativeButton(getString(R.string.Cancel), null).create())
        }
    }

    private fun install(fragment: BaseFragment, preview: PluginHost.Preview, onInstalled: Runnable?) {
        PluginHost.async({ PluginHost.install(preview) }) { info ->
            if (fragment.parentActivity == null || fragment.isFinished) return@async
            if (info == null) PluginDialogs.error(fragment, R.string.RG_Plugins_InstallError)
            else {
                BulletinFactory.of(fragment).createSuccessBulletin(getString(R.string.RGPluginInstalled)).show()
                onInstalled?.run()
            }
        }
    }
}
