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
        if (!isPluginFileName(uri.lastPathSegment)) return false
        if (uri.lastPathSegment?.endsWith(".icons", true) == true) IconPackSheet.link(fragment, uri.toString())
        else fromLink(fragment, uri.toString())
        return true
    }

    internal fun fromLink(fragment: BaseFragment, url: String? = null) {
        PluginImport.link(fragment, url, PluginStore.MAX_BYTES) { preview(fragment, it) }
    }

    internal fun capabilityLabel(key: String): String = when (key) {
        "send_hook" -> "исходящие сообщения"
        "request_hook" -> "наблюдение за запросами"
        "update_hook" -> "наблюдение за обновлениями"
        "menu_item" -> "пункты меню"
        "clipboard" -> "буфер обмена"
        "draft" -> "черновик чата"
        "timer" -> "таймеры"
        "settings" -> "настройки"
        else -> key
    }

    internal fun riskLabel(risk: String): String = when (risk) {
        "incompatible" -> getString(R.string.RGPluginRiskIncompatible)
        "high" -> getString(R.string.RGPluginRiskHigh)
        "medium" -> getString(R.string.RGPluginRiskMedium)
        else -> getString(R.string.RGPluginRiskLow)
    }

    internal fun formatMetadataSummary(data: org.json.JSONObject, sha256: String? = null): String {
        val unsupported = data.optJSONArray("unsupported")
        val caps = data.optJSONArray("capabilities")
        val warnings = data.optJSONArray("warnings")
        val risk = data.optString("risk", "low")
        return buildList {
            add(riskLabel(risk))
            val idLine = listOf(
                data.optString("id"),
                data.optString("category").take(32),
                data.optString("min_version").takeIf { it.isNotBlank() }?.let { "min $it" }.orEmpty()
            ).filter { it.isNotBlank() }.joinToString(" · ")
            if (idLine.isNotBlank()) add(idLine)
            add(listOf(data.optString("version").take(32), data.optString("author").take(80))
                .filter { it.isNotBlank() }.joinToString(" · "))
            add(data.optString("description").trim().take(400))
            if (caps != null && caps.length() > 0) {
                val list = (0 until caps.length()).map { capabilityLabel(caps.optString(it)) }.joinToString(", ")
                add(formatString(R.string.RGPluginCapabilities, list.take(200)))
            }
            if (warnings != null && warnings.length() > 0) {
                val list = (0 until warnings.length()).map { warnings.optString(it) }.joinToString(", ")
                add(formatString(R.string.RGPluginWarnings, list.take(180)))
            }
            if (unsupported != null && unsupported.length() > 0) {
                add(formatString(R.string.RGPluginIncompatible, unsupported.join(", ").take(180)))
            }
            if (!sha256.isNullOrBlank()) {
                add(formatString(R.string.RGPluginSha256, sha256.take(16)))
            }
            add(getString(R.string.RGPluginAccess))
        }.filter { it.isNotBlank() }.joinToString("\n\n")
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
            val risk = data.optString("risk", "low")
            val sha = runCatching {
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { "%02x".format(it) }
            }.getOrNull()
            val details = formatMetadataSummary(data, sha)
            val risky = risk == "high" || risk == "incompatible"
            val button = when {
                risky -> R.string.RGPluginInstallAnyway
                preview.replacing -> R.string.RGPluginReplace
                else -> R.string.RGPluginInstall
            }
            val dialog = AlertDialog.Builder(activity, fragment.resourceProvider)
                .setTitle(data.getString("name").take(80)).setMessage(details)
                .setPositiveButton(getString(button)) { _, _ -> install(fragment, preview, onInstalled) }
                .setNegativeButton(getString(R.string.Cancel), null).create()
            fragment.showDialog(dialog)
            if (risky) {
                (dialog.getButton(AlertDialog.BUTTON_POSITIVE) as? android.widget.TextView)
                    ?.setTextColor(org.telegram.ui.ActionBar.Theme.getColor(org.telegram.ui.ActionBar.Theme.key_text_RedBold, fragment.resourceProvider))
            }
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
