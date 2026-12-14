package me.s0nd3r.rustgram.design

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

@Composable
internal fun MaterialDestinationBar(entries: List<Destination>, selected: Int, badges: Map<Int, String>,
                                    widths: List<Int>, labels: Boolean, click: (Int) -> Unit) {
    // MainTabsLayout places its slots from the physical left, even in RTL locales.
    val direction = LocalLayoutDirection.current
    NavigationBar(Modifier.fillMaxSize().clip(CircleShape), windowInsets = WindowInsets(0, 0, 0, 0)) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(Modifier.fillMaxSize().padding(horizontal = 4.dp)) {
                entries.forEachIndexed { index, entry ->
                    // NavigationBarItem adds equal weight internally. Give each one its measured slot.
                    Row(Modifier.weight(widths.getOrNull(index)?.coerceAtLeast(1)?.toFloat() ?: 1f)) {
                        CompositionLocalProvider(LocalLayoutDirection provides direction) {
                            NavigationBarItem(selected = selected == index, onClick = { click(index) },
                                icon = {
                                    BadgedBox(badge = {
                                        badges[index]?.let { Badge { Text(it, maxLines = 1) } }
                                    }) { Icon(entry.icon, if (labels) null else entry.label) }
                                },
                                label = if (labels) ({
                                    Text(entry.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }) else null)
                        }
                    }
                }
            }
        }
    }
}
