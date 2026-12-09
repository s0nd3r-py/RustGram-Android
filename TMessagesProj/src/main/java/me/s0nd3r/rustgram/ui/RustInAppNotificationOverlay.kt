package me.s0nd3r.rustgram.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.Emoji
import org.telegram.messenger.NotificationCenter
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.AvatarDrawable
import org.telegram.ui.Components.BackupImageView
import org.telegram.ui.Components.LayoutHelper
import kotlin.math.abs

class RustInAppNotificationOverlay(context: Context) : FrameLayout(context) {

    interface Delegate {
        fun onBannerClicked(account: Int, dialogId: Long, topicId: Long, messageId: Int)
    }

    private var delegate: Delegate? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private val bannerContainer: LinearLayout
    private val avatarView: BackupImageView
    private val avatarDrawable = AvatarDrawable()
    private val titleView: TextView
    private val bodyView: TextView

    private val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = AndroidUtilities.dpf2(0.8f)
    }
    private val cardRect = RectF()

    private var activeAccount = 0
    private var activeDialogId = 0L
    private var activeTopicId = 0L
    private var activeMessageId = 0
    private var isShowing = false
    private var isTouching = false

    private val springY: SpringAnimation
    private val springX: SpringAnimation
    private var velocityTracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var draggingAxis = 0 // 0=none, 1=x, 2=y

    private val dismissRunnable = Runnable { hideAnimated(upward = true) }

    init {
        clipChildren = false
        clipToPadding = false
        visibility = GONE

        bannerContainer = object : LinearLayout(context) {
            override fun onDraw(canvas: Canvas) {
                val w = width.toFloat()
                val h = height.toFloat()
                if (w > 0f && h > 0f) {
                    val radius = AndroidUtilities.dpf2(26f).coerceAtMost(h * 0.5f)
                    cardRect.set(0.5f, 0.5f, w - 0.5f, h - 0.5f)
                    canvas.drawRoundRect(cardRect, radius, radius, cardBgPaint)
                    canvas.drawRoundRect(cardRect, radius, radius, cardRimPaint)
                }
                super.onDraw(canvas)
            }
        }.apply {
            setWillNotDraw(false)
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                AndroidUtilities.dp(10f),
                AndroidUtilities.dp(10f),
                AndroidUtilities.dp(14f),
                AndroidUtilities.dp(10f)
            )
            elevation = AndroidUtilities.dpf2(10f)
            isClickable = true
            isFocusable = false
        }

        avatarView = BackupImageView(context).apply {
            setRoundRadius(AndroidUtilities.dp(20f))
        }
        bannerContainer.addView(
            avatarView,
            LayoutHelper.createLinear(40, 40, Gravity.CENTER_VERTICAL, 0, 0, 12, 0)
        )

        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }

        titleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            typeface = AndroidUtilities.bold()
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            NotificationCenter.listenEmojiLoading(this)
        }
        bodyView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            NotificationCenter.listenEmojiLoading(this)
        }

        textColumn.addView(
            titleView,
            LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT)
        )
        textColumn.addView(
            bodyView,
            LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 1f, 0f, 0f)
        )
        bannerContainer.addView(
            textColumn,
            LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL)
        )

        val topOffset = AndroidUtilities.statusBarHeight + AndroidUtilities.dp(6f)
        val bannerLp = LayoutHelper.createFrame(
            LayoutHelper.MATCH_PARENT,
            LayoutHelper.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            10f,
            (topOffset / AndroidUtilities.density),
            10f,
            0f
        )
        addView(bannerContainer, bannerLp)

        springY = SpringAnimation(bannerContainer, DynamicAnimation.TRANSLATION_Y, 0f).apply {
            spring = SpringForce(0f)
                .setStiffness(SpringForce.STIFFNESS_MEDIUM_LOW)
                .setDampingRatio(0.80f)
            addEndListener { _, canceled, value, _ ->
                if (!canceled && !isShowing && abs(value) > AndroidUtilities.dp(40f)) {
                    bannerContainer.translationX = 0f
                    visibility = GONE
                }
            }
        }
        springX = SpringAnimation(bannerContainer, DynamicAnimation.TRANSLATION_X, 0f).apply {
            spring = SpringForce(0f)
                .setStiffness(SpringForce.STIFFNESS_MEDIUM)
                .setDampingRatio(0.82f)
            addEndListener { _, canceled, value, _ ->
                if (!canceled && !isShowing && abs(value) > AndroidUtilities.dp(60f)) {
                    bannerContainer.translationY = 0f
                    visibility = GONE
                }
            }
        }

        bannerContainer.setOnTouchListener { _, ev -> handleBannerTouch(ev) }
        updateColors()
    }

    fun setDelegate(delegate: Delegate?) {
        this.delegate = delegate
    }

    fun updateColors() {
        val isDark = Theme.isCurrentThemeDark()
        val surfaceBase = Theme.getColor(Theme.key_windowBackgroundWhite)
        val glassTint = if (isDark) {
            ColorUtils.blendARGB(surfaceBase, 0xFF141D26.toInt(), 0.55f)
        } else {
            ColorUtils.blendARGB(surfaceBase, 0xFFF7F9FC.toInt(), 0.65f)
        }
        cardBgPaint.color = ColorUtils.setAlphaComponent(glassTint, if (isDark) 236 else 242)
        cardRimPaint.color = if (isDark) 0x26FFFFFF else 0x16000000
        titleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText))
        bodyView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText))
        bannerContainer.invalidate()
    }

    fun showNotification(
        account: Int,
        dialogId: Long,
        topicId: Long,
        messageId: Int,
        title: String,
        message: String,
        user: TLRPC.User?,
        chat: TLRPC.Chat?
    ) {
        updateColors()

        activeAccount = account
        activeDialogId = dialogId
        activeTopicId = topicId
        activeMessageId = messageId

        val lp = bannerContainer.layoutParams as? LayoutParams
        if (lp != null) {
            val desiredTop = AndroidUtilities.statusBarHeight + AndroidUtilities.dp(6f)
            val maxW = AndroidUtilities.dp(460f)
            val targetW = if (width > maxW + AndroidUtilities.dp(24f)) maxW else LayoutParams.MATCH_PARENT
            if (lp.topMargin != desiredTop || lp.width != targetW) {
                lp.topMargin = desiredTop
                lp.width = targetW
                bannerContainer.layoutParams = lp
            }
        }

        avatarView.imageReceiver.currentAccount = account
        if (chat != null) {
            avatarDrawable.setInfo(account, chat)
            avatarView.setForUserOrChat(chat, avatarDrawable)
        } else if (user != null) {
            avatarDrawable.setInfo(account, user)
            avatarView.setForUserOrChat(user, avatarDrawable)
        } else {
            avatarDrawable.setInfo(dialogId, title, null)
            avatarView.setImageDrawable(avatarDrawable)
        }

        val safeTitle = Emoji.replaceEmoji(title, titleView.paint.fontMetricsInt, false)
        val safeBody = Emoji.replaceEmoji(message, bodyView.paint.fontMetricsInt, false)
        titleView.text = safeTitle
        bodyView.text = safeBody

        AndroidUtilities.cancelRunOnUIThread(dismissRunnable)
        val wasVisible = isShowing && visibility == VISIBLE
        isShowing = true
        visibility = VISIBLE

        springX.cancel()
        springY.cancel()
        bannerContainer.translationX = 0f
        bannerContainer.alpha = 1f

        if (!wasVisible) {
            bannerContainer.translationY = -AndroidUtilities.dp(110f).toFloat()
            springY.animateToFinalPosition(0f)
        } else {
            bannerContainer.scaleX = 1.02f
            bannerContainer.scaleY = 1.02f
            bannerContainer.animate().scaleX(1f).scaleY(1f).setDuration(180).start()
            springY.animateToFinalPosition(0f)
        }

        AndroidUtilities.runOnUIThread(dismissRunnable, 3600L)
    }

    fun hideImmediate() {
        AndroidUtilities.cancelRunOnUIThread(dismissRunnable)
        springX.cancel()
        springY.cancel()
        isShowing = false
        isTouching = false
        recycleVelocityTracker()
        bannerContainer.translationX = 0f
        bannerContainer.translationY = 0f
        visibility = GONE
    }

    private fun hideAnimated(upward: Boolean, horizontalTarget: Float = 0f) {
        AndroidUtilities.cancelRunOnUIThread(dismissRunnable)
        isShowing = false
        if (horizontalTarget != 0f) {
            springX.animateToFinalPosition(horizontalTarget)
        } else if (upward) {
            springY.animateToFinalPosition(-AndroidUtilities.dp(120f).toFloat())
        }
    }

    private fun handleBannerTouch(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isTouching = true
                AndroidUtilities.cancelRunOnUIThread(dismissRunnable)
                springX.cancel()
                springY.cancel()
                downX = ev.rawX
                downY = ev.rawY
                draggingAxis = 0
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (draggingAxis == 0) {
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        draggingAxis = if (abs(dx) > abs(dy)) 1 else 2
                    }
                }
                if (draggingAxis == 1) {
                    bannerContainer.translationX = dx
                } else if (draggingAxis == 2) {
                    bannerContainer.translationY = if (dy < 0f) dy else dy * 0.2f
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isTouching = false
                velocityTracker?.addMovement(ev)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                val vy = velocityTracker?.yVelocity ?: 0f
                recycleVelocityTracker()

                val tx = bannerContainer.translationX
                val ty = bannerContainer.translationY

                if (ev.actionMasked == MotionEvent.ACTION_UP && draggingAxis == 0) {
                    val acc = activeAccount
                    val did = activeDialogId
                    val tid = activeTopicId
                    val mid = activeMessageId
                    hideAnimated(upward = true)
                    delegate?.onBannerClicked(acc, did, tid, mid)
                } else if (draggingAxis == 1 && (abs(tx) > AndroidUtilities.dp(84f) || abs(vx) > 900f)) {
                    val dir = if (tx != 0f) if (tx > 0f) 1f else -1f else if (vx > 0f) 1f else -1f
                    hideAnimated(upward = false, horizontalTarget = dir * (width.coerceAtLeast(AndroidUtilities.dp(360f)) + AndroidUtilities.dp(40f)))
                } else if (draggingAxis == 2 && (ty < -AndroidUtilities.dp(24f) || vy < -700f)) {
                    hideAnimated(upward = true)
                } else {
                    springX.animateToFinalPosition(0f)
                    springY.animateToFinalPosition(0f)
                    if (isShowing) {
                        AndroidUtilities.runOnUIThread(dismissRunnable, 2800L)
                    }
                }
                draggingAxis = 0
                return true
            }
        }
        return false
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        AndroidUtilities.cancelRunOnUIThread(dismissRunnable)
        recycleVelocityTracker()
    }
}
