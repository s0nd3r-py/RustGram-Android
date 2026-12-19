/**
 * This file is part of RustGram for Android.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 *
 * Repository: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.camera;

import static org.telegram.messenger.LocaleController.getString;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.shapes.RoundRectShape;
import android.os.Build;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.Easings;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.NumberPicker;
import org.telegram.ui.LaunchActivity;

import uz.unnarsx.cherrygram.core.configs.CherrygramCameraConfig;

public class CameraTypeSelector extends LinearLayout {

    String[] strings = new String[]{
            "Telegram",
            "CameraX",
            "Camera 2 (Telegram)",
            getString(R.string.CP_CameraTypeSystem),
    };

    int[] icons = new int[]{
            R.drawable.camera_icon_telegram,
            R.drawable.camera_icon_cherrygram,
            R.drawable.camera_icon_camerax,
            R.drawable.camera_icon_system
    };
    int currentIcon = CherrygramCameraConfig.INSTANCE.getCameraType();

    private final NumberPicker numberPicker;
    private final FrameLayout preview;

    private final RectF rect = new RectF();
    private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pickerDividersPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private ValueAnimator animator;
    private float progress;

    public CameraTypeSelector(Context context) {
        super(context);

        pickerDividersPaint.setStyle(Paint.Style.STROKE);
        pickerDividersPaint.setStrokeCap(Paint.Cap.ROUND);
        pickerDividersPaint.setStrokeWidth(AndroidUtilities.dp(2));

        outlinePaint.setStyle(Paint.Style.STROKE);
        outlinePaint.setColor(ColorUtils.setAlphaComponent(Theme.getColor(Theme.key_switchTrack), 0x3F));

        preview = new FrameLayout(context) {
            @Override
            @SuppressLint("DrawAllocation")
            protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                int color = Theme.getColor(Theme.key_switchTrack);
                int r = Color.red(color);
                int g = Color.green(color);
                int b = Color.blue(color);

                int offsetX = AndroidUtilities.dp(10);
                int minSidePadding = AndroidUtilities.dp(4);
                int halfPhoneWidth = AndroidUtilities.dp(90);

                int previewWidth = getMeasuredWidth();

                int maxHalfPhoneWidth = Math.max(AndroidUtilities.dp(40), previewWidth / 2 - minSidePadding);
                if (halfPhoneWidth > maxHalfPhoneWidth) {
                    halfPhoneWidth = maxHalfPhoneWidth;
                }

                int maxOffsetX = Math.max(0, previewWidth / 2 - halfPhoneWidth - minSidePadding);
                if (offsetX > maxOffsetX) {
                    offsetX = maxOffsetX;
                }

                int centerX = previewWidth / 2 - offsetX;
                int left = centerX - halfPhoneWidth;
                int right = centerX + halfPhoneWidth;
                int top = AndroidUtilities.dp(10);
                int bottom = getMeasuredHeight() - top;

                outlinePaint.setStrokeWidth(Math.max(2, AndroidUtilities.dp(1)));

                float stroke = outlinePaint.getStrokeWidth() / 2;

                Rect rect1 = new Rect();
                int rad = AndroidUtilities.dp(20);
                ShapeDrawable phoneDrawable = new ShapeDrawable(new RoundRectShape(new float[]{rad, rad, rad, rad, 0, 0, 0, 0}, null, null));

                rect.set(left, top, right, bottom);
                rect.round(rect1);
                phoneDrawable.setBounds(rect1);
                phoneDrawable.getPaint().setColor(Color.argb(20, r, g, b));
                phoneDrawable.draw(canvas);

                rect.set(left + stroke, top + stroke, right - stroke, bottom - stroke);
                rect.round(rect1);
                phoneDrawable.setBounds(rect1);
                phoneDrawable.getPaint().set(outlinePaint);
                phoneDrawable.draw(canvas);

                GradientDrawable gd = new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[]{0x00, Theme.getColor(Theme.key_windowBackgroundWhite)}
                );
                gd.setCornerRadius(0f);
                gd.setBounds((int) (left - stroke), (int) (3 * getMeasuredHeight() / 4 - stroke), (int) (right + stroke), (int) (bottom + stroke));
                gd.draw(canvas);

                Drawable d = ContextCompat.getDrawable(context, icons[currentIcon]);
                int ICON_WIDTH = AndroidUtilities.dp(16 + 2 * progress);
                int iconOffsetY = AndroidUtilities.dp(10);
                d.setBounds(
                        centerX - ICON_WIDTH,
                        getMeasuredHeight() / 2 + iconOffsetY,
                        centerX + ICON_WIDTH,
                        getMeasuredHeight() / 2 + iconOffsetY + 2 * ICON_WIDTH
                );
                d.setColorFilter(new PorterDuffColorFilter(ColorUtils.setAlphaComponent(Theme.getColor(Theme.key_switchTrack), (int) (0x4F * progress)), PorterDuff.Mode.MULTIPLY));
                d.draw(canvas);

                gd.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
                gd.setColors(new int[]{0x00, Color.argb(30, r, g, b)});
                gd.setCornerRadius(AndroidUtilities.dp(25));

                Theme.dialogs_onlineCirclePaint.setColor(ColorUtils.setAlphaComponent(Theme.getColor(Theme.key_switchTrack), 0x3F));
                outlinePaint.setStrokeWidth(Math.max(3, AndroidUtilities.dp(1.5f)));

                CameraClusterDrawable cameraCluster = new CameraClusterDrawable();
                cameraCluster.draw(
                        canvas,
                        left,
                        right,
                        top + AndroidUtilities.dp(20),
                        color,
                        Math.max(AndroidUtilities.dp(1.5f), 3)
                );
            }
        };
        preview.setWillNotDraw(false);
        addView(preview, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1.0f));

        numberPicker = new NumberPicker(context, 13) {
            @Override
            protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                float y = AndroidUtilities.dp(31);
                pickerDividersPaint.setColor(Theme.getColor(Theme.key_radioBackgroundChecked));
                canvas.drawLine(AndroidUtilities.dp(2), y, getMeasuredWidth() - AndroidUtilities.dp(2), y, pickerDividersPaint);

                y = getMeasuredHeight() - AndroidUtilities.dp(31);
                canvas.drawLine(AndroidUtilities.dp(2), y, getMeasuredWidth() - AndroidUtilities.dp(2), y, pickerDividersPaint);
            }
        };

        numberPicker.setWrapSelectorWheel(true);
        numberPicker.setMinValue(0);
        numberPicker.setDrawDividers(false);
        numberPicker.setMaxValue(strings.length - 1);
        numberPicker.setFormatter(value -> strings[value]);
        numberPicker.setOnValueChangedListener((picker, oldVal, newVal) -> {
            onSelectedCamera(newVal);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    && context.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT) {
                LaunchActivity.makeRipple((preview.getLeft() | preview.getRight()) / 2f, AndroidUtilities.dp(230), 5);
            }

            updateIcon(true);
            picker.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
        });
        int selectedButton = CherrygramCameraConfig.INSTANCE.getCameraType();
        numberPicker.setValue(selectedButton);
        addView(numberPicker, LayoutHelper.createFrame(132, 102, Gravity.RIGHT, 0, 33, 21, 33));
        updateIcon(false);
    }

    private static class CameraClusterDrawable {
        private final Paint outlinePaint;
        private final Paint fillPaint;
        private final GradientDrawable fillDrawable;

        private final int bigSize;
        private final int bigRadius;
        private final int bigSpacing;

        private final int smallSize;
        private final int smallRadius;
        private final int smallExtraOffset;

        private final int flashRadius;

        private final int clusterPadding;

        public CameraClusterDrawable() {
            outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            outlinePaint.setStyle(Paint.Style.STROKE);

            fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            fillPaint.setStyle(Paint.Style.FILL);

            fillDrawable = new GradientDrawable();
            fillDrawable.setShape(GradientDrawable.OVAL);

            bigSize = AndroidUtilities.dp(28);
            bigRadius = bigSize / 2;
            bigSpacing = AndroidUtilities.dp(35);

            smallSize = bigSize / 2;
            smallRadius = smallSize / 2;
            smallExtraOffset = AndroidUtilities.dp(5);

            flashRadius = smallRadius / 2;

            clusterPadding = AndroidUtilities.dp(7);
        }

        public void draw(Canvas canvas, int phoneLeft, int phoneRight, int top, int color, float strokeWidth) {
            // Google Pixel 11 horizontal full-width floating pill camera visor bar
            int r = Color.red(color);
            int g = Color.green(color);
            int b = Color.blue(color);

            float phoneW = phoneRight - phoneLeft;
            float visorH = AndroidUtilities.dp(46);
            float visorPadX = AndroidUtilities.dp(8);
            float visorLeft = phoneLeft + visorPadX;
            float visorRight = phoneRight - visorPadX;
            float visorBottom = top + visorH;
            float visorRadius = visorH * 0.5f;

            outlinePaint.setColor(ColorUtils.setAlphaComponent(color, 0x55));
            outlinePaint.setStrokeWidth(strokeWidth);
            fillPaint.setColor(Color.argb(26, r, g, b));

            // Outer raised visor bar
            RectF visorRect = new RectF(visorLeft, top, visorRight, visorBottom);
            canvas.drawRoundRect(visorRect, visorRadius, visorRadius, fillPaint);
            canvas.drawRoundRect(visorRect, visorRadius, visorRadius, outlinePaint);

            // Inner dark glass pill cutout holding triple pro lenses (Wide + UltraWide + Periscope)
            float glassPad = AndroidUtilities.dp(5.5f);
            float glassRight = visorRight - AndroidUtilities.dp(34);
            float glassLeft = visorLeft + glassPad;
            float glassTop = top + glassPad;
            float glassBottom = visorBottom - glassPad;
            float glassH = glassBottom - glassTop;
            RectF glassRect = new RectF(glassLeft, glassTop, glassRight, glassBottom);
            fillPaint.setColor(Color.argb(72, r, g, b));
            canvas.drawRoundRect(glassRect, glassH * 0.5f, glassH * 0.5f, fillPaint);
            outlinePaint.setColor(ColorUtils.setAlphaComponent(color, 0x3D));
            canvas.drawRoundRect(glassRect, glassH * 0.5f, glassH * 0.5f, outlinePaint);

            float glassCy = (glassTop + glassBottom) * 0.5f;
            float lensR = Math.min(glassH * 0.36f, AndroidUtilities.dp(11.5f));
            float glassW = glassRight - glassLeft;
            float lens1X = glassLeft + glassW * 0.20f;
            float lens2X = glassLeft + glassW * 0.50f;
            float lens3X = glassLeft + glassW * 0.80f;

            // Lens 1 (Ultrawide) & Lens 2 (Main Wide) circular
            drawPixelLens(canvas, lens1X, glassCy, lensR, color, strokeWidth);
            drawPixelLens(canvas, lens2X, glassCy, lensR * 1.08f, color, strokeWidth);
            // Lens 3 (Periscope telephoto rounded square inside ring)
            float peri = lensR * 0.72f;
            fillPaint.setColor(Color.argb(120, 12, 16, 22));
            RectF periRect = new RectF(lens3X - peri, glassCy - peri, lens3X + peri, glassCy + peri);
            canvas.drawRoundRect(periRect, AndroidUtilities.dp(4), AndroidUtilities.dp(4), fillPaint);
            outlinePaint.setColor(ColorUtils.setAlphaComponent(color, 0x68));
            canvas.drawRoundRect(periRect, AndroidUtilities.dp(4), AndroidUtilities.dp(4), outlinePaint);
            fillPaint.setColor(Color.argb(110, 150, 200, 255));
            canvas.drawCircle(lens3X, glassCy, peri * 0.38f, fillPaint);

            // Right side: LED flash pill + spectral temperature sensor dot
            float rightCx = glassRight + (visorRight - glassRight) * 0.48f;
            float flashR = AndroidUtilities.dp(4.8f);
            float tempR = AndroidUtilities.dp(3.4f);
            fillPaint.setColor(Color.argb(95, 255, 245, 210));
            canvas.drawCircle(rightCx, glassCy - AndroidUtilities.dp(7.5f), flashR, fillPaint);
            outlinePaint.setColor(ColorUtils.setAlphaComponent(color, 0x45));
            canvas.drawCircle(rightCx, glassCy - AndroidUtilities.dp(7.5f), flashR, outlinePaint);

            fillPaint.setColor(Color.argb(65, r, g, b));
            canvas.drawCircle(rightCx, glassCy + AndroidUtilities.dp(8f), tempR, fillPaint);
            canvas.drawCircle(rightCx, glassCy + AndroidUtilities.dp(8f), tempR, outlinePaint);
        }

        private void drawPixelLens(Canvas canvas, float cx, float cy, float radius, int color, float strokeWidth) {
            fillPaint.setColor(Color.argb(135, 10, 14, 20));
            canvas.drawCircle(cx, cy, radius, fillPaint);
            outlinePaint.setColor(ColorUtils.setAlphaComponent(color, 0x70));
            outlinePaint.setStrokeWidth(Math.max(1.5f, strokeWidth * 0.75f));
            canvas.drawCircle(cx, cy, radius, outlinePaint);
            // Inner glass iris & glint
            fillPaint.setColor(Color.argb(85, 120, 175, 240));
            canvas.drawCircle(cx, cy, radius * 0.46f, fillPaint);
            fillPaint.setColor(Color.argb(140, 255, 255, 255));
            canvas.drawCircle(cx - radius * 0.28f, cy - radius * 0.28f, Math.max(1.5f, radius * 0.16f), fillPaint);
        }

        private void drawModule(Canvas canvas, int x, float cy, int size, int radius) {
            fillDrawable.setBounds(
                    x,
                    (int) (cy - radius),
                    x + size,
                    (int) (cy + radius)
            );
            fillDrawable.draw(canvas);

            canvas.drawCircle(
                    x + radius,
                    cy,
                    radius,
                    outlinePaint
            );
        }

        private void drawLens(Canvas canvas, int x, float cy, int size, int radius) {
            canvas.drawCircle(
                    x + radius,
                    cy,
                    radius,
                    outlinePaint
            );
        }
    }

    protected void onSelectedCamera(int cameraSelected) {
    }

    public void updateIcon(boolean animate) {
        if (animate) {
            animator = ValueAnimator.ofFloat(1f, 0f).setDuration(100);
            animator.setInterpolator(Easings.easeInOutQuad);
            animator.addUpdateListener(animation -> {
                progress = (Float) animation.getAnimatedValue();
                preview.invalidate();
            });
            animator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    super.onAnimationEnd(animation);
                    currentIcon = CherrygramCameraConfig.INSTANCE.getCameraType();
                    animator.setFloatValues(0f, 1f);
                    animator.removeAllListeners();
                    animator.start();
                }
            });
            animator.start();
        } else {
            progress = 1f;
            preview.invalidate();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(AndroidUtilities.dp(168), MeasureSpec.EXACTLY));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (numberPicker.getValue() == 1) {
            canvas.drawLine(AndroidUtilities.dp(8), getMeasuredHeight() - 1, getMeasuredWidth() - AndroidUtilities.dp(8), getMeasuredHeight() - 1, Theme.dividerPaint);
        }
    }
}
