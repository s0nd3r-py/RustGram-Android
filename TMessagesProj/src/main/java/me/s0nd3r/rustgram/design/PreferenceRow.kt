package me.s0nd3r.rustgram.design

import android.content.Context
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ComposeView
import org.telegram.ui.Components.UItem

/** Keep the RecyclerListView row as the single target for clicks, long presses and accessibility. */
class PreferenceRow(context: Context) : FrameLayout(context) {
    private var title by mutableStateOf("")
    private var summary by mutableStateOf<String?>(null)
    private var checked by mutableStateOf(false)
    private var available by mutableStateOf(true)

    init {
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        addView(ComposeView(context).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setContent {
                RustDesign {
                    PreferenceToggle(InterfaceStyle.current(), title, summary, checked, available, null)
                }
            }
        }, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    fun bind(item: UItem) {
        title = item.text.toString()
        summary = item.subtext?.toString()
        checked = item.checked
        available = item.enabled
        contentDescription = listOfNotNull(title, summary).joinToString(", ")
    }

    fun updateCheck(value: Boolean) { checked = value }

    override fun dispatchTouchEvent(event: MotionEvent) = false

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = checked
        info.isEnabled = available
    }
}
