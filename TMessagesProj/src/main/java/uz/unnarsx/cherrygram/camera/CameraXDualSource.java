package uz.unnarsx.cherrygram.camera;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraManager;
import android.os.Build;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.camera.core.Preview;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.camera.CameraSessionWrapper;
import org.telegram.messenger.camera.Size;

public class CameraXDualSource {

    @FunctionalInterface
    public interface SessionReadyCallback {
        void onReady(Session session);
    }

    public static class Session extends CameraSessionWrapper {
        private final android.util.Size resolution;
        private final Size displaySize;

        public Session(android.util.Size resolution, Size displaySize) {
            this.resolution = resolution;
            this.displaySize = displaySize;
        }

        public android.util.Size getResolution() {
            return resolution;
        }

        public Size getDisplaySize() {
            return displaySize;
        }

        @Override
        public boolean isInitiated() {
            return true;
        }
    }

    private final Context context;
    private final CameraXController.CameraLifecycle lifecycle;
    private CameraXController controller;
    private boolean mainFront;
    private Runnable onMainCameraChanged;
    private Runnable onError;

    public CameraXDualSource(@NonNull Context context, boolean frontface) {
        this.context = context.getApplicationContext();
        this.lifecycle = new CameraXController.CameraLifecycle();
        this.mainFront = frontface;
    }

    public void setMainFront(boolean front) {
        if (this.mainFront != front) {
            this.mainFront = front;
            if (controller != null) {
                controller.setFrontFace(front);
                controller.bindUseCasesKeepingZoom();
            }
            if (onMainCameraChanged != null) {
                AndroidUtilities.runOnUIThread(onMainCameraChanged);
            }
        }
    }

    public void setOnMainCameraChanged(@Nullable Runnable callback) {
        this.onMainCameraChanged = callback;
    }

    public void setOnError(@Nullable Runnable callback) {
        this.onError = callback;
    }

    public float getMainExposureValue() {
        return controller != null ? controller.getNormalizedExposure() : 0.5f;
    }

    public void release() {
        if (controller != null) {
            controller.closeCamera();
            controller = null;
        }
        lifecycle.destroy();
    }

    public static boolean isDualSupported(@Nullable Context context) {
        if (context == null) {
            return false;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    && context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_CONCURRENT)) {
                return true;
            }
            CameraManager cm = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            return cm != null && cm.getCameraIdList().length >= 2;
        } catch (Exception e) {
            return false;
        }
    }

    public static Size estimateDisplaySize() {
        int w = Math.max(AndroidUtilities.displaySize.x, AndroidUtilities.displaySize.y);
        int h = Math.min(AndroidUtilities.displaySize.x, AndroidUtilities.displaySize.y);
        if (w <= 0 || h <= 0) {
            return new Size(1920, 1080);
        }
        int targetW = 1920;
        int targetH = Math.max(720, Math.round(targetW * (h / (float) w)));
        return new Size(targetW, targetH);
    }

    @Nullable
    public CameraXController getController() {
        return controller;
    }

    @Nullable
    public Session open(boolean front, @NonNull SurfaceTexture surfaceTexture, @Nullable SessionReadyCallback onReady) {
        Size display = estimateDisplaySize();
        surfaceTexture.setDefaultBufferSize(display.getWidth(), display.getHeight());
        Preview.SurfaceProvider provider = request -> {
            android.util.Size reqSize = request.getResolution();
            surfaceTexture.setDefaultBufferSize(reqSize.getWidth(), reqSize.getHeight());
            Surface surface = new Surface(surfaceTexture);
            request.provideSurface(surface, Runnable::run, result -> surface.release());
        };
        if (controller == null) {
            controller = new CameraXController(lifecycle, null, provider);
            controller.initCamera(context, front, null);
            lifecycle.start();
        }
        Session session = new Session(new android.util.Size(display.getWidth(), display.getHeight()), display);
        if (onReady != null) {
            AndroidUtilities.runOnUIThread(() -> onReady.onReady(session));
        }
        return session;
    }
}
