package me.s0nd3r.rustgram.features;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Build;
import android.provider.Settings;
import android.text.Layout;
import android.widget.EditText;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.Components.CubicBezierInterpolator;

/** Short insertion animation drawn over the editor, without editing its spans/IME state. */
public final class RustTypingEffect {
    private final EditText host;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private ValueAnimator animator;
    private int start, end, style;
    private float progress = 1f;

    public RustTypingEffect(EditText host) {
        this.host = host;
        host.addOnAttachStateChangeListener(new android.view.View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(android.view.View view) {}
            public void onViewDetachedFromWindow(android.view.View view) { stop(); }
        });
    }

    public static boolean motionAllowed(android.content.Context context) {
        if (Build.VERSION.SDK_INT >= 26) return ValueAnimator.areAnimatorsEnabled();
        return Settings.Global.getFloat(context.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f;
    }

    public void inserted(int start, int count) {
        style = RustChatEffectsConfig.typingStyle();
        if (style == 0 && animator == null) return;
        stop();
        if (style == 0 || count <= 0 || count > 32 || !host.isShown() || !host.isAttachedToWindow()
                || !host.hasFocus() || !motionAllowed(host.getContext())) return;
        this.start = start;
        this.end = start + count;
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(260);
        animator.setInterpolator(CubicBezierInterpolator.EASE_OUT_QUINT);
        animator.addUpdateListener(value -> {
            progress = (float) value.getAnimatedValue();
            host.invalidate();
        });
        animator.start();
    }

    public void draw(Canvas canvas, Runnable drawEditor) {
        Layout layout = host.getLayout();
        if (progress >= 1f || layout == null || style != RustChatEffectsConfig.typingStyle()
                || !host.isShown() || !motionAllowed(host.getContext()) || end > host.length()) {
            drawEditor.run();
            return;
        }
        int line = layout.getLineForOffset(start);
        if (layout.getLineForOffset(end) != line) {
            drawEditor.run();
            return;
        }
        float left = Math.min(layout.getPrimaryHorizontal(start), layout.getPrimaryHorizontal(end))
                + host.getCompoundPaddingLeft() - host.getScrollX();
        float right = Math.max(layout.getPrimaryHorizontal(start), layout.getPrimaryHorizontal(end))
                + host.getCompoundPaddingLeft() - host.getScrollX();
        float top = layout.getLineTop(line) + host.getExtendedPaddingTop() - host.getScrollY();
        float bottom = layout.getLineBottom(line) + host.getExtendedPaddingTop() - host.getScrollY();
        left -= AndroidUtilities.dp(2);
        right += AndroidUtilities.dp(2);
        // Draw the rest of the editor normally, then animate only the inserted region.
        canvas.save();
        if (Build.VERSION.SDK_INT >= 26) canvas.clipOutRect(left, top, right, bottom);
        else canvas.clipRect(left, top, right, bottom, android.graphics.Region.Op.DIFFERENCE);
        drawEditor.run();
        canvas.restore();
        canvas.save();
        canvas.clipRect(left, top, right, bottom);
        float remaining = 1f - progress;
        float cx = (left + right) * .5f, cy = (top + bottom) * .5f;
        int alpha = style == 2 || style == 4 ? (int) (255 * progress) : 255;
        canvas.saveLayerAlpha(left, top, right, bottom, alpha);
        switch (style) {
            case 1: canvas.translate(0, AndroidUtilities.dp(9) * remaining); break;
            case 2: break;
            case 3: canvas.scale(1f + .22f * remaining, 1f + .22f * remaining, cx, cy); break;
            case 4: canvas.translate(AndroidUtilities.dp(10) * remaining, 0); break;
            case 5: canvas.translate(0, (float) -Math.sin(progress * Math.PI) * AndroidUtilities.dp(6)); break;
            case 6: canvas.rotate(-12f * remaining, cx, cy); break;
            case 7: canvas.translate((float) Math.sin(progress * Math.PI * 3) * AndroidUtilities.dp(3) * remaining, 0); break;
            case 8: canvas.scale(1f, .5f + .5f * progress, cx, bottom); break;
            case 9: canvas.translate((progress < .35f ? -1 : 1) * AndroidUtilities.dp(3) * remaining, 0); break;
            case 10: canvas.clipRect(left, top, left + (right - left) * progress, bottom); break;
        }
        drawEditor.run();
        canvas.restore();
        canvas.restore();
        if (style == 6) {
            paint.setColor(host.getCurrentTextColor());
            paint.setAlpha((int) (160 * remaining));
            canvas.drawCircle(right, top + AndroidUtilities.dp(3), AndroidUtilities.dp(2) * remaining, paint);
        }
    }

    public void stop() {
        if (animator != null) { animator.cancel(); animator = null; }
        progress = 1f;
        host.invalidate();
    }
}
