package uz.unnarsx.cherrygram.camera;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.Build;
import android.util.Range;
import android.view.Surface;

import androidx.annotation.IntDef;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.camera.camera2.interop.Camera2CameraInfo;
import androidx.camera.core.AspectRatio;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraControl;
import androidx.camera.core.CameraInfo;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ExposureState;
import androidx.camera.core.FocusMeteringAction;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.MeteringPoint;
import androidx.camera.core.MeteringPointFactory;
import androidx.camera.core.Preview;
import androidx.camera.core.ZoomState;
import androidx.camera.core.resolutionselector.AspectRatioStrategy;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.video.FileOutputOptions;
import androidx.camera.video.Quality;
import androidx.camera.video.QualitySelector;
import androidx.camera.video.Recorder;
import androidx.camera.video.Recording;
import androidx.camera.video.VideoCapture;
import androidx.camera.video.VideoRecordEvent;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.LifecycleRegistry;

import com.google.common.util.concurrent.ListenableFuture;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.camera.Size;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import uz.unnarsx.cherrygram.core.configs.CherrygramCameraConfig;

public class CameraXController {

    public static final int CAMERA_NONE = 0;
    public static final int CAMERA_HDR = 1;
    public static final int CAMERA_NIGHT = 2;
    public static final int CAMERA_AUTO = 3;
    public static final int CAMERA_WIDE = 4;
    public static final int CAMERA_ASPECT_RATIO_SELECTOR = 5;

    @IntDef({CAMERA_NONE, CAMERA_HDR, CAMERA_NIGHT, CAMERA_AUTO, CAMERA_WIDE, CAMERA_ASPECT_RATIO_SELECTOR})
    @Retention(RetentionPolicy.SOURCE)
    public @interface EffectFacing {
    }

    public interface LensSwitchListener {
        void onLensSwitchStarted(boolean ultraWide);
        void onLensSettled();
    }

    public static class CameraLifecycle implements LifecycleOwner {
        private final LifecycleRegistry registry;
        private boolean destroyed;

        public CameraLifecycle() {
            registry = new LifecycleRegistry(this);
            registry.setCurrentState(Lifecycle.State.CREATED);
            registry.setCurrentState(Lifecycle.State.STARTED);
        }

        public void start() {
            if (!destroyed) {
                registry.setCurrentState(Lifecycle.State.RESUMED);
            }
        }

        public void pause() {
            if (!destroyed) {
                registry.setCurrentState(Lifecycle.State.STARTED);
            }
        }

        public void destroy() {
            destroyed = true;
            registry.setCurrentState(Lifecycle.State.DESTROYED);
        }

        public boolean isDestroyed() {
            return destroyed;
        }

        @NonNull
        @Override
        public Lifecycle getLifecycle() {
            return registry;
        }
    }

    private final LifecycleOwner lifecycleOwner;
    private final MeteringPointFactory meteringPointFactory;
    private final Preview.SurfaceProvider surfaceProvider;
    private final ExecutorService cameraExecutor = Executors.newSingleThreadExecutor();

    private Context context;
    private ProcessCameraProvider cameraProvider;
    private Camera camera;
    private Preview preview;
    private ImageCapture imageCapture;
    private VideoCapture<Recorder> videoCapture;
    private Recording activeRecording;
    private boolean frontface;
    private boolean initiated;
    private int flashMode = ImageCapture.FLASH_MODE_AUTO;
    private int cameraEffect = CAMERA_NONE;
    private int previewRotation = Surface.ROTATION_0;
    private int captureRotation = Surface.ROTATION_0;
    private float currentZoomRatio = 1.0f;
    private float normalizedExposure = 0.5f;
    private boolean ultraWideStartAllowed = true;
    private Runnable onLensSwitchStarted;
    private Runnable onLensSettled;
    private LensSwitchListener lensSwitchListener;
    private final CopyOnWriteArrayList<LensSwitchListener> lensSwitchListeners = new CopyOnWriteArrayList<>();
    private Runnable initCallback;

    public CameraXController(
            @NonNull LifecycleOwner lifecycleOwner,
            @Nullable MeteringPointFactory meteringPointFactory,
            @Nullable Preview.SurfaceProvider surfaceProvider
    ) {
        this.lifecycleOwner = lifecycleOwner;
        this.meteringPointFactory = meteringPointFactory;
        this.surfaceProvider = surfaceProvider;
    }

