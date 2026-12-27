package me.s0nd3r.rustgram.core;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;

import java.util.ArrayList;
import java.util.List;

import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;

/**
 * Native Telegram-styled horizontal carousel of RustGram palettes + accent dots,
 * embedded directly inside {@link org.telegram.ui.ThemeActivity} so all theme
 * controls live on a single unified screen.
 */
public class RustThemePresetsRowCell extends LinearLayout implements Theme.Colorable {

    private static final int CARD_WIDTH_DP = 76;
    private static final int CARD_HEIGHT_DP = 104;
    private static final int CARD_RADIUS_DP = 10;

    private static final int[] QUICK_ACCENTS = new int[]{
            0, // Reset to preset default
            0xFF3390EC, // Telegram Blue
            0xFF007AFF, // iOS Blue
            0xFF5E5CE6, // Indigo
            0xFFBF5AF2, // Purple
            0xFFFF375F, // Pink
            0xFFFF6B35, // Rust Orange
            0xFF34C759, // Green
            0xFF30B0C7, // Teal
            0xFFFFB020  // Amber
    };

    private final BaseFragment parentFragment;
    private final RecyclerListView presetsList;
    private final PresetsAdapter presetsAdapter;
    private final RecyclerListView accentsList;
    private final AccentsAdapter accentsAdapter;
    private final ArrayList<PickerPresetItem> items = new ArrayList<>();
    private final Runnable onUpdated;

