package me.s0nd3r.rustgram.design

import me.s0nd3r.rustgram.plugins.IconPacks
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter

import android.content.Context
import android.os.Build
import androidx.core.view.WindowCompat
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.Search
import top.yukonga.miuix.kmp.icon.basic.Check
import top.yukonga.miuix.kmp.basic.Icon as MiIcon
import top.yukonga.miuix.kmp.basic.Text as MiText
import top.yukonga.miuix.kmp.basic.TextButton as MiButton
import top.yukonga.miuix.kmp.basic.FloatingActionButton as MiFab
import top.yukonga.miuix.kmp.basic.InputField as MiInputField
import top.yukonga.miuix.kmp.theme.LocalContentColor as MiContentColor
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.defaultTextStyles
import top.yukonga.miuix.kmp.theme.darkColorScheme as miDark
import top.yukonga.miuix.kmp.theme.lightColorScheme as miLight
import top.yukonga.miuix.kmp.extra.WindowBottomSheet
import top.yukonga.miuix.kmp.extra.WindowDialog
import kotlinx.coroutines.CancellationException

private const val MATERIAL_STYLE = 3

internal val DestinationChatIcon: ImageVector by lazy {
    ImageVector.Builder("RustGramChats", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(20f, 2f)
            horizontalLineTo(4f)
            curveTo(2.9f, 2f, 2f, 2.9f, 2f, 4f)
            verticalLineTo(22f)
            lineTo(6f, 18f)
            horizontalLineTo(20f)
            curveTo(21.1f, 18f, 22f, 17.1f, 22f, 16f)
            verticalLineTo(4f)
            curveTo(22f, 2.9f, 21.1f, 2f, 20f, 2f)
            close()
        }
    }.build()
}

internal val DestinationContactsIcon: ImageVector by lazy {
    ImageVector.Builder("RustGramContacts", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(9f, 12f)
            curveTo(6.8f, 12f, 5f, 10.2f, 5f, 8f)
            curveTo(5f, 5.8f, 6.8f, 4f, 9f, 4f)
            curveTo(11.2f, 4f, 13f, 5.8f, 13f, 8f)
            curveTo(13f, 10.2f, 11.2f, 12f, 9f, 12f)
            close()
            moveTo(9f, 13f)
            curveTo(5f, 13f, 2f, 15f, 2f, 17.5f)
            verticalLineTo(20f)
            horizontalLineTo(16f)
            verticalLineTo(17.5f)
            curveTo(16f, 15f, 13f, 13f, 9f, 13f)
            close()
            moveTo(17f, 11f)
            curveTo(18.7f, 11f, 20f, 9.7f, 20f, 8f)
            curveTo(20f, 6.3f, 18.7f, 5f, 17f, 5f)
            curveTo(16.3f, 5f, 15.7f, 5.3f, 15.2f, 5.8f)
            curveTo(15.7f, 7.2f, 15.5f, 8.8f, 14.6f, 9.9f)
            curveTo(15.2f, 10.6f, 16.1f, 11f, 17f, 11f)
            close()
            moveTo(17.5f, 13f)
            curveTo(16.8f, 13f, 16.1f, 13.1f, 15.5f, 13.3f)
            curveTo(17f, 14.3f, 18f, 15.6f, 18f, 17.5f)
            verticalLineTo(20f)
            horizontalLineTo(23f)
            verticalLineTo(17.5f)
            curveTo(23f, 15f, 20f, 13f, 17.5f, 13f)
            close()
        }
    }.build()
}

