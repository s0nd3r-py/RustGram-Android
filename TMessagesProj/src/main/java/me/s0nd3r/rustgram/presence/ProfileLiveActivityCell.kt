package me.s0nd3r.rustgram.presence

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.util.Base64
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.ImageLocation
import org.telegram.messenger.LocaleController
import org.telegram.messenger.MessagesController
import org.telegram.messenger.R
import org.telegram.messenger.UserConfig
import org.telegram.messenger.Utilities
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.AvatarDrawable
import org.telegram.ui.Components.BackupImageView
import org.telegram.ui.Components.LayoutHelper

/** A regular two-line profile row; the profile owns its click action and background. */
class ProfileLiveActivityCell @JvmOverloads constructor(
    context: Context,
    private val resourcesProvider: Theme.ResourcesProvider? = null
) : FrameLayout(context), Theme.Colorable {

    private companion object {
        // Thumbnails are decoded to at most 128 px. Full keys avoid artwork hash collisions.
        val artCache = LruCache<String, Bitmap>(24)
        val pkgIconCache = LruCache<String, Drawable.ConstantState>(24)
        const val MAX_ART_ENCODED_LENGTH = 64 * 1024
    }

    private val avatarView = BackupImageView(context)
    private val imageView = ImageView(context)
    private val kindView = ImageView(context)
    private val titleView = TextView(context)
    private val subtitleView = TextView(context)
    private val textContainer = LinearLayout(context)
    private val dividerPaint = Paint()
    private var needDivider = false
    private var boundInfo: RemotePresenceInfo? = null
    private var boundAccount = -1
    private var tickerScheduled = false
    private var mediaGeneration = 0
    private var mediaLoaded = false
    private var showingPlaceholder = true
    private var accentColor = 0

    private val tickerRunnable = object : Runnable {
        override fun run() {
            tickerScheduled = false
            val info = boundInfo ?: return
            if (canTick(info)) {
                updateSubtitle(info)
                scheduleTicker()
            }
        }
    }

    init {
        setWillNotDraw(false)
        val rtl = LocaleController.isRTL
        val start = if (rtl) Gravity.RIGHT else Gravity.LEFT
        val end = if (rtl) Gravity.LEFT else Gravity.RIGHT

        avatarView.setRoundRadius(dp(8f))
        avatarView.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(avatarView, LayoutHelper.createFrame(40, 40f, start or Gravity.CENTER_VERTICAL, 16f, 12f, 16f, 12f))

        imageView.scaleType = ImageView.ScaleType.CENTER_CROP
        imageView.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, dp(8f).toFloat())
            }
        }
        imageView.clipToOutline = true
        imageView.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(imageView, LayoutHelper.createFrame(40, 40f, start or Gravity.CENTER_VERTICAL, 16f, 12f, 16f, 12f))

        textContainer.orientation = LinearLayout.VERTICAL
        textContainer.gravity = Gravity.CENTER_VERTICAL
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f)
        titleView.typeface = AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_REGULAR)
        titleView.isSingleLine = true
        titleView.ellipsize = TextUtils.TruncateAt.END
        titleView.gravity = start
        textContainer.addView(titleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))
        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
        subtitleView.typeface = AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_REGULAR)
        subtitleView.isSingleLine = true
        subtitleView.ellipsize = TextUtils.TruncateAt.END
        subtitleView.gravity = start
        textContainer.addView(subtitleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 2f, 0f, 0f))
        addView(textContainer, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.CENTER_VERTICAL,
            if (rtl) 48f else 68f, 10f, if (rtl) 68f else 48f, 10f))

        kindView.scaleType = ImageView.ScaleType.CENTER_INSIDE
        kindView.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(kindView, LayoutHelper.createFrame(20, 20f, end or Gravity.CENTER_VERTICAL, 16f, 0f, 16f, 0f))
        updateThemeColors()
    }

    override fun updateColors() = updateThemeColors()

    fun updateThemeColors() {
        accentColor = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText2, resourcesProvider)
        titleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider))
        subtitleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2, resourcesProvider))
        dividerPaint.color = Theme.getColor(Theme.key_divider, resourcesProvider)
        kindView.setColorFilter(Theme.getColor(Theme.key_windowBackgroundWhiteGrayIcon, resourcesProvider))
        if (showingPlaceholder) imageView.setColorFilter(accentColor)
        invalidate()
    }

    private fun canTick(info: RemotePresenceInfo): Boolean = isAttachedToWindow && isShown && windowVisibility == VISIBLE &&
        info.startedAtSec > 0L && (info.kind == "game" || info.kind == "voice")

    private fun scheduleTicker() {
        removeCallbacks(tickerRunnable)
        tickerScheduled = false
        val info = boundInfo ?: return
        if (canTick(info)) {
            tickerScheduled = true
            postDelayed(tickerRunnable, 1000L - System.currentTimeMillis() % 1000L)
        }
    }

    private fun updateSubtitle(info: RemotePresenceInfo) {
        val detail = if (info.kind == "voice" && info.username.isNotEmpty()) {
            listOf(info.subtitle, "@${info.username}").filter { it.isNotEmpty() }.joinToString(" · ")
        } else info.subtitle
        val text = if (info.startedAtSec > 0L && (info.kind == "game" || info.kind == "voice")) {
            val seconds = (System.currentTimeMillis() / 1000L - info.startedAtSec).coerceAtLeast(0L)
            val elapsed = if (seconds >= 3600L) {
                String.format(java.util.Locale.US, "%d:%02d:%02d", seconds / 3600L, seconds / 60L % 60L, seconds % 60L)
            } else String.format(java.util.Locale.US, "%d:%02d", seconds / 60L, seconds % 60L)
            if (detail.isEmpty()) elapsed else "$detail · $elapsed"
        } else detail
        if (subtitleView.text.toString() != text) subtitleView.text = text
        subtitleView.visibility = if (text.isEmpty()) GONE else VISIBLE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!mediaLoaded) boundInfo?.let { loadMedia(it) }
        boundInfo?.let { updateSubtitle(it) }
        scheduleTicker()
    }

    override fun onDetachedFromWindow() {
        mediaGeneration++
        removeCallbacks(tickerRunnable)
        tickerScheduled = false
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        // Android may dispatch this from the superclass constructor.
        if (tickerScheduled || isAttachedToWindow) scheduleTicker()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (tickerScheduled || isAttachedToWindow) scheduleTicker()
    }

    @JvmOverloads
    fun bind(info: RemotePresenceInfo?, divider: Boolean, account: Int = UserConfig.selectedAccount) {
        val previous = boundInfo
        // Heartbeats may omit artwork; keep it only for the same track, never the next one.
        val next = if (boundAccount == account && info != null && previous != null && info.artB64.isEmpty() &&
            info.kind == "music" && previous.kind == info.kind && previous.title == info.title &&
            previous.subtitle == info.subtitle && previous.extraId == info.extraId) {
            info.copy(artB64 = previous.artB64)
        } else info
        val mediaChanged = boundAccount != account || previous?.kind != next?.kind || previous?.extraId != next?.extraId ||
            previous?.artB64 != next?.artB64 || previous?.iconKey != next?.iconKey
        boundAccount = account
        boundInfo = next
        if (needDivider != divider) {
            needDivider = divider
            requestLayout()
        }
        updateThemeColors()
        if (next == null) {
            mediaGeneration++
            mediaLoaded = false
            titleView.text = ""
            subtitleView.text = ""
            avatarView.setImageDrawable(null)
            avatarView.visibility = GONE
            imageView.setImageDrawable(null)
            imageView.visibility = GONE
            kindView.visibility = GONE
        } else {
            titleView.text = next.title.ifEmpty { next.subtitle }
            updateSubtitle(next)
            val opensChat = next.kind == "voice" && next.username.isNotEmpty()
            kindView.setImageResource(if (opensChat) R.drawable.msg_arrowright else R.drawable.msg_info)
            kindView.scaleX = if (opensChat && LocaleController.isRTL) -1f else 1f
            kindView.visibility = VISIBLE
            if (mediaChanged || !mediaLoaded) loadMedia(next)
        }
        scheduleTicker()
    }

    private fun showPlaceholder(info: RemotePresenceInfo) {
        showingPlaceholder = true
        avatarView.setImageDrawable(null)
        avatarView.visibility = GONE
        imageView.visibility = VISIBLE
        imageView.scaleType = ImageView.ScaleType.CENTER_INSIDE
        imageView.setImageResource(when (info.kind) {
            "music" -> R.drawable.files_music
            "voice" -> R.drawable.msg_voicechat
            "game" -> R.drawable.msg_bots
            else -> R.drawable.msg_info
        })
        imageView.setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
        imageView.setColorFilter(accentColor)
    }

    private fun loadMedia(info: RemotePresenceInfo) {
        val generation = ++mediaGeneration
        mediaLoaded = false
        showPlaceholder(info)
        if (info.kind == "voice") {
            val chatId = info.extraId.toLongOrNull() ?: 0L
            val chat = if (chatId != 0L) MessagesController.getInstance(boundAccount).getChat(chatId) else null
            if (chat != null) {
                imageView.visibility = GONE
                avatarView.visibility = VISIBLE
                avatarView.imageReceiver.currentAccount = boundAccount
                avatarView.setImage(ImageLocation.getForChat(chat, ImageLocation.TYPE_SMALL), "50_50", AvatarDrawable(chat), chat)
            }
            mediaLoaded = true
            return
        }
        val appContext = context.applicationContext
        Utilities.globalQueue.postRunnable {
            val art = if (info.kind == "music") decodeMusicArt(info.artB64) else null
            val icon = if (art == null) loadPackageIcon(appContext, info.extraId) else null
            AndroidUtilities.runOnUIThread {
                if (generation != mediaGeneration || boundInfo == null || !isAttachedToWindow) return@runOnUIThread
                mediaLoaded = true
                if (art != null || icon != null) {
                    showingPlaceholder = false
                    imageView.clearColorFilter()
                    imageView.setPadding(0, 0, 0, 0)
                    imageView.scaleType = ImageView.ScaleType.CENTER_CROP
                    if (art != null) imageView.setImageBitmap(art) else imageView.setImageDrawable(icon)
                }
            }
        }
    }

    private fun decodeMusicArt(encoded: String): Bitmap? {
        if (encoded.isEmpty() || encoded.length > MAX_ART_ENCODED_LENGTH) return null
        artCache.get(encoded)?.let { if (!it.isRecycled) return it }
        return try {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP or Base64.URL_SAFE)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return null
            var sample = 1
            while (options.outWidth / sample > 128 || options.outHeight / sample > 128) sample *= 2
            options.inJustDecodeBounds = false
            options.inSampleSize = sample
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.also { artCache.put(encoded, it) }
        } catch (_: Exception) { null }
    }

    private fun loadPackageIcon(appContext: Context, pkg: String): Drawable? {
        if (pkg.isEmpty() || pkg.all { it.isDigit() || it == '-' }) return null
        pkgIconCache.get(pkg)?.let { return it.newDrawable(appContext.resources) }
        return try {
            appContext.packageManager.getApplicationIcon(pkg).also { icon ->
                icon.constantState?.let { pkgIconCache.put(pkg, it) }
            }
        } catch (_: Exception) { null }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.EXACTLY)
        // Let larger system fonts grow the row instead of clipping either line.
        super.onMeasure(width, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        super.onMeasure(width, MeasureSpec.makeMeasureSpec(maxOf(dp(64f), measuredHeight) + if (needDivider) 1 else 0, MeasureSpec.EXACTLY))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (needDivider) {
            val left = if (LocaleController.isRTL) 0f else dp(68f).toFloat()
            val right = measuredWidth.toFloat() - if (LocaleController.isRTL) dp(68f) else 0
            canvas.drawLine(left, (measuredHeight - 1).toFloat(), right, (measuredHeight - 1).toFloat(), dividerPaint)
        }
    }
}
