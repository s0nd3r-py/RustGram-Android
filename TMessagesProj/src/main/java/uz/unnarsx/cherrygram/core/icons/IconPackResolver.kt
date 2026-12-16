package uz.unnarsx.cherrygram.core.icons

import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import uz.unnarsx.cherrygram.core.icons.icon_replaces.MaterialIconReplace
import uz.unnarsx.cherrygram.core.icons.icon_replaces.SolarIconReplace

/** Resource-ID resolver shared by Resources and Compose callers. Unmapped IDs pass through. */
object IconPackResolver {
    private val rounded by lazy { MaterialIconReplace(filled = false) }
    private val filled by lazy { MaterialIconReplace(filled = true) }
    private val solar by lazy { SolarIconReplace() }

    internal fun material(filled: Boolean): MaterialIconReplace = if (filled) this.filled else rounded

    @JvmStatic
    fun resolve(originalResourceId: Int): Int = when (CherrygramAppearanceConfig.iconReplacement) {
        CherrygramAppearanceConfig.ICON_REPLACE_SOLAR -> solar.wrap(originalResourceId)
        CherrygramAppearanceConfig.ICON_REPLACE_MATERIAL_ROUNDED -> rounded.wrap(originalResourceId)
        CherrygramAppearanceConfig.ICON_REPLACE_MATERIAL_FILLED -> filled.wrap(originalResourceId)
        else -> originalResourceId
    }
}
