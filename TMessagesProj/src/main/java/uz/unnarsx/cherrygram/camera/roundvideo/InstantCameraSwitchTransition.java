package uz.unnarsx.cherrygram.camera.roundvideo;

import android.os.SystemClock;

public class InstantCameraSwitchTransition {

    private static final long WAIT_TIMEOUT_MS = 1800L;
    private static final long REVEAL_DURATION_MS = 220L;

    private final int videoSize;
    private boolean active;
    private boolean waitingForCamera;
    private long startTimeMs;
    private long firstCameraFrameMs;

    public InstantCameraSwitchTransition(int videoWidth) {
        this.videoSize = videoWidth;
    }

    public boolean begin(int frameTexture, boolean toFront) {
        if (frameTexture == 0 || videoSize <= 0) {
            return false;
        }
        active = true;
        waitingForCamera = true;
        startTimeMs = SystemClock.uptimeMillis();
        firstCameraFrameMs = 0L;
        return true;
    }

    public boolean onCameraFrame(int frameTexture) {
        if (!active) {
            return true;
        }
        if (waitingForCamera) {
            waitingForCamera = false;
            firstCameraFrameMs = SystemClock.uptimeMillis();
            return true;
        }
        return SystemClock.uptimeMillis() - firstCameraFrameMs >= REVEAL_DURATION_MS;
    }

    public boolean render(int frameTexture) {
        if (!active) {
            return true;
        }
        long now = SystemClock.uptimeMillis();
        if (waitingForCamera && now - startTimeMs >= WAIT_TIMEOUT_MS) {
            active = false;
            waitingForCamera = false;
            return true;
        }
        if (!waitingForCamera && firstCameraFrameMs > 0L && now - firstCameraFrameMs >= REVEAL_DURATION_MS) {
            active = false;
            return true;
        }
        return false;
    }

    public boolean isActive() {
        return active;
    }

    public boolean isWaitingForCamera() {
        return active && waitingForCamera;
    }

    public long getNextFrameDelayMs() {
        return 16L;
    }

    public void cancel() {
        active = false;
        waitingForCamera = false;
    }

    public void destroy() {
        cancel();
    }
}
