package me.s0nd3r.rustgram.design

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.basic.Card as MiCard
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text as MiText

private val scenarios = listOf("Chats", "Conversation", "Profile", "Contacts", "Search", "Settings")
private val tabs = listOf(Destination("Chats", DestinationChatIcon),
    Destination("Contacts", DestinationContactsIcon), Destination("Settings", Icons.Default.Settings))
private val tabScreens = listOf(0, 3, 5)

private data class Palette(val page: Color, val card: Color, val text: Color, val muted: Color,
                           val accent: Color, val contrast: Color, val bubble: Color)

@Composable
fun StylePreviewContent(initialStyle: Int, initialDark: Boolean, initialScreen: Int,
                        initialDynamic: Boolean, capture: Boolean, systemBars: @Composable (Boolean) -> Unit) {
    var style by rememberSaveable { mutableIntStateOf(initialStyle) }
    var dark by rememberSaveable { mutableStateOf(initialDark) }
    var dynamic by rememberSaveable { mutableStateOf(initialDynamic && Build.VERSION.SDK_INT >= 31) }
    var screen by rememberSaveable { mutableIntStateOf(initialScreen) }
    var person by rememberSaveable { mutableIntStateOf(0) }
    var origin by rememberSaveable { mutableIntStateOf(0) }
    var draft by rememberSaveable { mutableStateOf("") }
    var sent by rememberSaveable { mutableStateOf(listOf<String>()) }
    var miuixPreset by rememberSaveable { mutableStateOf("") }
    var materialPreset by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    fun navigate(next: Int) {
        focus.clearFocus()
        origin = if (next == 1 && screen != 1) screen else 0
        screen = next
    }
    BackHandler(screen != 0) { navigate(origin) }
    systemBars(dark)
    val context = LocalContext.current
    val preset = if (style == 1) miuixPreset else materialPreset
    val roles = remember(style, preset, dark) { StylePalettes.find(style, preset)?.colors(dark) }
    val colors = remember(context, dark, dynamic, roles) {
        if (style == 3 && roles != null) materialPalette(roles, dark) else materialColors(context, dark, dynamic)
    }
    val miuix = remember(roles, dark) { if (style == 1 && roles != null) miuixPalette(roles, dark) else null }
    DesignTheme(style, dark, colors, miuix = miuix) {
        val p = if (style == 1) with(MiuixTheme.colorScheme) {
            Palette(surface, surfaceContainer, onSurfaceContainer, onSurfaceSecondary.readableOn(surfaceContainer),
                primary, onPrimary, lerp(surfaceContainer, primary, .18f))
        } else with(colors) {
            Palette(surface, surfaceContainerLow, onSurface, onSurfaceVariant, primary, onPrimary, primaryContainer)
        }
        val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        Column(Modifier.fillMaxSize().background(p.page).safeDrawingPadding().imePadding()) {
            if (!capture && !keyboard) {
                PreviewControls(p, style, dynamic, dark, screen, preset, ::navigate, { dark = !dark }, {
                    if (style == 1) miuixPreset = it else materialPreset = it
                }) {
                    style = if (it == 2) 1 else 3
                    dynamic = it == 1
                }
            }
            if (!keyboard) Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (screen != 0) IconButton(onClick = { navigate(origin) }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = p.text)
                } else Spacer(Modifier.width(10.dp))
                if (screen == 1) Avatar(p, person, small = true)
                Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                    Text(if (screen == 1) people[person].name else scenarios[screen], color = p.text,
                        fontSize = if (screen == 1) 18.sp else if (style == 1) 29.sp else 24.sp,
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (screen == 1) Text(people[person].status, color = p.muted, fontSize = 13.sp)
                }
                if (screen == 0) IconButton(onClick = { navigate(4) }) {
                    Icon(Icons.Default.Search, "Search messages", tint = p.text)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (screen) {
                    0, 3, 4 -> Directory(p, style, screen, { navigate(3) }) {
                        if (person != it) { draft = ""; sent = emptyList() }
                        person = it
                        navigate(1)
                    }
                    1 -> Conversation(p, person, draft, { draft = it }, sent) {
                        sent = (sent + draft.trim()).takeLast(30)
                        draft = ""
                    }
                    else -> Preferences(p, style, screen) { navigate(2) }
                }
            }
            val tab = tabScreens.indexOf(screen)
            if (tab >= 0 && !keyboard) {
                if (style == 1) Box(Modifier.fillMaxWidth().padding(horizontal = MiuixTokens.GLASS_BAR_GUTTER.dp)
                    .padding(bottom = MiuixTokens.GLASS_BAR_BOTTOM.dp)) {
                    MiuixDestinationBar(tabs, tab, mapOf(0 to "5"), { navigate(tabScreens[it]) }, {})
                } else Box(Modifier.fillMaxWidth().height(72.dp).padding(6.dp)) {
                    MaterialDestinationBar(tabs, tab, mapOf(0 to "5"), emptyList(), true) { navigate(tabScreens[it]) }
                }
            }
        }
    }
}

