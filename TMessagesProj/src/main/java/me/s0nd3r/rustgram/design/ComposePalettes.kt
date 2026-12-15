package me.s0nd3r.rustgram.design

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import top.yukonga.miuix.kmp.theme.Colors

internal fun materialPalette(r: StylePalettes.Roles, dark: Boolean): ColorScheme {
    val id = StylePalettes.forStyle(3).first { it.colors(dark) === r }.id
    fun tone(group: Int, value: Int) = Color(MaterialTones.color(id, group, value))
    fun neutral(light: Int, night: Int) = tone(3, if (dark) night else light)
    return ColorScheme(
        primary = Color(r.primary),
        onPrimary = Color(r.onPrimary),
        primaryContainer = Color(r.primaryContainer),
        onPrimaryContainer = Color(r.onPrimaryContainer),
        inversePrimary = tone(0, if (dark) 40 else 80),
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
        surface = Color(r.surface),
        onSurface = Color(r.onSurface),
        surfaceVariant = Color(r.surfaceVariant),
        onSurfaceVariant = Color(r.onSurfaceVariant),
        surfaceTint = Color(r.primary),
        inverseSurface = neutral(20, 90),
        inverseOnSurface = neutral(95, 20),
        error = Color(r.error),
        onError = Color(r.onError),
        errorContainer = Color(r.errorContainer),
        onErrorContainer = Color(r.onErrorContainer),
        outline = Color(r.outline),
        outlineVariant = Color(r.outlineVariant),
        scrim = Color.Black,
        surfaceBright = neutral(98, 24),
        surfaceDim = neutral(87, 6),
        surfaceContainerLowest = neutral(100, 4),
        surfaceContainerLow = neutral(96, 10),
        surfaceContainer = neutral(94, 12),
        surfaceContainerHigh = neutral(92, 17),
        surfaceContainerHighest = neutral(90, 22),
        primaryFixed = tone(0, 90),
        primaryFixedDim = tone(0, 80),
        onPrimaryFixed = tone(0, 10),
        onPrimaryFixedVariant = tone(0, 30),
        secondaryFixed = tone(1, 90),
        secondaryFixedDim = tone(1, 80),
        onSecondaryFixed = tone(1, 10),
        onSecondaryFixedVariant = tone(1, 30),
        tertiaryFixed = tone(2, 90),
        tertiaryFixedDim = tone(2, 80),
        onTertiaryFixed = tone(2, 10),
        onTertiaryFixedVariant = tone(2, 30)
    )
}

// Resolve after accent overrides. Dynamic and legacy schemes have no catalog identity.
internal fun ColorScheme.nativeRoles(dark: Boolean, incoming: Int) = StylePalettes.Roles(
    3, dark, primary.toArgb(), onPrimary.toArgb(), primaryContainer.toArgb(), onPrimaryContainer.toArgb(),
    secondary.toArgb(), onSecondary.toArgb(), secondaryContainer.toArgb(), onSecondaryContainer.toArgb(),
    tertiary.toArgb(), onTertiary.toArgb(), tertiaryContainer.toArgb(), onTertiaryContainer.toArgb(),
    surface.toArgb(), onSurface.toArgb(), surfaceContainerLow.toArgb(), surfaceVariant.toArgb(),
    onSurfaceVariant.toArgb(), surfaceContainer.toArgb(), outline.toArgb(), outlineVariant.toArgb(), incoming
)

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
