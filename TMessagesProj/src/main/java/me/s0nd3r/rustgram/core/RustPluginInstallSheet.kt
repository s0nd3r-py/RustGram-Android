package me.s0nd3r.rustgram.core

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.LayoutHelper
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

enum class PluginKind(val label: String, val badgeColor: Int) {
    PYTHON("Python · Совместимость", 0xFF3B82F6.toInt()),
    RUSTGRAM("RustGram · Нативный", 0xFFF97316.toInt())
}

data class PluginMetadataPreview(
    val kind: PluginKind,
    val fileName: String,
    val id: String,
    val name: String,
    val author: String,
    val version: String,
    val description: String,
    val minVersion: String,
    val iconBase64: String,
    val iconUrl: String,
    val rawCode: String
)

object RustPluginInstallSheet {

    @JvmStatic
    fun isPluginFileName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        val lower = name.lowercase(Locale.US)
        return lower.endsWith(".plugin") ||
            lower.endsWith(".py") ||
            lower.endsWith(".rgp") ||
            lower.endsWith(".rgplugin") ||
            lower.endsWith(".wasm")
    }

    @JvmStatic
    fun parsePreview(fileName: String, rawBytes: ByteArray): PluginMetadataPreview {
        val lower = fileName.lowercase(Locale.US)
        val isWasm = lower.endsWith(".wasm") ||
            (rawBytes.size >= 4 &&
                rawBytes[0] == 0x00.toByte() &&
                rawBytes[1] == 0x61.toByte() &&
                rawBytes[2] == 0x73.toByte() &&
                rawBytes[3] == 0x6D.toByte())
        if (isWasm) {
            val baseId = fileName.substringBeforeLast('.').replace(Regex("[^a-zA-Z0-9._-]"), "_")
            return PluginMetadataPreview(
                kind = PluginKind.RUSTGRAM,
                fileName = fileName,
                id = baseId,
                name = baseId,
                author = "RustGram WASM",
                version = "1.0.0",
                description = "Скомпилированный модуль WebAssembly (${rawBytes.size / 1024} КБ).",
                minVersion = "",
                iconBase64 = "",
                iconUrl = "",
                rawCode = ""
            )
        }

        val text = rawBytes.toString(Charsets.UTF_8)
        val trimmed = text.trimStart()
        if (lower.endsWith(".rgp") || lower.endsWith(".rgplugin") || (trimmed.startsWith("{") && text.contains("\"name\""))) {
            return runCatching {
                val obj = JSONObject(trimmed)
                val id = obj.optString("id", fileName.substringBeforeLast('.'))
                PluginMetadataPreview(
                    kind = PluginKind.RUSTGRAM,
                    fileName = fileName,
                    id = id,
                    name = obj.optString("name", id),
                    author = obj.optString("author", "Не указан"),
                    version = obj.optString("version", "1.0.0"),
                    description = obj.optString("description", ""),
                    minVersion = obj.optString("min_version", ""),
                    iconBase64 = obj.optString("avatar", obj.optString("icon_base64", "")),
                    iconUrl = obj.optString("icon_url", obj.optString("avatar_url", "")),
                    rawCode = text
                )
            }.getOrElse { parsePythonPreview(fileName, text) }
        }
        return parsePythonPreview(fileName, text)
    }

    private fun parsePythonPreview(fileName: String, text: String): PluginMetadataPreview {
        val fallbackId = fileName.substringBeforeLast('.').replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val id = extractPyMeta(text, "__id__").ifEmpty { fallbackId }
        val name = extractPyMeta(text, "__name__").ifEmpty { id }
        val author = extractPyMeta(text, "__author__").ifEmpty { "Не указан" }
        val version = extractPyMeta(text, "__version__").ifEmpty { "1.0.0" }
        val description = extractPyMeta(text, "__description__")
        val minVersion = extractPyMeta(text, "__min_version__")
        val iconBase64 = extractPyMeta(text, "__avatar__").ifEmpty { extractPyMeta(text, "__icon_base64__") }
        val iconUrl = extractPyMeta(text, "__icon_url__").ifEmpty { extractPyMeta(text, "__avatar_url__") }
        return PluginMetadataPreview(
            kind = PluginKind.PYTHON,
            fileName = fileName,
            id = id,
            name = name,
            author = author,
            version = version,
            description = description,
            minVersion = minVersion,
            iconBase64 = iconBase64,
            iconUrl = iconUrl,
            rawCode = text
        )
    }

    private fun extractPyMeta(code: String, key: String): String {
        val eq = "$key ="
        val eqTight = "$key="
        for (line in code.lineSequence()) {
            val t = line.trim()
            val rest = when {
                t.startsWith(eq) -> t.removePrefix(eq).trim()
                t.startsWith(eqTight) -> t.removePrefix(eqTight).trim()
                else -> continue
            }
            return unquotePy(rest)
        }
        return ""
    }

    private fun unquotePy(raw: String): String {
        if (raw.length >= 6 && ((raw.startsWith("\"\"\"") && raw.endsWith("\"\"\"")) || (raw.startsWith("'''") && raw.endsWith("'''")))) {
            return raw.substring(3, raw.length - 3)
        }
        if (raw.length >= 2 && ((raw.startsWith('"') && raw.endsWith('"')) || (raw.startsWith('\'') && raw.endsWith('\'')))) {
            return raw.substring(1, raw.length - 1)
                .replace("\\n", "\n")
                .replace("\\\"", "\"")
                .replace("\\'", "'")
        }
        return raw
    }

    @JvmStatic
    fun showFromFile(fragment: BaseFragment, file: File, displayName: String? = null, onInstalled: Runnable? = null) {
        if (!file.isFile || !file.canRead()) return
        Utilities.globalQueue.postRunnable {
            val preview = runCatching {
                val bytes = file.readBytes()
                parsePreview(displayName?.takeIf { it.isNotBlank() } ?: file.name, bytes)
            }.getOrNull() ?: return@postRunnable
            AndroidUtilities.runOnUIThread {
                showPreview(fragment, preview, file, onInstalled)
            }
        }
    }

    @JvmStatic
    fun showPreview(fragment: BaseFragment, preview: PluginMetadataPreview, sourceFile: File? = null, onInstalled: Runnable? = null) {
        val act: Activity = fragment.parentActivity ?: return
        val rp = fragment.resourceProvider
        val sheet = BottomSheet(act, false, rp)
        sheet.fixNavigationBar()

        val bg = Theme.getColor(Theme.key_dialogBackground, rp)
        val textColor = Theme.getColor(Theme.key_dialogTextBlack, rp)
        val subColor = Theme.getColor(Theme.key_dialogTextGray2, rp)
        val iconColor = Theme.getColor(Theme.key_dialogIcon, rp)
        val dividerColor = Theme.getColor(Theme.key_divider, rp)
        val accent = Theme.getColor(Theme.key_featuredStickers_addButton, rp)

        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12f), 0, dp(10f))
        }

        // Native Telegram header row: icon + title + version/author subtitle.
        val headerRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22f), dp(4f), dp(22f), dp(14f))
        }

        val iconView = ImageView(act).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ColorUtils.setAlphaComponent(textColor, 18))
            }
            val fallbackRes = if (preview.kind == PluginKind.RUSTGRAM) R.drawable.settings_filled_solar else R.drawable.msg_settings
            ContextCompat.getDrawable(act, fallbackRes)?.mutate()?.let { d ->
                d.colorFilter = PorterDuffColorFilter(iconColor, PorterDuff.Mode.SRC_IN)
                setImageDrawable(d)
                setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            }
        }
        headerRow.addView(iconView, LayoutHelper.createLinear(48, 48, 0f, 0f, 14f, 0f))
        loadAvatarAsync(iconView, preview)

        val titleBlock = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
        }
        val titleView = TextView(act).apply {
            text = preview.name
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18f)
            typeface = AndroidUtilities.bold()
            setTextColor(textColor)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        titleBlock.addView(titleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        val subtitleParts = buildList {
            add("v${preview.version}")
            if (preview.author.isNotBlank()) add(preview.author)
            add(if (preview.kind == PluginKind.RUSTGRAM) "RustGram" else "Python")
        }
        val subtitleView = TextView(act).apply {
            text = subtitleParts.joinToString(" · ")
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
            setTextColor(subColor)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        titleBlock.addView(subtitleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 2f, 0f, 0f))
        headerRow.addView(titleBlock, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f))
        root.addView(headerRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        // Hairline divider matching native Telegram sheets.
        val topDivider = android.view.View(act).apply { setBackgroundColor(dividerColor) }
        root.addView(topDivider, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 1, 0f, 0f, 0f, 0f))

        // Optional description & file metadata as clean flat rows.
        val bodyBlock = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22f), dp(14f), dp(22f), dp(14f))
        }
        if (preview.description.isNotBlank()) {
            val descTv = TextView(act).apply {
                text = preview.description.trim()
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f)
                setTextColor(textColor)
                setLineSpacing(dp(2f).toFloat(), 1.0f)
            }
            bodyBlock.addView(descTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 10f))
        }
        val metaParts = buildList {
            add(preview.fileName)
            if (preview.minVersion.isNotBlank()) add("min v${preview.minVersion}")
        }
        val metaTv = TextView(act).apply {
            text = metaParts.joinToString(" · ")
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(subColor)
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        bodyBlock.addView(metaTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))
        root.addView(bodyBlock, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        // Native Telegram action row (Cancel / Install).
        val actionsRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(4f), dp(16f), dp(6f))
        }

        val cancelBtn = TextView(act).apply {
            text = org.telegram.messenger.LocaleController.getString(R.string.Cancel)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f)
            typeface = AndroidUtilities.bold()
            gravity = Gravity.CENTER
            setTextColor(Theme.getColor(Theme.key_dialogTextBlue2, rp))
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            background = Theme.createSimpleSelectorRoundRectDrawable(dp(8f), 0, ColorUtils.setAlphaComponent(textColor, 18))
            setOnClickListener { sheet.dismiss() }
        }
        actionsRow.addView(cancelBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 8f, 0f))

        val installBtn = TextView(act).apply {
            text = "Установить"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f)
            typeface = AndroidUtilities.bold()
            gravity = Gravity.CENTER
            setTextColor(Theme.getColor(Theme.key_featuredStickers_buttonText, rp))
            setPadding(dp(20f), dp(10f), dp(20f), dp(10f))
            background = Theme.createSimpleSelectorRoundRectDrawable(
                dp(8f), accent, ColorUtils.blendARGB(accent, Color.BLACK, 0.14f)
            )
            setOnClickListener {
                sheet.dismiss()
                val ok = if (preview.kind == PluginKind.RUSTGRAM && preview.fileName.lowercase(Locale.US).endsWith(".wasm") && sourceFile != null) {
                    val destDir = File(act.filesDir, "rust_plugins_wasm")
                    destDir.mkdirs()
                    runCatching { sourceFile.copyTo(File(destDir, preview.fileName), overwrite = true) }.isSuccess
                } else {
                    RustPluginController.installFromSource(preview.fileName, preview.rawCode) != null
                }
                if (ok) {
                    BulletinFactory.of(fragment).createSuccessBulletin("Установлен: ${preview.name} v${preview.version}").show()
                    onInstalled?.run()
                } else {
                    BulletinFactory.of(fragment).createErrorBulletin("Не удалось установить плагин").show()
                }
            }
        }
        actionsRow.addView(installBtn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT))
        root.addView(actionsRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        val scroll = ScrollView(act).apply { addView(root) }
        sheet.setCustomView(scroll)
        sheet.setBackgroundColor(bg)
        sheet.show()
    }

    private fun loadAvatarAsync(imageView: ImageView, preview: PluginMetadataPreview) {
        if (preview.iconBase64.isBlank() && preview.iconUrl.isBlank()) return
        Utilities.globalQueue.postRunnable {
            val bmp: Bitmap? = runCatching {
                if (preview.iconBase64.isNotBlank()) {
                    val cleaned = preview.iconBase64.substringAfter("base64,", preview.iconBase64).trim()
                    val bytes = Base64.decode(cleaned, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } else if (preview.iconUrl.startsWith("https://")) {
                    val conn = (URL(preview.iconUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 5000
                        readTimeout = 5000
                        instanceFollowRedirects = true
                    }
                    try {
                        conn.inputStream.use { BitmapFactory.decodeStream(it) }
                    } finally {
                        conn.disconnect()
                    }
                } else {
                    null
                }
            }.getOrNull()
            if (bmp != null && !bmp.isRecycled) {
                AndroidUtilities.runOnUIThread {
                    imageView.setPadding(0, 0, 0, 0)
                    imageView.setImageBitmap(bmp)
                }
            }
        }
    }
}
