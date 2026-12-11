package me.s0nd3r.rustgram.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import me.s0nd3r.rustgram.core.RustAvatarShapeHelper
import me.s0nd3r.rustgram.core.RustFontController
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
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
                    val radius = AndroidUtilities.dpf2(16f)
                    cardRect.set(0f, 0f, w, h)
                    canvas.drawRoundRect(cardRect, radius, radius, cardBgPaint)
                }
                super.onDraw(canvas)
            }
        }.apply {
            setWillNotDraw(false)
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = AndroidUtilities.dp(58f)
            setPadding(
                AndroidUtilities.dp(8f),
                AndroidUtilities.dp(8f),
                AndroidUtilities.dp(18f),
                AndroidUtilities.dp(8f)
            )
            elevation = 0f
            clipToOutline = false
            isClickable = true
            isFocusable = false
        }

        avatarView = object : BackupImageView(context) {
            private val shapeClipPath = Path()

            override fun dispatchDraw(canvas: Canvas) {
                if (RustAvatarShapeHelper.isCustomShapeActive() && width > 0 && height > 0) {
                    val save = canvas.save()
                    shapeClipPath.set(
                        RustAvatarShapeHelper.obtainOriginPath(
                            CherrygramAppearanceConfig.avatarShape,
                            width.toFloat(),
                            height.toFloat()
                        )
                    )
                    canvas.clipPath(shapeClipPath)
                    super.dispatchDraw(canvas)
                    canvas.restoreToCount(save)
                } else {
                    super.dispatchDraw(canvas)
                }
            }

            override fun onDraw(canvas: Canvas) {
                if (RustAvatarShapeHelper.isCustomShapeActive() && width > 0 && height > 0) {
                    val save = canvas.save()
                    shapeClipPath.set(
                        RustAvatarShapeHelper.obtainOriginPath(
                            CherrygramAppearanceConfig.avatarShape,
                            width.toFloat(),
                            height.toFloat()
                        )
                    )
                    canvas.clipPath(shapeClipPath)
                    super.onDraw(canvas)
                    canvas.restoreToCount(save)
                } else {
                    super.onDraw(canvas)
                }
            }
        }.apply {
            setRoundRadius(AndroidUtilities.dp(21f))
        }
        bannerContainer.addView(
            avatarView,
            LayoutHelper.createLinear(42, 42, Gravity.CENTER_VERTICAL, 0, 0, 11, 0)
        )

        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }

        titleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            typeface = RustFontController.getBoldTypefaceOrNull() ?: AndroidUtilities.bold()
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            NotificationCenter.listenEmojiLoading(this)
        }
        bodyView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            typeface = RustFontController.getRegularTypefaceOrNull() ?: AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_REGULAR)
            maxLines = 1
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
            LayoutHelper.WRAP_CONTENT.toFloat(),
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            8f,
            (topOffset / AndroidUtilities.density),
            8f,
            0f
        )
        addView(bannerContainer, bannerLp)

        springY = SpringAnimation(bannerContainer, DynamicAnimation.TRANSLATION_Y, 0f).apply {
            spring = SpringForce(0f)
                .setStiffness(750f)
                .setDampingRatio(0.82f)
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

    // Retain the host API for LaunchActivity; this banner draws a normal themed
    // surface and no longer captures or blurs the entire activity behind it.
    fun setBackdropRootView(view: View?) = Unit

    fun setupLiquidGlassHost(backdropRoot: ViewGroup, overlayParent: ViewGroup) = Unit

    fun setDelegate(delegate: Delegate?) {
        this.delegate = delegate
    }

    fun updateColors() {
        cardBgPaint.color = Theme.getColor(Theme.key_windowBackgroundWhite)
        val titleCol = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText)
        val subCol = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2)
        titleView.setTextColor(titleCol)
        bodyView.setTextColor(ColorUtils.setAlphaComponent(subCol, 0xE6))
        titleView.typeface = RustFontController.getBoldTypefaceOrNull() ?: AndroidUtilities.bold()
        bodyView.typeface = RustFontController.getRegularTypefaceOrNull() ?: AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_REGULAR)
        bannerContainer.invalidate()
        avatarView.invalidate()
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

        val desiredTop = AndroidUtilities.statusBarHeight + AndroidUtilities.dp(6f)
        val lp = bannerContainer.layoutParams as? LayoutParams
        if (lp != null) {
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
