package me.s0nd3r.rustgram.botstudio.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import me.s0nd3r.rustgram.botstudio.AiProviderKind
import me.s0nd3r.rustgram.botstudio.BotFatherClient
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
import org.telegram.ui.Cells.TextInfoPrivacyCell
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper

/**
 * Main hub of RustGram Bot Studio: runtime engines (Python 3.11 on-demand & JS built-in),
 * Doze battery helper, @BotFather silent creation, token import, AI settings, and My Bots list.
 */
class BotStudioListActivity : BaseFragment(), BotModuleManager.DownloadListener, BotForegroundService.StatusListener {

    private fun dp(v: Int): Int = AndroidUtilities.dp(v.toFloat())

    private lateinit var rootList: LinearLayout
    private lateinit var pythonRow: TextCell
    private lateinit var batteryRow: TextCell
    private lateinit var aiRow: TextCell
    private lateinit var botsContainer: LinearLayout

    override fun createView(context: Context): View {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back)
        actionBar.setAllowOverlayTitle(true)
        actionBar.setTitle("Bot Studio")
        actionBar.setSubtitle("Среда разработки Telegram-ботов")
        actionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                if (id == -1) finishFragment()
            }
        })

        val scroll = ScrollView(context).apply {
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundGray))
        }
        rootList = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(rootList, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat()))

        // Section 1: Quick Create / Import / AI
        val actionsCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite))
        }
        actionsCard.addView(HeaderCell(context, resourceProvider).apply { setText("Новый бот") })
        actionsCard.addView(TextCell(context, resourceProvider).apply {
            setColors(Theme.key_windowBackgroundWhiteBlueText4, Theme.key_windowBackgroundWhiteBlueText4)
            setTextAndIcon("Создать бота через @BotFather", R.drawable.msg_add, true)
            setOnClickListener { openCreatorSheet() }
        })
        actionsCard.addView(TextCell(context, resourceProvider).apply {
            setTextAndIcon("Добавить по готовому токену", R.drawable.msg_secret, true)
            setOnClickListener { openImportTokenDialog() }
        })
        aiRow = TextCell(context, resourceProvider).apply {
            setOnClickListener { openAiSettingsDialog() }
        }
        refreshAiRow()
        actionsCard.addView(aiRow)
        rootList.addView(actionsCard)
        rootList.addView(ShadowSectionCell(context, resourceProvider))

        // Section 2: My Bots
        val botsCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite))
        }
        botsCard.addView(HeaderCell(context, resourceProvider).apply { setText("Мои боты") })
        botsContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        botsCard.addView(botsContainer)
        rootList.addView(botsCard)
        rootList.addView(ShadowSectionCell(context, resourceProvider))

        // Section 3: Runtimes & Doze Background
        val runtimeCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite))
        }
        runtimeCard.addView(HeaderCell(context, resourceProvider).apply { setText("Ядро и фоновая работа") })
        pythonRow = TextCell(context, resourceProvider).apply {
            setOnClickListener { handlePythonRuntimeClick() }
        }
        runtimeCard.addView(pythonRow)
        runtimeCard.addView(TextCell(context, resourceProvider).apply {
            setTextAndValueAndIcon("JavaScript (ES6+)", "Встроен", R.drawable.msg_settings, true)
        })
        runtimeCard.addView(TextCell(context, resourceProvider).apply {
            setTextAndValueAndIcon("Rust / Go / C++", "Шаблоны", R.drawable.msg_folders, true)
            setOnClickListener {
                BulletinFactory.of(this@BotStudioListActivity)
                    .createSimpleBulletin(R.raw.info, "Выберите язык при создании или подгружайте бинарник ABI в будущих модулях")
                    .show()
            }
        })
        batteryRow = TextCell(context, resourceProvider).apply {
            setOnClickListener { requestIgnoreBatteryOptimizations() }
        }
        runtimeCard.addView(batteryRow)
        rootList.addView(runtimeCard)

        rootList.addView(TextInfoPrivacyCell(context, resourceProvider).apply {
            setText(
                "Каждый бот запускается в изолированном каталоге через Foreground Service с защищённым хранением токена в Android KeyStore. " +
                    "Чтобы система Android (Doze) и оболочки MIUI/HyperOS не усыпляли поллинг при выключенном экране, снимите ограничения батареи выше."
            )
        })

        BotModuleManager.addListener(this)
        BotForegroundService.addListener(this)
        refreshBotsList()
        refreshRuntimeStatus()
        fragmentView = scroll
        return scroll
    }

    private fun refreshAiRow() {
        val aiKeySet = BotSecretVault.getAiApiKey().isNotEmpty()
        aiRow.setTextAndValueAndIcon(
            "ИИ-генератор",
            if (aiKeySet) BotSecretVault.getAiProvider().displayName else "Настроить",
            R.drawable.msg_bot,
            false
        )
    }

    private fun refreshBotsList() {
        val ctx = context ?: return
        botsContainer.removeAllViews()
        val bots: List<BotProject> = BotStorageManager.listBots()
        if (bots.isEmpty()) {
            botsContainer.addView(TextView(ctx).apply {
                text = "Пока нет созданных ботов. Нажмите «Создать бота через @BotFather» или добавьте токен выше."
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText3))
                setPadding(dp(20), dp(10), dp(20), dp(14))
            })
            return
        }
        for ((idx, bot) in bots.withIndex()) {
            val snap = BotForegroundService.getSnapshot(bot.id)
            val statusLabel = when (snap.state) {
                BotRunState.RUNNING -> "● Запущен"
                BotRunState.PAUSED -> "⏸ Пауза"
                BotRunState.STARTING -> "… Запуск"
                BotRunState.INSTALLING_DEPS -> "↓ pip…"
                BotRunState.ERROR -> "⚠ Ошибка"
                BotRunState.STOPPED -> bot.language.displayName
            }
            val divider = idx < bots.size - 1
            val cell = TextCell(ctx, resourceProvider).apply {
                setTextAndValueAndIcon("${bot.name} (@${bot.username})", statusLabel, R.drawable.msg_bot, divider)
                setOnClickListener {
                    presentFragment(BotDetailActivity(bot.id))
                }
            }
            botsContainer.addView(cell)
        }
    }

    private fun refreshRuntimeStatus() {
        val ctx = context ?: return
        val state = BotModuleManager.getState(ctx)
        val valText = when (state) {
            BotModuleManager.STATE_READY -> "Установлен"
            BotModuleManager.STATE_DOWNLOADING -> "Загрузка ${BotModuleManager.getDownloadProgress()}%"
            BotModuleManager.STATE_EXTRACTING -> "Распаковка…"
            BotModuleManager.STATE_UNSUPPORTED -> "Недоступно"
            else -> "Скачать (~16 МБ)"
        }
        pythonRow.setTextAndValueAndIcon("Python 3.11 + pip", valText, R.drawable.msg_download, true)

        val noDoze = BotForegroundService.isIgnoringBatteryOptimizations(ctx)
        batteryRow.setTextAndValueAndIcon(
            "Фон (Doze / Батарея)",
            if (noDoze) "Без лимитов" else "Разрешить",
            R.drawable.msg_speed,
            false
        )
    }

    private fun handlePythonRuntimeClick() {
        val ctx = context ?: return
        when (BotModuleManager.getState(ctx)) {
            BotModuleManager.STATE_READY -> {
                BulletinFactory.of(this).createSuccessBulletin("Python 3.11 + pip готов к работе").show()
            }
            BotModuleManager.STATE_DOWNLOADING -> {
                BotModuleManager.cancelDownload()
                BulletinFactory.of(this).createSimpleBulletin(R.raw.info, "Загрузка отменена").show()
            }
            BotModuleManager.STATE_UNSUPPORTED -> {
                BulletinFactory.of(this).createErrorBulletin("Требуется Android 8.0+ (ARM/ARM64)").show()
            }
            else -> {
                BotModuleManager.startDownload(ctx)
                refreshRuntimeStatus()
            }
        }
    }

    private fun requestIgnoreBatteryOptimizations() {
        val act = parentActivity ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !BotForegroundService.isIgnoringBatteryOptimizations(act)) {
            try {
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${act.packageName}")
                }
                act.startActivity(i)
                return
            } catch (_: Throwable) {
            }
        }
        try {
            val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${act.packageName}")
            }
            act.startActivity(i)
        } catch (_: Throwable) {
        }
    }

    private fun openCreatorSheet() {
        val act = parentActivity ?: return
        val sheet = BotCreatorSheet(act, resourceProvider) { project ->
            refreshBotsList()
            BulletinFactory.of(this).createSuccessBulletin("Бот @${project.username} создан!").show()
            presentFragment(BotDetailActivity(project.id))
        }
        showDialog(sheet)
    }

    private fun openImportTokenDialog() {
        val ctx = context ?: return
        val tokenEdit = EditTextBoldCursor(ctx).apply {
            hint = "Вставьте токен (123456789:AA...)"
            isSingleLine = true
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
        }
        val wrap = FrameLayout(ctx).apply {
            addView(tokenEdit, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.FILL_HORIZONTAL, 20f, 8f, 20f, 8f))
        }
        val b = AlertDialog.Builder(ctx, resourceProvider)
        b.setTitle("Добавить бота по токену")
        b.setView(wrap)
        b.setPositiveButton("Добавить") { _, _ ->
            val rawToken = tokenEdit.text?.toString()?.trim().orEmpty()
            val spinner = AlertDialog(ctx, AlertDialog.ALERT_TYPE_SPINNER).apply {
                setMessage("Проверка токена…")
                show()
            }
            BotFatherClient.verifyBotTokenAsync(rawToken) { ok, uid, fname, uname, err ->
                try {
                    spinner.dismiss()
                } catch (_: Throwable) {
                }
                if (parentActivity == null) return@verifyBotTokenAsync
                if (!ok) {
                    BulletinFactory.of(this).createErrorBulletin(err ?: "Неверный токен").show()
                } else {
                    val proj = BotStorageManager.createBot(
                        name = fname ?: "Imported Bot",
                        username = uname ?: "bot_$uid",
                        token = rawToken,
                        language = BotLanguage.PYTHON,
                        botUserId = uid
                    )
                    refreshBotsList()
                    BulletinFactory.of(this).createSuccessBulletin("Добавлен @${proj.username}").show()
                    presentFragment(BotDetailActivity(proj.id))
                }
            }
        }
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(b.create())
    }

    private fun openAiSettingsDialog() {
        val ctx = context ?: return
        val providers = AiProviderKind.entries
        var selectedIdx = providers.indexOf(BotSecretVault.getAiProvider()).coerceAtLeast(0)

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val providerBtn = TextCell(ctx, resourceProvider)
        fun updateProviderLabel() {
            providerBtn.setTextAndValue("Провайдер", providers[selectedIdx].displayName, true)
        }
        updateProviderLabel()
        root.addView(providerBtn)

        fun fieldCaption(label: String): TextView = TextView(ctx).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueHeader))
        }

        root.addView(fieldCaption("API-ключ (Android KeyStore)"), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 10f, 0f, 2f))
        val keyEdit = EditTextBoldCursor(ctx).apply {
            hint = "Вставьте API-ключ…"
            setText(BotSecretVault.getAiApiKey())
            isSingleLine = true
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
        }
        root.addView(keyEdit, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 42, 0f, 0f, 0f, 8f))

        root.addView(fieldCaption("Модель"), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 2f, 0f, 2f))
        val modelEdit = EditTextBoldCursor(ctx).apply {
            hint = providers[selectedIdx].defaultModel
            setText(BotSecretVault.getAiModel())
            isSingleLine = true
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
        }
        root.addView(modelEdit, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 42, 0f, 0f, 0f, 8f))

        root.addView(fieldCaption("Endpoint (для Custom OpenAI)"), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 2f, 0f, 2f))
        val endpointEdit = EditTextBoldCursor(ctx).apply {
            hint = "https://..."
            setText(BotSecretVault.getAiEndpoint())
            isSingleLine = true
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
        }
        root.addView(endpointEdit, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 42))

        providerBtn.setOnClickListener {
            selectedIdx = (selectedIdx + 1) % providers.size
            val next = providers[selectedIdx]
            updateProviderLabel()
            modelEdit.setText(next.defaultModel)
            endpointEdit.setText(next.defaultEndpoint)
        }

        val b = AlertDialog.Builder(ctx, resourceProvider)
        b.setTitle("Настройки ИИ-генератора")
        b.setView(root)
        b.setPositiveButton(LocaleController.getString(R.string.Save)) { _, _ ->
            BotSecretVault.saveAiConfig(
                providers[selectedIdx],
                keyEdit.text?.toString().orEmpty(),
                modelEdit.text?.toString().orEmpty(),
                endpointEdit.text?.toString().orEmpty()
            )
            refreshAiRow()
            BulletinFactory.of(this).createSuccessBulletin("Настройки ИИ сохранены").show()
        }
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(b.create())
    }

    override fun onResume() {
        super.onResume()
        refreshBotsList()
        refreshRuntimeStatus()
    }

    override fun onFragmentDestroy() {
        BotModuleManager.removeListener(this)
        BotForegroundService.removeListener(this)
        super.onFragmentDestroy()
    }

    override fun onStateChanged(state: Int, progressPercent: Int, downloadedBytes: Long, totalBytes: Long, errorMessage: String?) {
        if (parentActivity == null) return
        refreshRuntimeStatus()
        if (!errorMessage.isNullOrEmpty()) {
            BulletinFactory.of(this).createErrorBulletin(errorMessage).show()
        }
    }

    override fun onBotStateChanged(botId: String, snapshot: BotRuntimeSnapshot) {
        if (parentActivity != null) refreshBotsList()
    }

    override fun onBotLogAppended(botId: String, entry: BotLogEntry) = Unit
}
