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

    override fun startSegment(
        writer: RoundVideoMp4Writer,
        timelineOffsetUs: Long,
        facing: RoundVideoSession.CameraFacing
    ) {
        if (released) {
            return
        }
        activeFacing = facing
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
            val previewSurface = previewView.surfaceTexture?.let { Surface(it) }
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
            glProcessor = gl
            val glSurface = gl.start()
            val provider = Preview.SurfaceProvider { request ->
                val res = request.resolution
                request.provideSurface(glSurface, { r -> r.run() }) {}
                diagnostics.log("CameraX surface provided: $res")
            }
            val lc = CameraXController.CameraLifecycle()
            lifecycle = lc
            val ctrl = CameraXController(lc, null, provider)
            cameraXController = ctrl
            ctrl.initCamera(
                context,
                facing == RoundVideoSession.CameraFacing.FRONT
            ) {
                val info = RoundVideoCameraController.CameraInfo(
                    facing,
                    requestedCameraResolution,
                    requestedFrameRate,
                    inputSize,
                    cameraXController?.getMaxZoomRatio() ?: 4.0f,
                    cameraXController?.isFlashAvailable() == true
                )
                mainHandler.post { callback.onConfigured(info, false) }
            }
            lc.start()
            rec.startRecording({}) { mainHandler.post { callback.onRecordingStarted() } }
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
        recorder?.stop()
        recorder = null
        glProcessor?.stop()
        glProcessor = null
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
