package me.s0nd3r.rustgram.botstudio.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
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
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.RadioColorCell
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import uz.unnarsx.cherrygram.preferences.BaseCGPreferencesEntry
import java.util.Locale

/**
 * Native CherryGram/Telegram Settings hub for RustGram Bot Studio.
 */
class BotStudioListActivity : BaseCGPreferencesEntry(), BotModuleManager.DownloadListener, BotForegroundService.StatusListener {

    companion object {
        private const val ROW_CREATE_BOT = 1
        private const val ROW_IMPORT_TOKEN = 2
        private const val ROW_AI_SETTINGS = 3
        private const val ROW_PYTHON_RUNTIME = 10
        private const val ROW_JS_ENGINE = 11
        private const val ROW_NATIVE_TEMPLATES = 12
        private const val ROW_BATTERY_DOZE = 13
        private const val ROW_BOT_BASE = 100
    }

    private fun dp(v: Int): Int = AndroidUtilities.dp(v.toFloat())
    private var currentBots: List<BotProject> = emptyList()
    private var lastListProgressStep = -1

    override fun getTitle(): CharSequence = "Bot Studio"

    override fun getKey(): String = "rg_bot_studio"

    override fun onFragmentCreate(): Boolean {
        BotModuleManager.addListener(this)
        BotForegroundService.addListener(this)
        currentBots = BotStorageManager.listBots()
        return super.onFragmentCreate()
    }

    override fun onFragmentDestroy() {
        BotModuleManager.removeListener(this)
        BotForegroundService.removeListener(this)
        super.onFragmentDestroy()
    }

    override fun onResume() {
        super.onResume()
        currentBots = BotStorageManager.listBots()
        updateRows(true)
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        currentBots = BotStorageManager.listBots()
        val ctx = context ?: parentActivity
        val pyState = BotModuleManager.getState(ctx)
        val pyReady = pyState == BotModuleManager.STATE_READY
        val pyVal = formatPythonStatus(ctx, pyState)

        // Promote Python 3.11 install CTA at the very top while it is not installed so setup is obvious.
        if (!pyReady && pyState != BotModuleManager.STATE_UNSUPPORTED) {
            items.add(UItem.asHeader("Быстрая настройка"))
            val pyLabel = if (pyState == BotModuleManager.STATE_NOT_INSTALLED) {
                "Установить Python 3.11 + pip"
            } else {
                "Python 3.11 + pip"
            }
            items.add(UItem.asButton(ROW_PYTHON_RUNTIME, R.drawable.msg_download, pyLabel, pyVal).accent())
            items.add(UItem.asShadow("Нажмите выше, чтобы скачать изолированный модуль Python 3.11 (~16 МБ) с прогрессом загрузки и поддержкой pip."))
        }

        items.add(UItem.asHeader("Новый бот"))
        items.add(
            UItem.asButton(ROW_CREATE_BOT, R.drawable.msg_add, "Создать бота через @BotFather")
                .accent()
                .slug("createBot")
        )
        items.add(
            UItem.asButton(ROW_IMPORT_TOKEN, R.drawable.msg_secret, "Добавить по токену")
                .slug("importToken")
        )
        val aiKeySet = BotSecretVault.getAiApiKey().isNotEmpty()
        items.add(
            UItem.asButton(
                ROW_AI_SETTINGS,
                R.drawable.msg_bot,
                "ИИ-генератор",
                if (aiKeySet) BotSecretVault.getAiProvider().displayName else "Настроить"
            ).slug("aiConfig")
        )
        items.add(UItem.asShadow(null))

        items.add(UItem.asHeader("Мои боты"))
        if (currentBots.isEmpty()) {
            items.add(UItem.asShadow("Пока нет созданных ботов. Создайте бота через @BotFather или добавьте токен."))
        } else {
            for ((idx, bot) in currentBots.withIndex()) {
                val snap = BotForegroundService.getSnapshot(bot.id)
                val statusLabel = when (snap.state) {
                    BotRunState.RUNNING -> "Работает"
                    BotRunState.PAUSED -> "Пауза"
                    BotRunState.STARTING -> "Запуск"
                    BotRunState.INSTALLING_DEPS -> "pip"
                    BotRunState.ERROR -> "Ошибка"
                    BotRunState.STOPPED -> bot.language.displayName
                }
                items.add(
                    UItem.asButton(
                        ROW_BOT_BASE + idx,
                        R.drawable.msg_bot,
                        "${bot.name} (@${bot.username})",
                        statusLabel
                    )
                )
            }
            items.add(UItem.asShadow(null))
        }

        val noDoze = ctx != null && BotForegroundService.isIgnoringBatteryOptimizations(ctx)

        items.add(UItem.asHeader("Ядро и фоновая работа"))
        if (pyReady || pyState == BotModuleManager.STATE_UNSUPPORTED) {
            items.add(UItem.asButton(ROW_PYTHON_RUNTIME, R.drawable.msg_download, "Python 3.11 + pip", pyVal))
        }
        items.add(UItem.asButton(ROW_JS_ENGINE, R.drawable.msg_settings, "JavaScript (ES6+)", "Встроен"))
        items.add(UItem.asButton(ROW_NATIVE_TEMPLATES, R.drawable.msg_folders, "Rust / Go / C++", "Шаблоны"))
        items.add(
            UItem.asButton(
                ROW_BATTERY_DOZE,
                R.drawable.msg_speed,
                "Фон (Doze / Батарея)",
                if (noDoze) "Без лимитов" else "Разрешить"
            )
        )
        items.add(
            UItem.asShadow(
                "Каждый бот запускается в изолированном каталоге через Foreground Service с хранением токена в Android KeyStore. " +
                    "Чтобы система Android (Doze) и MIUI/HyperOS не останавливали поллинг в фоне, разрешите работу без ограничений батареи."
            )
        )
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when (item.id) {
            ROW_CREATE_BOT -> openCreatorSheet()
            ROW_IMPORT_TOKEN -> openImportTokenDialog()
            ROW_AI_SETTINGS -> openAiSettingsDialog()
            ROW_PYTHON_RUNTIME -> handlePythonRuntimeClick()
            ROW_NATIVE_TEMPLATES -> {
                BulletinFactory.of(this)
                    .createSimpleBulletin(R.raw.info, "Выберите язык при создании бота")
                    .show()
            }
            ROW_BATTERY_DOZE -> requestIgnoreBatteryOptimizations()
            else -> {
                val idx = item.id - ROW_BOT_BASE
                if (idx in currentBots.indices) {
                    presentFragment(BotDetailActivity(currentBots[idx].id))
                }
            }
        }
    }

