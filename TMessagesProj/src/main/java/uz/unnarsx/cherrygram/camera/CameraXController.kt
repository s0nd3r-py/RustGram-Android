package uz.unnarsx.cherrygram.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Range
import android.view.Surface
import androidx.annotation.IntDef
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.MeteringPointFactory
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLog
import org.telegram.messenger.camera.Size
import uz.unnarsx.cherrygram.core.configs.CherrygramCameraConfig
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class CameraXController(
    private val lifecycleOwner: LifecycleOwner,
    private val meteringPointFactory: MeteringPointFactory?,
    private val surfaceProvider: Preview.SurfaceProvider?
) {

    @IntDef(CAMERA_NONE, CAMERA_HDR, CAMERA_NIGHT, CAMERA_AUTO, CAMERA_WIDE, CAMERA_ASPECT_RATIO_SELECTOR)
    @Retention(AnnotationRetention.SOURCE)
    annotation class EffectFacing

    interface LensSwitchListener {
        fun onLensSwitchStarted(ultraWide: Boolean)
        fun onLensSettled()
    }

    class CameraLifecycle : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile
        var isDestroyed: Boolean = false
            private set

        init {
            setState(Lifecycle.State.CREATED)
            setState(Lifecycle.State.STARTED)
        }

        private fun setState(state: Lifecycle.State) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                registry.currentState = state
            } else {
                mainHandler.post {
                    if (!isDestroyed || state == Lifecycle.State.DESTROYED) {
                        registry.currentState = state
                    }
                }
            }
        }

        fun start() {
            if (!isDestroyed) {
                setState(Lifecycle.State.RESUMED)
            }
        }

        fun pause() {
            if (!isDestroyed) {
                setState(Lifecycle.State.STARTED)
            }
        }

        fun destroy() {
            isDestroyed = true
            setState(Lifecycle.State.DESTROYED)
        }

        override val lifecycle: Lifecycle
            get() = registry
    }

    private val cameraExecutor = Executors.newSingleThreadExecutor()

    private var context: Context? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var preview: Preview? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    var isFrontface: Boolean = false
        private set
    var isInitiated: Boolean = false
        private set
    var currentFlashMode: Int = ImageCapture.FLASH_MODE_AUTO
        private set
    private var cameraEffect: Int = CAMERA_NONE
    private var previewRotation: Int = Surface.ROTATION_0
    private var captureRotation: Int = Surface.ROTATION_0
    private var currentZoomRatio: Float = 1.0f
    var normalizedExposure: Float = 0.5f
        private set
    private var ultraWideStartAllowed: Boolean = true
    private var previewOnlyMode: Boolean = false
    private var onLensSwitchStarted: Runnable? = null
    private var onLensSettled: Runnable? = null
    private var lensSwitchListener: LensSwitchListener? = null
    private val lensSwitchListeners = CopyOnWriteArrayList<LensSwitchListener>()
    private var initCallback: Runnable? = null

    fun setOnLensSwitchStarted(callback: Runnable?) {
        this.onLensSwitchStarted = callback
    }

    fun setOnLensSettled(callback: Runnable?) {
        this.onLensSettled = callback
    }

    fun setLensSwitchListener(listener: LensSwitchListener?) {
        this.lensSwitchListener = listener
    }

    fun addLensSwitchListener(listener: LensSwitchListener?) {
        if (listener != null) {
            lensSwitchListeners.addIfAbsent(listener)
        }
    }

    fun removeLensSwitchListener(listener: LensSwitchListener?) {
        if (listener != null) {
            lensSwitchListeners.remove(listener)
        }
    }

    fun setUltraWideStartAllowed(allowed: Boolean) {
        this.ultraWideStartAllowed = allowed
    }

    fun setPreviewOnlyMode(enabled: Boolean) {
        this.previewOnlyMode = enabled
    }

    fun setFrontFace(frontface: Boolean) {
        this.isFrontface = frontface
    }

    fun isCameraReady(): Boolean = isInitiated && camera != null

    fun initCamera(context: Context, frontface: Boolean, onInit: Runnable?) {
        val appContext = context.applicationContext
        this.context = appContext
        this.isFrontface = frontface
        this.initCallback = onInit
        val future = ProcessCameraProvider.getInstance(appContext)
        future.addListener({
            try {
                cameraProvider = future.get()
                isInitiated = true
                bindUseCasesKeepingZoom()
                initCallback?.let { AndroidUtilities.runOnUIThread(it) }
            } catch (e: Exception) {
                FileLog.e(e)
            }
        }, ContextCompat.getMainExecutor(appContext))
    }

    fun bindUseCasesKeepingZoom() {
        val provider = cameraProvider ?: return
        if (context == null) {
            return
        }
        try {
            provider.unbindAll()
            val selector = if (!isFrontface && ultraWideStartAllowed) {
                CameraXUtils.getRoundVideoCameraSelector(provider, false)
            } else if (isFrontface) {
                CameraSelector.DEFAULT_FRONT_CAMERA
            } else {
                CameraSelector.DEFAULT_BACK_CAMERA
            }

            val qualityShortSide = CameraXUtils.getRoundVideoQualityShortSide()
            // Rank device-provided sizes, keeping all candidates for CameraX's joint
            // use-case negotiation. Short-side selection also works after rotation.
            val resBuilder = ResolutionSelector.Builder.fromResolutionSelector(
                CameraXUtils.createRoundVideoResolutionSelector(qualityShortSide, 0, qualityShortSide)
            )
            val ratio = CherrygramCameraConfig.cameraAspectRatio
            if (previewOnlyMode || ratio == CherrygramCameraConfig.Camera4to3) {
                resBuilder.setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            } else if (ratio == CherrygramCameraConfig.Camera16to9) {
                resBuilder.setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            }

            val resSelector = resBuilder.build()
            preview = Preview.Builder()
                .setTargetRotation(previewRotation)
                .setResolutionSelector(resSelector)
                .build().also { p ->
                    surfaceProvider?.let { p.setSurfaceProvider(it) }
                }

            camera = if (previewOnlyMode) {
                imageCapture = null
                videoCapture = null
                provider.bindToLifecycle(lifecycleOwner, selector, preview)
            } else {
                imageCapture = ImageCapture.Builder()
                    .setFlashMode(currentFlashMode)
                    .setTargetRotation(captureRotation)
                    .setResolutionSelector(resSelector)
                    .build()

                val recorder = Recorder.Builder()
                    .setQualitySelector(createVideoQualitySelector(
                        selector.filter(provider.availableCameraInfos).first(), qualityShortSide
                    ))
                    .build()
                videoCapture = VideoCapture.withOutput(recorder).also { it.targetRotation = captureRotation }

                provider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture, videoCapture)
            }
            val boundCamera = camera
            if (boundCamera != null && currentZoomRatio > 0f) {
                boundCamera.cameraControl.setZoomRatio(min(getMaxZoomRatio(), max(getMinZoomRatio(), currentZoomRatio)))
            }
        } catch (e: Exception) {
            FileLog.e(e)
        }
    }

    fun closeCamera() {
        try {
            activeRecording?.stop()
            activeRecording = null
            cameraProvider?.unbindAll()
            camera = null
            isInitiated = false
        } catch (e: Exception) {
            FileLog.e(e)
        }
    }

    fun switchCamera() {
        onLensSwitchStarted?.run()
        lensSwitchListener?.onLensSwitchStarted(false)
        for (listener in lensSwitchListeners) {
            listener.onLensSwitchStarted(false)
        }
        isFrontface = !isFrontface
        currentZoomRatio = 1.0f
        bindUseCasesKeepingZoom()
        onLensSettled?.let { AndroidUtilities.runOnUIThread(it, 250) }
        lensSwitchListener?.let { listener ->
            AndroidUtilities.runOnUIThread({ listener.onLensSettled() }, 250)
        }
        if (lensSwitchListeners.isNotEmpty()) {
            AndroidUtilities.runOnUIThread({
                for (listener in lensSwitchListeners) {
                    listener.onLensSettled()
                }
            }, 250)
        }
    }

    fun setCameraEffect(@EffectFacing effect: Int) {
        this.cameraEffect = effect
        if (effect == CAMERA_WIDE && !isFrontface) {
            setZoomRatio(max(getMinZoomRatio(), 0.6f))
        } else if (effect == CAMERA_NONE) {
            setZoomRatio(1.0f)
        }
        bindUseCasesKeepingZoom()
    }

    @EffectFacing
    fun getCameraEffect(): Int = cameraEffect

    fun setNextFlashMode(): Int {
        currentFlashMode = when (currentFlashMode) {
            ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
            ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
            else -> ImageCapture.FLASH_MODE_AUTO
        }
        imageCapture?.flashMode = currentFlashMode
        return currentFlashMode
    }

    fun isFlashAvailable(): Boolean = camera?.cameraInfo?.hasFlashUnit() == true

    fun setTorchEnabled(enabled: Boolean) {
        val cam = camera ?: return
        if (cam.cameraInfo.hasFlashUnit()) {
            cam.cameraControl.enableTorch(enabled)
        }
    }

    fun setPreviewRotation(rotation: Int) {
        this.previewRotation = rotation
        preview?.targetRotation = rotation
    }

    fun setCaptureRotation(rotation: Int) {
        this.captureRotation = rotation
        imageCapture?.targetRotation = rotation
        videoCapture?.targetRotation = rotation
    }

    fun getDisplayOrientation(): Int = previewRotation

    fun setZoom(linearZoom: Float) {
        val clamped = max(0f, min(1f, linearZoom))
        val cam = camera ?: return
        cam.cameraControl.setLinearZoom(clamped)
        cam.cameraInfo.zoomState.value?.let { currentZoomRatio = it.zoomRatio }
    }

    fun resetZoom(): Float {
        currentZoomRatio = 1.0f
        camera?.cameraControl?.setZoomRatio(1.0f)
        return 0f
    }

    fun getMinZoomRatio(): Float = camera?.cameraInfo?.zoomState?.value?.minZoomRatio ?: 1.0f

    fun getMaxZoomRatio(): Float = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 4.0f

    fun getZoomRatio(): Float = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: currentZoomRatio

    fun setZoomRatio(ratio: Float) {
        val clamped = max(getMinZoomRatio(), min(getMaxZoomRatio(), ratio))
        currentZoomRatio = clamped
        camera?.cameraControl?.setZoomRatio(clamped)
    }

    fun isAvailableHdrMode(): Boolean = false

    fun isAvailableWideMode(): Boolean = !isFrontface && getMinZoomRatio() < 0.99f

    fun isAvailableNightMode(): Boolean = false

    fun isAvailableAutoMode(): Boolean = false

    fun isExposureCompensationSupported(): Boolean {
        return camera?.cameraInfo?.exposureState?.isExposureCompensationSupported == true
    }

    fun setExposureCompensation(value: Float) {
        val clamped = max(0f, min(1f, value))
        normalizedExposure = clamped
        val cam = camera ?: return
        val state = cam.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) {
            return
        }
        val range = state.exposureCompensationRange
        val index = (range.lower + clamped * (range.upper - range.lower)).roundToInt()
        cam.cameraControl.setExposureCompensationIndex(index)
    }

    fun focusToPoint(x: Int, y: Int, auto: Boolean) {
        val cam = camera ?: return
        val factory = meteringPointFactory ?: return
        val point = factory.createPoint(x.toFloat(), y.toFloat())
        val action = FocusMeteringAction.Builder(point)
            .setAutoCancelDuration(if (auto) 3L else 5L, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    fun getPreviewSize(): Size = CameraXDualSource.estimateDisplaySize()

    fun hasFrontFaceCamera(): Boolean {
        val provider = cameraProvider ?: return true
        return try {
            provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
        } catch (_: Exception) {
            false
        }
    }

    fun takePicture(file: File, onTake: Runnable?) {
        val capture = imageCapture ?: return
        if (context == null) {
            return
        }
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        capture.takePicture(options, cameraExecutor, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                if (onTake != null) {
                    AndroidUtilities.runOnUIThread(onTake)
                }
            }

            override fun onError(exception: ImageCaptureException) {
                FileLog.e(exception)
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun recordVideo(path: File, mirrorThumb: Boolean, onStop: CameraXView.VideoSavedCallback?) {
        val capture = videoCapture ?: return
        val ctx = context ?: return
        val startTime = System.currentTimeMillis()
        val outputOptions = FileOutputOptions.Builder(path).build()
        activeRecording = capture.output
            .prepareRecording(ctx, outputOptions)
            .withAudioEnabled()
            .start(ContextCompat.getMainExecutor(ctx)) { event ->
                if (event is VideoRecordEvent.Finalize) {
                    val duration = max(0L, System.currentTimeMillis() - startTime)
                    val thumb = File(path.parentFile, path.name + ".jpg")
                    try {
                        val retriever = android.media.MediaMetadataRetriever()
                        retriever.setDataSource(path.absolutePath)
                        val frame = retriever.getFrameAtTime(0L)
                        retriever.release()
                        val bmp = frame ?: Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
                        FileOutputStream(thumb).use { fos ->
                            bmp.compress(Bitmap.CompressFormat.JPEG, 85, fos)
                        }
                        if (frame != null) {
                            bmp.recycle()
                        }
                    } catch (e: Exception) {
                        FileLog.e(e)
                    }
                    onStop?.onFinishVideoRecording(thumb.absolutePath, duration)
                }
            }
    }

    fun stopVideoRecording(abandon: Boolean) {
        activeRecording?.stop()
        activeRecording = null
    }

    companion object {
        private fun createVideoQualitySelector(info: CameraInfo, targetShortSide: Int): QualitySelector {
            val available = QualitySelector.getSupportedQualities(info).mapNotNull { quality ->
                QualitySelector.getResolution(info, quality)?.let { quality to it }
            }
            return qualitySelectorForSizes(available, targetShortSide)
        }

        internal fun qualitySelectorForSizes(
            available: List<Pair<Quality, android.util.Size>>, targetShortSide: Int
        ): QualitySelector {
            val ordered = orderVideoQualities(available, targetShortSide)
            return if (ordered.isEmpty()) {
                QualitySelector.from(Quality.HIGHEST)
            } else {
                QualitySelector.fromOrderedList(ordered,
                    FallbackStrategy.lowerQualityOrHigherThan(ordered.first()))
            }
        }

        internal fun orderVideoQualities(
            available: List<Pair<Quality, android.util.Size>>, targetShortSide: Int
        ): List<Quality> {
            // Match the preview helper: prefer the largest supported short side
            // within the requested quality, then the smallest larger profile.
            return available.sortedWith(compareBy<Pair<Quality, android.util.Size>> {
                if (min(it.second.width, it.second.height) <= targetShortSide) 0 else 1
            }.thenBy {
                val side = min(it.second.width, it.second.height)
                if (side <= targetShortSide) -side else side
            }).map { it.first }
        }

        const val CAMERA_NONE = 0
        const val CAMERA_HDR = 1
        const val CAMERA_NIGHT = 2
        const val CAMERA_AUTO = 3
        const val CAMERA_WIDE = 4
        const val CAMERA_ASPECT_RATIO_SELECTOR = 5

        @JvmStatic
        fun hasGoodCamera(context: Context?): Boolean {
            if (context == null) {
                return false
            }
            return try {
                val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                manager != null && manager.cameraIdList.isNotEmpty()
            } catch (_: Exception) {
                false
            }
        }

        @JvmStatic
        @SuppressLint("UnsafeOptInUsageError")
        fun getZoomRatioRange(info: CameraInfo?): Range<Float>? {
            if (info == null) {
                return null
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val range = Camera2CameraInfo.from(info)
                        .getCameraCharacteristic(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                    if (range != null) {
                        return range
                    }
                }
                val state = info.zoomState.value
                if (state != null) {
                    return Range(state.minZoomRatio, state.maxZoomRatio)
                }
            } catch (e: Exception) {
                FileLog.e(e)
            }
            return null
        }
    }
}
