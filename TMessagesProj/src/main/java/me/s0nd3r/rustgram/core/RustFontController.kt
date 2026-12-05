package me.s0nd3r.rustgram.core

import android.graphics.Typeface
import android.os.Build
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import java.util.concurrent.ConcurrentHashMap

object RustFontController {

    const val FONT_DEFAULT = 0
    const val FONT_GEOLOGICA = 1
    const val FONT_MINECRAFT = 2
    const val FONT_CONSOLE = 3
    const val FONT_COMFORTAA = 4
    const val FONT_HANDWRITING = 5
    const val FONT_UNBOUNDED = 6
    const val FONT_LORA = 7

    private val customCache = ConcurrentHashMap<String, Typeface>()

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
        val weight = when {
            isExtraBold -> 800
            isBold -> 700
            isMedium -> 600
            else -> 400
        }
        val assetName = when (fontId) {
            FONT_GEOLOGICA -> "fonts/geologica.ttf"
            FONT_MINECRAFT -> if (isBold || isMedium) "fonts/minecraft_bold.ttf" else "fonts/minecraft.ttf"
            FONT_CONSOLE -> "fonts/console.ttf"
            FONT_COMFORTAA -> "fonts/comfortaa.ttf"
            FONT_HANDWRITING -> "fonts/handwriting.ttf"
            FONT_UNBOUNDED -> "fonts/unbounded.ttf"
            FONT_LORA -> "fonts/lora.ttf"
            else -> return null
        }
        val cacheKey = "$assetName|$weight|$isItalic"
        customCache[cacheKey]?.let { return it }

        val ctx = ApplicationLoader.applicationContext ?: return null
        return try {
            val built = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val builder = Typeface.Builder(ctx.assets, assetName)
                builder.setWeight(weight)
                if (fontId != FONT_MINECRAFT) {
                    builder.setFontVariationSettings("'wght' $weight")
                }
                if (isItalic) {
                    builder.setItalic(true)
                }
                builder.build()
            } else {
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
                customCache[cacheKey] = built
            }
            built
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun applyCustomFont(fontId: Int) {
        CherrygramAppearanceConfig.customFont = fontId
        customCache.clear()
        AndroidUtilities.clearTypefaceCache()
        val ctx = ApplicationLoader.applicationContext
        if (ctx != null) {
            org.telegram.ui.ActionBar.Theme.reloadAllResources(ctx)
        }
    }
}