    public void setOnLensSwitchStarted(@Nullable Runnable callback) {
        this.onLensSwitchStarted = callback;
    }

    public void setOnLensSettled(@Nullable Runnable callback) {
        this.onLensSettled = callback;
    }

    public void setLensSwitchListener(@Nullable LensSwitchListener listener) {
        this.lensSwitchListener = listener;
    }

    public void addLensSwitchListener(@Nullable LensSwitchListener listener) {
        if (listener != null) {
            lensSwitchListeners.addIfAbsent(listener);
        }
    }

    public void removeLensSwitchListener(@Nullable LensSwitchListener listener) {
        if (listener != null) {
            lensSwitchListeners.remove(listener);
        }
    }

    public void setUltraWideStartAllowed(boolean allowed) {
        this.ultraWideStartAllowed = allowed;
    }

    public void setFrontFace(boolean frontface) {
        this.frontface = frontface;
    }

    public boolean isFrontface() {
        return frontface;
    }

    public boolean isInitiated() {
        return initiated;
    }

    public boolean isCameraReady() {
        return initiated && camera != null;
    }

    public void initCamera(@NonNull Context context, boolean frontface, @Nullable Runnable onInit) {
        this.context = context.getApplicationContext();
        this.frontface = frontface;
        this.initCallback = onInit;
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this.context);
        future.addListener(() -> {
            try {
                cameraProvider = future.get();
                initiated = true;
                bindUseCasesKeepingZoom();
                if (initCallback != null) {
                    AndroidUtilities.runOnUIThread(initCallback);
                }
            } catch (Exception e) {
                FileLog.e(e);
            }
        }, ContextCompat.getMainExecutor(this.context));
    }

    public void bindUseCasesKeepingZoom() {
        if (cameraProvider == null || context == null) {
            return;
        }
        try {
            cameraProvider.unbindAll();
            CameraSelector selector = (!frontface && ultraWideStartAllowed)
                    ? CameraXUtils.getRoundVideoCameraSelector(cameraProvider, false)
                    : (frontface ? CameraSelector.DEFAULT_FRONT_CAMERA : CameraSelector.DEFAULT_BACK_CAMERA);

            ResolutionSelector.Builder resBuilder = new ResolutionSelector.Builder();
            int ratio = CherrygramCameraConfig.INSTANCE.getCameraAspectRatio();
            if (ratio == CherrygramCameraConfig.Camera4to3) {
                resBuilder.setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY);
            } else if (ratio == CherrygramCameraConfig.Camera16to9) {
                resBuilder.setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY);
            }

            Preview.Builder previewBuilder = new Preview.Builder()
                    .setTargetRotation(previewRotation)
                    .setResolutionSelector(resBuilder.build());
            preview = previewBuilder.build();
            if (surfaceProvider != null) {
                preview.setSurfaceProvider(surfaceProvider);
            }

            imageCapture = new ImageCapture.Builder()
                    .setFlashMode(flashMode)
                    .setTargetRotation(captureRotation)
                    .setResolutionSelector(resBuilder.build())
                    .build();

            Recorder recorder = new Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(Quality.HIGHEST))
                    .build();
            videoCapture = VideoCapture.withOutput(recorder);

            camera = cameraProvider.bindToLifecycle(lifecycleOwner, selector, preview, imageCapture, videoCapture);
            if (camera != null && currentZoomRatio > 0f) {
                camera.getCameraControl().setZoomRatio(Math.min(getMaxZoomRatio(), Math.max(getMinZoomRatio(), currentZoomRatio)));
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    public void closeCamera() {
        try {
            if (activeRecording != null) {
                activeRecording.stop();
                activeRecording = null;
            }
            if (cameraProvider != null) {
                cameraProvider.unbindAll();
            }
            camera = null;
            initiated = false;
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    public void switchCamera() {
        if (onLensSwitchStarted != null) {
            onLensSwitchStarted.run();
        }
        if (lensSwitchListener != null) {
            lensSwitchListener.onLensSwitchStarted(false);
        }
        for (LensSwitchListener listener : lensSwitchListeners) {
            listener.onLensSwitchStarted(false);
        }
        frontface = !frontface;
        currentZoomRatio = 1.0f;
        bindUseCasesKeepingZoom();
        if (onLensSettled != null) {
            AndroidUtilities.runOnUIThread(onLensSettled, 250);
        }
        if (lensSwitchListener != null) {
            AndroidUtilities.runOnUIThread(() -> lensSwitchListener.onLensSettled(), 250);
        }
        if (!lensSwitchListeners.isEmpty()) {
            AndroidUtilities.runOnUIThread(() -> {
                for (LensSwitchListener listener : lensSwitchListeners) {
                    listener.onLensSettled();
                }
            }, 250);
        }
    }

    public void setCameraEffect(@EffectFacing int effect) {
        this.cameraEffect = effect;
        if (effect == CAMERA_WIDE && !frontface) {
            setZoomRatio(Math.max(getMinZoomRatio(), 0.6f));
        } else if (effect == CAMERA_NONE) {
            setZoomRatio(1.0f);
        }
        bindUseCasesKeepingZoom();
    }

    @EffectFacing
    public int getCameraEffect() {
        return cameraEffect;
    }

    public int setNextFlashMode() {
        if (flashMode == ImageCapture.FLASH_MODE_AUTO) {
            flashMode = ImageCapture.FLASH_MODE_ON;
        } else if (flashMode == ImageCapture.FLASH_MODE_ON) {
            flashMode = ImageCapture.FLASH_MODE_OFF;
        } else {
            flashMode = ImageCapture.FLASH_MODE_AUTO;
        }
        if (imageCapture != null) {
            imageCapture.setFlashMode(flashMode);
        }
        return flashMode;
    }

    public int getCurrentFlashMode() {
        return flashMode;
    }

    public boolean isFlashAvailable() {
        return camera != null && camera.getCameraInfo().hasFlashUnit();
    }

    public void setTorchEnabled(boolean enabled) {
        if (camera != null && camera.getCameraInfo().hasFlashUnit()) {
            camera.getCameraControl().enableTorch(enabled);
        }
    }

    public void setPreviewRotation(int rotation) {
        this.previewRotation = rotation;
        if (preview != null) {
            preview.setTargetRotation(rotation);
        }
    }

    public void setCaptureRotation(int rotation) {
        this.captureRotation = rotation;
        if (imageCapture != null) {
            imageCapture.setTargetRotation(rotation);
        }
        if (videoCapture != null) {
            videoCapture.setTargetRotation(rotation);
        }
    }

    public int getDisplayOrientation() {
        return previewRotation;
    }

    public void setZoom(float linearZoom) {
        float clamped = Math.max(0f, Math.min(1f, linearZoom));
        if (camera != null) {
            camera.getCameraControl().setLinearZoom(clamped);
            ZoomState z = camera.getCameraInfo().getZoomState().getValue();
            if (z != null) {
                currentZoomRatio = z.getZoomRatio();
            }
        }
    }

    public float resetZoom() {
        currentZoomRatio = 1.0f;
        if (camera != null) {
            camera.getCameraControl().setZoomRatio(1.0f);
        }
        return 0f;
    }

    public float getMinZoomRatio() {
        if (camera != null) {
            ZoomState state = camera.getCameraInfo().getZoomState().getValue();
            if (state != null) {
                return state.getMinZoomRatio();
            }
        }
        return 1.0f;
    }

    public float getMaxZoomRatio() {
        if (camera != null) {
            ZoomState state = camera.getCameraInfo().getZoomState().getValue();
            if (state != null) {
                return state.getMaxZoomRatio();
            }
        }
        return 4.0f;
    }

    public float getZoomRatio() {
        if (camera != null) {
            ZoomState state = camera.getCameraInfo().getZoomState().getValue();
            if (state != null) {
                return state.getZoomRatio();
            }
        }
        return currentZoomRatio;
    }

    public void setZoomRatio(float ratio) {
        float clamped = Math.max(getMinZoomRatio(), Math.min(getMaxZoomRatio(), ratio));
        currentZoomRatio = clamped;
        if (camera != null) {
            camera.getCameraControl().setZoomRatio(clamped);
        }
    }

    public boolean isAvailableHdrMode() {
        return false;
    }

    public boolean isAvailableWideMode() {
        return !frontface && getMinZoomRatio() < 0.99f;
    }

    public boolean isAvailableNightMode() {
        return false;
    }

    public boolean isAvailableAutoMode() {
        return false;
    }

    public boolean isExposureCompensationSupported() {
        if (camera == null) {
            return false;
        }
        ExposureState state = camera.getCameraInfo().getExposureState();
        return state.isExposureCompensationSupported();
    }

    public float getNormalizedExposure() {
        return normalizedExposure;
    }

    public void setExposureCompensation(float value) {
        float clamped = Math.max(0f, Math.min(1f, value));
        normalizedExposure = clamped;
        if (camera == null) {
            return;
        }
        ExposureState state = camera.getCameraInfo().getExposureState();
        if (!state.isExposureCompensationSupported()) {
            return;
        }
        Range<Integer> range = state.getExposureCompensationRange();
        int index = Math.round(range.getLower() + clamped * (range.getUpper() - range.getLower()));
        camera.getCameraControl().setExposureCompensationIndex(index);
    }

    public void focusToPoint(int x, int y, boolean auto) {
        if (camera == null || meteringPointFactory == null) {
            return;
        }
        MeteringPoint point = meteringPointFactory.createPoint(x, y);
        FocusMeteringAction action = new FocusMeteringAction.Builder(point)
                .setAutoCancelDuration(auto ? 3 : 5, TimeUnit.SECONDS)
                .build();
        camera.getCameraControl().startFocusAndMetering(action);
    }

    public Size getPreviewSize() {
        return CameraXDualSource.estimateDisplaySize();
    }

    public boolean hasFrontFaceCamera() {
        if (cameraProvider == null) {
            return true;
        }
        try {
            return cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA);
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean hasGoodCamera(Context context) {
        if (context == null) {
            return false;
        }
        try {
            CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            return manager != null && manager.getCameraIdList().length > 0;
        } catch (Exception e) {
            return false;
        }
    }

    @Nullable
    @SuppressLint("UnsafeOptInUsageError")
    public static Range<Float> getZoomRatioRange(@Nullable CameraInfo info) {
        if (info == null) {
            return null;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Range<Float> range = Camera2CameraInfo.from(info).getCameraCharacteristic(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
                if (range != null) {
                    return range;
                }
            }
            ZoomState state = info.getZoomState().getValue();
            if (state != null) {
                return new Range<>(state.getMinZoomRatio(), state.getMaxZoomRatio());
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
        return null;
    }

    public void takePicture(@NonNull File file, @Nullable Runnable onTake) {
        if (imageCapture == null || context == null) {
            return;
        }
        ImageCapture.OutputFileOptions options = new ImageCapture.OutputFileOptions.Builder(file).build();
        imageCapture.takePicture(options, cameraExecutor, new ImageCapture.OnImageSavedCallback() {
            @Override
            public void onImageSaved(@NonNull ImageCapture.OutputFileResults outputFileResults) {
                if (onTake != null) {
                    AndroidUtilities.runOnUIThread(onTake);
                }
            }

            @Override
            public void onError(@NonNull ImageCaptureException exception) {
                FileLog.e(exception);
            }
        });
    }

    @SuppressLint("MissingPermission")
    public void recordVideo(@NonNull File path, boolean mirrorThumb, @Nullable CameraXView.VideoSavedCallback onStop) {
        if (videoCapture == null || context == null) {
            return;
        }
        long startTime = System.currentTimeMillis();
        FileOutputOptions outputOptions = new FileOutputOptions.Builder(path).build();
        activeRecording = videoCapture.getOutput()
                .prepareRecording(context, outputOptions)
                .withAudioEnabled()
                .start(ContextCompat.getMainExecutor(context), event -> {
                    if (event instanceof VideoRecordEvent.Finalize) {
                        long duration = Math.max(0L, System.currentTimeMillis() - startTime);
                        File thumb = new File(path.getParentFile(), path.getName() + ".jpg");
                        try {
                            Bitmap bmp = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888);
                            try (FileOutputStream fos = new FileOutputStream(thumb)) {
                                bmp.compress(Bitmap.CompressFormat.JPEG, 80, fos);
                            }
                        } catch (Exception e) {
                            FileLog.e(e);
                        }
                        if (onStop != null) {
                            onStop.onFinishVideoRecording(thumb.getAbsolutePath(), duration);
                        }
                    }
                });
    }

    public void stopVideoRecording(boolean abandon) {
        if (activeRecording != null) {
            activeRecording.stop();
            activeRecording = null;
        }
    }
}
