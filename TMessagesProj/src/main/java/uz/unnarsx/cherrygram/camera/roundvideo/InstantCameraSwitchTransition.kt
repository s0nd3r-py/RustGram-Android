package uz.unnarsx.cherrygram.camera.roundvideo

import android.os.SystemClock

class InstantCameraSwitchTransition(private val videoSize: Int) {

    var isActive: Boolean = false
        private set
    private var waitingForCamera: Boolean = false
    private var startTimeMs: Long = 0L
    private var firstCameraFrameMs: Long = 0L

    fun begin(frameTexture: Int, toFront: Boolean): Boolean {
        if (frameTexture == 0 || videoSize <= 0) {
            return false
        }
        isActive = true
        waitingForCamera = true
        startTimeMs = SystemClock.uptimeMillis()
        firstCameraFrameMs = 0L
        return true
    }

    fun onCameraFrame(frameTexture: Int): Boolean {
        if (!isActive) {
            return true
        }
        if (waitingForCamera) {
            waitingForCamera = false
            firstCameraFrameMs = SystemClock.uptimeMillis()
            return true
        }
        return SystemClock.uptimeMillis() - firstCameraFrameMs >= REVEAL_DURATION_MS
    }

    fun render(frameTexture: Int): Boolean {
        if (!isActive) {
            return true
        }
        val now = SystemClock.uptimeMillis()
        if (waitingForCamera && now - startTimeMs >= WAIT_TIMEOUT_MS) {
            isActive = false
            waitingForCamera = false
            return true
        }
        if (!waitingForCamera && firstCameraFrameMs > 0L && now - firstCameraFrameMs >= REVEAL_DURATION_MS) {
            isActive = false
            return true
        }
        return false
    }

    fun isWaitingForCamera(): Boolean {
        return isActive && waitingForCamera
    }

    fun getNextFrameDelayMs(): Long {
        return 16L
    }

    fun cancel() {
        isActive = false
        waitingForCamera = false
    }

    fun destroy() {
        cancel()
    }

    companion object {
        private const val WAIT_TIMEOUT_MS = 1800L
        private const val REVEAL_DURATION_MS = 220L
    }
}
