package uz.unnarsx.cherrygram.camera.roundvideo

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.graphics.SurfaceTexture
import android.util.Range
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import androidx.camera.core.Preview
import org.telegram.ui.Components.InstantCameraView
import org.telegram.ui.Components.InstantCameraView2
import org.telegram.ui.Components.InstantCameraViewBase
import org.telegram.ui.Stories.recorder.SliderView
import uz.unnarsx.cherrygram.camera.CameraXController
import uz.unnarsx.cherrygram.camera.CameraXDualSource
import uz.unnarsx.cherrygram.core.configs.CherrygramCameraConfig

class VideoMessagesHelper {

    @JvmField
    var cameraXController: CameraXController? = null

    private var cameraLifecycle: CameraXController.CameraLifecycle? = null
    private var dualSource: CameraXDualSource? = null

    fun createSingleCameraX(view: InstantCameraView, surfaceTexture: SurfaceTexture) {
        val context = view.context
        val lifecycle = CameraXController.CameraLifecycle()
        cameraLifecycle = lifecycle
        surfaceTexture.setDefaultBufferSize(720, 720)
        val provider = Preview.SurfaceProvider { request ->
            val size = request.resolution
            surfaceTexture.setDefaultBufferSize(size.width, size.height)
            view.onCameraXPreviewSizeReady(size.width, size.height)
            val surface = Surface(surfaceTexture)
            request.provideSurface(surface, { r -> r.run() }) { surface.release() }
        }
        cameraXController = CameraXController(lifecycle, null, provider).apply {
            setPreviewOnlyMode(true)
            initCamera(context, !CherrygramCameraConfig.rearCam, null)
        }
        lifecycle.start()
    }

    fun createDualCameraX(view: InstantCameraView, surfaceTextures: Array<SurfaceTexture?>) {
        val first = surfaceTextures.firstOrNull() ?: return
        val source = CameraXDualSource(view.context, !CherrygramCameraConfig.rearCam)
        dualSource = source
        source.open(!CherrygramCameraConfig.rearCam, first, null)
        cameraXController = source.controller
    }

    fun destroyCameraX(view: InstantCameraView) {
        cameraXController?.closeCamera()
        cameraXController = null
        cameraLifecycle?.destroy()
        cameraLifecycle = null
    }

    fun switchCameraX(view: InstantCameraView) {
        cameraXController?.switchCamera()
    }

    fun prepareCameraSwitch(view: InstantCameraView2) {
        cameraXController?.setTorchEnabled(false)
    }

    fun updateCameraXFlash(view: InstantCameraView) {
        cameraXController?.setTorchEnabled(view.isFlashOn && !view.isFrontFaceCamera)
    }

    fun checkFlash(view: InstantCameraViewBase) {
        cameraXController?.setTorchEnabled(view.isFlashOn && !view.isFrontFaceCamera)
    }

    fun createFlashConfigurator(view: InstantCameraViewBase): Boolean {
        val next = !view.isFlashOn
        view.setFlashOn(next)
        view.applyFlashState()
        return true
    }

    fun showExposureControls(view: InstantCameraViewBase, show: Boolean) {
        val slider = findExposureSlider(view) ?: return
        slider.animate().cancel()
        if (show) {
            slider.visibility = View.VISIBLE
            slider.tag = 1
            slider.animate().alpha(1.0f).setDuration(180).setListener(null).start()
        } else {
            slider.tag = null
            slider.animate().alpha(0.0f).setDuration(180).setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    slider.visibility = View.INVISIBLE
                }
            }).start()
        }
    }

    private fun findExposureSlider(parent: ViewGroup): View? {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child is SliderView) {
                return child
            }
        }
        return null
    }

    companion object {
        const val CIRCLE_MIN_TOP_MARGIN_DP: Int = 16
        const val ZOOM_SLIDER_MIN_GAP_DP: Int = 12
        const val CIRCLE_MIN_FIT_SCALE: Float = 0.72f

        @JvmStatic
        fun isCamera60Fps(): Boolean {
            return CherrygramCameraConfig.cameraXFpsRange == CherrygramCameraConfig.CameraXFpsRange60
        }

        @JvmStatic
        fun getCameraXFpsRange(): Range<Int> {
            return if (isCamera60Fps()) Range(60, 60) else Range(30, 30)
        }
    }
}
