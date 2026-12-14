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
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.graphics.Shader;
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
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;

public class RustThemePickerActivity extends BaseFragment implements NotificationCenter.NotificationCenterDelegate {

    private static final int MENU_DAY_NIGHT = 1;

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
        final boolean dark;
        final int wpTop;
        final int wpBottom;
        final int actionBar;
        final int bubbleIn;
        final int bubbleOut;
        final int accent;

        PresetEntry(String id, String label, boolean dark, int wpTop, int wpBottom, int actionBar, int bubbleIn, int bubbleOut, int accent) {
            this.id = id;
            this.label = label;
            this.dark = dark;
            this.wpTop = wpTop;
            this.wpBottom = wpBottom;
            this.actionBar = actionBar;
            this.bubbleIn = bubbleIn;
            this.bubbleOut = bubbleOut;
            this.accent = accent;
        }
    }

    private final ArrayList<PresetEntry> presetEntries = new ArrayList<>();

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
    private boolean initialIsDark;

    private int previewRow;
    private int presetsRow;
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
        initialIsDark = Theme.isCurrentThemeDark();
        rebuildPresetEntries();
        updateRows(false);
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.didSetNewTheme);
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.needSetDayNightTheme);
        super.onFragmentDestroy();
    }

    private void rebuildPresetEntries() {
        presetEntries.clear();
        boolean darkNow = Theme.isCurrentThemeDark();
        int customAccent = CherrygramAppearanceConfig.INSTANCE.getCustomAccentArgb();
        InterfaceStyle.AutoPreview auto = InterfaceStyle.autoPreview(darkNow);
        int autoAccent = auto != null ? auto.getAccent() : customAccent != 0 ? customAccent : 0xFFF48444;
        presetEntries.add(new PresetEntry(
                RustThemeController.SCHEME_AUTO_RUST,
                getString(R.string.QualityAuto),
                darkNow,
                auto != null ? auto.getCanvas() : darkNow ? 0xFF0A0A0D : 0xFFE6ECF5,
                auto != null ? auto.getCanvas() : darkNow ? 0xFF1A1412 : 0xFFF5ECE6,
                auto != null ? auto.getCanvas() : darkNow ? 0xFF000000 : 0xFFEFF1F5,
                auto != null ? auto.getSurface() : darkNow ? 0xFF1C1C20 : 0xFFFFFFFF,
                auto != null ? auto.getOutgoing() : darkNow ? 0xFFA84412 : 0xFFFCE8DA,
                autoAccent
        ));
        if (InterfaceStyle.isMaterial()) {
            InterfaceStyle.AutoPreview mint = InterfaceStyle.materialPreview(darkNow, false);
            presetEntries.add(new PresetEntry(RustThemeController.SCHEME_MATERIAL_MINT,
                    getString(R.string.RG_MaterialMint), darkNow, mint.getCanvas(), mint.getCanvas(),
                    mint.getCanvas(), mint.getSurface(), mint.getOutgoing(), mint.getAccent()));
        }
        int sysAccent = customAccent != 0 ? customAccent : 0xFF2481CC;
        presetEntries.add(new PresetEntry(
                "",
                "Telegram",
                darkNow,
                darkNow ? 0xFF1A2634 : 0xFFCADBF0,
                darkNow ? 0xFF111923 : 0xFFDAE8D5,
                darkNow ? 0xFF212D3B : 0xFF517DA2,
                darkNow ? 0xFF233040 : 0xFFFFFFFF,
                darkNow ? 0xFF3E6189 : 0xFFEEFFDE,
                sysAccent
        ));

        ArrayList<PickerPresetItem> raw = new ArrayList<>(RustThemeController.getPickerPresetItems());
        // Keep stable polarity grouping anchored to initialIsDark so tapping themes does not jump card order
        for (int pass = 0; pass < 2; pass++) {
            boolean targetDark = pass == 0 ? initialIsDark : !initialIsDark;
            for (PickerPresetItem p : raw) {
                if (p.getDark() != targetDark) continue;
                int top = p.getCanvasArgb();
                int bot = ColorUtils.blendARGB(p.getSurfaceArgb(), p.getAccentArgb(), 0.16f);
                presetEntries.add(new PresetEntry(
                        p.getId(),
                        compactLabel(p.getName()),
                        p.getDark(),
                        top,
                        bot,
                        p.getActionBarArgb(),
                        p.getBubbleInArgb(),
                        p.getBubbleOutArgb(),
                        p.getAccentArgb()
                ));
            }
        }
    }

    private static String compactLabel(String name) {
        return name.replace(" (Light)", "").trim();
    }

    private void updateRows(boolean notify) {
        rowCount = 0;
        previewRow = rowCount++;
        presetsRow = rowCount++;
        accentsRow = rowCount++;
        schemeInfoRow = rowCount++;
        optionsHeaderRow = rowCount++;
        uiStyleRow = rowCount++;
        browseTelegramThemesRow = rowCount++;
        autoNightRow = rowCount++;
        lastShadowRow = rowCount++;
        if (notify && listAdapter != null) {
            listAdapter.notifyDataSetChanged();
        }
    }

    @Override
    public View createView(Context context) {
        setHasOwnBackground(true);
        lastIsDark = Theme.isCurrentThemeDark();

        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setTitle(getString(R.string.ColorTheme));
        actionBar.setAllowOverlayTitle(true);
        ActionBarMenu menu = actionBar.createMenu();
        sunDrawable = new RLottieDrawable(R.raw.sun_outline, dp(28), dp(28), true, null);
        sunDrawable.setPlayInDirectionOfCustomEndFrame(true);
        sunDrawable.setCurrentFrame(lastIsDark ? sunDrawable.getFramesCount() - 1 : 0);
        dayNightItem = menu.addItem(MENU_DAY_NIGHT, sunDrawable);
        updateDayNightItem();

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
                RustThemeController.showUiStyleDialog(this, view, () -> {
                    if (listAdapter != null) listAdapter.notifyItemChanged(uiStyleRow);
                });
            } else if (position == browseTelegramThemesRow) {
                presentFragment(new ThemeActivity(ThemeActivity.THEME_TYPE_THEMES_BROWSER));
            } else if (position == autoNightRow) {
                presentFragment(new ThemeActivity(ThemeActivity.THEME_TYPE_NIGHT));
            }
        });

        root.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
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
        // The night settings screen can change the schedule without switching the current theme.
        if (listAdapter != null) {
            listAdapter.notifyItemChanged(autoNightRow);
        }
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.didSetNewTheme || id == NotificationCenter.needSetDayNightTheme) {
            onThemeColorsChanged();
            if (listAdapter != null) {
                listAdapter.notifyItemChanged(autoNightRow);
            }
        }
    }

    private void updatePreviewBackground(boolean animated) {
        if (previewMessagesCell == null) {
            return;
        }
        previewMessagesCell.customAnimation = animated;
        if (InterfaceStyle.isModern() && !InterfaceStyle.hasCustomColors()) {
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
        if (darkNow != lastIsDark) {
            lastIsDark = darkNow;
            if (sunDrawable != null && !sunDrawable.isRunning()) {
                sunDrawable.setCurrentFrame(darkNow ? sunDrawable.getFramesCount() - 1 : 0);
            }
        }
        rebuildPresetEntries();
        if (presetsAdapter != null) {
            presetsAdapter.notifyDataSetChanged();
        }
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
            if (position == optionsHeaderRow) return TYPE_HEADER;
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
                    view = presetsRecyclerView;
                    view.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(152)));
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
                    cell.setText(getString(R.string.OtherSettings));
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
                                RustThemeController.getUiStyleTitle(CherrygramAppearanceConfig.INSTANCE.getUiStyle()),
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
        if (!TextUtils.equals(entry.id, RustThemeController.SCHEME_AUTO_RUST)) {
            CherrygramAppearanceConfig.INSTANCE.setCustomAccentArgb(0);
        }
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
        private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bubblePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final RectF cardRect = new RectF();
        private final RectF innerRect = new RectF();
        private final RectF bubbleRect = new RectF();
        private final android.graphics.Path clipPath = new android.graphics.Path();
        private LinearGradient bgGradient;
        private int cachedW = -1, cachedTop = 0, cachedBottom = 0, cachedRadius = -1;
        private String cachedEntryId = "";
        private StaticLayout labelLayout;

        private PresetEntry entry;
        private float selectionProgress;
        private ObjectAnimator animator;

        PresetCardView(Context context) {
            super(context);
            setFocusable(true);
            setWillNotDraw(false);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(dp(2.5f));
            titlePaint.setTextSize(dp(11.5f));
            titlePaint.setTypeface(AndroidUtilities.getTypeface(AndroidUtilities.TYPEFACE_ROBOTO_MEDIUM));
        }

        void bind(PresetEntry e) {
            if (entry == null || !TextUtils.equals(entry.label, e.label)) {
                labelLayout = StaticLayout.Builder.obtain(e.label, 0, e.label.length(), titlePaint, dp(86) - dp(4))
                        .setAlignment(Layout.Alignment.ALIGN_CENTER)
                        .setIncludePad(false)
                        .setMaxLines(2)
                        .setEllipsize(TextUtils.TruncateAt.END)
                        .build();
            }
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
            if (animator != null) {
                animator.cancel();
            }
            if (animated && isAttachedToWindow()) {
                animator = ObjectAnimator.ofFloat(this, "selectionProgress", target);
                animator.setDuration(220);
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
            super.onMeasure(
                    MeasureSpec.makeMeasureSpec(dp(86), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(dp(136), MeasureSpec.EXACTLY)
            );
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            if (entry == null) return;
            int w = getMeasuredWidth();
            float cardLeft = dp(4);
            float cardTop = dp(4);
            float cardRight = w - dp(4);
            float cardBottom = dp(98);

            innerRect.set(cardLeft + dp(3), cardTop + dp(3), cardRight - dp(3), cardBottom - dp(3));
            int radius = dp(InterfaceStyle.isMaterial() ? 16 : InterfaceStyle.isMiuix() ? 12 : 8);
            if (bgGradient == null || cachedW != w || cachedRadius != radius || cachedTop != entry.wpTop || cachedBottom != entry.wpBottom || !TextUtils.equals(cachedEntryId, entry.id)) {
                bgGradient = new LinearGradient(
                        innerRect.left, innerRect.top, innerRect.left, innerRect.bottom,
                        entry.wpTop, entry.wpBottom, Shader.TileMode.CLAMP
                );
                clipPath.rewind();
                clipPath.addRoundRect(innerRect, radius, radius, android.graphics.Path.Direction.CW);
                cachedRadius = radius;
                cachedW = w;
                cachedTop = entry.wpTop;
                cachedBottom = entry.wpBottom;
                cachedEntryId = entry.id;
            }
            cardPaint.setShader(bgGradient);
            canvas.drawRoundRect(innerRect, radius, radius, cardPaint);

            // Top miniature action bar band
            barPaint.setColor(entry.actionBar);
            canvas.save();
            canvas.clipPath(clipPath);
            canvas.drawRect(innerRect.left, innerRect.top, innerRect.right, innerRect.top + dp(14), barPaint);

            // Incoming pill bubble (left)
            bubblePaint.setColor(entry.bubbleIn);
            bubbleRect.set(innerRect.left + dp(6), innerRect.top + dp(24), innerRect.left + dp(46), innerRect.top + dp(42));
            canvas.drawRoundRect(bubbleRect, dp(8), dp(8), bubblePaint);

            // Outgoing pill bubble (right)
            int customAccent = CherrygramAppearanceConfig.INSTANCE.getCustomAccentArgb();
            boolean selected = TextUtils.equals(RustThemeController.selectedPickerId(), entry.id);
            int effectiveAccent = customAccent != 0 && selected
                    ? customAccent : entry.accent;
            bubblePaint.setColor(entry.bubbleOut);
            bubbleRect.set(innerRect.right - dp(46), innerRect.top + dp(48), innerRect.right - dp(6), innerRect.top + dp(66));
            canvas.drawRoundRect(bubbleRect, dp(8), dp(8), bubblePaint);

            // Tiny subtle accent pill accent bottom-right of bubble
            bubblePaint.setColor(effectiveAccent);
            canvas.drawCircle(innerRect.left + dp(12), innerRect.bottom - dp(10), dp(4.5f), bubblePaint);
            canvas.restore();

            // Unselected subtle outline
            strokePaint.setColor(entry.dark ? 0x26FFFFFF : 0x1F000000);
            strokePaint.setStrokeWidth(dp(1));
            canvas.drawRoundRect(innerRect, radius, radius, strokePaint);

            // Selected stock-Telegram ring
            if (selectionProgress > 0f) {
                cardRect.set(cardLeft, cardTop, cardRight, cardBottom);
                strokePaint.setColor(effectiveAccent);
                strokePaint.setStrokeWidth(dp(2.5f));
                strokePaint.setAlpha(Math.round(255 * selectionProgress));
                int outerRadius = InterfaceStyle.isModern() ? radius + dp(3) : dp(10.5f);
                canvas.drawRoundRect(cardRect, outerRadius, outerRadius, strokePaint);
                strokePaint.setAlpha(255);
            }

            titlePaint.setColor(Theme.getColor(selected ? Theme.key_windowBackgroundWhiteBlueText : Theme.key_windowBackgroundWhiteGrayText));
            canvas.save();
            int labelTop = Math.min(dp(116) - labelLayout.getLineBaseline(0), getMeasuredHeight() - labelLayout.getHeight());
            canvas.translate((w - labelLayout.getWidth()) / 2f, labelTop);
            labelLayout.draw(canvas);
            canvas.restore();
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
            info.setChecked(CherrygramAppearanceConfig.INSTANCE.getCustomAccentArgb() == accentArgb);
        }

        void setColorArgb(int argb) {
            this.accentArgb = argb;
            updateCheckedState(false);
        }

        void updateCheckedState(boolean animate) {
            boolean checked = CherrygramAppearanceConfig.INSTANCE.getCustomAccentArgb() == accentArgb;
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
