package me.s0nd3r.rustgram.presence

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import androidx.core.graphics.ColorUtils
import me.s0nd3r.rustgram.features.RustControlCenterConfig
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.UserConfig
import org.telegram.messenger.Utilities
import org.telegram.ui.Components.AnimatedFileDrawable
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import java.io.File

/**
 * Reusable zero-allocation profile/settings header banner renderer supporting auto-gradient,
 * static images, animated GIFs (Movie), and short looping MP4 videos (AnimatedFileDrawable).
 */
class RustBannerHeaderRenderer {

    private val bannerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bannerRect = RectF()

    private var gradShader: LinearGradient? = null
    private var topScrimShader: LinearGradient? = null
    private var bottomFadeShader: LinearGradient? = null
    private var wideFadeShader: LinearGradient? = null

    private val gradientMatrix = Matrix()
    private val gradientTransform = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    private var cachedW = 0
    private var cachedH = 0
    private var cachedBgColor = 0
    private var cachedC1 = 0
    private var cachedC2 = 0
    private var cachedHasBmp = false
    private var wideCachedBgColor = 0

    var bannerVisible: Boolean = false
        private set
    var hasCustomMedia: Boolean = false
        private set

    private var gradColor1: Int = Color.parseColor("#2C6FB8")
    private var gradColor2: Int = Color.parseColor("#163B66")
    private var bannerScale: Float = 1.0f
    private var bannerOffsetX: Float = 0.0f
    private var bannerOffsetY: Float = 0.0f

    private var bannerBitmap: Bitmap? = null
    private var bannerMovie: RustBannerMovie? = null
    private var bannerVideoDrawable: AnimatedFileDrawable? = null
    private var bannerPlayback: RustBannerPlayback? = null
    private var bannerVideoPath: String = ""
    private var loadedLocalPath: String = ""
    private var boundUid: Long = 0L
    private var boundAccount = -1
    private var bindingGeneration = 0L
    private var remoteMediaGeneration = 0L
    private var mediaGeneration = 0L
    private var active = true
    private var drawingVisible = false
    private var boundMode = -1
    private var lastFetchMs: Long = 0L
    private var hostView: View? = null

    private var onUpdated: Runnable? = null

    val needsAnimationFrame: Boolean
        get() = active && drawingVisible && bannerVisible && hostView?.isShown == true &&
            (bannerVideoDrawable != null || bannerMovie != null)

