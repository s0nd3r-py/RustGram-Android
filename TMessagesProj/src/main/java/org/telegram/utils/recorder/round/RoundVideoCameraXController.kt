package org.telegram.utils.recorder.round

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.camera.core.Preview
import uz.unnarsx.cherrygram.camera.CameraXController
import uz.unnarsx.cherrygram.camera.CherryZoomSliderView
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal class RoundVideoCameraXController(
    context: Context,
    private val previewView: TextureView,
    private val outputResolution: RoundVideoSession.OutputResolution,
    private val videoBitrate: Int,
    private val requestedCameraResolution: RoundVideoSession.CameraResolution,
    private val requestedFrameRate: RoundVideoSession.FrameRate,
    private val compositionEnabled: Boolean,
    private val diagnostics: RoundVideoDiagnostics,
    private val callback: RoundVideoCameraController.Callback
) : RoundVideoCameraSource() {

    private val context: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var lifecycle: CameraXController.CameraLifecycle? = null
    private var cameraXController: CameraXController? = null
    private var glProcessor: RoundVideoGlProcessor? = null
    private var recorder: RoundVideoCodecRecorder? = null
    private var activeFacing = RoundVideoSession.CameraFacing.FRONT
    private var released = false
    private val recordingArmed = AtomicBoolean(false)
    private var pendingPreviewListener: android.view.TextureView.SurfaceTextureListener? = null

    private fun previewDisplayRotationDegrees(): Int {
        return when (previewView.display?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    override fun startSegment(
        writer: RoundVideoMp4Writer,
        timelineOffsetUs: Long,
        facing: RoundVideoSession.CameraFacing
    ) {
        if (released) {
            return
        }
        val st = previewView.surfaceTexture
        if (st == null) {
            if (pendingPreviewListener == null) {
                val listener = object : android.view.TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
                        if (pendingPreviewListener === this) {
                            pendingPreviewListener = null
                            previewView.surfaceTextureListener = null
                        }
                        if (!released) {
                            startSegment(writer, timelineOffsetUs, facing)
                        }
                    }

                    override fun onSurfaceTextureSizeChanged(surface: android.graphics.SurfaceTexture, width: Int, height: Int) = Unit
                    override fun onSurfaceTextureDestroyed(surface: android.graphics.SurfaceTexture): Boolean = true
                    override fun onSurfaceTextureUpdated(surface: android.graphics.SurfaceTexture) = Unit
                }
                pendingPreviewListener = listener
                previewView.surfaceTextureListener = listener
            }
            return
        }
        activeFacing = facing
        recordingArmed.set(false)
        try {
            val outSize = outputResolution.size
            val fps = requestedFrameRate.value
            val rec = RoundVideoCodecRecorder(
                writer,
                timelineOffsetUs,
                outSize,
                videoBitrate,
                fps,
                diagnostics,
                { callback.onError(it) },
                { callback.onSegmentInterrupted(it) }
            )
            recorder = rec
            val codecSurface = rec.prepare()
            val previewSurface = Surface(st)
            val inputSize = Size(outSize, outSize)
            val gl = RoundVideoGlProcessor(
                inputSize,
                codecSurface,
                previewSurface,
                false,
                outSize,
                outSize,
                false,
                compositionEnabled,
                diagnostics,
                0L,
                rec
            ) { callback.onError(it) }
            gl.setDisplayRotation(previewDisplayRotationDegrees())
            glProcessor = gl
            val glSurface = gl.start()
            gl.setFirstFrameListener {
                if (released || !recordingArmed.compareAndSet(false, true)) {
                    return@setFirstFrameListener
                }
                mainHandler.post {
                    if (released || recorder !== rec || glProcessor !== gl) {
                        return@post
                    }
                    try {
                        rec.startRecording(
                            {
                                val originNs = rec.timeOriginNs
                                if (!released && glProcessor === gl && originNs > 0L) {
                                    gl.startRecording(originNs)
                                }
                            },
                            {
                                if (!released && recorder === rec) {
                                    mainHandler.post { callback.onRecordingStarted() }
                                }
                            }
                        )
                    } catch (e: RuntimeException) {
                        callback.onError(e)
                    }
                }
            }
            val provider = Preview.SurfaceProvider { request ->
                val res = request.resolution
                val crop = minOf(res.width, res.height)
                try {
                    gl.updateInputConfiguration(res, crop, false)
                    gl.setDisplayRotation(previewDisplayRotationDegrees())
                } catch (e: RuntimeException) {
                    diagnostics.log("CameraX GL config update failed: ${e.message}")
                }
                request.provideSurface(glSurface, { r -> r.run() }) {}
                diagnostics.log("CameraX surface provided: $res crop=$crop")
            }
            val lc = CameraXController.CameraLifecycle()
            lifecycle = lc
            val ctrl = CameraXController(lc, null, provider)
            ctrl.setPreviewOnlyMode(true)
            cameraXController = ctrl
            ctrl.initCamera(
                context,
                facing == RoundVideoSession.CameraFacing.FRONT
            ) {
                if (released) return@initCamera
                val info = RoundVideoCameraController.CameraInfo(
                    facing,
                    requestedCameraResolution,
                    requestedFrameRate,
                    inputSize,
                    cameraXController?.getMaxZoomRatio() ?: 4.0f,
                    cameraXController?.isFlashAvailable() == true
                )
                mainHandler.post {
                    if (!released) callback.onConfigured(info, false)
                }
            }
            lc.start()
        } catch (e: IOException) {
            callback.onError(e)
        } catch (e: RuntimeException) {
            callback.onError(e)
        }
    }

    override fun setCameraFacing(facing: RoundVideoSession.CameraFacing): Boolean {
        val ctrl = cameraXController ?: return false
        if (activeFacing == facing) {
            return false
        }
        activeFacing = facing
        mainHandler.post { callback.onCameraSwitchStarted(facing) }
        ctrl.switchCamera()
        mainHandler.postDelayed({ callback.onCameraSwitchFirstFrame() }, 150)
        return true
    }

    override fun setZoom(progress: Float): Boolean {
        val ctrl = cameraXController ?: return false
        ctrl.setZoom(progress)
        return true
    }

    override fun setTorchEnabled(enabled: Boolean): Boolean {
        val ctrl = cameraXController ?: return false
        ctrl.setTorchEnabled(enabled)
        return true
    }

    override fun stopSegment(): Boolean {
        recordingArmed.set(false)
        pendingPreviewListener?.let {
            previewView.surfaceTextureListener = null
            pendingPreviewListener = null
        }
        val currentRecorder = recorder
        recorder = null
        val currentGl = glProcessor
        glProcessor = null
        try {
            if (currentRecorder != null) {
                val stopPtsUs = currentRecorder.requestStop()
                if (currentGl != null && stopPtsUs != Long.MAX_VALUE) {
                    currentGl.stopRecordingAt(stopPtsUs)
                }
            }
            cameraXController?.closeCamera()
            cameraXController = null
            currentGl?.stop()
            currentRecorder?.stop()
        } catch (e: RuntimeException) {
            diagnostics.log("CameraX stopSegment error: ${e.message}")
            try {
                currentRecorder?.stop()
            } catch (_: Throwable) {
            }
            try {
                currentGl?.stop()
            } catch (_: Throwable) {
            }
        }
        mainHandler.post { callback.onRecordingStopped() }
        return true
    }

    override fun release() {
        released = true
        stopSegment()
        cameraXController?.closeCamera()
        cameraXController = null
        lifecycle?.destroy()
        lifecycle = null
    }

    fun getZoomController(): CherryZoomSliderView.ZoomController? {
        val ctrl = cameraXController ?: return null
        return object : CherryZoomSliderView.ZoomController {
            override fun getMinZoomRatio(): Float = ctrl.getMinZoomRatio()
            override fun getMaxZoomRatio(): Float = ctrl.getMaxZoomRatio()
            override fun getZoomRatio(): Float = ctrl.getZoomRatio()
            override fun setZoomRatio(ratio: Float) = ctrl.setZoomRatio(ratio)
        }
    }

    fun getCameraXController(): CameraXController? = cameraXController

    fun focusToPoint(x: Float, y: Float) {
        cameraXController?.focusToPoint(x.toInt(), y.toInt(), true)
    }
}
