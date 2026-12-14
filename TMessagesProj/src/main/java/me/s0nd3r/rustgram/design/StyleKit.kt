package me.s0nd3r.rustgram.design

import android.content.Context
import android.os.Build
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Card as MiCard
import top.yukonga.miuix.kmp.basic.NavigationBar as MiNavigationBar
import top.yukonga.miuix.kmp.basic.Icon as MiIcon
import top.yukonga.miuix.kmp.basic.Text as MiText
import top.yukonga.miuix.kmp.basic.TextButton as MiButton
import top.yukonga.miuix.kmp.basic.TextField as MiTextField
import top.yukonga.miuix.kmp.extra.SuperCheckbox
import top.yukonga.miuix.kmp.extra.SuperSwitch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme as miDark
import top.yukonga.miuix.kmp.theme.lightColorScheme as miLight
import top.yukonga.miuix.kmp.extra.WindowBottomSheet
import top.yukonga.miuix.kmp.extra.WindowDialog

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
        primary = Color(0xff9ccaff), onPrimary = Color(0xff003258),
        primaryContainer = Color(0xff104974), onPrimaryContainer = Color(0xffd1e5ff),
        secondary = Color(0xffb7c8dc), secondaryContainer = Color(0xff38495b),
        onSecondaryContainer = Color(0xffd4e4f9), tertiary = Color(0xff82d5c4),
        surface = Color(0xff101418), onSurface = Color(0xffe0e3e9),
        surfaceContainer = Color(0xff1c2025), surfaceContainerHigh = Color(0xff262b30),
        surfaceContainerHighest = Color(0xff31363b), onSurfaceVariant = Color(0xffc1c7d0)
    ) else lightColorScheme(
        primary = Color(0xff166399), onPrimary = Color.White,
        primaryContainer = Color(0xffd0e5ff), onPrimaryContainer = Color(0xff063459),
        secondary = Color(0xff506174), secondaryContainer = Color(0xffd5e4f7),
        onSecondaryContainer = Color(0xff132f47), tertiary = Color(0xff126b60),
        surface = Color(0xfff8f9ff), onSurface = Color(0xff181c20),
        surfaceContainer = Color(0xffeceef5), surfaceContainerHigh = Color(0xffe5e9f0),
        surfaceContainerHighest = Color(0xffdfe3eb), onSurfaceVariant = Color(0xff414850)
    )
}

private val rustType = Typography(
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.25.sp)
)
private val rustShapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp), extraLarge = RoundedCornerShape(28.dp))

@Composable
internal fun DesignTheme(style: Int, dark: Boolean, colors: ColorScheme?, accent: Color? = null,
                         surface: Color? = null, content: @Composable () -> Unit) {
    if (style == 1) {
        val base = remember(dark, accent, surface) {
            val defaults = if (dark) miDark() else miLight()
            defaults.copy(primary = accent ?: defaults.primary, surfaceContainer = surface ?: defaults.surfaceContainer)
        }
        MiuixTheme(colors = base, content = content)
    } else {
        MaterialTheme(colorScheme = requireNotNull(colors), typography = rustType, shapes = rustShapes, content = content)
    }
}

internal data class Destination(val label: String, val icon: ImageVector)