    fun bindSelf(account: Int, host: View, force: Boolean = false, onUpdated: Runnable? = null) {
        if (hostView !== host) {
            bindingGeneration++
            lastFetchMs = 0L
            loadedLocalPath = ""
            setMedia(null, null, null, account)
        }
        this.hostView = host
        this.onUpdated = onUpdated
        if (RustControlCenterConfig.isVanillaMode()) {
            bindingGeneration++
            lastFetchMs = 0L
            bannerVisible = false
            setMedia(null, null, null, account)
            host.invalidate()
            return
        }
        val uid = UserConfig.getInstance(account).getClientUserId()
        if (uid <= 0L) {
            bindingGeneration++
            lastFetchMs = 0L
            setMedia(null, null, null, account)
            bannerVisible = false
            host.invalidate()
            return
        }
        if (boundUid != uid || boundAccount != account) {
            bindingGeneration++
            boundUid = uid
            boundAccount = account
            loadedLocalPath = ""
            lastFetchMs = 0L
            setMedia(null, null, null, account)
        }

        val now = SystemClock.elapsedRealtime()
        val owner = CherrygramAppearanceConfig.forOwnerUid(uid)
        val mode = owner.profileBannerMode
        if (boundMode != mode) {
            bindingGeneration++
            boundMode = mode
            lastFetchMs = 0L
            loadedLocalPath = ""
            setMedia(null, null, null, account)
        }
        if (applyLocalGradient(owner, account, host)) return
        // Keep an already fetched remote image until the cache is due for refresh.
        if (mode == CherrygramAppearanceConfig.BANNER_MODE_AUTO && !force && lastFetchMs != 0L && now - lastFetchMs < 15_000L) return
        val generation = bindingGeneration
        if (mode == CherrygramAppearanceConfig.BANNER_MODE_OFF) {
            bindingGeneration++
            bannerVisible = false
            setMedia(null, null, null, account)
            host.invalidate()
            return
        }

        gradColor1 = parseHexColor(owner.bannerGradientHex1, 0xFF2C6FB8.toInt())
        gradColor2 = parseHexColor(owner.bannerGradientHex2, 0xFF163B66.toInt())
        bannerScale = owner.bannerScale
        bannerOffsetX = owner.bannerOffsetX
        bannerOffsetY = owner.bannerOffsetY
        // Never display a fallback blue gradient when the user has no banner configured.
        bannerVisible = mode == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM && hasUsableLocalCustomBanner()
        // The first bind can happen before the RecyclerView has laid out its
        // header. Request another frame so the banner is not lost when the
        // initial draw happened with a zero-height header.
        host.invalidate()
        host.post {
            if (bindingGeneration == generation && hostView === host) {
                host.invalidate()
            }
        }

        if (mode == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM) {
            val localPath = owner.bannerLocalCachePath
            if (localPath.isNotEmpty() && (localPath != loadedLocalPath || (bannerBitmap == null && bannerMovie == null && bannerVideoDrawable == null && bannerVideoPath.isEmpty()))) {
                remoteMediaGeneration++
                loadedLocalPath = localPath
                Utilities.themeQueue.postRunnable {
                    val f = File(localPath)
                    if (!f.exists()) return@postRunnable
                    val isVid = RustPresenceSync.isVideoFile(f)
                    val isGif = !isVid && RustPresenceSync.isGifFile(f)
                    val bmp = if (isVid) null else RustPresenceSync.decodeScaledBitmap(localPath)
                    AndroidUtilities.runOnUIThread {
                        if (bindingGeneration == generation && hostView === host && boundUid == uid &&
                            loadedLocalPath == localPath && owner.profileBannerMode == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM) {
                            setMedia(bmp, if (isGif) f else null, if (isVid) f else null, account)
                            host.invalidate()
                            onUpdated?.run()
                        } else if (bmp != null && !bmp.isRecycled) {
                            bmp.recycle()
                        }
                    }
                }
            }
        } else {
            loadedLocalPath = ""
            setMedia(null, null, null, account)
        }

        if (force || lastFetchMs == 0L || now - lastFetchMs >= 15_000L) {
            lastFetchMs = now
            RustPresenceSync.getCachedProfileFast(uid)?.let { applyRemoteProfile(it, account, host) }
            RustPresenceSync.fetchProfileAsync(uid, force) { data ->
                if (data != null && bindingGeneration == generation && hostView === host && boundUid == uid) {
                    applyRemoteProfile(data, account, host)
                }
            }
        } else {
            host.invalidate()
        }
    }

    private fun applyLocalGradient(owner: CherrygramAppearanceConfig.OwnerPreferences, account: Int, host: View): Boolean {
        if (owner.profileBannerMode != CherrygramAppearanceConfig.BANNER_MODE_AUTO) return false
        val colors = owner.autoBannerGradient ?: return false
        val first = parseHexColor(colors.substringBefore('|'), gradColor1)
        val second = parseHexColor(colors.substringAfter('|'), gradColor2)
        if (!bannerVisible || gradColor1 != first || gradColor2 != second || hasCustomMedia || bannerVideoPath.isNotEmpty()) {
            remoteMediaGeneration++
            setMedia(null, null, null, account)
            gradColor1 = first
            gradColor2 = second
            bannerVisible = true
            host.invalidate()
            onUpdated?.run()
        }
        return true
    }

