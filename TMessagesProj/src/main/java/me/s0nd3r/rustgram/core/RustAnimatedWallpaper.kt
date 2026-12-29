package me.s0nd3r.rustgram.core

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.AndroidUtilities.dp
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.AnimatedFileDrawable
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.LayoutHelper
import java.io.File
import java.io.FileOutputStream

/**
 * Manages a user-selected animated chat wallpaper (MP4 / GIF / WebM) with
 * persistent pan/zoom/dim transform and lifecycle-safe playback.
 */
object RustAnimatedWallpaper {

    private const val PREFS_NAME = "rustgram_animated_wallpaper"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_EXT = "file_ext"
    private const val KEY_SCALE = "scale"
    private const val KEY_OFFSET_X = "offset_x"
    private const val KEY_OFFSET_Y = "offset_y"
    private const val KEY_DIM = "dim_alpha"
    private const val MAX_FILE_BYTES = 48L * 1024L * 1024L

    @Volatile
    private var cachedEnabled: Boolean? = null

    @Volatile
    private var versionCounter: Int = 0

    @JvmStatic
    fun getVersion(): Int = versionCounter

    private fun prefs(ctx: Context = ApplicationLoader.applicationContext) =
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @JvmStatic
    fun getWallpaperFile(ctx: Context = ApplicationLoader.applicationContext): File {
        val ext = prefs(ctx).getString(KEY_EXT, "mp4").orEmpty().ifBlank { "mp4" }
        return File(File(ctx.filesDir, "custom_assets"), "animated_wallpaper.$ext")
    }

    @Volatile private var cachedHasFile: Boolean? = null

    @JvmStatic
    fun hasWallpaperFile(): Boolean {
        cachedHasFile?.let { return it }
        val ctx = ApplicationLoader.applicationContext ?: return false
        val value = getWallpaperFile(ctx).isFile
        cachedHasFile = value
        return value
    }

    @JvmStatic
    fun isEnabled(): Boolean {
        val cached = cachedEnabled
        if (cached != null) return cached
        val ctx = ApplicationLoader.applicationContext ?: return false
        val value = prefs(ctx).getBoolean(KEY_ENABLED, false) && getWallpaperFile(ctx).isFile
        cachedEnabled = value
        return value
    }

    @JvmStatic
    fun setEnabled(enabled: Boolean) {
        val ctx = ApplicationLoader.applicationContext ?: return
        val actual = enabled && getWallpaperFile(ctx).isFile
        prefs(ctx).edit().putBoolean(KEY_ENABLED, actual).apply()
        cachedEnabled = actual
        versionCounter++
    }

    @JvmStatic
    fun getScale(): Float = safeFloat(KEY_SCALE, 1.0f).coerceIn(1.0f, 3.0f)

    @JvmStatic
    fun getOffsetX(): Float = safeFloat(KEY_OFFSET_X, 0.0f).coerceIn(-1.0f, 1.0f)

    @JvmStatic
    fun getOffsetY(): Float = safeFloat(KEY_OFFSET_Y, 0.0f).coerceIn(-1.0f, 1.0f)

    @JvmStatic
    fun getDimAlpha(): Float = safeFloat(KEY_DIM, 0.18f).coerceIn(0.0f, 0.75f)

    private fun safeFloat(key: String, default: Float): Float {
        val ctx = ApplicationLoader.applicationContext ?: return default
        val p = prefs(ctx)
        return try {
            p.getFloat(key, default)
        } catch (_: ClassCastException) {
            val healed = runCatching { p.getInt(key, default.toInt()).toFloat() }.getOrDefault(default)
            p.edit().putFloat(key, healed).apply()
            healed
        }
    }

    @JvmStatic
    fun saveTransform(scale: Float, offsetX: Float, offsetY: Float, dimAlpha: Float) {
        val ctx = ApplicationLoader.applicationContext ?: return
        prefs(ctx).edit()
            .putFloat(KEY_SCALE, scale.coerceIn(1.0f, 3.0f))
            .putFloat(KEY_OFFSET_X, offsetX.coerceIn(-1.0f, 1.0f))
            .putFloat(KEY_OFFSET_Y, offsetY.coerceIn(-1.0f, 1.0f))
            .putFloat(KEY_DIM, dimAlpha.coerceIn(0.0f, 0.75f))
            .apply()
        versionCounter++
    }

