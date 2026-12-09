package me.s0nd3r.rustgram.presence

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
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
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.AvatarDrawable
import org.telegram.ui.Components.BackupImageView
import org.telegram.ui.Components.LayoutHelper
import kotlin.math.sin

/**
 * Native Telegram-styled profile cell displaying Live Activity
 * (public voice chat, running game, or music track with artwork & app icon).
 */
class ProfileLiveActivityCell @JvmOverloads constructor(
    context: Context,
    private val resourcesProvider: Theme.ResourcesProvider? = null
) : FrameLayout(context) {

    private companion object {
        val artCache = LruCache<String, Bitmap>(24)
        val pkgIconCache = LruCache<String, Drawable>(24)
    }

    private val avatarView = BackupImageView(context)
    private val appIconView = ImageView(context)
    private val badgeIconView = ImageView(context)
    private val titleView = TextView(context)
    private val subtitleView = TextView(context)
    private val indicatorView = LiveIndicatorView(context)
    private val dividerPaint = Paint()

    private var needDivider = false
    private var currentKind = "none"
    private var boundInfo: RemotePresenceInfo? = null
    private var tickerScheduled = false
    private val iconBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = AndroidUtilities.dpf2(0.6f)
    }
    private val iconRect = RectF()

    private val tickerRunnable = object : Runnable {
        override fun run() {
            tickerScheduled = false
            val info = boundInfo ?: return
            if (isAttachedToWindow && visibility == VISIBLE && info.startedAtSec > 0L && (info.kind == "game" || info.kind == "voice")) {
                updateSubtitle(info)
                tickerScheduled = true
                postDelayed(this, 1000L)
            }
        }
    }

    private var lastBgColor = 0
    private var lastTitleColor = 0
    private var lastSubColor = 0
    private var lastDividerColor = 0
    private var lastAccentColor = 0

    init {
        setWillNotDraw(false)
        setPadding(dp(26f), dp(10f), dp(24f), dp(10f))

        avatarView.setRoundRadius(dp(10f))
        addView(avatarView, LayoutHelper.createFrame(40, 40, Gravity.LEFT or Gravity.CENTER_VERTICAL))

        appIconView.scaleType = ImageView.ScaleType.CENTER_CROP
        appIconView.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, dp(10f).toFloat())
            }
        }
        appIconView.clipToOutline = true
        addView(appIconView, LayoutHelper.createFrame(40, 40, Gravity.LEFT or Gravity.CENTER_VERTICAL))

        badgeIconView.scaleType = ImageView.ScaleType.CENTER_CROP
        badgeIconView.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        badgeIconView.clipToOutline = true
        badgeIconView.setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
        badgeIconView.visibility = GONE
        addView(badgeIconView, LayoutHelper.createFrame(18, 18f, Gravity.LEFT or Gravity.BOTTOM, 24f, 0f, 0f, 0f))

        val textContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }

        titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f)
        titleView.typeface = AndroidUtilities.bold()
        titleView.maxLines = 1
        titleView.isSingleLine = true
        titleView.ellipsize = TextUtils.TruncateAt.END
        textContainer.addView(titleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
        subtitleView.typeface = AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_REGULAR)
        subtitleView.maxLines = 1
        subtitleView.isSingleLine = true
        subtitleView.ellipsize = TextUtils.TruncateAt.END
        textContainer.addView(subtitleView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 2f, 0f, 0f))

        addView(textContainer, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.CENTER_VERTICAL, 52f, 0f, 34f, 0f))
        addView(indicatorView, LayoutHelper.createFrame(24, 24, Gravity.RIGHT or Gravity.CENTER_VERTICAL))
        updateThemeColors()
    }

    fun updateThemeColors() {
        val bg = Theme.getColor(Theme.key_windowBackgroundWhite, resourcesProvider)
        val titleCol = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider)
        val subCol = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2, resourcesProvider)
        val divCol = Theme.getColor(Theme.key_divider, resourcesProvider)
        val accentCol = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText2, resourcesProvider)
        val rimCol = if (Theme.isCurrentThemeDark()) 0x22FFFFFF else 0x12000000
        if (bg == lastBgColor && titleCol == lastTitleColor && subCol == lastSubColor && divCol == lastDividerColor && accentCol == lastAccentColor) {
            return
        }
        lastBgColor = bg
        lastTitleColor = titleCol
        lastSubColor = subCol
        lastDividerColor = divCol
        lastAccentColor = accentCol

        // Keep row background transparent so RecyclerListView.setSections() rounded card shows cleanly.
        badgeIconView.setBackgroundColor(bg)
        titleView.setTextColor(titleCol)
        subtitleView.setTextColor(subCol)
        dividerPaint.color = divCol
        iconBorderPaint.color = rimCol
        indicatorView.setAccentColor(accentCol)
    }

    private fun formatElapsed(elapsedSec: Long): String {
        val sec = elapsedSec.coerceAtLeast(0L)
        val hours = sec / 3600L
        val mins = (sec % 3600L) / 60L
        val rem = sec % 60L
        return if (hours > 0L) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", hours, mins, rem)
        } else {
            String.format(java.util.Locale.US, "%02d:%02d", mins, rem)
        }
    }

    private fun updateSubtitle(info: RemotePresenceInfo) {
        val elapsedSuffix = if (info.startedAtSec > 0L && (info.kind == "game" || info.kind == "voice")) {
            val elapsed = (System.currentTimeMillis() / 1000L - info.startedAtSec).coerceAtLeast(0L)
            " · ${formatElapsed(elapsed)}"
        } else {
            ""
        }
        subtitleView.text = if (info.kind == "voice" && info.username.isNotEmpty()) {
            "${info.subtitle} (@${info.username})$elapsedSuffix"
        } else {
            "${info.subtitle}$elapsedSuffix"
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val info = boundInfo
        if (!tickerScheduled && info != null && info.startedAtSec > 0L && (info.kind == "game" || info.kind == "voice")) {
            tickerScheduled = true
            postDelayed(tickerRunnable, 1000L)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(tickerRunnable)
        tickerScheduled = false
    }

    fun bind(info: RemotePresenceInfo?, divider: Boolean) {
        val prev = boundInfo
        if (prev != null && info != null
            && prev.kind == info.kind
            && prev.title == info.title
            && prev.subtitle == info.subtitle
            && prev.extraId == info.extraId
            && prev.username == info.username
            && (prev.artB64 == info.artB64 || info.artB64.isEmpty())
            && needDivider == divider
        ) {
            updateThemeColors()
            return
        }
        updateThemeColors()
        needDivider = divider
        boundInfo = info
        removeCallbacks(tickerRunnable)
        tickerScheduled = false
        if (info == null) {
            currentKind = "none"
            badgeIconView.visibility = GONE
            indicatorView.setMode(0)
            invalidate()
            return
        }

        currentKind = info.kind
        titleView.text = info.title.ifEmpty { info.subtitle }
        updateSubtitle(info)
        if (isAttachedToWindow && info.startedAtSec > 0L && (info.kind == "game" || info.kind == "voice")) {
            tickerScheduled = true
            postDelayed(tickerRunnable, 1000L)
        }

        val accentColor = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText2, resourcesProvider)
        val pkgIcon = loadPackageIconIfPresent(info.extraId)
        val artBmp = if (info.kind == "music" && info.artB64.isNotEmpty()) decodeMusicArt(info.artB64) else null
        if (info.kind == "voice") {
            val chatId = info.extraId.toLongOrNull() ?: 0L
            val chat: TLRPC.Chat? = if (chatId != 0L) {
                MessagesController.getInstance(UserConfig.selectedAccount).getChat(chatId)
            } else null
            if (chat != null) {
                appIconView.visibility = GONE
                badgeIconView.visibility = GONE
                avatarView.visibility = VISIBLE
                val ad = AvatarDrawable(chat)
                avatarView.setImage(ImageLocation.getForChat(chat, ImageLocation.TYPE_SMALL), "50_50", ad, chat)
            } else {
                avatarView.visibility = GONE
                badgeIconView.visibility = GONE
                appIconView.visibility = VISIBLE
                appIconView.setBackgroundColor(Theme.multAlpha(accentColor, 0.14f))
                appIconView.setImageResource(R.drawable.msg_voice_unmuted)
                appIconView.setColorFilter(accentColor)
                appIconView.setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            }
        } else if (artBmp != null) {
            avatarView.visibility = GONE
            appIconView.visibility = VISIBLE
            appIconView.clearColorFilter()
            appIconView.setPadding(0, 0, 0, 0)
            appIconView.setBackgroundColor(0)
            appIconView.setImageBitmap(artBmp)
            if (pkgIcon != null) {
                badgeIconView.visibility = VISIBLE
                badgeIconView.clearColorFilter()
                badgeIconView.setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
                badgeIconView.setImageDrawable(pkgIcon)
            } else if (info.kind == "music") {
                badgeIconView.visibility = VISIBLE
                badgeIconView.setPadding(dp(3.5f), dp(3.5f), dp(3.5f), dp(3.5f))
                badgeIconView.setColorFilter(accentColor)
                badgeIconView.setImageResource(R.drawable.files_music)
            } else {
                badgeIconView.visibility = GONE
            }
        } else if (pkgIcon != null) {
            avatarView.visibility = GONE
            appIconView.visibility = VISIBLE
            appIconView.clearColorFilter()
            appIconView.setPadding(0, 0, 0, 0)
            appIconView.setBackgroundColor(0)
            appIconView.setImageDrawable(pkgIcon)
            if (info.kind == "music") {
                badgeIconView.visibility = VISIBLE
                badgeIconView.setPadding(dp(3.5f), dp(3.5f), dp(3.5f), dp(3.5f))
                badgeIconView.setColorFilter(accentColor)
                badgeIconView.setImageResource(R.drawable.files_music)
            } else {
                badgeIconView.visibility = GONE
            }
        } else {
            avatarView.visibility = GONE
            badgeIconView.visibility = GONE
            appIconView.visibility = VISIBLE
            appIconView.setBackgroundColor(Theme.multAlpha(accentColor, 0.14f))
            val iconRes = when (info.kind) {
                "game" -> R.drawable.msg_bots
                "music" -> R.drawable.files_music
                else -> R.drawable.msg_info
            }
            appIconView.setImageResource(iconRes)
            appIconView.setColorFilter(accentColor)
            appIconView.setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
        }

        indicatorView.setMode(
            when (info.kind) {
                "music" -> 1
                "voice" -> 2
                else -> 0
            }
        )
        invalidate()
    }

    private fun decodeMusicArt(artB64: String): Bitmap? {
        val key = "${artB64.length}:${artB64.hashCode()}"
        artCache.get(key)?.let { if (!it.isRecycled) return it }
        return try {
            val bytes = Base64.decode(artB64, Base64.NO_WRAP or Base64.URL_SAFE)
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bmp != null) artCache.put(key, bmp)
            bmp
        } catch (_: Throwable) {
            null
        }
    }

    private fun loadPackageIconIfPresent(pkg: String): Drawable? {
        if (pkg.isEmpty() || pkg.all { it.isDigit() || it == '-' }) return null
        pkgIconCache.get(pkg)?.let { return it }
        return try {
            val icon = context.packageManager.getApplicationIcon(pkg)
            pkgIconCache.put(pkg, icon)
            icon
        } catch (_: Throwable) {
            null
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(dp(60f), MeasureSpec.EXACTLY)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (appIconView.visibility == VISIBLE && appIconView.width > 0) {
            iconRect.set(
                appIconView.left.toFloat() + 0.5f,
                appIconView.top.toFloat() + 0.5f,
                appIconView.right.toFloat() - 0.5f,
                appIconView.bottom.toFloat() - 0.5f
            )
            canvas.drawRoundRect(iconRect, dp(10f).toFloat(), dp(10f).toFloat(), iconBorderPaint)
        }
        if (needDivider) {
            canvas.drawLine(dp(78f).toFloat(), (measuredHeight - 1).toFloat(), (measuredWidth - dp(24f)).toFloat(), (measuredHeight - 1).toFloat(), dividerPaint)
        }
    }

    private class LiveIndicatorView(context: Context) : View(context) {
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val barRect = RectF()
        private var mode = 0 // 0=none, 1=equalizer, 2=voice live
        private var phase = 0f
        private var lastFrameMs = 0L
        private var hostWindowVisible = true

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            hostWindowVisible = visibility == VISIBLE
            if (hostWindowVisible && mode != 0 && this.visibility == VISIBLE) {
                lastFrameMs = 0L
                invalidate()
            }
        }

        fun setAccentColor(color: Int) {
            if (barPaint.color == color) return
            barPaint.color = color
            invalidate()
        }

        fun setMode(newMode: Int) {
            if (mode == newMode) return
            mode = newMode
            lastFrameMs = 0L
            visibility = if (mode == 0) GONE else VISIBLE
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            if (mode == 0) return
            val w = width.toFloat()
            val h = height.toFloat()
            if (mode == 1) {
                val nowMs = SystemClock.uptimeMillis()
                val dtSec = if (lastFrameMs > 0L) ((nowMs - lastFrameMs).coerceIn(1L, 64L) / 1000f) else 0.016f
                lastFrameMs = nowMs
                phase += dtSec * 4.5f
                // Smooth 3-bar music equalizer without erratic jitter
                val barW = dp(3f).toFloat()
                val gap = dp(2.5f).toFloat()
                val startX = (w - (barW * 3 + gap * 2)) * 0.5f
                val baseBottom = h * 0.78f
                for (i in 0 until 3) {
                    val norm = 0.42f + 0.48f * ((sin((phase + i * 1.4f).toDouble()).toFloat() + 1f) * 0.5f)
                    val bh = h * 0.58f * norm
                    val left = startX + i * (barW + gap)
                    barRect.set(left, baseBottom - bh, left + barW, baseBottom)
                    canvas.drawRoundRect(barRect, dp(1.5f).toFloat(), dp(1.5f).toFloat(), barPaint)
                }
                if (hostWindowVisible && isAttachedToWindow && visibility == VISIBLE) {
                    postInvalidateDelayed(32L)
                }
            } else if (mode == 2) {
                // Steady Telegram-style live voice dot + soft static halo (never blinks)
                val cx = w * 0.5f
                val cy = h * 0.5f
                val baseAlpha = barPaint.alpha
                barPaint.alpha = 52
                canvas.drawCircle(cx, cy, dp(8.5f).toFloat(), barPaint)
                barPaint.alpha = baseAlpha
                canvas.drawCircle(cx, cy, dp(4f).toFloat(), barPaint)
            }
        }
    }
}
