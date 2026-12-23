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
    var contentHeight: Int = 0
        private set
    var useDarkStatusBarIcons: Boolean = false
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
    private var boundLocalPath = ""
    private var boundGradient: String? = null
    private var boundOrigin = ""
    private var localPending = false
    private var localShown = false
    private var remoteBanner: RemoteBannerInfo? = null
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
        val uid = UserConfig.getInstance(account).getClientUserId()
        if (uid <= 0L || RustControlCenterConfig.isVanillaMode()) {
            val visible = bannerVisible
            release()
            if (visible) host.invalidate()
            return
        }
        val owner = CherrygramAppearanceConfig.forOwnerUid(uid)
        val mode = owner.profileBannerMode
        val path = if (mode == CherrygramAppearanceConfig.BANNER_MODE_CUSTOM) owner.bannerLocalCachePath else ""
        val gradient = if (mode == CherrygramAppearanceConfig.BANNER_MODE_AUTO) owner.autoBannerGradient else null
        val origin = RustPresenceSync.getWorkerUrl()
        val changed = hostView !== host || boundUid != uid || boundAccount != account || boundMode != mode ||
            boundLocalPath != path || boundGradient != gradient || boundOrigin != origin
        this.hostView = host
        this.onUpdated = onUpdated
        if (changed) {
            bindingGeneration++
            boundUid = uid
            boundAccount = account
            boundMode = mode
            boundLocalPath = path
            boundGradient = gradient
            boundOrigin = origin
            lastFetchMs = 0L
            localPending = false
            localShown = false
            remoteBanner = null
            setMedia(null, null, null, account)
            bannerVisible = gradient != null
            if (gradient != null) {
                gradColor1 = parseHexColor(gradient.substringBefore('|'), 0xFF2C6FB8.toInt())
                gradColor2 = parseHexColor(gradient.substringAfter('|'), 0xFF163B66.toInt())
            }
            host.invalidate()
            onUpdated?.run()
        }
        if (mode == CherrygramAppearanceConfig.BANNER_MODE_OFF || gradient != null) return
        if (localShown) {
            if (updateLocalCrop(owner)) host.invalidate()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (localPending || (!force && lastFetchMs != 0L && now - lastFetchMs < 15_000L)) return
        lastFetchMs = now
        val generation = bindingGeneration
        if (path.isNotEmpty()) {
            localPending = true
            RustPresenceSync.loadLocalBanner(path) { media ->
                if (generation != bindingGeneration) return@loadLocalBanner
                localPending = false
                if (!matchesBinding(generation)) return@loadLocalBanner
                if (media == null) {
                    fetchRemote(account, host, force, generation)
                } else {
                    remoteMediaGeneration++
                    remoteBanner = null
                    localShown = true
                    updateLocalCrop(owner)
                    setMedia(media.bitmap, media.gifFile, media.videoFile, account)
                    bannerVisible = true
                    host.invalidate()
                    this.onUpdated?.run()
                }
            }
        } else {
            fetchRemote(account, host, force, generation)
        }
    }

    private fun updateLocalCrop(owner: CherrygramAppearanceConfig.OwnerPreferences): Boolean {
        val scale = owner.bannerScale
        val x = owner.bannerOffsetX
        val y = owner.bannerOffsetY
        if (scale == bannerScale && x == bannerOffsetX && y == bannerOffsetY) return false
        bannerScale = scale
        bannerOffsetX = x
        bannerOffsetY = y
        return true
    }

    private fun matchesBinding(generation: Long): Boolean {
        if (bindingGeneration != generation || hostView == null || RustControlCenterConfig.isVanillaMode() ||
            UserConfig.getInstance(boundAccount).getClientUserId() != boundUid ||
            RustPresenceSync.getWorkerUrl() != boundOrigin) return false
        val owner = CherrygramAppearanceConfig.forOwnerUid(boundUid)
        return owner.profileBannerMode == boundMode &&
            (boundMode != CherrygramAppearanceConfig.BANNER_MODE_CUSTOM || owner.bannerLocalCachePath == boundLocalPath) &&
            (boundMode != CherrygramAppearanceConfig.BANNER_MODE_AUTO || owner.autoBannerGradient == boundGradient)
    }

    private fun fetchRemote(account: Int, host: View, force: Boolean, generation: Long) {
        if (boundOrigin.isEmpty()) return
        val cached = RustPresenceSync.getCachedProfileFast(boundUid)
        if (cached != null) applyRemoteProfile(cached, account, host)
        RustPresenceSync.fetchProfileAsync(boundUid, force) { data ->
            if (data != null && data !== cached && matchesBinding(generation) && !localShown) {
                applyRemoteProfile(data, account, host)
            }
        }
    }

    private fun applyRemoteProfile(data: RemoteProfileData, account: Int, host: View) {
        if (data.userId != boundUid) return
        val banner = data.banner
        if (banner == null || banner.userId != boundUid || (banner.bannerType != "custom" &&
            banner.bannerType != "gradient" && banner.bannerType != "auto")) {
            if (bannerVisible || remoteBanner != null) {
                remoteMediaGeneration++
                remoteBanner = null
                bannerVisible = false
                setMedia(null, null, null, account)
                host.invalidate()
                onUpdated?.run()
            }
            return
        }
        if (remoteBanner == banner && (banner.bannerType != "custom" || banner.imageVersion.isNotEmpty() || banner.tgDocId != 0L)) return
        val generation = bindingGeneration
        val request = ++remoteMediaGeneration
        remoteBanner = banner
        gradColor1 = parseHexColor(banner.gradientHex1, 0xFF2C6FB8.toInt())
        gradColor2 = parseHexColor(banner.gradientHex2, 0xFF163B66.toInt())
        bannerScale = banner.scale
        bannerOffsetX = banner.offsetX
        bannerOffsetY = banner.offsetY
        bannerVisible = true
        if (banner.bannerType == "custom") {
            RustPresenceSync.loadBannerMedia(account, banner) { media ->
                if (request != remoteMediaGeneration || !matchesBinding(generation) || localShown) return@loadBannerMedia
                if (media == null) remoteBanner = null // Retry on the next refresh.
                setMedia(media?.bitmap, media?.gifFile, media?.videoFile, account)
                host.invalidate()
                onUpdated?.run()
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
        contentHeight = 0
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
        contentHeight = fadeEnd.toInt()
        if (hasCustomBmp) {
            useDarkStatusBarIcons = false
        } else if (cachedHasBmp || gradShader == null || cachedC1 != gradColor1 || cachedC2 != gradColor2) {
            useDarkStatusBarIcons = minOf(ColorUtils.calculateLuminance(gradColor1), ColorUtils.calculateLuminance(gradColor2)) > 0.30
        }

        if (!useDarkStatusBarIcons && topScrimShader == null) {
            topScrimShader = LinearGradient(
                0f, 0f, 0f, 1f,
                intArrayOf(0x90000000.toInt(), 0x76000000, 0x00000000),
                floatArrayOf(0f, 0.34f, 1f), Shader.TileMode.CLAMP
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
                contentHeight = imageBottom.toInt()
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
            if (!useDarkStatusBarIcons) drawFade(canvas, width, topScrimEnd, 0f, topScrimEnd, topScrimShader)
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
        boundLocalPath = ""
        boundGradient = null
        boundOrigin = ""
        localPending = false
        localShown = false
        remoteBanner = null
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

    private fun parseHexColor(hex: String?, fallback: Int): Int {
        if (hex.isNullOrBlank()) return fallback
        return try {
            Color.parseColor(hex)
        } catch (_: Throwable) {
            fallback
        }
    }
}
