package org.telegram.utils.recorder.round;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.camera.core.Preview;

import java.io.IOException;

import uz.unnarsx.cherrygram.camera.CameraXController;
import uz.unnarsx.cherrygram.camera.CherryZoomSliderView;

final class RoundVideoCameraXController extends RoundVideoCameraSource {

    private final Context context;
    private final TextureView previewView;
    private final RoundVideoSession.OutputResolution outputResolution;
    private final int videoBitrate;
    private final RoundVideoSession.CameraResolution requestedCameraResolution;
    private final RoundVideoSession.FrameRate requestedFrameRate;
    private final boolean compositionEnabled;
    private final RoundVideoDiagnostics diagnostics;
    private final RoundVideoCameraController.Callback callback;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private CameraXController.CameraLifecycle lifecycle;
    private CameraXController cameraXController;
    private RoundVideoGlProcessor glProcessor;
    private RoundVideoCodecRecorder recorder;
    private RoundVideoSession.CameraFacing activeFacing = RoundVideoSession.CameraFacing.FRONT;
    private boolean released;

    RoundVideoCameraXController(
            @NonNull Context context,
            @NonNull TextureView previewView,
            @NonNull RoundVideoSession.OutputResolution outputResolution,
            int videoBitrate,
            @NonNull RoundVideoSession.CameraResolution requestedCameraResolution,
            @NonNull RoundVideoSession.FrameRate requestedFrameRate,
            boolean compositionEnabled,
            @NonNull RoundVideoDiagnostics diagnostics,
            @NonNull RoundVideoCameraController.Callback callback
    ) {
        this.context = context.getApplicationContext();
        this.previewView = previewView;
        this.outputResolution = outputResolution;
        this.videoBitrate = videoBitrate;
        this.requestedCameraResolution = requestedCameraResolution;
        this.requestedFrameRate = requestedFrameRate;
        this.compositionEnabled = compositionEnabled;
        this.diagnostics = diagnostics;
        this.callback = callback;
    }

    @Override
    void startSegment(
            @NonNull RoundVideoMp4Writer writer,
            long timelineOffsetUs,
            @NonNull RoundVideoSession.CameraFacing facing
    ) {
        if (released) {
            return;
        }
        this.activeFacing = facing;
        try {
            int outSize = outputResolution.getSize();
            int fps = requestedFrameRate.getValue();
            recorder = new RoundVideoCodecRecorder(
                    writer,
                    timelineOffsetUs,
                    outSize,
                    videoBitrate,
                    fps,
                    diagnostics,
                    callback::onError,
                    callback::onSegmentInterrupted
            );
            Surface codecSurface = recorder.prepare();
            Surface previewSurface = previewView.getSurfaceTexture() != null
                    ? new Surface(previewView.getSurfaceTexture())
                    : null;
            Size inputSize = new Size(outSize, outSize);
            glProcessor = new RoundVideoGlProcessor(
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
                    recorder,
                    callback::onError
            );
            Surface glSurface = glProcessor.start();
            Preview.SurfaceProvider provider = request -> {
                Size res = request.getResolution();
                request.provideSurface(glSurface, Runnable::run, result -> {});
                diagnostics.log("CameraX surface provided: " + res);
            };
            lifecycle = new CameraXController.CameraLifecycle();
            cameraXController = new CameraXController(lifecycle, null, provider);
            cameraXController.initCamera(
                    context,
                    facing == RoundVideoSession.CameraFacing.FRONT,
                    () -> {
                        RoundVideoCameraController.CameraInfo info = new RoundVideoCameraController.CameraInfo(
                                facing,
                                requestedCameraResolution,
                                requestedFrameRate,
                                inputSize,
                                cameraXController != null ? cameraXController.getMaxZoomRatio() : 4.0f,
                                cameraXController != null && cameraXController.isFlashAvailable()
                        );
                        mainHandler.post(() -> callback.onConfigured(info, false));
                    }
            );
            lifecycle.start();
            recorder.startRecording(() -> {}, () -> mainHandler.post(callback::onRecordingStarted));
        } catch (IOException | RuntimeException e) {
            callback.onError(e);
        }
    }

    @Override
    boolean setCameraFacing(@NonNull RoundVideoSession.CameraFacing facing) {
        if (cameraXController == null || activeFacing == facing) {
            return false;
        }
        activeFacing = facing;
        mainHandler.post(() -> callback.onCameraSwitchStarted(facing));
        cameraXController.switchCamera();
        mainHandler.postDelayed(callback::onCameraSwitchFirstFrame, 150);
        return true;
    }

    @Override
    boolean setZoom(float progress) {
        if (cameraXController == null) {
            return false;
        }
        cameraXController.setZoom(progress);
        return true;
    }

    @Override
    boolean setTorchEnabled(boolean enabled) {
        if (cameraXController == null) {
            return false;
        }
        cameraXController.setTorchEnabled(enabled);
        return true;
    }

    @Override
    boolean stopSegment() {
        if (recorder != null) {
            recorder.stop();
            recorder = null;
        }
        if (glProcessor != null) {
            glProcessor.stop();
            glProcessor = null;
        }
        mainHandler.post(callback::onRecordingStopped);
        return true;
    }

    @Override
    void release() {
        released = true;
        stopSegment();
        if (cameraXController != null) {
            cameraXController.closeCamera();
            cameraXController = null;
        }
        if (lifecycle != null) {
            lifecycle.destroy();
            lifecycle = null;
        }
    }

    @Nullable
    CherryZoomSliderView.ZoomController getZoomController() {
        if (cameraXController == null) {
            return null;
        }
        return new CherryZoomSliderView.ZoomController() {
            @Override
            public float getMinZoomRatio() {
                return cameraXController.getMinZoomRatio();
            }

            @Override
            public float getMaxZoomRatio() {
                return cameraXController.getMaxZoomRatio();
            }

            @Override
            public float getZoomRatio() {
                return cameraXController.getZoomRatio();
            }

            @Override
            public void setZoomRatio(float ratio) {
                cameraXController.setZoomRatio(ratio);
            }
        };
    }

    @Nullable
    CameraXController getCameraXController() {
        return cameraXController;
    }

    void focusToPoint(float x, float y) {
        if (cameraXController != null) {
            cameraXController.focusToPoint((int) x, (int) y, true);
        }
    }
}
