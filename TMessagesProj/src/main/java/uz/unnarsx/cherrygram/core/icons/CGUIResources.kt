/**
 * This is the source code of Cherrygram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright github.com/arsLan4k1390, 2022-2026.
 *
 * Licensed under the GNU GPL v. 3 or later, with the additional terms
 * in ADDITIONAL_TERMS.md at the root of the repository.
 *
 * Modified for RustGram: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.core.icons

import android.annotation.SuppressLint
import android.content.res.Resources
import android.graphics.drawable.Drawable
import me.s0nd3r.rustgram.plugins.IconPacks
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig

@Suppress("DEPRECATION")
@SuppressLint("UseCompatLoadingForDrawables")
class CGUIResources(private val wrapped: Resources) : Resources(wrapped.assets, wrapped.displayMetrics, wrapped.configuration) {
    @Volatile private var replacement = CherrygramAppearanceConfig.getCurrentIconPack()

    fun reloadReplacements() {
        replacement = CherrygramAppearanceConfig.getCurrentIconPack()
    }

    // Android caches ConstantStates. Retaining its Drawable instances here also kept
    // Activity themes and mutable tint/callback state alive across recreations.
    private inline fun load(id: Int, density: Int, get: (Int) -> Drawable?): Drawable? {
        if (IconPacks.hasCustom) return IconPacks.drawable(wrapped, id, density) ?: get(id)
        val mapped = replacement.wrap(id)
        if (mapped == id) return get(id)
        return try { get(mapped) } catch (_: NotFoundException) { get(id) }
    }

    @Deprecated("Deprecated in Java")
    override fun getDrawable(id: Int): Drawable? = getDrawable(id, null)

    override fun getDrawable(id: Int, theme: Theme?): Drawable? =
        load(id, 0) { wrapped.getDrawable(it, theme) }

    @Deprecated("Deprecated in Java")
    override fun getDrawableForDensity(id: Int, density: Int): Drawable? = getDrawableForDensity(id, density, null)

    override fun getDrawableForDensity(id: Int, density: Int, theme: Theme?): Drawable? =
        load(id, density) { wrapped.getDrawableForDensity(it, density, theme) }
}
