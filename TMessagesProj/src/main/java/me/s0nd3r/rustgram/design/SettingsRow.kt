package me.s0nd3r.rustgram.design

import android.content.Context
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import org.telegram.messenger.LocaleController
import org.telegram.ui.ActionBar.Theme
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.extra.SuperArrow

/** The native cell owns the icon, trailing value, selector and all gestures. */
class SettingsRow(context: Context) : FrameLayout(context) {
    private var title by mutableStateOf("")
    private var summary by mutableStateOf<String?>(null)
    private var arrow by mutableStateOf(false)

    init {
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        addView(ComposeView(context).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setContent {
                RustDesign {
                    val direction = if (LocaleController.isRTL) LayoutDirection.Rtl else LayoutDirection.Ltr
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        when {
                            InterfaceStyle.isMiuix() && arrow -> SuperArrow(title = title, summary = summary)
                            InterfaceStyle.isMiuix() -> BasicComponent(title = title, summary = summary)
                            InterfaceStyle.isMaterial() -> ListItem(
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                headlineContent = { Text(title) },
                                supportingContent = summary?.let { { Text(it) } }
                            )
                            else -> Unit
                        }
                    }
                }
            }
        }, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    fun bind(label: CharSequence, detail: CharSequence, showArrow: Boolean) {
        title = label.toString()
        summary = detail.toString().ifEmpty { null }
        arrow = showArrow
        contentDescription = listOfNotNull(title, summary).joinToString(", ")
    }

    override fun dispatchTouchEvent(event: MotionEvent) = false
}

/** Jetchat uses surfaceContainer for the profile canvas. Resolve once per theme change. */
object ProfileSurface {
    @JvmStatic fun materialContainer(): Int =
        InterfaceStyle.composeColors(Theme.isCurrentThemeDark())?.surfaceContainer?.toArgb()
            ?: Theme.getColor(Theme.key_windowBackgroundGray)
}
