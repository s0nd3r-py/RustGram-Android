package me.s0nd3r.rustgram.design

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import top.yukonga.miuix.kmp.theme.Colors

internal fun materialPalette(r: StylePalettes.Roles, dark: Boolean): ColorScheme {
    // Fixed colors keep the same tones across modes. The catalog shares its immutable Roles.
    val preset = StylePalettes.forStyle(3).firstOrNull { it.colors(dark) === r }
        ?: StylePalettes.forStyle(2).firstOrNull { it.colors(dark) === r }
        ?: StylePalettes.forStyle(1).first { it.colors(dark) === r }
    val light = preset.colors(false)
    val night = preset.colors(true)
    val inverse = preset.colors(!dark)
    val surface = Color(r.surface)
    val ink = Color(r.onSurface)
    val container = Color(r.container)
    val inverseSurface = if (dark) Color(light.container) else Color(night.container)
    val high = lerp(container, ink, if (dark) .055f else .025f)
    val highest = lerp(container, ink, if (dark) .11f else .05f)
    // Monochrome reverses primary emphasis. Its fixed roles still need light fills and dark ink.
    val mono = preset.id == "material_monochrome"
    val fixed = if (mono) Color(night.onSecondaryContainer) else Color(light.primaryContainer)
    val dim = if (mono) Color(night.secondary) else Color(night.primary)
    val fixedInk = if (mono) Color(light.primary) else Color(light.onPrimaryContainer)
    val fixedVariant = if (mono) Color(night.secondaryContainer) else Color(night.primaryContainer)
    return ColorScheme(
        primary = Color(r.primary),
        onPrimary = Color(r.onPrimary),
        primaryContainer = Color(r.primaryContainer),
        onPrimaryContainer = Color(r.onPrimaryContainer),
        inversePrimary = Color(inverse.primary).readableOn(inverseSurface),
        secondary = Color(r.secondary),
        onSecondary = Color(r.onSecondary),
        secondaryContainer = Color(r.secondaryContainer),
        onSecondaryContainer = Color(r.onSecondaryContainer),
        tertiary = Color(r.tertiary),
        onTertiary = Color(r.onTertiary),
        tertiaryContainer = Color(r.tertiaryContainer),
        onTertiaryContainer = Color(r.onTertiaryContainer),
        background = Color(r.background),
        onBackground = Color(r.onBackground),
        surface = surface,
        onSurface = ink,
        surfaceVariant = Color(r.surfaceVariant),
        onSurfaceVariant = Color(r.onSurfaceVariant),
        surfaceTint = Color(r.primary),
        inverseSurface = inverseSurface,
        inverseOnSurface = Color(inverse.onSurface),
        error = Color(r.error),
        onError = Color(r.onError),
        errorContainer = Color(r.errorContainer),
        onErrorContainer = Color(r.onErrorContainer),
        outline = Color(r.outline),
        outlineVariant = Color(r.outlineVariant),
        scrim = Color.Black,
        surfaceBright = if (dark) lerp(container, ink, .16f) else surface,
        surfaceDim = if (dark) surface else lerp(container, ink, .08f),
        surfaceContainer = container,
        surfaceContainerHigh = high,
        surfaceContainerHighest = highest,
        surfaceContainerLow = lerp(surface, container, .5f),
        surfaceContainerLowest = if (dark) lerp(surface, Color.Black, .30f) else Color.White,
        primaryFixed = fixed,
        primaryFixedDim = dim,
        onPrimaryFixed = fixedInk,
        onPrimaryFixedVariant = fixedVariant,
        secondaryFixed = Color(light.secondaryContainer),
        secondaryFixedDim = Color(night.secondary),
        onSecondaryFixed = Color(light.onSecondaryContainer),
        onSecondaryFixedVariant = Color(night.secondaryContainer),
        tertiaryFixed = if (mono) fixed else Color(light.tertiaryContainer),
        tertiaryFixedDim = if (mono) dim else Color(night.tertiary),
        onTertiaryFixed = if (mono) fixedInk else Color(light.onTertiaryContainer),
        onTertiaryFixedVariant = if (mono) fixedVariant else Color(night.tertiaryContainer)
    )
}

internal fun miuixPalette(r: StylePalettes.Roles, dark: Boolean): Colors {
    // Scaffold uses surface, cards use surfaceContainer, sheets and dialogs use background.
    val canvas = Color(r.background)
    val card = Color(r.surface)
    val sheet = Color(r.container)
    val field = Color(r.surfaceVariant)
    val ink = Color(r.onSurface)
    val summary = Color(r.onSurfaceVariant).readableOn(field)
    val accent = Color(r.primary)
    // Switch, Slider, Checkbox and Button share primary/onPrimary in MIUIX 0.8.7.
    // Keep white thumbs and labels even when the original accent is a bright night tone.
    val track = accent.readableOn(Color.White)
    val offTrack = if (dark) lerp(field, ink, .13f) else Color(r.outline)
    val disabledTrack = lerp(card, track, .48f)
    val disabledInk = lerp(card, ink, .52f)
    val button = lerp(field, Color(r.secondaryContainer), .18f)
    val disabledButton = lerp(card, track, .22f)
    val selected = Color(r.tertiaryContainer)
    return Colors(
        primary = track,
        onPrimary = Color.White,
        primaryVariant = accent,
        onPrimaryVariant = Color(r.onPrimary),
        error = Color(r.error),
        onError = Color(r.onError),
        errorContainer = Color(r.errorContainer),
        onErrorContainer = Color(r.onErrorContainer),
        disabledPrimary = disabledTrack,
        disabledOnPrimary = Color.White,
        disabledPrimaryButton = disabledButton,
        disabledOnPrimaryButton = summary.readableOn(disabledButton),
        disabledPrimarySlider = disabledTrack,
        primaryContainer = Color(r.primaryContainer),
        onPrimaryContainer = Color(r.onPrimaryContainer),
        secondary = offTrack,
        onSecondary = Color.White,
        secondaryVariant = button,
        onSecondaryVariant = ink.readableOn(button),
        disabledSecondary = lerp(card, offTrack, .46f),
        disabledOnSecondary = Color.White,
        disabledSecondaryVariant = lerp(card, button, .55f),
        disabledOnSecondaryVariant = disabledInk,
        secondaryContainer = field,
        onSecondaryContainer = summary,
        secondaryContainerVariant = Color(r.secondaryContainer),
        onSecondaryContainerVariant = Color(r.onSecondaryContainer),
        tertiaryContainer = selected,
        onTertiaryContainer = Color(r.onTertiaryContainer),
        tertiaryContainerVariant = lerp(selected, card, .35f),
        background = sheet,
        onBackground = ink,
        onBackgroundVariant = summary,
        surface = canvas,
        onSurface = Color(r.onBackground),
        surfaceVariant = card,
        onSurfaceSecondary = lerp(ink, summary, .5f),
        onSurfaceVariantSummary = summary,
        onSurfaceVariantActions = summary,
        disabledOnSurface = disabledInk,
        surfaceContainer = card,
        onSurfaceContainer = ink,
        onSurfaceContainerVariant = summary,
        surfaceContainerHigh = field,
        onSurfaceContainerHigh = summary,
        surfaceContainerHighest = lerp(field, ink, .045f),
        onSurfaceContainerHighest = ink,
        outline = Color(r.outline),
        dividerLine = Color(r.outlineVariant),
        windowDimming = Color.Black.copy(alpha = if (dark) .60f else .35f),
        sliderKeyPoint = Color(r.outline),
        sliderKeyPointForeground = Color.White,
        sliderBackground = field
    )
}
