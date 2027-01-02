package me.s0nd3r.rustgram.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import me.s0nd3r.rustgram.core.RustAvatarShapeHelper
import me.s0nd3r.rustgram.core.RustFontController
import me.s0nd3r.rustgram.design.InterfaceStyle
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.Emoji
import org.telegram.messenger.FileLog
import org.telegram.messenger.NotificationCenter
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
import kotlin.math.ceil

class RustInAppNotificationOverlay(context: Context) : FrameLayout(context) {

    interface Delegate {
        fun onBannerClicked(account: Int, dialogId: Long, topicId: Long, messageId: Int)
    }

    private var delegate: Delegate? = null
    private val viewConfiguration = ViewConfiguration.get(context)
    private val touchSlop = viewConfiguration.scaledTouchSlop.toFloat()
    private val maxFlingVelocity = viewConfiguration.scaledMaximumFlingVelocity.toFloat()

    private val bannerContainer: LinearLayout
    private val avatarView: BackupImageView
    private val avatarDrawable = AvatarDrawable()
    private val titleView: TextView
    private val bodyView: TextView

    private val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardRect = RectF()
    private val backdropBounds = RectF()
    private val lastBackdropBounds = RectF()
    private val bannerBounds = RectF()
    private var backdropRootRef: WeakReference<View>? = null
    private var overlayParentRef: WeakReference<ViewGroup>? = null
    private var glassEngine: GlassEngine? = null
    private var glassRenderNode: GlassSourceRenderNode? = null
    private var glassDrawable: BlurredBackgroundDrawable? = null
    private var capturePending = true
    private var captureFailed = false
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureObserver: ViewTreeObserver? = null
    private val backdropPreDrawListener = ViewTreeObserver.OnPreDrawListener {
        updateGlassBeforeDraw()
        true
    }

    private var activeAccount = 0
    private var activeDialogId = 0L
    private var activeTopicId = 0L
    private var activeMessageId = 0
    private var isShowing = false
    private var isTouching = false
    private var bannerGeneration = 0L
    private var touchGeneration = -1L

    private val springY: SpringAnimation
    private val springX: SpringAnimation
    private var velocityTracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var draggingAxis = 0 // 0=none, 1=x, 2=y

    private val dismissRunnable = Runnable { hideAnimated() }

    init {
        clipChildren = false
        clipToPadding = false
        visibility = GONE

        bannerContainer = object : LinearLayout(context) {
            override fun onDraw(canvas: Canvas) {
                val w = width.toFloat()
                val h = height.toFloat()
                if (w > 0f && h > 0f) {
                    val glass = glassDrawable.takeUnless { captureFailed }
                    if (glass != null) {
                        glass.setBounds(0, 0, width, height)
                        glass.draw(canvas)
                    } else {
                        val radius = AndroidUtilities.dpf2(20f)
                        cardRect.set(0f, 0f, w, h)
                        canvas.drawRoundRect(cardRect, radius, radius, cardBgPaint)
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
                    finishDismiss()
                }
            }
        }
        springX = SpringAnimation(bannerContainer, DynamicAnimation.TRANSLATION_X, 0f).apply {
            spring = SpringForce(0f)
                .setStiffness(SpringForce.STIFFNESS_MEDIUM)
                .setDampingRatio(0.82f)
            addEndListener { _, canceled, value, _ ->
                if (!canceled && !isShowing && abs(value) > AndroidUtilities.dp(60f)) {
                    finishDismiss()
                }
            }
        }

        bannerContainer.setOnTouchListener { _, ev -> handleBannerTouch(ev) }
        updateColors()
    }

    fun setBackdropRootView(view: View?) {
        stopGlassTracking()
        // The backdrop must exclude this overlay. An ancestor would record the
        // notification into its own lens and recursively re-enter dispatchDraw.
        if (view != null && !isSeparateBackdrop(view)) return
        backdropRootRef = view?.let { WeakReference(it) }
        capturePending = true
        startGlassTracking()
    }

    fun setupLiquidGlassHost(backdropRoot: ViewGroup, overlayParent: ViewGroup) {
        stopGlassTracking()
        glassDrawable?.callback = null
        glassEngine = null
        glassRenderNode = null
        captureFailed = false
        overlayParentRef = WeakReference(overlayParent)
        setBackdropRootView(backdropRoot)

        val engine = GlassEngine()
        val colorSource = engine.createThemedColorSource {
            Theme.getColor(Theme.key_windowBackgroundWhite)
        }
        val factory = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val node = GlassSourceRenderNode(colorSource)
            node.setUnderSource(colorSource)
            node.setBlur(AndroidUtilities.dpf2(18f))
            glassRenderNode = node
            // Disabling blur switches to an opaque color source, so power saving
            // does not retain a live screen capture or shader work.
            BlurredBackgroundDrawableViewFactory(node, node, colorSource)
        } else {
            BlurredBackgroundDrawableViewFactory(colorSource)
        }
        factory.setLiquidGlassEffectAllowed(!InterfaceStyle.isModern())
        factory.setGlassEngine(engine)
        factory.setOutset(AndroidUtilities.dp(8f))
        glassEngine = engine
        glassDrawable = factory.create(
            bannerContainer,
            BlurredBackgroundProviderImpl.topPanelChatActivity(null)
        ).apply {
            setRadius(AndroidUtilities.dpf2(20f))
            callback = bannerContainer
        }
        updateColors()
        startGlassTracking()
    }

