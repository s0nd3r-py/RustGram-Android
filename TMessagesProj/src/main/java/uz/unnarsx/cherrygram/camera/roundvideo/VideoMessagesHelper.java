package uz.unnarsx.cherrygram.camera.roundvideo;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.content.Context;
import android.graphics.SurfaceTexture;
import android.util.Range;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.camera.core.Preview;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.Components.InstantCameraView;
import org.telegram.ui.Components.InstantCameraView2;
import org.telegram.ui.Components.InstantCameraViewBase;
import org.telegram.ui.Stories.recorder.SliderView;

import uz.unnarsx.cherrygram.camera.CameraXController;
import uz.unnarsx.cherrygram.camera.CameraXDualSource;
import uz.unnarsx.cherrygram.core.configs.CherrygramCameraConfig;

public class VideoMessagesHelper {

    public static final int CIRCLE_MIN_TOP_MARGIN_DP = 16;
    public static final int ZOOM_SLIDER_MIN_GAP_DP = 12;
    public static final float CIRCLE_MIN_FIT_SCALE = 0.72f;

    @Nullable
    public CameraXController cameraXController;

    private CameraXController.CameraLifecycle cameraLifecycle;
    private CameraXDualSource dualSource;

    public static boolean isCamera60Fps() {
        return CherrygramCameraConfig.INSTANCE.getCameraXFpsRange() == CherrygramCameraConfig.CameraXFpsRange60;
    }

    public static Range<Integer> getCameraXFpsRange() {
        return isCamera60Fps() ? new Range<>(60, 60) : new Range<>(30, 30);
    }

    public void createSingleCameraX(@NonNull InstantCameraView view, @NonNull SurfaceTexture surfaceTexture) {
        Context context = view.getContext();
        cameraLifecycle = new CameraXController.CameraLifecycle();
        surfaceTexture.setDefaultBufferSize(720, 720);
        Preview.SurfaceProvider provider = request -> {
            android.util.Size size = request.getResolution();
            surfaceTexture.setDefaultBufferSize(size.getWidth(), size.getHeight());
            Surface surface = new Surface(surfaceTexture);
            request.provideSurface(surface, Runnable::run, res -> surface.release());
        };
        cameraXController = new CameraXController(cameraLifecycle, null, provider);
        cameraXController.initCamera(context, !CherrygramCameraConfig.INSTANCE.getRearCam(), null);
        cameraLifecycle.start();
    }

    public void createDualCameraX(@NonNull InstantCameraView view, @NonNull SurfaceTexture[] surfaceTextures) {
        if (surfaceTextures.length > 0 && surfaceTextures[0] != null) {
            dualSource = new CameraXDualSource(view.getContext(), !CherrygramCameraConfig.INSTANCE.getRearCam());
            dualSource.open(!CherrygramCameraConfig.INSTANCE.getRearCam(), surfaceTextures[0], null);
            cameraXController = dualSource.getController();
        }
    }

    public void destroyCameraX(@NonNull InstantCameraView view) {
        if (cameraXController != null) {
            cameraXController.closeCamera();
            cameraXController = null;
        }
        if (cameraLifecycle != null) {
            cameraLifecycle.destroy();
            cameraLifecycle = null;
        }
    }

    public void switchCameraX(@NonNull InstantCameraView view) {
        if (cameraXController != null) {
            cameraXController.switchCamera();
        }
    }

    public void prepareCameraSwitch(@NonNull InstantCameraView2 view) {
        if (cameraXController != null) {
            cameraXController.setTorchEnabled(false);
        }
    }

    public void updateCameraXFlash(@NonNull InstantCameraView view) {
        if (cameraXController != null) {
            cameraXController.setTorchEnabled(view.isFlashOn() && !view.isFrontFaceCamera());
        }
    }

    public void checkFlash(@NonNull InstantCameraViewBase view) {
        if (cameraXController != null) {
            cameraXController.setTorchEnabled(view.isFlashOn() && !view.isFrontFaceCamera());
        }
    }

    public boolean createFlashConfigurator(@NonNull InstantCameraViewBase view) {
        boolean next = !view.isFlashOn();
        view.setFlashOn(next);
        view.applyFlashState();
        return true;
    }

    public void showExposureControls(@NonNull InstantCameraViewBase view, boolean show) {
        View slider = findExposureSlider(view);
        if (slider == null) {
            return;
        }
        slider.animate().cancel();
        if (show) {
            slider.setVisibility(View.VISIBLE);
            slider.setTag(1);
            slider.animate().alpha(1.0f).setDuration(180).setListener(null).start();
        } else {
            slider.setTag(null);
            slider.animate().alpha(0.0f).setDuration(180).setListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    slider.setVisibility(View.INVISIBLE);
                }
            }).start();
        }
    }

    @Nullable
    private View findExposureSlider(@NonNull ViewGroup parent) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            View child = parent.getChildAt(i);
            if (child instanceof SliderView) {
                return child;
            }
        }
        return null;
    }
}
