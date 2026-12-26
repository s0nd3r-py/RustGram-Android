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
    private final LinearGradient fade = newFade();
    private Bitmap image;
    private BitmapShader texture;
    private int fadeHeight, scrimHeight;

    public static LinearGradient newFade() {
        return new LinearGradient(0, 0.20f, 0, 0.62f,
                new int[]{Color.TRANSPARENT, 0x40000000, 0xC8000000, Color.BLACK},
                new float[]{0f, 0.42f, 0.80f, 1f}, Shader.TileMode.CLAMP);
    }

    public void clear() {
        paint.setShader(null);
        image = null;
        texture = null;
    }

    public boolean draw(Canvas canvas, Bitmap bitmap, RectF bounds, int width, int height,
                        int bottom, int top, int alpha) {
        // The hardware renderer supports nested ComposeShaders starting with Android 9.
        // Keep the regular layer when a crop deliberately reveals the backdrop. CLAMP
        // would otherwise stretch the outermost pixel over the uncovered area.
        if (Build.VERSION.SDK_INT < 28 || !canvas.isHardwareAccelerated()
                || !(bounds.left <= 0.01f && bounds.top <= 0.01f && bounds.right >= width - 0.01f
                && bounds.bottom >= height * 0.62f - 0.01f)) {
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
        if (fadeHeight != height) {
            fadeHeight = height;
            transform.setScale(1f, height);
            fade.setLocalMatrix(transform);
        }
        if (changed || scrimHeight != top) {
            // Combine the two black scrims. Top opacity = 40 + 80 * (255 - 40) / 255.
            LinearGradient scrim = new LinearGradient(0, 0, 0, top,
                    0x6B000000, 0x28000000, Shader.TileMode.CLAMP);
            ComposeShader shaded = new ComposeShader(texture, scrim, PorterDuff.Mode.SRC_OVER);
            paint.setShader(new ComposeShader(shaded, fade, PorterDuff.Mode.DST_OUT));
            scrimHeight = top;
        }
        paint.setAlpha(alpha);
        canvas.drawRect(0, 0, width, bottom, paint);
        return true;
    }
}
