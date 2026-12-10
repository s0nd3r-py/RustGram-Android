package me.s0nd3r.rustgram.botstudio.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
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
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.HeaderCell
import org.telegram.ui.Cells.ShadowSectionCell
import org.telegram.ui.Cells.TextCell
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper

/**
 * Per-bot dashboard inside Bot Studio: live status & uptime, masked token controls,
 * Run/Pause/Restart controls, auto-detected dependency / syntax-fix prompts,
 * multi-file workspace manager, pip package installer, AI assistant, and live log console.
 */
class BotDetailActivity(private val botId: String) : BaseFragment(), BotForegroundService.StatusListener {

    private fun dp(v: Int): Int = AndroidUtilities.dp(v.toFloat())

    private var tokenRevealed = false
    private lateinit var contentContainer: LinearLayout
    private lateinit var logsContainer: LinearLayout
    private lateinit var logsScroll: ScrollView
    private var statusBadgeView: TextView? = null
    private var runBtn: TextView? = null
    private var pauseBtn: TextView? = null
    private var restartBtn: TextView? = null
    private var tokenCell: TextCell? = null
    private var diagnosticCard: LinearLayout? = null
    private var filesListBox: LinearLayout? = null
    private var pipInfoCell: TextCell? = null

    private var currentSnapshot = BotForegroundService.getSnapshot(botId)

