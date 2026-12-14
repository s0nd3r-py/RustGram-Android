package me.s0nd3r.rustgram.design

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.telegram.messenger.LocaleController
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.SimpleActionBar
import top.yukonga.miuix.kmp.basic.Icon as MiIcon
import top.yukonga.miuix.kmp.basic.IconButton as MiIconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.rememberTopAppBarState
import top.yukonga.miuix.kmp.theme.MiuixTheme

object PreferenceAppBar {
    @JvmStatic fun bind(container: FrameLayout, header: View) {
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
                }
                return
            }
            title = label
            val rowHeight = ActionBar.getCurrentActionBarHeight()
            val current = host
            if (current != null) {
                if (current.layoutParams.height != rowHeight) {
                    current.layoutParams = current.layoutParams.apply { height = rowHeight }
                }
                return
            }
            // Keep the original header measured, including its status bar space. INVISIBLE
            // removes both its hit targets and its accessibility subtree while Compose owns Back.
            header.visibility = View.INVISIBLE
            val view = ComposeView(container.context).apply {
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
            container.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, rowHeight, Gravity.BOTTOM))
        }
        InterfaceStyle.observe(container) { update() }
        header.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> update() }
    }

    // A menu owns its popup anchors and search transitions even when currently collapsed.
    private fun plainTitle(header: View): String? = when (header) {
        is ActionBar -> if (header.menuView == null && header.actionMode == null &&
            !header.isSearchFieldVisible() && header.subtitle.isNullOrEmpty() && header.extraHeight == 0
        ) header.title else null
        is SimpleActionBar -> if (header.menuView == null && header.actionMode == null &&
            header.doneButton == null && !header.isSearchFieldVisible() &&
            header.subtitle.isNullOrEmpty() && header.extraHeight == 0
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
        // Miuix 0.8.7 still applies systemBars.top internally. The native header already
        // reserved it. Pin the small title from frame one, before largeTitle is measured.
        val state = rememberTopAppBarState(initialHeightOffset = -10000f)
        TopAppBar(
            title = title,
            largeTitle = "",
            modifier = Modifier.fillMaxSize().consumeWindowInsets(WindowInsets.systemBars),
            defaultWindowInsetsPadding = false,
            horizontalPadding = 8.dp,
            scrollBehavior = MiuixScrollBehavior(state, canScroll = { false }),
            navigationIcon = {
                MiIconButton(onClick = onBack, modifier = Modifier.padding(start = 4.dp).size(48.dp)) {
                    MiIcon(arrow, backLabel, tint = MiuixTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
                }
            }
        )
    } else if (InterfaceStyle.isMaterial()) {
        CenterAlignedTopAppBar(
            modifier = Modifier.fillMaxSize(),
            windowInsets = WindowInsets(0, 0, 0, 0),
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(arrow, backLabel) } }
        )
    }
}
