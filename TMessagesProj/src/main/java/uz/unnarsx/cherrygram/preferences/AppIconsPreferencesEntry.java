/**
 * This file is part of RustGram for Android.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Repository: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.animation.ObjectAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.ScaleStateListAnimator;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.LauncherIconController;
import org.telegram.ui.LauncherIconController.LauncherIcon;
import org.telegram.ui.Stories.recorder.ButtonWithCounterView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;

import uz.unnarsx.cherrygram.core.firebase.FirebaseAnalyticsHelper;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.preferences.cells.LauncherIconDrawable;
import uz.unnarsx.cherrygram.preferences.cells.LauncherIconTint;

public class AppIconsPreferencesEntry extends BaseCGPreferencesEntry {

    private final ArrayList<LauncherIcon> icons = new ArrayList<>();
    private final EnumMap<LauncherIcon, LauncherIconDrawable> cardDrawables = new EnumMap<>(LauncherIcon.class);

    private LinearLayout rootLayout;
    private HeroPreviewView heroPreviewView;
    private RecyclerListView gridView;
    private GridLayoutManager gridLayoutManager;
    private IconsGridAdapter gridAdapter;
    private ButtonWithCounterView applyButton;

    private LauncherIcon activeIcon;
    private LauncherIcon previewIcon;

    @Override
    protected CharSequence getTitle() {
        FirebaseAnalyticsHelper.INSTANCE.trackEventWithEmptyBundle("app_icon_preferences_screen");
        return getString(R.string.AppIcon);
    }

    @Override
    protected String getKey() {
        return DeeplinkHelper.DeepLinksRepo.CG_App_Icon;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
    }

    @Override
    public View createView(Context context) {
        View view = super.createView(context);
        listView.setVisibility(View.GONE);

        icons.clear();
        icons.addAll(Arrays.asList(LauncherIcon.values()));
        if (Build.VERSION.SDK_INT < 27) {
            icons.clear();
            icons.add(LauncherIcon.CHERRY);
            icons.add(LauncherIcon.PREMIUM);
            icons.add(LauncherIcon.TURBO);
            icons.add(LauncherIcon.NOX);
        }

        activeIcon = LauncherIconController.getCurrentIcon();
        previewIcon = activeIcon;

        rootLayout = new LinearLayout(context);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        int topInset = Math.max(mSystemInsets.top, AndroidUtilities.statusBarHeight) + ActionBar.getCurrentActionBarHeight();
        rootLayout.setPadding(dp(16), topInset + dp(8), dp(16), Math.max(mSystemInsets.bottom, AndroidUtilities.navigationBarHeight) + dp(16));
        contentView.addView(rootLayout, 1, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        heroPreviewView = new HeroPreviewView(context);
        rootLayout.addView(heroPreviewView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 12));

        gridView = new RecyclerListView(context);
        boolean portrait = AndroidUtilities.displaySize.y >= AndroidUtilities.displaySize.x;
        gridLayoutManager = new GridLayoutManager(context, portrait ? 3 : 5);
        gridView.setLayoutManager(gridLayoutManager);
        gridView.setClipToPadding(false);
        gridView.setVerticalScrollBarEnabled(false);
        gridView.setSelectorDrawableColor(0);
        gridView.setAdapter(gridAdapter = new IconsGridAdapter(context));
        gridView.setOnItemClickListener((v, position) -> {
            if (position < 0 || position >= icons.size()) return;
            LauncherIcon tapped = icons.get(position);
            try {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
            } catch (Throwable ignore) {
            }
            if (previewIcon == tapped && tapped != activeIcon) {
                applySelectedIcon();
                return;
            }
            previewIcon = tapped;
            heroPreviewView.setIcon(previewIcon, true);
            updateApplyButton(true);
            refreshVisibleCards(true);
        });
        rootLayout.addView(gridView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f));

        applyButton = new ButtonWithCounterView(context, getResourceProvider()).setRound();
        applyButton.getTextPaint().setTypeface(AndroidUtilities.bold());
        applyButton.setOnClickListener(v -> applySelectedIcon());
        rootLayout.addView(applyButton, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48, 0, 12, 0, 0));

        heroPreviewView.setIcon(previewIcon, false);
        updateApplyButton(false);
        return view;
    }

    @Override
    public void onInsets(int left, int top, int right, int bottom) {
        super.onInsets(left, top, right, bottom);
        if (rootLayout != null) {
            int safeTop = Math.max(top, AndroidUtilities.statusBarHeight) + ActionBar.getCurrentActionBarHeight();
            int safeBottom = Math.max(bottom, AndroidUtilities.navigationBarHeight);
            rootLayout.setPadding(dp(16), safeTop + dp(8), dp(16), safeBottom + dp(16));
        }
    }

    @Override
    public void onThemeColorsChanged() {
        super.onThemeColorsChanged();
        if (heroPreviewView != null) {
            heroPreviewView.updateColors();
        }
        updateApplyButton(false);
        refreshVisibleCards(false);
    }

    private void updateApplyButton(boolean animated) {
        if (applyButton == null || previewIcon == null) return;
        boolean alreadyActive = previewIcon == activeIcon;
        applyButton.setText(getString(R.string.ApplyTheme), animated);
        applyButton.setEnabled(!alreadyActive);
        int tint = LauncherIconTint.getColor(previewIcon);
        int buttonBg = tint != 0 ? tint : Theme.getColor(Theme.key_featuredStickers_addButton);
        applyButton.setColor(buttonBg);
        applyButton.setTextColor(ColorUtils.calculateLuminance(buttonBg) > 0.55 ? 0xFF1C1C1E : Color.WHITE);
    }

    private void refreshVisibleCards(boolean animated) {
        if (gridView == null) return;
        for (int i = 0; i < gridView.getChildCount(); i++) {
            View child = gridView.getChildAt(i);
            if (child instanceof IconCardView) {
                ((IconCardView) child).updateState(animated);
            }
        }
    }

    private void applySelectedIcon() {
        if (previewIcon == null || previewIcon == activeIcon) return;
        LauncherIconController.setIcon(previewIcon);
        activeIcon = previewIcon;
        heroPreviewView.setIcon(previewIcon, true);
        updateApplyButton(true);
        refreshVisibleCards(true);
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.showBulletin, Bulletin.TYPE_APP_ICON, activeIcon);
    }

    private LauncherIconDrawable getCardDrawable(LauncherIcon icon) {
        LauncherIconDrawable d = cardDrawables.get(icon);
        if (d == null) {
            d = new LauncherIconDrawable(getContext(), icon, dp(56));
            cardDrawables.put(icon, d);
        }
        return d;
    }

    private class HeroPreviewView extends FrameLayout {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF cardRect = new RectF();
        private final IconCanvasView iconView;
        private final TextView nameView;
        private final TextView statusView;

        private LauncherIcon shownIcon;
        private int iconTint = 0xFFEA580C;

        HeroPreviewView(Context context) {
            super(context);
            setWillNotDraw(false);
            setPadding(dp(18), dp(16), dp(18), dp(16));
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(dp(1));

            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            addView(row, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            iconView = new IconCanvasView(context);
            row.addView(iconView, LayoutHelper.createLinear(76, 76, 0, 0, 16, 0));

            LinearLayout texts = new LinearLayout(context);
            texts.setOrientation(LinearLayout.VERTICAL);
            row.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));

            nameView = new TextView(context);
            nameView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 19);
            nameView.setTypeface(AndroidUtilities.bold());
            nameView.setSingleLine(true);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(nameView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            statusView = new TextView(context);
            statusView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            statusView.setLines(2);
            statusView.setEllipsize(TextUtils.TruncateAt.END);
            statusView.setLineSpacing(dp(2), 1f);
            texts.addView(statusView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 4, 0, 0));

            updateColors();
        }

        void setIcon(LauncherIcon icon, boolean animated) {
            if (icon == null) return;
            shownIcon = icon;
            iconTint = LauncherIconTint.getColor(icon);
            iconView.drawable = new LauncherIconDrawable(getContext(), icon, dp(76));
            iconView.invalidate();
            nameView.setText(getString(icon.title));
            statusView.setText(getString(icon == activeIcon ? R.string.AP_AppIcon_Current_Desc : R.string.AP_AppIcon_Hint));
            if (animated) {
                iconView.setScaleX(0.92f);
                iconView.setScaleY(0.92f);
                iconView.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(CubicBezierInterpolator.EASE_OUT_QUINT).start();
            }
            updateColors();
        }

        void updateColors() {
            bgPaint.setColor(getThemedColor(Theme.key_windowBackgroundWhite));
            borderPaint.setColor(Theme.multAlpha(getThemedColor(Theme.key_divider), 0.7f));
            nameView.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            statusView.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
            if (getWidth() > 0 && getHeight() > 0) {
                int c = ColorUtils.setAlphaComponent(iconTint, 46);
                glowPaint.setShader(new RadialGradient(dp(56), getHeight() * 0.5f, dp(130), c, Color.TRANSPARENT, Shader.TileMode.CLAMP));
            }
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            int c = ColorUtils.setAlphaComponent(iconTint, 46);
            glowPaint.setShader(new RadialGradient(dp(56), h * 0.5f, dp(130), c, Color.TRANSPARENT, Shader.TileMode.CLAMP));
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            cardRect.set(0.5f, 0.5f, getWidth() - 0.5f, getHeight() - 0.5f);
            canvas.drawRoundRect(cardRect, dp(18), dp(18), bgPaint);
            if (glowPaint.getShader() != null) {
                canvas.save();
                android.graphics.Path p = new android.graphics.Path();
                p.addRoundRect(cardRect, dp(18), dp(18), android.graphics.Path.Direction.CW);
                canvas.clipPath(p);
                canvas.drawRect(cardRect, glowPaint);
                canvas.restore();
            }
            canvas.drawRoundRect(cardRect, dp(18), dp(18), borderPaint);
        }

        private class IconCanvasView extends View {
            LauncherIconDrawable drawable;

            IconCanvasView(Context context) {
                super(context);
            }

            @Override
            protected void onDraw(@NonNull Canvas canvas) {
                if (drawable == null) return;
                drawable.setBounds(0, 0, getWidth(), getHeight());
                drawable.draw(canvas);
            }
        }
    }

    private class IconsGridAdapter extends RecyclerListView.SelectionAdapter {
        private final Context context;

        IconsGridAdapter(Context context) {
            this.context = context;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return false;
        }

        @Override
        public int getItemCount() {
            return icons.size();
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new RecyclerListView.Holder(new IconCardView(context));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            ((IconCardView) holder.itemView).bind(icons.get(position));
        }
    }

    @SuppressLint("ViewConstructor")
    private class IconCardView extends FrameLayout {
        private final Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint checkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF cardRect = new RectF();

        private final View iconSlot;
        private final TextView titleLabel;

        private LauncherIcon icon;
        private LauncherIconDrawable drawable;
        private float selectProgress;
        private ObjectAnimator selectAnimator;

        IconCardView(Context context) {
            super(context);
            setWillNotDraw(false);
            ScaleStateListAnimator.apply(this, 0.03f, 1.2f);
            strokePaint.setStyle(Paint.Style.STROKE);
            checkPaint.setStyle(Paint.Style.STROKE);
            checkPaint.setColor(Color.WHITE);
            checkPaint.setStrokeCap(Paint.Cap.ROUND);
            checkPaint.setStrokeJoin(Paint.Join.ROUND);
            checkPaint.setStrokeWidth(dp(1.8f));

            LinearLayout inner = new LinearLayout(context);
            inner.setOrientation(LinearLayout.VERTICAL);
            inner.setGravity(Gravity.CENTER_HORIZONTAL);
            inner.setPadding(dp(8), dp(14), dp(8), dp(12));
            addView(inner, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            iconSlot = new View(context) {
                @Override
                protected void onDraw(@NonNull Canvas canvas) {
                    if (drawable == null) return;
                    drawable.setBounds(0, 0, getWidth(), getHeight());
                    drawable.draw(canvas);
                }
            };
            inner.addView(iconSlot, LayoutHelper.createLinear(56, 56, Gravity.CENTER_HORIZONTAL));

            titleLabel = new TextView(context);
            titleLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            titleLabel.setTypeface(AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_MEDIUM));
            titleLabel.setGravity(Gravity.CENTER_HORIZONTAL);
            titleLabel.setSingleLine(true);
            titleLabel.setEllipsize(TextUtils.TruncateAt.END);
            inner.addView(titleLabel, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL, 0, 8, 0, 0));
        }

        void bind(LauncherIcon icon) {
            this.icon = icon;
            this.drawable = getCardDrawable(icon);
            titleLabel.setText(getString(icon.title));
            iconSlot.invalidate();
            updateState(false);
        }

        void updateState(boolean animated) {
            if (icon == null) return;
            boolean selected = icon == previewIcon;
            float target = selected ? 1f : 0f;
            if (selectAnimator != null) selectAnimator.cancel();
            if (animated && isAttachedToWindow()) {
                selectAnimator = ObjectAnimator.ofFloat(this, "selectProgress", target);
                selectAnimator.setDuration(200);
                selectAnimator.setInterpolator(CubicBezierInterpolator.EASE_OUT_QUINT);
                selectAnimator.start();
            } else {
                setSelectProgress(target);
            }
        }

        @Keep
        public void setSelectProgress(float v) {
            selectProgress = v;
            invalidate();
        }

        @Keep
        public float getSelectProgress() {
            return selectProgress;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            super.onMeasure(
                    MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(dp(112), MeasureSpec.EXACTLY)
            );
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            int pad = dp(4);
            cardRect.set(pad, pad, getWidth() - pad, getHeight() - pad);

            cardPaint.setColor(getThemedColor(Theme.key_windowBackgroundWhite));
            canvas.drawRoundRect(cardRect, dp(16), dp(16), cardPaint);

            strokePaint.setColor(Theme.multAlpha(getThemedColor(Theme.key_divider), 0.7f));
            strokePaint.setStrokeWidth(dp(1));
            canvas.drawRoundRect(cardRect, dp(16), dp(16), strokePaint);

            int accent = LauncherIconTint.getColor(icon != null ? icon : LauncherIcon.CHERRY);
            if (accent == 0) accent = getThemedColor(Theme.key_featuredStickers_addButton);

            if (selectProgress > 0.01f) {
                strokePaint.setColor(accent);
                strokePaint.setStrokeWidth(dp(2.2f));
                strokePaint.setAlpha(Math.round(255 * selectProgress));
                canvas.drawRoundRect(cardRect, dp(16), dp(16), strokePaint);
                strokePaint.setAlpha(255);
            }

            boolean isCurrent = icon == activeIcon;
            if (isCurrent) {
                float cx = cardRect.right - dp(12);
                float cy = cardRect.top + dp(12);
                badgePaint.setColor(accent);
                canvas.drawCircle(cx, cy, dp(8.5f), badgePaint);
                canvas.drawLine(cx - dp(3.5f), cy, cx - dp(0.8f), cy + dp(2.8f), checkPaint);
                canvas.drawLine(cx - dp(0.8f), cy + dp(2.8f), cx + dp(3.8f), cy - dp(2.6f), checkPaint);
            }

            boolean highlighted = icon == previewIcon || isCurrent;
            titleLabel.setTextColor(getThemedColor(highlighted ? Theme.key_windowBackgroundWhiteBlackText : Theme.key_windowBackgroundWhiteGrayText));
        }
    }
}
