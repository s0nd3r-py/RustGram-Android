package org.telegram.ui;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ChatThemeController;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MediaDataController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.EmojiThemes;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.ActionBar.theme.ThemeKey;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.Components.ChatThemeBottomSheet;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RLottieDrawable;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.ThemeSmallPreviewView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.lang.ref.WeakReference;

import me.s0nd3r.rustgram.core.PickerPresetItem;
import me.s0nd3r.rustgram.core.RustThemeAccentsCell;
import me.s0nd3r.rustgram.core.RustThemeController;
import me.s0nd3r.rustgram.core.RustThemePreview;
import me.s0nd3r.rustgram.design.InterfaceStyle;

import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;

@SuppressLint("ViewConstructor")
public class DefaultThemesPreviewCell extends LinearLayout implements Theme.Colorable {

    public final static int TYPE_CUSTOM_LIST = -1;
    public final static int TYPE_CUSTOM_GRID = -2; // not implemented

    private final RecyclerListView recyclerView;
    private LinearLayoutManager layoutManager = null;
    private final FrameLayout previewRow;
    private final ChatThemeBottomSheet.Adapter adapter;
    RLottieDrawable darkThemeDrawable;
    TextCell dayNightCell;

    private int selectedPosition = -1;
    BaseFragment parentFragment;
    int currentType;
    int themeIndex;

    private Boolean wasPortrait = null;
    private final List<Theme.ThemeInfo> stockThemes, importedThemes;
    private final RustThemeAccentsCell accentsCell;
    private final Runnable onUpdated;
    private List<Theme.ThemeInfo> builtStock = Collections.emptyList(), builtImported = Collections.emptyList();
    private List<LocalThemeItem> stockItems = Collections.emptyList(), paletteItems = Collections.emptyList();
    private List<ChatThemeBottomSheet.ChatThemeItem> builtCloud = Collections.emptyList();
    private int themeListRevision, builtRevision = -1;
    private long selectionRequest;
    private Theme.ThemeInfo paletteBase;
    private Theme.OverrideWallpaperInfo paletteWallpaper;
    private boolean paletteDark;
    private int paletteAccent, paletteStyle;

    public DefaultThemesPreviewCell(Context context, BaseFragment parentFragment, int type) {
        this(context, parentFragment, type, null, null, null, () -> {});
    }

    public DefaultThemesPreviewCell(Context context, BaseFragment parentFragment, int type,
                                    List<Theme.ThemeInfo> stockThemes, List<Theme.ThemeInfo> importedThemes,
                                    Utilities.Callback<Theme.ThemeInfo> onOptions, Runnable onUpdated) {
        super(context);
        this.stockThemes = stockThemes;
        this.importedThemes = importedThemes;
        this.onUpdated = onUpdated == null ? () -> {} : onUpdated;
        this.currentType = type;
        this.parentFragment = parentFragment;
        setOrientation(LinearLayout.VERTICAL);
        previewRow = new FrameLayout(context);
        addView(previewRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));


        adapter = new ChatThemeBottomSheet.Adapter(parentFragment.getCurrentAccount(), null, currentType == ThemeActivity.THEME_TYPE_BASIC || currentType == TYPE_CUSTOM_LIST ? ThemeSmallPreviewView.TYPE_DEFAULT : ThemeSmallPreviewView.TYPE_GRID) {
            @Override public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
                super.onBindViewHolder(holder, position);
                ChatThemeBottomSheet.ChatThemeItem item = items.get(position);
                if (item instanceof LocalThemeItem) {
                    holder.itemView.setContentDescription(((LocalThemeItem) item).label);
                }
            }