internal fun materialColors(context: Context, dark: Boolean, dynamic: Boolean): ColorScheme {
    if (dynamic && Build.VERSION.SDK_INT >= 31) {
        return if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }
    return if (dark) darkColorScheme(
        primary = Color(0xfff48444), onPrimary = Color(0xff000000),
        primaryContainer = Color(0xff9c3e10), onPrimaryContainer = Color(0xffffffff),
        secondary = Color(0xffd7a88e), onSecondary = Color(0xff2c160a),
        secondaryContainer = Color(0xff3a2419), onSecondaryContainer = Color(0xfffce8da),
        tertiary = Color(0xffffb58a), onTertiary = Color(0xff3b1905),
        tertiaryContainer = Color(0xff5a280b), onTertiaryContainer = Color(0xffffdcc7),
        error = Color(0xffffb4ab), onError = Color(0xff690005),
        errorContainer = Color(0xff93000a), onErrorContainer = Color(0xffffdad6),
        background = Color(0xff000000), onBackground = Color(0xffffffff),
        surface = Color(0xff000000), onSurface = Color(0xffffffff),
        surfaceTint = Color(0xfff48444), surfaceVariant = Color(0xff2a2a30),
        surfaceDim = Color(0xff000000), surfaceBright = Color(0xff232328),
        surfaceContainerLowest = Color(0xff000000), surfaceContainerLow = Color(0xff0b0b0e),
        surfaceContainer = Color(0xff17171b), surfaceContainerHigh = Color(0xff1e1e23),
        surfaceContainerHighest = Color(0xff2a2a30), onSurfaceVariant = Color(0xff9a9aa0),
        outline = Color(0xff52525c), outlineVariant = Color(0xff2a2a30),
        inverseSurface = Color(0xffe8e8ec), inverseOnSurface = Color(0xff17171b),
        inversePrimary = Color(0xffa84412), scrim = Color.Black
    ) else lightColorScheme(
        primary = Color(0xff0969da), onPrimary = Color.White,
        primaryContainer = Color(0xffddeeff), onPrimaryContainer = Color(0xff1f2328),
        secondary = Color(0xff57606a), onSecondary = Color.White,
        secondaryContainer = Color(0xffeaf2fb), onSecondaryContainer = Color(0xff1f2328),
        tertiary = Color(0xff0550ae), onTertiary = Color.White,
        tertiaryContainer = Color(0xffddf4ff), onTertiaryContainer = Color(0xff0a3069),
        error = Color(0xffcf222e), onError = Color.White,
        errorContainer = Color(0xffffebe9), onErrorContainer = Color(0xff82071e),
        background = Color(0xfff0f3f6), onBackground = Color(0xff1f2328),
        surface = Color(0xfff0f3f6), onSurface = Color(0xff1f2328),
        surfaceTint = Color(0xff0969da), surfaceVariant = Color(0xffeef1f4),
        surfaceDim = Color(0xffd0d7de), surfaceBright = Color(0xffffffff),
        surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xfff6f8fa),
        surfaceContainer = Color(0xffffffff), surfaceContainerHigh = Color(0xfff6f8fa),
        surfaceContainerHighest = Color(0xffeef1f4), onSurfaceVariant = Color(0xff57606a),
        outline = Color(0xff8c959f), outlineVariant = Color(0xffd0d7de),
        inverseSurface = Color(0xff1f2328), inverseOnSurface = Color(0xfff6f8fa),
        inversePrimary = Color(0xff54aeff), scrim = Color.Black
    )
}

private val rustType = Typography(
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.25.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.15.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.25.sp)
)
private val rustShapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp), extraLarge = RoundedCornerShape(28.dp))

// Preserve the theme hue and increase contrast only as far as needed for small text.
internal fun Color.readableOn(background: Color): Color {
    val base = background.luminance() + 0.05f
    fun readable(color: Color): Boolean {
        val ink = color.compositeOver(background).luminance() + 0.05f
        return maxOf(base, ink) >= 4.5f * minOf(base, ink)
    }
    if (readable(this)) return this
    val target = if (base >= 0.23f) Color.Black else Color.White
    var low = 0f
    var high = 1f
    repeat(8) {
        val mid = (low + high) / 2f
        if (readable(lerp(this, target, mid))) high = mid else low = mid
    }
    return lerp(this, target, high)
}

