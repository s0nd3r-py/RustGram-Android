/**
 * This file is part of RustGram for Android.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Repository: https://github.com/s0nd3r-py/RustGram-Android
 */

package me.s0nd3r.rustgram.core;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.animation.ObjectAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;

import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.ActionBar.ThemeDescription;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Cells.ShadowSectionCell;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Cells.ThemePreviewMessagesCell;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RLottieDrawable;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.SimpleThemeDescription;
import org.telegram.ui.DialogsActivity;
import org.telegram.ui.ThemeActivity;

import java.util.ArrayList;

import me.s0nd3r.rustgram.design.InterfaceStyle;
import me.s0nd3r.rustgram.design.MaterialExpressiveTokens;
import me.s0nd3r.rustgram.design.StylePalettes;
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;

public class RustThemePickerActivity extends BaseFragment implements NotificationCenter.NotificationCenterDelegate {

    private static final int MENU_DAY_NIGHT = 1;
    private final boolean subsection;

    public RustThemePickerActivity() {
        this(false);
    }

    public RustThemePickerActivity(boolean subsection) {
        this.subsection = subsection;
    }

    private static class Accent {
        final int argb;
        final int label;
        final int secondary;

        Accent(int argb, int label) {
            this(argb, label, 0);
        }

        Accent(int argb, int label, int secondary) {
            this.argb = argb;
            this.label = label;
            this.secondary = secondary;
        }
    }

    private static final Accent[] CURATED_ACCENTS = {
            new Accent(0, R.string.Default),
            new Accent(0xFFF48444, R.string.ColorOrange),
            new Accent(0xFF2481CC, R.string.ColorBlue),
            new Accent(0xFF00A8E8, R.string.ColorCyan),
            new Accent(0xFF5E6AD2, R.string.ColorBlue, R.string.ColorViolet),
            new Accent(0xFF9B5DE5, R.string.ColorViolet),
            new Accent(0xFFEC4899, R.string.ColorPink),
            new Accent(0xFF10B981, R.string.ColorGreen),
            new Accent(0xFFF59E0B, R.string.ColorYellow, R.string.ColorOrange),
            new Accent(0xFFEF4444, R.string.ColorRed)
    };

    private static class PresetEntry {
        final String id;
        final String label;
        final int background, surface, ink, primary, onPrimary, secondary, tertiary;
        final StaticLayout title;
        final MiniChat light, dark;

        PresetEntry(String id, String label, int background, int surface, int ink,
                    int primary, int onPrimary, int secondary, int tertiary, TextPaint titlePaint,
                    MiniChat light, MiniChat dark) {
            this.id = id;
            this.label = label;
            this.background = background;
            this.surface = surface;
            this.ink = ink;
            this.primary = primary;
            this.onPrimary = onPrimary;
            this.secondary = secondary;
            this.tertiary = tertiary;
            this.light = light;
            this.dark = dark;
            title = StaticLayout.Builder.obtain(label, 0, label.length(), titlePaint, dp(light == null ? 124 : 152))
                    .setAlignment(Layout.Alignment.ALIGN_CENTER).build();
        }
    }

    private static final class MiniChat {
        final int background, ink, incoming, onIncoming, outgoing, onOutgoing, action, onAction;

        MiniChat(StylePalettes.Roles colors) {
            background = colors.container;
            ink = colors.onSurface;
            incoming = colors.incoming;
            onIncoming = colors.onIncoming;
            outgoing = colors.outgoing;
            onOutgoing = colors.onOutgoing;
            action = colors.primary;
            onAction = colors.onPrimary;
        }

        MiniChat(InterfaceStyle.AutoPreview colors) {
            background = colors.getSurface();
            ink = contrastingInk(background);
            incoming = colors.getCanvas();
            onIncoming = contrastingInk(incoming);
            outgoing = colors.getOutgoing();
            onOutgoing = contrastingInk(outgoing);
            action = colors.getAccent();
            onAction = contrastingInk(action);
        }
    }

    private static int contrastingInk(int color) {
        return ColorUtils.calculateLuminance(color) > 0.179 ? Color.BLACK : Color.WHITE;
    }

    private final ArrayList<PresetEntry> presetEntries = new ArrayList<>();
    private String legacyPresetId;

    private RecyclerListView listView;
    private ListAdapter listAdapter;
    private RecyclerListView presetsRecyclerView;
    private PresetsAdapter presetsAdapter;
    private RecyclerListView accentsRecyclerView;
    private AccentsAdapter accentsAdapter;
    private ThemePreviewMessagesCell previewMessagesCell;

    private RLottieDrawable sunDrawable;
    private ActionBarMenuItem dayNightItem;
    private boolean lastIsDark;
    private int catalogStyle = -1;
    private int presetHeight;
    private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint modePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private String lightLabel, darkLabel;

    private int previewRow;
    private int presetsRow;
    private int accentHeaderRow;
    private int accentsRow;
    private int schemeInfoRow;
    private int optionsHeaderRow;
    private int uiStyleRow;
    private int browseTelegramThemesRow;
    private int autoNightRow;
    private int lastShadowRow;
    private int rowCount;

    @Override
    protected boolean useSimpleActionBar() {
        return false;
    }

    @Override
    public boolean isLightStatusBar() {
        return !Theme.isCurrentThemeDark();
    }

