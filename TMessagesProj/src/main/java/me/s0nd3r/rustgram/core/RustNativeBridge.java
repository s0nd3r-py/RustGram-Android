package me.s0nd3r.rustgram.core;

import android.graphics.Bitmap;

import java.nio.ByteBuffer;

public final class RustNativeBridge {

    private RustNativeBridge() {
    }

    public static native boolean nativeStackBlurBitmap(Bitmap bitmap, int radius);

    public static native int nativeAverageBitmapColor(Bitmap bitmap, int left, int top, int right, int bottom);

    public static native boolean nativeAesIgeDirect(ByteBuffer buffer, byte[] key, byte[] iv, boolean encrypt, boolean changeIv, int offset, int length);

    public static native boolean nativeAesCbcDirect(ByteBuffer buffer, byte[] key, byte[] iv, int offset, int length, boolean encrypt);

    public static native boolean nativeAesCtrDirect(ByteBuffer buffer, byte[] key, byte[] iv, int offset, int length);

    public static native byte[] nativeSha256Direct(byte[] prefix, int prefixOffset, int prefixLen, ByteBuffer buffer, int bufOffset, int bufLimit);

    public static native byte[] nativeEncodeWaveform(byte[] pcm);

    public static native boolean nativeStepSpoilerParticles(
            ByteBuffer particlesBuf,
            int[] stateArr,
            int maxParticles,
            float dtMs,
            float[] rectParams,
            float bitmapSize,
            float[] halfStrokes,
            ByteBuffer outPointsBuf,
            int[] outCounts,
            int bucketCapFloats
    );

    public static native boolean nativeSolveBubbleMetrics(
            int maxBubbleWidth,
            int contentWidth,
            int lastLineWidth,
            int timeWidth,
            int minWidth,
            int hPad,
            boolean singleLineAllowed,
            int extraLineHeight,
            int[] outMetrics
    );
}
