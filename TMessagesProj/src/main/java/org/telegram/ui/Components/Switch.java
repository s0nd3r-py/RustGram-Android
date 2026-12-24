/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.ui.Components;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.util.StateSet;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.Interpolator;

import androidx.annotation.Keep;
import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.BaseCell;

import me.s0nd3r.rustgram.design.InterfaceStyle;
import me.s0nd3r.rustgram.design.MiuixTokens;
import me.vkryl.android.animator.BoolAnimator;

import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig;

public class Switch extends View implements Theme.Colorable {

    @Override
    public void updateColors() {
        colorSet = 0;
        if (rowManaged) {
            setAlpha(rowAlpha());
            requestLayout();
        }
        updateMiuixThumbScale();
        invalidate();
    }
    private final BoolAnimator animatorIconVisibility = new BoolAnimator(this, CubicBezierInterpolator.EASE_OUT_QUINT, 380L, true);

    private RectF rectF;

    private float progress;
    private ObjectAnimator checkAnimator;
    private ObjectAnimator iconAnimator;
    private float miuixScaleProgress;
    private float miuixScaleTarget;
    private ObjectAnimator miuixScaleAnimator;
    private float iosPressProgress;
    private float iosPressTarget;
    private ObjectAnimator iosPressAnimator;

    private boolean attachedToWindow;
    private boolean isChecked;
    private Paint paint;
    private Paint paint2;
    private Paint paint3;
    private Paint paint4;
    private Paint paint5;

    private int drawIconType;
    private float iconProgress = 1.0f;

    private OnCheckedChangeListener onCheckedChangeListener;

    private int trackColorKey = Theme.key_fill_RedNormal;
    private int trackCheckedColorKey = Theme.key_switch2TrackChecked;
    private int thumbColorKey = Theme.key_windowBackgroundWhite;
    private int thumbCheckedColorKey = Theme.key_windowBackgroundWhite;

    private Drawable iconDrawable;
    private int lastIconColor;

    private boolean drawRipple;
    private RippleDrawable rippleDrawable;
    private Paint ripplePaint;
    private int[] pressedState = new int[]{android.R.attr.state_enabled, android.R.attr.state_pressed};
    private int colorSet;

    private boolean bitmapsCreated;
    private Bitmap[] overlayBitmap;
    private Canvas[] overlayCanvas;
    private Bitmap overlayMaskBitmap;
    private Canvas overlayMaskCanvas;
    private float overlayCx;
    private float overlayCy;
    private float overlayRad;
    private Paint overlayEraserPaint;
    private Paint overlayMaskPaint;

    private Theme.ResourcesProvider resourcesProvider;

    private int overrideColorProgress;

    public interface OnCheckedChangeListener {
        void onCheckedChanged(Switch view, boolean isChecked);
    }

    public Switch(Context context) {
        this(context, null);
    }

    public Switch(Context context, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.resourcesProvider = resourcesProvider;
        rectF = new RectF();

        paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint2 = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint3 = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint4 = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint5 = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint2.setStyle(Paint.Style.STROKE);
        paint2.setStrokeCap(Paint.Cap.ROUND);
        paint2.setStrokeWidth(AndroidUtilities.dp(2));

        setHapticFeedbackEnabled(!CherrygramChatsConfig.INSTANCE.getDisableVibration());
    }

    @Keep
    public void setProgress(float value) {
        if (progress == value) {
            return;
        }
        progress = value;
        invalidate();
    }

    @Keep
    public float getProgress() {
        return progress;
    }

    @Keep
    public void setIconProgress(float value) {
        if (iconProgress == value) {
            return;
        }
        iconProgress = value;
        invalidate();
    }

    @Keep
    public float getIconProgress() {
        return iconProgress;
    }

    @Keep
    public void setMiuixScaleProgress(float value) {
        if (miuixScaleProgress == value) {
            return;
        }
        miuixScaleProgress = value;
        invalidate();
    }

    @Keep
    public float getMiuixScaleProgress() {
        return miuixScaleProgress;
    }

    private void cancelMiuixScaleAnimator() {
        if (miuixScaleAnimator != null) {
            miuixScaleAnimator.cancel();
            miuixScaleAnimator = null;
        }
    }

    @Keep
    public void setIosPressProgress(float value) {
        if (iosPressProgress == value) {
            return;
        }
        iosPressProgress = value;
        invalidate();
    }

    @Keep
    public float getIosPressProgress() {
        return iosPressProgress;
    }

    private void cancelIosPressAnimator() {
        if (iosPressAnimator != null) {
            iosPressAnimator.cancel();
            iosPressAnimator = null;
        }
    }

    private boolean isIosSwitch() {
        return isStandardSwitch()
                && !InterfaceStyle.isMiuix()
                && !InterfaceStyle.isMaterial()
                && !CherrygramAppearanceConfig.INSTANCE.getOneUI_SwitchStyle();
    }