    @Override
    public boolean onFragmentCreate() {
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.didSetNewTheme);
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.needSetDayNightTheme);
        updateRows(false);
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.didSetNewTheme);
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.needSetDayNightTheme);
        super.onFragmentDestroy();
    }

    private void rebuildPresetEntries(Context context) {
        boolean styleChanged = catalogStyle != InterfaceStyle.current();
        catalogStyle = InterfaceStyle.current();
        presetEntries.clear();
        legacyPresetId = null;
        boolean dark = Theme.isCurrentThemeDark();
        boolean material = InterfaceStyle.isMaterial();
        boolean russian = "ru".equals(LocaleController.getInstance().getCurrentLocale().getLanguage());
        titlePaint.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                material ? MaterialExpressiveTokens.LABEL_LARGE : 13, context.getResources().getDisplayMetrics()));
        titlePaint.setTypeface(AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_MEDIUM));
        if (material) {
            lightLabel = getString(R.string.ThemeDay);
            darkLabel = getString(R.string.ThemeNight);
            modePaint.setTypeface(titlePaint.getTypeface());
            modePaint.setTextAlign(Paint.Align.CENTER);
            modePaint.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
                    MaterialExpressiveTokens.LABEL_MEDIUM, context.getResources().getDisplayMetrics()));
            float widest = Math.max(modePaint.measureText(lightLabel), modePaint.measureText(darkLabel));
            modePaint.setTextSize(Math.min(dp(16), modePaint.getTextSize() * Math.min(1f, dp(61) / widest)));
        }

        InterfaceStyle.AutoPreview auto = material ? InterfaceStyle.materialPreview(dark, true) : InterfaceStyle.autoPreview(dark);
        InterfaceStyle.AutoPreview opposite = material ? InterfaceStyle.materialPreview(!dark, true) : null;
        int accent = auto != null ? auto.getAccent() : 0xFFF48444;
        int surface = auto != null ? auto.getSurface() : dark ? 0xFF1C1C20 : Color.WHITE;
        presetEntries.add(new PresetEntry(RustThemeController.SCHEME_AUTO_RUST,
                getString(InterfaceStyle.isMaterial() && android.os.Build.VERSION.SDK_INT >= 31
                        ? R.string.RG_MaterialDynamic : R.string.QualityAuto),
                auto != null ? auto.getCanvas() : dark ? 0xFF0A0A0D : 0xFFEFF1F5,
                surface, contrastingInk(surface), accent, contrastingInk(accent),
                auto != null ? auto.getOutgoing() : dark ? 0xFFA84412 : 0xFFFCE8DA,
                surface, titlePaint, material ? new MiniChat(dark ? opposite : auto) : null,
                material ? new MiniChat(dark ? auto : opposite) : null));
        for (StylePalettes.Preset preset : StylePalettes.forStyle(catalogStyle)) {
            StylePalettes.Roles colors = preset.colors(dark);
            presetEntries.add(new PresetEntry(preset.id, russian ? preset.ruName : preset.name,
                    colors.background, colors.surface, colors.onSurface, colors.primary,
                    colors.onPrimary, colors.secondary, colors.tertiary, titlePaint,
                    material ? new MiniChat(preset.colors(false)) : null,
                    material ? new MiniChat(preset.colors(true)) : null));
        }
        // Keep the saved Rust preset available for explicit restoration after choosing
        // a Telegram theme. Do not put the legacy catalogue back into the picker.
        String selectedId = CherrygramAppearanceConfig.INSTANCE.getColorSchemeId();
        if (!selectedId.isEmpty() && !TextUtils.equals(selectedId, RustThemeController.SCHEME_AUTO_RUST)
                && StylePalettes.find(catalogStyle, selectedId) == null
                && RustEventDispatcher.themePreset(selectedId) != null) {
            legacyPresetId = selectedId;
            // The old Rust model is intentionally not part of the Java catalogue. The
            // active theme still supplies a useful one-off preview for the saved entry.
            presetEntries.add(new PresetEntry(
                    selectedId, RustEventDispatcher.themePreset(selectedId).getName(),
                    Theme.getColor(Theme.key_chat_wallpaper),
                    Theme.getColor(Theme.key_windowBackgroundWhite),
                    Theme.getColor(Theme.key_windowBackgroundWhiteBlackText),
                    Theme.getColor(Theme.key_windowBackgroundWhiteBlueButton),
                    contrastingInk(Theme.getColor(Theme.key_windowBackgroundWhiteBlueButton)),
                    Theme.getColor(Theme.key_chat_inBubble),
                    Theme.getColor(Theme.key_chat_outBubble), titlePaint, null, null));
        }
        // Measure all labels, including offscreen choices, so the strip never jumps while scrolling.
        int tallest = 0;
        for (PresetEntry entry : presetEntries) tallest = Math.max(tallest, entry.title.getHeight());
        presetHeight = dp(material ? 170 : 144) + tallest;
        if (presetsRecyclerView != null) {
            ViewGroup.LayoutParams params = presetsRecyclerView.getLayoutParams();
            if (params.height != presetHeight) {
                params.height = presetHeight;
                presetsRecyclerView.requestLayout();
            }
            presetsAdapter.notifyDataSetChanged();
            if (styleChanged) revealCurrentPreset();
        }
    }

    private void revealCurrentPreset() {
        String selected = RustThemeController.selectedPickerId();
        int position = 0;
        for (int i = 0; i < presetEntries.size(); i++) {
            if (TextUtils.equals(presetEntries.get(i).id, selected)) {
                position = i;
                break;
            }
        }
        ((LinearLayoutManager) presetsRecyclerView.getLayoutManager()).scrollToPositionWithOffset(position, 0);
    }

    private void updateRows(boolean notify) {
        rowCount = 0;
        uiStyleRow = subsection ? -1 : rowCount++;
        previewRow = rowCount++;
        presetsRow = rowCount++;
        accentHeaderRow = rowCount++;
        accentsRow = rowCount++;
        schemeInfoRow = rowCount++;
        optionsHeaderRow = subsection ? -1 : rowCount++;
        browseTelegramThemesRow = subsection ? -1 : rowCount++;
        autoNightRow = subsection ? -1 : rowCount++;
        lastShadowRow = subsection ? -1 : rowCount++;
        if (notify && listAdapter != null) {
            listAdapter.notifyDataSetChanged();
        }
    }

    @Override
    public View createView(Context context) {
        setHasOwnBackground(true);
        rebuildPresetEntries(context);
        lastIsDark = Theme.isCurrentThemeDark();

        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle(getString(R.string.ColorTheme));
        actionBar.setAllowOverlayTitle(false);
        if (!subsection) {
            ActionBarMenu menu = actionBar.createMenu();
            sunDrawable = new RLottieDrawable(R.raw.sun_outline, dp(28), dp(28), true, null);
            sunDrawable.setPlayInDirectionOfCustomEndFrame(true);
            sunDrawable.setCurrentFrame(lastIsDark ? sunDrawable.getFramesCount() - 1 : 0);
            dayNightItem = menu.addItem(MENU_DAY_NIGHT, sunDrawable);
            updateDayNightItem();
        }

        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_DAY_NIGHT) {
                    toggleDayNight();
                }
            }
        });

        FrameLayout root = new FrameLayout(context);
        ThemeBind.backgroundColor(root, Theme.key_windowBackgroundGray);
        fragmentView = root;

        listView = new RecyclerListView(context) {
            private final int slop = ViewConfiguration.get(context).getScaledTouchSlop();
            private float downX, downY;
            private boolean startedOnStrip, horizontalDrag;

            @Override
            public boolean onInterceptTouchEvent(MotionEvent e) {
                // The page sees MOVE before the strip, even when both axes cross slop at once.
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getX();
                        downY = e.getY();
                        startedOnStrip = findChildViewUnder(downX, downY) instanceof RecyclerListView;
                        horizontalDrag = false;
                        break;
                    case MotionEvent.ACTION_MOVE:
                        if (startedOnStrip) {
                            float dx = Math.abs(e.getX() - downX);
                            if (horizontalDrag || (dx > slop && dx > Math.abs(e.getY() - downY))) {
                                horizontalDrag = true;
                                return false;
                            }
                        }
                        break;
                    default:
                        startedOnStrip = horizontalDrag = false;
                }
                return super.onInterceptTouchEvent(e);
            }
        };
        listView.setSections();
        // Keep the nested RecyclerViews' scroll delegates instead of advertising a row click.
        listView.setAccessibilityEnabled(false);
        listView.setSectionsDrawBackground(true);
        listView.setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false));
        listView.setVerticalScrollBarEnabled(false);
        listView.setAdapter(listAdapter = new ListAdapter(context));
        listView.setOnItemClickListener((view, position) -> {
            if (position == uiStyleRow) {
                RustThemeController.showUiStyleDialog(this, view, this::onThemeColorsChanged);
            } else if (position == browseTelegramThemesRow) {
                presentFragment(new ThemeActivity(ThemeActivity.THEME_TYPE_THEMES_BROWSER));
            } else if (position == autoNightRow) {
                presentFragment(new ThemeActivity(ThemeActivity.THEME_TYPE_NIGHT));
            }
        });

        root.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        InterfaceStyle.observe(root, () -> {
            if (catalogStyle != InterfaceStyle.current()) onThemeColorsChanged();
        });
        return fragmentView;
    }

    private void toggleDayNight() {
        DialogsActivity.switchingTheme = false;
        boolean toDark = !Theme.isCurrentThemeDark();
        sunDrawable.setCustomEndFrame(toDark ? sunDrawable.getFramesCount() - 1 : 0);
        if (dayNightItem != null && dayNightItem.getIconView() != null) {
            dayNightItem.getIconView().playAnimation();
        }
        RustThemeController.toggleDayNightSmooth(this, toDark, dayNightItem != null ? dayNightItem.getIconView() : null);
    }

    private void updateDayNightItem() {
        if (dayNightItem != null) {
            dayNightItem.setContentDescription(getString(lastIsDark ? R.string.AccDescrSwitchToDayTheme : R.string.AccDescrSwitchToNightTheme));
        }
        if (sunDrawable != null) {
            sunDrawable.setColorFilter(new PorterDuffColorFilter(Theme.getColor(Theme.key_actionBarDefaultIcon), PorterDuff.Mode.SRC_IN));
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (fragmentView != null) rebuildPresetEntries(fragmentView.getContext());
        // The night settings screen can change the schedule without switching the current theme.
        if (listAdapter != null && autoNightRow >= 0) {
            listAdapter.notifyItemChanged(autoNightRow);
        }
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.didSetNewTheme || id == NotificationCenter.needSetDayNightTheme) {
            // Dynamic system colors can change without a change in polarity or style.
            if (id == NotificationCenter.didSetNewTheme && fragmentView != null && InterfaceStyle.isMaterial()) {
                rebuildPresetEntries(fragmentView.getContext());
            }
            onThemeColorsChanged();
            if (listAdapter != null && autoNightRow >= 0) {
                listAdapter.notifyItemChanged(autoNightRow);
            }
        }
    }

    private void updatePreviewBackground(boolean animated) {
        if (previewMessagesCell == null) {
            return;
        }
        previewMessagesCell.customAnimation = animated;
        Theme.ThemeInfo activeTheme = Theme.getActiveTheme();
        if (activeTheme != null && activeTheme.overrideWallpaper != null) {
            previewMessagesCell.setOverrideBackground(null);
        } else if (StylePalettes.find(InterfaceStyle.current(), RustThemeController.selectedPickerId()) != null
                || (InterfaceStyle.isModern() && !InterfaceStyle.hasCustomColors())) {
            previewMessagesCell.setOverrideBackground(new android.graphics.drawable.ColorDrawable(Theme.getColor(Theme.key_chat_wallpaper)));
        } else if (RustThemeController.hasCustomRustScheme()) {
            int topColor = Theme.getColor(Theme.key_chat_wallpaper_gradient_to1);
            int botColor = Theme.getColor(Theme.key_chat_wallpaper_gradient_to2);
            android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{topColor, botColor}
            );
            previewMessagesCell.setOverrideBackground(gd);
        } else {
            previewMessagesCell.setOverrideBackground(null);
        }
    }

    @Override
    public void onThemeColorsChanged() {
        super.onThemeColorsChanged();
        boolean darkNow = Theme.isCurrentThemeDark();
        boolean catalogChanged = darkNow != lastIsDark || catalogStyle != InterfaceStyle.current()
                || (legacyPresetId != null && !TextUtils.equals(legacyPresetId, RustThemeController.selectedPickerId()));
        if (darkNow != lastIsDark) {
            lastIsDark = darkNow;
            if (sunDrawable != null && !sunDrawable.isRunning()) {
                sunDrawable.setCurrentFrame(darkNow ? sunDrawable.getFramesCount() - 1 : 0);
            }
        }
        if (catalogChanged && fragmentView != null) rebuildPresetEntries(fragmentView.getContext());
        if (accentsAdapter != null) {
            accentsAdapter.notifyDataSetChanged();
        }
        if (fragmentView != null) {
            fragmentView.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));
        }
        updateDayNightItem();
        if (actionBar != null) {
            actionBar.setBackgroundColor(Theme.getColor(Theme.key_actionBarDefault));
            actionBar.setTitleColor(Theme.getColor(Theme.key_actionBarDefaultTitle));
            actionBar.setItemsColor(Theme.getColor(Theme.key_actionBarDefaultIcon), false);
            actionBar.setItemsBackgroundColor(Theme.getColor(Theme.key_actionBarDefaultSelector), false);
        }
        if (getParentActivity() instanceof org.telegram.ui.LaunchActivity) {
            ((org.telegram.ui.LaunchActivity) getParentActivity()).checkSystemBarColors(false, true, true);
        }
        if (listView != null) {
            for (int i = 0; i < listView.getChildCount(); i++) {
                View child = listView.getChildAt(i);
                if (child instanceof Theme.Colorable) {
                    ((Theme.Colorable) child).updateColors();
                } else if (child instanceof TextCell) {
                    ((TextCell) child).updateColors();
                } else if (child instanceof HeaderCell) {
                    ((HeaderCell) child).setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueHeader));
                    child.invalidate();
                } else if (child instanceof TextInfoPrivacyCell) {
                    ((TextInfoPrivacyCell) child).setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText4));
                }
            }
            if (listAdapter != null && uiStyleRow >= 0) {
                listAdapter.notifyItemChanged(uiStyleRow);
            }
            listView.invalidate();
        }
        updatePreviewBackground(true);
        if (previewMessagesCell != null) {
            for (org.telegram.ui.Cells.ChatMessageCell mc : previewMessagesCell.getCells()) {
                if (mc != null && mc.getMessageObject() != null) {
                    mc.setMessageObject(mc.getMessageObject(), null, false, false, false);
                }
            }
            previewMessagesCell.invalidate();
        }
        if (presetsRecyclerView != null) {
            for (int i = 0; i < presetsRecyclerView.getChildCount(); i++) {
                View c = presetsRecyclerView.getChildAt(i);
                if (c instanceof PresetCardView) {
                    ((PresetCardView) c).updateSelection(true);
                }
            }
        }
        if (accentsRecyclerView != null) {
            for (int i = 0; i < accentsRecyclerView.getChildCount(); i++) {
                View c = accentsRecyclerView.getChildAt(i);
                if (c instanceof AccentDotView) {
                    ((AccentDotView) c).updateCheckedState(true);
                }
            }
        }
    }

    @Override
    public ArrayList<ThemeDescription> getThemeDescriptions() {
        ArrayList<ThemeDescription> descriptions = new ArrayList<>();
        descriptions.add(new ThemeDescription(listView, ThemeDescription.FLAG_CELLBACKGROUNDCOLOR, new Class[]{TextCell.class, HeaderCell.class, RecyclerListView.class}, null, null, null, Theme.key_windowBackgroundWhite));
        descriptions.add(new ThemeDescription(listView, ThemeDescription.FLAG_BACKGROUNDFILTER, new Class[]{ShadowSectionCell.class, TextInfoPrivacyCell.class}, null, null, null, Theme.key_windowBackgroundGrayShadow));
        descriptions.add(new ThemeDescription(listView, 0, new Class[]{HeaderCell.class}, new String[]{"textView"}, null, null, null, Theme.key_windowBackgroundWhiteBlueHeader));
        descriptions.add(new ThemeDescription(listView, 0, new Class[]{TextCell.class}, new String[]{"textView"}, null, null, null, Theme.key_windowBackgroundWhiteBlackText));
        descriptions.add(new ThemeDescription(listView, 0, new Class[]{TextCell.class}, new String[]{"valueTextView"}, null, null, null, Theme.key_windowBackgroundWhiteValueText));
        descriptions.add(new ThemeDescription(listView, 0, new Class[]{TextCell.class}, new String[]{"imageView"}, null, null, null, Theme.key_windowBackgroundWhiteGrayIcon));
        descriptions.add(new ThemeDescription(listView, 0, new Class[]{TextInfoPrivacyCell.class}, new String[]{"textView"}, null, null, null, Theme.key_windowBackgroundWhiteGrayText4));
        descriptions.addAll(SimpleThemeDescription.createThemeDescriptions(
                this::onThemeColorsChanged,
                Theme.key_windowBackgroundGray,
                Theme.key_windowBackgroundWhite,
                Theme.key_chat_wallpaper,
                Theme.key_chat_wallpaper_gradient_to1,
                Theme.key_chat_wallpaper_gradient_to2,
                Theme.key_chat_inBubble,
                Theme.key_chat_outBubble,
                Theme.key_actionBarDefault,
                Theme.key_actionBarDefaultTitle,
                Theme.key_actionBarDefaultIcon,
                Theme.key_windowBackgroundWhiteBlueText4
        ));
        return descriptions;
    }

    private class ListAdapter extends RecyclerListView.SelectionAdapter {
        private static final int TYPE_HEADER = 0;
        private static final int TYPE_PREVIEW = 1;
        private static final int TYPE_PRESETS = 2;
        private static final int TYPE_ACCENTS = 3;
        private static final int TYPE_INFO = 4;
        private static final int TYPE_TEXT = 5;
        private static final int TYPE_SHADOW = 6;

        private final Context mContext;

        ListAdapter(Context context) {
            mContext = context;
        }

        @Override
        public int getItemCount() {
            return rowCount;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            // RecyclerListView also applies this flag to the nested lists when they attach.
            int type = holder.getItemViewType();
            return type == TYPE_TEXT || type == TYPE_PRESETS || type == TYPE_ACCENTS;
        }

        @Override
        public int getItemViewType(int position) {
            if (position == optionsHeaderRow || position == accentHeaderRow) return TYPE_HEADER;
            if (position == previewRow) return TYPE_PREVIEW;
            if (position == presetsRow) return TYPE_PRESETS;
            if (position == accentsRow) return TYPE_ACCENTS;
            if (position == schemeInfoRow) return TYPE_INFO;
            if (position == lastShadowRow) return TYPE_SHADOW;
            return TYPE_TEXT;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view;
            switch (viewType) {
                case TYPE_HEADER:
                    view = new HeaderCell(mContext);
                    break;
                case TYPE_PREVIEW:
                    ThemePreviewMessagesCell cell = new ThemePreviewMessagesCell(mContext, parentLayout, 0) {
                        @Override
                        public boolean onInterceptTouchEvent(MotionEvent e) {
                            if (getParent() != null && getParent().getParent() != null) {
                                getParent().getParent().requestDisallowInterceptTouchEvent(canScrollHorizontally(-1));
                            }
                            return super.onInterceptTouchEvent(e);
                        }
                    };
                    cell.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                    previewMessagesCell = cell;
                    updatePreviewBackground(false);
                    view = cell;
                    break;
                case TYPE_PRESETS: {
                    presetsRecyclerView = new RecyclerListView(mContext) {
                        @Override
                        public boolean onInterceptTouchEvent(MotionEvent e) {
                            if (getParent() != null && getParent().getParent() != null) {
                                getParent().getParent().requestDisallowInterceptTouchEvent(canScrollHorizontally(-1));
                            }
                            return super.onInterceptTouchEvent(e);
                        }

                        @Override
                        public Integer getSelectorColor(int position) {
                            return 0;
                        }
                    };
                    presetsRecyclerView.setSelectorDrawableColor(0);
                    presetsRecyclerView.setHasFixedSize(true);
                    presetsRecyclerView.setItemAnimator(null);
                    presetsRecyclerView.setNestedScrollingEnabled(false);
                    presetsRecyclerView.setFocusable(false);
                    presetsRecyclerView.setClipChildren(false);
                    presetsRecyclerView.setClipToPadding(false);
                    presetsRecyclerView.setPadding(dp(11), dp(8), dp(11), dp(8));
                    presetsRecyclerView.setLayoutManager(new LinearLayoutManager(mContext, LinearLayoutManager.HORIZONTAL, false));
                    presetsRecyclerView.setAdapter(presetsAdapter = new PresetsAdapter(mContext));
                    revealCurrentPreset();
                    view = presetsRecyclerView;
                    view.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, presetHeight));
                    break;
                }
                case TYPE_ACCENTS: {
                    accentsRecyclerView = new RecyclerListView(mContext) {
                        @Override
                        public boolean onInterceptTouchEvent(MotionEvent e) {
                            if (getParent() != null && getParent().getParent() != null) {
                                getParent().getParent().requestDisallowInterceptTouchEvent(canScrollHorizontally(-1));
                            }
                            return super.onInterceptTouchEvent(e);
                        }

                        @Override
                        public Integer getSelectorColor(int position) {
                            return 0;
                        }
                    };
                    accentsRecyclerView.setSelectorDrawableColor(0);
                    accentsRecyclerView.setHasFixedSize(true);
                    accentsRecyclerView.setItemAnimator(null);
                    accentsRecyclerView.setNestedScrollingEnabled(false);
                    accentsRecyclerView.setFocusable(false);
                    accentsRecyclerView.setPadding(dp(11), 0, dp(11), 0);
                    accentsRecyclerView.setClipToPadding(false);
                    accentsRecyclerView.setLayoutManager(new LinearLayoutManager(mContext, LinearLayoutManager.HORIZONTAL, false));
                    accentsRecyclerView.setAdapter(accentsAdapter = new AccentsAdapter(mContext));
                    view = accentsRecyclerView;
                    view.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(62)));
                    break;
                }
                case TYPE_INFO:
                    view = new TextInfoPrivacyCell(mContext);
                    break;
                case TYPE_SHADOW:
                    view = new ShadowSectionCell(mContext);
                    break;
                case TYPE_TEXT:
                default:
                    view = new TextCell(mContext) {
                        @Override
                        public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
                            if (action == AccessibilityNodeInfo.ACTION_CLICK && isEnabled() && getParent() == listView) {
                                int position = listView.getChildAdapterPosition(this);
                                if (position == RecyclerView.NO_POSITION) return false;
                                listView.clickItem(this, position);
                                return true;
                            }
                            return super.performAccessibilityAction(action, arguments);
                        }
                    };
                    break;
            }
            return new RecyclerListView.Holder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            switch (holder.getItemViewType()) {
                case TYPE_HEADER: {
                    HeaderCell cell = (HeaderCell) holder.itemView;
                    cell.setText(getString(position == accentHeaderRow ? R.string.ColorPickerMainColor : R.string.OtherSettings));
                    break;
                }
                case TYPE_INFO: {
                    ((TextInfoPrivacyCell) holder.itemView).setText(getString(R.string.RG_ColorScheme_Desc));
                    break;
                }
                case TYPE_TEXT: {
                    TextCell cell = (TextCell) holder.itemView;
                    if (position == uiStyleRow) {
                        cell.setTextAndValueAndIcon(
                                getString(R.string.RG_UiStyle),
                                RustThemeController.getUiStyleTitle(InterfaceStyle.current()),
                                R.drawable.msg_theme,
                                true
                        );
                    } else if (position == browseTelegramThemesRow) {
                        cell.setTextAndIcon(getString(R.string.BrowseThemes), R.drawable.msg_colors, true);
                    } else if (position == autoNightRow) {
                        boolean enabled = Theme.selectedAutoNightType != Theme.AUTO_NIGHT_TYPE_NONE;
                        String val = enabled ? Theme.getCurrentNightThemeName() : getString(R.string.AutoNightThemeOff);
                        cell.setTextAndValueAndIcon(getString(R.string.AutoNightTheme), val, R.drawable.menu_night_mode_24, false);
                    }
                    break;
                }
            }
        }
    }

    private static void smoothScrollCenter(RecyclerListView rv, View child) {
        int left = child.getLeft();
        int right = child.getRight();
        int extra = dp(48);
        if (left - extra < 0) {
            rv.smoothScrollBy(left - extra, 0);
        } else if (right + extra > rv.getMeasuredWidth()) {
            rv.smoothScrollBy(right + extra - rv.getMeasuredWidth(), 0);
        }
    }

    private class PresetsAdapter extends RecyclerListView.SelectionAdapter {
        private final Context context;

        PresetsAdapter(Context context) {
            this.context = context;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return true;
        }

        @Override
        public int getItemCount() {
            return presetEntries.size();
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new RecyclerListView.Holder(new PresetCardView(context));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            PresetCardView card = (PresetCardView) holder.itemView;
            PresetEntry entry = presetEntries.get(position);
            card.bind(entry);
            card.setOnClickListener(v -> onPresetSelected(entry, v));
        }
    }

    private void onPresetSelected(PresetEntry entry, View v) {
        if (entry == null) return;
        if (presetsRecyclerView != null && v != null) {
            smoothScrollCenter(presetsRecyclerView, v);
        }
        // Reapplying the current choice also restores its original accent.
        RustThemeController.applyColorScheme(entry.id, RustThemePickerActivity.this, v, true);
        if (presetsRecyclerView != null) {
            for (int i = 0; i < presetsRecyclerView.getChildCount(); i++) {
                View child = presetsRecyclerView.getChildAt(i);
                if (child instanceof PresetCardView) {
                    ((PresetCardView) child).updateSelection(true);
                }
            }
        }
        if (accentsRecyclerView != null) {
            for (int i = 0; i < accentsRecyclerView.getChildCount(); i++) {
                View child = accentsRecyclerView.getChildAt(i);
                if (child instanceof AccentDotView) {
                    ((AccentDotView) child).updateCheckedState(true);
                }
            }
        }
    }

    private void onAccentSelected(int selectedArgb, View v) {
        if (accentsRecyclerView != null && v != null) {
            smoothScrollCenter(accentsRecyclerView, v);
        }
        RustThemeController.applyCustomAccent(selectedArgb, RustThemePickerActivity.this);
        if (accentsRecyclerView != null) {
            for (int i = 0; i < accentsRecyclerView.getChildCount(); i++) {
                View child = accentsRecyclerView.getChildAt(i);
                if (child instanceof AccentDotView) {
                    ((AccentDotView) child).updateCheckedState(true);
                }
            }
        }
        if (presetsAdapter != null) {
            presetsAdapter.notifyDataSetChanged();
        }
    }

    private class PresetCardView extends FrameLayout {
        private final Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private PresetEntry entry;
        private float selectionProgress;
        private ObjectAnimator animator;

        PresetCardView(Context context) {
            super(context);
            setFocusable(true);
            setWillNotDraw(false);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
        }

        void bind(PresetEntry e) {
            if (entry != null && (entry.light == null) != (e.light == null)) requestLayout();
            this.entry = e;
            updateSelection(false);
            invalidate();
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            if (entry == null) return;
            info.setText(entry.label);
            info.setClassName("android.widget.RadioButton");
            info.setCheckable(true);
            info.setChecked(TextUtils.equals(RustThemeController.selectedPickerId(), entry.id));
        }

        void updateSelection(boolean animated) {
            if (entry == null) return;
            boolean selected = TextUtils.equals(RustThemeController.selectedPickerId(), entry.id);
            float target = selected ? 1f : 0f;
            if (animator != null) animator.cancel();
            if (animated && selectionProgress != target && isAttachedToWindow()) {
                animator = ObjectAnimator.ofFloat(this, "selectionProgress", target);
                animator.setDuration(entry.light != null ? MaterialExpressiveTokens.STANDARD_MS : 220);
                animator.setInterpolator(CubicBezierInterpolator.EASE_OUT_QUINT);
                animator.start();
            } else {
                setSelectionProgress(target);
            }
        }

        @Keep
        public void setSelectionProgress(float progress) {
            this.selectionProgress = progress;
            invalidate();
        }

        @Keep
        public float getSelectionProgress() {
            return selectionProgress;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(dp(entry != null && entry.light != null ? 164 : 136), presetHeight - 2 * dp(8));
        }

        private void swatch(Canvas canvas, int x, int color) {
            cardPaint.setColor(color);
            canvas.drawCircle(dp(x), dp(27), dp(8), cardPaint);
            canvas.drawCircle(dp(x), dp(27), dp(8), strokePaint);
        }

        private void miniBlock(Canvas canvas, int left, int top, int right, int bottom, int radius, int color) {
            rect.set(dp(left), dp(top), dp(right), dp(bottom));
            cardPaint.setColor(color);
            canvas.drawRoundRect(rect, dp(radius), dp(radius), cardPaint);
        }

        private void drawMiniChat(Canvas canvas, int x, MiniChat chat, String label, int custom) {
            canvas.save();
            canvas.translate(dp(x), dp(45));
            miniBlock(canvas, 0, 0, 66, 88, MaterialExpressiveTokens.LARGE, chat.background);
            strokePaint.setColor(ColorUtils.setAlphaComponent(chat.ink, 32));
            strokePaint.setStrokeWidth(dp(0.5f));
            canvas.drawRoundRect(rect, dp(MaterialExpressiveTokens.LARGE), dp(MaterialExpressiveTokens.LARGE), strokePaint);
            modePaint.setColor(chat.ink);
            canvas.drawText(label, dp(33), dp(13) - (modePaint.ascent() + modePaint.descent()) / 2f, modePaint);

            miniBlock(canvas, 6, 25, 47, 41, MaterialExpressiveTokens.SMALL, chat.incoming);
            strokePaint.setColor(ColorUtils.setAlphaComponent(chat.onIncoming, 170));
            strokePaint.setStrokeWidth(dp(2));
            canvas.drawLine(dp(13), dp(31), dp(39), dp(31), strokePaint);
            canvas.drawLine(dp(13), dp(35), dp(29), dp(35), strokePaint);
            miniBlock(canvas, 23, 44, 60, 58, MaterialExpressiveTokens.SMALL, chat.outgoing);
            strokePaint.setColor(ColorUtils.setAlphaComponent(chat.onOutgoing, 180));
            canvas.drawLine(dp(30), dp(51), dp(53), dp(51), strokePaint);

            miniBlock(canvas, 6, 64, 39, 80, MaterialExpressiveTokens.SMALL, chat.incoming);
            strokePaint.setColor(ColorUtils.setAlphaComponent(chat.onIncoming, 100));
            canvas.drawLine(dp(13), dp(72), dp(27), dp(72), strokePaint);
            cardPaint.setColor(custom != 0 ? custom : chat.action);
            canvas.drawCircle(dp(51), dp(72), dp(9), cardPaint);
            strokePaint.setColor(custom != 0 ? contrastingInk(custom) : chat.onAction);
            strokePaint.setStrokeWidth(dp(1.5f));
            canvas.drawLine(dp(51), dp(68), dp(51), dp(76), strokePaint);
            canvas.drawLine(dp(48), dp(71), dp(51), dp(68), strokePaint);
            canvas.drawLine(dp(54), dp(71), dp(51), dp(68), strokePaint);
            canvas.restore();
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            if (entry == null) return;
            strokePaint.setAlpha(255);
            boolean selected = TextUtils.equals(RustThemeController.selectedPickerId(), entry.id);
            int custom = selected ? CherrygramAppearanceConfig.INSTANCE.getEffectiveCustomAccentArgb() : 0;
            int accent = custom != 0 ? custom : entry.primary;
            int onAccent = custom != 0 ? contrastingInk(custom) : entry.onPrimary;
            boolean material = InterfaceStyle.isMaterial();
            boolean paired = entry.light != null;
            int radius = dp(paired ? MaterialExpressiveTokens.FIELD : material ? 22 : InterfaceStyle.isMiuix() ? 17 : 13);
            strokePaint.setColor(ColorUtils.setAlphaComponent(contrastingInk(entry.background), 34));
            strokePaint.setStrokeWidth(dp(0.5f));
            rect.set(dp(8), dp(7), dp(paired ? 156 : 128), dp(paired ? 141 : 117));
            cardPaint.setColor(entry.background);
            canvas.drawRoundRect(rect, radius, radius, cardPaint);
            canvas.drawRoundRect(rect, radius, radius, strokePaint);
            swatch(canvas, 28, accent);
            swatch(canvas, 48, entry.secondary);
            swatch(canvas, 68, entry.tertiary);

            if (paired) {
                drawMiniChat(canvas, 14, entry.light, lightLabel, custom);
                drawMiniChat(canvas, 84, entry.dark, darkLabel, custom);
            } else {
                drawSinglePreview(canvas, material, accent, onAccent);
            }

            if (selectionProgress > 0f) {
                int marker = paired ? 135 : 107;
                rect.set(dp(4), dp(3), dp(paired ? 160 : 132), dp(paired ? 145 : 121));
                int ring = paired && ColorUtils.calculateContrast(accent, entry.background) < 3 ? entry.primary : accent;
                strokePaint.setColor(ring);
                strokePaint.setStrokeWidth(dp(paired ? 3f : 2.5f));
                strokePaint.setAlpha(Math.round(255 * selectionProgress));
                canvas.drawRoundRect(rect, radius + dp(4), radius + dp(4), strokePaint);
                canvas.save();
                canvas.scale(selectionProgress, selectionProgress, dp(marker), dp(27));
                cardPaint.setColor(ring);
                canvas.drawCircle(dp(marker), dp(27), dp(paired ? 12 : 10), cardPaint);
                strokePaint.setColor(ring == accent ? onAccent : entry.onPrimary);
                strokePaint.setStrokeWidth(dp(2));
                canvas.drawLine(dp(marker - 5), dp(27), dp(marker - 1), dp(31), strokePaint);
                canvas.drawLine(dp(marker - 1), dp(31), dp(marker + 5), dp(23), strokePaint);
                canvas.restore();
            }
            strokePaint.setAlpha(255);
            titlePaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            canvas.save();
            canvas.translate((getWidth() - entry.title.getWidth()) / 2f, dp(paired ? 152 : 126));
            entry.title.draw(canvas);
            canvas.restore();
        }

        private void drawSinglePreview(Canvas canvas, boolean material, int accent, int onAccent) {
            // Miniature surface with two lines of text and a primary action.
            rect.set(dp(18), dp(45), dp(118), dp(107));
            int innerRadius = dp(material ? 14 : 9);
            cardPaint.setColor(entry.surface);
            canvas.drawRoundRect(rect, innerRadius, innerRadius, cardPaint);
            canvas.drawRoundRect(rect, innerRadius, innerRadius, strokePaint);
            strokePaint.setColor(entry.ink);
            strokePaint.setStrokeWidth(dp(5));
            canvas.drawLine(dp(31), dp(59), dp(74), dp(59), strokePaint);
            strokePaint.setAlpha(90);
            strokePaint.setStrokeWidth(dp(3));
            canvas.drawLine(dp(30), dp(69), dp(93), dp(69), strokePaint);
            strokePaint.setAlpha(255);
            rect.set(dp(65), dp(78), dp(109), dp(99));
            int buttonRadius = dp(material ? 11 : 7);
            cardPaint.setColor(accent);
            canvas.drawRoundRect(rect, buttonRadius, buttonRadius, cardPaint);
            strokePaint.setStrokeWidth(dp(1.8f));
            strokePaint.setColor(onAccent);
            canvas.drawLine(dp(80), dp(88), dp(94), dp(88), strokePaint);
            canvas.drawLine(dp(89), dp(83), dp(94), dp(88), strokePaint);
            canvas.drawLine(dp(89), dp(93), dp(94), dp(88), strokePaint);
        }
    }

    private class AccentsAdapter extends RecyclerListView.SelectionAdapter {
        private final Context context;

        AccentsAdapter(Context context) {
            this.context = context;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return true;
        }

        @Override
        public int getItemCount() {
            return CURATED_ACCENTS.length;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new RecyclerListView.Holder(new AccentDotView(context));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            AccentDotView dot = (AccentDotView) holder.itemView;
            Accent accent = CURATED_ACCENTS[position];
            String name = getString(accent.label);
            if (accent.secondary != 0) name += " / " + getString(accent.secondary);
            dot.setContentDescription(getString(R.string.ColorPickerMainColor) + ": " + name);
            dot.setColorArgb(accent.argb);
            dot.setOnClickListener(v -> onAccentSelected(accent.argb, v));
        }
    }

    private static class AccentDotView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int accentArgb;
        private float checkedState;
        private ObjectAnimator animator;

        AccentDotView(Context context) {
            super(context);
            setFocusable(true);
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName("android.widget.RadioButton");
            info.setCheckable(true);
            info.setChecked(CherrygramAppearanceConfig.INSTANCE.getEffectiveCustomAccentArgb() == accentArgb);
        }

        void setColorArgb(int argb) {
            this.accentArgb = argb;
            updateCheckedState(false);
        }

        void updateCheckedState(boolean animate) {
            boolean checked = CherrygramAppearanceConfig.INSTANCE.getEffectiveCustomAccentArgb() == accentArgb;
            float target = checked ? 1f : 0f;
            if (animator != null) animator.cancel();
            if (animate && isAttachedToWindow()) {
                animator = ObjectAnimator.ofFloat(this, "checkedState", target);
                animator.setDuration(200);
                animator.setInterpolator(CubicBezierInterpolator.EASE_OUT_QUINT);
                animator.start();
            } else {
                setCheckedState(target);
            }
        }

        @Keep
        public void setCheckedState(float v) {
            checkedState = v;
            invalidate();
        }

        @Keep
        public float getCheckedState() {
            return checkedState;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(MeasureSpec.makeMeasureSpec(dp(56), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(dp(62), MeasureSpec.EXACTLY));
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            float radius = dp(19);
            float cx = getMeasuredWidth() * 0.5f;
            float cy = getMeasuredHeight() * 0.5f;

            int drawColor = accentArgb != 0 ? accentArgb : Theme.getColor(Theme.key_windowBackgroundWhiteBlueButton);
            paint.setColor(drawColor);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2.5f));
            paint.setAlpha(Math.round(255f * checkedState));
            canvas.drawCircle(cx, cy, radius - 0.5f * paint.getStrokeWidth(), paint);

            paint.setAlpha(255);
            paint.setStyle(Paint.Style.FILL);
            if (accentArgb == 0) {
                // Default accent dot shows crisp two-tone neutral reset ring
                canvas.drawCircle(cx, cy, radius - dp(4.5f) * checkedState, paint);
                paint.setColor(Theme.getColor(Theme.key_windowBackgroundWhite));
                canvas.drawCircle(cx, cy, radius * 0.36f, paint);
            } else {
                canvas.drawCircle(cx, cy, radius - dp(4.5f) * checkedState, paint);
            }
            if (checkedState > 0.05f && accentArgb != 0) {
                paint.setColor(ColorUtils.calculateLuminance(drawColor) > 0.55 ? 0xFF1C1C1E : Color.WHITE);
                paint.setAlpha(Math.round(255 * checkedState));
                canvas.drawCircle(cx, cy, dp(4) * checkedState, paint);
                paint.setAlpha(255);
            }
        }
    }
}