    private fun applyRemoteProfile(data: RemoteProfileData, account: Int, host: View) {
        if (data.userId != boundUid) return
        if (applyLocalGradient(CherrygramAppearanceConfig.forOwnerUid(boundUid), account, host)) return
        // A self-authored banner is stored locally before the profile upload is
        // visible to the profile endpoint. Keep that local source authoritative
        // so a cached `off`/older response cannot make the settings header blink.
        if (hasUsableLocalCustomBanner()) {
            host.invalidate()
            onUpdated?.run()
            return
        }
        val banner = data.banner
        if (banner == null) {
            remoteMediaGeneration++
            bannerVisible = false
            setMedia(null, null, null, account)
            host.invalidate()
            return
        }
        val generation = bindingGeneration
        // A newer profile response can replace a cached custom banner while
        // its media is still loading, without changing the account or host.
        val mediaGeneration = ++remoteMediaGeneration
        if (banner.bannerType != "custom" && banner.bannerType != "gradient" && banner.bannerType != "auto") {
            bannerVisible = false
            setMedia(null, null, null, account)
            host.invalidate()
            return
        }
        gradColor1 = parseHexColor(banner.gradientHex1, gradColor1)
        gradColor2 = parseHexColor(banner.gradientHex2, gradColor2)
        bannerScale = banner.scale
        bannerOffsetX = banner.offsetX
        bannerOffsetY = banner.offsetY
        bannerVisible = true
        if (banner.bannerType == "custom") {
            RustPresenceSync.loadBannerMedia(account, banner) { media ->
                if (media != null && bindingGeneration == generation && remoteMediaGeneration == mediaGeneration &&
                    hostView === host && boundAccount == account && boundUid == banner.userId &&
                    !hasUsableLocalCustomBanner() && !applyLocalGradient(CherrygramAppearanceConfig.forOwnerUid(boundUid), account, host)) {
                    setMedia(media.bitmap, media.gifFile, media.videoFile, account)
                    host.invalidate()
                    onUpdated?.run()
                }
            }
        } else {
            setMedia(null, null, null, account)
        }
        host.invalidate()
        onUpdated?.run()
    }

    @Suppress("DEPRECATION")
    private fun setMedia(bmp: Bitmap?, gifFile: File?, videoFile: File?, account: Int) {
        bannerBitmap = bmp
        val animFile = videoFile ?: gifFile
        val nextPath = animFile?.absolutePath ?: ""
        if (nextPath.isNotEmpty() && nextPath == bannerVideoPath) {
            updateVideoPlayback()
            return
        }
        val generation = ++mediaGeneration
        releaseVideo()
        releaseMovie()
        hasCustomMedia = bmp != null && !bmp.isRecycled
        val host = hostView ?: return
        if (animFile == null) return
        bannerVideoPath = nextPath
        RustBannerDecoder.open(animFile, account, false) { media ->
            if (generation != mediaGeneration || hostView !== host) {
                media.discard()
            } else {
                val drawable = media.drawable
                if (drawable != null) {
                    drawable.setParentView(host)
                    drawable.setAllowDecodeSingleFrame(true)
                    bannerVideoDrawable = drawable
                    bannerPlayback = RustBannerPlayback(host, drawable)
                    updateVideoPlayback()
                    hasCustomMedia = true
                } else if (media.movie != null && media.bitmap != null) {
                    bannerMovie = RustBannerMovie(host, media.movie, media.bitmap)
                    hasCustomMedia = true
                } else {
                    bannerVideoPath = ""
                }
                host.invalidate()
                onUpdated?.run()
            }
        }
    }

    // Draw the fixed colour stops in unit coordinates. Scaling a shader by width
    // and height separately would skew the diagonal as the header collapses.
    private fun drawBackdrop(canvas: Canvas, width: Int, height: Int, alpha: Float) {
        if (gradShader == null || cachedC1 != gradColor1 || cachedC2 != gradColor2) {
            gradShader = LinearGradient(
                0f, 0f, 1f, 0f,
                intArrayOf(gradColor1, ColorUtils.blendARGB(gradColor1, gradColor2, 0.52f), gradColor2),
                floatArrayOf(0f, 0.50f, 1f), Shader.TileMode.CLAMP
            )
            cachedC1 = gradColor1
            cachedC2 = gradColor2
        }
        if (cachedW != width || cachedH != height) {
            val x = width * 0.45f
            val y = height.toFloat()
            // Rotate and uniformly scale the unit X axis onto (x, y).
            gradientTransform[0] = x
            gradientTransform[1] = -y
            gradientTransform[3] = y
            gradientTransform[4] = x
            gradientMatrix.setValues(gradientTransform)
            cachedW = width
            cachedH = height
        }
        bannerPaint.shader = gradShader
        bannerPaint.alpha = (0xFF * alpha).toInt()
        canvas.save()
        canvas.concat(gradientMatrix)
        canvas.drawPaint(bannerPaint) // The caller clips to the header before applying the transform.
        canvas.restore()
        bannerPaint.shader = null
        bannerPaint.alpha = 0xFF
    }

    private fun drawFade(canvas: Canvas, width: Int, height: Float, start: Float, end: Float, shader: LinearGradient?) {
        if (end <= start || height <= start || shader == null) return
        scrimPaint.shader = shader
        canvas.save()
        canvas.translate(0f, start)
        canvas.scale(1f, end - start)
        canvas.drawRect(0f, 0f, width.toFloat(), (height - start) / (end - start), scrimPaint)
        canvas.restore()
        scrimPaint.shader = null
    }

