package me.s0nd3r.rustgram.presence;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;

/** Draws the masked, darkened profile photo in one pass, including in the glass capture. */
public final class RustBannerPhoto {
    private final Matrix transform = new Matrix();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final RectF crop = new RectF();
    private LinearGradient fade;
    private Bitmap image;
    private BitmapShader texture;
    private int fadeHeight, scrimHeight;

    private static final int[] FADE_COLORS = {
        Color.TRANSPARENT,
        0x0A000000,
        0x24000000,
        0x4A000000,
        0x7A000000,
        0xAA000000,
        0xD2000000,
        0xEE000000,
        Color.BLACK
    };
    private static final float[] FADE_STOPS = {0f, 0.14f, 0.28f, 0.42f, 0.56f, 0.70f, 0.82f, 0.92f, 1f};

    public static LinearGradient newFade() {
        // Smoothstep-sampled 9-stop ramp eliminates Mach-band stripe across colored backdrops.
        return new LinearGradient(0, 0.18f, 0, 0.62f, FADE_COLORS, FADE_STOPS, Shader.TileMode.CLAMP);
    }

    public void clear() {
        paint.setShader(null);
        image = null;
        texture = null;
        fade = null;
        fadeHeight = 0;
        scrimHeight = 0;
    }

    public boolean draw(Canvas canvas, Bitmap bitmap, RectF bounds, int width, int height,
                        int bottom, int top, int alpha) {
        // The hardware renderer supports nested ComposeShaders starting with Android 9.
        // Keep the regular layer when a crop deliberately reveals the backdrop. CLAMP
        // would otherwise stretch the outermost pixel over the uncovered area.
        if (Build.VERSION.SDK_INT < 28 || !canvas.isHardwareAccelerated()
                || !(bounds.left <= 0.01f && bounds.top <= 0.01f && bounds.right >= width - 0.01f
                && bounds.bottom >= height * 0.68f - 0.01f)) {
            return false;
        }
        boolean changed = bitmap != image;
        if (changed) {
            texture = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            if (Build.VERSION.SDK_INT >= 33) texture.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            image = bitmap;
        }
        if (changed || !crop.equals(bounds)) {
            crop.set(bounds);
            transform.setScale(crop.width() / bitmap.getWidth(), crop.height() / bitmap.getHeight());
            transform.postTranslate(crop.left, crop.top);
            texture.setLocalMatrix(transform);
        }
        boolean fadeChanged = fade == null || fadeHeight != height;
        boolean rebuildFadeShader = fade == null || (fadeChanged && Build.VERSION.SDK_INT < 33);
        if (fadeChanged) {
            fadeHeight = height;
            if (Build.VERSION.SDK_INT < 33) {
                fade = new LinearGradient(0, height * 0.18f, 0, height * 0.62f,
                        FADE_COLORS, FADE_STOPS, Shader.TileMode.CLAMP);
            } else {
                if (fade == null) fade = newFade();
                transform.setScale(1f, height);
                fade.setLocalMatrix(transform);
            }
        }
        if (changed || rebuildFadeShader || scrimHeight != top) {
            // Match drawRustTopScrim exactly so hardware and fallback paths are identical and seam-free.
            LinearGradient scrim = new LinearGradient(0, 0, 0, top,
                    0x50000000, Color.TRANSPARENT, Shader.TileMode.CLAMP);
            ComposeShader shaded = new ComposeShader(texture, scrim, PorterDuff.Mode.SRC_OVER);
            paint.setShader(new ComposeShader(shaded, fade, PorterDuff.Mode.DST_OUT));
            scrimHeight = top;
        }
        paint.setAlpha(alpha);
        canvas.drawRect(0, 0, width, bottom, paint);
        return true;
    }
}
