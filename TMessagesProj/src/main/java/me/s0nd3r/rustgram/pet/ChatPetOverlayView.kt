package me.s0nd3r.rustgram.pet

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import me.s0nd3r.rustgram.core.RustNativeBridge
import me.s0nd3r.rustgram.design.InterfaceStyle
import org.telegram.messenger.AndroidUtilities
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.ChatActionCell
import org.telegram.ui.Cells.ChatMessageCell
import org.telegram.ui.Components.RecyclerListView
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.abs

/**
 * 120/144Hz Choreographer-driven pixel-art Clawd mascot overlay powered by rustgram-core physics.
 * Uses persistent DirectByteBuffers for zero-allocation frame stepping, adaptive idle/fling throttling,
 * interactive drag-and-throw / double-tap flip gestures, and strict touch pass-through outside Clawd.
 */
open class ChatPetOverlayView @JvmOverloads constructor(
    context: Context,
    private val previewMode: Boolean = false
) : View(context) {

    companion object {
        private const val MAX_BUBBLES = 64
        private const val MAX_RECTS = 1024

        const val EVENT_MESSAGE_SENT = 1
        const val EVENT_MESSAGE_RECEIVED = 2
        const val EVENT_DOUBLE_TAP = 3

        private const val IDLE_STEP_INTERVAL_NS = 95_000_000L // ~10.5 Hz when stationary/sleeping
        private const val FLING_STEP_INTERVAL_NS = 24_000_000L // ~41 Hz while RecyclerView flings
    }

    private var nativeHandle: Long = 0L
    private var hostActive: Boolean = false
    private var choreographerRunning: Boolean = false
    private var lastFrameNs: Long = 0L
    private var lastStepNs: Long = 0L
    private var pendingScrollDy: Float = 0f
    private var scrollSettling: Boolean = false
    private var isSettledIdle: Boolean = false
    private var lastSubmittedHash: Int = 0

    private var linkedListView: RecyclerListView? = null
    private var previewContainer: android.view.ViewGroup? = null
    private var previewMessageCells: Array<ChatMessageCell>? = null
    private var topInsetProvider: (() -> Float)? = null
    private var bottomInsetProvider: (() -> Float)? = null
    private var activeFilterProvider: (() -> Boolean)? = null
    private var customAccentProvider: (() -> Int)? = null

    private var lastRectCount: Int = 0
    private val timestampBounds = FloatArray(MAX_BUBBLES * 4)
    private var timestampCount = 0
    private var overTimestamp = false
    private var hitLeft: Float = -1000f
    private var hitTop: Float = -1000f
    private var hitRight: Float = -1000f
    private var hitBottom: Float = -1000f
    private var companionVisible: Boolean = false
    private var boundDialogId: Long = 0L
    private var peerUserId: Long = 0L
    private var isDialogListSurface: Boolean = false
    private var compHitLeft: Float = -1000f
    private var compHitTop: Float = -1000f
    private var compHitRight: Float = -1000f
    private var compHitBottom: Float = -1000f

    private val spriteRenderer = PetPixelRenderer()
    private val primarySpriteController = PetAnimationController(PetRegistry.defaultPet(), preferMini = false)
    private val companionSpriteController = PetAnimationController(PetRegistry.defaultPet(), preferMini = false)
    private var primaryPetId: String = PetRegistry.DEFAULT_PET_ID
    private var companionPetId: String = PetRegistry.DEFAULT_PET_ID
    private var lastRenderMaskPrimary: Boolean = true
    private var lastRenderMaskCompanion: Boolean = true
    private var lastPetSpriteStepNs: Long = 0L

    private val petsObserver = org.telegram.messenger.NotificationCenter.NotificationCenterDelegate { _, _, _ ->
        refreshVisibility()
        refreshSelectedPets()
    }

    private var cachedUserTyping: Boolean = false
    private var cachedCompActive: Boolean = false
    private var cachedCompTyping: Boolean = false
    private var cachedPairSeed: Long = 0L
    private var cachedIsLowerId: Boolean = true
    private var cachedServerTimeSec: Double = 0.0
    private var lastMeasuredBottomInset: Float = -1f

    private class PetTouchSlot(val isCompanion: Boolean) {
        var pointerId: Int = MotionEvent.INVALID_POINTER_ID
        var dragging: Boolean = false
        var downX: Float = 0f
        var downY: Float = 0f

        val isActive: Boolean
            get() = pointerId != MotionEvent.INVALID_POINTER_ID

        fun reset() {
            pointerId = MotionEvent.INVALID_POINTER_ID
            dragging = false
        }
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val maxFlingVelocity = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()
    private var velocityTracker: VelocityTracker? = null
    private val primaryTouch = PetTouchSlot(false)
    private val companionTouch = PetTouchSlot(true)
    private val touchSlots = arrayOf(primaryTouch, companionTouch)
    private val isAnyDragging: Boolean
        get() = primaryTouch.dragging || companionTouch.dragging
    private var realtimeSyncEnabled: Boolean = false
    private var wsPacketSender: ((String) -> Unit)? = null
    private var wsBinarySender: ((ByteArray) -> Unit)? = null
    private var remotePeerJoined: Boolean = false
    private var requireRemotePeerForCompanion: Boolean = true
    private var lastTapMs: Long = 0L

    private val listWindowLoc = IntArray(2)
    private val selfWindowLoc = IntArray(2)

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
        ByteBuffer.allocateDirect(30 * 4).order(ByteOrder.nativeOrder())
    private val metaFloatBuf: FloatBuffer = metaByteBuf.asFloatBuffer()

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!choreographerRunning) return
            if (!canRunTicker()) {
                stopTicker()
                if (!shouldRender() && lastRectCount != 0) {
                    lastRectCount = 0
                    invalidate()
                }
                return
            }

            if (!isAnyDragging && abs(pendingScrollDy) < 0.01f) {
                val curBottom = bottomInsetProvider?.invoke() ?: AndroidUtilities.dp(8f).toFloat()
                if (lastMeasuredBottomInset >= 0f && abs(curBottom - lastMeasuredBottomInset) > 0.5f) {
                    isSettledIdle = false
                    lastStepNs = 0L
                }
                lastMeasuredBottomInset = curBottom
            }

            val refNs = if (lastStepNs != 0L) lastStepNs else lastFrameNs
            val dt = if (refNs == 0L) {
                0.016f
            } else {
                ((frameTimeNanos - refNs) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.05f)
            }
            lastFrameNs = frameTimeNanos
            lastStepNs = frameTimeNanos

            val needsDraw = stepSimulation(dt)
            if (needsDraw) {
                invalidate()
            }
            val ecoMode = CherrygramAppearanceConfig.petEcoMode
            val intervalNs = when {
                isAnyDragging || abs(pendingScrollDy) >= 0.01f -> if (ecoMode) FLING_STEP_INTERVAL_NS else 0L
                ecoMode -> IDLE_STEP_INTERVAL_NS
                scrollSettling -> FLING_STEP_INTERVAL_NS
                isSettledIdle -> IDLE_STEP_INTERVAL_NS
                else -> 0L
            }
            Choreographer.getInstance().postFrameCallbackDelayed(this, intervalNs / 1_000_000L)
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
        isDialogListSurface = false
        topInsetProvider = topInset
        bottomInsetProvider = bottomInset
        activeFilterProvider = {
            val m = CherrygramAppearanceConfig.clawdPetMode
            CherrygramAppearanceConfig.showPetsInChats &&
                (m == CherrygramAppearanceConfig.CLAWD_MODE_EVERYWHERE || m == CherrygramAppearanceConfig.CLAWD_MODE_CHATS_ONLY)
        }
    }

    fun bindSurface(
        topInset: () -> Float,
        bottomInset: () -> Float,
        isActiveFilter: () -> Boolean
    ) {
        linkedListView = null
        previewContainer = null
        previewMessageCells = null
        isDialogListSurface = true
        topInsetProvider = topInset
        bottomInsetProvider = bottomInset
        activeFilterProvider = {
            CherrygramAppearanceConfig.showPetsInDialogs && isActiveFilter()
        }
    }

    fun bindPreview(
        messagesContainer: android.view.ViewGroup,
        previewCells: Array<ChatMessageCell>?,
        topInset: () -> Float,
        bottomInset: () -> Float,
        isActiveFilter: () -> Boolean
    ) {
        linkedListView = null
        previewContainer = messagesContainer
        previewMessageCells = previewCells
        topInsetProvider = topInset
        bottomInsetProvider = bottomInset
        activeFilterProvider = isActiveFilter
    }

    fun setAccentProvider(provider: (() -> Int)?) {
        customAccentProvider = provider
    }

    fun setScrollSettling(settling: Boolean) {
        if (scrollSettling != settling) {
            scrollSettling = settling
            if (!settling) {
                lastStepNs = 0L
                isSettledIdle = false
                if (isAttachedToWindow && shouldRender()) {
                    startTicker()
                }
            }
        }
    }

    fun notifyScroll(dy: Int) {
        if (dy != 0) {
            // RecyclerView dy > 0 moves list contents UP on screen (-dy)
            pendingScrollDy -= dy.toFloat()
            isSettledIdle = false
            startTicker()
        }
    }

    @JvmOverloads
    fun setRealtimeTransport(
        enabled: Boolean,
        sender: ((String) -> Unit)?,
        binarySender: ((ByteArray) -> Unit)? = null
    ) {
        realtimeSyncEnabled = enabled
        wsPacketSender = sender
        wsBinarySender = binarySender
        if (!enabled) {
            remotePeerJoined = false
        }
    }

    private fun effectiveCompanionActive(): Boolean {
        if (previewMode) return cachedCompActive
        if (!CherrygramAppearanceConfig.showOtherUsersPets) return false
        if (peerUserId > 0L) {
            val peerSettings = PetSyncManager.getCachedSettingsFast(peerUserId)
            if (peerSettings != null && !peerSettings.petEnabled) return false
        }
        return if (requireRemotePeerForCompanion) {
            cachedCompActive && remotePeerJoined
        } else {
            cachedCompActive
        }
    }

    fun setPeerUserId(uid: Long) {
        if (peerUserId != uid) {
            peerUserId = uid
            refreshSelectedPets()
        }
    }

    fun refreshSelectedPets() {
        val ownPet = PetSyncManager.getSelfPet()
        primaryPetId = ownPet.id
        primarySpriteController.setPet(ownPet)
        applyControllerConfig(primarySpriteController)

        val compPet = if (peerUserId > 0L && !previewMode) {
            PetSyncManager.getCachedPetFast(peerUserId)
        } else {
            ownPet
        }
        companionPetId = compPet.id
        companionSpriteController.setPet(compPet)
        applyControllerConfig(companionSpriteController)

        syncNativeRenderMask()
        if (nativeHandle != 0L) {
            try {
                RustNativeBridge.nativePetSetCompanion(
                    nativeHandle,
                    effectiveCompanionActive(),
                    cachedCompTyping,
                    cachedPairSeed,
                    cachedIsLowerId,
                    cachedServerTimeSec
                )
            } catch (_: Throwable) {
            }
        }
        isSettledIdle = false
        lastStepNs = 0L
        invalidate()
    }

    private fun applyControllerConfig(ctrl: PetAnimationController) {
        ctrl.animationsEnabled = CherrygramAppearanceConfig.petAnimationsEnabled
        ctrl.speed = PetAnimSpeed.fromId(CherrygramAppearanceConfig.petAnimationSpeed)
        ctrl.allowExtraAnimations = CherrygramAppearanceConfig.petExtraAnimations
        ctrl.ecoMode = CherrygramAppearanceConfig.petEcoMode
    }

    private fun syncNativeRenderMask(handle: Long = nativeHandle) {
        val drawPrimary = primaryPetId == PetRegistry.DEFAULT_PET_ID
        val drawCompanion = companionPetId == PetRegistry.DEFAULT_PET_ID
        lastRenderMaskPrimary = drawPrimary
        lastRenderMaskCompanion = drawCompanion
        if (handle != 0L) {
            try {
                RustNativeBridge.nativePetSetRenderMask(handle, drawPrimary, drawCompanion)
            } catch (_: Throwable) {
            }
        }
    }

    fun setRequireRemotePeerForCompanion(required: Boolean) {
        if (requireRemotePeerForCompanion == required) return
        requireRemotePeerForCompanion = required
        if (nativeHandle != 0L) {
            try {
                RustNativeBridge.nativePetSetCompanion(
                    nativeHandle,
                    effectiveCompanionActive(),
                    cachedCompTyping,
                    cachedPairSeed,
                    cachedIsLowerId,
                    cachedServerTimeSec
                )
            } catch (_: Throwable) {
            }
        }
        isSettledIdle = false
        lastStepNs = 0L
        if (shouldRender() && isAttachedToWindow) {
            startTicker()
        }
    }

    fun setRemotePeerPresence(present: Boolean) {
        if (remotePeerJoined == present) return
        remotePeerJoined = present
        if (nativeHandle != 0L) {
            try {
                RustNativeBridge.nativePetSetCompanion(
                    nativeHandle,
                    effectiveCompanionActive(),
                    cachedCompTyping,
                    cachedPairSeed,
                    cachedIsLowerId,
                    cachedServerTimeSec
                )
            } catch (_: Throwable) {
            }
        }
        isSettledIdle = false
        lastStepNs = 0L
        if (shouldRender() && isAttachedToWindow) {
            startTicker()
        }
    }

    fun applyRemoteBinary(frameBytes: ByteArray) {
        if (nativeHandle == 0L || frameBytes.size != 16) return
        try {
            RustNativeBridge.nativePetApplyRemoteBinary(nativeHandle, frameBytes)
            isSettledIdle = false
            lastStepNs = 0L
            if (isAttachedToWindow && shouldRender()) {
                startTicker()
            }
        } catch (_: Throwable) {
        }
    }

    fun applyRemotePacket(packetJson: String) {
        if (nativeHandle == 0L || packetJson.isEmpty()) return
        try {
            RustNativeBridge.nativePetApplyRemotePacket(nativeHandle, packetJson)
            isSettledIdle = false
            lastStepNs = 0L
            if (isAttachedToWindow && shouldRender()) {
                startTicker()
            }
        } catch (_: Throwable) {
        }
    }

    fun notifyFloorChanged() {
        isSettledIdle = false
        lastStepNs = 0L
        if (isAttachedToWindow && shouldRender()) {
            startTicker()
        }
    }

    fun setUserTyping(typing: Boolean) {
        if (cachedUserTyping == typing) return
        cachedUserTyping = typing
        if (nativeHandle != 0L) {
            try {
                RustNativeBridge.nativePetSetTyping(nativeHandle, typing)
            } catch (_: Throwable) {
            }
        }
        isSettledIdle = false
        lastStepNs = 0L
        if (shouldRender() && isAttachedToWindow) {
            startTicker()
        }
    }

    fun setCompanionSync(
        active: Boolean,
        companionTyping: Boolean,
        pairSeed: Long = 0L,
        isLowerId: Boolean = true,
        serverTimeSec: Double = 0.0
    ) {
        val effActive = effectiveCompanionActive()
        val stateChanged = cachedCompActive != active || cachedCompTyping != companionTyping || cachedPairSeed != pairSeed
        cachedCompActive = active
        cachedCompTyping = companionTyping
        cachedPairSeed = pairSeed
        cachedIsLowerId = isLowerId
        cachedServerTimeSec = serverTimeSec
        val nextEffActive = effectiveCompanionActive()
        if (nativeHandle != 0L) {
            try {
                RustNativeBridge.nativePetSetCompanion(nativeHandle, nextEffActive, companionTyping, pairSeed, isLowerId, serverTimeSec)
            } catch (_: Throwable) {
            }
        }
        if (stateChanged || effActive != nextEffActive) {
            isSettledIdle = false
            lastStepNs = 0L
            if (shouldRender() && isAttachedToWindow) {
                startTicker()
            }
        }
    }

    fun notifyMessageEvent(eventKind: Int) {
        if (!shouldRender() || nativeHandle == 0L) return
        try {
            RustNativeBridge.nativePetNotifyEvent(nativeHandle, eventKind)
            isSettledIdle = false
            lastStepNs = 0L
            startTicker()
        } catch (_: Throwable) {
        }
    }

    fun resetPet() {
        if (nativeHandle != 0L) {
            try {
                RustNativeBridge.nativePetReset(nativeHandle)
            } catch (_: Throwable) {
            }
        }
        isSettledIdle = false
        lastStepNs = 0L
        startTicker()
        invalidate()
    }

    fun refreshVisibility() {
        val active = shouldRender()
        visibility = if (active || previewMode) VISIBLE else GONE
        isSettledIdle = false
        lastStepNs = 0L
        updateTickerVisibility()
        if (!active) {
            lastRectCount = 0
            invalidate()
        }
    }

    fun setBoundDialogId(dialogId: Long) {
        if (boundDialogId != dialogId) {
            boundDialogId = dialogId
            refreshVisibility()
        }
    }

    protected open fun shouldRender(): Boolean {
        if (previewMode) {
            return true
        }
        if (me.s0nd3r.rustgram.features.RustControlCenterConfig.isPetSuppressed(boundDialogId)) {
            return false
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

    private fun collectBubbles(pixelSize: Float): Int {
        timestampCount = 0
        if (previewMode) {
            val cells = previewMessageCells
            val host = previewContainer
            if (cells != null && host != null) {
                var count = 0
                for (a in cells.indices) {
                    if (count >= MAX_BUBBLES) break
                    val cell = cells[a] ?: continue
                    if (cell.visibility != VISIBLE || cell.currentBackgroundDrawable == null) continue
                    val bLeft = host.x + cell.x + cell.getBackgroundDrawableLeft().toFloat() + AndroidUtilities.dp(4f)
                    val bRight = host.x + cell.x + cell.getBackgroundDrawableRight().toFloat() - AndroidUtilities.dp(4f)
                    val bTop = host.y + cell.y + cell.getBackgroundDrawableTop().toFloat() + AndroidUtilities.dp(2f)
                    val bBottom = host.y + cell.y + cell.getBackgroundDrawableBottom().toFloat() - AndroidUtilities.dp(2f)
                    if (bRight - bLeft < AndroidUtilities.dp(40f) || bBottom - bTop < AndroidUtilities.dp(14f)) continue
                    val base = count * 4
                    bubblesFloatBuf.put(base, bLeft)
                    bubblesFloatBuf.put(base + 1, bTop)
                    bubblesFloatBuf.put(base + 2, bRight)
                    bubblesFloatBuf.put(base + 3, bBottom)
                    bubbleIdsIntBuf.put(count, -(a + 1))
                    count++
                }
                return count
            }
            return 0
        }

        val listView = linkedListView ?: return 0
        listView.getLocationInWindow(listWindowLoc)
        this.getLocationInWindow(selfWindowLoc)
        val offsetX = (listWindowLoc[0] - selfWindowLoc[0]).toFloat()
        val offsetY = (listWindowLoc[1] - selfWindowLoc[1]).toFloat()

        val childCount = listView.childCount
        val protectTimes = InterfaceStyle.isMaterial()
        var count = 0
        for (i in 0 until childCount) {
            if (count >= MAX_BUBBLES) break
            val child = listView.getChildAt(i)
            if (child.visibility != VISIBLE) continue
            if (child is ChatActionCell) {
                val date = child.messageObject ?: continue
                if (!date.isDateObject || child.height <= 0) continue
                // Include the date in native headroom checks, even before its first draw.
                val left = child.boundsLeft
                val right = child.boundsRight
                val x = offsetX + child.x
                val y = offsetY + child.y
                val base = count * 4
                bubblesFloatBuf.put(base, x + if (right > left) left else 0)
                bubblesFloatBuf.put(base + 1, y)
                bubblesFloatBuf.put(base + 2, x + if (right > left) right else child.width)
                bubblesFloatBuf.put(base + 3, y + child.height)
                bubbleIdsIntBuf.put(count, Int.MIN_VALUE or date.stableId)
                count++
                continue
            }
            if (child !is ChatMessageCell) continue
            val msgObj = child.messageObject
            if (msgObj != null && (msgObj.shouldDrawWithoutBackground() || msgObj.isDateObject)) {
                continue
            }

            val bLeft: Float
            val bRight: Float
            val bTop: Float
            val bBottom: Float
            val childX = offsetX + child.x
            val childY = offsetY + child.y
            if (protectTimes && timestampCount < MAX_BUBBLES && msgObj != null && child.timeLayout != null && child.timeWidth > 0) {
                val index = timestampCount * 4
                val left = childX + child.getTimeX()
                val top = childY + child.getTimeY()
                timestampBounds[index] = left
                timestampBounds[index + 1] = top
                timestampBounds[index + 2] = left + child.timeWidth
                timestampBounds[index + 3] = top + child.timeLayout.height
                timestampCount++
            }

            if (child.isPetBubbleValid) {
                bLeft = childX + child.petBubbleLeft
                bTop = childY + child.petBubbleTop
                bRight = childX + child.petBubbleRight
                bBottom = childY + child.petBubbleBottom
            } else {
                val drawable = child.currentBackgroundDrawable ?: continue
                bLeft = childX + child.getBackgroundDrawableLeft().toFloat() + AndroidUtilities.dp(4f)
                bRight = childX + child.getBackgroundDrawableRight().toFloat() - AndroidUtilities.dp(4f)
                bTop = childY + child.getBackgroundDrawableTop().toFloat() + AndroidUtilities.dp(1.5f)
                bBottom = childY + child.getBackgroundDrawableBottom().toFloat() - AndroidUtilities.dp(2f)
                if (drawable.bounds == null) continue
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

    private fun coversTimestamp(left: Float, top: Float, right: Float, bottom: Float, margin: Float): Boolean {
        for (i in 0 until timestampCount) {
            val p = i * 4
            if (right + margin > timestampBounds[p] && left - margin < timestampBounds[p + 2] &&
                bottom + margin > timestampBounds[p + 1] && top < timestampBounds[p + 3]) return true
        }
        return false
    }

    private fun stepSimulation(dtSec: Float): Boolean {
        if (nativeHandle == 0L || width <= 0 || height <= 0) return false
        val pixelSize = resolvePixelSize()
        val bubbleCount = collectBubbles(pixelSize)
        val scrollDy = pendingScrollDy
        pendingScrollDy = 0f

        val topInset = topInsetProvider?.invoke() ?: 0f
        val bottomInset = bottomInsetProvider?.invoke() ?: AndroidUtilities.dp(8f).toFloat()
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

        val newCount = rects.coerceIn(0, MAX_RECTS)
        hitLeft = metaFloatBuf.get(0)
        hitTop = metaFloatBuf.get(1)
        hitRight = metaFloatBuf.get(2)
        hitBottom = metaFloatBuf.get(3)
        val primaryPhysState = metaFloatBuf.get(9).toInt()
        isSettledIdle = metaFloatBuf.get(10) > 0.5f
        companionVisible = metaFloatBuf.get(11) > 0.5f
        if (companionVisible) {
            compHitLeft = metaFloatBuf.get(12)
            compHitTop = metaFloatBuf.get(13)
            compHitRight = metaFloatBuf.get(14)
            compHitBottom = metaFloatBuf.get(15)
        } else {
            compHitLeft = -1000f
            compHitTop = -1000f
            compHitRight = -1000f
            compHitBottom = -1000f
        }

        val spriteDtMs = (dtSec * 1000f).toLong().coerceIn(1L, 120L)
        var spriteChanged = false
        if (!lastRenderMaskPrimary) {
            applyControllerConfig(primarySpriteController)
            val mapped = mapPhysicsStateToPetAnim(primaryPhysState)
            if (primarySpriteController.state != mapped) {
                primarySpriteController.setState(mapped)
                spriteChanged = true
            }
            if (primarySpriteController.advance(spriteDtMs)) spriteChanged = true
        }
        if (companionVisible && !lastRenderMaskCompanion) {
            applyControllerConfig(companionSpriteController)
            val compPhysState = metaFloatBuf.get(23).toInt()
            val mappedComp = mapPhysicsStateToPetAnim(compPhysState)
            if (companionSpriteController.state != mappedComp) {
                companionSpriteController.setState(mappedComp)
                spriteChanged = true
            }
            if (companionSpriteController.advance(spriteDtMs)) spriteChanged = true
        }

        var hash = newCount * 31 + hitLeft.toBits() + hitTop.toBits() * 7 + metaFloatBuf.get(9).toBits() * 13 +
            (if (companionVisible) compHitLeft.toBits() * 19 + compHitTop.toBits() * 23 else 0)
        if (newCount > 0) {
            hash = hash * 31 + rectsFloatBuf.get(0).toBits() + colorsIntBuf.get(0)
            val mid = (newCount / 2) * 4
            hash = hash * 31 + rectsFloatBuf.get(mid).toBits() + colorsIntBuf.get(mid / 4)
            val lastIdx = (newCount - 1) * 4
            hash = hash * 31 + rectsFloatBuf.get(lastIdx + 1).toBits() + colorsIntBuf.get(newCount - 1)
        }
        // Leave the native trajectory and touch targets intact. Include the moving magnifier.
        val margin = 5f * pixelSize
        val overlaps = timestampCount > 0 && !isAnyDragging &&
            (coversTimestamp(hitLeft, hitTop, hitRight, hitBottom, margin) ||
                companionVisible && coversTimestamp(compHitLeft, compHitTop, compHitRight, compHitBottom, margin))
        val changed = spriteChanged || overlaps != overTimestamp || newCount != lastRectCount || hash != lastSubmittedHash || isAnyDragging || abs(scrollDy) > 0.01f
        overTimestamp = overlaps
        lastRectCount = newCount
        lastSubmittedHash = hash
        return changed
    }

    private fun mapPhysicsStateToPetAnim(physState: Int): PetAnimState {
        return when (physState) {
            1 -> PetAnimState.WALK // Walk
            2, 3, 4, 13 -> PetAnimState.JUMP // Jump / Fall / Parachute / Spin
            5 -> PetAnimState.SLEEP // Sleep (with nightcap + Zzz)
            6, 7, 16, 17 -> PetAnimState.HAPPY // Dance / Wave / Celebrate / Social
            8 -> PetAnimState.HAPPY // Carried
            else -> PetAnimState.IDLE // Idle / Laptop / Inspect / Read / Coffee / Peek / Stretch
        }
    }

    private fun drawShadowFromMeta(canvas: Canvas, baseIdx: Int) {
        val sAlpha = metaFloatBuf.get(baseIdx + 4).toInt().coerceIn(0, 255)
        if (sAlpha <= 0) return
        val sCx = metaFloatBuf.get(baseIdx)
        val sCy = metaFloatBuf.get(baseIdx + 1)
        val sRx = metaFloatBuf.get(baseIdx + 2)
        val sRy = metaFloatBuf.get(baseIdx + 3)
        shadowPaint.alpha = sAlpha
        shadowRect.set(sCx - sRx, sCy - sRy, sCx + sRx, sCy + sRy)
        canvas.drawOval(shadowRect, shadowPaint)
    }

    override fun onDraw(canvas: Canvas) {
        if (!shouldRender()) {
            return
        }
        val hasCustomPrimary = !lastRenderMaskPrimary && hitRight > hitLeft
        val hasCustomCompanion = companionVisible && !lastRenderMaskCompanion && compHitRight > compHitLeft
        if (lastRectCount <= 0 && !hasCustomPrimary && !hasCustomCompanion) {
            return
        }
        if (companionVisible) {
            drawShadowFromMeta(canvas, 16)
        }
        drawShadowFromMeta(canvas, 4)

        val idlePct = when {
            overTimestamp -> 15
            isSettledIdle -> CherrygramAppearanceConfig.petIdleOpacityPct.coerceIn(25, 100)
            else -> 100
        }

        // Draw custom pet bodies FIRST so Rust-emitted props (nightcap, glasses, page, coffee,
        // laptop glow, magnifier, parachute/umbrella) and particles (Zzz, hearts, notes, sparkles)
        // layer cleanly ON TOP just like Clawd.
        val spritePx = (resolvePixelSize() * 1.9f).coerceAtLeast(2f)
        if (hasCustomCompanion) {
            val set = companionSpriteController.pet.spriteSetFor(false)
            val facingLeft = metaFloatBuf.get(22) > 0.5f
            val cx = metaFloatBuf.get(27).takeIf { it > 0f } ?: ((compHitLeft + compHitRight) * 0.5f)
            val by = metaFloatBuf.get(28).takeIf { it > 0f } ?: compHitBottom
            val sy = metaFloatBuf.get(29).takeIf { it in 0.5f..1.5f } ?: 1f
            spriteRenderer.drawAtBottomCenter(
                canvas = canvas,
                frame = companionSpriteController.currentFrame(),
                baseWidth = set.baseWidth,
                baseHeight = set.baseHeight,
                centerX = cx,
                bottomY = by,
                pixelSize = spritePx,
                facingRight = !facingLeft,
                alphaPct = idlePct,
                scaleY = sy
            )
        }
        if (hasCustomPrimary) {
            val set = primarySpriteController.pet.spriteSetFor(false)
            val facingLeft = metaFloatBuf.get(21) > 0.5f
            val cx = metaFloatBuf.get(24).takeIf { it > 0f } ?: ((hitLeft + hitRight) * 0.5f)
            val by = metaFloatBuf.get(25).takeIf { it > 0f } ?: hitBottom
            val sy = metaFloatBuf.get(26).takeIf { it in 0.5f..1.5f } ?: 1f
            spriteRenderer.drawAtBottomCenter(
                canvas = canvas,
                frame = primarySpriteController.currentFrame(),
                baseWidth = set.baseWidth,
                baseHeight = set.baseHeight,
                centerX = cx,
                bottomY = by,
                pixelSize = spritePx,
                facingRight = !facingLeft,
                alphaPct = idlePct,
                scaleY = sy
            )
        }

        for (i in 0 until lastRectCount) {
            val base = i * 4
            var col = colorsIntBuf.get(i)
            if (idlePct < 100) {
                val origAlpha = (col ushr 24) and 0xFF
                val scaledAlpha = (origAlpha * idlePct) / 100
                col = (col and 0x00FFFFFF) or (scaledAlpha shl 24)
            }
            pixelPaint.color = col
            canvas.drawRect(
                rectsFloatBuf.get(base),
                rectsFloatBuf.get(base + 1),
                rectsFloatBuf.get(base + 2),
                rectsFloatBuf.get(base + 3),
                pixelPaint
            )
        }
    }

    private fun findFreeSlotAt(x: Float, y: Float, slopHit: Float): PetTouchSlot? {
        val insidePrimary = x >= (hitLeft - slopHit) && x <= (hitRight + slopHit)
                && y >= (hitTop - slopHit) && y <= (hitBottom + slopHit)
        val insideCompanion = companionVisible
                && x >= (compHitLeft - slopHit) && x <= (compHitRight + slopHit)
                && y >= (compHitTop - slopHit) && y <= (compHitBottom + slopHit)
        if (insidePrimary && !primaryTouch.isActive) return primaryTouch
        if (insideCompanion && !companionTouch.isActive) return companionTouch
        return null
    }

    private fun finishSlotTouch(slot: PetTouchSlot, event: MotionEvent, pointerIndex: Int, canceled: Boolean) {
        val wasDragging = slot.dragging
        val pointerId = slot.pointerId
        val x = if (pointerIndex >= 0 && pointerIndex < event.pointerCount) event.getX(pointerIndex) else slot.downX
        val y = if (pointerIndex >= 0 && pointerIndex < event.pointerCount) event.getY(pointerIndex) else slot.downY
        slot.reset()

        if (wasDragging) {
            var vx = 0f
            var vy = 0f
            velocityTracker?.let { vt ->
                vt.addMovement(event)
                vt.computeCurrentVelocity(1000, maxFlingVelocity)
                vx = vt.getXVelocity(pointerId)
                vy = vt.getYVelocity(pointerId)
            }
            try {
                if (nativeHandle != 0L) {
                    RustNativeBridge.nativePetDragEndTarget(nativeHandle, slot.isCompanion, vx, vy)
                    if (realtimeSyncEnabled) {
                        val binSender = wsBinarySender
                        val sender = wsPacketSender
                        if (width > 0 && height > 0) {
                            val topI = topInsetProvider?.invoke() ?: 0f
                            val botI = bottomInsetProvider?.invoke() ?: AndroidUtilities.dp(8f).toFloat()
                            val floorY = (height.toFloat() - botI).coerceAtLeast(topI + 48f)
                            if (binSender != null) {
                                val bin = RustNativeBridge.nativePetBuildThrowBinary(slot.isCompanion, x, y, vx, vy, width.toFloat(), topI, floorY)
                                if (bin != null) binSender(bin)
                            } else if (sender != null) {
                                val pkt = RustNativeBridge.nativePetBuildThrowJson(slot.isCompanion, x, y, vx, vy, width.toFloat(), topI, floorY)
                                sender(pkt)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        } else if (!canceled) {
            val now = android.os.SystemClock.uptimeMillis()
            val isDouble = (now - lastTapMs) < 320L
            lastTapMs = if (isDouble) 0L else now
            try {
                if (nativeHandle != 0L) {
                    if (isDouble && !slot.isCompanion) {
                        RustNativeBridge.nativePetNotifyEvent(nativeHandle, EVENT_DOUBLE_TAP)
                    } else if (slot.isCompanion) {
                        RustNativeBridge.nativePetTapCompanion(nativeHandle)
                        if (realtimeSyncEnabled) {
                            val binSender = wsBinarySender
                            if (binSender != null) {
                                val bin = RustNativeBridge.nativePetBuildTapBinary()
                                if (bin != null) binSender(bin)
                            } else {
                                wsPacketSender?.invoke("{\"type\":\"tap_peer\"}")
                            }
                        }
                    } else {
                        RustNativeBridge.nativePetTap(nativeHandle)
                    }
                }
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            } catch (_: Throwable) {
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val hasRenderablePet = lastRectCount > 0 || (!lastRenderMaskPrimary && hitRight > hitLeft) ||
            (companionVisible && !lastRenderMaskCompanion && compHitRight > compHitLeft)
        if (!canRunTicker() || !hasRenderablePet) {
            return false
        }
        val slopHit = AndroidUtilities.dp(12f).toFloat()
        val hasActive = primaryTouch.isActive || companionTouch.isActive

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                primaryTouch.reset()
                companionTouch.reset()
                val x = event.x
                val y = event.y
                val matched = findFreeSlotAt(x, y, slopHit)
                val slot = matched ?: if (previewMode) primaryTouch else return false
                slot.pointerId = event.getPointerId(0)
                slot.downX = x
                slot.downY = y
                slot.dragging = false
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().apply {
                    addMovement(event)
                }
                isSettledIdle = false
                lastStepNs = 0L
                startTicker()
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                val x = event.getX(idx)
                val y = event.getY(idx)
                val slot = findFreeSlotAt(x, y, slopHit)
                if (slot != null) {
                    slot.pointerId = event.getPointerId(idx)
                    slot.downX = x
                    slot.downY = y
                    slot.dragging = false
                    if (velocityTracker == null) {
                        velocityTracker = VelocityTracker.obtain()
                    }
                    velocityTracker?.addMovement(event)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    isSettledIdle = false
                    lastStepNs = 0L
                    startTicker()
                    return true
                }
                return hasActive
            }
            MotionEvent.ACTION_MOVE -> {
                if (!hasActive) return false
                velocityTracker?.addMovement(event)
                for (slot in touchSlots) {
                    if (!slot.isActive) continue
                    val idx = event.findPointerIndex(slot.pointerId)
                    if (idx < 0) continue
                    val x = event.getX(idx)
                    val y = event.getY(idx)
                    if (!slot.dragging) {
                        val dist = kotlin.math.hypot((x - slot.downX).toDouble(), (y - slot.downY).toDouble()).toFloat()
                        if (dist > touchSlop) {
                            slot.dragging = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                            try {
                                if (nativeHandle != 0L) {
                                    RustNativeBridge.nativePetDragStartTarget(nativeHandle, slot.isCompanion, x, y)
                                }
                                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            } catch (_: Throwable) {
                            }
                        }
                    }
                    if (slot.dragging && nativeHandle != 0L) {
                        try {
                            RustNativeBridge.nativePetDragMoveTarget(nativeHandle, slot.isCompanion, x, y)
                            if (realtimeSyncEnabled) {
                                val binSender = wsBinarySender
                                val sender = wsPacketSender
                                if (width > 0 && height > 0) {
                                    val topI = topInsetProvider?.invoke() ?: 0f
                                    val botI = bottomInsetProvider?.invoke() ?: AndroidUtilities.dp(8f).toFloat()
                                    val floorY = (height.toFloat() - botI).coerceAtLeast(topI + 48f)
                                    if (binSender != null) {
                                        val bin = RustNativeBridge.nativePetBuildGrabBinary(slot.isCompanion, x, y, width.toFloat(), topI, floorY)
                                        if (bin != null) binSender(bin)
                                    } else if (sender != null) {
                                        val pkt = RustNativeBridge.nativePetBuildGrabJson(slot.isCompanion, x, y, width.toFloat(), topI, floorY)
                                        if (pkt != null) sender(pkt)
                                    }
                                }
                            }
                        } catch (_: Throwable) {
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                val pid = event.getPointerId(idx)
                val slot = touchSlots.firstOrNull { it.pointerId == pid }
                if (slot != null) {
                    finishSlotTouch(slot, event, idx, canceled = false)
                    val stillActive = primaryTouch.isActive || companionTouch.isActive
                    if (!stillActive) {
                        velocityTracker?.recycle()
                        velocityTracker = null
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                    isSettledIdle = false
                    lastStepNs = 0L
                    startTicker()
                    return true
                }
                return hasActive
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!hasActive) return false
                val canceled = event.actionMasked == MotionEvent.ACTION_CANCEL
                for (slot in touchSlots) {
                    if (slot.isActive) {
                        val idx = event.findPointerIndex(slot.pointerId)
                        finishSlotTouch(slot, event, idx, canceled)
                    }
                }
                velocityTracker?.recycle()
                velocityTracker = null
                parent?.requestDisallowInterceptTouchEvent(false)
                isSettledIdle = false
                lastStepNs = 0L
                startTicker()
                return true
            }
        }
        return hasActive
    }

    private fun ensureHandle() {
        if (nativeHandle == 0L) {
            nativeHandle = try {
                RustNativeBridge.nativePetCreate((System.nanoTime() and 0x7FFF_FFFFL).toInt()).also { h ->
                    if (h != 0L) {
                        if (cachedUserTyping) {
                            RustNativeBridge.nativePetSetTyping(h, true)
                        }
                        val compActive = effectiveCompanionActive()
                        if (compActive || cachedPairSeed != 0L) {
                            RustNativeBridge.nativePetSetCompanion(h, compActive, cachedCompTyping, cachedPairSeed, cachedIsLowerId, cachedServerTimeSec)
                        }
                        syncNativeRenderMask(h)
                    }
                }
            } catch (_: Throwable) {
                0L
            }
        }
    }

    /**
     * Owners must forward resume/pause, including their current state when creating this view late.
     * Attachment and visibility never override this state; new views stay inactive until resumed.
     */
    fun setHostActive(active: Boolean) {
        if (hostActive == active) return
        hostActive = active
        lastFrameNs = 0L
        lastStepNs = 0L
        isSettledIdle = false
        updateTickerVisibility()
    }

    private fun isSurfaceVisible(): Boolean =
        isAttachedToWindow && isShown && windowVisibility == VISIBLE

    private fun canRunTicker(): Boolean =
        hostActive && isSurfaceVisible() && shouldRender() &&
            CherrygramAppearanceConfig.petAnimationsEnabled &&
            (!previewMode || CherrygramAppearanceConfig.clawdPetMode != CherrygramAppearanceConfig.CLAWD_MODE_OFF)

    private fun updateTickerVisibility() {
        if (canRunTicker()) {
            startTicker()
        } else {
            stopTicker()
            // Keep the disabled settings preview visible at its configured alpha, without animating.
            if (hostActive && isSurfaceVisible() && shouldRender() && width > 0 && height > 0 &&
                (previewMode || !CherrygramAppearanceConfig.petAnimationsEnabled)
            ) {
                ensureHandle()
                stepSimulation(0.016f)
                invalidate()
            }
        }
    }

    private fun startTicker() {
        if (!canRunTicker()) {
            stopTicker()
            return
        }
        ensureHandle()
        if (!choreographerRunning) {
            choreographerRunning = true
            lastFrameNs = 0L
            lastStepNs = 0L
        }
        // An interaction must not wait behind an already scheduled idle callback.
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        Choreographer.getInstance().postFrameCallback(frameCallback)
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
            isSettledIdle = false
            lastStepNs = 0L
            updateTickerVisibility()
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        PetRegistry.preloadAsync()
        org.telegram.messenger.NotificationCenter.getGlobalInstance()
            .addObserver(petsObserver, org.telegram.messenger.NotificationCenter.rustGramPetsUpdated)
        refreshSelectedPets()
        updateTickerVisibility()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateTickerVisibility()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateTickerVisibility()
    }

    override fun onDetachedFromWindow() {
        org.telegram.messenger.NotificationCenter.getGlobalInstance()
            .removeObserver(petsObserver, org.telegram.messenger.NotificationCenter.rustGramPetsUpdated)
        stopTicker()
        velocityTracker?.recycle()
        velocityTracker = null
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
