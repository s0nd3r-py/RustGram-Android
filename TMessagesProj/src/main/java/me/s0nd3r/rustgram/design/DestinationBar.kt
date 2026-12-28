package me.s0nd3r.rustgram.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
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
    val itemColors = ShortNavigationBarItemDefaults.colors(
        selectedIconColor = scheme.onSecondaryContainer.readableOn(scheme.secondaryContainer),
        selectedIndicatorColor = scheme.secondaryContainer,
        selectedTextColor = scheme.onSurface.readableOn(surface),
        unselectedIconColor = scheme.onSurfaceVariant.readableOn(surface),
        unselectedTextColor = scheme.onSurfaceVariant.readableOn(surface)
    )
    // Insets are already consumed by MainTabsActivity. ShortNavigationBar's equal-width
    // policy would move icons away from their native long-press and scrub targets.
    Surface(Modifier.fillMaxSize(), color = surface,
        shape = RoundedCornerShape(MaterialExpressiveTokens.LARGE_INCREASED.dp),
        tonalElevation = 3.dp, shadowElevation = 2.dp,
        border = androidx.compose.foundation.BorderStroke(0.5.dp, scheme.outlineVariant.copy(alpha = 0.65f))) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            // The native slots start at MAIN_TABS_MARGIN + 4 dp; the overlay
            // already consumed MAIN_TABS_MARGIN. These 4 dp align drawing and hit targets.
            Row(Modifier.fillMaxSize().padding(horizontal = 4.dp).selectableGroup()) {
                entries.forEachIndexed { index, entry ->
                    val active = selected == index
                    val weight = widths.getOrNull(index)?.coerceAtLeast(1)?.toFloat() ?: 1f
                    val scale = animateFloatAsState(if (active) 1f else .92f,
                        MaterialExpressiveTokens.spatial(), label = "Destination icon")
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                            ShortNavigationBarItem(
                                modifier = Modifier.weight(weight).fillMaxHeight(),
                                selected = active, onClick = { click(index) }, colors = itemColors,
                                icon = {
                                    BadgedBox(badge = {
                                        badges[index]?.takeIf { it.isNotBlank() }?.let { count ->
                                            Badge {
                                                Text(count.destinationBadge(), maxLines = 1, lineHeight = 1.15.em,
                                                    modifier = Modifier.heightIn(max = 16.dp),
                                                    autoSize = TextAutoSize.StepBased(8.sp, 11.sp))
                                            }
                                        }
                                    }) {
                                        DestinationIcon(entry.icon, if (labels) null else entry.label,
                                            Modifier.size(MaterialExpressiveTokens.ICON.dp).graphicsLayer {
                                                scaleX = scale.value
                                                scaleY = scale.value
                                            }, tint = if (active) scheme.onSecondaryContainer.readableOn(scheme.secondaryContainer)
                                                else scheme.onSurfaceVariant.readableOn(surface))
                                    }
                                },
                                label = if (labels) ({
                                    // M3 starts the label at 42 dp in the 60 dp host.
                                    Text(entry.label, Modifier.heightIn(max = 18.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                        lineHeight = 1.3.em,
                                        autoSize = TextAutoSize.StepBased(10.sp, MaterialExpressiveTokens.LABEL_MEDIUM.sp, .5.sp),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }) else null
                            )
                        }
                }
            }
        }
    }
}