    private void updateIosPressScale() {
        final boolean active = isIosSwitch() && isEnabled() && (drawRipple || isPressed());
        final float target = active ? 1f : 0f;
        if (target == iosPressTarget) {
            return;
        }
        iosPressTarget = target;
        cancelIosPressAnimator();
        final boolean animate = attachedToWindow
                && (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || ValueAnimator.getDurationScale() > 0f);
        if (!animate) {
            setIosPressProgress(target);
            return;
        }
        iosPressAnimator = ObjectAnimator.ofFloat(this, "iosPressProgress", target);
        iosPressAnimator.setDuration(140);
        iosPressAnimator.setInterpolator(IOS_INTERPOLATOR);
        iosPressAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                iosPressAnimator = null;
            }
        });
        iosPressAnimator.start();
    }

    private void updateMiuixThumbScale() {
        updateIosPressScale();
        final boolean active = isStandardSwitch() && InterfaceStyle.isMiuix()
                && isEnabled() && (drawRipple || isPressed() || isHovered());
        final float target = active ? 1f : 0f;
        if (target == miuixScaleTarget) {
            return;
        }
        miuixScaleTarget = target;
        cancelMiuixScaleAnimator();
        final boolean animate = attachedToWindow
                && (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || ValueAnimator.getDurationScale() > 0f);
        if (!animate) {
            setMiuixScaleProgress(target);
            return;
        }
        miuixScaleAnimator = ObjectAnimator.ofFloat(this, "miuixScaleProgress", target);
        miuixScaleAnimator.setDuration(380);
        miuixScaleAnimator.setInterpolator(MIUIX_SCALE);
        miuixScaleAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                miuixScaleAnimator = null;
            }
        });
        miuixScaleAnimator.start();
    }

    private void cancelCheckAnimator() {
        if (checkAnimator != null) {
            checkAnimator.cancel();
            checkAnimator = null;
        }
    }

    private void cancelIconAnimator() {
        if (iconAnimator != null) {
            iconAnimator.cancel();
            iconAnimator = null;
        }
    }

    public void setDrawIconType(int type) {
        drawIconType = type;
    }

    public void setDrawRipple(boolean value) {
        if (Build.VERSION.SDK_INT < 21 || value == drawRipple) {
            return;
        }
        drawRipple = value;

        if (rippleDrawable == null) {
            ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            ripplePaint.setColor(0xffffffff);
            Drawable maskDrawable;
            if (Build.VERSION.SDK_INT >= 23) {
                maskDrawable = null;
            } else {
                maskDrawable = new Drawable() {
                    @Override
                    public void draw(Canvas canvas) {
                        android.graphics.Rect bounds = getBounds();
                        canvas.drawCircle(bounds.centerX(), bounds.centerY(), AndroidUtilities.dp(18), ripplePaint);
                    }

                    @Override
                    public void setAlpha(int alpha) {

                    }

                    @Override
                    public void setColorFilter(ColorFilter colorFilter) {

                    }

                    @Override
                    public int getOpacity() {
                        return PixelFormat.UNKNOWN;
                    }
                };
            }
            ColorStateList colorStateList = new ColorStateList(
                new int[][]{StateSet.WILD_CARD},
                new int[]{0}
            );
            rippleDrawable = new BaseCell.RippleDrawableSafe(colorStateList, null, maskDrawable);
            if (Build.VERSION.SDK_INT >= 23) {
                rippleDrawable.setRadius(AndroidUtilities.dp(18));
            }
            rippleDrawable.setCallback(this);
        }
        if (isChecked && colorSet != 2 || !isChecked && colorSet != 1) {
            int color = Theme.getColor(isChecked ? Theme.key_switchTrackBlueSelectorChecked : Theme.key_switchTrackBlueSelector, resourcesProvider);
            color = processColor(color);
            ColorStateList colorStateList = new ColorStateList(
                new int[][]{StateSet.WILD_CARD},
                new int[]{color}
            );
            rippleDrawable.setColor(colorStateList);
            colorSet = isChecked ? 2 : 1;
        }
        if (Build.VERSION.SDK_INT >= 28 && value) {
            rippleDrawable.setHotspot(isChecked ? 0 : AndroidUtilities.dp(100), AndroidUtilities.dp(18));
        }
        rippleDrawable.setState(value ? pressedState : StateSet.NOTHING);
        updateMiuixThumbScale();
        invalidate();
    }

    @Override
    public void setPressed(boolean pressed) {
        super.setPressed(pressed);
        updateMiuixThumbScale();
    }

    @Override
    public void onHoverChanged(boolean hovered) {
        super.onHoverChanged(hovered);
        updateMiuixThumbScale();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        updateMiuixThumbScale();
    }

    @Override
    protected boolean verifyDrawable(Drawable who) {
        return super.verifyDrawable(who) || rippleDrawable != null && who == rippleDrawable;
    }

    protected int processColor(int color) {
        return color;
    }

    public void setColors(int track, int trackChecked, int thumb, int thumbChecked) {
        trackColorKey = track;
        trackCheckedColorKey = trackChecked;
        thumbColorKey = thumb;
        thumbCheckedColorKey = thumbChecked;
    }

    // Step response of the underdamped position spring, sampled on animator frames.
    private static final Interpolator MIUIX_POSITION = fraction -> {
        if (fraction >= 1f) return 1f;
        double phase = fraction * 0.64 * 2.0 * Math.PI / 0.346;
        return (float) (1.0 - Math.exp(-0.6 * phase) *
                (Math.cos(0.8 * phase) + 0.75 * Math.sin(0.8 * phase)));
    };
    // Step response of the thumb scale spring (dampingRatio=0.6, stiffness=987), sampled on animator frames.
    private static final double MIUIX_SCALE_OMEGA = 0.38 * Math.sqrt(987.0);
    private static final Interpolator MIUIX_SCALE = fraction -> {
        if (fraction >= 1f) return 1f;
        double phase = fraction * MIUIX_SCALE_OMEGA;
        return (float) (1.0 - Math.exp(-0.6 * phase) *
                (Math.cos(0.8 * phase) + 0.75 * Math.sin(0.8 * phase)));
    };

    // Adapted from kyleduo/SwitchButton (60a42e46), iOS style: 300ms AccelerateDecelerateInterpolator.
    private static final Interpolator IOS_INTERPOLATOR = new AccelerateDecelerateInterpolator();
    private static final float IOS_SWITCH_WIDTH = 46f;
    private static final float IOS_SWITCH_HEIGHT = 28f;
    private static final float IOS_THUMB_SIZE = 24f;
    private static final float IOS_THUMB_MARGIN = 2f;
    private static final float IOS_STROKE_WIDTH = 1.5f;
    private static final float IOS_PRESS_STRETCH = 4f;
    private static final int IOS_COLOR_ON = 0xFF43D95D;
    private static final int IOS_COLOR_ON_DISABLED = 0xFFB3ECBC;
    private static final int IOS_COLOR_OFF = 0xFFFEFEFE;
    private static final int IOS_COLOR_OFF_STROKE = 0xFFE6E6E6;
    private static final int IOS_COLOR_OFF_STROKE_DISABLED = 0xFFF0F0F0;
    private static final int IOS_COLOR_ON_DARK = 0xFF34C759;
    private static final int IOS_COLOR_ON_DARK_DISABLED = 0xFF2A5E35;
    private static final int IOS_COLOR_OFF_DARK = 0xFF39393D;
    private static final int IOS_COLOR_OFF_DARK_STROKE = 0xFF4A4A4F;
    private static final int IOS_COLOR_OFF_DARK_STROKE_DISABLED = 0xFF3A3A3D;

    private void animateToCheckedState(boolean newCheckedState) {
        checkAnimator = ObjectAnimator.ofFloat(this, "progress", newCheckedState ? 1 : 0);
        checkAnimator.setDuration(200);

        Interpolator interpolator = CubicBezierInterpolator.EASE_OUT_QUINT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && ValueAnimator.getDurationScale() >= 1f) {
            interpolator = CubicBezierInterpolator.EASE_OUT_BACK;
        }
        if (isStandardSwitch() && InterfaceStyle.isMiuix()) {
            checkAnimator.setDuration(640);
            interpolator = MIUIX_POSITION;
        } else if (isIosSwitch()) {
            checkAnimator.setDuration(300);
            interpolator = IOS_INTERPOLATOR;
        }
        checkAnimator.setInterpolator(interpolator);

        checkAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                checkAnimator = null;
            }
        });
        checkAnimator.start();
    }

    private void animateIcon(boolean newCheckedState) {
        iconAnimator = ObjectAnimator.ofFloat(this, "iconProgress", newCheckedState ? 1 : 0);
        iconAnimator.setDuration(200);
        iconAnimator.setInterpolator(Easings.easeInOutQuad);
        iconAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                iconAnimator = null;
            }
        });
        iconAnimator.start();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attachedToWindow = true;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        attachedToWindow = false;
        cancelMiuixScaleAnimator();
        cancelIosPressAnimator();
    }

    public void setOnCheckedChangeListener(OnCheckedChangeListener listener) {
        onCheckedChangeListener = listener;
    }

    public void setChecked(boolean checked, boolean animated) {
        setChecked(checked, drawIconType, animated);
    }

    public void setChecked(boolean checked, int iconType, boolean animated) {
        if (checked != isChecked) {
            isChecked = checked;
            if (attachedToWindow && animated) {
                if (!CherrygramChatsConfig.INSTANCE.getDisableVibration()) vibrateChecked();
                animateToCheckedState(checked);
            } else {
                cancelCheckAnimator();
                setProgress(checked ? 1.0f : 0.0f);
            }
            if (onCheckedChangeListener != null) {
                onCheckedChangeListener.onCheckedChanged(this, checked);
            }
        }
        setDrawIconType(iconType, animated);
    }

    public void setIcon(int icon) {
        if (icon != 0) {
            iconDrawable = getResources().getDrawable(icon).mutate();
            if (iconDrawable != null) {
                iconDrawable.setColorFilter(new PorterDuffColorFilter(lastIconColor = Theme.getColor(isChecked ? trackCheckedColorKey : trackColorKey, resourcesProvider), PorterDuff.Mode.MULTIPLY));
            }
        } else {
            iconDrawable = null;
        }
        invalidate();
    }

    public void setIconVisible(boolean visible, boolean animated) {
        animatorIconVisibility.setValue(visible, animated);
    }

    public void setDrawIconType(int iconType, boolean animated) {
        if (drawIconType != iconType) {
            drawIconType = iconType;
            if (attachedToWindow && animated) {
                animateIcon(iconType == 0);
            } else {
                cancelIconAnimator();
                setIconProgress(iconType == 0 ? 1.0f : 0.0f);
            }
        }
    }

    public boolean hasIcon() {
        return iconDrawable != null;
    }

    public boolean isChecked() {
        return isChecked;
    }

    public void setOverrideColor(int override) {
        if (overrideColorProgress == override) {
            return;
        }
        if (overlayBitmap == null) {
            try {
                overlayBitmap = new Bitmap[2];
                overlayCanvas = new Canvas[2];
                for (int a = 0; a < 2; a++) {
                    overlayBitmap[a] = Bitmap.createBitmap(getMeasuredWidth(), getMeasuredHeight(), Bitmap.Config.ARGB_8888);
                    overlayCanvas[a] = new Canvas(overlayBitmap[a]);
                }
                overlayMaskBitmap = Bitmap.createBitmap(getMeasuredWidth(), getMeasuredHeight(), Bitmap.Config.ARGB_8888);
                overlayMaskCanvas = new Canvas(overlayMaskBitmap);

                overlayEraserPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                overlayEraserPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));

                overlayMaskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                overlayMaskPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
                bitmapsCreated = true;
            } catch (Throwable e) {
                return;
            }
        }
        if (!bitmapsCreated) {
            return;
        }
        overrideColorProgress = override;
        overlayCx = 0;
        overlayCy = 0;
        overlayRad = 0;
        invalidate();
    }

    public void setOverrideColorProgress(float cx, float cy, float rad) {
        overlayCx = cx;
        overlayCy = cy;
        overlayRad = rad;
        invalidate();
    }

    private boolean isStandardSwitch() {
        return trackColorKey == Theme.key_switchTrack && trackCheckedColorKey == Theme.key_switchTrackChecked
                && thumbColorKey == Theme.key_windowBackgroundWhite && thumbCheckedColorKey == Theme.key_windowBackgroundWhite
                && overrideColorProgress == 0 && iconDrawable == null && drawIconType == 0 && iconAnimator == null;
    }

    private boolean rowManaged;

    public float rowAlpha() {
        return isEnabled() || (isStandardSwitch() && InterfaceStyle.isMiuix()) || isIosSwitch() ? 1f : 0.5f;
    }

    // Called before FrameLayout measures its children, including after a live style change.
    public void prepareRowMeasure() {
        rowManaged = true;
        final int widthDp;
        if (isStandardSwitch() && InterfaceStyle.isMiuix()) {
            widthDp = MiuixTokens.SWITCH_WIDTH;
        } else if (isIosSwitch()) {
            widthDp = (int) IOS_SWITCH_WIDTH;
        } else {
            widthDp = 39;
        }
        getLayoutParams().width = AndroidUtilities.dp(widthDp);
    }

    public int rowTextExtraWidth(View label) {
        if (getVisibility() == GONE || (!((isStandardSwitch() && InterfaceStyle.isMiuix()) || isIosSwitch()))) return 0;
        android.view.ViewGroup.MarginLayoutParams track = (android.view.ViewGroup.MarginLayoutParams) getLayoutParams();
        android.view.ViewGroup.MarginLayoutParams text = (android.view.ViewGroup.MarginLayoutParams) label.getLayoutParams();
        boolean rtl = org.telegram.messenger.LocaleController.isRTL;
        final int spacing = InterfaceStyle.isMiuix() ? MiuixTokens.ROW_SPACING : 12;
        return Math.max(0, track.width + AndroidUtilities.dp(spacing)
                + (rtl ? track.leftMargin - text.leftMargin : track.rightMargin - text.rightMargin));
    }

    // Adapted from kyleduo/SwitchButton (60a42e46): ios_back_drawable.xml, ios_off.xml, ios_thumb_selector.xml.
    private void drawIosSwitch(Canvas canvas) {
        final float maxShadowPad = AndroidUtilities.dpf2(2f);
        final float availW = Math.max(1f, getWidth() - maxShadowPad * 2f);
        final float availH = Math.max(1f, getHeight() - maxShadowPad * 2f);
        final float unit = Math.min(AndroidUtilities.dpf2(1f),
                Math.min(availW / IOS_SWITCH_WIDTH, availH / IOS_SWITCH_HEIGHT));
        final float halfW = IOS_SWITCH_WIDTH * unit * 0.5f;
        final float halfH = IOS_SWITCH_HEIGHT * unit * 0.5f;
        final float cx = getWidth() * 0.5f;
        final float cy = getHeight() * 0.5f;
        final float t = Math.max(0f, Math.min(1f, progress));
        final boolean enabled = isEnabled();
        final boolean dark = resourcesProvider != null ? resourcesProvider.isDark()
                : (Theme.isCurrentThemeDark() || Theme.isCurrentThemeNight());

        final int onColor = dark
                ? (enabled ? IOS_COLOR_ON_DARK : IOS_COLOR_ON_DARK_DISABLED)
                : (enabled ? IOS_COLOR_ON : IOS_COLOR_ON_DISABLED);
        final int offColor = dark ? IOS_COLOR_OFF_DARK : IOS_COLOR_OFF;
        final int offStrokeColor = dark
                ? (enabled ? IOS_COLOR_OFF_DARK_STROKE : IOS_COLOR_OFF_DARK_STROKE_DISABLED)
                : (enabled ? IOS_COLOR_OFF_STROKE : IOS_COLOR_OFF_STROKE_DISABLED);

        // Track fill (smooth cross-blend from iOS off surface to #43D95D green).
        rectF.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH);
        paint.setColor(ColorUtils.blendARGB(offColor, onColor, t));
        canvas.drawRoundRect(rectF, halfH, halfH, paint);

        // Track 1.5dp border on unchecked state (fades out cleanly as it switches ON).
        final float borderAlpha = 1f - t;
        if (borderAlpha > 0.01f) {
            final float strokeW = IOS_STROKE_WIDTH * unit;
            paint2.setStrokeWidth(strokeW);
            paint2.setColor(ColorUtils.setAlphaComponent(offStrokeColor,
                    Math.round(Color.alpha(offStrokeColor) * borderAlpha)));
            rectF.inset(strokeW * 0.5f, strokeW * 0.5f);
            final float innerR = Math.max(0f, halfH - strokeW * 0.5f);
            canvas.drawRoundRect(rectF, innerR, innerR, paint2);
        }

        // Thumb capsule geometry (stretches slightly inward on press like iOS UISwitch).
        final float thumbDiam = IOS_THUMB_SIZE * unit;
        final float thumbR = thumbDiam * 0.5f;
        final float inset = IOS_THUMB_MARGIN * unit;
        final float extraW = enabled ? IOS_PRESS_STRETCH * unit * iosPressProgress : 0f;
        final float thumbW = thumbDiam + extraW;
        final float minLeft = cx - halfW + inset;
        final float maxLeft = cx + halfW - inset - thumbW;
        final boolean rtl = org.telegram.messenger.LocaleController.isRTL;
        final float travelT = rtl ? (1f - t) : t;
        final float thumbLeft = minLeft + (maxLeft - minLeft) * travelT;
        final float thumbTop = cy - thumbR;
        final float thumbRight = thumbLeft + thumbW;
        final float thumbBottom = cy + thumbR;

        // Two-pass soft offset drop shadow matching kyleduo ios_thumb.png (zero saveLayer / zero allocs).
        final int outerShadowAlpha = dark ? (enabled ? 0x36 : 0x20) : (enabled ? 0x16 : 0x0C);
        final int innerShadowAlpha = dark ? (enabled ? 0x42 : 0x26) : (enabled ? 0x1E : 0x10);
        paint.setColor(outerShadowAlpha << 24);
        rectF.set(thumbLeft - 0.5f * unit, thumbTop + 1.8f * unit, thumbRight + 0.5f * unit, thumbBottom + 2.4f * unit);
        canvas.drawRoundRect(rectF, thumbR + 0.5f * unit, thumbR + 0.5f * unit, paint);

        paint.setColor(innerShadowAlpha << 24);
        rectF.set(thumbLeft, thumbTop + 0.9f * unit, thumbRight, thumbBottom + 1.3f * unit);
        canvas.drawRoundRect(rectF, thumbR, thumbR, paint);

        // Crisp thumb fill.
        final int thumbColor = dark
                ? (enabled ? 0xFFFFFFFF : 0xFFB0B0B5)
                : (enabled ? 0xFFFFFFFF : 0xFFF7F7F7);
        paint.setColor(thumbColor);
        rectF.set(thumbLeft, thumbTop, thumbRight, thumbBottom);
        canvas.drawRoundRect(rectF, thumbR, thumbR, paint);

        // Delicate outer rim around the white thumb for separation on light tracks.
        paint2.setStrokeWidth(Math.max(0.5f, 0.5f * unit));
        paint2.setColor(dark ? 0x22000000 : 0x14000000);
        canvas.drawRoundRect(rectF, thumbR, thumbR, paint2);
    }

    private void drawMiuixSwitch(Canvas canvas) {
        final float unit = Math.min(AndroidUtilities.dpf2(1f), Math.min(
                getWidth() / (float) MiuixTokens.SWITCH_WIDTH, getHeight() / (float) MiuixTokens.SWITCH_HEIGHT));
        final float halfWidth = MiuixTokens.SWITCH_WIDTH * unit * 0.5f;
        final float radius = MiuixTokens.SWITCH_HEIGHT * unit * 0.5f;
        final float cx = getWidth() * 0.5f;
        final float cy = getHeight() * 0.5f;
        final float t = Math.max(0f, Math.min(1f, progress));
        final float direction = org.telegram.messenger.LocaleController.isRTL ? -1f : 1f;
        final float tx = cx + (progress - 0.5f) * direction * MiuixTokens.SWITCH_TRAVEL * unit;
        final boolean enabled = isEnabled();
        final int off = processColor(InterfaceStyle.miuixSwitchColor(false, false, enabled,
                Theme.getColor(trackColorKey, resourcesProvider)));
        final int on = processColor(InterfaceStyle.miuixSwitchColor(true, false, enabled,
                Theme.getColor(trackCheckedColorKey, resourcesProvider)));
        rectF.set(cx - halfWidth, cy - radius, cx + halfWidth, cy + radius);
        paint.setColor(ColorUtils.blendARGB(off, on, t));
        canvas.drawRoundRect(rectF, radius, radius, paint);
        final int thumb = Theme.getColor(Theme.key_checkboxCheck, resourcesProvider);
        paint.setColor(processColor(ColorUtils.blendARGB(
                InterfaceStyle.miuixSwitchColor(false, true, enabled, thumb),
                InterfaceStyle.miuixSwitchColor(true, true, enabled, thumb), t)));
        final float scale = enabled ? 1f + (MiuixTokens.SWITCH_PRESSED_SCALE - 1f) * miuixScaleProgress : 1f;
        canvas.drawCircle(tx, cy, MiuixTokens.SWITCH_THUMB * 0.5f * unit * scale, paint);
    }

    private void drawMaterialSwitch(Canvas canvas) {
        // Fit the 52 × 32 Material track into the native preference control.
        final float unit = Math.min(AndroidUtilities.dpf2(0.75f), Math.min(getWidth() / 52f, getHeight() / 32f));
        final float cx = getWidth() * 0.5f;
        final float cy = getHeight() * 0.5f;
        final float t = Math.max(0f, Math.min(1f, progress));
        final float tx = cx + (20f * t - 10f) * unit;
        final int track = processColor(Theme.getColor(trackColorKey, resourcesProvider));
        final int checked = processColor(Theme.getColor(trackCheckedColorKey, resourcesProvider));
        final int outline = processColor(Theme.getColor(Theme.key_radioBackground, resourcesProvider));
        final int thumb = processColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayIcon, resourcesProvider));
        final int onPrimary = processColor(Theme.getColor(Theme.key_checkboxCheck, resourcesProvider));

        rectF.set(cx - 26f * unit, cy - 16f * unit, cx + 26f * unit, cy + 16f * unit);
        paint.setColor(ColorUtils.blendARGB(outline, checked, t));
        canvas.drawRoundRect(rectF, 16f * unit, 16f * unit, paint);
        rectF.inset(2f * unit, 2f * unit);
        paint.setColor(ColorUtils.blendARGB(track, checked, t));
        canvas.drawRoundRect(rectF, 14f * unit, 14f * unit, paint);

        if (rippleDrawable != null) {
            final int radius = AndroidUtilities.dp(18);
            final int x = Math.round(tx);
            final int y = Math.round(cy);
            rippleDrawable.setBounds(x - radius, y - radius, x + radius, y + radius);
            rippleDrawable.draw(canvas);
        }
        paint.setColor(ColorUtils.blendARGB(thumb, onPrimary, t));
        final float thumbRadius = drawRipple || isPressed() ? 14f : 8f + 4f * t;
        canvas.drawCircle(tx, cy, thumbRadius * unit, paint);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (getVisibility() != VISIBLE) {
            return;
        }
        if (isStandardSwitch() && InterfaceStyle.isMiuix()) {
            drawMiuixSwitch(canvas);
            return;
        }
        if (isStandardSwitch() && InterfaceStyle.isMaterial()) {
            drawMaterialSwitch(canvas);
            return;
        }
        if (isIosSwitch()) {
            drawIosSwitch(canvas);
            return;
        }

        int x;
        float y;
        int tx;
        int width = AndroidUtilities.dp(30.5F);
        int thumb;

        if (CherrygramAppearanceConfig.INSTANCE.getOneUI_SwitchStyle()) {
            thumb = AndroidUtilities.dp(17.5F);
            x = (getMeasuredWidth() - width) / 2;
            y = getMeasuredHeight() / 2 - thumb / 2;

            float start = x + thumb / 2f + AndroidUtilities.dp(1);
            float end = x + width - thumb / 2f + AndroidUtilities.dp(2);

            tx = (int) (start + (end - start) * progress);
        } else {
            thumb = AndroidUtilities.dp(20);
            x = (getMeasuredWidth() - width) / 2;
            y = (getMeasuredHeight() - AndroidUtilities.dpf2(14)) / 2;

            tx = x + AndroidUtilities.dp(7) + (int) (AndroidUtilities.dp(17) * progress);
        }

        int ty = getMeasuredHeight() / 2;


        int color1;
        int color2;
        int color3;
        int color4;
        int color5;
        float colorProgress;
        int r1;
        int r2;
        int g1;
        int g2;
        int b1;
        int b2;
        int a1;
        int a2;
        int red;
        int green;
        int blue;
        int alpha;
        int color;

        for (int a = 0; a < 2; a++) {
            if (a == 1 && overrideColorProgress == 0) {
                continue;
            }
            Canvas canvasToDraw = a == 0 ? canvas : overlayCanvas[0];

            if (a == 1) {
                overlayBitmap[0].eraseColor(0);
                paint.setColor(0xff000000);
                overlayMaskCanvas.drawRect(0, 0, overlayMaskBitmap.getWidth(), overlayMaskBitmap.getHeight(), paint);
                overlayMaskCanvas.drawCircle(overlayCx - getX(), overlayCy - getY(), overlayRad, overlayEraserPaint);
            }
            if (overrideColorProgress == 1) {
                colorProgress = a == 0 ? 0 : 1;
            } else if (overrideColorProgress == 2) {
                colorProgress = a == 0 ? 1 : 0;
            } else {
                colorProgress = progress;
            }

            color1 = processColor(Theme.getColor(trackColorKey, resourcesProvider));
            color2 = processColor(Theme.getColor(trackCheckedColorKey, resourcesProvider));
            color3 = processColor(Theme.getColor(Theme.key_alwaysWhite, resourcesProvider));
            color4 = processColor(Theme.getColor(Theme.key_alwaysGray, resourcesProvider));
            color5 = processColor(Theme.getColor(Theme.key_alwaysGrayDarkTheme, resourcesProvider));

            if (a == 0 && iconDrawable != null && lastIconColor != (isChecked ? color2 : color1)) {
                iconDrawable.setColorFilter(new PorterDuffColorFilter(lastIconColor = (isChecked ? color2 : color1), PorterDuff.Mode.MULTIPLY));
            }

            r1 = Color.red(color1);
            r2 = Color.red(color2);
            g1 = Color.green(color1);
            g2 = Color.green(color2);
            b1 = Color.blue(color1);
            b2 = Color.blue(color2);
            a1 = Color.alpha(color1);
            a2 = Color.alpha(color2);

            red = (int) (r1 + (r2 - r1) * colorProgress);
            green = (int) (g1 + (g2 - g1) * colorProgress);
            blue = (int) (b1 + (b2 - b1) * colorProgress);
            alpha = (int) (a1 + (a2 - a1) * colorProgress);
            color = ((alpha & 0xff) << 24) | ((red & 0xff) << 16) | ((green & 0xff) << 8) | (blue & 0xff);
            paint.setColor(color);
            paint2.setColor(color);
            paint3.setColor(color3);
            paint4.setColor(color4);
            paint5.setColor(color5);

            if (CherrygramAppearanceConfig.INSTANCE.getOneUI_SwitchStyle()) {
                rectF.set(x, y, getMeasuredWidth(), getMeasuredHeight() / 2 + thumb / 2);
                if (!isChecked && Color.alpha(color) < 255) {
                    Paint grayPaint = Theme.isCurrentThemeDark() || Theme.isCurrentThemeNight() ? paint5 : paint4;
                    canvasToDraw.drawRoundRect(rectF, AndroidUtilities.dpf2(11), AndroidUtilities.dpf2(11), grayPaint);
                    canvasToDraw.drawCircle(tx, ty, AndroidUtilities.dpf2(11), grayPaint);
                }
                canvasToDraw.drawRoundRect(rectF, AndroidUtilities.dpf2(11), AndroidUtilities.dpf2(11), paint);
                canvasToDraw.drawCircle(tx, ty, AndroidUtilities.dpf2(11), paint);
            } else {
                rectF.set(x, y, x + width, y + AndroidUtilities.dpf2(14));
                canvasToDraw.drawRoundRect(rectF, AndroidUtilities.dpf2(7), AndroidUtilities.dpf2(7), paint);
                canvasToDraw.drawCircle(tx, ty, AndroidUtilities.dpf2(10), paint);
            }

            if (a == 0 && rippleDrawable != null) {
                rippleDrawable.setBounds(tx - AndroidUtilities.dp(18), ty - AndroidUtilities.dp(18), tx + AndroidUtilities.dp(18), ty + AndroidUtilities.dp(18));
                rippleDrawable.draw(canvasToDraw);
            } else if (a == 1) {
                canvasToDraw.drawBitmap(overlayMaskBitmap, 0, 0, overlayMaskPaint);
            }
        }
        if (overrideColorProgress != 0) {
            canvas.drawBitmap(overlayBitmap[0], 0, 0, null);
        }

        for (int a = 0; a < 2; a++) {
            if (a == 1 && overrideColorProgress == 0) {
                continue;
            }
            Canvas canvasToDraw = a == 0 ? canvas : overlayCanvas[1];

            if (a == 1) {
                overlayBitmap[1].eraseColor(0);
            }
            if (overrideColorProgress == 1) {
                colorProgress = a == 0 ? 0 : 1;
            } else if (overrideColorProgress == 2) {
                colorProgress = a == 0 ? 1 : 0;
            } else {
                colorProgress = progress;
            }

            color1 = Theme.getColor(thumbColorKey, resourcesProvider);
            color2 = processColor(Theme.getColor(thumbCheckedColorKey, resourcesProvider));
            r1 = Color.red(color1);
            r2 = Color.red(color2);
            g1 = Color.green(color1);
            g2 = Color.green(color2);
            b1 = Color.blue(color1);
            b2 = Color.blue(color2);
            a1 = Color.alpha(color1);
            a2 = Color.alpha(color2);

            red = (int) (r1 + (r2 - r1) * colorProgress);
            green = (int) (g1 + (g2 - g1) * colorProgress);
            blue = (int) (b1 + (b2 - b1) * colorProgress);
            alpha = (int) (a1 + (a2 - a1) * colorProgress);
            paint.setColor(((alpha & 0xff) << 24) | ((red & 0xff) << 16) | ((green & 0xff) << 8) | (blue & 0xff));

            if (CherrygramAppearanceConfig.INSTANCE.getOneUI_SwitchStyle()) {
                canvasToDraw.drawCircle(tx, ty, AndroidUtilities.dp(9.5F), paint3);
            } else {
                canvasToDraw.drawCircle(tx, ty, AndroidUtilities.dp(8), paint);
            }

            if (a == 0) {
                if (iconDrawable != null) {
                    final float factor = animatorIconVisibility.getFloatValue();
                    if (factor > 0) {
                        final boolean needScale = factor < 1;
                        if (needScale) {
                            canvas.save();
                            canvas.scale(factor, factor, tx, ty);
                        }
                        iconDrawable.setBounds(tx - iconDrawable.getIntrinsicWidth() / 2, ty - iconDrawable.getIntrinsicHeight() / 2, tx + iconDrawable.getIntrinsicWidth() / 2, ty + iconDrawable.getIntrinsicHeight() / 2);
                        iconDrawable.draw(canvasToDraw);
                        if (needScale) {
                            canvas.restore();
                        }
                    }
                } else if (drawIconType == 1) {
                    tx -= AndroidUtilities.dp(10.8f) - AndroidUtilities.dp(1.3f) * progress;
                    ty -= AndroidUtilities.dp(8.5f) - AndroidUtilities.dp(0.5f) * progress;
                    int startX2 = (int) AndroidUtilities.dpf2(4.6f) + tx;
                    int startY2 = (int) (AndroidUtilities.dpf2(9.5f) + ty);
                    int endX2 = startX2 + AndroidUtilities.dp(2);
                    int endY2 = startY2 + AndroidUtilities.dp(2);

                    int startX = (int) AndroidUtilities.dpf2(7.5f) + tx;
                    int startY = (int) AndroidUtilities.dpf2(5.4f) + ty;
                    int endX = startX + AndroidUtilities.dp(7);
                    int endY = startY + AndroidUtilities.dp(7);

                    startX = (int) (startX + (startX2 - startX) * progress);
                    startY = (int) (startY + (startY2 - startY) * progress);
                    endX = (int) (endX + (endX2 - endX) * progress);
                    endY = (int) (endY + (endY2 - endY) * progress);
                    canvasToDraw.drawLine(startX, startY, endX, endY, paint2);

                    startX = (int) AndroidUtilities.dpf2(7.5f) + tx;
                    startY = (int) AndroidUtilities.dpf2(12.5f) + ty;
                    endX = startX + AndroidUtilities.dp(7);
                    endY = startY - AndroidUtilities.dp(7);
                    canvasToDraw.drawLine(startX, startY, endX, endY, paint2);
                } else if (drawIconType == 2 || iconAnimator != null) {
                    paint2.setAlpha((int) (255 * (1.0f - iconProgress)));
                    canvasToDraw.drawLine(tx, ty, tx, ty - AndroidUtilities.dp(5), paint2);
                    canvasToDraw.save();
                    canvasToDraw.rotate(-90 * iconProgress, tx, ty);
                    canvasToDraw.drawLine(tx, ty, tx + AndroidUtilities.dp(4), ty, paint2);
                    canvasToDraw.restore();
                }
            }
            if (a == 1) {
                canvasToDraw.drawBitmap(overlayMaskBitmap, 0, 0, overlayMaskPaint);
            }
        }
        if (overrideColorProgress != 0) {
            canvas.drawBitmap(overlayBitmap[1], 0, 0, null);
        }
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.Switch");
        info.setCheckable(true);
        info.setChecked(isChecked);
        //info.setContentDescription(isChecked ? LocaleController.getString(R.string.NotificationsOn) : LocaleController.getString(R.string.NotificationsOff));
    }

    private void vibrateChecked() {
        try {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
        } catch (Exception ignore) {}
    }
}
