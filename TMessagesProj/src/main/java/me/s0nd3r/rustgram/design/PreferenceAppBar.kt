package me.s0nd3r.rustgram.design

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar as MaterialTopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.util.Consumer
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.ActionBarMenu
import org.telegram.ui.ActionBar.SimpleActionBar
import org.telegram.ui.ActionBar.SimpleActionBarMenu
import org.telegram.ui.ActionBar.Theme
import top.yukonga.miuix.kmp.basic.Icon as MiIcon
import top.yukonga.miuix.kmp.basic.IconButton as MiIconButton
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.theme.LocalContentColor as MiContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig

object PreferenceAppBar {
    @JvmStatic fun bind(container: FrameLayout, header: View, standardList: Boolean, onMaterialBar: Consumer<Boolean>) {
        // Once Compose owns the row the native header is intentionally INVISIBLE. Keep
        // observing it so a live iOS/MIUIX/Material switch can hand the row back without
        // requiring a fragment recreation.
        if (header.parent !== container) return
        val back = when (header) {
            is ActionBar -> header.backButton
            is SimpleActionBar -> header.backButton
            else -> null
        } ?: return
        var host: ComposeView? = null
        var title by mutableStateOf("")

        fun update() {
            val label = if (InterfaceStyle.isModern() && back.visibility == View.VISIBLE &&
                back.isEnabled && back.isClickable && header.visibility != View.GONE &&
                (host != null || header.visibility == View.VISIBLE)) plainTitle(header) else null
            if (label.isNullOrBlank()) {
                host?.let {
                    container.removeView(it)
                    if (header.visibility == View.INVISIBLE) header.visibility = View.VISIBLE
                    host = null
                    onMaterialBar.accept(false)
                }
                return
            }
            title = label
            val occupiesStatusBar = when (header) {
                is ActionBar -> header.occupyStatusBar
                is SimpleActionBar -> header.occupyStatusBar
                else -> false
            }
            val inset = if (occupiesStatusBar) AndroidUtilities.statusBarHeight else 0
            val materialBar = standardList && InterfaceStyle.isMaterial()
            val rowHeight = if (materialBar) AndroidUtilities.dp(MaterialExpressiveTokens.APP_BAR.toFloat()) else ActionBar.getCurrentActionBarHeight()
            val barHeight = inset + rowHeight
            onMaterialBar.accept(materialBar)
            // The native backdrop paints the same scroll transition under plain and searchable bars.
            // Keep both Material You and MIUIX transparent so the blur/fade curtain shows cleanly behind the text.
            val backgroundColor = android.graphics.Color.TRANSPARENT
            val current = host
            if (current != null) {
                current.setBackgroundColor(backgroundColor)
                current.setPadding(0, inset, 0, 0)
                if (current.layoutParams.height != barHeight) {
                    current.layoutParams = current.layoutParams.apply { height = barHeight }
                }
                return
            }
            // Keep the original header measured, including its status bar space. INVISIBLE
            // removes both its hit targets and its accessibility subtree while Compose owns Back.
            header.visibility = View.INVISIBLE
            val view = ComposeView(container.context).apply {
                setBackgroundColor(backgroundColor)
                setPadding(0, inset, 0, 0)
                setContent {
                    RustDesign {
                        val description = back.contentDescription?.toString()
                            ?: LocaleController.getString(R.string.AccDescrGoBack)
                        PreferenceBar(title, description) {
                            if (back.isEnabled && back.isClickable) back.performClick()
                        }
                    }
                }
            }
            host = view
            container.addView(view, container.indexOfChild(header) + 1,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, barHeight, Gravity.TOP))
        }
        InterfaceStyle.observe(container) { update() }
        header.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> update() }
    }

    // getMenuView() can also return a custom avatar. Only known empty menu shells are safe.
    private fun emptyMenu(menu: View?): Boolean = when (menu) {
        null -> true
        is ActionBarMenu -> menu.childCount == 0
        is SimpleActionBarMenu -> menu.childCount == 0
        else -> false
    }

    // The standard glass gap sits below the row, outside the Compose host.
    private fun plainTitle(header: View): String? = when (header) {
        is ActionBar -> if (emptyMenu(header.menuView) && header.actionMode == null &&
            !header.isSearchFieldVisible() && header.subtitle.isNullOrEmpty() &&
            (header.extraHeight == 0 || header.extraHeight == AndroidUtilities.dp(6f))
        ) header.title else null
        is SimpleActionBar -> if (emptyMenu(header.menuView) && header.actionMode == null &&
            header.doneButton == null && !header.isSearchFieldVisible() &&
            header.subtitle.isNullOrEmpty() && (header.extraHeight == 0 || header.extraHeight == AndroidUtilities.dp(6f))
        ) header.title else null
        else -> null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PreferenceBar(title: String, backLabel: String, onBack: () -> Unit) {
    InterfaceStyle.revision
    val arrow = Icons.AutoMirrored.Filled.ArrowBack
    if (InterfaceStyle.isMiuix()) {
        // This fixed native header uses the library's actual small bar. Expanded
        // titles belong to a scroll-connected Scaffold, not a collapsed fake title.
        // 0.8.7 always applies systemBars.top; the native host already reserved it.
        CompositionLocalProvider(MiContentColor provides MiuixTheme.colorScheme.onSurface) {
            SmallTopAppBar(
                title = title,
                color = Color.Transparent,
                modifier = Modifier.fillMaxSize().consumeWindowInsets(WindowInsets.systemBars),
                defaultWindowInsetsPadding = false,
                horizontalPadding = 8.dp,
                navigationIcon = {
                    MiIconButton(onClick = onBack, modifier = Modifier.padding(start = 4.dp).size(MiuixTokens.TOUCH.dp)) {
                        MiIcon(arrow, backLabel, tint = MiuixTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
                    }
                }
            )
        }
    } else if (InterfaceStyle.isMaterial()) {
        val scheme = MaterialTheme.colorScheme
        val colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent,
            titleContentColor = scheme.onSurface,
            navigationIconContentColor = scheme.onSurface,
            actionIconContentColor = scheme.onSurfaceVariant
        )
        val heading: @Composable () -> Unit = {
            Text(title, Modifier.semantics { heading() }.basicMarquee(), style = MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Clip)
        }
        val back: @Composable () -> Unit = {
            IconButton(onClick = onBack, modifier = Modifier.size(MaterialExpressiveTokens.TOUCH.dp)) {
                Icon(arrow, backLabel, Modifier.size(MaterialExpressiveTokens.ICON.dp))
            }
        }
        val insets = WindowInsets(0, 0, 0, 0)
        if (CherrygramAppearanceConfig.centerTitle) {
            CenterAlignedTopAppBar(title = heading, navigationIcon = back, colors = colors,
                modifier = Modifier.fillMaxSize(), windowInsets = insets)
        } else {
            MaterialTopAppBar(title = heading, navigationIcon = back, colors = colors,
                modifier = Modifier.fillMaxSize(), windowInsets = insets)
        }
    }
}
