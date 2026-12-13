package org.telegram.messenger;

import android.graphics.Bitmap;
import java.nio.ByteBuffer;

/** Signatures matching the production Utilities JNI declarations. */
public final class Utilities {
    public static native void calcCDT(ByteBuffer hsvBuffer, int width, int height,
        ByteBuffer buffer, ByteBuffer calcBuffer);
    public static native void generateQrBackdrop(Bitmap bitmap, Bitmap ringBitmap,
        float cell, int count, float[] geom, int[] colors, float[] wave);
    public static native boolean nLibyuvARGBSaleBitmap(Bitmap src, Bitmap dst, int filterMode);
}