    private fun startGlassTracking() {
        if (!isAttachedToWindow || visibility != VISIBLE || windowVisibility != VISIBLE) return
        val root = backdropRootRef?.get() ?: return
        glassEngine?.setRoot(this)
        if (captureObserver == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            capturePending = true
            root.viewTreeObserver.takeIf { it.isAlive }?.let {
                it.addOnPreDrawListener(backdropPreDrawListener)
                captureObserver = it
            }
        }
    }

    private fun stopGlassTracking() {
        captureObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(backdropPreDrawListener)
        captureObserver = null
        glassEngine?.setRoot(null)
        // Release the recorded activity and its GPU surface while hidden; the
        // next notification records only the strip it needs again.
        val node = glassRenderNode
        if (node != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !node.inRecording()) {
            try {
                node.beginRecording(1, 1)
                node.endRecording()
            } catch (e: RuntimeException) {
                FileLog.e(e)
            }
            glassDrawable?.invalidateDisplayList()
        }
        captureWidth = 0
        captureHeight = 0
        capturePending = true
    }

    private fun updateGlassBeforeDraw() {
        if (visibility != VISIBLE || windowVisibility != VISIBLE) return
        val root = backdropRootRef?.get() ?: return
        if (captureFailed || !isSeparateBackdrop(root)) return
        val parent = overlayParentRef?.get() ?: return
        val glass = glassDrawable ?: return
        val settings = GlassEngine.getCurrentGlassSettings()
        glass.setGlassSettings(settings)
        if (!settings.isBlurEnabled || !isHardwareAccelerated) return
        if (!ViewPositionWatcher.computeRectInParent(root, parent, backdropBounds) ||
            !ViewPositionWatcher.computeRectInParent(bannerContainer, parent, bannerBounds)) return

        if (glass.sourceOffsetX != bannerBounds.left || glass.sourceOffsetY != bannerBounds.top) {
            glass.setSourceOffset(bannerBounds.left, bannerBounds.top)
            bannerContainer.invalidate()
        }
        val width = parent.width
        val height = ceil(maxOf(
            bannerBounds.bottom + AndroidUtilities.dp(48f),
            (AndroidUtilities.statusBarHeight + AndroidUtilities.dp(150f)).toFloat()
        )).toInt().coerceAtMost(parent.height)
        if (width <= 0 || height <= 0) return
        // The content subtree is a sibling: invalidating the banner does not
        // dirty root, so this cannot become an idle invalidation loop.
        if (root.isDirty || lastBackdropBounds != backdropBounds || captureWidth != width || captureHeight != height) {
            capturePending = true
        }
        captureWidth = width
        captureHeight = height
        if (capturePending) bannerContainer.invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        val node = glassRenderNode
        val root = backdropRootRef?.get()
        if (capturePending && !captureFailed && node != null && root != null && isSeparateBackdrop(root) &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canvas.isHardwareAccelerated &&
            GlassEngine.getCurrentGlassSettings().isBlurEnabled && !node.inRecording()) {
            val parent = overlayParentRef?.get()
            if ((captureWidth <= 0 || captureHeight <= 0) && parent != null &&
                ViewPositionWatcher.computeRectInParent(root, parent, backdropBounds) &&
                ViewPositionWatcher.computeRectInParent(bannerContainer, parent, bannerBounds)) {
                captureWidth = parent.width
                captureHeight = ceil(maxOf(
                    bannerBounds.bottom + AndroidUtilities.dp(48f),
                    (AndroidUtilities.statusBarHeight + AndroidUtilities.dp(150f)).toFloat()
                )).toInt().coerceAtMost(parent.height)
                glassDrawable?.setSourceOffset(bannerBounds.left, bannerBounds.top)
            }
            if (captureWidth > 0 && captureHeight > 0) {
                try {
                    val recording = node.beginRecording(captureWidth, captureHeight)
                    // This is a hardware recording of a sibling subtree, clipped to
                    // the notification strip. No bitmap readback or software blur.
                    recording.clipRect(0, 0, captureWidth, captureHeight)
                    recording.translate(backdropBounds.left, backdropBounds.top)
                    root.draw(recording)
                    capturePending = false
                    captureFailed = false
                    lastBackdropBounds.set(backdropBounds)
                } catch (e: RuntimeException) {
                    // Unsupported/failed driver recording falls back to the themed
                    // surface rather than retrying the same failing work every frame.
                    captureFailed = true
                    FileLog.e(e)
                } finally {
                    if (node.inRecording()) node.endRecording()
                }
                glassDrawable?.invalidateDisplayList()
            }
        }
        super.dispatchDraw(canvas)
    }

