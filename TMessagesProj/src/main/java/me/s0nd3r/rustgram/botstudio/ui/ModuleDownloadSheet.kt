package me.s0nd3r.rustgram.botstudio.ui

import android.app.Activity
import android.content.DialogInterface
import android.graphics.Color
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.LayerDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import me.s0nd3r.rustgram.botstudio.BotModuleManager
import me.s0nd3r.rustgram.web.GeckoModuleManager
import org.telegram.messenger.AndroidUtilities
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.LayoutHelper
import java.util.Locale

/**
 * Native Telegram BottomSheet displaying clear install instructions, live MB/percentage progress,
 * extraction stage, and error/retry controls for on-demand modules (Python 3.11 Runtime & GeckoView).
 */
class ModuleDownloadSheet(
    private val activity: Activity,
    resourcesProvider: Theme.ResourcesProvider?,
    private val kind: ModuleKind,
    private val autoStartDownload: Boolean = false,
    private val onReadyCallback: (() -> Unit)? = null
) : BottomSheet(activity, false, resourcesProvider) {

    enum class ModuleKind {
        PYTHON_RUNTIME,
        GECKOVIEW
    }

    private fun dp(v: Int): Int = AndroidUtilities.dp(v.toFloat())

    private val stageText: TextView
    private val percentText: TextView
    private val progressBar: ProgressBar
    private val errorText: TextView
    private val primaryBtn: TextView
    private val secondaryBtn: TextView

    private var callbackDispatched = false

    private val pythonListener = object : BotModuleManager.DownloadListener {
        override fun onStateChanged(
            state: Int,
            progressPercent: Int,
            downloadedBytes: Long,
            totalBytes: Long,
            errorMessage: String?
        ) {
            if (kind == ModuleKind.PYTHON_RUNTIME) {
                renderState(state, progressPercent, downloadedBytes, totalBytes, errorMessage)
            }
        }
    }

    private val geckoListener = object : GeckoModuleManager.DownloadListener {
        override fun onStateChanged(
            state: Int,
            progressPercent: Int,
            downloadedBytes: Long,
            totalBytes: Long,
            errorMessage: String?
        ) {
            if (kind == ModuleKind.GECKOVIEW) {
                renderState(state, progressPercent, downloadedBytes, totalBytes, errorMessage)
            }
        }
    }

    init {
        setApplyBottomPadding(true)
        setApplyTopPadding(false)

        val accent = getThemedColor(Theme.key_featuredStickers_addButton)
        val abi = when (kind) {
            ModuleKind.PYTHON_RUNTIME -> BotModuleManager.selectDeviceAbi()
            ModuleKind.GECKOVIEW -> GeckoModuleManager.selectDeviceAbi()
        } ?: "arm"

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(18))
        }

        val titleTv = TextView(activity).apply {
            text = when (kind) {
                ModuleKind.PYTHON_RUNTIME -> "Рантайм Python 3.11 + pip"
                ModuleKind.GECKOVIEW -> "Движок GeckoView"
            }
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
        }
        root.addView(titleTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 6f))

        val descTv = TextView(activity).apply {
            text = when (kind) {
                ModuleKind.PYTHON_RUNTIME -> "Изолированный CPython 3.11 и менеджер пакетов pip ($abi). Устанавливается один раз для запуска Python-ботов без увеличения базового APK."
                ModuleKind.GECKOVIEW -> "Отдельный браузерный движок Mozilla ($abi) для Mini Apps без утяжеления базового APK."
            }
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText3))
        }
        root.addView(descTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 16f))

        val statusRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        stageText = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
        }
        percentText = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            typeface = AndroidUtilities.bold()
            setTextColor(accent)
            gravity = Gravity.END
        }
        statusRow.addView(stageText, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, 0, 0, 8, 0))
        statusRow.addView(percentText, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT))
        root.addView(statusRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 8f))

        val trackBg = Theme.createRoundRectDrawable(
            dp(4),
            ColorUtils.setAlphaComponent(getThemedColor(Theme.key_windowBackgroundWhiteBlackText), 24)
        )
        val fillDrawable = Theme.createRoundRectDrawable(dp(4), accent)
        val progressClip = ClipDrawable(fillDrawable, Gravity.START, ClipDrawable.HORIZONTAL)
        val layers = LayerDrawable(arrayOf(trackBg, progressClip)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }

        progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressDrawable = layers
            indeterminateDrawable?.setTint(accent)
        }
        root.addView(progressBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 8, 0f, 0f, 0f, 10f))

        errorText = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(getThemedColor(Theme.key_text_RedRegular))
            visibility = View.GONE
        }
        root.addView(errorText, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 10f))

        primaryBtn = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            typeface = AndroidUtilities.bold()
            gravity = Gravity.CENTER
            setTextColor(getThemedColor(Theme.key_featuredStickers_buttonText))
            background = Theme.createSimpleSelectorRoundRectDrawable(
                dp(12),
                accent,
                getThemedColor(Theme.key_featuredStickers_addButtonPressed)
            )
        }
        root.addView(primaryBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48, 0f, 4f, 0f, 6f))

        secondaryBtn = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            typeface = AndroidUtilities.bold()
            gravity = Gravity.CENTER
            background = Theme.createSimpleSelectorRoundRectDrawable(
                dp(12),
                Color.TRANSPARENT,
                getThemedColor(Theme.key_listSelector)
            )
        }
        root.addView(secondaryBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 42))

        setCustomView(root)
        setOnShowListener(DialogInterface.OnShowListener {
            BotModuleManager.addListener(pythonListener)
            GeckoModuleManager.addListener(geckoListener)
            syncCurrentState()
            if (autoStartDownload && currentState() == STATE_NOT_INSTALLED) {
                startDownload()
            }
        })
        setOnDismissListener(DialogInterface.OnDismissListener {
            BotModuleManager.removeListener(pythonListener)
            GeckoModuleManager.removeListener(geckoListener)
        })
        syncCurrentState()
    }

    private fun currentState(): Int = when (kind) {
        ModuleKind.PYTHON_RUNTIME -> BotModuleManager.getState(activity)
        ModuleKind.GECKOVIEW -> GeckoModuleManager.getState(activity)
    }

    private fun syncCurrentState() {
        when (kind) {
            ModuleKind.PYTHON_RUNTIME -> renderState(
                BotModuleManager.getState(activity),
                BotModuleManager.getDownloadProgress(),
                BotModuleManager.getDownloadedBytes(),
                BotModuleManager.getTotalBytes(),
                BotModuleManager.getLastError()
            )
            ModuleKind.GECKOVIEW -> renderState(
                GeckoModuleManager.getState(activity),
                GeckoModuleManager.getDownloadProgress(),
                GeckoModuleManager.getDownloadedBytes(),
                GeckoModuleManager.getTotalBytes(),
                GeckoModuleManager.getLastError()
            )
        }
    }

    private fun startDownload() {
        when (kind) {
            ModuleKind.PYTHON_RUNTIME -> BotModuleManager.startDownload(activity)
            ModuleKind.GECKOVIEW -> GeckoModuleManager.startDownload(activity)
        }
    }

    private fun cancelDownload() {
        when (kind) {
            ModuleKind.PYTHON_RUNTIME -> BotModuleManager.cancelDownload()
            ModuleKind.GECKOVIEW -> GeckoModuleManager.cancelDownload()
        }
    }

    private fun uninstallModule() {
        when (kind) {
            ModuleKind.PYTHON_RUNTIME -> BotModuleManager.uninstall(activity)
            ModuleKind.GECKOVIEW -> GeckoModuleManager.uninstall(activity)
        }
    }

    private fun formatMb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f МБ", mb)
    }

    private fun renderState(state: Int, progressPercent: Int, downloaded: Long, total: Long, error: String?) {
        if (!error.isNullOrEmpty() && state != STATE_READY && state != STATE_DOWNLOADING && state != STATE_EXTRACTING) {
            errorText.text = error
            errorText.visibility = View.VISIBLE
        } else {
            errorText.visibility = View.GONE
        }

        when (state) {
            STATE_DOWNLOADING -> {
                if (total > 0L) {
                    progressBar.isIndeterminate = false
                    progressBar.progress = progressPercent.coerceIn(0, 100)
                    stageText.text = "Загрузка: ${formatMb(downloaded)} / ${formatMb(total)}"
                    percentText.text = "$progressPercent%"
                } else {
                    progressBar.isIndeterminate = true
                    stageText.text = "Подключение к GitHub Releases…"
                    percentText.text = ""
                }
                primaryBtn.text = "Скрыть (качать в фоне)"
                primaryBtn.setOnClickListener { dismiss() }
                secondaryBtn.visibility = View.VISIBLE
                secondaryBtn.text = "Отменить загрузку"
                secondaryBtn.setTextColor(getThemedColor(Theme.key_text_RedRegular))
                secondaryBtn.setOnClickListener {
                    cancelDownload()
                    dismiss()
                }
            }
            STATE_EXTRACTING -> {
                progressBar.isIndeterminate = true
                stageText.text = "Проверка подписи и распаковка…"
                percentText.text = "100%"
                primaryBtn.text = "Скрыть"
                primaryBtn.setOnClickListener { dismiss() }
                secondaryBtn.visibility = View.GONE
            }
            STATE_READY -> {
                progressBar.isIndeterminate = false
                progressBar.progress = 100
                val sizeMb = when (kind) {
                    ModuleKind.PYTHON_RUNTIME -> BotModuleManager.getInstalledSizeMb(activity)
                    ModuleKind.GECKOVIEW -> GeckoModuleManager.getInstalledSizeMb(activity)
                }
                stageText.text = "Установлено ($sizeMb МБ)"
                percentText.text = "100%"

                if (onReadyCallback != null && !callbackDispatched) {
                    callbackDispatched = true
                    dismiss()
                    onReadyCallback.invoke()
                    return
                }

                primaryBtn.text = "Готово"
                primaryBtn.setOnClickListener { dismiss() }
                secondaryBtn.visibility = View.VISIBLE
                secondaryBtn.text = "Удалить модуль"
                secondaryBtn.setTextColor(getThemedColor(Theme.key_text_RedRegular))
                secondaryBtn.setOnClickListener {
                    uninstallModule()
                    syncCurrentState()
                }
            }
            STATE_UNSUPPORTED -> {
                progressBar.isIndeterminate = false
                progressBar.progress = 0
                stageText.text = "Не поддерживается устройством"
                percentText.text = ""
                primaryBtn.text = "Закрыть"
                primaryBtn.setOnClickListener { dismiss() }
                secondaryBtn.visibility = View.GONE
            }
            else -> {
                progressBar.isIndeterminate = false
                progressBar.progress = 0
                val approx = if (kind == ModuleKind.PYTHON_RUNTIME) "~16 МБ" else "~55 МБ"
                stageText.text = "Готов к загрузке ($approx)"
                percentText.text = "0%"
                primaryBtn.text = if (!error.isNullOrEmpty()) "Повторить загрузку" else "Скачать и установить"
                primaryBtn.setOnClickListener { startDownload() }
                secondaryBtn.visibility = View.VISIBLE
                secondaryBtn.text = "Закрыть"
                secondaryBtn.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText3))
                secondaryBtn.setOnClickListener { dismiss() }
            }
        }
    }

    companion object {
        private const val STATE_NOT_INSTALLED = 0
        private const val STATE_DOWNLOADING = 1
        private const val STATE_EXTRACTING = 2
        private const val STATE_READY = 3
        private const val STATE_UNSUPPORTED = 4
    }
}
