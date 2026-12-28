/**
 * This is the source code of Cherrygram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright github.com/arsLan4k1390, 2022-2026.
 *
 * Licensed under the GNU GPL v. 3 or later, with the additional terms
 * in ADDITIONAL_TERMS.md at the root of the repository.
 *
 * Modified for RustGram: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.preferences;

import android.graphics.Color;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenuItem;
import org.telegram.ui.ActionBar.INavigationLayout;
import org.telegram.ui.ActionBar.SimpleActionBar;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.ActionBar.ThemeDescription;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.SimpleThemeDescription;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;
import org.telegram.ui.Components.UniversalRecyclerView;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Locale;

import me.s0nd3r.rustgram.design.InterfaceStyle;
import me.s0nd3r.rustgram.design.PreferenceAppBar;
import me.s0nd3r.rustgram.design.ProfileSurface;
import uz.unnarsx.cherrygram.core.CherrygramLogger;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.core.ui.CGBulletinCreator;

public class BaseCGPreferencesEntry extends UniversalFragment {

    protected FrameLayout contentView;
    protected UniversalRecyclerView listView;
    protected LinearLayoutManager layoutManager;
    protected Theme.ResourcesProvider resourcesProvider;
    protected View actionBarFadeView;
    protected FrameLayout actionBarContainer;
    protected ActionBarMenuItem searchItem;
    private int lastThemeGeneration = -1;
    private boolean materialPreferenceBar;

    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    public View createView(Context context) {
        materialPreferenceBar = false;
        lastThemeGeneration = ThemeBind.generation();
        contentView = new FrameLayout(context) {
            private int lastScrollOffset = Integer.MIN_VALUE;
            private float lastToolbarBottom = Float.NaN;

            @Override
            protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
                final View header = getHeader();
                if (child == listView && needActionBarPadding() && !InterfaceStyle.isModern()
                        && header != null && header.getVisibility() == View.VISIBLE && header.getHeight() > 0) {
                    // Clip only the sharp on-screen rows. Telegram captures the list directly,
                    // outside this parent, so the glass still receives the full overscan.
                    final float toolbarBottom = (float) Math.floor(header.getY() + header.getHeight()
                            - (simpleActionBar != null ? simpleActionBar.getExtraHeight() : 0));
                    if (toolbarBottom > 0f) {
                        final int saveCount = canvas.save();
                        try {
                            canvas.clipRect(0, toolbarBottom, getWidth(), getHeight());
                            return super.drawChild(canvas, child, drawingTime);
                        } finally {
                            canvas.restoreToCount(saveCount);
                        }
                    }
                }
                return super.drawChild(canvas, child, drawingTime);
            }

            @Override
            protected void dispatchDraw(Canvas canvas) {
                final View header = getHeader();
                final float toolbarBottom = header != null
                        ? header.getY() + header.getHeight() - (simpleActionBar != null ? simpleActionBar.getExtraHeight() : 0)
                        : 0f;
                final int currentScroll = listView != null ? listView.computeVerticalScrollOffset() : 0;
                final boolean changed = Float.isNaN(lastToolbarBottom)
                        || Math.abs(toolbarBottom - lastToolbarBottom) > 0.25f
                        || currentScroll != lastScrollOffset;
                lastToolbarBottom = toolbarBottom;
                lastScrollOffset = currentScroll;
                // Refresh glass before drawing children to eliminate the 1-frame stale strip on fast fling.
                if (changed) {
                    glassEngine.invalidate();
                }
                super.dispatchDraw(canvas);
                final int navBottom = Math.max(mSystemInsets.bottom, AndroidUtilities.navigationBarHeight);
                if (navBottom > 0) {
                    AndroidUtilities.drawNavigationBarProtection(canvas, this, getThemedColor(Theme.key_windowBackgroundGray), navBottom);
                }
            }
        };
        ThemeBind.backgroundColor(contentView, Theme.key_windowBackgroundGray);

        listView = new UniversalRecyclerView(this, this::fillItems, this::onClick, (item, view, position, x, y) -> handleItemLongClick(listView, item, view, position, x, y));
        listView.setCaptureSectionsDecoratorAllowed(true);
        listView.adapter.setApplyBackground(false);
        listView.adapter.stylePreferences = true;
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        listView.setClipToPadding(false);
        me.s0nd3r.rustgram.core.RustFontController.attachFontListener(listView);
        listView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                updateActionBarVisible();
                if (dy != 0 || dx != 0) {
                    glassEngine.invalidate();
                }
            }
        });
        contentView.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.FILL));

        actionBarFadeView = new View(context);
        contentView.addView(actionBarFadeView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 0, Gravity.TOP));

        actionBarContainer = new FrameLayout(context);
        final View header = getHeader();
        actionBarContainer.addView(header, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.FILL_HORIZONTAL | Gravity.BOTTOM));
        contentView.addView(actionBarContainer, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.FILL_HORIZONTAL | Gravity.TOP));

        getBaseSimpleGlass().setViews(contentView, listView, simpleActionBar, getResourceProvider());
        getBaseSimpleGlass().setCapture((canvas, position) ->
                org.telegram.ui.Components.blur3.utils.Blur3Utils.captureRelativeParent(listView, canvas, position, listView, contentView)
        );
        if (simpleActionBar != null) {
            simpleActionBar.setBackground(null);
        }

        updateActionBarFadeHeight(Math.max(mSystemInsets.top, AndroidUtilities.statusBarHeight));
        updateActionBarVisible(true, false);

        fragmentView = contentView;
        InterfaceStyle.observe(contentView, () -> {
            if (listView.adapter != null) {
                listView.adapter.notifyDataSetChanged();
            }
            updateBarSurface();
        });
        ViewCompat.setOnApplyWindowInsetsListener(fragmentView, this::onInsetsInternal);
        glassEngine.invalidate();
        return contentView;
    }

    @Override
    protected void onViewCreated(View view) {
        super.onViewCreated(view);
        // BaseFragmentSimpleGlass has now moved the header into the root and added its bottom gap.
        if (view == contentView && needActionBarPadding() && searchItem == null && actionBarContainer.getChildCount() == 0) {
            boolean standardList = listView != null && listView.getParent() == contentView && listView.getVisibility() == View.VISIBLE;
            PreferenceAppBar.bind(contentView, getHeader(), standardList, material -> {
                if (material == materialPreferenceBar) return;
                materialPreferenceBar = material;
                int safeTop = Math.max(mSystemInsets.top, AndroidUtilities.statusBarHeight);
                updateActionBarFadeHeight(safeTop);
                listView.setPadding(listView.getPaddingLeft(), preferencePaddingTop(safeTop),
                        listView.getPaddingRight(), listView.getPaddingBottom());
            });
        }
    }

    protected boolean handleItemLongClick(UniversalRecyclerView list, UItem item, View view, int position, float x, float y) {
        if (onLongClick(item, view, position, x, y)) {
            return true;
        }
        var slug = item.slug;
        var key = getKey();
        if (key != null && item.enabled && !TextUtils.isEmpty(slug)) {
            Runnable copyLink = () -> {
                if (isDeepLinkSectionSlug(slug)) {
                    AndroidUtilities.addToClipboard(String.format(Locale.getDefault(), "https://%s/cgSettings/%s", getMessagesController().linkPrefix, slug));
                } else {
                    AndroidUtilities.addToClipboard(String.format(Locale.getDefault(), "https://%s/cgSettings/%s?r=%s", getMessagesController().linkPrefix, key, slug));
                }
                BulletinFactory.of(this).createCopyLinkBulletin().show();
            };
            ItemOptions.makeOptions(this, view)
                    .setScrimViewBackground(list.getClipBackground(view))
                    .add(R.drawable.msg_copy, getString(R.string.CopyLink), copyLink)
                    .setMinWidth(190)
                    .show();
            return true;
        }
        return false;
    }

    protected boolean isSearchFieldVisible() {
        if (simpleActionBar != null && simpleActionBar.isSearchFieldVisible()) {
            return true;
        }
        return searchItem != null && searchItem.isSearchFieldVisible2();
    }

    @Override
    public boolean onBackPressed(boolean invoked) {
        if (simpleActionBar != null && simpleActionBar.hasBackAction()) {
            if (invoked) simpleActionBar.onBackPressed();
            return false;
        }
        if (isSearchFieldVisible()) {
            if (invoked) {
                if (simpleActionBar != null) {
                    simpleActionBar.closeSearchField();
                } else if (actionBar != null) {
                    actionBar.closeSearchField();
                }
            }
            return false;
        }
        return super.onBackPressed(invoked);
    }

    private boolean actionBarVisible;
    private ValueAnimator actionBarVisibleAnimator;

    protected void updateActionBarVisible() {
        updateActionBarVisible(false, true);
    }

    private void updateActionBarVisible(boolean force, boolean animated) {
        final boolean visible;
        if (isSearchFieldVisible()) {
            visible = true;
        } else if (listView.getChildCount() > 0) {
            var firstChild = listView.getChildAt(0);
            visible = needActionBarPadding() ? listView.canScrollVertically(-1) : (
                    listView.getChildAdapterPosition(firstChild) > 0 ||
                    firstChild.getY() + firstChild.getHeight() < getHeader().getHeight()
            );
        } else {
            visible = false;
        }
        if (actionBarVisible == visible && !force) return;

        actionBarVisible = visible;
        if (actionBarVisibleAnimator != null) {
            actionBarVisibleAnimator.cancel();
            actionBarVisibleAnimator = null;
        }
        if (!animated) {
            setActionBarVisibilityFactor(visible ? 1.0f : 0.0f);
        } else {
            actionBarVisibleAnimator = ValueAnimator.ofFloat(barFactor, visible ? 1.0f : 0.0f);
            actionBarVisibleAnimator.addUpdateListener(a -> setActionBarVisibilityFactor((float) a.getAnimatedValue()));
            actionBarVisibleAnimator.setInterpolator(CubicBezierInterpolator.EASE_OUT_QUINT);
            actionBarVisibleAnimator.setDuration(420);
            actionBarVisibleAnimator.start();
        }
    }

    private float barFactor;
    private int barSurface, scrolledSurface;

    private void updateBarSurface() {
        // The glass layout moves the header out of actionBarContainer. Keep the backdrop
        // beneath both the native search/menu and the replacement Compose title.
        actionBarFadeView.setVisibility(View.VISIBLE);
        actionBarContainer.setBackgroundColor(Color.TRANSPARENT);
        if (InterfaceStyle.isMaterial()) {
            barSurface = getThemedColor(Theme.key_windowBackgroundGray);
            scrolledSurface = ProfileSurface.materialContainer();
        } else if (!Theme.isAnimatingColor() || actionBarFadeView.getBackground() == null) {
            actionBarFadeView.setBackground(getBaseSimpleGlass().createActionBarFadeDrawable(actionBarFadeView));
        }
        setActionBarVisibilityFactor(barFactor);
    }

    private android.graphics.drawable.GradientDrawable materialBarBg;
    private void applyMaterialBarColor(int color) {
        if (materialBarBg == null) {
            float r = dp(22);
            materialBarBg = new android.graphics.drawable.GradientDrawable();
            materialBarBg.setCornerRadii(new float[]{0f, 0f, 0f, 0f, r, r, r, r});
        }
        materialBarBg.setColor(color);
        if (actionBarFadeView.getBackground() != materialBarBg) {
            actionBarFadeView.setBackground(materialBarBg);
        }
    }

    private void setActionBarVisibilityFactor(float factor) {
        barFactor = factor;
        if (!needActionBarPadding()) {
            if (simpleActionBar != null) {
                simpleActionBar.setTitlesAlpha(factor);
            } else {
                actionBar.getTitlesContainer().setAlpha(factor);
            }
        }
        if (InterfaceStyle.isMaterial()) {
            applyMaterialBarColor(ColorUtils.blendARGB(barSurface, scrolledSurface, factor));
            actionBarFadeView.setAlpha(needActionBarPadding() ? 1f : factor);
        } else {
            actionBarFadeView.setAlpha(factor);
        }
    }

    private void updateActionBarFadeHeight(int safeTop) {
        if (actionBarFadeView == null) return;
        final int height = safeTop + currentPreferenceHeight() + (InterfaceStyle.isMaterial() ? 0 : dp(24));
        ViewGroup.LayoutParams params = actionBarFadeView.getLayoutParams();
        if (params.height != height) {
            params.height = height;
            actionBarFadeView.setLayoutParams(params);
        }
    }

    protected CharSequence getTitle() {
        return null;
    }

    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {

    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {

    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }

    @Override
    public void setParentLayout(INavigationLayout layout) {
        if (layout != null && layout.getLastFragment() != null) {
            resourcesProvider = layout.getLastFragment().getResourceProvider();
        }
        super.setParentLayout(layout);
    }

    @Override
    public Theme.ResourcesProvider getResourceProvider() {
        return resourcesProvider;
    }

    protected View getHeader() {
        return simpleActionBar != null ? simpleActionBar : actionBar;
    }

    @Override
    public SimpleActionBar createSimpleActionBar(Context context) {
        final SimpleActionBar simpleActionBar = super.createSimpleActionBar(context);
        simpleActionBar.setTitle(getTitle(), null, true);
        simpleActionBar.setBackButtonImage(R.drawable.ic_ab_back);
        simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });
        return simpleActionBar;
    }

    protected boolean needActionBarPadding() {
        return true;
    }

    /** Bulletins start */
    protected void showRestartBulletin() {
        CGBulletinCreator.INSTANCE.createRestartBulletin(this);
    }

    protected void showDonateBulletin() {
        CGBulletinCreator.INSTANCE.createRequireDonateBulletin(this);
    }

    protected void showSuccessBulletin() {
        CGBulletinCreator.INSTANCE.createDebugSuccessBulletin(this);
    }
    /** Bulletins finish */

    protected void updateRows(boolean animated) {
        if (listView != null && listView.adapter != null) listView.adapter.update(animated);
    }

    protected String getKey() {
        return null;
    }

    public void scrollToRow(String key, Runnable unknown) {
        if (listView == null) return;
        var position = listView.findPositionByItemSlug(key);
        if (position != -1) {
            listView.highlightRow(() -> {
                var layoutManager = (LinearLayoutManager) listView.getLayoutManager();
                var offset = AndroidUtilities.displaySize.y / 2;
                layoutManager.scrollToPositionWithOffset(position, offset);
                return position;
            });
        } else {
            if (unknown != null) unknown.run();
        }
    }

    private static boolean isDeepLinkSectionSlug(String slug) {
        if (TextUtils.isEmpty(slug)) {
            return false;
        }

        try {
            for (var field : DeeplinkHelper.DeepLinksRepo.class.getDeclaredFields()) {
                if (field.getType() != String.class) {
                    continue;
                }

                if (!Modifier.isStatic(field.getModifiers())) {
                    continue;
                }

                Object value = field.get(null);

                if (slug.equals(value)) {
                    CherrygramLogger.d(() ->
                            "DeepLink match: slug=" + slug + ", field=" + field.getName()
                    );
                    return true;
                }
            }
        } catch (IllegalAccessException e) {
            CherrygramLogger.e(e);
        }

        CherrygramLogger.d(() -> "DeepLink NO match: slug=" + slug);
        return false;
    }

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    private int currentPreferenceHeight() {
        return materialPreferenceBar ? dp(64) : ActionBar.getCurrentActionBarHeight();
    }

    private int preferencePaddingTop(int safeTop) {
        // BaseFragment applies a negative margin to capture the area above the list.
        // Recompute from that margin on every inset/style change, never from old padding.
        int overscan = -((ViewGroup.MarginLayoutParams) listView.getLayoutParams()).topMargin;
        return overscan + (materialPreferenceBar ? safeTop : mSystemInsets.top) + currentPreferenceHeight();
    }

    @Override
    public void onInsets(int left, int top, int right, int bottom) {
        final int safeTop = Math.max(top, AndroidUtilities.statusBarHeight);
        final int safeBottom = Math.max(bottom, AndroidUtilities.navigationBarHeight) + dp(12);

        if (listView != null) {
            final int padTop = !needActionBarPadding() ? safeTop + dp(16) :
                    materialPreferenceBar ? preferencePaddingTop(safeTop) : listView.getPaddingTop();
            listView.setPadding(listView.getPaddingLeft(), padTop, listView.getPaddingRight(), safeBottom);
        }
        updateActionBarFadeHeight(safeTop);
        super.onInsets(left, safeTop, right, bottom);
    }

    @Override
    protected boolean useFadeDrawableForActionBar() {
        return false;
    }

    @Override
    public void onResume() {
        super.onResume();
        int currentGen = ThemeBind.generation();
        if (lastThemeGeneration != currentGen) {
            lastThemeGeneration = currentGen;
            onThemeColorsChanged();
            updateRows(false);
        }
    }

    // The theme delegate runs on every animation frame. Rebind rows once the last
    // interpolated color has been committed, including interrupted transitions.
    private final Runnable rebindThemedRows = new Runnable() {
        @Override public void run() {
            if (listView == null || !listView.isAttachedToWindow()) return;
            if (Theme.isAnimatingColor() || listView.isComputingLayout()) {
                listView.postOnAnimation(this);
                return;
            }
            if (actionBarFadeView != null) updateBarSurface();
            if (listView.adapter != null) listView.adapter.notifyDataSetChanged();
        }
    };

    @Override
    public void onThemeColorsChanged() {
        super.onThemeColorsChanged();
        if (contentView != null) {
            contentView.setBackgroundColor(getThemedColor(Theme.key_windowBackgroundGray));
        }
        if (actionBarFadeView != null) {
            updateBarSurface();
        }
        if (simpleActionBar != null) {
            simpleActionBar.updateColors();
        }
        if (listView != null) {
            for (int i = 0; i < listView.getChildCount(); i++) {
                View child = listView.getChildAt(i);
                if (child instanceof Theme.Colorable) {
                    ((Theme.Colorable) child).updateColors();
                }
            }
            listView.removeCallbacks(rebindThemedRows);
            if (listView.isAttachedToWindow()) listView.postOnAnimation(rebindThemedRows);
            listView.invalidate();
        }
        glassEngine.invalidate();
    }

    @Override
    public ArrayList<ThemeDescription> getThemeDescriptions() {
        return SimpleThemeDescription.createThemeDescriptions(
                this::onThemeColorsChanged,
                Theme.key_windowBackgroundGray,
                Theme.key_windowBackgroundWhite,
                Theme.key_windowBackgroundWhiteBlackText,
                Theme.key_windowBackgroundWhiteGrayText,
                Theme.key_windowBackgroundWhiteGrayText2,
                Theme.key_windowBackgroundWhiteBlueText,
                Theme.key_windowBackgroundWhiteBlueText4,
                Theme.key_windowBackgroundWhiteBlueHeader,
                Theme.key_windowBackgroundWhiteValueText,
                Theme.key_actionBarDefault,
                Theme.key_actionBarDefaultTitle,
                Theme.key_actionBarDefaultIcon,
                Theme.key_switchTrack,
                Theme.key_switchTrackChecked,
                Theme.key_divider,
                Theme.key_listSelector
        );
    }

    @Nullable
    @Override
    protected RecyclerListView getListViewForSimpleGlass() {
        return listView;
    }

}
