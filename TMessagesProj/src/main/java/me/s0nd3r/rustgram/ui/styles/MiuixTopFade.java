package me.s0nd3r.rustgram.ui.styles;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Shader;

/** Fades an existing frosted layer into the content below it without another capture. */
public final class MiuixTopFade {
    private final Paint mask = new Paint();
    private final Matrix transform = new Matrix();
    private final LinearGradient gradient = new LinearGradient(0, 0, 0, 1,
            Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP);
    private int lastTop = Integer.MIN_VALUE;
    private int lastBottom = Integer.MIN_VALUE;

    public MiuixTopFade() {
        mask.setShader(gradient);
        mask.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
    }

    public int begin(Canvas canvas, Rect bounds) {
        if (lastTop != bounds.top || lastBottom != bounds.bottom) {
            lastTop = bounds.top;
            lastBottom = bounds.bottom;
            transform.setScale(1f, bounds.height());
            transform.postTranslate(0f, bounds.top);
            gradient.setLocalMatrix(transform);
        }
        return canvas.saveLayer(bounds.left, bounds.top, bounds.right, bounds.bottom, null);
    }

    public void end(Canvas canvas, Rect bounds, int checkpoint) {
        canvas.drawRect(bounds, mask);
        canvas.restoreToCount(checkpoint);
    }
}