    private fun formatPythonStatus(ctx: android.content.Context?, pyState: Int): String {
        return when (pyState) {
            BotModuleManager.STATE_READY -> "Установлен · ${BotModuleManager.getInstalledSizeMb(ctx)} МБ"
            BotModuleManager.STATE_DOWNLOADING -> {
                val total = BotModuleManager.getTotalBytes()
                val done = BotModuleManager.getDownloadedBytes()
                if (total > 0L) {
                    val pct = BotModuleManager.getDownloadProgress()
                    String.format(Locale.US, "%d%% · %.1f/%.1f МБ", pct, done / (1024.0 * 1024.0), total / (1024.0 * 1024.0))
                } else {
                    "Подключение…"
                }
            }
            BotModuleManager.STATE_EXTRACTING -> "Распаковка…"
            BotModuleManager.STATE_UNSUPPORTED -> "Недоступно"
            else -> "Скачать (~16 МБ)"
        }
    }

    private fun handlePythonRuntimeClick() {
        val act = parentActivity ?: return
        val state = BotModuleManager.getState(act)
        if (state == BotModuleManager.STATE_UNSUPPORTED) {
            BulletinFactory.of(this).createErrorBulletin("Требуется Android 8.0+ (ARM/ARM64)").show()
            return
        }
        val autoStart = (state == BotModuleManager.STATE_NOT_INSTALLED)
        showDialog(
            ModuleDownloadSheet(
                act,
                resourceProvider,
                ModuleDownloadSheet.ModuleKind.PYTHON_RUNTIME,
                autoStartDownload = autoStart
            )
        )
    }