            @Override public boolean isEnabled(RecyclerView.ViewHolder holder) {
                return true;
            }
        };
        recyclerView = new RecyclerListView(getContext()) {
            @Override
            public Integer getSelectorColor(int position) {
                return 0;
            }
        };
        recyclerView.setAdapter(adapter);
        recyclerView.setSelectorDrawableColor(0);
        recyclerView.setClipChildren(false);
        recyclerView.setClipToPadding(false);
        recyclerView.setHasFixedSize(true);
        recyclerView.setItemAnimator(null);
        recyclerView.setNestedScrollingEnabled(false);
        updateLayoutManager();

        recyclerView.setFocusable(false);
        recyclerView.setPadding(AndroidUtilities.dp(12), 0, AndroidUtilities.dp(12), 0);
        recyclerView.setOnItemClickListener((view, position) -> {
            if (position < 0 || position >= adapter.getItemCount()) {
                return;
            }
            long request = ++selectionRequest;
            ChatThemeBottomSheet.ChatThemeItem chatTheme = adapter.items.get(position);
            if (chatTheme instanceof LocalThemeItem) {
                selectLocalTheme((LocalThemeItem) chatTheme, view, request);
                return;
            }
            Theme.ThemeInfo info = chatTheme.chatTheme.getThemeInfo(themeIndex);
            int accentId = -1;
            if (chatTheme.chatTheme.getEmoticonOrSlug().equals("\uD83C\uDFE0") || chatTheme.chatTheme.getEmoticonOrSlug().equals("\uD83C\uDFA8")) {
                accentId = chatTheme.chatTheme.getAccentId(themeIndex);
            }
            if (info == null) {
                TLRPC.TL_theme theme = chatTheme.chatTheme.getTlTheme(themeIndex);
                int settingsIndex = chatTheme.chatTheme.getSettingsIndex(themeIndex);
                if (theme == null || settingsIndex < 0 || settingsIndex >= theme.settings.size()) {
                    return;
                }
                TLRPC.ThemeSettings settings = theme.settings.get(settingsIndex);
                String key = Theme.getBaseThemeKey(settings);
                info = Theme.getTheme(key);

                if (info != null) {
                    Theme.ThemeAccent accent = info.accentsByThemeId.get(theme.id);
                    if (accent == null) {
                        accent = info.createNewAccent(theme, parentFragment.getCurrentAccount());
                    }
                    accentId = accent.id;
                    info.setCurrentAccentId(accentId);
                }
            }

            if (info == null) {
                return;
            }
            RustThemeController.clearCustomSchemeForStockTheme();
            Theme.switchThemeWithReveal(info, false, accentId, view);

            selectedPosition = position;
            for (int i = 0; i < adapter.items.size(); i++) {
                adapter.items.get(i).isSelected = i == selectedPosition;
            }
            adapter.setSelectedItem(selectedPosition);

            playEmoji(view);

            SharedPreferences.Editor editor = ApplicationLoader.applicationContext.getSharedPreferences("themeconfig", Activity.MODE_PRIVATE).edit();
            editor.putString(currentType == ThemeActivity.THEME_TYPE_NIGHT || info.isDark() ? "lastDarkTheme" : "lastDayTheme", info.getKey());
            editor.apply();
            Theme.turnOffAutoNight(parentFragment);
            notifyUpdated();
        });
        if (onOptions != null) {
            recyclerView.setOnItemLongClickListener((view, position) -> {
                if (position < 0 || position >= adapter.getItemCount()) return false;
                selectionRequest++;
                ChatThemeBottomSheet.ChatThemeItem item = adapter.items.get(position);
                if (!(item instanceof LocalThemeItem)) return false;
                LocalThemeItem local = (LocalThemeItem) item;
                if (local.presetId != null || !local.info.themeLoaded) return false;
                onOptions.run(local.info);
                return true;
            });
        }

        int listWidth = currentType == ThemeActivity.THEME_TYPE_BASIC || currentType == TYPE_CUSTOM_LIST
                ? LayoutHelper.MATCH_PARENT : LayoutHelper.WRAP_CONTENT;
        previewRow.addView(recyclerView, LayoutHelper.createFrame(listWidth, 104, Gravity.START, 0, 8, 0, 8));

        if (stockThemes != null) {
            accentsCell = new RustThemeAccentsCell(context, parentFragment, this::notifyUpdated);
            addView(accentsCell, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        } else {
            accentsCell = null;
        }

        if (currentType == ThemeActivity.THEME_TYPE_BASIC) {
            darkThemeDrawable = new RLottieDrawable(R.raw.sun_outline, AndroidUtilities.dp(28), AndroidUtilities.dp(28), true, null);
            darkThemeDrawable.setPlayInDirectionOfCustomEndFrame(true);
            darkThemeDrawable.beginApplyLayerColors();
            darkThemeDrawable.commitApplyLayerColors();

            dayNightCell = new TextCell(context);
            ThemeBind.selectorBackground(dayNightCell, Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector), Theme.RIPPLE_MASK_ALL), null, ThemeBind.of(Theme.key_listSelector));
            addView(dayNightCell, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

            dayNightCell.setOnClickListener(new OnClickListener() {
                @SuppressLint("NotifyDataSetChanged")
                @Override
                public void onClick(View view) {
                    if (DialogsActivity.switchingTheme) {
                        return;
                    }
                    selectionRequest++;
                    DialogsActivity.switchingTheme = true;
                    SharedPreferences preferences = ApplicationLoader.applicationContext.getSharedPreferences("themeconfig", Activity.MODE_PRIVATE);
                    String dayThemeName = preferences.getString("lastDayTheme", "Blue");
                    if (Theme.getTheme(dayThemeName) == null || Theme.getTheme(dayThemeName).isDark()) {
                        dayThemeName = "Blue";
                    }
                    String nightThemeName = preferences.getString("lastDarkTheme", "Dark Blue");
                    if (Theme.getTheme(nightThemeName) == null || !Theme.getTheme(nightThemeName).isDark()) {
                        nightThemeName = "Dark Blue";
                    }
                    Theme.ThemeInfo themeInfo = Theme.getActiveTheme();
                    if (dayThemeName.equals(nightThemeName)) {
                        if (themeInfo.isDark() || dayThemeName.equals("Dark Blue") || dayThemeName.equals("Night")) {
                            dayThemeName = "Blue";
                        } else {
                            nightThemeName = "Dark Blue";
                        }
                    }

                    boolean toDark;
                    if (toDark = !Theme.isCurrentThemeDark()) {
                        themeInfo = Theme.getTheme(nightThemeName);
                    } else {
                        themeInfo = Theme.getTheme(dayThemeName);
                    }

                    darkThemeDrawable.setCustomEndFrame(toDark ? darkThemeDrawable.getFramesCount() - 1 : 0);

                    dayNightCell.getImageView().playAnimation();
                    int[] pos = new int[2];
                    dayNightCell.getImageView().getLocationInWindow(pos);
                    pos[0] += dayNightCell.getImageView().getMeasuredWidth() / 2;
                    pos[1] += dayNightCell.getImageView().getMeasuredHeight() / 2 + AndroidUtilities.dp(3);

                    Runnable then = () -> {
                        updateDayNightMode();

                        // no color fade: during the reveal the icon is drawn in its old color on the old theme and in the new one below
                        int iconNewColor = Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4);
                        darkThemeDrawable.setColorFilter(new PorterDuffColorFilter(iconNewColor, PorterDuff.Mode.SRC_IN));

                        Theme.turnOffAutoNight(parentFragment);
                    };

                    RustThemeController.prepareForDayNightToggle();
                    NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.needSetDayNightTheme, themeInfo, false, pos, -1, toDark, dayNightCell.getImageView(), dayNightCell, then);
                }
            });

        }

        updateDayNightMode();
        updateColors();
        if (selectedPosition >= 0 && layoutManager != null) {
            layoutManager.scrollToPositionWithOffset(selectedPosition, AndroidUtilities.dp(16));
        }
    }

    public void reload(int revision) {
        selectionRequest++;
        themeListRevision = revision;
        updateDayNightMode();
    }

    private void notifyUpdated() {
        selectionRequest++;
        onUpdated.run();
    }

    public boolean isOverStrip(float y) {
        return (previewRow.isShown() && y >= previewRow.getTop() && y < previewRow.getBottom())
                || (accentsCell != null && accentsCell.isShown() && y >= accentsCell.getTop() && y < accentsCell.getBottom());
    }

    private void playEmoji(View view) {
        for (int i = 0; i < recyclerView.getChildCount(); i++) {
            ThemeSmallPreviewView child = (ThemeSmallPreviewView) recyclerView.getChildAt(i);
            if (child != view) child.cancelAnimation();
        }
        ((ThemeSmallPreviewView) view).playEmojiAnimation();
    }

    private void selectLocalTheme(LocalThemeItem item, View view, long request) {
        if (item.presetId != null) {
            playEmoji(view);
            if (!item.presetId.equals(RustThemeController.selectedPickerId())
                    || CherrygramAppearanceConfig.INSTANCE.getEffectiveCustomAccentArgb() != 0) {
                RustThemeController.applyColorScheme(item.presetId, parentFragment, view, true);
                updateDayNightMode();
                notifyUpdated();
            }
            return;
        }
        Theme.ThemeInfo info = item.info;
        if (!info.themeLoaded) {
            final BaseFragment requestedFragment = parentFragment;
            final int requestedAccount = parentFragment.getCurrentAccount();
            final int requestedRevision = themeListRevision;
            final Theme.ThemeInfo requestedActiveTheme = Theme.getActiveTheme();
            final WeakReference<DefaultThemesPreviewCell> owner = new WeakReference<>(this);
            RustThemePreview.load(info, () -> {
                DefaultThemesPreviewCell cell = owner.get();
                if (cell == null || !cell.isAttachedToWindow() || cell.selectionRequest != request || cell.parentFragment != requestedFragment
                        || cell.themeListRevision != requestedRevision || requestedFragment.getCurrentAccount() != requestedAccount
                        || Theme.getActiveTheme() != requestedActiveTheme || item.info != info
                        || !cell.adapter.items.contains(item) || !info.themeLoaded || !info.previewParsed) {
                    return;
                }
                Activity activity = requestedFragment.getParentActivity();
                if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                cell.applyLoadedLocalTheme(item, null);
            });
            return;
        }
        applyLoadedLocalTheme(item, view);
    }

    private void applyLoadedLocalTheme(LocalThemeItem item, View view) {
        Theme.ThemeInfo info = item.info;
        if (info.info != null && info.info.document == null) {
            parentFragment.presentFragment(new ThemeSetUrlActivity(info, null, true));
            return;
        }
        if (view != null) {
            playEmoji(view);
        }
        if (info == Theme.getActiveTheme() && !RustThemeController.hasCustomRustScheme()) return;
        EmojiThemes.saveCustomTheme(info, info.currentAccentId);
        SharedPreferences.Editor editor = ApplicationLoader.applicationContext.getSharedPreferences("themeconfig", Activity.MODE_PRIVATE).edit();
        editor.putString(info.isDark() ? "lastDarkTheme" : "lastDayTheme", info.getKey()).apply();
        RustThemeController.clearCustomSchemeForStockTheme();
        Theme.switchThemeWithReveal(info, false, -1, view);
        Theme.turnOffAutoNight(parentFragment);
        notifyUpdated();
    }


    // All items in the appearance picker use Telegram's ThemeSmallPreviewView.
    public static final class LocalThemeItem extends ChatThemeBottomSheet.ChatThemeItem {
        public final String presetId;
        public final String label;
        final Theme.ThemeInfo info;
        final int accentId;

        LocalThemeItem(int account, Theme.ThemeInfo info, PickerPresetItem preset, String emoji) {
            this(info, preset, createPreview(account, info, preset, emoji));
        }

        private LocalThemeItem(Theme.ThemeInfo info, PickerPresetItem preset, EmojiThemes preview) {
            super(preview);
            this.info = info;
            this.presetId = preset == null ? null : preset.getId();
            this.label = preset == null ? info.getName() : preset.getName();
            this.accentId = preview.getAccentId(0);
        }

        private static EmojiThemes createPreview(int account, Theme.ThemeInfo info, PickerPresetItem preset, String emoji) {
            EmojiThemes preview = new EmojiThemes(account);
            preview.emoji = emoji;
            preview.key = ThemeKey.ofEmoticon(emoji);
            preview.chatTheme = TLRPC.ChatTheme.ofEmoticon(emoji);
            EmojiThemes.ThemeItem item = new EmojiThemes.ThemeItem();
            item.themeInfo = info;
            item.accentId = info.currentAccentId;
            item.inBubbleColor = info.getPreviewInColor();
            item.outBubbleColor = info.getPreviewOutColor();
            item.outLineColor = preset == null
                    ? Theme.getColor(Theme.key_featuredStickers_addButton) : preset.getAccentArgb();
            item.patternBgColor = info.getPreviewBackgroundColor();
            item.patternBgGradientColor1 = info.previewBackgroundGradientColor1;
            item.patternBgGradientColor2 = info.previewBackgroundGradientColor2;
            item.patternBgGradientColor3 = info.previewBackgroundGradientColor3;
            item.patternBgRotation = info.previewBackgroundGradientRotation;
            // This card displays the selected local variant for every native preview index.
            for (int i = 0; i < 4; i++) preview.items.add(item);
            return preview;
        }
    }

    private static final class PalettePreview extends Theme.ThemeInfo {
        PalettePreview(PickerPresetItem preset) {
            name = preset.getName();
            previewParsed = true;
            setPreviewBackgroundColor(preset.getCanvasArgb());
            setPreviewInColor(preset.getBubbleInArgb());
            setPreviewOutColor(preset.getBubbleOutArgb());
            previewBackgroundGradientColor1 = preset.getWallpaperGradient1();
            previewBackgroundGradientColor2 = preset.getWallpaperGradient2();
            previewBackgroundGradientColor3 = preset.getWallpaperGradient3();
            Theme.fillPaletteWallpaper(this, preset.getUseBaseWallpaper(), preset.getDark());
        }
    }

    private static final String HOME_EMOJI = "🏠";

    private static String stockEmoji(Theme.ThemeInfo theme) {
        switch (theme.getKey()) {
            case "Blue": return HOME_EMOJI;
            case "Day": return "☀️";
            case "Arctic Blue": return "❄️";
            case "Monet Light": return "🌸";
            case "Night": return "🌙";
            case "Dark Blue": return "🌃";
            case "AMOLED": return "🌑";
            case "Monet Dark": return "🔮";
            case "Monet AMOLED": return "🖤";
            default: return theme.isDark() ? "🌙" : "🎨";
        }
    }

    private static String presetEmoji(PickerPresetItem preset) {
        if (preset == null) return "🎨";
        String id = preset.getId().toLowerCase(java.util.Locale.US);
        if ("auto".equals(id)) return "✨";
        int accent = preset.getAccentArgb();
        float[] hsv = new float[3];
        android.graphics.Color.colorToHSV(accent, hsv);
        float hue = hsv[0];
        if (preset.getDark()) {
            if (hsv[1] < 0.15f) return "🌑";
            if (hue < 25 || hue >= 340) return "🔥";
            if (hue < 55) return "🧡";
            if (hue < 80) return "⭐";
            if (hue < 165) return "🌲";
            if (hue < 215) return "🌊";
            if (hue < 265) return "🌃";
            if (hue < 310) return "🔮";
            return "🍇";
        } else {
            if (hsv[1] < 0.15f) return "☁️";
            if (hue < 25 || hue >= 340) return "🍓";
            if (hue < 55) return "🍊";
            if (hue < 80) return "🌻";
            if (hue < 165) return "🍃";
            if (hue < 215) return "💎";
            if (hue < 265) return "🦋";
            if (hue < 310) return "💜";
            return "🌸";
        }
    }

    private boolean refreshUnifiedPreviews(int account, List<ChatThemeBottomSheet.ChatThemeItem> cloud) {
        final Theme.ThemeInfo active = Theme.getActiveTheme();
        final boolean dark = Theme.isCurrentThemeDark();
        final int style = InterfaceStyle.current();
        final boolean stockChanged = builtRevision != themeListRevision || !builtStock.equals(stockThemes)
                || !builtImported.equals(importedThemes) || builtStockChangedAccent();
        final boolean palettesChanged = stockChanged || paletteBase != active || paletteDark != dark
                || paletteAccent != active.currentAccentId || paletteWallpaper != active.overrideWallpaper
                || paletteStyle != style;
        boolean cloudChanged = cloud.size() != builtCloud.size();
        for (int i = 0; !cloudChanged && i < cloud.size(); i++) {
            cloudChanged = cloud.get(i).chatTheme != builtCloud.get(i).chatTheme;
        }
        if (!palettesChanged && !cloudChanged) return false;
        if (stockChanged) {
            builtStock = new ArrayList<>(stockThemes);
            builtImported = new ArrayList<>(importedThemes);
            builtRevision = themeListRevision;
            stockItems = new ArrayList<>(builtStock.size() + builtImported.size());
            for (Theme.ThemeInfo info : builtStock) stockItems.add(new LocalThemeItem(account, info, null, stockEmoji(info)));
            for (Theme.ThemeInfo info : builtImported) stockItems.add(new LocalThemeItem(account, info, null, stockEmoji(info)));
            prepareStockColors(account, stockItems);
        }
        if (palettesChanged) {
            paletteBase = active;
            paletteDark = dark;
            paletteAccent = active.currentAccentId;
            paletteWallpaper = active.overrideWallpaper;
            paletteStyle = style;
            List<PickerPresetItem> presets = new ArrayList<>();
            presets.add(RustThemeController.getAutoPickerItem());
            presets.addAll(RustThemeController.getPickerPresetItems());
            accentsCell.setPresets(presets);
            paletteItems = new ArrayList<>(presets.size());
            for (PickerPresetItem preset : presets) {
                paletteItems.add(new LocalThemeItem(account, new PalettePreview(preset), preset, presetEmoji(preset)));
            }
        }
        if (cloudChanged) {
            builtCloud = new ArrayList<>(cloud.size());
            for (ChatThemeBottomSheet.ChatThemeItem item : cloud) {
                builtCloud.add(new ChatThemeBottomSheet.ChatThemeItem(item.chatTheme));
            }
        }
        // Group themes cleanly: light stock & presets first, then dark stock & presets, then cloud & imported.
        List<ChatThemeBottomSheet.ChatThemeItem> lightStock = new ArrayList<>();
        List<ChatThemeBottomSheet.ChatThemeItem> darkStock = new ArrayList<>();
        for (int i = 0; i < builtStock.size(); i++) {
            LocalThemeItem item = stockItems.get(i);
            if (item.info.isDark()) darkStock.add(item); else lightStock.add(item);
        }
        List<ChatThemeBottomSheet.ChatThemeItem> lightPresets = new ArrayList<>();
        List<ChatThemeBottomSheet.ChatThemeItem> darkPresets = new ArrayList<>();
        for (LocalThemeItem item : paletteItems) {
            if (item.info.isDark()) darkPresets.add(item); else lightPresets.add(item);
        }
        List<ChatThemeBottomSheet.ChatThemeItem> items = new ArrayList<>(stockItems.size() + paletteItems.size() + builtCloud.size());
        items.addAll(lightStock);
        items.addAll(lightPresets);
        items.addAll(darkStock);
        items.addAll(darkPresets);
        for (ChatThemeBottomSheet.ChatThemeItem item : builtCloud) {
            if (!HOME_EMOJI.equals(item.chatTheme.getEmoticon())) items.add(item);
        }
        items.addAll(stockItems.subList(builtStock.size(), stockItems.size()));
        adapter.setItems(items);
        previewRow.setVisibility(items.isEmpty() ? GONE : VISIBLE);
        return true;
    }

    private boolean builtStockChangedAccent() {
        for (LocalThemeItem item : stockItems) {
            if (item.accentId != item.info.currentAccentId) return true;
        }
        return false;
    }

    private void prepareStockColors(int account, List<LocalThemeItem> items) {
        ChatThemeController.chatThemeQueue.postRunnable(() -> {
            ArrayList<LocalThemeItem> resolved = new ArrayList<>(items.size());
            for (LocalThemeItem item : items) {
                if (item.info.pathToFile != null) {
                    // File previews are parsed only for cards that come into view.
                    resolved.add(item);
                    continue;
                }
                try {
                    LocalThemeItem preview = new LocalThemeItem(account, item.info, null, item.chatTheme.getEmoticon());
                    preview.chatTheme.loadPreviewColors(account);
                    resolved.add(preview);
                } catch (Exception e) {
                    FileLog.e(e);
                    resolved.add(item);
                }
            }
            AndroidUtilities.runOnUIThread(() -> {
                if (stockItems != items || parentFragment.isFinished || parentFragment.getCurrentAccount() != account
                        || builtStockChangedAccent()) return;
                stockItems = resolved;
                for (int i = 0; i < items.size(); i++) {
                    if (items.get(i) == resolved.get(i)) continue;
                    int position = adapter.items.indexOf(items.get(i));
                    if (position < 0) continue;
                    LocalThemeItem replacement = resolved.get(i);
                    replacement.isSelected = position == selectedPosition;
                    replacement.themeIndex = themeIndex;
                    adapter.items.set(position, replacement);
                    adapter.notifyItemChanged(position);
                }
            });
        });
    }

    private EmojiThemes customPreview;
    private boolean customLoaded;
    private int previewsAccent;

    // Keep selection, the day/night index and drawables local to this RecyclerView.
    private boolean refreshPreviews() {
        final int account = parentFragment.getCurrentAccount();
        List<ChatThemeBottomSheet.ChatThemeItem> source = MediaDataController.getInstance(account).defaultEmojiThemes;
        if (stockThemes != null) return refreshUnifiedPreviews(account, source);
        previewRow.setVisibility(source.isEmpty() ? GONE : VISIBLE);
        boolean changed = source.size() != adapter.getItemCount() - (customLoaded ? 1 : 0);
        for (int i = 0; !changed && i < source.size(); i++) {
            changed = source.get(i).chatTheme != adapter.items.get(i).chatTheme;
        }
        EmojiThemes custom = null;
        if (currentType == ThemeActivity.THEME_TYPE_BASIC && !source.isEmpty()) {
            if (changed || customPreview == null || previewsTheme != Theme.getActiveTheme() || previewsAccent != Theme.getActiveTheme().currentAccentId) {
                custom = EmojiThemes.createPreviewCustom(account);
                changed |= customPreview == null || custom.getThemeInfo(0) != customPreview.getThemeInfo(0)
                        || custom.getThemeInfo(2) != customPreview.getThemeInfo(2)
                        || custom.getAccentId(0) != customPreview.getAccentId(0)
                        || custom.getAccentId(2) != customPreview.getAccentId(2);
            }
        }
        if (!changed) {
            return false;
        }
        customPreview = custom;
        customLoaded = false;
        ArrayList<ChatThemeBottomSheet.ChatThemeItem> themes = new ArrayList<>(source.size() + 1);
        for (ChatThemeBottomSheet.ChatThemeItem original : source) {
            themes.add(new ChatThemeBottomSheet.ChatThemeItem(original.chatTheme));
        }
        adapter.setItems(themes);
        if (custom != null) {
            loadCustomPreview(account, custom, themes);
        }
        return true;
    }

    private void loadCustomPreview(int account, EmojiThemes custom, ArrayList<ChatThemeBottomSheet.ChatThemeItem> themes) {
        // Custom day/night themes may both require parsing a local .attheme file.
        ChatThemeController.chatThemeQueue.postRunnable(() -> {
            try {
                custom.loadPreviewColors(account);
            } catch (Exception e) {
                FileLog.e(e);
                AndroidUtilities.runOnUIThread(() -> {
                    if (customPreview == custom) {
                        customPreview = null;
                    }
                });
                return;
            }
            AndroidUtilities.runOnUIThread(() -> {
                if (customPreview != custom || parentFragment.isFinished || parentFragment.getCurrentAccount() != account || adapter.items != themes) {
                    return;
                }
                ChatThemeBottomSheet.ChatThemeItem item = new ChatThemeBottomSheet.ChatThemeItem(custom);
                item.themeIndex = themeIndex;
                customLoaded = true;
                themes.add(item);
                adapter.notifyItemInserted(themes.size() - 1);
                updateSelectedPosition();
                if (selectedPosition == themes.size() - 1 && layoutManager != null) {
                    layoutManager.scrollToPositionWithOffset(selectedPosition, AndroidUtilities.dp(16));
                }
            });
        });
    }

    public void updateLayoutManager() {
        final boolean isPortrait = AndroidUtilities.displaySize.y > AndroidUtilities.displaySize.x;
        if (wasPortrait != null && wasPortrait == isPortrait) {
            return;
        }
        if (currentType == ThemeActivity.THEME_TYPE_BASIC || currentType == TYPE_CUSTOM_LIST) {
            if (layoutManager == null) {
                recyclerView.setLayoutManager(layoutManager = new LinearLayoutManager(getContext(), LinearLayoutManager.HORIZONTAL, false));
            }
        } else {
            int spanCount = isPortrait ? 3 : 9;
            if (layoutManager instanceof GridLayoutManager) {
                ((GridLayoutManager) layoutManager).setSpanCount(spanCount);
            } else {
                recyclerView.setHasFixedSize(false);
                GridLayoutManager gridLayoutManager = new GridLayoutManager(getContext(), spanCount);
                gridLayoutManager.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
                    @Override
                    public int getSpanSize(int position) {
                        return 1;
                    }
                });
                recyclerView.setLayoutManager(layoutManager = gridLayoutManager);
            }
        }
        wasPortrait = isPortrait;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        updateLayoutManager();
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    // the app theme the previews were last switched for (see updateColors)
    private Theme.ThemeInfo previewsTheme;
    private boolean previewsDay;

    public void updateDayNightMode() {
        final boolean changed = refreshPreviews();
        final boolean changedMode = previewsTheme == null || previewsDay != Theme.isCurrentThemeDay();
        final int oldIndex = themeIndex;
        previewsTheme = Theme.getActiveTheme();
        previewsAccent = previewsTheme.currentAccentId;
        previewsDay = Theme.isCurrentThemeDay();
        if (currentType == ThemeActivity.THEME_TYPE_BASIC || currentType == TYPE_CUSTOM_LIST) {
            themeIndex = !Theme.isCurrentThemeDay() ? 2 : 0;
        } else {
            if (Theme.getActiveTheme().getKey().equals("Blue")) {
                themeIndex = 0;
            } else if (Theme.getActiveTheme().getKey().equals("Day")) {
                themeIndex = 1;
            } else if (Theme.getActiveTheme().getKey().equals("Night")) {
                themeIndex = 2;
            } else if (Theme.getActiveTheme().getKey().equals("Dark Blue")) {
                themeIndex = 3;
            } else {
                if (Theme.isCurrentThemeDay() && (themeIndex == 2 || themeIndex == 3)) {
                    themeIndex = 0;
                }
                if (!Theme.isCurrentThemeDay() && (themeIndex == 0 || themeIndex == 1)) {
                    themeIndex = 2;
                }
            }

        }
        if (changedMode && dayNightCell != null) {
            if (!darkThemeDrawable.isRunning()) {
                darkThemeDrawable.setCurrentFrame(previewsDay ? 0 : darkThemeDrawable.getFramesCount() - 1);
            }
            dayNightCell.setTextAndIcon(LocaleController.getString(previewsDay ? R.string.SettingsSwitchToNightMode : R.string.SettingsSwitchToDayMode), darkThemeDrawable, true);
            dayNightCell.imageLeft += 2;
        }
        if (adapter.items != null && (changed || oldIndex != themeIndex)) {
            for (int i = 0; i < adapter.items.size(); i++) {
                adapter.items.get(i).themeIndex = themeIndex;
            }
            if (!changed) {
                adapter.notifyItemRangeChanged(0, adapter.items.size());
            }
        }
        updateSelectedPosition();
        if (accentsCell != null) accentsCell.updateAccents(false);
    }

    private void updateSelectedPosition() {
        if (adapter.items == null) {
            return;
        }
        selectedPosition = -1;
        boolean rustPalette = currentType == ThemeActivity.THEME_TYPE_BASIC && RustThemeController.hasCustomRustScheme();
        int localFallback = -1;
        final String presetId = rustPalette ? RustThemeController.selectedPickerId() : null;
        final Theme.ThemeInfo active = Theme.getActiveTheme();
        for (int i = 0; i < adapter.items.size(); i++) {
            ChatThemeBottomSheet.ChatThemeItem item = adapter.items.get(i);
            if (item instanceof LocalThemeItem) {
                LocalThemeItem local = (LocalThemeItem) item;
                if (rustPalette && presetId.equals(local.presetId)) {
                    selectedPosition = i;
                    break;
                }
                if (!rustPalette && local.presetId == null && local.info == active) localFallback = i;
                continue;
            }
            if (rustPalette) continue;
            TLRPC.TL_theme theme = item.chatTheme.getTlTheme(themeIndex);
            Theme.ThemeInfo themeInfo = adapter.items.get(i).chatTheme.getThemeInfo(themeIndex);
            if (theme != null) {
                int settingsIndex = adapter.items.get(i).chatTheme.getSettingsIndex(themeIndex);
                if (settingsIndex < 0 || settingsIndex >= theme.settings.size()) {
                    continue;
                }
                String key = Theme.getBaseThemeKey(theme.settings.get(settingsIndex));
                if (Theme.getActiveTheme().getKey().equals(key)) {
                    if (Theme.getActiveTheme().accentsByThemeId == null) {
                        selectedPosition = i;
                        break;
                    } else {
                        Theme.ThemeAccent accent = Theme.getActiveTheme().accentsByThemeId.get(theme.id);
                        if (accent != null && accent.id == Theme.getActiveTheme().currentAccentId) {
                            selectedPosition = i;
                            break;
                        }
                    }
                }
            } else if (themeInfo != null) {
                String key = themeInfo.getKey();
                if (Theme.getActiveTheme().getKey().equals(key) && adapter.items.get(i).chatTheme.getAccentId(themeIndex) == Theme.getActiveTheme().currentAccentId) {
                    selectedPosition = i;
                    break;
                }
            }
        }
        if (selectedPosition == -1 && localFallback >= 0) selectedPosition = localFallback;
        if (selectedPosition == -1 && !rustPalette && customLoaded) {
            selectedPosition = adapter.items.size() - 1;
        }
        for (int i = 0; i < adapter.items.size(); i++) {
            adapter.items.get(i).isSelected = i == selectedPosition;
        }
        adapter.setSelectedItem(selectedPosition);
    }

    public void selectTheme(Theme.ThemeInfo themeInfo) {
        if (themeInfo.info != null) {
            if (!themeInfo.themeLoaded) {
                return;
            }
        }
        if (currentType != ThemeActivity.THEME_TYPE_OTHER) {
            SharedPreferences.Editor editor = ApplicationLoader.applicationContext.getSharedPreferences("themeconfig", Activity.MODE_PRIVATE).edit();
            editor.putString(currentType == ThemeActivity.THEME_TYPE_NIGHT || themeInfo.isDark() ? "lastDarkTheme" : "lastDayTheme", themeInfo.getKey());
            editor.apply();
        }
        if (currentType == ThemeActivity.THEME_TYPE_NIGHT) {
            if (themeInfo == Theme.getCurrentNightTheme()) {
                return;
            }
            Theme.setCurrentNightTheme(themeInfo);
        } else {
            if (themeInfo == Theme.getActiveTheme() && !RustThemeController.hasCustomRustScheme()) {
                return;
            }
            RustThemeController.clearCustomSchemeForStockTheme();
            Theme.switchThemeWithReveal(themeInfo, false, -1, null);
        }
    }

    /** also called on every theme update (Theme.Colorable) */
    @Override
    public void updateColors() {
        if (adapter != null && previewsTheme != null && (previewsTheme != Theme.getActiveTheme() || previewsAccent != Theme.getActiveTheme().currentAccentId || previewsDay != Theme.isCurrentThemeDay())) {
            // switched by anything but this cell's own button (other switches, automatic night mode): previews follow
            updateDayNightMode();
        }
        if (currentType == ThemeActivity.THEME_TYPE_BASIC || currentType == TYPE_CUSTOM_LIST) {
            if (darkThemeDrawable != null) {
                darkThemeDrawable.setColorFilter(new PorterDuffColorFilter(Theme.getColor(Theme.key_windowBackgroundWhiteBlueText4), PorterDuff.Mode.SRC_IN));
            }
            if (dayNightCell != null) {
                Theme.setSelectorDrawableColor(dayNightCell.getBackground(), Theme.getColor(Theme.key_listSelector), true);
                dayNightCell.setColors(-1, Theme.key_windowBackgroundWhiteBlueText4);
            }
        }
    }

    @Override
    public void setBackgroundColor(int color) {
        super.setBackgroundColor(color);
        updateColors();
    }
}
