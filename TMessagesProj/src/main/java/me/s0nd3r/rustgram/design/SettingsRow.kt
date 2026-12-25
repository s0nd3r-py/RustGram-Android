package me.s0nd3r.rustgram.design

import android.content.Context
import android.graphics.Canvas
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController
import org.telegram.ui.ActionBar.Theme
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.extra.SuperArrow

/** The native cell owns the icon, trailing value, selector and all gestures. */
class SettingsRow(context: Context, private val nativeText: View, margins: ViewGroup.MarginLayoutParams) : FrameLayout(context) {
    private data class Label(val title: String, val summary: String?, val arrow: Boolean, val style: Int)
    private var label by mutableStateOf<Label?>(null)
    private var drawn: Label? = null
    private val compose = ComposeView(context)
    private var failed = false

    init {
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        // The original column remains measured and accessible, even before the first Compose frame.
        addView(nativeText, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL).apply {
            setMargins(margins.leftMargin, margins.topMargin, margins.rightMargin, margins.bottomMargin)
        })
        addView(compose.apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setContent {
                val item = label ?: return@setContent
                RustDesign {
                    val rendered = remember(item) {
                        Modifier.drawWithContent {
                            if (item == label && item.style == InterfaceStyle.current() && size.width > 0 && size.height > 0) {
                                drawContent()
                                if (drawn != item) {
                                    drawn = item
                                    this@SettingsRow.postInvalidateOnAnimation()
                                }
                            }
                        }
                    }
                    val direction = if (LocaleController.isRTL) LayoutDirection.Rtl else LayoutDirection.Ltr
                    CompositionLocalProvider(LocalLayoutDirection provides direction) {
                        when {
                            InterfaceStyle.isMiuix() && item.arrow -> SuperArrow(modifier = rendered, title = item.title, summary = item.summary)
                            InterfaceStyle.isMiuix() -> BasicComponent(modifier = rendered, title = item.title, summary = item.summary)
                            InterfaceStyle.isMaterial() -> Column(
                                // The native column adds 8 dp above and below the label.
                                modifier = remember(rendered, item.summary) {
                                    rendered.fillMaxWidth().heightIn(min = if (item.summary == null) 40.dp else 56.dp)
                                },
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(item.title, style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface)
                                item.summary?.let { summary ->
                                    Text(summary, style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            else -> Unit
                        }
                    }
                }
            }
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
    }

    fun bind(styled: Boolean, title: CharSequence, detail: CharSequence, showArrow: Boolean) {
        val next = if (styled && !failed) {
            Label(title.toString(), detail.toString().ifEmpty { null }, showArrow, InterfaceStyle.current())
        } else null
        if (next != label) {
            drawn = null
            // MIUIX components supply their own spacing. The Material column shares
            // the native label's physical margins, including the mirrored RTL layout.
            if (next != null && InterfaceStyle.isMaterial()) {
                val margins = nativeText.layoutParams as ViewGroup.MarginLayoutParams
                compose.setPadding(margins.leftMargin, margins.topMargin, margins.rightMargin, margins.bottomMargin)
            } else {
                compose.setPadding(0, 0, 0, 0)
            }
            label = next
            compose.visibility = if (next == null) GONE else VISIBLE
            invalidate()
        }
    }

    private fun fallBack(error: RuntimeException) {
        FileLog.e(error)
        failed = true
        drawn = null
        label = null
        compose.visibility = GONE
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        try {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        } catch (error: RuntimeException) {
            if (compose.visibility != VISIBLE) throw error
            fallBack(error)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        // Native text is laid out first. Isolate failures in the Compose child only.
        try {
            super.onLayout(changed, left, top, right, bottom)
        } catch (error: RuntimeException) {
            if (compose.visibility != VISIBLE) throw error
            fallBack(error)
            super.onLayout(changed, left, top, right, bottom)
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (compose.visibility == VISIBLE && compose.width > 0 && compose.height > 0) {
            drawChild(canvas, compose, drawingTime)
            if (drawn != null && drawn == label) return
        }
        drawChild(canvas, nativeText, drawingTime)
    }

    override fun dispatchTouchEvent(event: MotionEvent) = false
}

/** Jetchat uses surfaceContainer for the profile canvas. Resolve once per theme change. */
object ProfileSurface {
    @JvmStatic fun materialContainer(): Int =
        InterfaceStyle.composeColors(Theme.isCurrentThemeDark())?.surfaceContainer?.toArgb()
            ?: Theme.getColor(Theme.key_windowBackgroundGray)
}