    private fun requestIgnoreBatteryOptimizations() {
        val act = parentActivity ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !BotForegroundService.isIgnoringBatteryOptimizations(act)) {
            try {
                act.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${act.packageName}")
                })
                return
            } catch (_: Throwable) {
            }
        }
        try {
            act.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${act.packageName}")
            })
        } catch (_: Throwable) {
        }
    }

    private fun openCreatorSheet() {
        val act = parentActivity ?: return
        val sheet = BotCreatorSheet(act, resourceProvider) { project ->
            currentBots = BotStorageManager.listBots()
            updateRows(true)
            BulletinFactory.of(this).createSuccessBulletin("Бот @${project.username} создан").show()
            presentFragment(BotDetailActivity(project.id))
        }
        showDialog(sheet)
    }

    private fun openImportTokenDialog() {
        val ctx = context ?: return
        val tokenEdit = EditTextBoldCursor(ctx).apply {
            hint = "123456789:AA..."
            isSingleLine = true
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
        }
        val wrap = FrameLayout(ctx).apply {
            addView(tokenEdit, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.FILL_HORIZONTAL, 20f, 8f, 20f, 8f))
        }
        val b = AlertDialog.Builder(ctx, resourceProvider)
        b.setTitle("Добавить по токену")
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
                    currentBots = BotStorageManager.listBots()
                    updateRows(true)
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
            setPadding(dp(20), dp(4), dp(20), dp(4))
        }

        fun caption(textStr: String) = TextView(ctx).apply {
            text = textStr
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueHeader))
        }

        root.addView(caption("Провайдер"), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 6f, 0f, 2f))
        val providerRow = RadioColorCell(ctx, resourceProvider).apply {
            setCheckColor(
                getThemedColor(Theme.key_dialogRadioBackground),
                getThemedColor(Theme.key_dialogRadioBackgroundChecked)
            )
            setTextAndValue(providers[selectedIdx].displayName, true)
        }
        root.addView(providerRow)

        root.addView(caption("API-ключ (Android KeyStore)"), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 8f, 0f, 2f))
        val keyEdit = EditTextBoldCursor(ctx).apply {
            hint = "Вставьте ключ…"
            setText(BotSecretVault.getAiApiKey())
            isSingleLine = true
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
        }
        root.addView(keyEdit, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 42, 0f, 0f, 0f, 8f))

        root.addView(caption("Модель"), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 2f, 0f, 2f))
        val modelEdit = EditTextBoldCursor(ctx).apply {
            hint = providers[selectedIdx].defaultModel
            setText(BotSecretVault.getAiModel())
            isSingleLine = true
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
        }
        root.addView(modelEdit, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 42, 0f, 0f, 0f, 8f))

        root.addView(caption("Endpoint (Custom OpenAI)"), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 2f, 0f, 2f))
        val endpointEdit = EditTextBoldCursor(ctx).apply {
            hint = "https://..."
            setText(BotSecretVault.getAiEndpoint())
            isSingleLine = true
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
        }
        root.addView(endpointEdit, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 42))

        providerRow.setOnClickListener {
            selectedIdx = (selectedIdx + 1) % providers.size
            val next = providers[selectedIdx]
            providerRow.setTextAndValue(next.displayName, true)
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
            updateRows(true)
            BulletinFactory.of(this).createSuccessBulletin("Настройки ИИ сохранены").show()
        }
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(b.create())
    }

    override fun onStateChanged(state: Int, progressPercent: Int, downloadedBytes: Long, totalBytes: Long, errorMessage: String?) {
        if (parentActivity == null) return
        if (state == BotModuleManager.STATE_DOWNLOADING && totalBytes > 0L) {
            val step = progressPercent / 5
            if (step == lastListProgressStep && progressPercent in 1..99) return
            lastListProgressStep = step
        } else {
            lastListProgressStep = -1
        }
        updateRows(true)
        if (!errorMessage.isNullOrEmpty()) {
            BulletinFactory.of(this).createErrorBulletin(errorMessage).show()
        }
    }

    override fun onBotStateChanged(botId: String, snapshot: BotRuntimeSnapshot) {
        if (parentActivity != null) {
            updateRows(true)
        }
    }

    override fun onBotLogAppended(botId: String, entry: BotLogEntry) = Unit
}