    private fun isSeparateBackdrop(view: View): Boolean {
        var ancestor: View? = this
        while (ancestor != null) {
            if (ancestor === view) return false
            ancestor = ancestor.parent as? View
        }
        return true
    }

    private fun finishDismiss() {
        springX.cancel()
        springY.cancel()
        visibility = GONE
        stopGlassTracking()
        bannerContainer.translationX = 0f
        bannerContainer.translationY = 0f
    }

    fun setDelegate(delegate: Delegate?) {
        this.delegate = delegate
    }

    fun updateColors() {
        // This host survives style changes. Restore the iOS opt-in after a
        // Material You or MIUIX launch; the engine's effective settings gate it on every style.
        if (!InterfaceStyle.isModern()) {
            glassDrawable?.setLiquidGlassEffectAllowed()
        }
        cardBgPaint.color = Theme.getColor(Theme.key_windowBackgroundWhite)
        val titleCol = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText)
        val subCol = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2)
        titleView.setTextColor(titleCol)
        bodyView.setTextColor(ColorUtils.setAlphaComponent(subCol, 0xE6))
        titleView.typeface = RustFontController.getBoldTypefaceOrNull() ?: AndroidUtilities.bold()
        bodyView.typeface = RustFontController.getRegularTypefaceOrNull() ?: AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_REGULAR)
        glassEngine?.invalidate()
        glassDrawable?.updateColors()
        capturePending = true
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
        captureFailed = false
        updateColors()
        bannerGeneration++

        activeAccount = account
        activeDialogId = dialogId
        activeTopicId = topicId
        activeMessageId = messageId

        updateBannerLayout()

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
        val wasVisible = visibility == VISIBLE
        isShowing = true
        visibility = VISIBLE
        startGlassTracking()

        bannerContainer.alpha = 1f
        if (!wasVisible && motionEnabled()) {
            bannerContainer.translationY = -AndroidUtilities.dp(110f).toFloat()
        }
        // Retarget an exiting spring in place so a replacement keeps its position and velocity.
        settleBanner()

        if (!isTouching) AndroidUtilities.runOnUIThread(dismissRunnable, 3600L)
    }

    private fun updateBannerLayout() {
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
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (isShowing) updateBannerLayout()
    }

    fun hideImmediate() {
        AndroidUtilities.cancelRunOnUIThread(dismissRunnable)
        springX.cancel()
        springY.cancel()
        isShowing = false
        bannerGeneration++
        isTouching = false
        recycleVelocityTracker()
        finishDismiss()
    }

    private fun motionEnabled(): Boolean = AndroidUtilities.getAnimatorDurationScale() > 0f

    private fun settleBanner(velocityX: Float = 0f, velocityY: Float = 0f) {
        if (!motionEnabled()) {
            springX.cancel()
            springY.cancel()
            bannerContainer.translationX = 0f
            bannerContainer.translationY = 0f
            return
        }
        moveSpring(springX, bannerContainer.translationX, 0f, velocityX)
        moveSpring(springY, bannerContainer.translationY, 0f, velocityY)
    }

    private fun moveSpring(animation: SpringAnimation, position: Float, target: Float, releaseVelocity: Float) {
        if (!animation.isRunning) {
            if (target == 0f && position == 0f && releaseVelocity == 0f) return
            animation.setStartVelocity(releaseVelocity)
        }
        animation.animateToFinalPosition(target)
    }

    private fun hideAnimated(horizontalTarget: Float = 0f, releaseVelocity: Float = 0f) {
        AndroidUtilities.cancelRunOnUIThread(dismissRunnable)
        isShowing = false
        if (!motionEnabled()) {
            finishDismiss()
        } else if (horizontalTarget != 0f) {
            moveSpring(springX, bannerContainer.translationX, horizontalTarget, releaseVelocity)
        } else {
            val target = -maxOf(bannerContainer.height + bannerContainer.top, AndroidUtilities.dp(120f)).toFloat()
            moveSpring(springY, bannerContainer.translationY, target, releaseVelocity)
        }
    }

    private fun updateBannerDrag(ev: MotionEvent) {
        val dx = ev.rawX - downX
        val dy = ev.rawY - downY
        if (draggingAxis == 0 && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
            draggingAxis = if (abs(dx) > abs(dy)) 1 else 2
        }
        if (draggingAxis == 1) {
            bannerContainer.translationX = dragStartX + dx
        } else if (draggingAxis == 2) {
            bannerContainer.translationY = dragStartY + if (dy < 0f) dy else dy * 0.2f
        }
    }

    private fun handleBannerTouch(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!isShowing) {
                    hideImmediate()
                    return true
                }
                isTouching = true
                touchGeneration = bannerGeneration
                AndroidUtilities.cancelRunOnUIThread(dismissRunnable)
                springX.cancel()
                springY.cancel()
                downX = ev.rawX
                downY = ev.rawY
                dragStartX = bannerContainer.translationX
                dragStartY = bannerContainer.translationY
                draggingAxis = 0
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(ev) }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (touchGeneration != bannerGeneration) return true
                velocityTracker?.addMovement(ev)
                updateBannerDrag(ev)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isTouching = false
                // A new notification can replace this banner between DOWN and
                // UP. That gesture must not open or dismiss the replacement.
                if (ev.actionMasked == MotionEvent.ACTION_CANCEL || touchGeneration != bannerGeneration) {
                    recycleVelocityTracker()
                    draggingAxis = 0
                    if (isShowing) {
                        settleBanner()
                        AndroidUtilities.runOnUIThread(dismissRunnable, 2800L)
                    }
                    return true
                }
                // UP can be the first sample past touch slop or the dismissal threshold.
                updateBannerDrag(ev)
                velocityTracker?.addMovement(ev)
                velocityTracker?.computeCurrentVelocity(1000, maxFlingVelocity)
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
                    hideAnimated()
                    delegate?.onBannerClicked(acc, did, tid, mid)
                } else if (draggingAxis == 1 && (abs(tx) > AndroidUtilities.dp(84f) || abs(vx) > 900f)) {
                    val dir = if (tx != 0f) if (tx > 0f) 1f else -1f else if (vx > 0f) 1f else -1f
                    val target = dir * (width.coerceAtLeast(AndroidUtilities.dp(360f)) + AndroidUtilities.dp(40f))
                    hideAnimated(target, vx)
                } else if (draggingAxis == 2 && (ty < -AndroidUtilities.dp(24f) || vy < -700f)) {
                    hideAnimated(releaseVelocity = vy)
                } else {
                    val speedY = if (ev.rawY < downY) vy else vy * 0.2f
                    settleBanner(if (draggingAxis == 1) vx else 0f, if (draggingAxis == 2) speedY else 0f)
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
        // A canceled dismissal spring cannot finish once detached. Reset the
        // visibility as well, so reattaching cannot resurrect a permanent banner.
        hideImmediate()
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startGlassTracking()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) startGlassTracking() else stopGlassTracking()
    }
}
