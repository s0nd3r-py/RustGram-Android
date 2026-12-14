package me.s0nd3r.rustgram.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val scenarios = listOf("Chats", "Conversation", "Profile", "Contacts", "Search", "Settings")

@Composable
fun StylePreviewContent(style: Int, dark: Boolean, screen: Int) {
    val colors = materialColors(LocalContext.current, dark, dynamic = false)
    DesignTheme(style, dark, colors) {
        val background = if (style == 1) MiuixTheme.colorScheme.surfaceContainer else colors.surface
        val ink = if (style == 1) MiuixTheme.colorScheme.onSurfaceSecondary else colors.onSurfaceVariant
        Column(Modifier.fillMaxSize().background(background).safeDrawingPadding().imePadding()) {
            BasicText("UI component fixture · ${scenarios[screen]}", Modifier.padding(20.dp),
                style = TextStyle(color = ink, fontSize = 14.sp))
            var selected by remember(screen) { mutableIntStateOf(0) }
            var enabled by remember(screen) { mutableStateOf(true) }
            when (screen) {
                0 -> {
                    ChoiceList(style, listOf("Mina", "Saturday walking group", "Saved messages"),
                        listOf("Thanks!", "Meet at the west entrance after the morning train arrives.", "Packing list"),
                        selected) { selected = it }
                    Spacer(Modifier.weight(1f))
                    var tab by remember { mutableIntStateOf(0) }
                    Box(Modifier.fillMaxWidth().height(80.dp)) {
                        DestinationBar(style, listOf(Destination("Chats", Icons.Default.ChatBubble),
                            Destination("Contacts", Icons.Default.People), Destination("Settings", Icons.Default.Settings)),
                            tab, mapOf(0 to "12"), click = { tab = it }, hold = {})
                    }
                }
                1 -> {
                    PreferenceToggle(style, "Notifications", "Saturday walking group", enabled, true) { enabled = it }
                    var draft by remember { mutableStateOf("See you at the station!") }
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        StyleSearch(style, draft, "Message") { draft = it }
                        ComposeAction(style, "Send") { draft = "" }
                    }
                }
                2 -> {
                    PreferenceToggle(style, "Show birthday", "Visible to your contacts", enabled, true) { enabled = it }
                    ChoiceList(style, listOf("Everyone", "My contacts", "Nobody"),
                        listOf("Public profile photo", "Only people in your address book", "Private photo"),
                        selected) { selected = it }
                }
                3 -> {
                    var query by remember { mutableStateOf("") }
                    Box(Modifier.padding(16.dp)) { StyleSearch(style, query, "Find a contact") { query = it } }
                    val contacts = listOf("Jo", "Mina Chen", "Alexandra Fernández López")
                    val matches = contacts.filter { it.contains(query, ignoreCase = true) }
                    ChoiceList(style, matches, null, matches.indexOf(contacts[selected])) {
                        selected = contacts.indexOf(matches[it])
                    }
                }
                4 -> {
                    var query by remember { mutableStateOf("station") }
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        StyleSearch(style, query, "Search messages") { query = it }
                        ComposeAction(style, "Clear search") { query = "" }
                    }
                    ChoiceList(style, listOf("All chats", "Current conversation"), null, selected) { selected = it }
                }
                5 -> {
                    var previews by remember { mutableStateOf(false) }
                    PreferenceToggle(style, "Notifications", null, enabled, true) { enabled = it }
                    PreferenceToggle(style, "Message previews", "Include message text on the lock screen",
                        previews, enabled) { previews = it }
                    PreferenceToggle(style, "Vibration", "Unavailable on this device", false, false) {}
                }
                else -> error("Unknown fixture $screen")
            }
        }
    }
}
