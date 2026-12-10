package me.s0nd3r.rustgram.botstudio.ui

import android.app.Activity
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import me.s0nd3r.rustgram.botstudio.BotAiAssistant
import me.s0nd3r.rustgram.botstudio.BotFatherClient
import me.s0nd3r.rustgram.botstudio.BotLanguage
import me.s0nd3r.rustgram.botstudio.BotModuleManager
import me.s0nd3r.rustgram.botstudio.BotProject
import me.s0nd3r.rustgram.botstudio.BotSecretVault
import me.s0nd3r.rustgram.botstudio.BotStorageManager
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.UserConfig
import org.telegram.ui.ActionBar.BottomSheet
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper

/**
 * Native Telegram BottomSheet that creates a bot through @BotFather silently in background
 * (never opens chat with @BotFather) and shows validation/retry states inline.
 */
class BotCreatorSheet(
    private val activity: Activity,
    private val resourcesProvider: Theme.ResourcesProvider?,
    private val onCreated: (BotProject) -> Unit
) : BottomSheet(activity, true, resourcesProvider) {

    private var selectedLang = BotLanguage.PYTHON
    private var inRetryUsernameMode = false
    private var createdCompleted = false

    private fun dp(v: Int): Int = AndroidUtilities.dp(v.toFloat())

    private val nameEdit: EditTextBoldCursor
    private val usernameEdit: EditTextBoldCursor
    private val aiPromptEdit: EditTextBoldCursor
    private val statusBox: LinearLayout
    private val progressBar: ProgressBar
    private val statusText: TextView
    private val errorText: TextView
    private val runtimeHintText: TextView
    private val submitBtn: TextView
    private val langChips = ArrayList<TextView>()

    init {
        setApplyBottomPadding(true)
        setApplyTopPadding(false)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(18))
        }

        val titleTv = TextView(activity).apply {
            text = "Создать Telegram-бота"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
        }
        root.addView(titleTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 4f))

        val subTv = TextView(activity).apply {
            text = "Автоматическая регистрация через @BotFather в фоне без переключения экранов"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText3))
        }
        root.addView(subTv, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 14f))

        nameEdit = createField("Имя бота (например: Помощник)", false)
        root.addView(nameEdit, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 46, 0f, 0f, 0f, 10f))

        usernameEdit = createField("Юзернейм (должен оканчиваться на bot)", false).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        root.addView(usernameEdit, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 46, 0f, 0f, 0f, 12f))

        val langLabel = TextView(activity).apply {
            text = "Язык бота"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            typeface = AndroidUtilities.bold()
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueHeader))
        }
        root.addView(langLabel, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 2f, 0f, 6f))

        val chipsScroll = HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = false }
        val chipsRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val langs = BotLanguage.entries
        for ((idx, lang) in langs.withIndex()) {
            val chip = TextView(activity).apply {
                text = lang.displayName
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
                typeface = AndroidUtilities.bold()
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(8), dp(14), dp(8))
                setOnClickListener {
                    selectedLang = lang
                    refreshLangChips()
                }
            }
            langChips.add(chip)
            chipsRow.addView(chip, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, if (idx == 0) 0f else 8f, 0f, 0f, 0f))
        }
        chipsScroll.addView(chipsRow)
        root.addView(chipsScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 6f))

        runtimeHintText = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText3))
            text = "Для запуска Python-бота потребуется загрузка модуля ~16 МБ (1 раз)."
        }
        root.addView(runtimeHintText, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 10f))
        refreshLangChips()

        aiPromptEdit = createField("Промпт для ИИ (опционально — если пусто, создастся шаблон)", true)
        root.addView(aiPromptEdit, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 10f))

        errorText = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(getThemedColor(Theme.key_text_RedRegular))
            visibility = View.GONE
        }
        root.addView(errorText, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 8f))

        statusBox = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = Theme.createRoundRectDrawable(
                dp(10),
                ColorUtils.setAlphaComponent(getThemedColor(Theme.key_featuredStickers_addButton), 24)
            )
        }
        progressBar = ProgressBar(activity).apply { isIndeterminate = true }
        statusBox.addView(progressBar, LayoutHelper.createLinear(20, 20, 0f, 0f, 10f, 0f))
        statusText = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
        }
        statusBox.addView(statusText, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f))
        root.addView(statusBox, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 12f))

        submitBtn = TextView(activity).apply {
            text = "Создать бота"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            typeface = AndroidUtilities.bold()
            gravity = Gravity.CENTER
            setTextColor(getThemedColor(Theme.key_featuredStickers_buttonText))
            background = Theme.createSimpleSelectorRoundRectDrawable(
                dp(12),
                getThemedColor(Theme.key_featuredStickers_addButton),
                getThemedColor(Theme.key_featuredStickers_addButtonPressed)
            )
            setOnClickListener { handleSubmit() }
        }
        root.addView(submitBtn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48))

        setCustomView(root)
    }

    private fun createField(hintText: String, multiLine: Boolean): EditTextBoldCursor {
        return EditTextBoldCursor(activity).apply {
            hint = hintText
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            setLineColors(
                getThemedColor(Theme.key_windowBackgroundWhiteInputField),
                getThemedColor(Theme.key_windowBackgroundWhiteInputFieldActivated),
                getThemedColor(Theme.key_text_RedRegular)
            )
            if (multiLine) {
                isSingleLine = false
                maxLines = 3
            } else {
                isSingleLine = true
            }
        }
    }

    private fun refreshLangChips() {
        val accent = getThemedColor(Theme.key_featuredStickers_addButton)
        val surface = ColorUtils.setAlphaComponent(getThemedColor(Theme.key_windowBackgroundWhiteBlackText), 14)
        val langs = BotLanguage.entries
        for (i in langChips.indices) {
            val chip = langChips[i]
            val selected = langs[i] == selectedLang
            chip.background = Theme.createRoundRectDrawable(dp(10), if (selected) accent else surface)
            chip.setTextColor(
                if (selected) getThemedColor(Theme.key_featuredStickers_buttonText)
                else getThemedColor(Theme.key_dialogTextBlack)
            )
        }
        runtimeHintText.visibility = if (selectedLang == BotLanguage.PYTHON && !BotModuleManager.isReady(activity)) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun handleSubmit() {
        val displayName = nameEdit.text?.toString()?.trim().orEmpty()
        val username = usernameEdit.text?.toString()?.trim().orEmpty().removePrefix("@")

        if (displayName.length < 2) {
            showInlineError("Введите имя бота (минимум 2 символа)")
            return
        }
        if (username.length < 5 || !username.lowercase().endsWith("bot") || !username.matches(Regex("^[A-Za-z][A-Za-z0-9_]{3,31}$"))) {
            showInlineError("Юзернейм должен начинаться с буквы, содержать A-Z/0-9/_ и заканчиваться на bot")
            return
        }

        errorText.visibility = View.GONE
        statusBox.visibility = View.VISIBLE
        submitBtn.isEnabled = false
        submitBtn.alpha = 0.6f
        nameEdit.isEnabled = false

        if (inRetryUsernameMode) {
            statusText.text = "Повторная проверка @$username…"
            BotFatherClient.retryUsername(username)
            return
        }

        BotFatherClient.startCreateBot(UserConfig.selectedAccount, displayName, username, object : BotFatherClient.CreateCallback {
            override fun onProgress(statusTextStr: String) {
                statusText.text = statusTextStr
            }

            override fun onNeedAnotherUsername(errorMessage: String) {
                inRetryUsernameMode = true
                statusBox.visibility = View.GONE
                submitBtn.isEnabled = true
                submitBtn.alpha = 1f
                submitBtn.text = "Попробовать этот юзернейм"
                showInlineError(errorMessage)
            }

            override fun onSuccess(token: String, finalUsername: String) {
                statusText.text = "Токен получен! Настраиваю проект…"
                finalizeProjectCreation(displayName, finalUsername, token)
            }

            override fun onError(errorMessage: String) {
                inRetryUsernameMode = false
                statusBox.visibility = View.GONE
                nameEdit.isEnabled = true
                submitBtn.isEnabled = true
                submitBtn.alpha = 1f
                submitBtn.text = "Создать бота"
                showInlineError(errorMessage)
            }
        })
    }

    private fun finalizeProjectCreation(name: String, username: String, token: String) {
        val project = BotStorageManager.createBot(name, username, token, selectedLang)
        val prompt = aiPromptEdit.text?.toString()?.trim().orEmpty()
        if (!TextUtils.isEmpty(prompt) && BotSecretVault.getAiApiKey().isNotEmpty()) {
            statusText.text = "Генерация кода через ИИ…"
            BotAiAssistant.generateBotCodeAsync(project, emptyMap(), prompt) { ok, files, _ ->
                if (ok && files.isNotEmpty()) {
                    for (gf in files) {
                        BotStorageManager.writeSourceFile(project.id, gf.fileName, gf.content)
                    }
                }
                createdCompleted = true
                dismiss()
                onCreated(project)
            }
        } else {
            createdCompleted = true
            dismiss()
            onCreated(project)
        }
    }

    private fun showInlineError(msg: String) {
        errorText.text = msg
        errorText.visibility = View.VISIBLE
    }

    override fun dismissInternal() {
        if (!createdCompleted) {
            BotFatherClient.cancelActiveSession()
        }
        super.dismissInternal()
    }
}
