package uz.unnarsx.cherrygram.profile

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.max
import kotlin.math.min

open class CGProfileAvatarEffectsLayout(context: Context) : FrameLayout(context) {

    fun interface MusicPlayingCallback {
        fun onMusicPlaying(playing: Boolean)
    }

    private var giftsView: CGProfileGiftsView? = null
    private var avatarGooey: View? = null
    private var avatarContainer: View? = null
    private var storyView: View? = null
    private var topView: View? = null
    private var musicPlayingCallback: MusicPlayingCallback? = null
    private var storyRingDim = 0f
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(64, 255, 255, 255)
    }
    private var pulseStartMs = 0L

    init {
        CGProfileMusicBeat.addListener { beat ->
            if (beat > 0.25f) {
                pulseStartMs = System.currentTimeMillis()
                postInvalidateOnAnimation()
            }
            musicPlayingCallback?.onMusicPlaying(beat > 0.02f)
        }
    }

    fun setGiftsView(
        currentAccount: Int,
        cgGiftsView: CGProfileGiftsView?,
        avatarGooey: View?,
        avatarContainer: View?,
        storyView: View?,
        topView: View?,
        musicPlayingCallback: MusicPlayingCallback?
    ) {
        this.giftsView = cgGiftsView
        this.avatarGooey = avatarGooey
        this.avatarContainer = avatarContainer
        this.storyView = storyView
        this.topView = topView
        this.musicPlayingCallback = musicPlayingCallback
    }

    fun setStoryRingDim(dim: Float) {
        storyRingDim = max(0f, min(1f, dim))
        storyView?.alpha = 1f - 0.35f * storyRingDim
        invalidate()
    }

    fun applyPatternPulse(canvas: Canvas?, target: View?) {
        if (canvas == null || target == null || pulseStartMs == 0L) {
            return
        }
        val elapsed = System.currentTimeMillis() - pulseStartMs
        if (elapsed < 0L || elapsed > 550L) {
            return
        }
        val t = elapsed / 550f
        val cx = target.width * 0.5f
        val cy = target.height * 0.5f
        val radius = (min(target.width, target.height) * 0.35f) * (1f + 0.35f * t)
        pulsePaint.strokeWidth = max(2f, 6f * (1f - t))
        pulsePaint.alpha = (72 * (1f - t)).toInt()
        canvas.drawCircle(cx, cy, radius, pulsePaint)
        target.postInvalidateOnAnimation()
    }

    fun dispatchGiftTouch(ev: MotionEvent?): Boolean {
        val gifts = giftsView ?: return false
        if (ev == null || gifts.visibility != VISIBLE) {
            return false
        }
        if (gifts.isInCarouselZoneOnScreen(ev.rawX, ev.rawY)) {
            return gifts.dispatchTouchEvent(ev)
        }
        return false
    }
}
