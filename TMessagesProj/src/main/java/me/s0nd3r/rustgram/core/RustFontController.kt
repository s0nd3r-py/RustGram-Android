package me.s0nd3r.rustgram.core

import android.graphics.Typeface
import android.os.Build
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReferenceArray

object RustFontController {

    const val FONT_DEFAULT = 0
    const val FONT_GEOLOGICA = 1
    const val FONT_MINECRAFT = 2
    const val FONT_CONSOLE = 3
    const val FONT_COMFORTAA = 4
    const val FONT_HANDWRITING = 5
    const val FONT_UNBOUNDED = 6
    const val FONT_LORA = 7
    const val FONT_GOOGLE_SANS = 8
    const val FONT_CUSTOM_FILE = 99

    private const val FAST_CACHE_SIZE = 576
    private val fastCache = AtomicReferenceArray<Typeface?>(FAST_CACHE_SIZE)
    private val customCache = ConcurrentHashMap<Int, Typeface>()

    @JvmStatic
    fun getCustomFontFile(): java.io.File? {
        val ctx = ApplicationLoader.applicationContext ?: return null
        return java.io.File(java.io.File(ctx.filesDir, "custom_fonts"), "user_font.ttf")
    }

    @JvmStatic
    fun importCustomFontFile(source: java.io.File): Boolean {
        if (!source.isFile || source.length() < 16L || source.length() > 32L * 1024L * 1024L) {
            return false
        }
        val dest = getCustomFontFile() ?: return false
        return try {
            dest.parentFile?.mkdirs()
            val tmp = java.io.File(dest.parentFile, "user_font.tmp")
            source.copyTo(tmp, overwrite = true)
            val test = Typeface.createFromFile(tmp)
            if (test == null) {
                tmp.delete()
                return false
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            applyCustomFont(FONT_CUSTOM_FILE)
            true
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun getFontTitle(fontId: Int): String {
        return when (fontId) {
            FONT_GEOLOGICA -> "Geologica"
            FONT_MINECRAFT -> "Minecraft"
            FONT_CONSOLE -> getString(R.string.RG_Font_Console)
            FONT_COMFORTAA -> "Comfortaa"
            FONT_HANDWRITING -> getString(R.string.RG_Font_Handwriting)
            FONT_UNBOUNDED -> "Unbounded"
            FONT_LORA -> "Lora"
            FONT_GOOGLE_SANS -> "Google Sans"
            FONT_CUSTOM_FILE -> "Custom (.ttf/.otf)"
            else -> getString(R.string.Default)
        }
    }

    @JvmStatic
    fun getRegularTypefaceOrNull(): Typeface? {
        if (CherrygramAppearanceConfig.customFont == FONT_DEFAULT) {
            return null
        }
        return resolveCustomTypeface(AndroidUtilities.TYPEFACE_ROBOTO_REGULAR)
    }

    @JvmStatic
    fun getBoldTypefaceOrNull(): Typeface? {
        if (CherrygramAppearanceConfig.customFont == FONT_DEFAULT) {
            return null
        }
        return resolveCustomTypeface(AndroidUtilities.TYPEFACE_ROBOTO_MEDIUM)
    }

    @JvmStatic
    fun resolveCustomTypeface(requestedAssetPath: String?): Typeface? {
        val fontId = CherrygramAppearanceConfig.customFont
        if (fontId == FONT_DEFAULT || requestedAssetPath == null) {
            return null
        }
        val isExtraBold = requestedAssetPath.contains("extrabold")
        val isMedium = requestedAssetPath.contains("medium") || requestedAssetPath.contains("condensed")
        val isBold = isExtraBold || requestedAssetPath.contains("bold")
        val isItalic = requestedAssetPath.contains("italic")
        val requestedWeight = when {
            isExtraBold -> 800
            isBold -> 700
            isMedium -> 600
            else -> 400
        }
        val weight = if (fontId == FONT_GOOGLE_SANS) requestedWeight.coerceIn(400, 700) else requestedWeight
        val fastSlot = if (fontId in FONT_GEOLOGICA..FONT_GOOGLE_SANS && weight in 100..1000 && weight % 50 == 0) {
            val wSlot = (weight - 100) / 50
            (fontId shl 6) or (wSlot shl 2) or (if (isItalic) 2 else 0) or (if (isBold || isMedium) 1 else 0)
        } else {
            -1
        }
        if (fastSlot in 0 until FAST_CACHE_SIZE) {
            fastCache.get(fastSlot)?.let { return it }
        } else {
            val fallbackKey = (fontId shl 16) or (weight shl 2) or (if (isItalic) 2 else 0) or (if (isBold || isMedium) 1 else 0)
            customCache[fallbackKey]?.let { return it }
        }

        if (fontId == FONT_CUSTOM_FILE) {
            val file = getCustomFontFile() ?: return null
            if (!file.isFile) return null
            val fallbackKey = (fontId shl 16) or (weight shl 2) or (if (isItalic) 2 else 0) or (if (isBold || isMedium) 1 else 0)
            customCache[fallbackKey]?.let { return it }
            return try {
                val base = Typeface.createFromFile(file)
                val style = when {
                    (isBold || isMedium) && isItalic -> Typeface.BOLD_ITALIC
                    isBold || isMedium -> Typeface.BOLD
                    isItalic -> Typeface.ITALIC
                    else -> Typeface.NORMAL
                }
                val built = Typeface.create(base, style)
                customCache[fallbackKey] = built
                built
            } catch (_: Throwable) {
                null
            }
        }

        val assetName = when (fontId) {
            FONT_GEOLOGICA -> "fonts/geologica.ttf"
            FONT_MINECRAFT -> if (isBold || isMedium) "fonts/minecraft_bold.ttf" else "fonts/minecraft.ttf"
            FONT_CONSOLE -> "fonts/console.ttf"
            FONT_COMFORTAA -> "fonts/comfortaa.ttf"
            FONT_HANDWRITING -> "fonts/handwriting.ttf"
            FONT_UNBOUNDED -> "fonts/unbounded.ttf"
            FONT_LORA -> "fonts/lora.ttf"
            FONT_GOOGLE_SANS -> if (isItalic) "fonts/google_sans_italic.ttf" else "fonts/google_sans.ttf"
            else -> return null
        }

        val isVariableFont = fontId == FONT_GEOLOGICA || fontId == FONT_COMFORTAA ||
            fontId == FONT_UNBOUNDED || fontId == FONT_GOOGLE_SANS
        val ctx = ApplicationLoader.applicationContext ?: return null
        return try {
            val built = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isVariableFont) {
                val builder = Typeface.Builder(ctx.assets, assetName)
                builder.setWeight(weight)
                builder.setFontVariationSettings("'wght' $weight")
                if (isItalic) {
                    builder.setItalic(true)
                }
                builder.build()
            } else {
                null
            } ?: run {
                val base = Typeface.createFromAsset(ctx.assets, assetName)
                val style = when {
                    (isBold || isMedium) && isItalic -> Typeface.BOLD_ITALIC
                    isBold || isMedium -> Typeface.BOLD
                    isItalic -> Typeface.ITALIC
                    else -> Typeface.NORMAL
                }
                Typeface.create(base, style)
            }
            if (built != null) {
                if (fastSlot in 0 until FAST_CACHE_SIZE) {
                    fastCache.set(fastSlot, built)
                } else {
                    val fallbackKey = (fontId shl 16) or (weight shl 2) or (if (isItalic) 2 else 0) or (if (isBold || isMedium) 1 else 0)
                    customCache[fallbackKey] = built
                }
            }
            built
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun getPreviewTypeface(fontId: Int): Typeface? {
        if (fontId == FONT_DEFAULT) return null
        if (fontId == FONT_CUSTOM_FILE) {
            val file = getCustomFontFile() ?: return null
            if (!file.isFile) return null
            val key = (fontId shl 16) or 0x7FFF
            customCache[key]?.let { return it }
            return try {
                val tf = Typeface.createFromFile(file)
                customCache[key] = tf
                tf
            } catch (_: Throwable) {
                null
            }
        }
        val assetName = when (fontId) {
            FONT_GEOLOGICA -> "fonts/geologica.ttf"
            FONT_MINECRAFT -> "fonts/minecraft.ttf"
            FONT_CONSOLE -> "fonts/console.ttf"
            FONT_COMFORTAA -> "fonts/comfortaa.ttf"
            FONT_HANDWRITING -> "fonts/handwriting.ttf"
            FONT_UNBOUNDED -> "fonts/unbounded.ttf"
            FONT_LORA -> "fonts/lora.ttf"
            FONT_GOOGLE_SANS -> "fonts/google_sans.ttf"
            else -> return null
        }
        val key = (fontId shl 16) or 0x7FFF
        customCache[key]?.let { return it }
        val ctx = ApplicationLoader.applicationContext ?: return null
        return try {
            val tf = Typeface.createFromAsset(ctx.assets, assetName)
            customCache[key] = tf
            tf
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun applyCustomFont(fontId: Int) {
        CherrygramAppearanceConfig.customFont = fontId
        for (i in 0 until FAST_CACHE_SIZE) {
            fastCache.set(i, null)
        }
        customCache.clear()
        AndroidUtilities.clearTypefaceCache()
        val ctx = ApplicationLoader.applicationContext
        if (ctx != null) {
            org.telegram.ui.ActionBar.Theme.reloadAllResources(ctx)
            org.telegram.ui.ActionBar.Theme.createCommonMessageResources()
            org.telegram.ui.ActionBar.Theme.createDialogsResources(ctx)
        }
        org.telegram.messenger.NotificationCenter.getGlobalInstance()
            .postNotificationName(
                org.telegram.messenger.NotificationCenter.didSetNewTheme,
                org.telegram.ui.ActionBar.Theme.isCurrentThemeNight()
            )
    }

    @JvmStatic
    fun showFontPickerDialog(
        fragment: org.telegram.ui.ActionBar.BaseFragment,
        onImportFile: Runnable?,
        onChanged: Runnable?
    ) {
        val ctx = fragment.context ?: return
        val cur = CherrygramAppearanceConfig.customFont
        val builder = org.telegram.ui.ActionBar.AlertDialog.Builder(ctx, fragment.resourceProvider)
        builder.setTitle(getString(R.string.RG_CustomFont))
        val scroll = android.widget.ScrollView(ctx)
        val list = android.widget.LinearLayout(ctx)
        list.orientation = android.widget.LinearLayout.VERTICAL
        scroll.addView(list)
        builder.setView(scroll)

        val ids = mutableListOf<Int>()
        for (i in FONT_DEFAULT..FONT_GOOGLE_SANS) ids.add(i)
        if (getCustomFontFile()?.isFile == true) ids.add(FONT_CUSTOM_FILE)

        for (fontId in ids) {
            val cell = org.telegram.ui.Cells.RadioColorCell(ctx, fragment.resourceProvider)
            cell.setPadding(AndroidUtilities.dp(4f), 0, AndroidUtilities.dp(4f), 0)
            cell.setCheckColor(
                org.telegram.ui.ActionBar.Theme.getColor(org.telegram.ui.ActionBar.Theme.key_dialogRadioBackground, fragment.resourceProvider),
                org.telegram.ui.ActionBar.Theme.getColor(org.telegram.ui.ActionBar.Theme.key_dialogRadioBackgroundChecked, fragment.resourceProvider)
            )
            cell.setTextTypeface(getPreviewTypeface(fontId))
            cell.setTextAndValue(getFontTitle(fontId), cur == fontId)
            cell.setOnClickListener {
                builder.dismissRunnable.run()
                applyCustomFont(fontId)
                org.telegram.ui.ActionBar.Theme.applyCommonTheme()
                fragment.parentLayout?.rebuildAllFragmentViews(false, false)
                onChanged?.run()
            }
            list.addView(cell)
        }
        if (onImportFile != null) {
            builder.setNeutralButton(getString(R.string.RG_ImportFont)) { _, _ -> onImportFile.run() }
        }
        builder.setNegativeButton(getString(R.string.Cancel), null)
        fragment.showDialog(builder.create())
    }

    private const val FONT_LISTENER_TAG = 0x5247464E
    private const val FONT_APPLIED_TAG = 0x5247464F
    @Volatile private var cachedFontId: Int = Int.MIN_VALUE
    @Volatile private var cachedItalic: Typeface? = null
    @Volatile private var cachedBoldItalic: Typeface? = null

    @JvmStatic
    fun applyToView(view: android.view.View?) {
        val fontId = CherrygramAppearanceConfig.customFont
        if (view == null || fontId == FONT_DEFAULT) return
        val regular = getRegularTypefaceOrNull() ?: return
        val bold = getBoldTypefaceOrNull() ?: regular
        if (cachedFontId != fontId) {
            cachedFontId = fontId
            cachedItalic = resolveCustomTypeface(AndroidUtilities.TYPEFACE_ROBOTO_ITALIC) ?: regular
            cachedBoldItalic = resolveCustomTypeface(AndroidUtilities.TYPEFACE_ROBOTO_MEDIUM_ITALIC) ?: bold
        }
        val italic = cachedItalic ?: regular
        val boldItalic = cachedBoldItalic ?: bold
        when (view) {
            is android.widget.TextView -> {
                val cur = view.typeface
                if (cur === Typeface.MONOSPACE || cur === regular || cur === bold || cur === italic || cur === boldItalic) return
                val isBold = cur != null && cur.isBold
                val isItalic = cur != null && cur.isItalic
                val target = when {
                    isBold && isItalic -> boldItalic
                    isBold -> bold
                    isItalic -> italic
                    else -> regular
                }
                if (cur !== target) {
                    view.typeface = target
                }
            }
            is org.telegram.ui.ActionBar.SimpleTextView -> {
                val cur = view.getTypeface()
                if (cur === Typeface.MONOSPACE || cur === regular || cur === bold || cur === italic || cur === boldItalic) return
                val target = if (cur != null && cur.isBold) bold else regular
                if (cur !== target) {
                    view.setTypeface(target)
                    view.invalidate()
                }
            }
        }
    }

    @JvmStatic
    fun applyToTree(root: android.view.View?) {
        val fontId = CherrygramAppearanceConfig.customFont
        if (root == null || fontId == FONT_DEFAULT) return
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                applyToTree(root.getChildAt(i))
            }
            if (root is androidx.recyclerview.widget.RecyclerView) {
                attachFontListener(root)
            }
        } else {
            val applied = root.getTag(FONT_APPLIED_TAG)
            if (applied is Int && applied == fontId) return
            applyToView(root)
            root.setTag(FONT_APPLIED_TAG, fontId)
        }
    }

    @JvmStatic
    fun attachFontListener(recyclerView: androidx.recyclerview.widget.RecyclerView?) {
        if (recyclerView == null) return
        if (recyclerView.getTag(FONT_LISTENER_TAG) != null) return
        recyclerView.setTag(FONT_LISTENER_TAG, true)
        recyclerView.addOnChildAttachStateChangeListener(object : androidx.recyclerview.widget.RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: android.view.View) {
                if (CherrygramAppearanceConfig.customFont != FONT_DEFAULT) {
                    applyToTree(view)
                }
            }

            override fun onChildViewDetachedFromWindow(view: android.view.View) {}
        })
    }
}
