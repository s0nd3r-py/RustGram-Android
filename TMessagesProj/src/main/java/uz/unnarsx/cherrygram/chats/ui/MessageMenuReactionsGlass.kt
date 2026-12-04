package uz.unnarsx.cherrygram.chats.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.graphics.ColorUtils
import org.telegram.ui.ActionBar.Theme
import kotlin.math.max
import kotlin.math.min

class MessageMenuReactionsGlass(resourcesProvider: Theme.ResourcesProvider?) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val baseBackgroundColor = Theme.getColor(
        Theme.key_actionBarDefaultSubmenuBackground,
        resourcesProvider
    )
    private val strokeColor = ColorUtils.setAlphaComponent(
        Theme.getColor(Theme.key_actionBarDefaultSubmenuItem, resourcesProvider),
        24
    )

    fun draw(canvas: Canvas?, rect: RectF?, radius: Float, alpha: Int, isWindow: Boolean) {
        if (canvas == null || rect == null || alpha <= 0) {
            return
        }
        val bgAlpha = max(0, min(255, (alpha * 0.92f).toInt()))
        fillPaint.color = ColorUtils.setAlphaComponent(baseBackgroundColor, bgAlpha)
        canvas.drawRoundRect(rect, radius, radius, fillPaint)

        if (isWindow) {
            strokePaint.color = ColorUtils.setAlphaComponent(strokeColor, (alpha * 0.25f).toInt())
            canvas.drawRoundRect(rect, radius, radius, strokePaint)
        }
    }
}