@Composable
internal fun DesignTheme(style: Int, dark: Boolean, colors: ColorScheme?, accent: Color? = null,
                         surface: Color? = null, miuix: top.yukonga.miuix.kmp.theme.Colors? = null,
                         materialFamily: FontFamily? = null,
                         content: @Composable () -> Unit) {
    if (style == 1) {
        val base = miuix ?: remember(dark, accent, surface) {
            val defaults = if (dark) miDark() else miLight()
            if (accent == null && surface == null) return@remember defaults
            val container = surface?.compositeOver(defaults.surfaceContainer) ?: defaults.surfaceContainer
            miuixCustomPalette(dark, defaults.surface, container, container,
                defaults.onSurfaceContainer.copy(alpha = .06f).compositeOver(container),
                defaults.onSurfaceContainer, defaults.onSurfaceVariantSummary,
                accent?.compositeOver(container) ?: defaults.primary,
                defaults.tertiaryContainer, defaults.onTertiaryContainer)
        }
        val typography = remember(materialFamily) {
            val defaults = defaultTextStyles()
            fun TextStyle.withFamily() = copy(fontFamily = materialFamily ?: FontFamily.SansSerif)
            defaults.copy(main = defaults.main.withFamily(), paragraph = defaults.paragraph.withFamily(),
                body1 = defaults.body1.withFamily(), body2 = defaults.body2.withFamily(),
                button = defaults.button.withFamily(), footnote1 = defaults.footnote1.withFamily(),
                footnote2 = defaults.footnote2.withFamily(), headline1 = defaults.headline1.withFamily(),
                headline2 = defaults.headline2.withFamily(), subtitle = defaults.subtitle.withFamily(),
                title1 = defaults.title1.withFamily(), title2 = defaults.title2.withFamily(),
                title3 = defaults.title3.withFamily(), title4 = defaults.title4.withFamily())
        }
        MiuixTheme(colors = base, textStyles = typography) {
            CompositionLocalProvider(LocalTextStyle provides typography.main, content = content)
        }
    } else if (style == MATERIAL_STYLE) {
        val typography = remember(materialFamily) {
            MaterialExpressiveTokens.typography(materialFamily ?: FontFamily.SansSerif)
        }
        MaterialTheme(colorScheme = requireNotNull(colors), typography = typography,
            shapes = MaterialExpressiveTokens.shapes, content = content)
    } else {
        val typography = remember(materialFamily) {
            if (materialFamily == null) return@remember rustType
            fun TextStyle.withFamily() = copy(fontFamily = materialFamily)
            rustType.copy(
                displayLarge = rustType.displayLarge.withFamily(),
                displayMedium = rustType.displayMedium.withFamily(),
                displaySmall = rustType.displaySmall.withFamily(),
                headlineLarge = rustType.headlineLarge.withFamily(),
                headlineMedium = rustType.headlineMedium.withFamily(),
                headlineSmall = rustType.headlineSmall.withFamily(),
                titleLarge = rustType.titleLarge.withFamily(),
                titleMedium = rustType.titleMedium.withFamily(),
                titleSmall = rustType.titleSmall.withFamily(),
                bodyLarge = rustType.bodyLarge.withFamily(),
                bodyMedium = rustType.bodyMedium.withFamily(),
                bodySmall = rustType.bodySmall.withFamily(),
                labelLarge = rustType.labelLarge.withFamily(),
                labelMedium = rustType.labelMedium.withFamily(),
                labelSmall = rustType.labelSmall.withFamily()
            )
        }
        MaterialTheme(colorScheme = requireNotNull(colors), typography = typography, shapes = rustShapes, content = content)
    }
}

internal data class Destination(val label: String, val icon: ImageVector)

internal val LocalDestinationIconResource = staticCompositionLocalOf<(ImageVector) -> Int?> { { null } }
internal val LocalDestinationContent = staticCompositionLocalOf<(@Composable (ImageVector, Modifier) -> Boolean)?> { null }

/** Keep the existing Original/Solar vectors; extra packs share native resource mappings. */
@Composable
internal fun DestinationIcon(icon: ImageVector, description: String?, modifier: Modifier, tint: Color,
                              miuix: Boolean = false) {
    if (LocalDestinationContent.current?.invoke(icon, modifier) == true) return
    val resource = LocalDestinationIconResource.current(icon)
    val custom = resource?.let { IconPacks.bitmap(it) }
    if (custom != null) {
        Icon(remember(custom) { BitmapPainter(custom.asImageBitmap()) }, description, modifier, tint = tint)
    } else if (resource != null && !IconPacks.hasCustom) {
        Icon(painterResource(resource), description, modifier, tint = tint)
    } else if (miuix) {
        MiIcon(icon, description, modifier, tint = tint)
    } else {
        Icon(icon, description, modifier, tint = tint)
    }
}

// Keep the exact count in accessibility descriptions and only shorten the visible badge.
internal fun String.destinationBadge(): String = if (count { it.isDigit() } > 2) "99+" else this