    @JvmStatic
    fun clearWallpaper() {
        val ctx = ApplicationLoader.applicationContext ?: return
        runCatching { getWallpaperFile(ctx).delete() }
        prefs(ctx).edit()
            .putBoolean(KEY_ENABLED, false)
            .putFloat(KEY_SCALE, 1.0f)
            .putFloat(KEY_OFFSET_X, 0.0f)
            .putFloat(KEY_OFFSET_Y, 0.0f)
            .putFloat(KEY_DIM, 0.18f)
            .apply()
        cachedEnabled = false
        cachedHasFile = false
        versionCounter++
    }

    @JvmStatic
    fun importFromUri(context: Context, uri: Uri, extHint: String? = null): Boolean {
        return try {
            val mime = context.contentResolver.getType(uri)?.lowercase().orEmpty()
            val ext = when {
                !extHint.isNullOrBlank() -> extHint.lowercase().trimStart('.')
                mime.contains("gif") -> "gif"
                mime.contains("webm") -> "webm"
                else -> "mp4"
            }
            val dir = File(context.filesDir, "custom_assets")
            dir.mkdirs()
            val oldFile = getWallpaperFile(context)
            val temp = File(dir, "animated_wallpaper_tmp.$ext")
            var total = 0L
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(temp).use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_FILE_BYTES) {
                            temp.delete()
                            return false
                        }
                        out.write(buf, 0, n)
                    }
                    out.flush()
                }
            } ?: return false
            if (total == 0L) {
                temp.delete()
                return false
            }
            if (oldFile.exists() && oldFile.absolutePath != File(dir, "animated_wallpaper.$ext").absolutePath) {
                oldFile.delete()
            }
            val target = File(dir, "animated_wallpaper.$ext")
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            prefs(context).edit()
                .putString(KEY_EXT, ext)
                .putBoolean(KEY_ENABLED, true)
                .putFloat(KEY_SCALE, 1.0f)
                .putFloat(KEY_OFFSET_X, 0.0f)
                .putFloat(KEY_OFFSET_Y, 0.0f)
                .apply()
            cachedEnabled = true
            cachedHasFile = true
            versionCounter++
            true
        } catch (t: Throwable) {
            FileLog.e(t)
            false
        }
    }

    private val wallpaperReceivers = java.util.WeakHashMap<AnimatedFileDrawable, org.telegram.messenger.ImageReceiver>()

    @JvmStatic
    fun createDrawable(parentView: View?, targetW: Int, targetH: Int): AnimatedFileDrawable? {
        val ctx = ApplicationLoader.applicationContext ?: return null
        val file = getWallpaperFile(ctx)
        if (!file.isFile) return null
        return try {
            val w = targetW.coerceAtLeast(360).coerceAtMost(1080)
            val h = targetH.coerceAtLeast(640).coerceAtMost(1920)
            AnimatedFileDrawable(file, true, 0L, 0, null, null, null, 0L, 0, false, w, h, null, 0, true).apply {
                setAllowDecodeSingleFrame(true)
                if (parentView != null) {
                    setParentView(parentView)
                    // AnimatedFileDrawable invalidates via ImageReceiver parents and checks
                    // isAttachedToWindow() on loop wrap; without setInvalidateAll(true) the
                    // rect is empty (0,0,0,0) and without onAttachedToWindow() playback stops
                    // permanently after the first loop.
                    val receiver = org.telegram.messenger.ImageReceiver(parentView)
                    receiver.setInvalidateAll(true)
                    receiver.ignoreNotifications = true
                    receiver.animatedFileDrawableRepeatMaxCount = 0
                    addParent(receiver)
                    synchronized(wallpaperReceivers) {
                        wallpaperReceivers[this] = receiver
                    }
                }
            }
        } catch (t: Throwable) {
            FileLog.e(t)
            null
        }
    }

    @JvmStatic
    fun attachAndStart(drawable: AnimatedFileDrawable?) {
        if (drawable == null) return
        val receiver = synchronized(wallpaperReceivers) { wallpaperReceivers[drawable] }
        if (receiver != null) {
            receiver.animatedFileDrawableRepeatMaxCount = 0
            receiver.onAttachedToWindow()
            drawable.addParent(receiver)
        }
        drawable.start()
    }

    @JvmStatic
    fun detachAndRecycle(drawable: AnimatedFileDrawable?) {
        if (drawable == null) return
        val receiver = synchronized(wallpaperReceivers) { wallpaperReceivers.remove(drawable) }
        if (receiver != null) {
            drawable.removeParent(receiver)
            receiver.onDetachedFromWindow()
        }
        drawable.recycle()
    }

    @JvmStatic
    fun drawScaled(
        canvas: Canvas,
        drawable: AnimatedFileDrawable,
        viewW: Int,
        viewH: Int,
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        dimAlpha: Float,
        dimPaint: Paint
    ) {
        if (viewW <= 0 || viewH <= 0) return
        val iw = drawable.intrinsicWidth.takeIf { it > 0 } ?: viewW
        val ih = drawable.intrinsicHeight.takeIf { it > 0 } ?: viewH
        val baseScale = maxOf(viewW.toFloat() / iw.toFloat(), viewH.toFloat() / ih.toFloat())
        val finalScale = baseScale * scale.coerceIn(1.0f, 3.0f)
        val drawW = (iw * finalScale).toInt().coerceAtLeast(viewW)
        val drawH = (ih * finalScale).toInt().coerceAtLeast(viewH)
        val maxShiftX = ((drawW - viewW) * 0.5f).coerceAtLeast(0f)
        val maxShiftY = ((drawH - viewH) * 0.5f).coerceAtLeast(0f)
        val left = ((viewW - drawW) * 0.5f + offsetX.coerceIn(-1f, 1f) * maxShiftX).toInt()
        val top = ((viewH - drawH) * 0.5f + offsetY.coerceIn(-1f, 1f) * maxShiftY).toInt()

        canvas.save()
        canvas.clipRect(0, 0, viewW, viewH)
        drawable.setBounds(left, top, left + drawW, top + drawH)
        drawable.draw(canvas)
        if (dimAlpha > 0.005f) {
            dimPaint.color = Color.argb((dimAlpha.coerceIn(0f, 0.75f) * 255f).toInt(), 0, 0, 0)
            canvas.drawRect(0f, 0f, viewW.toFloat(), viewH.toFloat(), dimPaint)
        }
        canvas.restore()
    }
}

