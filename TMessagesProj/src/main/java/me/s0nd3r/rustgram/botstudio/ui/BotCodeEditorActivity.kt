package me.s0nd3r.rustgram.botstudio.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.Spannable
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import me.s0nd3r.rustgram.botstudio.BotAiAssistant
import me.s0nd3r.rustgram.botstudio.BotForegroundService
import me.s0nd3r.rustgram.botstudio.BotLanguage
import me.s0nd3r.rustgram.botstudio.BotModuleManager
import me.s0nd3r.rustgram.botstudio.BotSecretVault
import me.s0nd3r.rustgram.botstudio.BotStorageManager
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper
import java.io.File

/**
 * Native multi-file code editor for RustGram Bot Studio.
 * Adapts syntax palette dynamically to active Day / Dark / OLED theme, supports file switching,
 * quick indentation/symbols bar, syntax highlighting, AI edits, save & instant restart.
 */
class BotCodeEditorActivity(
    private val botId: String,
    initialFileName: String
) : BaseFragment() {

    companion object {
        private const val MENU_SAVE = 1
        private const val MENU_RUN = 2
        private const val MENU_AI = 3

        private val PY_KEYWORDS = Regex("""\b(False|None|True|and|as|assert|async|await|break|class|continue|def|del|elif|else|except|finally|for|from|global|if|import|in|is|lambda|nonlocal|not|or|pass|raise|return|try|while|with|yield)\b""")
        private val JS_KEYWORDS = Regex("""\b(async|await|break|case|catch|class|const|continue|default|delete|do|else|export|extends|false|finally|for|function|if|import|in|instanceof|let|new|null|return|switch|this|throw|true|try|typeof|undefined|var|void|while)\b""")
        private val STRING_REGEX = Regex("(\"\"\"[\\s\\S]*?\"\"\"|'''[\\s\\S]*?'''|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'|`(?:\\\\.|[^`\\\\])*`)")
        private val NUMBER_REGEX = Regex("""\b\d+(\.\d+)?\b""")
        private val PY_COMMENT_REGEX = Regex("""#.*$""", RegexOption.MULTILINE)
        private val JS_COMMENT_REGEX = Regex("""//.*$|/\*[\s\S]*?\*/""", RegexOption.MULTILINE)
    }

    private var currentFileName: String = initialFileName
    private var dirty = false
    private var highlighting = false

    private fun dp(v: Int): Int = AndroidUtilities.dp(v.toFloat())

    private lateinit var fileTabsRow: LinearLayout
    private lateinit var lineNumberView: TextView
    private lateinit var codeEdit: EditTextBoldCursor

    override fun createView(context: Context): View {
        val project = BotStorageManager.getBot(botId)
        actionBar.setBackButtonImage(R.drawable.ic_ab_back)
        actionBar.setAllowOverlayTitle(true)
        actionBar.setTitle(currentFileName)
        actionBar.setSubtitle(project?.name ?: "Code Editor")

        val menu = actionBar.createMenu()
        menu.addItem(MENU_AI, R.drawable.msg_bot)
        menu.addItem(MENU_SAVE, R.drawable.ic_ab_done)
        menu.addItem(MENU_RUN, R.drawable.msg_round_play_m)

        actionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                when (id) {
                    -1 -> handleBack()
                    MENU_SAVE -> saveCurrentFile(showToast = true)
                    MENU_RUN -> {
                        saveCurrentFile(showToast = false)
                        val proj = BotStorageManager.getBot(botId)
                        if (proj?.language == BotLanguage.PYTHON && !BotModuleManager.isReady(context)) {
                            val act = parentActivity
                            if (act != null) {
                                showDialog(
                                    ModuleDownloadSheet(
                                        act,
                                        resourceProvider,
                                        ModuleDownloadSheet.ModuleKind.PYTHON_RUNTIME,
                                        autoStartDownload = (BotModuleManager.getState(context) == BotModuleManager.STATE_NOT_INSTALLED),
                                        onReadyCallback = {
                                            if (parentActivity != null) {
                                                BotForegroundService.restartBot(act, botId)
                                                BulletinFactory.of(this@BotCodeEditorActivity).createSuccessBulletin("Сохранено и перезапущено").show()
                                            }
                                        }
                                    )
                                )
                            }
                        } else {
                            BotForegroundService.restartBot(context, botId)
                            BulletinFactory.of(this@BotCodeEditorActivity).createSuccessBulletin("Сохранено и перезапущено").show()
                        }
                    }
                    MENU_AI -> openAiEditDialog()
                }
            }
        })

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite))
        }

        val tabsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(ColorUtils.blendARGB(getThemedColor(Theme.key_windowBackgroundWhite), getThemedColor(Theme.key_windowBackgroundGray), 0.55f))
        }
        fileTabsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        tabsScroll.addView(fileTabsRow)
        root.addView(tabsScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        val editorScroll = ScrollView(context).apply {
            isFillViewport = true
        }
        val editorRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), dp(8), dp(12))
        }

        lineNumberView = TextView(context).apply {
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(ColorUtils.setAlphaComponent(getThemedColor(Theme.key_windowBackgroundWhiteBlackText), 95))
            gravity = Gravity.END
            includeFontPadding = false
            setPadding(dp(10), dp(4), dp(10), 0)
            minWidth = dp(42)
        }
        editorRow.addView(lineNumberView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.MATCH_PARENT))

        codeEdit = EditTextBoldCursor(context).apply {
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText))
            background = null
            gravity = Gravity.TOP or Gravity.START
            isSingleLine = false
            includeFontPadding = false
            minHeight = dp(360)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setHorizontallyScrolling(true)
            setPadding(dp(4), dp(4), dp(8), dp(24))
        }
        editorRow.addView(codeEdit, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f))
        editorScroll.addView(editorRow)
        root.addView(editorScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f))

        // Compact keyboard symbol toolbar
        val symbolScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundGray))
        }
        val symbolRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val symbols = listOf("⇥" to "    ", ":" to ":", "(" to "()", "[" to "[]", "{" to "{}", "\"" to "\"", "'" to "'", "=" to "=", "#" to "#", "_" to "_")
        for ((label, ins) in symbols) {
            val btn = TextView(context).apply {
                text = label
                typeface = Typeface.MONOSPACE
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText))
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = Theme.createSimpleSelectorRoundRectDrawable(
                    dp(8),
                    getThemedColor(Theme.key_windowBackgroundWhite),
                    ColorUtils.setAlphaComponent(getThemedColor(Theme.key_featuredStickers_addButton), 40)
                )
                setOnClickListener { insertSymbol(ins) }
            }
            symbolRow.addView(btn, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, 34, 0f, 0f, 6f, 0f))
        }
        symbolScroll.addView(symbolRow)
        root.addView(symbolScroll, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        codeEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (highlighting || s == null) return
                dirty = true
                updateLineNumbersAndSyntax(s)
            }
        })

        rebuildFileTabs()
        loadFileIntoEditor(currentFileName)
        fragmentView = root
        return root
    }

    private fun insertSymbol(text: String) {
        val start = codeEdit.selectionStart.coerceAtLeast(0)
        val end = codeEdit.selectionEnd.coerceAtLeast(0)
        val lo = minOf(start, end)
        val hi = maxOf(start, end)
        codeEdit.text?.replace(lo, hi, text)
        if (text == "()" || text == "[]" || text == "{}") {
            codeEdit.setSelection((lo + 1).coerceAtMost(codeEdit.text?.length ?: 0))
        }
    }

    private fun rebuildFileTabs() {
        fileTabsRow.removeAllViews()
        val ctx = context ?: return
        val files = BotStorageManager.listSourceFiles(botId)
        val srcRoot = BotStorageManager.getSrcDir(botId)
        val accent = getThemedColor(Theme.key_featuredStickers_addButton)
        val normalBg = getThemedColor(Theme.key_windowBackgroundWhite)

        for (f in files) {
            val rel = f.relativeTo(srcRoot).path.replace("\\", "/")
            val selected = rel == currentFileName
            val tab = TextView(ctx).apply {
                text = rel
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
                typeface = AndroidUtilities.bold()
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = Theme.createRoundRectDrawable(dp(10), if (selected) accent else normalBg)
                setTextColor(if (selected) getThemedColor(Theme.key_featuredStickers_buttonText) else getThemedColor(Theme.key_windowBackgroundWhiteBlackText))
                setOnClickListener {
                    if (rel != currentFileName) {
                        saveCurrentFile(showToast = false)
                        currentFileName = rel
                        actionBar.setTitle(rel)
                        rebuildFileTabs()
                        loadFileIntoEditor(rel)
                    }
                }
            }
            fileTabsRow.addView(tab, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 6f, 0f))
        }

        val addTab = TextView(ctx).apply {
            text = "+ Файл"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            typeface = AndroidUtilities.bold()
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = Theme.createRoundRectDrawable(dp(10), ColorUtils.setAlphaComponent(accent, 28))
            setTextColor(accent)
            setOnClickListener { promptNewFile() }
        }
        fileTabsRow.addView(addTab, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT))
    }

    private fun loadFileIntoEditor(fileName: String) {
        val text = BotStorageManager.readSourceFile(botId, fileName)
        highlighting = true
        codeEdit.setText(text)
        codeEdit.setSelection(0)
        highlighting = false
        dirty = false
        codeEdit.text?.let { updateLineNumbersAndSyntax(it) }
    }

    private fun saveCurrentFile(showToast: Boolean) {
        val txt = codeEdit.text?.toString() ?: return
        if (BotStorageManager.writeSourceFile(botId, currentFileName, txt)) {
            dirty = false
            if (showToast) {
                BulletinFactory.of(this).createSuccessBulletin("Сохранено: $currentFileName").show()
            }
        }
    }

    private fun updateLineNumbersAndSyntax(editable: Editable) {
        val content = editable.toString()
        val count = content.count { it == '\n' } + 1
        val sb = StringBuilder()
        for (i in 1..count) {
            sb.append(i)
            if (i < count) sb.append('\n')
        }
        lineNumberView.text = sb.toString()

        if (editable.length > 24_000) return // Keep 144Hz typing responsiveness on huge files
        highlighting = true
        try {
            val existing = editable.getSpans(0, editable.length, ForegroundColorSpan::class.java)
            for (sp in existing) editable.removeSpan(sp)

            val dark = Theme.isCurrentThemeDark()
            val kwColor = if (dark) Color.parseColor("#FF79C6") else Color.parseColor("#AF00DB")
            val strColor = if (dark) Color.parseColor("#F1FA8C") else Color.parseColor("#A31515")
            val numColor = if (dark) Color.parseColor("#BD93F9") else Color.parseColor("#098658")
            val cmtColor = if (dark) Color.parseColor("#6E7781") else Color.parseColor("#008000")

            val lower = currentFileName.lowercase()
            val kwRegex = if (lower.endsWith(".js")) JS_KEYWORDS else PY_KEYWORDS
            val cmtRegex = if (lower.endsWith(".js")) JS_COMMENT_REGEX else PY_COMMENT_REGEX

            for (m in kwRegex.findAll(content)) {
                editable.setSpan(ForegroundColorSpan(kwColor), m.range.first, m.range.last + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            for (m in NUMBER_REGEX.findAll(content)) {
                editable.setSpan(ForegroundColorSpan(numColor), m.range.first, m.range.last + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            for (m in STRING_REGEX.findAll(content)) {
                editable.setSpan(ForegroundColorSpan(strColor), m.range.first, m.range.last + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            for (m in cmtRegex.findAll(content)) {
                editable.setSpan(ForegroundColorSpan(cmtColor), m.range.first, m.range.last + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } finally {
            highlighting = false
        }
    }

    private fun promptNewFile() {
        val ctx = context ?: return
        val proj = BotStorageManager.getBot(botId)
        val input = EditTextBoldCursor(ctx).apply {
            hint = "например: utils${proj?.language?.fileExtension ?: ".py"}"
            isSingleLine = true
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
        }
        val wrap = android.widget.FrameLayout(ctx).apply {
            addView(input, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.FILL_HORIZONTAL, 20f, 8f, 20f, 8f))
        }
        val b = AlertDialog.Builder(ctx, resourceProvider)
        b.setTitle("Новый файл")
        b.setView(wrap)
        b.setPositiveButton("Создать") { _, _ ->
            val name = input.text?.toString()?.trim().orEmpty()
            if (name.isNotEmpty() && !name.contains("..")) {
                saveCurrentFile(showToast = false)
                BotStorageManager.writeSourceFile(botId, name, "")
                currentFileName = name
                actionBar.setTitle(name)
                rebuildFileTabs()
                loadFileIntoEditor(name)
            }
        }
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(b.create())
    }

    private fun openAiEditDialog() {
        val ctx = context ?: return
        val proj = BotStorageManager.getBot(botId) ?: return
        if (BotSecretVault.getAiApiKey().isBlank()) {
            BulletinFactory.of(this).createErrorBulletin("Добавьте API-ключ ИИ на главном экране Bot Studio").show()
            return
        }
        val input = EditTextBoldCursor(ctx).apply {
            hint = "Опишите изменение (например: добавь команду /stats и SQLite)"
            isSingleLine = false
            maxLines = 4
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
        }
        val wrap = android.widget.FrameLayout(ctx).apply {
            addView(input, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.FILL_HORIZONTAL, 20f, 8f, 20f, 8f))
        }
        val b = AlertDialog.Builder(ctx, resourceProvider)
        b.setTitle("Улучшить код через ИИ")
        b.setView(wrap)
        b.setPositiveButton("Сгенерировать") { _, _ ->
            val prompt = input.text?.toString()?.trim().orEmpty()
            if (prompt.isEmpty()) return@setPositiveButton
            saveCurrentFile(showToast = false)
            val srcMap = HashMap<String, String>()
            val root = BotStorageManager.getSrcDir(botId)
            for (f in BotStorageManager.listSourceFiles(botId)) {
                val rel = f.relativeTo(root).path.replace("\\", "/")
                srcMap[rel] = BotStorageManager.readSourceFile(botId, rel)
            }
            val spinner = AlertDialog(ctx, AlertDialog.ALERT_TYPE_SPINNER).apply {
                setMessage("ИИ генерирует изменения…")
                show()
            }
            BotAiAssistant.generateBotCodeAsync(proj, srcMap, prompt) { ok, files, msg ->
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
                    rebuildFileTabs()
                    loadFileIntoEditor(currentFileName)
                    BulletinFactory.of(this).createSuccessBulletin(msg).show()
                }
            }
        }
        b.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(b.create())
    }

    private fun handleBack() {
        if (dirty) saveCurrentFile(showToast = false)
        finishFragment()
    }

    override fun onBackPressed(invoked: Boolean): Boolean {
        if (invoked && dirty) saveCurrentFile(showToast = false)
        return super.onBackPressed(invoked)
    }
}