@Composable
internal fun MiuixDestinationBar(entries: List<Destination>, selected: Int, badges: Map<Int, String>,
                                 click: (Int) -> Unit, hold: (Int) -> Unit, chrome: Color? = null,
                                 pressedIndex: Int = -1, labels: Boolean = true, dynamic: Boolean = false) {
    val colors = MiuixTheme.colorScheme
    val surface = chrome ?: colors.surface
    val isDark = surface.luminance() < 0.5f
    if (entries.isEmpty()) return
    val density = LocalDensity.current
    val labelSize = with(density) {
        (if (fontScale >= 1.6f) MiuixTokens.GLASS_LABEL_LARGE else MiuixTokens.GLASS_LABEL).dp.toSp()
    }
    val ink = colors.onBackground.readableOn(surface)
    val selectedInk = if (dynamic) colors.primary.readableOn(surface) else ink
    val labelStyle = MiuixTheme.textStyles.footnote2.copy(fontSize = labelSize)
    val selectedSlot = selected.coerceIn(entries.indices)
    val movingRight = remember { androidx.compose.runtime.mutableIntStateOf(selectedSlot) }
    val towardEnd = remember(selectedSlot) { selectedSlot >= movingRight.intValue }
    androidx.compose.runtime.SideEffect { movingRight.intValue = selectedSlot }
    // The leading edge reaches the destination before the trailing edge.
    val start by animateFloatAsState(selectedSlot.toFloat(),
        spring(dampingRatio = if (towardEnd) 0.75f else 0.7f,
            stiffness = if (towardEnd) 157.914f else 246.74f), label = "miuix_tab_start")
    val end by animateFloatAsState(selectedSlot + 1f,
        spring(dampingRatio = if (towardEnd) 0.7f else 0.75f,
            stiffness = if (towardEnd) 246.74f else 157.914f), label = "miuix_tab_end")
    val indicator by animateColorAsState(
        (if (dynamic) colors.primary else if (isDark) Color.White else Color.Black).copy(alpha = when {
            pressedIndex == selectedSlot -> if (isDark) 0.26f else 0.16f
            else -> if (isDark) 0.12f else 0.06f
        }), label = "miuix_indicator")
    // The Android host owns safe insets, corner clearance and the captured backdrop.
    Row(
        Modifier.fillMaxWidth().clip(CircleShape)
            .background(if (chrome == null) surface else Color.Transparent)
            .drawBehind {
                if (selected !in entries.indices) return@drawBehind
                val padding = MiuixTokens.GLASS_BAR_PADDING.dp.toPx()
                val extra = MiuixTokens.GLASS_INDICATOR_OVERHANG.dp.toPx()
                val inset = MiuixTokens.GLASS_INDICATOR_INSET.dp.toPx()
                val slot = (size.width - 2f * padding) / entries.size
                val left = padding + start * slot - extra
                val right = padding + end * slot + extra
                val height = size.height - 2f * inset
                if (right > left && height > 0f) {
                    val x = if (layoutDirection == LayoutDirection.Rtl) size.width - right else left
                    drawRoundRect(indicator, androidx.compose.ui.geometry.Offset(x, inset),
                        androidx.compose.ui.geometry.Size(right - left, height),
                        androidx.compose.ui.geometry.CornerRadius(height / 2f))
                }
            }
            .padding(horizontal = MiuixTokens.GLASS_BAR_PADDING.dp)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        entries.forEachIndexed { index, item ->
            val active = selected == index
            val badge = badges[index]?.takeIf { it.isNotBlank() }
            val source = remember { MutableInteractionSource() }
            val composePressed by source.collectIsPressedAsState()
            val pressed = pressedIndex == index || composePressed
            val contentColor = if (active) selectedInk else ink
            val tint by animateColorAsState(contentColor.copy(alpha = if (pressed) 0.6f else contentColor.alpha),
                label = "miuix_tab_tint")
            Box(
                Modifier.weight(1f).heightIn(min = MiuixTokens.GLASS_BAR_MIN_HEIGHT.dp)
                    .semantics {
                        contentDescription = item.label
                        this.selected = active
                        if (badge != null) stateDescription = badge
                    }
                    .combinedClickable(
                        interactionSource = source, indication = null, role = Role.Tab,
                        onLongClick = { hold(index) }, onClick = { click(index) }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = MiuixTokens.GLASS_ITEM_PADDING.dp,
                        vertical = MiuixTokens.GLASS_BAR_VERTICAL_PADDING.dp)
                        .clearAndSetSemantics { },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    DestinationIcon(item.icon, null, Modifier.size(MiuixTokens.GLASS_ICON.dp),
                        tint = tint, miuix = true)
                    if (labels) {
                        MiText(item.label, color = tint, style = labelStyle,
                            textAlign = TextAlign.Center,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (badge != null) {
                    MiText(
                        badge.destinationBadge(),
                        Modifier
                            .align(Alignment.TopCenter)
                            .offset(12.dp, if (labels) 2.dp else 4.dp)
                            .clearAndSetSemantics { }
                            .background(colors.error, CircleShape)
                            .widthIn(min = 17.dp)
                            .heightIn(max = 18.dp)
                            .padding(horizontal = 4.dp),
                        color = colors.onError,
                        autoSize = TextAutoSize.StepBased(8.sp, 10.sp),
                        lineHeight = 1.4.em,
                        textAlign = TextAlign.Center,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
internal fun StyleSearch(style: Int, value: String, hint: String, change: (String) -> Unit) {
    if (style == 1) {
        var expanded by remember { mutableStateOf(false) }
        val colors = MiuixTheme.colorScheme
        CompositionLocalProvider(MiContentColor provides colors.onSurface.readableOn(colors.surfaceContainerHigh)) {
            MiInputField(query = value, onQueryChange = change, label = hint,
                expanded = expanded, onExpandedChange = { expanded = it },
                onSearch = { expanded = false }, modifier = Modifier.fillMaxWidth())
        }
    } else if (style == MATERIAL_STYLE) {
        val colors = MaterialTheme.colorScheme
        val source = remember { MutableInteractionSource() }
        val focused by source.collectIsFocusedAsState()
        val field = colors.surfaceContainerHighest
        val hintInk = colors.onSurfaceVariant.readableOn(field)
        val accent = colors.primary.readableOn(field)
        val outline by animateColorAsState(if (focused) accent else accent.copy(alpha = 0f),
            MaterialExpressiveTokens.effects(), label = "Search focus")
        val shape = RoundedCornerShape(MaterialExpressiveTokens.FIELD.dp)
        TextField(value = value, onValueChange = change, singleLine = true, interactionSource = source,
            modifier = Modifier.fillMaxWidth().border(2.dp, outline, shape).semantics { contentDescription = hint },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface.readableOn(field)),
            placeholder = { Text(hint, Modifier.clearAndSetSemantics {}, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Default.Search, null) }, shape = shape,
            colors = TextFieldDefaults.colors(focusedContainerColor = field, unfocusedContainerColor = field,
                focusedPlaceholderColor = hintInk, unfocusedPlaceholderColor = hintInk, cursorColor = accent,
                focusedLeadingIconColor = accent, unfocusedLeadingIconColor = hintInk,
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
    } else {
        val colors = MaterialTheme.colorScheme
        val field = colors.surfaceContainerHighest
        val hintColor = remember(colors.onSurfaceVariant, field) { colors.onSurfaceVariant.readableOn(field) }
        TextField(value = value, onValueChange = change, singleLine = true, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(hint) }, leadingIcon = { Icon(Icons.Default.Search, null) }, shape = CircleShape,
            colors = TextFieldDefaults.colors(focusedContainerColor = field, unfocusedContainerColor = field,
                focusedPlaceholderColor = hintColor, unfocusedPlaceholderColor = hintColor,
                focusedLeadingIconColor = colors.primary, unfocusedLeadingIconColor = hintColor,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent))
    }
}

@Composable
internal fun ComposeAction(style: Int, label: String, click: () -> Unit) {
    if (style == 1) {
        MiFab(onClick = click, modifier = Modifier.size(56.dp), minWidth = 56.dp, minHeight = 56.dp) {
            DestinationIcon(Icons.Default.Edit, label, Modifier.size(28.dp), tint = MiuixTheme.colorScheme.onPrimary, miuix = true)
        }
    } else if (style == MATERIAL_STYLE) {
        val colors = MaterialTheme.colorScheme
        val source = remember { MutableInteractionSource() }
        val pressed by source.collectIsPressedAsState()
        val radius by animateDpAsState(
            if (pressed) MaterialExpressiveTokens.MEDIUM.dp else MaterialExpressiveTokens.LARGE_INCREASED.dp,
            MaterialExpressiveTokens.spatial(), label = "Compose corner")
        FloatingActionButton(onClick = click, interactionSource = source, shape = RoundedCornerShape(radius),
            modifier = Modifier.size(56.dp),
            elevation = FloatingActionButtonDefaults.elevation(2.dp, 4.dp, 2.dp, 3.dp),
            containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer.readableOn(colors.primaryContainer)) {
            Icon(Icons.Default.Edit, label, Modifier.size(MaterialExpressiveTokens.ICON.dp))
        }
    } else {
        FloatingActionButton(onClick = click, shape = MaterialTheme.shapes.large,
            // The native host fits the button exactly and clips any outer shadow.
            elevation = FloatingActionButtonDefaults.elevation(
                defaultElevation = 0.dp, pressedElevation = 0.dp,
                focusedElevation = 0.dp, hoveredElevation = 0.dp),
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer) { Icon(Icons.Default.Edit, label) }
    }
}

@Composable
internal fun PreferenceToggle(style: Int, title: String, summary: String?, checked: Boolean,
                              enabled: Boolean, change: ((Boolean) -> Unit)?) {
    if (style == 1) {
        SuperSwitch(checked = checked, onCheckedChange = change ?: {}, title = title, summary = summary, enabled = enabled)
    } else if (style == MATERIAL_STYLE) {
        val colors = MaterialTheme.colorScheme
        val disabled = colors.onSurface.copy(alpha = 0.38f)
        val dark = colors.surface.luminance() < 0.5f
        val preset = uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig.switchColorPreset
        val track = if (preset != 0) {
            Color(uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig.resolveSwitchColor(colors.primary.toArgb(), dark))
        } else {
            colors.primary.readableOn(colors.surfaceContainer)
        }
        val thumb = if (preset != 0) {
            if (track.luminance() > 0.5f) Color(0xFF111111) else Color.White
        } else {
            colors.onPrimary.readableOn(track)
        }
        // Native preference rows already own click handling and accessibility.
        ListItem(modifier = if (change == null) Modifier else Modifier.toggleable(checked, enabled, Role.Switch, onValueChange = change),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(title, style = MaterialTheme.typography.titleMedium,
                color = if (enabled) colors.onSurface.readableOn(colors.surfaceContainer) else disabled) },
            supportingContent = summary?.let { { Text(it, modifier = Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) colors.onSurfaceVariant.readableOn(colors.surfaceContainer) else disabled) } },
            trailingContent = {
                Switch(checked = checked, enabled = enabled, onCheckedChange = null,
                    colors = SwitchDefaults.colors(checkedTrackColor = track, checkedThumbColor = thumb, checkedIconColor = track),
                    thumbContent = if (checked) { { Icon(Icons.Default.Check, null, Modifier.size(SwitchDefaults.IconSize)) } } else null)
            })
    } else {
        val colors = MaterialTheme.colorScheme
        val disabledInk = colors.onSurface.copy(alpha = 0.38f)
        val preset = uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig.switchColorPreset
        val dark = colors.surface.luminance() < 0.5f
        val switchColors = if (preset != 0) {
            val track = Color(uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig.resolveSwitchColor(colors.primary.toArgb(), dark))
            val thumb = if (track.luminance() > 0.5f) Color(0xFF111111) else Color.White
            SwitchDefaults.colors(checkedTrackColor = track, checkedThumbColor = thumb)
        } else {
            SwitchDefaults.colors()
        }
        ListItem(modifier = if (change == null) Modifier else Modifier.toggleable(checked, enabled, Role.Switch, onValueChange = change),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(title, color = if (enabled) colors.onSurface else disabledInk) },
            supportingContent = summary?.let { { Text(it, color = if (enabled) colors.onSurfaceVariant else disabledInk) } },
            trailingContent = { Switch(checked = checked, enabled = enabled, onCheckedChange = null, colors = switchColors) })
    }
}

@Composable
internal fun ChoiceList(style: Int, labels: List<String>, descriptions: List<String>?, selected: Int, choose: (Int) -> Unit) {
    ChoiceList(style, labels, descriptions, selected, null, inDialog = false, choose = choose)
}

@Composable
private fun ChoiceList(style: Int, labels: List<String>, descriptions: List<String>?, selected: Int,
                       matches: List<Int>?, inDialog: Boolean, choose: (Int) -> Unit) {
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp).selectableGroup()) {
        items(count = matches?.size ?: labels.size, key = { matches?.get(it) ?: it }) { position ->
            val index = matches?.get(position) ?: position
            val label = labels[index]
            val detail = descriptions?.getOrNull(index)
            if (style == 1) {
                val checked = index == selected
                val colors = MiuixTheme.colorScheme
                val background = if (inDialog) colors.background else colors.surfaceContainer
                val primary = remember(colors.primary, background) { colors.primary.readableOn(background) }
                val summary = remember(colors.onSurfaceVariantSummary, background) {
                    colors.onSurfaceVariantSummary.readableOn(background)
                }
                BasicComponent(
                    modifier = Modifier.semantics { role = Role.RadioButton; this.selected = checked },
                    title = label, summary = detail,
                    titleColor = BasicComponentDefaults.titleColor(when {
                        checked -> primary
                        inDialog -> colors.onBackground
                        else -> colors.onSurfaceContainer
                    }),
                    summaryColor = BasicComponentDefaults.summaryColor(summary),
                    endActions = { if (checked) MiIcon(MiuixIcons.Basic.Check, null, tint = primary, modifier = Modifier.size(20.dp)) },
                    onClick = { choose(index) }
                )
            } else if (style == MATERIAL_STYLE) {
                MaterialChoice(label, detail, index == selected, position == 0,
                    position == (matches?.size ?: labels.size) - 1) { choose(index) }
            } else {
                val checked = index == selected
                val colors = MaterialTheme.colorScheme
                val selectedInk = remember(colors.primary, colors.surfaceContainerHigh) {
                    colors.primary.readableOn(colors.surfaceContainerHigh)
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(checked, role = Role.RadioButton,
                    onClick = { choose(index) }).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = checked, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = selectedInk))
                    Column(Modifier.padding(start = 16.dp)) {
                        Text(label, style = MaterialTheme.typography.bodyLarge, color = if (checked) selectedInk else colors.onSurface,
                            fontWeight = if (checked) FontWeight.Medium else FontWeight.Normal)
                        if (!detail.isNullOrEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun MaterialChoice(label: String, detail: String?, checked: Boolean, first: Boolean,
                           last: Boolean, choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val edge = MaterialExpressiveTokens.GROUP_EDGE.dp
    val join = MaterialExpressiveTokens.GROUP_JOIN.dp
    val top = if (first) edge else join
    val bottom = if (last) edge else join
    val shape = RoundedCornerShape(top, top, bottom, bottom)
    val fill by animateColorAsState(if (checked) colors.secondaryContainer else colors.surfaceContainerLow,
        MaterialExpressiveTokens.effects(), label = "Choice selection")
    val title = if (checked) colors.onSecondaryContainer else colors.onSurface
    Row(Modifier.fillMaxWidth().padding(bottom = if (last) 0.dp else 2.dp).clip(shape).background(fill)
        .selectable(checked, role = Role.RadioButton, onClick = choose).heightIn(min = 56.dp)
        .padding(horizontal = MaterialExpressiveTokens.GUTTER.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = checked, onClick = null, colors = RadioButtonDefaults.colors(
            selectedColor = colors.primary.readableOn(fill), unselectedColor = colors.onSurfaceVariant.readableOn(fill)))
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(label, style = if (checked) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                color = title.readableOn(fill))
            if (!detail.isNullOrEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant.readableOn(fill))
        }
    }
}

@Composable
private fun MiuixSheetNavigationBar(surface: Color) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    // Choose the stronger black/white contrast on the actual sheet surface.
    val darkIcons = surface.luminance() > 0.179f
    DisposableEffect(window, darkIcons) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val previous = controller.isAppearanceLightNavigationBars
        controller.isAppearanceLightNavigationBars = darkIcons
        onDispose { controller.isAppearanceLightNavigationBars = previous }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Choices(style: Int, sheet: Boolean, title: String, cancel: String, labels: List<String>,
                     descriptions: List<String>?, selected: Int, dismiss: () -> Unit, searchHint: String, choose: (Int) -> Unit) {
    var visible by remember { mutableStateOf(true) }
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    var completed by remember { mutableStateOf(false) }
    val materialSheet = style == MATERIAL_STYLE && sheet
    val sheetState = if (materialSheet) rememberModalBottomSheetState() else null
    fun closeAfterAnimation(action: () -> Unit) {
        if (!visible || completed) return
        pending = action
        visible = false
    }
    val finish: () -> Unit = {
        val action = pending
        pending = null
        if (action != null) completed = true
        action?.invoke()
    }
    val requestDismiss = { closeAfterAnimation(dismiss) }
    val select: (Int) -> Unit = if (style == 1 || materialSheet) {
        { index -> closeAfterAnimation { choose(index) } }
    } else choose
    val sheetDismiss: () -> Unit = {
        requestDismiss()
        // Gesture/scrim/back dismissal can already have hidden the sheet,
        // including while interrupting our programmatic hide.
        if (sheetState?.isVisible == false) finish()
    }
    LaunchedEffect(visible, sheetState) {
        if (!visible && !completed && sheetState != null) {
            try {
                sheetState.hide()
            } catch (cancelled: CancellationException) {
                // A gesture can interrupt hide. Keep the host and discard the
                // pending selection so a cancelled animation cannot apply it.
                if (!completed) {
                    pending = null
                    visible = true
                }
                throw cancelled
            }
            if (!sheetState.isVisible) finish()
        }
    }
    val choices: @Composable () -> Unit = {
        if (labels.size < 8) ChoiceList(style, labels, descriptions, selected, null, !sheet, select)
        else Column {
            var query by remember { mutableStateOf("") }
            StyleSearch(style, query, searchHint) { query = it }
            if (style == MATERIAL_STYLE) Spacer(Modifier.height(12.dp))
            val term = remember(query) { query.trim() }
            val matches = remember(term, labels) {
                if (term.isEmpty()) null else labels.indices.filter { labels[it].contains(term, ignoreCase = true) }
            }
            ChoiceList(style, labels, descriptions, selected, matches, !sheet, select)
        }
    }
    if (style == 1) {
        if (sheet) WindowBottomSheet(show = visible, title = title, backgroundColor = MiuixTheme.colorScheme.surfaceContainer,
            onDismissRequest = requestDismiss, onDismissFinished = finish) {
            MiuixSheetNavigationBar(MiuixTheme.colorScheme.surfaceContainer)
            // WindowBottomSheet applies imePadding only. Reserve the action before measuring the list.
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
                Box(Modifier.weight(1f, fill = false)) { choices() }
                MiButton(text = cancel, modifier = Modifier.fillMaxWidth().padding(top = 12.dp), onClick = requestDismiss)
            }
        } else WindowDialog(show = visible, title = title, onDismissRequest = requestDismiss, onDismissFinished = finish) {
            Column { choices(); MiButton(text = cancel, modifier = Modifier.fillMaxWidth(), onClick = requestDismiss) }
        }
    } else if (style == MATERIAL_STYLE) {
        val colors = MaterialTheme.colorScheme
        val surface = colors.surfaceContainerHigh
        val heading: @Composable () -> Unit = {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall,
                color = colors.onSurface.readableOn(surface))
        }
        val cancelAction: @Composable () -> Unit = {
            TextButton(onClick = if (materialSheet) requestDismiss else dismiss,
                modifier = Modifier.heightIn(min = MaterialExpressiveTokens.TOUCH.dp)) {
                Text(cancel, style = MaterialTheme.typography.labelLarge, color = colors.primary.readableOn(surface))
            }
        }
        if (sheet) {
            val radius = MaterialExpressiveTokens.EXTRA_LARGE.dp
            ModalBottomSheet(onDismissRequest = sheetDismiss, sheetState = requireNotNull(sheetState),
                containerColor = surface, tonalElevation = 0.dp,
                shape = RoundedCornerShape(topStart = radius, topEnd = radius)) {
                Box(Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp)) { heading() }
                Box(Modifier.weight(1f, fill = false).fillMaxWidth().padding(horizontal = MaterialExpressiveTokens.GUTTER.dp)) {
                    choices()
                }
                val navDensity = androidx.compose.ui.platform.LocalDensity.current
                val navBottom = androidx.compose.foundation.layout.WindowInsets.navigationBars.getBottom(navDensity)
                val navFallbackDp = if (navBottom > 0) 0.dp else with(navDensity) {
                    val view = androidx.compose.ui.platform.LocalView.current
                    val rootBottom = androidx.core.view.ViewCompat.getRootWindowInsets(view)
                        ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
                    val raw = if (rootBottom > 0) rootBottom else org.telegram.messenger.AndroidUtilities.navigationBarHeight
                    maxOf(0, raw).toDp()
                }
                Box(Modifier.align(Alignment.End).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp).padding(bottom = navFallbackDp + 4.dp)) { cancelAction() }
            }
        } else {
            AlertDialog(onDismissRequest = dismiss, title = heading, text = choices,
                shape = MaterialTheme.shapes.extraLarge, containerColor = surface, tonalElevation = 0.dp,
                confirmButton = cancelAction)
        }
    } else if (sheet) {
        ModalBottomSheet(onDismissRequest = dismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp, shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
            Text(title, Modifier.padding(start = 24.dp, bottom = 12.dp), style = MaterialTheme.typography.titleLarge)
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { choices() }
            TextButton(onClick = dismiss, modifier = Modifier.align(Alignment.End).padding(12.dp)) { Text(cancel) }
        }
    } else {
        AlertDialog(onDismissRequest = dismiss, title = { Text(title, style = MaterialTheme.typography.titleLarge) }, text = choices,
            shape = MaterialTheme.shapes.extraLarge, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 0.dp,
            confirmButton = { TextButton(onClick = dismiss) { Text(cancel) } })
    }
}
