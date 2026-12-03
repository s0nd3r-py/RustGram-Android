package uz.unnarsx.cherrygram.camera;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.blur3.BlurredBackgroundDrawableViewFactory;
import org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable;
import org.telegram.ui.Components.blur3.drawable.color.BlurredBackgroundColorProvider;

import java.util.Locale;

public class CherryZoomSliderView extends FrameLayout {

    public interface ZoomController {
        float getMinZoomRatio();
        float getMaxZoomRatio();
        float getZoomRatio();
        void setZoomRatio(float ratio);
    }

    public interface OnPresetSelectedListener {
        void onPresetSelected(float zoom);
    }

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint activePillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint labelPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF pillRect = new RectF();
    private final RectF activeRect = new RectF();

    private ZoomController zoomController;
    private OnPresetSelectedListener onPresetSelectedListener;
    private float minZoom = 1.0f;
    private float maxZoom = 4.0f;
    private float currentZoom = 1.0f;
    private float[] presets = new float[]{1.0f, 2.0f};
    private float downX;
    private float startZoom;
    private boolean dragging;

    public CherryZoomSliderView(
            @NonNull Context context,
            @Nullable Theme.ResourcesProvider resourcesProvider,
            boolean darkStyle
    ) {
        super(context);
        setWillNotDraw(false);
        bgPaint.setColor(darkStyle ? Color.argb(140, 20, 20, 20) : Color.argb(110, 0, 0, 0));
        activePillPaint.setColor(Color.argb(230, 255, 255, 255));
        labelPaint.setTextSize(AndroidUtilities.dp(12));
        labelPaint.setTypeface(AndroidUtilities.bold());
        labelPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void bindCamera(@Nullable CameraXController controller) {
        if (controller == null) {
            unbindCamera();
            return;
        }
        bindCamera(new ZoomController() {
            @Override
            public float getMinZoomRatio() {
                return controller.getMinZoomRatio();
            }

            @Override
            public float getMaxZoomRatio() {
                return controller.getMaxZoomRatio();
            }

            @Override
            public float getZoomRatio() {
                return controller.getZoomRatio();
            }

            @Override
            public void setZoomRatio(float ratio) {
                controller.setZoomRatio(ratio);
            }
        });
    }

    public void bindCamera(@Nullable ZoomController controller) {
        this.zoomController = controller;
        if (controller != null) {
            minZoom = Math.max(0.5f, controller.getMinZoomRatio());
            maxZoom = Math.max(minZoom + 0.5f, controller.getMaxZoomRatio());
            currentZoom = Math.max(minZoom, Math.min(maxZoom, controller.getZoomRatio()));
            if (minZoom < 0.9f) {
                presets = new float[]{0.6f, 1.0f, 2.0f};
            } else {
                presets = new float[]{1.0f, 2.0f};
            }
            setVisibility(VISIBLE);
            setAlpha(1f);
            invalidate();
        }
    }

    public void unbindCamera() {
        this.zoomController = null;
        hideImmediately();
    }

    public void hideImmediately() {
        setAlpha(0f);
        setVisibility(GONE);
    }

    public void collapse() {
        invalidate();
    }

    public void prepareForCameraChange() {
        currentZoom = 1.0f;
        invalidate();
    }

    public void scaleZoom(float scaleFactor) {
        if (zoomController == null) {
            return;
        }
        float next = Math.max(minZoom, Math.min(maxZoom, currentZoom * scaleFactor));
        applyZoom(next);
        if (getVisibility() != VISIBLE) {
            setVisibility(VISIBLE);
        }
        setAlpha(1f);
    }

    public void setOnPresetSelectedListener(@Nullable OnPresetSelectedListener listener) {
        this.onPresetSelectedListener = listener;
    }

    public void setLiquidGlassBackground(
            @Nullable BlurredBackgroundDrawableViewFactory factory,
            @Nullable BlurredBackgroundColorProvider colorProvider
    ) {
        if (factory == null || colorProvider == null) {
            return;
        }
        BlurredBackgroundDrawable drawable = factory.create(this, colorProvider);
        drawable.setRadius(AndroidUtilities.dp(20));
        setBackground(drawable);
    }

    private void applyZoom(float ratio) {
        currentZoom = Math.max(minZoom, Math.min(maxZoom, ratio));
        if (zoomController != null) {
            zoomController.setZoomRatio(currentZoom);
        }
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int presetW = presets.length * AndroidUtilities.dp(42) + AndroidUtilities.dp(16);
        int h = AndroidUtilities.dp(36);
        setMeasuredDimension(resolveSize(presetW, widthMeasureSpec), resolveSize(h, heightMeasureSpec));
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float pad = AndroidUtilities.dp(4);
        pillRect.set(pad, pad, w - pad, h - pad);
        float radius = pillRect.height() * 0.5f;
        canvas.drawRoundRect(pillRect, radius, radius, bgPaint);

        int nearestIndex = 0;
        float bestDiff = Float.MAX_VALUE;
        for (int i = 0; i < presets.length; i++) {
            float diff = Math.abs(currentZoom - presets[i]);
            if (diff < bestDiff) {
                bestDiff = diff;
                nearestIndex = i;
            }
        }
        float slotW = pillRect.width() / presets.length;
        float cx = pillRect.left + slotW * (nearestIndex + 0.5f);
        float cy = pillRect.centerY();
        float r = Math.min(slotW, pillRect.height()) * 0.42f;
        activeRect.set(cx - r, cy - r, cx + r, cy + r);
        canvas.drawOval(activeRect, activePillPaint);

        Paint.FontMetrics fm = labelPaint.getFontMetrics();
        float textBaseline = cy - (fm.ascent + fm.descent) * 0.5f;
        for (int i = 0; i < presets.length; i++) {
            float itemCx = pillRect.left + slotW * (i + 0.5f);
            boolean active = i == nearestIndex;
            labelPaint.setColor(active ? Color.BLACK : Color.WHITE);
            float value = active ? currentZoom : presets[i];
            String text = value < 1f
                    ? String.format(Locale.US, ".%dx", Math.round(value * 10))
                    : (Math.abs(value - Math.round(value)) < 0.05f
                        ? String.format(Locale.US, "%dx", Math.round(value))
                        : String.format(Locale.US, "%.1fx", value));
            canvas.drawText(text, itemCx, textBaseline, labelPaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (getVisibility() != VISIBLE || presets.length == 0) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                downX = event.getX();
                startZoom = currentZoom;
                dragging = false;
                return true;
            }
            case MotionEvent.ACTION_MOVE -> {
                float dx = event.getX() - downX;
                if (Math.abs(dx) > AndroidUtilities.dp(8)) {
                    dragging = true;
                }
                if (dragging) {
                    float delta = (dx / Math.max(1f, getWidth())) * (maxZoom - minZoom);
                    applyZoom(startZoom + delta);
                }
                return true;
            }
            case MotionEvent.ACTION_UP -> {
                if (!dragging) {
                    float slotW = Math.max(1f, getWidth()) / (float) presets.length;
                    int idx = Math.max(0, Math.min(presets.length - 1, (int) (event.getX() / slotW)));
                    float selected = presets[idx];
                    applyZoom(selected);
                    if (onPresetSelectedListener != null) {
                        onPresetSelectedListener.onPresetSelected(selected);
                    }
                }
                return true;
            }
            default -> {
                return super.onTouchEvent(event);
            }
        }
    }
}