@Composable
internal fun DestinationBar(style: Int, entries: List<Destination>, selected: Int, badges: Map<Int, String>,
                            click: (Int) -> Unit, hold: (Int) -> Unit, menuLabel: String? = null) {
    if (style == 1) {
        val colors = MiuixTheme.colorScheme
        MiNavigationBar(modifier = Modifier.fillMaxSize(), defaultWindowInsetsPadding = false, color = colors.surfaceContainer) {
            entries.forEachIndexed { index, item ->
                val tint by animateColorAsState(if (selected == index) colors.primary else colors.onSurfaceSecondary)
                Column(Modifier.weight(1f).fillMaxHeight().semantics { this.selected = selected == index }.combinedClickable(role = Role.Tab,
                    onLongClick = { hold(index) }, onClick = { click(index) }),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Box {
                        MiIcon(imageVector = item.icon, contentDescription = item.label, tint = tint, modifier = Modifier.size(26.dp))
                        badges[index]?.let { label ->
                            MiText(label, Modifier.align(Alignment.TopEnd).offset(10.dp, (-4).dp)
                                .background(Color(0xffe43b37), CircleShape).padding(horizontal = 5.dp),
                                color = Color.White, fontSize = 10.sp, maxLines = 1)
                        }
                    }
                    MiText(item.label, color = tint, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    } else {
        val useDrawer = menuLabel != null && (entries.size > 5 || LocalConfiguration.current.screenWidthDp >= 600)
        var drawer by remember { mutableStateOf(false) }
        if (drawer && useDrawer) {
            Dialog(onDismissRequest = { drawer = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                val state = rememberDrawerState(DrawerValue.Open)
                LaunchedEffect(state.currentValue) { if (state.isClosed) drawer = false }
                ModalNavigationDrawer(drawerState = state, drawerContent = {
                    ModalDrawerSheet {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                            Text("RustGram", Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
                            entries.forEachIndexed { i, entry ->
                                NavigationDrawerItem(label = { Text(entry.label) }, icon = { Icon(entry.icon, null) },
                                    selected = i == selected, badge = { badges[i]?.let { Text(it) } },
                                    onClick = { drawer = false; click(i) })
                            }
                        }
                    }
                }) { Spacer(Modifier.fillMaxSize()) }
            }
        }
        NavigationBar(Modifier.fillMaxSize(), windowInsets = WindowInsets(0, 0, 0, 0)) {
            if (useDrawer) IconButton(onClick = { drawer = true }) { Icon(Icons.Default.Menu, menuLabel) }
            entries.forEachIndexed { index, item ->
                NavigationBarItem(selected = selected == index, onClick = { click(index) },
                    modifier = Modifier.semantics { onLongClick { hold(index); true } }
                        .pointerInput(index) { detectTapGestures(onLongPress = { hold(index) }, onTap = { click(index) }) },
                    icon = {
                        BadgedBox(badge = { badges[index]?.let { Badge { Text(it) } } }) {
                            Icon(item.icon, contentDescription = if (entries.size > 5 && selected != index) item.label else null)
                        }
                    }, label = { Text(item.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    alwaysShowLabel = entries.size <= 5)
            }
        }
    }
}

@Composable
internal fun StyleSearch(style: Int, value: String, hint: String, change: (String) -> Unit) {
    if (style == 1) {
        MiTextField(value = value, onValueChange = change, label = hint, singleLine = true,
            textStyle = MiuixTheme.textStyles.main.copy(color = MiuixTheme.colorScheme.onSurface),
            modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp)
    } else {
        TextField(value = value, onValueChange = change, singleLine = true, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(hint) }, leadingIcon = { Icon(Icons.Default.Search, null) }, shape = CircleShape,
            colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent))
    }
}

@Composable
internal fun ComposeAction(style: Int, label: String, click: () -> Unit) {
    if (style == 1) {
        MiCard(modifier = Modifier.size(56.dp), cornerRadius = 28.dp, onClick = click, showIndication = true) {
            Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
                MiIcon(Icons.Default.Add, label, tint = Color.White, modifier = Modifier.size(28.dp))
            }
        }
    } else {
        FloatingActionButton(onClick = click) { Icon(Icons.Default.Edit, label) }
    }
}

@Composable
internal fun PreferenceToggle(style: Int, title: String, summary: String?, checked: Boolean,
                              enabled: Boolean, change: ((Boolean) -> Unit)?) {
    if (style == 1) {
        SuperSwitch(checked = checked, onCheckedChange = change ?: {}, title = title, summary = summary, enabled = enabled)
    } else {
        val disabledInk = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        ListItem(modifier = if (change == null) Modifier else Modifier.toggleable(checked, enabled, Role.Switch, onValueChange = change),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(title, color = if (enabled) MaterialTheme.colorScheme.onSurface else disabledInk) },
            supportingContent = summary?.let { { Text(it, color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else disabledInk) } },
            trailingContent = { Switch(checked = checked, enabled = enabled, onCheckedChange = null) })
    }
}

@Composable
internal fun ChoiceList(style: Int, labels: List<String>, descriptions: List<String>?, selected: Int, choose: (Int) -> Unit) {
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
        itemsIndexed(labels, key = { index, _ -> index }) { index, label ->
            val detail = descriptions?.getOrNull(index)
            if (style == 1) {
                SuperCheckbox(title = label, summary = detail, checked = index == selected, onCheckedChange = { choose(index) })
            } else {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(index == selected, role = Role.RadioButton,
                    onClick = { choose(index) }).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = index == selected, onClick = null)
                    Column(Modifier.padding(start = 16.dp)) {
                        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                        if (!detail.isNullOrEmpty()) Text(detail, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Choices(style: Int, sheet: Boolean, title: String, cancel: String, labels: List<String>,
                     descriptions: List<String>?, selected: Int, dismiss: () -> Unit, searchHint: String, choose: (Int) -> Unit) {
    val choices: @Composable () -> Unit = {
        if (labels.size < 8) ChoiceList(style, labels, descriptions, selected, choose)
        else Column {
            var query by remember { mutableStateOf("") }
            StyleSearch(style, query, searchHint) { query = it }
            val matches = remember(query, labels) { labels.indices.filter { labels[it].contains(query.trim(), true) } }
            ChoiceList(style, matches.map(labels::get), descriptions?.let { notes -> matches.map { notes.getOrNull(it).orEmpty() } },
                matches.indexOf(selected)) { choose(matches[it]) }
        }
    }
    if (style == 1) {
        if (sheet) WindowBottomSheet(show = true, title = title, onDismissRequest = dismiss) {
            MiCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) { choices() }
            MiButton(text = cancel, modifier = Modifier.fillMaxWidth().padding(top = 12.dp), onClick = dismiss)
        } else WindowDialog(show = true, title = title, onDismissRequest = dismiss) {
            Column { choices(); MiButton(text = cancel, modifier = Modifier.fillMaxWidth(), onClick = dismiss) }
        }
    } else if (sheet) {
        ModalBottomSheet(onDismissRequest = dismiss) {
            Text(title, Modifier.padding(start = 24.dp, bottom = 12.dp), style = MaterialTheme.typography.titleLarge)
            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { choices() }
            TextButton(onClick = dismiss, modifier = Modifier.align(Alignment.End).padding(12.dp)) { Text(cancel) }
        }
    } else {
        AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = choices,
            confirmButton = { TextButton(onClick = dismiss) { Text(cancel) } })
    }
}
