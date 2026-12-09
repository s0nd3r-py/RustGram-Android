package me.s0nd3r.rustgram.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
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
import org.telegram.messenger.LiteMode
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.SharedConfig
import org.telegram.messenger.Utilities
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.AvatarDrawable
import org.telegram.ui.Components.BackupImageView
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.blur3.BlurredBackgroundDrawableViewFactory
import org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable
import org.telegram.ui.Components.blur3.drawable.color.impl.BlurredBackgroundProviderImpl
import org.telegram.ui.Components.chat.ViewPositionWatcher
import org.telegram.utils.glass.GlassEngine
import org.telegram.utils.glass.source.GlassSourceRenderNode
import java.lang.ref.WeakReference
import kotlin.math.abs

class RustInAppNotificationOverlay(context: Context) : FrameLayout(context) {

    interface Delegate {
        fun onBannerClicked(account: Int, dialogId: Long, topicId: Long, messageId: Int)
    }

    private var delegate: Delegate? = null
    private var backdropRootRef: WeakReference<View>? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private val bannerContainer: LinearLayout
    private val avatarView: BackupImageView
    private val avatarDrawable = AvatarDrawable()
    private val titleView: TextView
    private val bodyView: TextView

    private val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = AndroidUtilities.dpf2(0.75f)
    }
    private val blurPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val cardRect = RectF()
    private val blurSrcRect = Rect()
    private val blurDstRect = RectF()

    private var backdropBlurBitmap: Bitmap? = null
    private var sheenShader: LinearGradient? = null
    private var cachedSheenH = -1f
    private var cachedDarkMode = false
    private var glassRenderNode: GlassSourceRenderNode? = null
    private var chatTopGlassDrawable: BlurredBackgroundDrawable? = null
    private var lastGlassRadius = -1f
    private var lastGlassCaptureMs = 0L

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
                    val radius = h * 0.5f
                    val glass = chatTopGlassDrawable
                    if (glass != null) {
                        if (kotlin.math.abs(radius - lastGlassRadius) > 0.5f) {
                            lastGlassRadius = radius
                            glass.setRadius(radius)
                        }
                        glass.setBounds(0, 0, width, height)
                        glass.draw(canvas)
                    } else {
                        val isDark = Theme.isCurrentThemeDark()
                        if (sheenShader == null || cachedSheenH != h || cachedDarkMode != isDark) {
                            cachedSheenH = h
                            cachedDarkMode = isDark
                            sheenShader = LinearGradient(
                                0f, 0f, 0f, h,
                                if (isDark) 0x26FFFFFF else 0x55FFFFFF,
                                if (isDark) 0x04FFFFFF else 0x10FFFFFF,
                                Shader.TileMode.CLAMP
                            )
                        }
                        val blurBmp = backdropBlurBitmap
                        if (blurBmp != null && !blurBmp.isRecycled) {
                            blurSrcRect.set(0, 0, blurBmp.width, blurBmp.height)
                            blurDstRect.set(0f, 0f, w, h)
                            canvas.drawBitmap(blurBmp, blurSrcRect, blurDstRect, blurPaint)
                        }
                        cardRect.set(0f, 0f, w, h)
                        canvas.drawRoundRect(cardRect, radius, radius, cardBgPaint)
                        sheenPaint.shader = sheenShader
                        canvas.drawRoundRect(cardRect, radius, radius, sheenPaint)
                        sheenPaint.shader = null
                        cardRect.set(0.5f, 0.5f, w - 0.5f, h - 0.5f)
                        canvas.drawRoundRect(cardRect, radius, radius, cardRimPaint)
                    }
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
                    releaseBackdropBlur()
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
                    releaseBackdropBlur()
                    visibility = GONE
                }
            }
        }

        bannerContainer.setOnTouchListener { _, ev -> handleBannerTouch(ev) }
        updateColors()
    }

    fun setBackdropRootView(view: View?) {
        backdropRootRef = if (view != null) WeakReference(view) else null
    }

    fun setupLiquidGlassHost(backdropRoot: ViewGroup, overlayParent: ViewGroup) {
        backdropRootRef = WeakReference(backdropRoot)
        try {
            val engine = GlassEngine()
            val colorSource = engine.createThemedColorSource { Theme.getColor(Theme.key_windowBackgroundWhite) }
            val factory: BlurredBackgroundDrawableViewFactory
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val node = GlassSourceRenderNode(colorSource)
                node.setUnderSource(colorSource)
                node.setBlur(AndroidUtilities.dp(22f).toFloat())
                glassRenderNode = node
                factory = BlurredBackgroundDrawableViewFactory(node)
                factory.setLiquidGlassEffectAllowed(true)
                factory.setOutset(if (LiteMode.isEnabled(LiteMode.FLAG_LIQUID_GLASS)) AndroidUtilities.dp(8f) else AndroidUtilities.dp(48f))
            } else {
                glassRenderNode = null
                factory = BlurredBackgroundDrawableViewFactory(colorSource)
            }
            factory.setGlassEngine(engine)
            factory.setSourceRootView(ViewPositionWatcher(overlayParent), overlayParent)
            chatTopGlassDrawable = factory.create(bannerContainer, BlurredBackgroundProviderImpl.topPanelChatActivity(null))
            updateColors()
        } catch (_: Throwable) {
            chatTopGlassDrawable = null
            glassRenderNode = null
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (visibility == VISIBLE && bannerContainer.visibility == VISIBLE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val node = glassRenderNode
            val root = backdropRootRef?.get()
            if (node != null && root != null && root.width > 0 && root.height > 0 && canvas.isHardwareAccelerated && !node.inRecording() && SharedConfig.chatBlurEnabled()) {
                val nowMs = SystemClock.uptimeMillis()
                if (node.needUpdateDisplayList(root.width, root.height) || nowMs - lastGlassCaptureMs >= 24L || springY.isRunning || springX.isRunning) {
                    lastGlassCaptureMs = nowMs
                    try {
                        val rec = node.beginRecording(root.width, root.height)
                        val maxH = (AndroidUtilities.statusBarHeight + AndroidUtilities.dp(150f)).coerceAtMost(root.height)
                        rec.clipRect(0, 0, root.width, maxH)
                        root.draw(rec)
                    } catch (_: Throwable) {
                    } finally {
                        if (node.inRecording()) {
                            node.endRecording()
                        }
                    }
                }
            }
        }
        super.dispatchDraw(canvas)
    }

    fun setDelegate(delegate: Delegate?) {
        this.delegate = delegate
    }

    fun updateColors() {
        val isDark = Theme.isCurrentThemeDark()
        val surface = Theme.getColor(Theme.key_windowBackgroundWhite)
        val accent = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText2)
        val titleCol = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText)
        val subCol = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2)
        val tintedSurface = ColorUtils.blendARGB(surface, accent, if (isDark) 0.12f else 0.08f)
        cardBgPaint.color = ColorUtils.setAlphaComponent(tintedSurface, if (isDark) 0xA8 else 0xC8)
        cardRimPaint.color = ColorUtils.blendARGB(
            if (isDark) 0x44FFFFFF else 0x30000000,
            ColorUtils.setAlphaComponent(accent, if (isDark) 0x70 else 0x55),
            0.35f
        )
        chatTopGlassDrawable?.updateColors()
        titleView.setTextColor(titleCol)
        bodyView.setTextColor(ColorUtils.setAlphaComponent(subCol, 0xE6))
        titleView.typeface = RustFontController.getBoldTypefaceOrNull() ?: AndroidUtilities.bold()
        bodyView.typeface = RustFontController.getRegularTypefaceOrNull() ?: AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_REGULAR)
        cachedSheenH = -1f
        bannerContainer.invalidate()
        avatarView.invalidate()
    }

    private fun captureBackdropBlur(topPx: Int) {
        val root = backdropRootRef?.get() ?: return
        val rw = root.width
        val rh = root.height
        if (rw <= 0 || rh <= 0) return
        val stripW = (rw - AndroidUtilities.dp(16f)).coerceAtLeast(1)
        val stripH = AndroidUtilities.dp(64f)
        val scale = 0.2f
        val bw = (stripW * scale).toInt().coerceIn(48, 240)
        val bh = (stripH * scale).toInt().coerceIn(16, 48)
        try {
            val bmp = backdropBlurBitmap?.takeIf { !it.isRecycled && it.width == bw && it.height == bh }
                ?: Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888).also {
                    backdropBlurBitmap?.recycle()
                    backdropBlurBitmap = it
                }
            val canvas = Canvas(bmp)
            canvas.scale(bw.toFloat() / stripW.toFloat(), bh.toFloat() / stripH.toFloat())
            canvas.translate(-AndroidUtilities.dp(8f).toFloat(), -topPx.toFloat())
            root.draw(canvas)
            Utilities.stackBlurBitmap(bmp, 18)
        } catch (_: Throwable) {
            releaseBackdropBlur()
        }
    }

    private fun releaseBackdropBlur() {
        backdropBlurBitmap?.let {
            if (!it.isRecycled) it.recycle()
        }
        backdropBlurBitmap = null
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
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || chatTopGlassDrawable == null) {
            captureBackdropBlur(desiredTop)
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
        releaseBackdropBlur()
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
        releaseBackdropBlur()
    }
}
