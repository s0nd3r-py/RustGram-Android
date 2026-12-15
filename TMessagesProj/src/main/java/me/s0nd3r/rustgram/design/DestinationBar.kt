package me.s0nd3r.rustgram.design

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

@Composable
internal fun MaterialDestinationBar(entries: List<Destination>, selected: Int, badges: Map<Int, String>,
                                    widths: List<Int>, labels: Boolean, click: (Int) -> Unit) {
    // MainTabsLayout places its slots from the physical left, even in RTL locales.
    val direction = LocalLayoutDirection.current
    val scheme = MaterialTheme.colorScheme
    val surface = scheme.surfaceContainer
    val itemColors = NavigationBarItemDefaults.colors(
        selectedIconColor = scheme.onSecondaryContainer.readableOn(scheme.secondaryContainer),
        indicatorColor = scheme.secondaryContainer,
        selectedTextColor = scheme.onSurface.readableOn(surface),
        unselectedIconColor = scheme.onSurfaceVariant.readableOn(surface),
        unselectedTextColor = scheme.onSurfaceVariant.readableOn(surface)
    )
    // MainTabsActivity already accounts for the system bars and the 6 dp outer margin.
    NavigationBar(Modifier.fillMaxSize().clip(RoundedCornerShape(20.dp)), containerColor = surface,
        tonalElevation = 0.dp, windowInsets = WindowInsets(0, 0, 0, 0)) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(Modifier.fillMaxSize().padding(horizontal = 4.dp)) {
                entries.forEachIndexed { index, entry ->
                    // NavigationBarItem adds equal weight internally. Give each one its measured slot.
                    Row(Modifier.weight(widths.getOrNull(index)?.coerceAtLeast(1)?.toFloat() ?: 1f)) {
                        // Reset M3's animated foreground when the host swaps the surface instantly.
                        key(surface) {
                            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                                NavigationBarItem(selected = selected == index, onClick = { click(index) },
                                    colors = itemColors, alwaysShowLabel = true,
                                    icon = {
                                        BadgedBox(badge = {
                                            badges[index]?.takeIf { it.isNotBlank() }?.let { count ->
                                                Badge {
                                                    Text(count.destinationBadge(), maxLines = 1, lineHeight = 1.15.em,
                                                        modifier = Modifier.heightIn(max = 16.dp),
                                                        autoSize = TextAutoSize.StepBased(8.sp, 11.sp))
                                                }
                                            }
                                        }) { Icon(entry.icon, if (labels) null else entry.label) }
                                    },
                                    label = if (labels) ({
                                        // Leave room for the 32 dp indicator, the gap and outer padding.
                                        Text(entry.label, Modifier.heightIn(max = 20.dp),
                                            style = MaterialTheme.typography.labelMedium,
                                            lineHeight = 1.3.em,
                                            autoSize = TextAutoSize.StepBased(10.sp, 12.sp, .5.sp),
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }) else null)
                            }
                        }
                    }
                }
            }
        }
    }
}
