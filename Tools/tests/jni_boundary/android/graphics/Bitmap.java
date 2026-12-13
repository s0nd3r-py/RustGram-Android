package android.graphics;

import java.nio.ByteBuffer;

/** Host fixture for the three AndroidBitmap NDK calls, not an Android emulator. */
public final class Bitmap {
    public final ByteBuffer pixels;
    public final int width, height, stride;
    public final int format = 1;
    public int infoCalls, lockCalls, unlockCalls;
    public boolean failLock;

    public Bitmap(ByteBuffer pixels, int width, int height, int stride) {
        if (!pixels.isDirect() || pixels.capacity() < height * stride) {
            throw new IllegalArgumentException("Invalid fixture storage");
        }
        this.pixels = pixels;
        this.width = width;
        this.height = height;
        this.stride = stride;
    }
}
