package me.s0nd3r.rustgram.pet

import android.content.Context
import android.graphics.Canvas
import android.provider.Settings
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.View
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig

/**
 * Lightweight, leak-free, pixel-perfect animated View for any PetDefinition.
 * Stops ticking immediately when detached, hidden, paused, or off-screen.
 * Uses adaptive Choreographer delays driven by real frame durations (never fixed timers).
 */
open class PixelPetView @JvmOverloads constructor(
    context: Context,
    private val preferMini: Boolean = false,
    private val ignoreConcurrencyLimit: Boolean = false
) : View(context) {

    private val renderer = PetPixelRenderer()
    private val controller = PetAnimationController(PetRegistry.defaultPet(), preferMini)

    private var hostActive: Boolean = true
    private var facingRight: Boolean = false
    private var alphaPct: Int = 100
    private var tickerRunning: Boolean = false
    private var lastFrameNs: Long = 0L
    private var lastSystemMotionCheckMs: Long = 0L
    private var cachedSystemReduceMotion: Boolean = false
    private var tapToReact: Boolean = false
    private var onTapListener: (() -> Unit)? = null

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!tickerRunning) return
            if (!canAnimate()) {
                stopTicker()
                return
            }
            val dtMs = if (lastFrameNs == 0L) {
                16L
            } else {
                ((frameTimeNanos - lastFrameNs) / 1_000_000L).coerceIn(1L, 120L)
            }
            lastFrameNs = frameTimeNanos

            val changed = controller.advance(dtMs)
            if (changed) {
                invalidate()
            }
            val delay = controller.nextTickDelayMs()
            if (delay > 0L) {
                Choreographer.getInstance().postFrameCallbackDelayed(this, delay)
            } else {
                // Single-frame state with no idle blink cycle: stop scheduling until state/settings change.
                stopTicker()
            }
        }
    }

    init {
        setWillNotDraw(false)
        applyConfig()
    }

    fun getPet(): PetDefinition = controller.pet

    fun getAnimState(): PetAnimState = controller.state

    fun setPet(pet: PetDefinition, requestedState: PetAnimState? = null) {
        val prevId = controller.pet.id
        val prevState = controller.state
        controller.setPet(pet, requestedState)
        applyConfig()
        if (prevId != controller.pet.id || prevState != controller.state) {
            requestLayout()
            invalidate()
        }
        updateTickerState()
    }

    fun setAnimState(state: PetAnimState, durationMs: Long = 0L, fallbackAfter: PetAnimState = PetAnimState.IDLE) {
        controller.setState(state, durationMs, fallbackAfter)
        invalidate()
        updateTickerState()
    }

    fun setFacingRight(right: Boolean) {
        if (facingRight != right) {
            facingRight = right
            invalidate()
        }
    }

    fun setAlphaPct(pct: Int) {
        val next = pct.coerceIn(0, 100)
        if (alphaPct != next) {
            alphaPct = next
            invalidate()
        }
    }

    fun setHostActive(active: Boolean) {
        if (hostActive == active) return
        hostActive = active
        lastFrameNs = 0L
        updateTickerState()
    }

    fun setTapToReact(enabled: Boolean, listener: (() -> Unit)? = null) {
        tapToReact = enabled
        onTapListener = listener
        isClickable = enabled || listener != null
        if (isClickable) {
            setOnClickListener {
                if (tapToReact) {
                    triggerReaction()
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
                onTapListener?.invoke()
            }
        } else {
            setOnClickListener(null)
        }
    }

    fun triggerReaction() {
        applyConfig()
        controller.triggerReaction()
        invalidate()
        updateTickerState()
    }

    fun refreshSettings() {
        applyConfig()
        invalidate()
        updateTickerState()
    }

    private fun applyConfig() {
        controller.animationsEnabled = CherrygramAppearanceConfig.petAnimationsEnabled
        controller.speed = PetAnimSpeed.fromId(CherrygramAppearanceConfig.petAnimationSpeed)
        controller.allowExtraAnimations = CherrygramAppearanceConfig.petExtraAnimations
        controller.ecoMode = CherrygramAppearanceConfig.petEcoMode
        controller.reduceMotion = CherrygramAppearanceConfig.petRespectReduceMotion && isSystemReduceMotion()
    }

    private fun isSystemReduceMotion(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastSystemMotionCheckMs == 0L || now - lastSystemMotionCheckMs > 2000L) {
            lastSystemMotionCheckMs = now
            cachedSystemReduceMotion = try {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                    1.0f
                ) == 0f
            } catch (_: Throwable) {
                false
            }
        }
        return cachedSystemReduceMotion
    }

    private fun isVisibleOnScreen(): Boolean {
        if (!isAttachedToWindow) return false
        if (CherrygramAppearanceConfig.petPauseOffscreen) {
            return isShown && windowVisibility == VISIBLE && alpha > 0.01f
        }
        return windowVisibility == VISIBLE
    }

    private fun canAnimate(): Boolean {
        if (!hostActive || !isVisibleOnScreen()) return false
        if (!controller.animationsEnabled || controller.reduceMotion) return false
        if (ignoreConcurrencyLimit) return true
        return PetAnimationLimiter.tryAcquire(this, CherrygramAppearanceConfig.petMaxConcurrentAnims)
    }

    private fun updateTickerState() {
        if (canAnimate()) {
            startTicker()
        } else {
            stopTicker()
        }
    }

    private fun startTicker() {
        if (tickerRunning) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(frameCallback)
            return
        }
        tickerRunning = true
        lastFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopTicker() {
        if (tickerRunning) {
            tickerRunning = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
        if (!ignoreConcurrencyLimit) {
            PetAnimationLimiter.release(this)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val set = controller.pet.spriteSetFor(preferMini)
        val frame = controller.currentFrame()
        val availW = (width - paddingLeft - paddingRight).toFloat()
        val availH = (height - paddingTop - paddingBottom).toFloat()
        if (availW <= 0f || availH <= 0f) return
        renderer.drawInBox(
            canvas = canvas,
            frame = frame,
            baseWidth = set.baseWidth,
            baseHeight = set.baseHeight,
            dstLeft = paddingLeft.toFloat(),
            dstTop = paddingTop.toFloat(),
            dstWidth = availW,
            dstHeight = availH,
            facingRight = facingRight,
            alphaPct = alphaPct
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyConfig()
        updateTickerState()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateTickerState()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateTickerState()
    }

    override fun onDetachedFromWindow() {
        stopTicker()
        super.onDetachedFromWindow()
    }
}