    override fun createView(context: Context): View {
        val project = BotStorageManager.getBot(botId)
        actionBar.setBackButtonImage(R.drawable.ic_ab_back)
        actionBar.setAllowOverlayTitle(true)
        actionBar.setTitle(project?.name ?: "Бот")
        actionBar.setSubtitle(project?.let { "@${it.username} · ${it.language.displayName}" } ?: "")
        actionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                if (id == -1) finishFragment()
            }
        })

        val scroll = ScrollView(context).apply {
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundGray))
        }
        contentContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(contentContainer, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat()))

        buildUi(context)
        BotForegroundService.addListener(this)
        fragmentView = scroll
        return scroll
    }

    private fun buildUi(context: Context) {
        contentContainer.removeAllViews()
        val project = BotStorageManager.getBot(botId) ?: return

        // Top controls & status card
        val topCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite))
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        val statusRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val stateTitle = TextView(context).apply {
            text = "Статус процесса"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText))
        }
        statusRow.addView(stateTitle, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f))

        statusBadgeView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
            typeface = AndroidUtilities.bold()
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        statusRow.addView(statusBadgeView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT))
        topCard.addView(statusRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 12f))

        val actionsRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        runBtn = createPillButton(context, "", true) { toggleRunStop(project) }
        pauseBtn = createPillButton(context, "", false) { togglePauseResume() }
        restartBtn = createPillButton(context, "Рестарт", false) {
            if (ensureRuntimeReadyOrPrompt(project)) {
                BotForegroundService.restartBot(context, botId)
            }
        }
        actionsRow.addView(runBtn, LayoutHelper.createLinear(0, 40, 1f, 0, 0, 8, 0))
        actionsRow.addView(pauseBtn, LayoutHelper.createLinear(0, 40, 1f, 0, 0, 8, 0))
        actionsRow.addView(restartBtn, LayoutHelper.createLinear(0, 40, 0.8f))
        topCard.addView(actionsRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))
        contentContainer.addView(topCard)

        // Diagnostic banner (auto-dep install & auto-fix)
        diagnosticCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite))
        }
        contentContainer.addView(diagnosticCard)

        // Token row (masked by default)
        tokenCell = TextCell(context, resourceProvider).apply {
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite))
            setOnClickListener {
                tokenRevealed = !tokenRevealed
                refreshTokenRow()
            }
            setOnLongClickListener {
                val raw = BotSecretVault.getBotToken(botId)
                if (raw.isNotEmpty()) {
                    AndroidUtilities.addToClipboard(raw)
                    BulletinFactory.of(this@BotDetailActivity).createSuccessBulletin("Токен скопирован в буфер").show()
                }
                true
            }
        }
        refreshTokenRow()
        contentContainer.addView(tokenCell)
        contentContainer.addView(ShadowSectionCell(context, resourceProvider))

        // Files section
        val filesCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite))
        }
        filesCard.addView(HeaderCell(context, resourceProvider).apply { setText("Файлы проекта") })
        filesListBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        filesCard.addView(filesListBox)
        filesCard.addView(TextCell(context, resourceProvider).apply {
            setColors(Theme.key_windowBackgroundWhiteBlueText4, Theme.key_windowBackgroundWhiteBlueText4)
            setTextAndIcon("Создать файл", R.drawable.msg_add, false)
            setOnClickListener { showNewFileDialog() }
        })
        contentContainer.addView(filesCard)
        refreshFilesList()
        contentContainer.addView(ShadowSectionCell(context, resourceProvider))

        // Packages & AI section
        val toolsCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite))
        }
        toolsCard.addView(HeaderCell(context, resourceProvider).apply { setText("Инструменты") })
        if (project.language.supportsPip) {
            pipInfoCell = TextCell(context, resourceProvider).apply {
                setOnClickListener { showPipInstallDialog() }
            }
            refreshPipRow(project)
            toolsCard.addView(pipInfoCell)
        }
        toolsCard.addView(TextCell(context, resourceProvider).apply {
            setTextAndIcon("Сгенерировать / улучшить через ИИ", R.drawable.msg_bot, true)
            setOnClickListener { showAiGenerateDialog(project) }
        })
        toolsCard.addView(TextCell(context, resourceProvider).apply {
            setTextAndIcon("Редактировать код (${project.entryFile})", R.drawable.msg_edit, false)
            setOnClickListener { presentFragment(BotCodeEditorActivity(botId, project.entryFile)) }
        })
        contentContainer.addView(toolsCard)
        contentContainer.addView(ShadowSectionCell(context, resourceProvider))

        // Live logs card
        val logsCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite))
            setPadding(0, 0, 0, dp(12))
        }
        val logsHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(16), dp(6))
        }
        logsHeaderRow.addView(TextView(context).apply {
            text = "Логи в реальном времени"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueHeader))
        }, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f))
        logsHeaderRow.addView(TextView(context).apply {
            text = "Очистить"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueText4))
            setPadding(dp(8), dp(4), dp(8), dp(4))
            setOnClickListener {
                BotForegroundService.clearBotLogs(botId)
                logsContainer.removeAllViews()
            }
        })
        logsCard.addView(logsHeaderRow)

        logsScroll = ScrollView(context).apply {
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = Theme.createRoundRectDrawable(
                dp(12),
                if (Theme.isCurrentThemeDark()) 0xFF0E1319.toInt() else 0xFFF3F6FA.toInt()
            )
            setOnTouchListener { v, _ ->
                v.parent?.requestDisallowInterceptTouchEvent(true)
                false
            }
        }
        logsContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        logsScroll.addView(logsContainer)
        logsCard.addView(logsScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 240, 16f, 4f, 16f, 0f))
        contentContainer.addView(logsCard)
        contentContainer.addView(ShadowSectionCell(context, resourceProvider))

        // Danger delete
        val deleteCell = TextCell(context, resourceProvider).apply {
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite))
            setColors(Theme.key_text_RedRegular, Theme.key_text_RedRegular)
            setTextAndIcon("Удалить бота", R.drawable.msg_delete, false)
            setOnClickListener { confirmDeleteBot(project) }
        }
        contentContainer.addView(deleteCell)

        refreshStateUi(currentSnapshot)
        populateInitialLogs()
    }

    private fun createPillButton(context: Context, label: String, primary: Boolean, onClick: () -> Unit): TextView {
        val accent = getThemedColor(Theme.key_featuredStickers_addButton)
        val pressed = getThemedColor(Theme.key_featuredStickers_addButtonPressed)
        val neutral = ColorUtils.setAlphaComponent(getThemedColor(Theme.key_windowBackgroundWhiteBlackText), 14)
        return TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            typeface = AndroidUtilities.bold()
            gravity = Gravity.CENTER
            setTextColor(
                if (primary) getThemedColor(Theme.key_featuredStickers_buttonText)
                else getThemedColor(Theme.key_windowBackgroundWhiteBlackText)
            )
            background = Theme.createSimpleSelectorRoundRectDrawable(
                dp(10),
                if (primary) accent else neutral,
                if (primary) pressed else ColorUtils.setAlphaComponent(accent, 35)
            )
            setOnClickListener { onClick() }
        }
    }

    private fun refreshTokenRow() {
        val tok = BotSecretVault.getBotToken(botId)
        val shown = if (tokenRevealed) tok else BotSecretVault.maskToken(tok)
        tokenCell?.setTextAndValueAndIcon("Токен бота", shown, R.drawable.msg_secret, true)
    }

    private fun refreshPipRow(project: BotProject) {
        val count = project.pipPackages.size
        val valStr = if (count > 0) "Установлено: $count" else "Установить пакет"
        pipInfoCell?.setTextAndValueAndIcon("Библиотеки Python (pip)", valStr, R.drawable.msg_download, true)
    }

    private fun refreshFilesList() {
        val ctx = context ?: return
        val box = filesListBox ?: return
        box.removeAllViews()
        val files = BotStorageManager.listSourceFiles(botId)
        val srcRoot = BotStorageManager.getSrcDir(botId)
        val project = BotStorageManager.getBot(botId)
        for ((idx, f) in files.withIndex()) {
            val rel = f.relativeTo(srcRoot).path.replace("\\", "/")
            val isEntry = project?.entryFile == rel
            val cell = TextCell(ctx, resourceProvider).apply {
                setTextAndValueAndIcon(
                    rel,
                    if (isEntry) "Точка входа" else "${f.length()} Б",
                    R.drawable.msg_edit,
                    true
                )
                setOnClickListener { presentFragment(BotCodeEditorActivity(botId, rel)) }
                setOnLongClickListener {
                    showFileOptionsDialog(rel, isEntry)
                    true
                }
            }
            box.addView(cell)
        }
    }

    private fun refreshStateUi(snap: BotRuntimeSnapshot) {
        currentSnapshot = snap
        val badge = statusBadgeView ?: return
        val rBtn = runBtn ?: return
        val pBtn = pauseBtn ?: return
        val dark = Theme.isCurrentThemeDark()

        val (text, color) = when (snap.state) {
            BotRunState.RUNNING -> "● Запущен" to 0xFF28A745.toInt()
            BotRunState.PAUSED -> "⏸ На паузе" to 0xFFE69500.toInt()
            BotRunState.STARTING -> "… Запуск" to 0xFF2196F3.toInt()
            BotRunState.INSTALLING_DEPS -> "↓ Установка pip…" to 0xFF2196F3.toInt()
            BotRunState.ERROR -> "⚠ Ошибка" to 0xFFE53935.toInt()
            BotRunState.STOPPED -> "○ Остановлен" to (if (dark) 0xFF8E99A4.toInt() else 0xFF6B7785.toInt())
        }
        badge.text = text
        badge.setTextColor(color)
        badge.background = Theme.createRoundRectDrawable(dp(8), ColorUtils.setAlphaComponent(color, 26))

        val isRunningOrPaused = snap.state == BotRunState.RUNNING || snap.state == BotRunState.PAUSED || snap.state == BotRunState.STARTING
        rBtn.text = if (isRunningOrPaused) "Стоп" else "Запустить"
        pBtn.text = if (snap.state == BotRunState.PAUSED) "Продолжить" else "Пауза"
        pBtn.isEnabled = snap.state == BotRunState.RUNNING || snap.state == BotRunState.PAUSED
        pBtn.alpha = if (pBtn.isEnabled) 1f else 0.45f

        refreshDiagnosticCard(snap)
    }

    private fun refreshDiagnosticCard(snap: BotRuntimeSnapshot) {
        val card = diagnosticCard ?: return
        val ctx = context ?: return
        card.removeAllViews()
        val missing = snap.missingPackage
        val fix = snap.autoFix
        if (missing.isNullOrEmpty() && fix == null) {
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        if (!missing.isNullOrEmpty()) {
            card.addView(TextView(ctx).apply {
                text = "Отсутствует библиотека: $missing"
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                typeface = AndroidUtilities.bold()
                setTextColor(getThemedColor(Theme.key_text_RedRegular))
            })
            card.addView(createPillButton(ctx, "Установить «$missing» и перезапустить", true) {
                BotForegroundService.installPackagesAndOptionallyRestart(ctx, botId, listOf(missing), true) { ok, msg ->
                    if (!ok) BulletinFactory.of(this).createErrorBulletin(msg).show()
                }
            }, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 40, 0f, 8f, 0f, 6f))
        }
        if (fix != null) {
            card.addView(TextView(ctx).apply {
                text = "${fix.title}\n${fix.description}"
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
                setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText))
            })
            card.addView(createPillButton(ctx, "Автоисправление и перезапуск", false) {
                val fn = fix.fileName ?: BotStorageManager.getBot(botId)?.entryFile ?: return@createPillButton
                if (BotStorageManager.applyLineFix(botId, fn, fix.lineNumber, fix.fixedLineContent)) {
                    BotForegroundService.restartBot(ctx, botId)
                    BulletinFactory.of(this).createSuccessBulletin("Исправлено (${fn}:${fix.lineNumber})").show()
                }
            }, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 38, 0f, 6f, 0f, 0f))
        }
    }

    private fun populateInitialLogs() {
        logsContainer.removeAllViews()
        for (entry in BotForegroundService.getLogs(botId)) {
            appendLogRow(entry)
        }
        logsScroll.post { logsScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun appendLogRow(entry: BotLogEntry) {
        val ctx = context ?: return
        if (logsContainer.childCount > 250) {
            logsContainer.removeViewAt(0)
        }
        val tv = TextView(ctx).apply {
            text = entry.text
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f)
            setTextColor(
                if (entry.isError) getThemedColor(Theme.key_text_RedRegular)
                else getThemedColor(Theme.key_windowBackgroundWhiteBlackText)
            )
            setPadding(0, dp(1), 0, dp(1))
        }
        logsContainer.addView(tv)
        logsScroll.post { logsScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun toggleRunStop(project: BotProject) {
        val ctx = context ?: return
        val active = currentSnapshot.state == BotRunState.RUNNING || currentSnapshot.state == BotRunState.PAUSED || currentSnapshot.state == BotRunState.STARTING
        if (active) {
            BotForegroundService.stopBot(ctx, botId)
        } else if (ensureRuntimeReadyOrPrompt(project)) {
            BotForegroundService.startBot(ctx, botId)
        }
    }

    private fun togglePauseResume() {
        val ctx = context ?: return
        if (currentSnapshot.state == BotRunState.PAUSED) {
            BotForegroundService.resumeBot(ctx, botId)
        } else if (currentSnapshot.state == BotRunState.RUNNING) {
            BotForegroundService.pauseBot(ctx, botId)
        }
    }

    private fun ensureRuntimeReadyOrPrompt(project: BotProject): Boolean {
        val ctx = context ?: return false
        if (project.language == BotLanguage.PYTHON && !BotModuleManager.isReady(ctx)) {
            val b = AlertDialog.Builder(ctx, resourceProvider)
            b.setTitle("Нужен Python 3.11 Runtime")
            b.setMessage("Чтобы запускать Python-ботов, скачайте on-demand модуль Python 3.11 (~18 МБ). Скачать сейчас?")
            b.setPositiveButton("Скачать") { _, _ ->
                BotModuleManager.startDownload(ctx)
                BulletinFactory.of(this).createSimpleBulletin(R.raw.info, "Загрузка Python Runtime запущена…").show()
            }
            b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
            showDialog(b.create())
            return false
        }
        return true
    }

    private fun showPipInstallDialog() {
        val ctx = context ?: return
        if (!BotModuleManager.isReady(ctx)) {
            BulletinFactory.of(this).createErrorBulletin("Сначала установите Python 3.11 Runtime").show()
            return
        }
        val input = EditTextBoldCursor(ctx).apply {
            hint = "Имя пакета на PyPI (например: beautifulsoup4, pyyaml)"
            isSingleLine = true
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
        }
        val wrap = FrameLayout(ctx).apply {
            addView(input, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.FILL_HORIZONTAL, 20f, 8f, 20f, 8f))
        }
        val b = AlertDialog.Builder(ctx, resourceProvider)
        b.setTitle("Установить пакет (pip)")
        b.setView(wrap)
        b.setPositiveButton("Установить") { _, _ ->
            val raw = input.text?.toString()?.trim().orEmpty()
            val pkgs = raw.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
            if (pkgs.isNotEmpty()) {
                BulletinFactory.of(this).createSimpleBulletin(R.raw.info, "Установка через PyPI…").show()
                BotForegroundService.installPackagesAndOptionallyRestart(ctx, botId, pkgs, false) { ok, msg ->
                    val proj = BotStorageManager.getBot(botId)
                    if (proj != null) refreshPipRow(proj)
                    if (ok) BulletinFactory.of(this).createSuccessBulletin(msg).show()
                    else BulletinFactory.of(this).createErrorBulletin(msg).show()
                }
            }
        }
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(b.create())
    }

    private fun showFileOptionsDialog(rel: String, isEntry: Boolean) {
        val ctx = context ?: return
        val items = arrayOf("Редактировать", "Переименовать", "Сделать точкой входа", "Удалить")
        val b = AlertDialog.Builder(ctx, resourceProvider)
        b.setTitle(rel)
        b.setItems(items) { _, which ->
            when (which) {
                0 -> presentFragment(BotCodeEditorActivity(botId, rel))
                1 -> promptRenameFile(rel)
                2 -> {
                    val proj = BotStorageManager.getBot(botId) ?: return@setItems
                    BotStorageManager.saveBotMeta(proj.copy(entryFile = rel))
                    refreshFilesList()
                }
                3 -> {
                    if (isEntry) {
                        BulletinFactory.of(this).createErrorBulletin("Нельзя удалить главный файл входа").show()
                    } else {
                        BotStorageManager.deleteSourceFile(botId, rel)
                        refreshFilesList()
                    }
                }
            }
        }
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
                refreshFilesList()
            }
        }
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(b.create())
    }

    private fun showNewFileDialog() {
        val ctx = context ?: return
        val proj = BotStorageManager.getBot(botId) ?: return
        val input = EditTextBoldCursor(ctx).apply {
            hint = "Имя файла (например: helpers${proj.language.fileExtension})"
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
                refreshFilesList()
                presentFragment(BotCodeEditorActivity(botId, name))
            }
        }
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(b.create())
    }

    private fun showAiGenerateDialog(project: BotProject) {
        val ctx = context ?: return
        if (BotSecretVault.getAiApiKey().isBlank()) {
            BulletinFactory.of(this).createErrorBulletin("Укажите API-ключ ИИ в настройках Bot Studio").show()
            return
        }
        val input = EditTextBoldCursor(ctx).apply {
            hint = "Что должен делать бот?"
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
                    refreshFilesList()
                    BulletinFactory.of(this).createSuccessBulletin(msg).show()
                }
            }
        }
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(b.create())
    }

    private fun confirmDeleteBot(project: BotProject) {
        val ctx = context ?: return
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

    override fun onResume() {
        super.onResume()
        refreshFilesList()
        refreshStateUi(BotForegroundService.getSnapshot(botId))
    }

    override fun onFragmentDestroy() {
        BotForegroundService.removeListener(this)
        super.onFragmentDestroy()
    }

    override fun onBotStateChanged(botId: String, snapshot: BotRuntimeSnapshot) {
        if (botId == this.botId && parentActivity != null) {
            refreshStateUi(snapshot)
        }
    }

    override fun onBotLogAppended(botId: String, entry: BotLogEntry) {
        if (botId == this.botId && parentActivity != null) {
            appendLogRow(entry)
        }
    }
}
