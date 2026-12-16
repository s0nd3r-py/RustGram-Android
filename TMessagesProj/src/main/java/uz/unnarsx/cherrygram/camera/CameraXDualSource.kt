package uz.unnarsx.cherrygram.camera

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraManager
import android.os.Build
import android.view.Surface
import androidx.camera.core.Preview
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.camera.CameraSessionWrapper
import org.telegram.messenger.camera.Size
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class CameraXDualSource(context: Context, private var mainFront: Boolean) {

    fun interface SessionReadyCallback {
        fun onReady(session: Session)
    }

    class Session(
        val resolution: android.util.Size,
        val displaySize: Size
    ) : CameraSessionWrapper() {
        override fun isInitiated(): Boolean = true
    }

    private val context: Context = context.applicationContext
    private val lifecycle = CameraXController.CameraLifecycle()
    var controller: CameraXController? = null
        private set
    private var onMainCameraChanged: Runnable? = null
    private var onError: Runnable? = null

    fun setMainFront(front: Boolean) {
        if (mainFront != front) {
            mainFront = front
            controller?.let {
                it.setFrontFace(front)
                it.bindUseCasesKeepingZoom()
            }
            onMainCameraChanged?.let { AndroidUtilities.runOnUIThread(it) }
        }
    }

    fun setOnMainCameraChanged(callback: Runnable?) {
        this.onMainCameraChanged = callback
    }

    fun setOnError(callback: Runnable?) {
        this.onError = callback
    }

    fun getMainExposureValue(): Float {
        return controller?.normalizedExposure ?: 0.5f
    }

    fun release() {
        controller?.closeCamera()
        controller = null
        lifecycle.destroy()
    }

    fun open(front: Boolean, surfaceTexture: SurfaceTexture, onReady: SessionReadyCallback?): Session {
        val display = estimateDisplaySize()
        surfaceTexture.setDefaultBufferSize(display.width, display.height)
        val provider = Preview.SurfaceProvider { request ->
            val reqSize = request.resolution
            surfaceTexture.setDefaultBufferSize(reqSize.width, reqSize.height)
            val surface = Surface(surfaceTexture)
            request.provideSurface(surface, { r -> r.run() }) { surface.release() }
        }
        if (controller == null) {
            val ctrl = CameraXController(lifecycle, null, provider)
            ctrl.setPreviewOnlyMode(true)
            ctrl.initCamera(context, front, null)
            lifecycle.start()
            controller = ctrl
        }
        val session = Session(android.util.Size(display.width, display.height), display)
        onReady?.let { cb -> AndroidUtilities.runOnUIThread { cb.onReady(session) } }
        return session
    }

    companion object {
        @JvmStatic
        fun isDualSupported(context: Context?): Boolean {
            if (context == null) {
                return false
            }
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_CONCURRENT)
                ) {
                    return true
                }
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                cm != null && cm.cameraIdList.size >= 2
            } catch (_: Exception) {
                false
            }
        }

        @JvmStatic
        fun estimateDisplaySize(): Size {
            val w = max(AndroidUtilities.displaySize.x, AndroidUtilities.displaySize.y)
            val h = min(AndroidUtilities.displaySize.x, AndroidUtilities.displaySize.y)
            if (w <= 0 || h <= 0) {
                return Size(1920, 1080)
            }
            val targetW = 1920
            val targetH = max(720, (targetW * (h / w.toFloat())).roundToInt())
            return Size(targetW, targetH)
        }
    }
}