@Composable
private fun PreviewControls(p: Palette, style: Int, dynamic: Boolean, dark: Boolean, screen: Int,
                             preset: String, navigate: (Int) -> Unit, toggle: () -> Unit,
                             palette: (String) -> Unit, choose: (Int) -> Unit) {
    var menu by remember { mutableIntStateOf(0) }
    val theme = if (style == 1) 2 else if (dynamic) 1 else 0
    Row(Modifier.fillMaxWidth().background(p.card).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        listOf(listOf("Material Mint", "Material Auto", "MIUIX")[theme], if (dark) "Dark" else "Light",
            scenarios[screen], StylePalettes.find(style, preset)?.name ?: "Auto colors").forEachIndexed { i, label ->
            Row(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clickable(role = Role.Button,
                onClickLabel = listOf("Choose style", "Switch appearance", "Choose screen", "Choose colors")[i]) {
                if (i == 1) toggle() else menu = i + 1
            }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, color = p.accent.readableOn(p.card), fontWeight = FontWeight.Medium, fontSize = 14.sp)
                if (i != 1) Icon(Icons.Default.ArrowDropDown, null, tint = p.muted, modifier = Modifier.size(18.dp))
            }
        }
    }
    if (menu != 0) {
        if (menu == 4) {
            val presets = StylePalettes.forStyle(style)
            Choices(style, false, "Colors", "Cancel", listOf("Auto") + presets.map { it.name }, null,
                presets.indexOfFirst { it.id == preset } + 1, { menu = 0 }, "Search") {
                palette(if (it == 0) "" else presets[it - 1].id)
                menu = 0
            }
            return
        }
        val styles = menu == 1
        val labels = if (Build.VERSION.SDK_INT >= 31) listOf("Material Mint", "Material Auto · Dynamic Color", "MIUIX")
            else listOf("Material Mint", "MIUIX")
        Choices(style, false, if (styles) "Preview style" else "Preview screen", "Cancel",
            if (styles) labels else scenarios, null, if (styles) theme.coerceAtMost(labels.lastIndex) else screen,
            { menu = 0 }, "Search") {
            menu = 0
            if (styles) choose(if (it == labels.lastIndex) 2 else it) else navigate(it)
        }
    }
}

private data class Person(val name: String, val status: String, val message: String, val time: String, val unread: Int = 0)
private val people = listOf(
    Person("Mina Chen", "online", "See you at the station!", "10:42", 2),
    Person("Saturday walks", "18 members", "Jo: I’ll bring the trail map.", "10:16", 3),
    Person("Alex López", "last seen 8 minutes ago", "The photos turned out great!", "09:51"),
    Person("Jo Watkins", "online", "Do you still have my blue book?", "09:12"),
    Person("Noah Shah", "last seen recently", "Let’s try that café by the station.", "Mon"),
    Person("Yuna Park", "last seen yesterday", "Thanks for the playlist!", "Sun"),
    Person("Eva Costa", "last seen recently", "I’ll send you the address.", "Fri"),
    Person("Leo Evans", "last seen on Monday", "How was the trip?", "Thu")
)

