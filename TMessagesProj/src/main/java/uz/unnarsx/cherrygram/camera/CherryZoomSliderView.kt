package uz.unnarsx.cherrygram.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.view.MotionEvent
import android.widget.FrameLayout
import org.telegram.messenger.AndroidUtilities
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.blur3.BlurredBackgroundDrawableViewFactory
import org.telegram.ui.Components.blur3.drawable.color.BlurredBackgroundColorProvider
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

open class CherryZoomSliderView(
    context: Context,
    resourcesProvider: Theme.ResourcesProvider?,
    darkStyle: Boolean
) : FrameLayout(context) {

    interface ZoomController {
        fun getMinZoomRatio(): Float
        fun getMaxZoomRatio(): Float
        fun getZoomRatio(): Float
        fun setZoomRatio(ratio: Float)
    }

    fun interface OnPresetSelectedListener {
        fun onPresetSelected(zoom: Float)
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (darkStyle) Color.argb(140, 20, 20, 20) else Color.argb(110, 0, 0, 0)
    }
    private val activePillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 255, 255, 255)
    }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = AndroidUtilities.dp(12f).toFloat()
        typeface = AndroidUtilities.bold()
        textAlign = Paint.Align.CENTER
    }
    private val pillRect = RectF()
    private val activeRect = RectF()

    private var zoomController: ZoomController? = null
    private var onPresetSelectedListener: OnPresetSelectedListener? = null
    private var minZoom = 1.0f
    private var maxZoom = 4.0f
    private var currentZoom = 1.0f
    private var presets = floatArrayOf(1.0f, 2.0f)
    private var downX = 0f
    private var startZoom = 1.0f
    private var dragging = false

    init {
        setWillNotDraw(false)
    }

    fun bindCamera(controller: CameraXController?) {
        if (controller == null) {
            unbindCamera()
            return
        }
        bindCamera(object : ZoomController {
            override fun getMinZoomRatio(): Float = controller.getMinZoomRatio()
            override fun getMaxZoomRatio(): Float = controller.getMaxZoomRatio()
            override fun getZoomRatio(): Float = controller.getZoomRatio()
            override fun setZoomRatio(ratio: Float) = controller.setZoomRatio(ratio)
        })
    }

    fun bindCamera(controller: ZoomController?) {
        this.zoomController = controller
        if (controller != null) {
            minZoom = max(0.5f, controller.getMinZoomRatio())
            maxZoom = max(minZoom + 0.5f, controller.getMaxZoomRatio())
            currentZoom = max(minZoom, min(maxZoom, controller.getZoomRatio()))
            presets = if (minZoom < 0.9f) floatArrayOf(0.6f, 1.0f, 2.0f) else floatArrayOf(1.0f, 2.0f)
            visibility = VISIBLE
            alpha = 1f
            invalidate()
        }
    }

    fun unbindCamera() {
        this.zoomController = null
        hideImmediately()
    }

    fun hideImmediately() {
        alpha = 0f
        visibility = GONE
    }

    fun collapse() {
        invalidate()
    }

    fun prepareForCameraChange() {
        currentZoom = 1.0f
        invalidate()
    }

    fun scaleZoom(scaleFactor: Float) {
        if (zoomController == null) {
            return
        }
        val next = max(minZoom, min(maxZoom, currentZoom * scaleFactor))
        applyZoom(next)
        if (visibility != VISIBLE) {
            visibility = VISIBLE
        }
        alpha = 1f
    }

    fun setOnPresetSelectedListener(listener: OnPresetSelectedListener?) {
        this.onPresetSelectedListener = listener
    }

    fun setLiquidGlassBackground(
        factory: BlurredBackgroundDrawableViewFactory?,
        colorProvider: BlurredBackgroundColorProvider?
    ) {
        if (factory == null || colorProvider == null) {
            return
        }
        val drawable = factory.create(this, colorProvider)
        drawable.setRadius(AndroidUtilities.dp(20f).toFloat())
        background = drawable
    }

    private fun applyZoom(ratio: Float) {
        currentZoom = max(minZoom, min(maxZoom, ratio))
        zoomController?.setZoomRatio(currentZoom)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val presetW = presets.size * AndroidUtilities.dp(42f) + AndroidUtilities.dp(16f)
        val h = AndroidUtilities.dp(36f)
        setMeasuredDimension(resolveSize(presetW, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) {
            return
        }
        val pad = AndroidUtilities.dp(4f).toFloat()
        pillRect.set(pad, pad, w - pad, h - pad)
        val radius = pillRect.height() * 0.5f
        canvas.drawRoundRect(pillRect, radius, radius, bgPaint)

        var nearestIndex = 0
        var bestDiff = Float.MAX_VALUE
        for (i in presets.indices) {
            val diff = abs(currentZoom - presets[i])
            if (diff < bestDiff) {
                bestDiff = diff
                nearestIndex = i
            }
        }
        val slotW = pillRect.width() / presets.size
        val cx = pillRect.left + slotW * (nearestIndex + 0.5f)
        val cy = pillRect.centerY()
        val r = min(slotW, pillRect.height()) * 0.42f
        activeRect.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawOval(activeRect, activePillPaint)

        val fm = labelPaint.fontMetrics
        val textBaseline = cy - (fm.ascent + fm.descent) * 0.5f
        for (i in presets.indices) {
            val itemCx = pillRect.left + slotW * (i + 0.5f)
            val active = i == nearestIndex
            labelPaint.color = if (active) Color.BLACK else Color.WHITE
            val value = if (active) currentZoom else presets[i]
            val text = when {
                value < 1f -> String.format(Locale.US, ".%dx", (value * 10).roundToInt())
                abs(value - value.roundToInt()) < 0.05f -> String.format(Locale.US, "%dx", value.roundToInt())
                else -> String.format(Locale.US, "%.1fx", value)
            }
            canvas.drawText(text, itemCx, textBaseline, labelPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (visibility != VISIBLE || presets.isEmpty()) {
            return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                startZoom = currentZoom
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                if (abs(dx) > AndroidUtilities.dp(8f)) {
                    dragging = true
                }
                if (dragging) {
                    val delta = (dx / max(1f, width.toFloat())) * (maxZoom - minZoom)
                    applyZoom(startZoom + delta)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) {
                    val slotW = max(1f, width.toFloat()) / presets.size.toFloat()
                    val idx = max(0, min(presets.size - 1, (event.x / slotW).toInt()))
                    val selected = presets[idx]
                    applyZoom(selected)
                    onPresetSelectedListener?.onPresetSelected(selected)
                }
                return true
            }
            else -> return super.onTouchEvent(event)
        }
    }
}