/**
 * Native full-screen editor for positioning, zooming, and dimming animated chat wallpapers
 * with sample Telegram bubbles overlaid for real-time contrast preview.
 */
class AnimatedWallpaperEditorActivity : BaseFragment() {

    private var previewDrawable: AnimatedFileDrawable? = null
    private var previewView: WallpaperCanvasView? = null
    private var scale = RustAnimatedWallpaper.getScale()
    private var offsetX = RustAnimatedWallpaper.getOffsetX()
    private var offsetY = RustAnimatedWallpaper.getOffsetY()
    private var dimAlpha = RustAnimatedWallpaper.getDimAlpha()
    private val dimPaint = Paint()

    override fun createView(context: Context): View {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back)
        actionBar.setAllowOverlayTitle(true)
        actionBar.setTitle("Анимированные обои")
        actionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                if (id == -1) finishFragment()
            }
        })

        val root = FrameLayout(context)
        val canvasView = WallpaperCanvasView(context)
        previewView = canvasView
        root.addView(canvasView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT.toFloat()))

        // Sample chat bubbles preview so the user judges contrast & framing directly.
        val bubbles = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(90f), dp(16f), dp(16f))
            isClickable = false
            isFocusable = false
        }
        bubbles.addView(makeSampleBubble(context, "Передвигай и масштабируй фон пальцами", false),
            LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.START, 0f, 0f, 40f, 8f))
        bubbles.addView(makeSampleBubble(context, "Так обои будут выглядеть в чате ✨", true),
            LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.END, 40f, 0f, 0f, 0f))
        root.addView(bubbles, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP))

        // Bottom controls card.
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(14f), dp(18f), dp(18f))
            background = GradientDrawable().apply {
                setColor(ColorUtils.setAlphaComponent(Color.BLACK, 185))
                cornerRadii = floatArrayOf(dp(22f).toFloat(), dp(22f).toFloat(), dp(22f).toFloat(), dp(22f).toFloat(), 0f, 0f, 0f, 0f)
            }
        }
        val dimLabel = TextView(context).apply {
            text = "Затемнение: ${(dimAlpha * 100).toInt()}%"
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f)
            setTextColor(Color.WHITE)
        }
        panel.addView(dimLabel, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 4f))

        val seek = SeekBar(context).apply {
            max = 75
            progress = (dimAlpha * 100).toInt().coerceIn(0, 75)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    dimAlpha = progress / 100f
                    dimLabel.text = "Затемнение: $progress%"
                    canvasView.invalidate()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        panel.addView(seek, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 12f))

        val btnRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val resetBtn = makePanelButton(context, "Сбросить", ColorUtils.setAlphaComponent(Color.WHITE, 36), Color.WHITE) {
            scale = 1.0f; offsetX = 0f; offsetY = 0f; dimAlpha = 0.18f
            seek.progress = 18
            canvasView.invalidate()
        }
        val removeBtn = makePanelButton(context, "Удалить", ColorUtils.setAlphaComponent(0xFFEF4444.toInt(), 64), 0xFFFCA5A5.toInt()) {
            RustAnimatedWallpaper.clearWallpaper()
            BulletinFactory.of(this).createSimpleBulletin(R.raw.info, "Анимированные обои удалены").show()
            finishFragment()
        }
        val accent = Theme.getColor(Theme.key_featuredStickers_addButton)
        val saveBtn = makePanelButton(context, "Сохранить", accent, Color.WHITE) {
            RustAnimatedWallpaper.saveTransform(scale, offsetX, offsetY, dimAlpha)
            RustAnimatedWallpaper.setEnabled(true)
            BulletinFactory.of(this).createSuccessBulletin("Анимированные обои применены").show()
            finishFragment()
        }
        btnRow.addView(resetBtn, LayoutHelper.createLinear(0, 44, 1f, 0, 0, 6, 0))
        btnRow.addView(removeBtn, LayoutHelper.createLinear(0, 44, 1f, 3, 0, 3, 0))
        btnRow.addView(saveBtn, LayoutHelper.createLinear(0, 44, 1.3f, 6, 0, 0, 0))
        panel.addView(btnRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

        root.addView(panel, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.BOTTOM))
        fragmentView = root

        Utilities.globalQueue.postRunnable {
            val dm = context.resources.displayMetrics
            val drawable = RustAnimatedWallpaper.createDrawable(canvasView, dm.widthPixels, dm.heightPixels)
            AndroidUtilities.runOnUIThread {
                previewDrawable = drawable
                RustAnimatedWallpaper.attachAndStart(drawable)
                canvasView.invalidate()
            }
        }
        return root
    }

    private fun makeSampleBubble(context: Context, text: String, out: Boolean): TextView {
        return TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f)
            setTextColor(if (out) Color.WHITE else Theme.getColor(Theme.key_chat_messageTextIn))
            setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
            val bgColor = if (out) Theme.getColor(Theme.key_chat_outBubble) else Theme.getColor(Theme.key_chat_inBubble)
            background = Theme.createRoundRectDrawable(dp(16f), bgColor)
        }
    }

    private fun makePanelButton(context: Context, label: String, bg: Int, fg: Int, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            typeface = AndroidUtilities.bold()
            setTextColor(fg)
            background = Theme.createSimpleSelectorRoundRectDrawable(dp(12f), bg, ColorUtils.blendARGB(bg, Color.WHITE, 0.12f))
            setOnClickListener { onClick() }
        }
    }

    override fun onResume() {
        super.onResume()
        RustAnimatedWallpaper.attachAndStart(previewDrawable)
    }

    override fun onPause() {
        super.onPause()
        previewDrawable?.stop()
    }

    override fun onFragmentDestroy() {
        super.onFragmentDestroy()
        RustAnimatedWallpaper.detachAndRecycle(previewDrawable)
        previewDrawable = null
    }

    private inner class WallpaperCanvasView(context: Context) : View(context) {
        private var lastX = 0f
        private var lastY = 0f
        private var dragging = false
        private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                scale = (scale * detector.scaleFactor).coerceIn(1.0f, 3.0f)
                invalidate()
                return true
            }
        })

        override fun onTouchEvent(event: MotionEvent): Boolean {
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.x; lastY = event.y; dragging = true
                    return true
                }
                MotionEvent.ACTION_MOVE -> if (dragging && !scaleDetector.isInProgress && width > 0 && height > 0) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    lastX = event.x; lastY = event.y
                    offsetX = (offsetX + dx / (width * 0.45f)).coerceIn(-1f, 1f)
                    offsetY = (offsetY + dy / (height * 0.45f)).coerceIn(-1f, 1f)
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
            }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.BLACK)
            val d = previewDrawable ?: return
            RustAnimatedWallpaper.drawScaled(canvas, d, width, height, scale, offsetX, offsetY, dimAlpha, dimPaint)
        }
    }
}
