package me.s0nd3r.rustgram.design

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.compositeOver
import me.s0nd3r.rustgram.ui.styles.MiuixColors
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

/** Bridge a Telegram theme into every Miuix role, without changing the saved theme. */
internal fun miuixCustomPalette(dark: Boolean, canvas: Color, card: Color, dialog: Color,
                               field: Color, ink: Color, summary: Color, accent: Color,
                               outgoing: Color, outgoingInk: Color): Colors {
    val defaults = if (dark) darkColorScheme() else lightColorScheme()
    val text = ink.readableOn(card)
    val secondaryText = summary.readableOn(card)
    // The upstream controls use white thumbs; keep the selected hue and adjust only
    // the control fill. Text and selected rows keep a separately readable accent.
    val control = accent.readableOn(Color.White)
    val raised = text.copy(alpha = .06f).compositeOver(field)
    val button = text.copy(alpha = if (dark) .12f else .06f).compositeOver(card)
    val offTrack = text.copy(alpha = if (dark) .24f else .13f).compositeOver(card)
    val disabled = lerp(card, text, .38f)
    val disabledButton = lerp(card, button, .55f)
    val selected = accent.copy(alpha = if (dark) .20f else .10f).compositeOver(card)
    return defaults.copy(
        primary = control, onPrimary = Color.White,
        primaryVariant = accent, onPrimaryVariant = Color.White.readableOn(accent),
        disabledPrimary = lerp(card, control, .35f), disabledOnPrimary = lerp(card, Color.White, .38f),
        disabledPrimaryButton = lerp(card, control, .25f), disabledOnPrimaryButton = disabled,
        disabledPrimarySlider = lerp(field, control, .35f),
        primaryContainer = selected, onPrimaryContainer = accent.readableOn(selected),
        secondary = offTrack, onSecondary = Color.White,
        secondaryVariant = button, onSecondaryVariant = text.readableOn(button),
        disabledSecondary = lerp(card, offTrack, .46f), disabledOnSecondary = lerp(card, Color.White, .38f),
        disabledSecondaryVariant = disabledButton, disabledOnSecondaryVariant = disabled,
        secondaryContainer = field, onSecondaryContainer = secondaryText.readableOn(field),
        secondaryContainerVariant = raised, onSecondaryContainerVariant = secondaryText.readableOn(raised),
        tertiaryContainer = outgoing, onTertiaryContainer = outgoingInk.readableOn(outgoing),
        tertiaryContainerVariant = selected,
        background = dialog, onBackground = text.readableOn(dialog), onBackgroundVariant = secondaryText.readableOn(dialog),
        surface = canvas, onSurface = text.readableOn(canvas), surfaceVariant = card,
        onSurfaceSecondary = text, onSurfaceVariantSummary = secondaryText,
        onSurfaceVariantActions = summary.copy(alpha = .65f).compositeOver(card), disabledOnSurface = disabled,
        surfaceContainer = card, onSurfaceContainer = text, onSurfaceContainerVariant = secondaryText,
        surfaceContainerHigh = field, onSurfaceContainerHigh = secondaryText.readableOn(field),
        surfaceContainerHighest = raised, onSurfaceContainerHighest = text.readableOn(raised),
        outline = text.copy(alpha = .24f).compositeOver(card),
        dividerLine = text.copy(alpha = .10f).compositeOver(card),
        sliderBackground = field, sliderKeyPoint = offTrack, sliderKeyPointForeground = control
    )
}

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

/** Resolve once per palette change so native chrome and Compose share system tones. */
internal fun MiuixColors.toComposeColors() = Colors(
    primary = Color(primary),
    onPrimary = Color(onPrimary),
    primaryVariant = Color(primaryVariant),
    onPrimaryVariant = Color(onPrimaryVariant),
    error = Color(error),
    onError = Color(onError),
    errorContainer = Color(errorContainer),
    onErrorContainer = Color(onErrorContainer),
    disabledPrimary = Color(disabledPrimary),
    disabledOnPrimary = Color(disabledOnPrimary),
    disabledPrimaryButton = Color(disabledPrimaryButton),
    disabledOnPrimaryButton = Color(disabledOnPrimaryButton),
    disabledPrimarySlider = Color(disabledPrimarySlider),
    primaryContainer = Color(primaryContainer),
    onPrimaryContainer = Color(onPrimaryContainer),
    secondary = Color(secondary),
    onSecondary = Color(onSecondary),
    secondaryVariant = Color(secondaryVariant),
    onSecondaryVariant = Color(onSecondaryVariant),
    disabledSecondary = Color(disabledSecondary),
    disabledOnSecondary = Color(disabledOnSecondary),
    disabledSecondaryVariant = Color(disabledSecondaryVariant),
    disabledOnSecondaryVariant = Color(disabledOnSecondaryVariant),
    secondaryContainer = Color(secondaryContainer),
    onSecondaryContainer = Color(onSecondaryContainer),
    secondaryContainerVariant = Color(secondaryContainerVariant),
    onSecondaryContainerVariant = Color(onSecondaryContainerVariant),
    tertiaryContainer = Color(tertiaryContainer),
    onTertiaryContainer = Color(onTertiaryContainer),
    tertiaryContainerVariant = Color(tertiaryContainerVariant),
    background = Color(background),
    onBackground = Color(onBackground),
    onBackgroundVariant = Color(onBackgroundVariant),
    surface = Color(surface),
    onSurface = Color(onSurface),
    surfaceVariant = Color(surfaceVariant),
    onSurfaceSecondary = Color(onSurfaceSecondary),
    onSurfaceVariantSummary = Color(onSurfaceVariantSummary),
    onSurfaceVariantActions = Color(onSurfaceVariantActions),
    disabledOnSurface = Color(disabledOnSurface),
    surfaceContainer = Color(surfaceContainer),
    onSurfaceContainer = Color(onSurfaceContainer),
    onSurfaceContainerVariant = Color(onSurfaceContainerVariant),
    surfaceContainerHigh = Color(surfaceContainerHigh),
    onSurfaceContainerHigh = Color(onSurfaceContainerHigh),
    surfaceContainerHighest = Color(surfaceContainerHighest),
    onSurfaceContainerHighest = Color(onSurfaceContainerHighest),
    outline = Color(outline),
    dividerLine = Color(dividerLine),
    windowDimming = Color(windowDimming),
    sliderKeyPoint = Color(sliderKeyPoint),
    sliderKeyPointForeground = Color(sliderKeyPointForeground),
    sliderBackground = Color(sliderBackground),
)