    public RustThemePresetsRowCell(Context context, BaseFragment fragment, Runnable onUpdated) {
        super(context);
        this.parentFragment = fragment;
        this.onUpdated = onUpdated;
        setOrientation(VERTICAL);

        presetsAdapter = new PresetsAdapter(context);
        presetsList = new RecyclerListView(context) {
            @Override
            public Integer getSelectorColor(int position) {
                return 0;
            }
        };
        presetsList.setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false));
        presetsList.setAdapter(presetsAdapter);
        presetsList.setClipToPadding(false);
        presetsList.setClipChildren(false);
        presetsList.setPadding(dp(12), dp(6), dp(12), dp(4));
        presetsList.setItemAnimator(null);
        presetsList.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        addView(presetsList, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, CARD_HEIGHT_DP + 36, 0, 0, 0, 0));

        accentsAdapter = new AccentsAdapter(context);
        accentsList = new RecyclerListView(context) {
            @Override
            public Integer getSelectorColor(int position) {
                return 0;
            }
        };
        accentsList.setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false));
        accentsList.setAdapter(accentsAdapter);
        accentsList.setClipToPadding(false);
        accentsList.setPadding(dp(12), dp(2), dp(12), dp(8));
        accentsList.setItemAnimator(null);
        accentsList.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        addView(accentsList, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48, 0, 0, 0, 0));

        reload();
    }

    public void reload() {
        items.clear();
        boolean dark = Theme.isCurrentThemeDark();
        int canvas = Theme.getColor(Theme.key_chat_wallpaper);
        if (canvas == 0) {
            canvas = dark ? 0xFF0E1621 : 0xFFE6EBEE;
        }
        int bar = Theme.getColor(Theme.key_actionBarDefault);
        int inBubble = Theme.getColor(Theme.key_chat_inBubble);
        int outBubble = Theme.getColor(Theme.key_chat_outBubble);
        int accent = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText);
        items.add(new PickerPresetItem(
                RustThemeController.SCHEME_AUTO_RUST,
                LocaleController.getString(R.string.QualityAuto),
                dark,
                canvas,
                Theme.getColor(Theme.key_windowBackgroundWhite),
                bar,
                inBubble,
                outBubble,
                accent
        ));
        List<PickerPresetItem> presets = RustThemeController.getPickerPresetItems();
        items.addAll(presets);
        presetsAdapter.notifyDataSetChanged();
        accentsAdapter.notifyDataSetChanged();
        scrollToSelected(false);
    }

    private void scrollToSelected(boolean smooth) {
        String selectedId = RustThemeController.selectedPickerId();
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).getId().equals(selectedId)) {
                if (smooth) {
                    presetsList.smoothScrollToPosition(i);
                } else {
                    LinearLayoutManager lm = (LinearLayoutManager) presetsList.getLayoutManager();
                    if (lm != null) {
                        lm.scrollToPositionWithOffset(i, dp(24));
                    }
                }
                break;
            }
        }
    }

    private void updateChildrenState(boolean animated) {
        for (int i = 0; i < presetsList.getChildCount(); i++) {
            View child = presetsList.getChildAt(i);
            if (child instanceof PresetCardCell) {
                ((PresetCardCell) child).updateSelected(animated);
            }
        }
        for (int i = 0; i < accentsList.getChildCount(); i++) {
            View child = accentsList.getChildAt(i);
            if (child instanceof AccentCircleView) {
                ((AccentCircleView) child).updateChecked(animated);
            }
        }
    }

    @Override
    public void updateColors() {
        setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        reload();
    }

    private class PresetsAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private final Context context;

        PresetsAdapter(Context context) {
            this.context = context;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new RecyclerListView.Holder(new PresetCardCell(context));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            PresetCardCell cell = (PresetCardCell) holder.itemView;
            PickerPresetItem item = items.get(position);
            cell.bind(item);
            cell.setOnClickListener(v -> {
                RustThemeController.applyColorScheme(item.getId(), parentFragment, cell.previewView, true);
                updateChildrenState(true);
                scrollToSelected(true);
                if (onUpdated != null) {
                    onUpdated.run();
                }
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private class AccentsAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private final Context context;

        AccentsAdapter(Context context) {
            this.context = context;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new RecyclerListView.Holder(new AccentCircleView(context));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            AccentCircleView view = (AccentCircleView) holder.itemView;
            int color = QUICK_ACCENTS[position];
            view.setColor(color);
            view.setOnClickListener(v -> {
                RustThemeController.applyCustomAccent(color, parentFragment);
                updateChildrenState(true);
                if (onUpdated != null) {
                    onUpdated.run();
                }
            });
        }

        @Override
        public int getItemCount() {
            return QUICK_ACCENTS.length;
        }
    }

    private static class PresetCardCell extends FrameLayout {
        private final MiniThemePreviewView previewView;
        private final TextView titleView;
        private PickerPresetItem item;

        PresetCardCell(Context context) {
            super(context);
            previewView = new MiniThemePreviewView(context);
            addView(previewView, LayoutHelper.createFrame(CARD_WIDTH_DP, CARD_HEIGHT_DP, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 4, 2, 4, 0));

            titleView = new TextView(context);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
            titleView.setSingleLine(true);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            titleView.setGravity(Gravity.CENTER);
            titleView.setTypeface(AndroidUtilities.bold());
            addView(titleView, LayoutHelper.createFrame(CARD_WIDTH_DP + 4, LayoutHelper.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 2, CARD_HEIGHT_DP + 6, 2, 0));
        }

        void bind(PickerPresetItem item) {
            this.item = item;
            previewView.setItem(item);
            titleView.setText(item.getName());
            updateSelected(false);
        }

        void updateSelected(boolean animated) {
            if (item == null) {
                return;
            }
            boolean selected = item.getId().equals(RustThemeController.selectedPickerId());
            previewView.setSelected(selected, animated);
            titleView.setTextColor(selected
                    ? Theme.getColor(Theme.key_windowBackgroundWhiteBlueText)
                    : Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(
                    MeasureSpec.makeMeasureSpec(dp(CARD_WIDTH_DP + 10), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(dp(CARD_HEIGHT_DP + 28), MeasureSpec.EXACTLY)
            );
        }
    }

    /**
     * 1:1 native Telegram mini-chat preview card with rounded bubbles, top bar,
     * bottom input pill, Liquid Glass hairline stroke when blending, and crisp selection ring.
     */
    private static class MiniThemePreviewView extends View {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF cardRect = new RectF();
        private final RectF bubbleRect = new RectF();
        private final Path clipPath = new Path();
        private float lastClipW = -1f, lastClipH = -1f;
        private PickerPresetItem item;
        private float selectProgress;
        private ObjectAnimator selectAnimator;

        MiniThemePreviewView(Context context) {
            super(context);
            strokePaint.setStyle(Paint.Style.STROKE);
        }

        void setItem(PickerPresetItem item) {
            this.item = item;
            invalidate();
        }

        void setSelected(boolean selected, boolean animated) {
            float target = selected ? 1f : 0f;
            if (!animated) {
                if (selectAnimator != null) {
                    selectAnimator.cancel();
                    selectAnimator = null;
                }
                selectProgress = target;
                invalidate();
                return;
            }
            if (selectAnimator != null) {
                selectAnimator.cancel();
            }
            selectAnimator = ObjectAnimator.ofFloat(this, "selectProgress", selectProgress, target);
            selectAnimator.setDuration(180);
            selectAnimator.start();
        }

        @SuppressWarnings("unused")
        public void setSelectProgress(float value) {
            selectProgress = value;
            invalidate();
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            if (item == null) {
                return;
            }
            float w = getWidth();
            float h = getHeight();
            float inset = dp(2.5f);
            float radius = dp(CARD_RADIUS_DP);

            cardRect.set(inset, inset, w - inset, h - inset);

            if (w != lastClipW || h != lastClipH) {
                lastClipW = w;
                lastClipH = h;
                clipPath.reset();
                clipPath.addRoundRect(cardRect, radius, radius, Path.Direction.CW);
            }

            int save = canvas.save();
            canvas.clipPath(clipPath);

            // Wallpaper / canvas background
            fillPaint.setColor(item.getCanvasArgb());
            canvas.drawRect(cardRect, fillPaint);

            // Subtle top action bar strip
            float barH = dp(18);
            fillPaint.setColor(item.getActionBarArgb());
            canvas.drawRect(cardRect.left, cardRect.top, cardRect.right, cardRect.top + barH, fillPaint);

            // Hairline under action bar
            fillPaint.setColor(item.getDark() ? 0x1EFFFFFF : 0x14000000);
            canvas.drawRect(cardRect.left, cardRect.top + barH - dp(0.5f), cardRect.right, cardRect.top + barH, fillPaint);

            // Incoming bubble (left)
            float padX = dp(7);
            float inTop = cardRect.top + barH + dp(10);
            float inH = dp(16);
            bubbleRect.set(cardRect.left + padX, inTop, cardRect.right - dp(20), inTop + inH);
            fillPaint.setColor(item.getBubbleInArgb());
            canvas.drawRoundRect(bubbleRect, dp(7), dp(7), fillPaint);
            if (ColorUtils.calculateContrast(item.getBubbleInArgb(), item.getCanvasArgb()) < 1.2) {
                strokePaint.setColor(item.getDark() ? 0x2EFFFFFF : 0x1F000000);
                strokePaint.setStrokeWidth(dp(0.75f));
                canvas.drawRoundRect(bubbleRect, dp(7), dp(7), strokePaint);
            }

            // Incoming text line
            int inInk = ColorUtils.calculateLuminance(item.getBubbleInArgb()) > 0.45 ? 0x66000000 : 0x80FFFFFF;
            fillPaint.setColor(inInk);
            canvas.drawRoundRect(
                    bubbleRect.left + dp(6), bubbleRect.centerY() - dp(1.5f),
                    bubbleRect.right - dp(8), bubbleRect.centerY() + dp(1.5f),
                    dp(1.5f), dp(1.5f), fillPaint
            );

            // Outgoing bubble (right)
            float outTop = inTop + inH + dp(7);
            float outH = dp(16);
            bubbleRect.set(cardRect.left + dp(18), outTop, cardRect.right - padX, outTop + outH);
            fillPaint.setColor(item.getBubbleOutArgb());
            canvas.drawRoundRect(bubbleRect, dp(7), dp(7), fillPaint);
            if (ColorUtils.calculateContrast(item.getBubbleOutArgb(), item.getCanvasArgb()) < 1.2) {
                strokePaint.setColor(item.getDark() ? 0x2EFFFFFF : 0x1F000000);
                strokePaint.setStrokeWidth(dp(0.75f));
                canvas.drawRoundRect(bubbleRect, dp(7), dp(7), strokePaint);
            }

            // Outgoing text line
            int outInk = ColorUtils.calculateLuminance(item.getBubbleOutArgb()) > 0.45 ? 0x66000000 : 0x88FFFFFF;
            fillPaint.setColor(outInk);
            canvas.drawRoundRect(
                    bubbleRect.left + dp(7), bubbleRect.centerY() - dp(1.5f),
                    bubbleRect.right - dp(6), bubbleRect.centerY() + dp(1.5f),
                    dp(1.5f), dp(1.5f), fillPaint
            );

            // Second short incoming bubble
            float in2Top = outTop + outH + dp(7);
            float in2H = dp(12);
            bubbleRect.set(cardRect.left + padX, in2Top, cardRect.left + dp(38), in2Top + in2H);
            fillPaint.setColor(item.getBubbleInArgb());
            canvas.drawRoundRect(bubbleRect, dp(6), dp(6), fillPaint);
            if (ColorUtils.calculateContrast(item.getBubbleInArgb(), item.getCanvasArgb()) < 1.2) {
                strokePaint.setColor(item.getDark() ? 0x2EFFFFFF : 0x1F000000);
                strokePaint.setStrokeWidth(dp(0.75f));
                canvas.drawRoundRect(bubbleRect, dp(6), dp(6), strokePaint);
            }

            // Bottom mini input pill + accent send dot
            float inputH = dp(12);
            float inputBottom = cardRect.bottom - dp(6);
            bubbleRect.set(cardRect.left + dp(6), inputBottom - inputH, cardRect.right - dp(19), inputBottom);
            fillPaint.setColor(item.getSurfaceArgb());
            canvas.drawRoundRect(bubbleRect, inputH / 2f, inputH / 2f, fillPaint);
            if (ColorUtils.calculateContrast(item.getSurfaceArgb(), item.getCanvasArgb()) < 1.2) {
                strokePaint.setColor(item.getDark() ? 0x28FFFFFF : 0x1C000000);
                strokePaint.setStrokeWidth(dp(0.75f));
                canvas.drawRoundRect(bubbleRect, inputH / 2f, inputH / 2f, strokePaint);
            }
            fillPaint.setColor(item.getAccentArgb());
            canvas.drawCircle(cardRect.right - dp(11.5f), inputBottom - inputH / 2f, dp(4.5f), fillPaint);

            canvas.restoreToCount(save);

            // Subtle Liquid Glass outer hairline stroke on every card
            int cardBorder = item.getDark() ? 0x26FFFFFF : 0x1A000000;
            strokePaint.setColor(cardBorder);
            strokePaint.setStrokeWidth(dp(0.75f));
            canvas.drawRoundRect(cardRect, radius, radius, strokePaint);

            // Crisp animated Telegram selection ring
            if (selectProgress > 0.01f) {
                int ringColor = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText);
                strokePaint.setColor(ColorUtils.setAlphaComponent(ringColor, Math.round(255f * selectProgress)));
                strokePaint.setStrokeWidth(dp(2.2f));
                float rOff = dp(1.5f);
                cardRect.inset(-rOff, -rOff);
                canvas.drawRoundRect(cardRect, radius + rOff, radius + rOff, strokePaint);
            }
        }
    }

    private static class AccentCircleView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int accentArgb;
        private float checked;
        private ObjectAnimator anim;

        AccentCircleView(Context context) {
            super(context);
        }

        void setColor(int argb) {
            this.accentArgb = argb;
            updateChecked(false);
        }

        void updateChecked(boolean animated) {
            int active = CherrygramAppearanceConfig.INSTANCE.getEffectiveCustomAccentArgb();
            boolean isSelected = active == accentArgb;
            float target = isSelected ? 1f : 0f;
            if (!animated) {
                if (anim != null) {
                    anim.cancel();
                    anim = null;
                }
                checked = target;
                invalidate();
                return;
            }
            if (anim != null) {
                anim.cancel();
            }
            anim = ObjectAnimator.ofFloat(this, "checked", checked, target);
            anim.setDuration(160);
            anim.start();
        }

        @SuppressWarnings("unused")
        public void setChecked(float value) {
            checked = value;
            invalidate();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(
                    MeasureSpec.makeMeasureSpec(dp(42), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(dp(44), MeasureSpec.EXACTLY)
            );
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float outerR = dp(15);

            int drawColor = accentArgb == 0
                    ? Theme.getColor(Theme.key_windowBackgroundWhiteBlueText)
                    : accentArgb;

            if (accentArgb == 0) {
                // Default / reset swatch: ring + subtle center dot
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(2));
                paint.setColor(Theme.isCurrentThemeDark() ? 0x66FFFFFF : 0x55000000);
                canvas.drawCircle(cx, cy, outerR - dp(2), paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(drawColor);
                canvas.drawCircle(cx, cy, outerR - dp(6) - dp(1.5f) * checked, paint);
            } else {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(2.5f));
                paint.setColor(ColorUtils.setAlphaComponent(drawColor, Math.round(255f * checked)));
                canvas.drawCircle(cx, cy, outerR - dp(1.25f), paint);

                paint.setStyle(Paint.Style.FILL);
                paint.setColor(drawColor);
                canvas.drawCircle(cx, cy, outerR - dp(4.5f) * checked, paint);
            }

            if (checked > 0.05f && accentArgb != 0) {
                int checkColor = ColorUtils.calculateLuminance(drawColor) > 0.55 ? Color.BLACK : Color.WHITE;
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
