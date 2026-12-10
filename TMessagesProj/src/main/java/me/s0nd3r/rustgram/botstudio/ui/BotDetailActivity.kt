package me.s0nd3r.rustgram.botstudio.ui

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import me.s0nd3r.rustgram.botstudio.BotAiAssistant
import me.s0nd3r.rustgram.botstudio.BotForegroundService
import me.s0nd3r.rustgram.botstudio.BotLanguage
import me.s0nd3r.rustgram.botstudio.BotLogEntry
import me.s0nd3r.rustgram.botstudio.BotModuleManager
import me.s0nd3r.rustgram.botstudio.BotProject
import me.s0nd3r.rustgram.botstudio.BotRunState
import me.s0nd3r.rustgram.botstudio.BotRuntimeSnapshot
import me.s0nd3r.rustgram.botstudio.BotSecretVault
import me.s0nd3r.rustgram.botstudio.BotStorageManager
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import uz.unnarsx.cherrygram.preferences.BaseCGPreferencesEntry
import java.io.File
import java.util.Locale

/**
 * Native CherryGram/Telegram detail dashboard for a single bot:
 * process controls, visible Python runtime installer/progress, clean diagnostic error actions,
 * token management, project files, pip packages with live install sheet, AI generation, and logs.
 */
class BotDetailActivity(private val botId: String) : BaseCGPreferencesEntry(),
    BotForegroundService.StatusListener,
    BotModuleManager.DownloadListener {

    companion object {
        private const val ROW_STATUS_INFO = 1
        private const val ROW_START_STOP = 2
        private const val ROW_PAUSE_RESUME = 3
        private const val ROW_RESTART = 4
        private const val ROW_PYTHON_RUNTIME = 15
        private const val ROW_INSTALL_MISSING = 5
        private const val ROW_APPLY_AUTOFIX = 6
        private const val ROW_TOKEN = 7
        private const val ROW_NEW_FILE = 8
        private const val ROW_PIP = 9
        private const val ROW_AI = 10
        private const val ROW_EDITOR = 11
        private const val ROW_FULL_LOGS = 12
        private const val ROW_CLEAR_LOGS = 13
        private const val ROW_DELETE = 14
        private const val ROW_FILE_BASE = 200
    }

    private fun dp(v: Int): Int = AndroidUtilities.dp(v.toFloat())

    private var tokenRevealed = false
    private var currentSnapshot = BotForegroundService.getSnapshot(botId)
    private var sourceFiles: List<File> = emptyList()
    private var srcRoot: File? = null

    private var logsPreviewBox: ScrollView? = null
    private var logsPreviewContainer: LinearLayout? = null
    private var activePipLogSink: ((BotLogEntry) -> Unit)? = null
    private var lastRuntimeProgressStep = -1

    override fun getTitle(): CharSequence {
        val project = BotStorageManager.getBot(botId)
        return project?.name ?: "Бот"
    }

    override fun getKey(): String = "rg_bot_detail"

    override fun onFragmentCreate(): Boolean {
        BotForegroundService.addListener(this)
        BotModuleManager.addListener(this)
        return super.onFragmentCreate()
    }

    override fun onFragmentDestroy() {
        BotForegroundService.removeListener(this)
        BotModuleManager.removeListener(this)
        activePipLogSink = null
        super.onFragmentDestroy()
    }

    override fun onResume() {
        super.onResume()
        currentSnapshot = BotForegroundService.getSnapshot(botId)
        refreshLogsView()
        updateRows(true)
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        val project = BotStorageManager.getBot(botId) ?: return
        currentSnapshot = BotForegroundService.getSnapshot(botId)

        val stateLabel = when (currentSnapshot.state) {
            BotRunState.RUNNING -> "Работает"
            BotRunState.PAUSED -> "На паузе"
            BotRunState.STARTING -> "Запуск…"
            BotRunState.INSTALLING_DEPS -> "Установка pip…"
            BotRunState.ERROR -> "Ошибка"
            BotRunState.STOPPED -> "Остановлен"
        }

        val isActive = currentSnapshot.state == BotRunState.RUNNING ||
            currentSnapshot.state == BotRunState.PAUSED ||
            currentSnapshot.state == BotRunState.STARTING

        items.add(UItem.asHeader("Управление · @${project.username}"))
        items.add(UItem.asButton(ROW_STATUS_INFO, R.drawable.msg_info, "Состояние", stateLabel))
        val ctx = context ?: parentActivity
        if (project.language == BotLanguage.PYTHON && !BotModuleManager.isReady(ctx)) {
            val pyState = BotModuleManager.getState(ctx)
            val pyStatus = when (pyState) {
                BotModuleManager.STATE_DOWNLOADING -> {
                    val total = BotModuleManager.getTotalBytes()
                    val done = BotModuleManager.getDownloadedBytes()
                    if (total > 0L) {
                        String.format(Locale.US, "%d%% · %.1f/%.1f МБ", BotModuleManager.getDownloadProgress(), done / (1024.0 * 1024.0), total / (1024.0 * 1024.0))
                    } else {
                        "Подключение…"
                    }
                }
                BotModuleManager.STATE_EXTRACTING -> "Распаковка…"
                BotModuleManager.STATE_UNSUPPORTED -> "Недоступно"
                else -> "Скачать (~16 МБ)"
            }
            items.add(UItem.asButton(ROW_PYTHON_RUNTIME, R.drawable.msg_download, "Python 3.11 + pip", pyStatus).accent())
        }
        if (isActive) {
            items.add(UItem.asButton(ROW_START_STOP, R.drawable.msg_cancel, "Остановить бота").red())
            items.add(
                UItem.asButton(
                    ROW_PAUSE_RESUME,
                    if (currentSnapshot.state == BotRunState.PAUSED) R.drawable.msg_round_play_m else R.drawable.msg_round_pause_m,
                    if (currentSnapshot.state == BotRunState.PAUSED) "Продолжить" else "Пауза"
                )
            )
            items.add(UItem.asButton(ROW_RESTART, R.drawable.msg_retry, "Перезапустить"))
        } else {
            items.add(UItem.asButton(ROW_START_STOP, R.drawable.msg_round_play_m, "Запустить бота").accent())
        }

        val missing = currentSnapshot.missingPackage
        val fix = currentSnapshot.autoFix
        val errText = currentSnapshot.errorSummary
        val hasDiagnostic = !missing.isNullOrEmpty() || fix != null || (currentSnapshot.state == BotRunState.ERROR && !errText.isNullOrEmpty())

        if (hasDiagnostic) {
            items.add(UItem.asShadow(null))
            items.add(UItem.asHeader("Диагностика ошибки"))
            if (!missing.isNullOrEmpty()) {
                items.add(
                    UItem.asButton(
                        ROW_INSTALL_MISSING,
                        R.drawable.msg_download,
                        "Установить «$missing» и перезапустить"
                    ).accent()
                )
            }
            if (fix != null) {
                items.add(
                    UItem.asButton(
                        ROW_APPLY_AUTOFIX,
                        R.drawable.msg_edit,
                        fix.title
                    ).accent()
                )
            }
            val footer = buildString {
                if (!errText.isNullOrEmpty()) append(errText)
                if (fix != null) {
                    if (isNotEmpty()) append("\n")
                    append(fix.description)
                }
            }
            items.add(UItem.asShadow(footer.ifEmpty { null }))
        } else {
            items.add(UItem.asShadow(null))
        }

        // Token & Files
        val tok = BotSecretVault.getBotToken(botId)
        val shownToken = if (tokenRevealed) tok else BotSecretVault.maskToken(tok)
        items.add(UItem.asHeader("Файлы и доступ"))
        items.add(UItem.asButton(ROW_TOKEN, R.drawable.msg_secret, "Токен бота", shownToken))

        val root = BotStorageManager.getSrcDir(botId)
        srcRoot = root
        sourceFiles = BotStorageManager.listSourceFiles(botId)
        for ((idx, f) in sourceFiles.withIndex()) {
            val rel = f.relativeTo(root).path.replace("\\", "/")
            val isEntry = project.entryFile == rel
            items.add(
                UItem.asButton(
                    ROW_FILE_BASE + idx,
                    R.drawable.msg_edit,
                    rel,
                    if (isEntry) "Точка входа" else "${f.length()} Б"
                )
            )
        }
        items.add(UItem.asButton(ROW_NEW_FILE, R.drawable.msg_add, "Создать файл").accent())
        items.add(UItem.asShadow("Нажмите на файл для редактирования или удерживайте для переименования и удаления."))

        // Tools
        items.add(UItem.asHeader("Инструменты"))
        if (project.language.supportsPip) {
            val pipVal = if (project.pipPackages.isNotEmpty()) "${project.pipPackages.size}" else "Установить"
            items.add(UItem.asButton(ROW_PIP, R.drawable.msg_download, "Пакеты Python (pip)", pipVal))
        }
        items.add(UItem.asButton(ROW_AI, R.drawable.msg_bot, "Улучшить код через ИИ"))
        items.add(UItem.asButton(ROW_EDITOR, R.drawable.msg_edit, "Редактор кода", project.entryFile))
        items.add(UItem.asShadow(null))

        // Logs
        ensureLogsPreviewView(context ?: parentActivity)
        refreshLogsView()
        items.add(UItem.asHeader("Журнал работы"))
        logsPreviewBox?.let {
            items.add(UItem.asCustom(it, 180))
        }
        items.add(UItem.asButton(ROW_FULL_LOGS, R.drawable.msg_list, "Открыть полный журнал"))
        items.add(UItem.asButton(ROW_CLEAR_LOGS, R.drawable.msg_clear, "Очистить журнал"))
        items.add(UItem.asShadow(null))

        // Danger delete
        items.add(UItem.asButton(ROW_DELETE, R.drawable.msg_delete, "Удалить бота").red())
        items.add(UItem.asShadow(null))
    }

    private fun ensureLogsPreviewView(ctx: Context?) {
        if (ctx == null || logsPreviewBox != null) return
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = true
            setOnTouchListener { v, _ ->
                v.parent?.requestDisallowInterceptTouchEvent(true)
                false
            }
            addView(container, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat()))
        }
        logsPreviewContainer = container
        logsPreviewBox = scroll
    }

    private fun refreshLogsView() {
        val container = logsPreviewContainer ?: return
        val scroll = logsPreviewBox ?: return
        container.removeAllViews()
        val entries = BotForegroundService.getLogs(botId).takeLast(60)
        if (entries.isEmpty()) {
            val ctx = context ?: parentActivity ?: return
            container.addView(TextView(ctx).apply {
                tag = "empty"
                text = "Логи пока пусты. Запустите бота выше."
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f)
                setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText3))
            })
            return
        }
        for (entry in entries) {
            appendLogTextView(container, entry)
        }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun appendLogTextView(container: LinearLayout, entry: BotLogEntry) {
        val ctx = context ?: parentActivity ?: return
        if (container.childCount == 1 && (container.getChildAt(0) as? TextView)?.tag == "empty") {
            container.removeAllViews()
        }
        if (container.childCount >= 60) {
            container.removeViewAt(0)
        }
        container.addView(TextView(ctx).apply {
            text = entry.text
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f)
            setTextColor(
                if (entry.isError) getThemedColor(Theme.key_text_RedRegular)
                else getThemedColor(Theme.key_windowBackgroundWhiteBlackText)
            )
            setPadding(0, dp(1), 0, dp(1))
        })
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        val ctx = context ?: parentActivity ?: return
        val project = BotStorageManager.getBot(botId) ?: return
        when (item.id) {
            ROW_START_STOP -> toggleRunStop(ctx, project)
            ROW_PAUSE_RESUME -> togglePauseResume(ctx)
            ROW_PYTHON_RUNTIME -> openPythonDownloadSheet(autoStart = BotModuleManager.getState(ctx) == BotModuleManager.STATE_NOT_INSTALLED, startBotWhenReady = false)
            ROW_RESTART -> {
                if (ensureRuntimeReadyOrPrompt(ctx, project)) {
                    BotForegroundService.restartBot(ctx, botId)
                }
            }
            ROW_INSTALL_MISSING -> {
                val missing = currentSnapshot.missingPackage ?: return
                runPipInstallWithDialog(ctx, listOf(missing), restartAfter = true)
            }
            ROW_APPLY_AUTOFIX -> {
                val fix = currentSnapshot.autoFix ?: return
                val fn = fix.fileName ?: project.entryFile
                if (BotStorageManager.applyLineFix(botId, fn, fix.lineNumber, fix.fixedLineContent)) {
                    BotForegroundService.restartBot(ctx, botId)
                    BulletinFactory.of(this).createSuccessBulletin("Исправлено (${fn}:${fix.lineNumber})").show()
                }
            }
            ROW_TOKEN -> {
                tokenRevealed = !tokenRevealed
                updateRows(true)
            }
            ROW_NEW_FILE -> showNewFileDialog(ctx, project)
            ROW_PIP -> showPipInstallDialog(ctx)
            ROW_AI -> showAiGenerateDialog(ctx, project)
            ROW_EDITOR -> presentFragment(BotCodeEditorActivity(botId, project.entryFile))
            ROW_FULL_LOGS -> showFullLogsDialog(ctx)
            ROW_CLEAR_LOGS -> {
                BotForegroundService.clearBotLogs(botId)
                refreshLogsView()
            }
            ROW_DELETE -> confirmDeleteBot(ctx, project)
            else -> {
                val idx = item.id - ROW_FILE_BASE
                val root = srcRoot
                if (root != null && idx in sourceFiles.indices) {
                    val rel = sourceFiles[idx].relativeTo(root).path.replace("\\", "/")
                    presentFragment(BotCodeEditorActivity(botId, rel))
                }
            }
        }
    }

    override fun onLongClick(item: UItem, view: View, position: Int, x: Float, y: Float): Boolean {
        if (item.id == ROW_TOKEN) {
            val raw = BotSecretVault.getBotToken(botId)
            if (raw.isNotEmpty()) {
                AndroidUtilities.addToClipboard(raw)
                BulletinFactory.of(this).createSuccessBulletin("Токен скопирован в буфер").show()
            }
            return true
        }
        val idx = item.id - ROW_FILE_BASE
        val root = srcRoot
        val project = BotStorageManager.getBot(botId)
        if (root != null && idx in sourceFiles.indices) {
            val rel = sourceFiles[idx].relativeTo(root).path.replace("\\", "/")
            showFileOptionsDialog(rel, project?.entryFile == rel)
            return true
        }
        return super.onLongClick(item, view, position, x, y)
    }

    private fun toggleRunStop(ctx: Context, project: BotProject) {
        val active = currentSnapshot.state == BotRunState.RUNNING ||
            currentSnapshot.state == BotRunState.PAUSED ||
            currentSnapshot.state == BotRunState.STARTING
        if (active) {
            BotForegroundService.stopBot(ctx, botId)
        } else if (ensureRuntimeReadyOrPrompt(ctx, project)) {
            BotForegroundService.startBot(ctx, botId)
        }
    }

    private fun togglePauseResume(ctx: Context) {
        if (currentSnapshot.state == BotRunState.PAUSED) {
            BotForegroundService.resumeBot(ctx, botId)
        } else if (currentSnapshot.state == BotRunState.RUNNING) {
            BotForegroundService.pauseBot(ctx, botId)
        }
    }

    private fun ensureRuntimeReadyOrPrompt(ctx: Context, project: BotProject): Boolean {
        if (project.language == BotLanguage.PYTHON && !BotModuleManager.isReady(ctx)) {
            if (!BotModuleManager.isDeviceSupported()) {
                BulletinFactory.of(this).createErrorBulletin("Требуется Android 8.0+ (ARM/ARM64)").show()
                return false
            }
            openPythonDownloadSheet(
                autoStart = (BotModuleManager.getState(ctx) == BotModuleManager.STATE_NOT_INSTALLED),
                startBotWhenReady = true
            )
            return false
        }
        return true
    }

    private fun openPythonDownloadSheet(autoStart: Boolean, startBotWhenReady: Boolean) {
        val act = parentActivity ?: return
        showDialog(
            ModuleDownloadSheet(
                act,
                resourceProvider,
                ModuleDownloadSheet.ModuleKind.PYTHON_RUNTIME,
                autoStartDownload = autoStart,
                onReadyCallback = if (startBotWhenReady) {
                    {
                        if (parentActivity != null) {
                            BotForegroundService.startBot(act, botId)
                        }
                    }
                } else null
            )
        )
    }

    private fun showFullLogsDialog(ctx: Context) {
        val entries = BotForegroundService.getLogs(botId)
        val fullText = if (entries.isEmpty()) "Журнал пуст." else entries.joinToString("\n") { it.text }
        val tv = TextView(ctx).apply {
            text = fullText
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f)
            setTextIsSelectable(true)
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        val sv = ScrollView(ctx).apply { addView(tv) }
        val b = AlertDialog.Builder(ctx, resourceProvider)
        b.setTitle("Журнал работы")
        b.setView(sv)
        b.setNeutralButton("Копировать") { _, _ ->
            AndroidUtilities.addToClipboard(fullText)
            BulletinFactory.of(this).createSuccessBulletin("Логи скопированы").show()
        }
        b.setPositiveButton(LocaleController.getString(R.string.OK), null)
        showDialog(b.create())
    }

    private fun showPipInstallDialog(ctx: Context) {
        if (!BotModuleManager.isReady(ctx)) {
            openPythonDownloadSheet(autoStart = true, startBotWhenReady = false)
            return
        }
        val input = EditTextBoldCursor(ctx).apply {
            hint = "например: aiogram, aiohttp"
            isSingleLine = true
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
        }
        val wrap = FrameLayout(ctx).apply {
            addView(input, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.FILL_HORIZONTAL, 20f, 8f, 20f, 8f))
        }
        val b = AlertDialog.Builder(ctx, resourceProvider)
        b.setTitle("Установить пакеты pip")
        b.setView(wrap)
        b.setPositiveButton("Установить") { _, _ ->
            val pkgs = input.text?.toString().orEmpty()
                .split(",", " ", "\n")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (pkgs.isEmpty()) return@setPositiveButton
            runPipInstallWithDialog(ctx, pkgs, restartAfter = false)
        }
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(b.create())
    }

    private fun runPipInstallWithDialog(ctx: Context, pkgs: List<String>, restartAfter: Boolean) {
        val accent = getThemedColor(Theme.key_featuredStickers_addButton)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val spinner = ProgressBar(ctx).apply { isIndeterminate = true }
        val statusTv = TextView(ctx).apply {
            text = "pip install ${pkgs.joinToString(" ")}…"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
        }
        headerRow.addView(spinner, LayoutHelper.createLinear(20, 20, 0f, 0f, 10f, 0f))
        headerRow.addView(statusTv, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f))
        root.addView(headerRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 10f))

        val logTv = TextView(ctx).apply {
            text = "Подготовка окружения…"
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f)
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText))
        }
        val logScroll = ScrollView(ctx).apply {
            background = Theme.createRoundRectDrawable(
                dp(8),
                ColorUtils.setAlphaComponent(getThemedColor(Theme.key_windowBackgroundWhiteBlackText), 12)
            )
            setPadding(dp(10), dp(8), dp(10), dp(8))
            addView(logTv)
        }
        root.addView(logScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 150))

        val dialog = AlertDialog.Builder(ctx, resourceProvider)
            .setTitle("Установка пакетов Python")
            .setView(root)
            .setPositiveButton("Скрыть", null)
            .create()
        dialog.setCanceledOnTouchOutside(false)

        val logLines = ArrayList<String>()
        activePipLogSink = { entry ->
            logLines.add(entry.text)
            if (logLines.size > 40) logLines.removeAt(0)
            logTv.text = logLines.joinToString("\n")
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
        dialog.setOnDismissListener { activePipLogSink = null }
        showDialog(dialog)

        BotForegroundService.installPackagesAndOptionallyRestart(ctx, botId, pkgs, restartAfter) { ok, msg ->
            if (parentActivity == null) return@installPackagesAndOptionallyRestart
            spinner.visibility = View.GONE
            statusTv.text = msg
            statusTv.setTextColor(
                if (ok) accent else getThemedColor(Theme.key_text_RedRegular)
            )
            updateRows(true)
            if (ok) BulletinFactory.of(this).createSuccessBulletin(msg).show()
            else BulletinFactory.of(this).createErrorBulletin(msg).show()
        }
    }

    private fun showFileOptionsDialog(relPath: String, isEntry: Boolean) {
        val ctx = context ?: return
        val items = arrayOf<CharSequence>(
            "Открыть в редакторе",
            "Переименовать",
            "Сделать точкой входа",
            "Удалить файл"
        )
        val b = AlertDialog.Builder(ctx, resourceProvider)
        b.setTitle(relPath)
        b.setItems(items) { _, which ->
            when (which) {
                0 -> presentFragment(BotCodeEditorActivity(botId, relPath))
                1 -> promptRenameFile(relPath)
                2 -> {
                    val proj = BotStorageManager.getBot(botId)
                    if (proj != null && !isEntry) {
                        BotStorageManager.saveBotMeta(proj.copy(entryFile = relPath))
                        updateRows(true)
                        BulletinFactory.of(this).createSuccessBulletin("Точка входа: $relPath").show()
                    }
                }
                3 -> {
                    if (isEntry) {
                        BulletinFactory.of(this).createErrorBulletin("Нельзя удалить активную точку входа").show()
                    } else {
                        BotStorageManager.deleteSourceFile(botId, relPath)
                        updateRows(true)
                    }
                }
            }
        }
        showDialog(b.create())
    }

    private fun showNewFileDialog(ctx: Context, project: BotProject) {
        val input = EditTextBoldCursor(ctx).apply {
            hint = "например: utils${project.language.fileExtension}"
            isSingleLine = true
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
        }
        val wrap = FrameLayout(ctx).apply {
            addView(input, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.FILL_HORIZONTAL, 20f, 8f, 20f, 8f))
        }
        val b = AlertDialog.Builder(ctx, resourceProvider)
        b.setTitle("Новый файл")
        b.setView(wrap)
        b.setPositiveButton("Создать") { _, _ ->
            val name = input.text?.toString()?.trim().orEmpty()
            if (name.isNotEmpty() && !name.contains("..")) {
                BotStorageManager.writeSourceFile(botId, name, "")
                updateRows(true)
                presentFragment(BotCodeEditorActivity(botId, name))
            }
        }
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(b.create())
    }

    private fun promptRenameFile(oldRel: String) {
        val ctx = context ?: return
        val input = EditTextBoldCursor(ctx).apply {
            setText(oldRel)
            isSingleLine = true
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
        }
        val wrap = FrameLayout(ctx).apply {
            addView(input, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.FILL_HORIZONTAL, 20f, 8f, 20f, 8f))
        }
        val b = AlertDialog.Builder(ctx, resourceProvider)
        b.setTitle("Переименовать файл")
        b.setView(wrap)
        b.setPositiveButton("Сохранить") { _, _ ->
            val next = input.text?.toString()?.trim().orEmpty()
            if (next.isNotEmpty() && BotStorageManager.renameSourceFile(botId, oldRel, next)) {
                updateRows(true)
            }
        }
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(b.create())
    }

    private fun showAiGenerateDialog(ctx: Context, project: BotProject) {
        if (BotSecretVault.getAiApiKey().isBlank()) {
            BulletinFactory.of(this).createErrorBulletin("Сначала укажите API-ключ в настройках Bot Studio").show()
            return
        }
        val input = EditTextBoldCursor(ctx).apply {
            hint = "Опишите задачу для бота…"
            isSingleLine = false
            maxLines = 4
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
        }
        val wrap = FrameLayout(ctx).apply {
            addView(input, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.FILL_HORIZONTAL, 20f, 8f, 20f, 8f))
        }
        val b = AlertDialog.Builder(ctx, resourceProvider)
        b.setTitle("ИИ-генерация кода")
        b.setView(wrap)
        b.setPositiveButton("Сгенерировать") { _, _ ->
            val prompt = input.text?.toString()?.trim().orEmpty()
            if (prompt.isEmpty()) return@setPositiveButton
            val srcMap = HashMap<String, String>()
            val root = BotStorageManager.getSrcDir(botId)
            for (f in BotStorageManager.listSourceFiles(botId)) {
                val rel = f.relativeTo(root).path.replace("\\", "/")
                srcMap[rel] = BotStorageManager.readSourceFile(botId, rel)
            }
            val spinner = AlertDialog(ctx, AlertDialog.ALERT_TYPE_SPINNER).apply {
                setMessage("Генерация кода через ИИ…")
                show()
            }
            BotAiAssistant.generateBotCodeAsync(project, srcMap, prompt) { ok, files, msg ->
                try {
                    spinner.dismiss()
                } catch (_: Throwable) {
                }
                if (parentActivity == null) return@generateBotCodeAsync
                if (!ok) {
                    BulletinFactory.of(this).createErrorBulletin(msg).show()
                } else {
                    for (gf in files) {
                        BotStorageManager.writeSourceFile(botId, gf.fileName, gf.content)
                    }
                    updateRows(true)
                    BulletinFactory.of(this).createSuccessBulletin(msg).show()
                }
            }
        }
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(b.create())
    }

    private fun confirmDeleteBot(ctx: Context, project: BotProject) {
        val b = AlertDialog.Builder(ctx, resourceProvider)
        b.setTitle("Удалить бота «${project.name}»?")
        b.setMessage("Локальные файлы, виртуальное окружение и сохранённый токен будут удалены с устройства.")
        b.setPositiveButton(LocaleController.getString(R.string.Delete)) { _, _ ->
            BotForegroundService.stopBot(ctx, botId)
            BotStorageManager.deleteBot(botId)
            finishFragment()
        }
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(b.create())
    }

    override fun onBotStateChanged(botId: String, snapshot: BotRuntimeSnapshot) {
        if (botId == this.botId && parentActivity != null) {
            val prev = currentSnapshot.state
            currentSnapshot = snapshot
            updateRows(true)
            if (snapshot.state == BotRunState.ERROR && prev != BotRunState.ERROR && !snapshot.errorSummary.isNullOrEmpty()) {
                BulletinFactory.of(this).createErrorBulletin(snapshot.errorSummary).show()
            }
        }
    }

    override fun onBotLogAppended(botId: String, entry: BotLogEntry) {
        if (botId == this.botId && parentActivity != null) {
            activePipLogSink?.invoke(entry)
            val container = logsPreviewContainer ?: return
            val scroll = logsPreviewBox ?: return
            appendLogTextView(container, entry)
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    override fun onStateChanged(state: Int, progressPercent: Int, downloadedBytes: Long, totalBytes: Long, errorMessage: String?) {
        if (parentActivity == null) return
        if (state == BotModuleManager.STATE_DOWNLOADING && totalBytes > 0L) {
            val step = progressPercent / 5
            if (step == lastRuntimeProgressStep && progressPercent in 1..99) return
            lastRuntimeProgressStep = step
        } else {
            lastRuntimeProgressStep = -1
        }
        updateRows(true)
    }
}
