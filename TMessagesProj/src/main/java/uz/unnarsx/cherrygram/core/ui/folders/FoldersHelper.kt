package uz.unnarsx.cherrygram.core.ui.folders

import android.content.Context
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import org.telegram.messenger.AndroidUtilities
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.FilterTabsView
import org.telegram.ui.Components.blur3.BlurredBackgroundDrawableViewFactory
import org.telegram.ui.Components.blur3.DownscaleScrollableNoiseSuppressor
import org.telegram.ui.Components.blur3.capture.IBlur3Capture
import org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable
import org.telegram.ui.Components.blur3.drawable.color.impl.BlurredBackgroundProviderImpl
import org.telegram.ui.DialogsActivity
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig

object FoldersHelper {

    fun moveFoldersToBottom(): Boolean = CherrygramAppearanceConfig.foldersAtBottom

    fun setupFilterTabs(
        context: Context,
        contentView: FrameLayout,
        filterTabsView: FilterTabsView?,
        resourcesProvider: Theme.ResourcesProvider?,
        liquidGlass: BlurredBackgroundDrawableViewFactory,
        fade: BlurredBackgroundDrawableViewFactory,
        onlySelect: Boolean
    ) {
        if (filterTabsView == null) {
            return
        }
        val bg: BlurredBackgroundDrawable = liquidGlass.create(
            filterTabsView,
            BlurredBackgroundProviderImpl.topPanel(resourcesProvider)
        )
        bg.setRadius(AndroidUtilities.dp(18f).toFloat())
        bg.setPadding(AndroidUtilities.dp(6.666f))
        filterTabsView.background = bg
        val lp = filterTabsView.layoutParams as? FrameLayout.LayoutParams
        if (lp != null) {
            lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            lp.bottomMargin = if (!onlySelect && CherrygramAppearanceConfig.showMainTabs) {
                AndroidUtilities.dp(DialogsActivity.MAIN_TABS_HEIGHT.toFloat()) +
                    AndroidUtilities.dp(DialogsActivity.MAIN_TABS_MARGIN.toFloat()) +
                    AndroidUtilities.navigationBarHeight
            } else {
                AndroidUtilities.dp(10f) + AndroidUtilities.navigationBarHeight
            }
            filterTabsView.layoutParams = lp
        }
    }

    fun updateFoldersOffset(activity: DialogsActivity, onlySelect: Boolean) {
        val tabs = activity.filterTabsView ?: return
        val bottomMargin = if (!onlySelect && CherrygramAppearanceConfig.showMainTabs) {
            AndroidUtilities.dp(DialogsActivity.MAIN_TABS_HEIGHT.toFloat()) +
                AndroidUtilities.dp(DialogsActivity.MAIN_TABS_MARGIN.toFloat()) +
                AndroidUtilities.navigationBarHeight
        } else {
            AndroidUtilities.dp(10f) + AndroidUtilities.navigationBarHeight
        }
        val lp = tabs.layoutParams as? FrameLayout.LayoutParams
        if (lp != null && lp.bottomMargin != bottomMargin) {
            lp.bottomMargin = bottomMargin
            tabs.layoutParams = lp
        }
    }

    fun getFloatingButtonsOffset(filterTabsView: FilterTabsView?): Float {
        if (!moveFoldersToBottom() || filterTabsView == null || filterTabsView.visibility != View.VISIBLE) {
            return 0f
        }
        return filterTabsView.measuredHeight + AndroidUtilities.dp(12f).toFloat()
    }

    fun getBulletinBottomOffset(activity: DialogsActivity): Int {
        val tabs = activity.filterTabsView ?: return 0
        if (!moveFoldersToBottom() || tabs.visibility != View.VISIBLE) return 0
        val rootHeight = activity.fragmentView?.height ?: 0
        val gap = AndroidUtilities.dp(8f)
        return if (rootHeight > 0 && tabs.height > 0) {
            (rootHeight - tabs.y).toInt().coerceAtLeast(0) + gap
        } else {
            tabs.measuredHeight + ((tabs.layoutParams as? FrameLayout.LayoutParams)?.bottomMargin ?: 0) + gap
        }
    }

    fun blur3_InvalidateBlur(
        activity: DialogsActivity,
        capture: IBlur3Capture?,
        actionBarPos: RectF,
        foldersPos: RectF,
        mainTabsPos: RectF,
        positions: ArrayList<RectF>,
        noiseSuppressor: DownscaleScrollableNoiseSuppressor
    ): Boolean {
        val root = activity.fragmentView
        val w = root?.measuredWidth ?: 0
        val h = root?.measuredHeight ?: 0
        if (w <= 0 || h <= 0) {
            return false
        }
        positions.clear()
        if (!actionBarPos.isEmpty) {
            positions.add(actionBarPos)
        }
        if (!mainTabsPos.isEmpty) {
            positions.add(mainTabsPos)
        }
        val tabs = activity.filterTabsView
        if (tabs != null && tabs.visibility == View.VISIBLE && moveFoldersToBottom()) {
            foldersPos.set(
                tabs.left.toFloat(),
                tabs.top.toFloat(),
                tabs.right.toFloat(),
                tabs.bottom.toFloat()
            )
            if (!foldersPos.isEmpty) {
                positions.add(foldersPos)
            }
        }
        if (positions.isEmpty()) {
            return false
        }
        val prevCount = noiseSuppressor.renderNodesCount
        noiseSuppressor.setupRenderNodes(positions, positions.size)
        val updated = noiseSuppressor.invalidateResultRenderNodes(capture, w, h)
        return updated || prevCount != noiseSuppressor.renderNodesCount
    }
}
