package me.s0nd3r.rustgram.design

import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import me.s0nd3r.rustgram.core.RustFontController
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController
import org.telegram.ui.Cells.HeaderCell
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.extra.SuperArrow
import top.yukonga.miuix.kmp.theme.MiuixTheme

object SettingsTypography {
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    @JvmStatic fun title(): Typeface = RustFontController.getBoldTypefaceOrNull() ?: medium
    @JvmStatic fun body(): Typeface = RustFontController.getRegularTypefaceOrNull() ?: Typeface.SANS_SERIF

    // Keep native headers inside their group, including the existing heading semantics and theme binding.
    @JvmStatic fun bindHeader(cell: HeaderCell) {
        val text = cell.textView ?: return
        val margins = text.layoutParams as FrameLayout.LayoutParams
        val originalInset = margins.leftMargin
        val originalSize = text.textSize
        val originalFont = text.typeface
        val originalEnd = margins.rightMargin
        var applied = false
        InterfaceStyle.observe(cell) {
            val material = InterfaceStyle.isMaterial()
            val miuix = InterfaceStyle.isMiuix()
            if (material || miuix || applied) {
                if (material) {
                    text.typeface = title()
                    text.setTextSize(TypedValue.COMPLEX_UNIT_SP, MaterialExpressiveTokens.TITLE_MEDIUM.toFloat())
                } else if (miuix) {
                    text.typeface = RustFontController.getBoldTypefaceOrNull() ?: originalFont
                    text.setTextSize(TypedValue.COMPLEX_UNIT_PX, originalSize)
                } else {
                    text.typeface = originalFont
                    text.setTextSize(TypedValue.COMPLEX_UNIT_PX, originalSize)
                }
                val inset = if (material) AndroidUtilities.dp(MaterialExpressiveTokens.GUTTER.toFloat()) else originalInset
                val end = if (material) inset else originalEnd
                if (margins.leftMargin != inset || margins.rightMargin != end) {
                    margins.leftMargin = inset
                    margins.rightMargin = end
                    text.layoutParams = margins
                }
                applied = material || miuix
            }
        }
    }
}

class PreferenceHeader(context: Context) : FrameLayout(context) {
    private var title by mutableStateOf("")
    private var available by mutableStateOf(true)

    init {
        addView(ComposeView(context).apply {
            setContent {
                RustDesign {
                    if (InterfaceStyle.isMiuix()) {
                        // Outside the card, so SmallTitle supplies the entire 28 dp inset.
                        SmallTitle(text = title, modifier = Modifier.semantics { heading() }.alpha(if (available) 1f else 0.38f))
                    } else {
                        Text(title, Modifier.padding(horizontal = MaterialExpressiveTokens.GUTTER.dp, vertical = 8.dp)
                            .semantics { heading() }.alpha(if (available) 1f else .38f),
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    fun bind(item: UItem) {
        title = item.text.toString()
        available = item.enabled
    }
}

/** Keep the RecyclerListView row as the single target for clicks, long presses and accessibility. */
class PreferenceRow(context: Context) : FrameLayout(context) {
    private var title by mutableStateOf("")
    private var summary by mutableStateOf<String?>(null)
    private var icon by mutableIntStateOf(0)
    private var toggle by mutableStateOf(false)
    private var checked by mutableStateOf(false)
    private var available by mutableStateOf(true)
    private var hasLink = false

    init {
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        addView(ComposeView(context).apply {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setContent {
                RustDesign {
                    InterfaceStyle.revision
                    CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides
                        if (LocaleController.isRTL) androidx.compose.ui.unit.LayoutDirection.Rtl else androidx.compose.ui.unit.LayoutDirection.Ltr) {
                        if (toggle) {
                            PreferenceToggle(InterfaceStyle.current(), title, summary, checked, available, null)
                        } else {
                            PreferenceLink(InterfaceStyle.isMiuix(), title, summary, icon, available)
                        }
                    }
                }
            }
        }, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    fun bind(item: UItem) {
        title = item.text.toString()
        icon = item.iconResId
        toggle = item.viewType == UniversalAdapter.VIEW_TYPE_CHECK || item.viewType == UniversalAdapter.VIEW_TYPE_TEXT_CHECK
        checked = item.checked
        available = item.enabled
        isEnabled = available
        hasLink = !item.slug.isNullOrEmpty()
        updateValue((if (toggle) item.subtext else item.textValue)?.toString())
    }

    fun updateValue(value: String?) {
        summary = value?.takeIf { it.isNotEmpty() }
        contentDescription = listOfNotNull(title, summary).joinToString(", ")
    }

    fun updateCheck(value: Boolean) { checked = value }

    override fun dispatchTouchEvent(event: MotionEvent) = false

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = if (toggle) "android.widget.Switch" else "android.widget.Button"
        info.isCheckable = toggle
        info.isChecked = toggle && checked
        info.isEnabled = isEnabled
        info.isClickable = isEnabled
        if (isEnabled && hasLink) {
            info.isLongClickable = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action != AccessibilityNodeInfo.ACTION_CLICK && action != AccessibilityNodeInfo.ACTION_LONG_CLICK) {
            return super.performAccessibilityAction(action, arguments)
        }
        if (!isEnabled) return false
        val list = parent as? RecyclerListView ?: return false
        val position = list.getChildAdapterPosition(this)
        if (position < 0) return false
        if (action == AccessibilityNodeInfo.ACTION_LONG_CLICK) return list.longClickItem(this, position)
        list.clickItem(this, position)
        return true
    }
}

@Composable
private fun PreferenceLink(miuix: Boolean, title: String, value: String?, icon: Int, enabled: Boolean) {
    val leading: (@Composable () -> Unit)? = if (icon == 0) null else {
        {
            val tint = if (miuix) MiuixTheme.colorScheme.onSurfaceVariantSummary
                else MaterialTheme.colorScheme.onSurfaceVariant
            val inset = if (miuix) 12.dp else 0.dp
            AndroidView(
                factory = { ImageView(it) },
                modifier = Modifier.padding(end = inset).size(24.dp),
                update = {
                    it.setImageResource(icon)
                    it.setColorFilter(tint.toArgb())
                    it.alpha = if (miuix && !enabled) 0.38f else 1f
                }
            )
        }
    }
    if (miuix) {
        SuperArrow(title = title, summary = value, startAction = leading, enabled = enabled)
    } else {
        ListItem(
            modifier = Modifier.alpha(if (enabled) 1f else 0.38f),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = leading,
            headlineContent = {
                if (InterfaceStyle.isMaterial()) {
                    Text(title, maxLines = 1, modifier = Modifier.basicMarquee(), style = MaterialTheme.typography.titleMedium)
                } else {
                    Text(title, maxLines = 1, modifier = Modifier.basicMarquee())
                }
            },
            supportingContent = value?.let { { Text(it) } },
            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) }
        )
    }
}