@Composable
private fun Avatar(p: Palette, index: Int, small: Boolean = false) {
    val bg = lerp(p.card, p.accent, listOf(.85f, .28f, .55f, .16f)[index % 4])
    Box(Modifier.size(if (small) 40.dp else 52.dp).background(bg, CircleShape).clearAndSetSemantics {},
        contentAlignment = Alignment.Center) {
        if (index == 1) Icon(DestinationContactsIcon, null, tint = p.text.readableOn(bg))
        else Text(people[index].name.split(' ').joinToString("") { it.take(1) }, color = p.text.readableOn(bg),
            fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Directory(p: Palette, style: Int, screen: Int, compose: () -> Unit, open: (Int) -> Unit) {
    val contacts = screen == 3
    var query by rememberSaveable(screen) { mutableStateOf(if (screen == 4) "station" else "") }
    val matches = people.indices.filter {
        (!contacts || it != 1) && (people[it].name.contains(query, true) || !contacts && people[it].message.contains(query, true))
    }
    Box(Modifier.fillMaxSize()) {
        Column {
            if (screen != 0) Box(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                StyleSearch(style, query, if (contacts) "Find a contact" else "Search messages") { query = it }
            }
            LazyColumn(Modifier.padding(horizontal = if (style == 1) MiuixTokens.GUTTER.dp else 0.dp)
                .clip(RoundedCornerShape(if (style == 1) MiuixTokens.CARD.dp else 0.dp)),
                contentPadding = PaddingValues(bottom = 88.dp)) {
                if (matches.isEmpty()) item { Text("No results", Modifier.padding(22.dp), color = p.muted) }
                items(if (contacts) matches.sortedBy { people[it].name } else matches, key = { it }) { index ->
                    val item = people[index]
                    Row(Modifier.fillMaxWidth().background(p.card).clickable { open(index) }
                        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Avatar(p, index)
                        Column(Modifier.weight(1f)) {
                            Text(item.name, color = p.text, fontSize = 17.sp, fontWeight = FontWeight.Medium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (contacts) item.status else item.message, color = if (contacts && item.status == "online")
                                p.accent.readableOn(p.card) else p.muted, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (!contacts) Column(horizontalAlignment = Alignment.End) {
                            Text(item.time, color = p.muted, fontSize = 12.sp)
                            if (item.unread > 0) Text("${item.unread}", Modifier.background(p.accent, CircleShape)
                                .padding(horizontal = 8.dp, vertical = 2.dp).semantics { contentDescription = "${item.unread} unread" },
                                color = p.contrast, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
        if (screen == 0) Box(Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
            ComposeAction(style, "New message", compose)
        }
    }
}

@Composable
private fun Conversation(p: Palette, person: Int, draft: String, update: (String) -> Unit,
                         sent: List<String>, send: () -> Unit) {
    val history = listOf(
        "Are we still on for Saturday?" to false,
        "Yes! The first train leaves at 9:15." to true,
        "Great, I’ll pick up coffee on the way." to false,
        "Thanks! I’ll be at the west entrance by nine." to true,
        people[person].message to false
    ) + sent.map { it to true }
    Column(Modifier.fillMaxSize().background(lerp(p.page, p.accent, .07f))) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true,
            contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom)) {
            items(history.size) { position ->
                val index = history.lastIndex - position
                val (message, out) = history[index]
                val bg = if (out) p.bubble else p.card
                val tail = 5.dp
                val radius = 19.dp
                Box(Modifier.fillMaxWidth(), contentAlignment = if (out) Alignment.CenterEnd else Alignment.CenterStart) {
                    Column(Modifier.fillMaxWidth(.82f).wrapContentWidth(if (out) Alignment.End else Alignment.Start)
                        .background(bg, RoundedCornerShape(radius, radius, if (out) tail else radius, if (out) radius else tail))
                        .padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Text(message, color = p.text.readableOn(bg), fontSize = 16.sp, lineHeight = 21.sp)
                        val time = listOf("09:01", "09:02", "09:04", "09:06", people[person].time).getOrNull(index) ?: "Now"
                        Text(if (out) "$time  ✓✓" else time, Modifier.align(Alignment.End), fontSize = 11.sp,
                            color = p.muted.readableOn(bg))
                    }
                }
            }
            item {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(if (person < 4) "Today" else people[person].time, Modifier.background(p.card, CircleShape)
                        .padding(horizontal = 14.dp, vertical = 5.dp), color = p.muted, fontSize = 13.sp)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicTextField(value = draft, onValueChange = { update(it.take(1024)) }, maxLines = 2,
                modifier = Modifier.weight(1f).background(p.card, RoundedCornerShape(24.dp))
                    .semantics { contentDescription = "Message" }.padding(horizontal = 18.dp, vertical = 14.dp),
                textStyle = TextStyle(color = p.text, fontSize = 16.sp), cursorBrush = SolidColor(p.accent),
                decorationBox = { field ->
                    Box {
                        if (draft.isEmpty()) Text("Message", color = p.muted, fontSize = 16.sp)
                        field()
                    }
                })
            IconButton(onClick = send, enabled = draft.isNotBlank(), modifier = Modifier.background(p.accent, CircleShape)) {
                Icon(Icons.AutoMirrored.Filled.Send, "Send message", tint = p.contrast)
            }
        }
    }
}

@Composable
private fun Preferences(p: Palette, style: Int, screen: Int, profile: () -> Unit) {
    var birthday by rememberSaveable { mutableStateOf(true) }
    var selected by rememberSaveable { mutableIntStateOf(1) }
    var enabled by rememberSaveable { mutableStateOf(true) }
    var previews by rememberSaveable { mutableStateOf(false) }
    val content: @Composable ColumnScope.() -> Unit = {
        Row(Modifier.fillMaxWidth().clickable(enabled = screen == 5, onClick = profile).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Avatar(p, 7)
            Column {
                Text("Leo Evans", color = p.text, fontSize = 19.sp, fontWeight = FontWeight.Medium)
                Text("@leoevans", color = p.muted)
            }
        }
        if (screen == 2) {
            PreferenceToggle(style, "Show birthday", "Visible to your contacts", birthday, true) { birthday = it }
            Text("Who can see your profile photo?", Modifier.padding(16.dp), color = p.accent.readableOn(p.card))
            ChoiceList(style, listOf("Everyone", "My contacts", "Nobody"), null, selected) { selected = it }
        } else {
            PreferenceToggle(style, "Notifications", null, enabled, true) { enabled = it }
            PreferenceToggle(style, "Message previews", "Include message text on the lock screen", previews, enabled) { previews = it }
            PreferenceToggle(style, "Vibration", "Unavailable on this device", false, false) {}
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        if (style == 1) {
            SmallTitle(if (screen == 2) "Privacy" else "General")
            MiCard(Modifier.fillMaxWidth().padding(horizontal = MiuixTokens.GUTTER.dp), content = content)
        } else {
            Text(if (screen == 2) "Privacy" else "General", Modifier.padding(horizontal = 28.dp, vertical = 8.dp),
                style = MaterialTheme.typography.titleSmall, color = p.accent)
            Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp), color = p.card,
                shape = RoundedCornerShape(MaterialExpressiveTokens.GROUP_EDGE.dp)) {
                Column(content = content)
            }
        }
    }
}