    fun draw(canvas: Canvas, width: Int, bannerH: Int, bgTarget: Int, layerAlpha: Float = 1f) {
        if (!bannerVisible || width <= 0 || bannerH <= 0 || layerAlpha <= 0.01f) {
            return
        }
        val hasCustomVideo = bannerVideoDrawable?.let { it.intrinsicWidth > 0 && it.intrinsicHeight > 0 } == true
        val hasCustomGif = !hasCustomVideo && bannerMovie != null
        val hasCustomBmp = hasCustomVideo || hasCustomGif || bannerBitmap?.isRecycled == false
        hasCustomMedia = hasCustomBmp

        val topScrimEnd = minOf(bannerH.toFloat(), AndroidUtilities.statusBarHeight + AndroidUtilities.dp(58f).toFloat())
        // Keep the account labels on the themed surface even over a very bright or dark image.
        val fadeEnd = maxOf(1f, bannerH.toFloat() - AndroidUtilities.dp(62f))
        val bottomStart = fadeEnd * 0.55f

        if (hasCustomBmp && topScrimShader == null) {
            topScrimShader = LinearGradient(
                0f, 0f, 0f, 1f,
                intArrayOf(0x52000000, 0x16000000, 0x00000000),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
        }
        if (bottomFadeShader == null || cachedBgColor != bgTarget || cachedHasBmp != hasCustomBmp) {
            bottomFadeShader = if (hasCustomBmp) {
                LinearGradient(
                    0f, 0f, 0f, 1f,
                    intArrayOf(
                        ColorUtils.setAlphaComponent(bgTarget, 0),
                        ColorUtils.setAlphaComponent(bgTarget, 12),
                        ColorUtils.setAlphaComponent(bgTarget, 42),
                        ColorUtils.setAlphaComponent(bgTarget, 96),
                        ColorUtils.setAlphaComponent(bgTarget, 168),
                        ColorUtils.setAlphaComponent(bgTarget, 224),
                        bgTarget
                    ),
                    floatArrayOf(0f, 0.18f, 0.36f, 0.54f, 0.72f, 0.88f, 1f),
                    Shader.TileMode.CLAMP
                )
            } else {
                LinearGradient(
                    0f, 0f, 0f, 1f,
                    intArrayOf(
                        ColorUtils.setAlphaComponent(bgTarget, 0),
                        ColorUtils.setAlphaComponent(bgTarget, 82),
                        ColorUtils.setAlphaComponent(bgTarget, 178),
                        bgTarget
                    ),
                    floatArrayOf(0f, 0.38f, 0.72f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            cachedHasBmp = hasCustomBmp
            cachedBgColor = bgTarget
        }

        canvas.save()
        canvas.clipRect(0, 0, width, bannerH)
        if (hasCustomBmp) {
            var bw = 1
            var bh = 1
            var drawBmp = bannerBitmap
            if (hasCustomVideo) {
                val vid = bannerVideoDrawable!!
                bw = maxOf(1, vid.intrinsicWidth)
                bh = maxOf(1, vid.intrinsicHeight)
            } else {
                if (hasCustomGif) {
                    val frame = bannerMovie?.frame(needsAnimationFrame, false)
                    if (frame != null) drawBmp = frame else releaseMovie()
                }
                bw = maxOf(1, drawBmp?.width ?: 1)
                bh = maxOf(1, drawBmp?.height ?: 1)
            }

            RustPresenceSync.computeBannerDrawRect(
                width.toFloat(), bannerH.toFloat(), bw, bh,
                bannerScale, bannerOffsetX, bannerOffsetY,
                0f, bannerRect
            )
            val imageBottom = minOf(bannerH.toFloat(), bannerRect.bottom)
            if (bannerRect.left > 0f || bannerRect.top > 0f || bannerRect.right < width || imageBottom < bannerH) {
                drawBackdrop(canvas, width, bannerH, layerAlpha)
            }
            if (hasCustomVideo) {
                val vid = bannerVideoDrawable
                if (vid != null) {
                    try {
                        vid.setBounds(Math.round(bannerRect.left), Math.round(bannerRect.top), Math.round(bannerRect.right), Math.round(bannerRect.bottom))
                        vid.alpha = (0xFF * layerAlpha).toInt()
                        vid.draw(canvas)
                        vid.alpha = 0xFF
                    } catch (_: Throwable) {
                        releaseVideo()
                    }
                }
            } else if (drawBmp != null && !drawBmp.isRecycled) {
                bannerPaint.shader = null
                bannerPaint.isFilterBitmap = true
                bannerPaint.isDither = true
                bannerPaint.alpha = (0xFF * layerAlpha).toInt()
                canvas.drawBitmap(drawBmp, null, bannerRect, bannerPaint)
                bannerPaint.alpha = 0xFF
            }
            scrimPaint.alpha = (0xFF * layerAlpha).toInt()
            drawFade(canvas, width, topScrimEnd, 0f, topScrimEnd, topScrimShader)
            val wideFit = bw.toLong() * bannerH > bh.toLong() * width
            if (wideFit && imageBottom >= 1f && imageBottom < fadeEnd) {
                val fadeTop = maxOf(bannerRect.top, imageBottom - maxOf(AndroidUtilities.dp(56f).toFloat(), bannerRect.height() * 0.36f))
                if (wideFadeShader == null || wideCachedBgColor != bgTarget) {
                    wideFadeShader = LinearGradient(
                        0f, 0f, 0f, 1f,
                        intArrayOf(
                            ColorUtils.setAlphaComponent(bgTarget, 0),
                            ColorUtils.setAlphaComponent(bgTarget, 24),
                            ColorUtils.setAlphaComponent(bgTarget, 78),
                            ColorUtils.setAlphaComponent(bgTarget, 152),
                            ColorUtils.setAlphaComponent(bgTarget, 218),
                            bgTarget
                        ),
                        floatArrayOf(0f, 0.20f, 0.40f, 0.62f, 0.82f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    wideCachedBgColor = bgTarget
                }
                drawFade(canvas, width, bannerH.toFloat(), fadeTop, imageBottom, wideFadeShader)
            } else {
                drawFade(canvas, width, bannerH.toFloat(), bottomStart, fadeEnd, bottomFadeShader)
            }
        } else {
            drawBackdrop(canvas, width, bannerH, layerAlpha)
            scrimPaint.alpha = (0xFF * layerAlpha).toInt()
            drawFade(canvas, width, bannerH.toFloat(), bottomStart, fadeEnd, bottomFadeShader)
        }
        scrimPaint.alpha = 0xFF
        canvas.restore()
    }

    fun setActive(value: Boolean) {
        if (active == value) return
        active = value
        updateVideoPlayback()
        if (value) hostView?.invalidate()
    }

    // The host can remain visible while search covers the header or the list
    // scrolls it out. Those states must stop decoding as well as fragment pause.
    fun setDrawingVisible(value: Boolean) {
        if (drawingVisible == value) return
        drawingVisible = value
        updateVideoPlayback()
        if (value) hostView?.invalidate()
    }

    private fun updateVideoPlayback() {
        val playing = active && drawingVisible && bannerVisible
        bannerPlayback?.setVisible(playing)
        if (!playing) bannerMovie?.pause()
    }

    fun release() {
        bindingGeneration++
        mediaGeneration++
        boundUid = 0L
        boundAccount = -1
        boundMode = -1
        loadedLocalPath = ""
        lastFetchMs = 0L
        bannerVisible = false
        hasCustomMedia = false
        drawingVisible = false
        onUpdated = null
        releaseVideo()
        releaseMovie()
        bannerBitmap = null
        hostView = null
    }

    private fun releaseVideo() {
        bannerPlayback?.release()
        bannerPlayback = null
        bannerVideoDrawable?.let { d ->
            d.stop()
            d.recycle()
        }
        bannerVideoDrawable = null
        bannerVideoPath = ""
    }

    private fun releaseMovie() {
        bannerMovie?.release()
        bannerMovie = null
    }

    private fun hasUsableLocalCustomBanner(): Boolean {
        if (boundUid <= 0) return false
        val owner = CherrygramAppearanceConfig.forOwnerUid(boundUid)
        if (owner.profileBannerMode != CherrygramAppearanceConfig.BANNER_MODE_CUSTOM) {
            return false
        }
        val path = owner.bannerLocalCachePath
        return path.isNotEmpty() && File(path).isFile
    }

    private fun parseHexColor(hex: String?, fallback: Int): Int {
        if (hex.isNullOrBlank()) return fallback
        return try {
            Color.parseColor(hex)
        } catch (_: Throwable) {
            fallback
        }
    }
}
