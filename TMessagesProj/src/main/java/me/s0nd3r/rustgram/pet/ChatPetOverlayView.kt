package me.s0nd3r.rustgram.pet

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import me.s0nd3r.rustgram.core.RustNativeBridge
import org.telegram.messenger.AndroidUtilities
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Components.RecyclerListView
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer

/**
 * 120/144Hz Choreographer-driven pixel-art Clawd mascot overlay powered by rustgram-core physics.
 * Uses persistent DirectByteBuffers for zero-allocation frame stepping and strict hit-test
 * transparency so underlying lists and messages remain 100% responsive.
 */
open class ChatPetOverlayView @JvmOverloads constructor(
    context: Context,
    private val previewMode: Boolean = false
) : View(context) {

    companion object {
        private const val MAX_BUBBLES = 64
        private const val MAX_RECTS = 640
    }

    private var nativeHandle: Long = 0L
    private var choreographerRunning: Boolean = false
    private var lastFrameNs: Long = 0L
    private var pendingScrollDy: Float = 0f

    private var linkedListView: RecyclerListView? = null
    private var topInsetProvider: (() -> Float)? = null
    private var bottomInsetProvider: (() -> Float)? = null
    private var activeFilterProvider: (() -> Boolean)? = null
    private var customAccentProvider: (() -> Int)? = null

    private var lastRectCount: Int = 0
    private var hitLeft: Float = -1000f
    private var hitTop: Float = -1000f
    private var hitRight: Float = -1000f
    private var hitBottom: Float = -1000f

    private val pixelPaint = Paint().apply {
        style = Paint.Style.FILL
        isAntiAlias = false
        isDither = false
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF000000.toInt()
    }
    private val shadowRect = RectF()

    private val bubblesByteBuf: ByteBuffer =
        ByteBuffer.allocateDirect(MAX_BUBBLES * 4 * 4).order(ByteOrder.nativeOrder())
    private val bubblesFloatBuf: FloatBuffer = bubblesByteBuf.asFloatBuffer()

    private val bubbleIdsByteBuf: ByteBuffer =
        ByteBuffer.allocateDirect(MAX_BUBBLES * 4).order(ByteOrder.nativeOrder())
    private val bubbleIdsIntBuf: IntBuffer = bubbleIdsByteBuf.asIntBuffer()

    private val rectsByteBuf: ByteBuffer =
        ByteBuffer.allocateDirect(MAX_RECTS * 4 * 4).order(ByteOrder.nativeOrder())
    private val rectsFloatBuf: FloatBuffer = rectsByteBuf.asFloatBuffer()

    private val colorsByteBuf: ByteBuffer =
        ByteBuffer.allocateDirect(MAX_RECTS * 4).order(ByteOrder.nativeOrder())
    private val colorsIntBuf: IntBuffer = colorsByteBuf.asIntBuffer()

    private val metaByteBuf: ByteBuffer =
        ByteBuffer.allocateDirect(12 * 4).order(ByteOrder.nativeOrder())
    private val metaFloatBuf: FloatBuffer = metaByteBuf.asFloatBuffer()

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!choreographerRunning || !isAttachedToWindow) {
                return
            }
            if (!shouldRender()) {
                choreographerRunning = false
                if (lastRectCount != 0) {
                    lastRectCount = 0
                    invalidate()
                }
                return
            }
            val dt = if (lastFrameNs == 0L) {
                0.016f
            } else {
                ((frameTimeNanos - lastFrameNs) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.05f)
            }
            lastFrameNs = frameTimeNanos
            stepSimulation(dt)
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    init {
        setWillNotDraw(false)
        isClickable = false
        isFocusable = false
    }

    fun bindChatList(
        listView: RecyclerListView,
        topInset: () -> Float,
        bottomInset: () -> Float
    ) {
        linkedListView = listView
        topInsetProvider = topInset
        bottomInsetProvider = bottomInset
        activeFilterProvider = {
            val m = CherrygramAppearanceConfig.clawdPetMode
            m == CherrygramAppearanceConfig.CLAWD_MODE_EVERYWHERE || m == CherrygramAppearanceConfig.CLAWD_MODE_CHATS_ONLY
        }
    }

    fun bindSurface(
        topInset: () -> Float,
        bottomInset: () -> Float,
        isActiveFilter: () -> Boolean
    ) {
        linkedListView = null
        topInsetProvider = topInset
        bottomInsetProvider = bottomInset
        activeFilterProvider = isActiveFilter
    }

    fun setAccentProvider(provider: (() -> Int)?) {
        customAccentProvider = provider
    }

    fun notifyScroll(dy: Int) {
        if (dy != 0) {
            // RecyclerView dy > 0 moves list contents UP on screen (-dy)
            pendingScrollDy -= dy.toFloat()
        }
    }

    fun resetPet() {
        if (nativeHandle != 0L) {
            try {
                RustNativeBridge.nativePetReset(nativeHandle)
            } catch (_: Throwable) {
            }
        }
        invalidate()
    }

    fun refreshVisibility() {
        val active = shouldRender()
        visibility = if (active || previewMode) VISIBLE else GONE
        if (active && isAttachedToWindow) {
            startTicker()
        } else if (!active) {
            stopTicker()
            lastRectCount = 0
            invalidate()
        }
    }

    protected open fun shouldRender(): Boolean {
        if (previewMode) {
            return true
        }
        val mode = CherrygramAppearanceConfig.clawdPetMode
        if (mode == CherrygramAppearanceConfig.CLAWD_MODE_OFF) {
            return false
        }
        return activeFilterProvider?.invoke() ?: true
    }

    private fun resolvePixelSize(): Float {
        val baseDp = when (CherrygramAppearanceConfig.clawdPetSize) {
            CherrygramAppearanceConfig.CLAWD_SIZE_COMPACT -> 1.25f
            CherrygramAppearanceConfig.CLAWD_SIZE_LARGE -> 2.15f
            else -> 1.65f
        }
        val px = AndroidUtilities.dpf2(baseDp)
        return kotlin.math.max(2f, kotlin.math.round(px * 2f) / 2f)
    }

    private fun resolveAccentArgb(): Int {
        customAccentProvider?.let { return it.invoke() }
        return try {
            Theme.getColor(Theme.key_chats_actionBackground)
        } catch (_: Throwable) {
            0xFFD87756.toInt()
        }
    }

    private fun collectBubbles(): Int {
        if (previewMode) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return 0
            // Bubble 1 (incoming-style left/mid) & Bubble 2 (outgoing-style right/upper)
            bubblesFloatBuf.put(0, w * 0.10f)
            bubblesFloatBuf.put(1, h * 0.66f)
            bubblesFloatBuf.put(2, w * 0.56f)
            bubblesFloatBuf.put(3, h * 0.88f)
            bubbleIdsIntBuf.put(0, -1)

            bubblesFloatBuf.put(4, w * 0.48f)
            bubblesFloatBuf.put(5, h * 0.38f)
            bubblesFloatBuf.put(6, w * 0.90f)
            bubblesFloatBuf.put(7, h * 0.58f)
            bubbleIdsIntBuf.put(1, -2)
            return 2
        }

        val listView = linkedListView ?: return 0
        val listY = listView.y
        val childCount = listView.childCount
        var count = 0
        for (i in 0 until childCount) {
            if (count >= MAX_BUBBLES) break
            val child = listView.getChildAt(i)
            if (child !is ChatMessageCell || child.visibility != VISIBLE) continue
            val drawable = child.currentBackgroundDrawable ?: continue
            val msgObj = child.messageObject
            if (msgObj != null && (msgObj.shouldDrawWithoutBackground() || msgObj.isDateObject)) {
                continue
            }

            val cellY = listY + child.y
            val b = drawable.bounds
            val bLeft: Float
            val bRight: Float
            val bTop: Float
            val bBottom: Float
            if (b != null && b.width() > AndroidUtilities.dp(36f) && b.height() > AndroidUtilities.dp(14f)) {
                bLeft = child.x + b.left.toFloat() + AndroidUtilities.dp(4f)
                bRight = child.x + b.right.toFloat() - AndroidUtilities.dp(4f)
                // MessageDrawable includes ~2.5dp top shadow inset outside the visible bubble roof
                bTop = cellY + b.top.toFloat() + AndroidUtilities.dp(2.5f)
                bBottom = cellY + b.bottom.toFloat() - AndroidUtilities.dp(2f)
            } else {
                bLeft = child.x + child.getBackgroundDrawableLeft().toFloat() + AndroidUtilities.dp(4f)
                bRight = child.x + child.getBackgroundDrawableRight().toFloat() - AndroidUtilities.dp(4f)
                bTop = cellY + child.getBackgroundDrawableTop().toFloat() + AndroidUtilities.dp(2.5f)
                bBottom = cellY + child.getBackgroundDrawableBottom().toFloat() - AndroidUtilities.dp(2f)
            }
            if (bRight - bLeft < AndroidUtilities.dp(40f) || bBottom - bTop < AndroidUtilities.dp(14f)) {
                continue
            }
            val base = count * 4
            bubblesFloatBuf.put(base, bLeft)
            bubblesFloatBuf.put(base + 1, bTop)
            bubblesFloatBuf.put(base + 2, bRight)
            bubblesFloatBuf.put(base + 3, bBottom)
            bubbleIdsIntBuf.put(count, msgObj?.getId() ?: (count + 1))
            count++
        }
        return count
    }

    private fun stepSimulation(dtSec: Float) {
        if (nativeHandle == 0L || width <= 0 || height <= 0) return
        val bubbleCount = collectBubbles()
        val scrollDy = pendingScrollDy
        pendingScrollDy = 0f

        val topInset = topInsetProvider?.invoke() ?: 0f
        val bottomInset = bottomInsetProvider?.invoke() ?: AndroidUtilities.dp(8f).toFloat()
        val pixelSize = resolvePixelSize()
        val paletteMode = CherrygramAppearanceConfig.clawdPetColor
        val accent = resolveAccentArgb()

        val rects = try {
            RustNativeBridge.nativePetStep(
                nativeHandle,
                dtSec,
                scrollDy,
                bubblesByteBuf,
                bubbleIdsByteBuf,
                bubbleCount,
                width.toFloat(),
                height.toFloat(),
                topInset,
                bottomInset,
                pixelSize,
                paletteMode,
                accent,
                rectsByteBuf,
                colorsByteBuf,
                metaByteBuf
            )
        } catch (_: Throwable) {
            0
        }

        lastRectCount = rects.coerceIn(0, MAX_RECTS)
        hitLeft = metaFloatBuf.get(0)
        hitTop = metaFloatBuf.get(1)
        hitRight = metaFloatBuf.get(2)
        hitBottom = metaFloatBuf.get(3)
    }

    override fun onDraw(canvas: Canvas) {
        if (!shouldRender() || lastRectCount <= 0) {
            return
        }
        val sAlpha = metaFloatBuf.get(8).toInt().coerceIn(0, 255)
        if (sAlpha > 0) {
            val sCx = metaFloatBuf.get(4)
            val sCy = metaFloatBuf.get(5)
            val sRx = metaFloatBuf.get(6)
            val sRy = metaFloatBuf.get(7)
            shadowPaint.alpha = sAlpha
            shadowRect.set(sCx - sRx, sCy - sRy, sCx + sRx, sCy + sRy)
            canvas.drawOval(shadowRect, shadowPaint)
        }

        for (i in 0 until lastRectCount) {
            val base = i * 4
            pixelPaint.color = colorsIntBuf.get(i)
            canvas.drawRect(
                rectsFloatBuf.get(base),
                rectsFloatBuf.get(base + 1),
                rectsFloatBuf.get(base + 2),
                rectsFloatBuf.get(base + 3),
                pixelPaint
            )
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!shouldRender() || lastRectCount <= 0) {
            return false
        }
        val slop = AndroidUtilities.dp(10f).toFloat()
        val x = event.x
        val y = event.y
        val inside = x >= (hitLeft - slop) && x <= (hitRight + slop)
                && y >= (hitTop - slop) && y <= (hitBottom + slop)

        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (!inside && !previewMode) {
                return false
            }
            if (inside || previewMode) {
                try {
                    if (nativeHandle != 0L) {
                        RustNativeBridge.nativePetTap(nativeHandle)
                    }
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                } catch (_: Throwable) {
                }
                startTicker()
                return true
            }
            return false
        }
        return inside
    }

    private fun ensureHandle() {
        if (nativeHandle == 0L) {
            nativeHandle = try {
                RustNativeBridge.nativePetCreate((System.nanoTime() and 0x7FFF_FFFFL).toInt())
            } catch (_: Throwable) {
                0L
            }
        }
    }

    private fun startTicker() {
        if (!isAttachedToWindow || !shouldRender()) return
        ensureHandle()
        if (!choreographerRunning) {
            choreographerRunning = true
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }
    }

    private fun stopTicker() {
        if (choreographerRunning) {
            choreographerRunning = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && shouldRender()) {
            startTicker()
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureHandle()
        if (shouldRender()) {
            startTicker()
        }
    }

    override fun onDetachedFromWindow() {
        stopTicker()
        if (nativeHandle != 0L) {
            val h = nativeHandle
            nativeHandle = 0L
            try {
                RustNativeBridge.nativePetDestroy(h)
            } catch (_: Throwable) {
            }
        }
        super.onDetachedFromWindow()
    }
}
