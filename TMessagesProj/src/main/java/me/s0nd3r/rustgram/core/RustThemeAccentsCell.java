package me.s0nd3r.rustgram.core;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.RadioButton;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import me.s0nd3r.rustgram.design.ThemeHairline;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;

import java.util.List;

import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;

public final class RustThemeAccentsCell extends LinearLayout implements Theme.Colorable {
    private static final int[] QUICK_ACCENTS = {
            0, 0xFF3390EC, 0xFF007AFF, 0xFF5E5CE6, 0xFFBF5AF2,
            0xFFFF375F, 0xFFFF6B35, 0xFF34C759, 0xFF30B0C7, 0xFFFFB020
    };
    private static final int[] ACCENT_NAMES = {
            R.string.Default, R.string.ColorBlue, R.string.ColorBlue, R.string.ColorViolet, R.string.ColorViolet,
            R.string.ColorPink, R.string.ColorOrange, R.string.ColorGreen, R.string.ColorCyan, R.string.ColorYellow
    };

    private final RecyclerListView accentsList;
    private final BaseFragment parentFragment;
    private final Runnable onUpdated;
    private List<PickerPresetItem> entries;
    private int defaultAccent;

    public RustThemeAccentsCell(Context context, BaseFragment fragment, Runnable onUpdated) {
        super(context);
        parentFragment = fragment;
        this.onUpdated = onUpdated;
        setOrientation(VERTICAL);
        accentsList = new RecyclerListView(context) {
            @Override public Integer getSelectorColor(int position) { return 0; }
        };
        accentsList.setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false));
        accentsList.setAdapter(new AccentsAdapter());
        accentsList.setClipToPadding(false);
        accentsList.setPadding(dp(14), 0, dp(14), dp(4));
        accentsList.setItemAnimator(null);
        addView(accentsList, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 52));
    }

    public void setPresets(List<PickerPresetItem> presets) {
        entries = presets;
    }

    private int resolveDefaultAccent(String selected) {
        if (entries != null) {
            for (PickerPresetItem entry : entries) {
                if (selected.equals(entry.getId())) return entry.getAccentArgb();
            }
        }
        return Theme.getColor(Theme.key_windowBackgroundWhiteBlueText);
    }

    public void updateAccents(boolean animated) {
        final String selected = RustThemeController.selectedPickerId();
        final boolean visible = !TextUtils.isEmpty(selected);
        if (visible) defaultAccent = resolveDefaultAccent(selected);
        accentsList.setVisibility(visible ? VISIBLE : GONE);
        final int active = visible ? CherrygramAppearanceConfig.INSTANCE.getEffectiveCustomAccentArgb() : 0;
        for (int i = 0; i < accentsList.getChildCount(); i++) {
            AccentCircleView child = (AccentCircleView) accentsList.getChildAt(i);
            if (visible) child.updateChecked(active, animated);
            else child.finishAnimation();
        }
    }

    @Override public void updateColors() {
        setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        accentsList.invalidateViews();
    }

    private class AccentsAdapter extends RecyclerListView.SelectionAdapter {
        @Override public boolean isEnabled(RecyclerView.ViewHolder holder) { return true; }

        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new RecyclerListView.Holder(new AccentCircleView(parent.getContext()));
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            AccentCircleView view = (AccentCircleView) holder.itemView;
            int color = QUICK_ACCENTS[position];
            view.setColor(color);
            String label = LocaleController.getString(ACCENT_NAMES[position]);
            if (position == 1) label += " Telegram";
            if (position == 2) label += " iOS";
            if (position == 3) label += " / " + LocaleController.getString(R.string.ColorBlue);
            view.setContentDescription(LocaleController.getString(R.string.ColorPickerMainColor) + ": " + label);
            view.setOnClickListener(v -> {
                if (v.isSelected()) return;
                RustThemeController.applyCustomAccent(color, parentFragment);
                updateAccents(true);
                onUpdated.run();
            });
        }

        @Override public int getItemCount() { return QUICK_ACCENTS.length; }
    }

    private class AccentCircleView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int accentArgb, displayArgb;
        private int checkColor;
        private float checked;
        private ValueAnimator anim;

        AccentCircleView(Context context) {
            super(context);
        }

        void setColor(int argb) {
            accentArgb = argb;
            updateChecked(CherrygramAppearanceConfig.INSTANCE.getEffectiveCustomAccentArgb(), false);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            // RecyclerView can reattach a cached swatch without binding it again.
            updateChecked(CherrygramAppearanceConfig.INSTANCE.getEffectiveCustomAccentArgb(), false);
        }

        void updateChecked(int active, boolean animated) {
            int color = accentArgb == 0 ? defaultAccent : accentArgb;
            if (color != displayArgb) {
                displayArgb = color;
                checkColor = ThemeHairline.selectionMark(0, 0, color);
                invalidate();
            }
            boolean selected = active == accentArgb;
            float target = selected ? 1f : 0f;
            if (selected == isSelected() && (checked == target || anim != null && anim.isRunning())) return;
            setSelected(selected);
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            if (!animated || !isShown() || checked == target) {
                checked = target;
                invalidate();
                return;
            }
            anim = ValueAnimator.ofFloat(checked, target);
            anim.addUpdateListener(a -> {
                checked = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.setDuration(160);
            anim.start();
        }

        private void finishAnimation() {
            if (anim != null) {
                anim.cancel();
                anim = null;
            }
            checked = isSelected() ? 1f : 0f;
        }

        @Override protected void onDetachedFromWindow() {
            finishAnimation();
            super.onDetachedFromWindow();
        }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(RadioButton.class.getName());
            info.setCheckable(true);
            info.setChecked(isSelected());
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(dp(48), dp(48));
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float outerR = dp(15);

            int drawColor = displayArgb;

            if (accentArgb == 0) {
                // Default / reset swatch: ring + subtle center dot
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(2));
                int neutral = Theme.isCurrentThemeDark() ? 0x66FFFFFF : 0x55000000;
                paint.setColor(ColorUtils.blendARGB(neutral, drawColor, checked));
                canvas.drawCircle(cx, cy, outerR - dp(2), paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(drawColor);
                canvas.drawCircle(cx, cy, outerR - dp(6) - dp(1.5f) * checked, paint);
            } else {
                if (checked > 0f) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(dp(2.5f));
                    paint.setColor(ColorUtils.setAlphaComponent(drawColor, Math.round(255f * checked)));
                    canvas.drawCircle(cx, cy, outerR - dp(1.25f), paint);
                }

                paint.setStyle(Paint.Style.FILL);
                paint.setColor(drawColor);
                canvas.drawCircle(cx, cy, outerR - dp(4.5f) * checked, paint);
            }

            int border = ThemeHairline.between(drawColor, Theme.getColor(Theme.key_windowBackgroundWhite));
            if (border != 0) {
                float radius = accentArgb == 0 ? outerR - dp(6) - dp(1.5f) * checked : outerR - dp(4.5f) * checked;
                paint.setStrokeWidth(1f);
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(border);
                canvas.drawCircle(cx, cy, radius - .5f, paint);
            }

            if (checked > 0.05f && accentArgb != 0) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(2f));
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeJoin(Paint.Join.ROUND);
                paint.setColor(ColorUtils.setAlphaComponent(checkColor, Math.round(255f * checked)));
                float s = dp(4.2f) * checked;
                canvas.drawLine(cx - s, cy + s * 0.05f, cx - s * 0.25f, cy + s * 0.7f, paint);
                canvas.drawLine(cx - s * 0.25f, cy + s * 0.7f, cx + s, cy - s * 0.65f, paint);
            }
        }
    }
}
