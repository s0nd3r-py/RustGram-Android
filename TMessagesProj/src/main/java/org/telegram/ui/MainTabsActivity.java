package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.AndroidUtilities.lerp;
import static org.telegram.messenger.LocaleController.getString;
import static org.telegram.ui.Components.Premium.LimitReachedBottomSheet.TYPE_ACCOUNTS;

import org.telegram.messenger.FileLog;
import android.animation.Animator;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.ShapeDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextPaint;
import android.text.style.ReplacementSpan;
import android.util.SparseArray;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityEvent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.math.MathUtils;
import androidx.core.view.WindowInsetsCompat;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ContactsController;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.Emoji;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.LiteMode;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBarMenuSubItem;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.EdgeToEdgeSupportMode;
import org.telegram.ui.ActionBar.SimpleActionBar;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.ActionBar.ThemeDescription;
import org.telegram.ui.Components.AnimatedEmojiDrawable;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.FilterTabsView;
import org.telegram.ui.Components.FolderDrawable;
import org.telegram.ui.Components.HintsController;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.Premium.LimitReachedBottomSheet;
import org.telegram.ui.Components.blur3.BlurredBackgroundDrawableViewFactory;
import org.telegram.ui.Components.blur3.BlurredBackgroundWithFadeDrawable;
import org.telegram.ui.Components.blur3.RenderNodeWithHash;
import org.telegram.ui.Components.blur3.capture.IBlur3Hash;
import org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable;
import org.telegram.ui.Components.blur3.drawable.color.BlurredBackgroundProvider;
import org.telegram.ui.Components.blur3.drawable.color.BlurredBackgroundProviderBuilder;
import org.telegram.ui.Components.blur3.drawable.color.impl.BlurredBackgroundProviderImpl;
import org.telegram.utils.glass.GlassEngine;
import org.telegram.utils.glass.GlassSettings;
import org.telegram.utils.glass.source.GlassSourceColor;
import org.telegram.utils.glass.source.GlassSourceRenderNode;
import org.telegram.ui.Components.chat.ViewPositionWatcher;
import org.telegram.ui.Components.glass.GlassTabView;
import org.telegram.ui.Stories.recorder.HintView2;
import org.telegram.ui.Wallet.WalletActivity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Collections;
import java.util.List;

import me.s0nd3r.rustgram.design.InterfaceStyle;
import me.s0nd3r.rustgram.design.MaterialExpressiveTokens;
import me.s0nd3r.rustgram.design.StyleNavigation;
import me.s0nd3r.rustgram.design.MiuixTokens;
import me.vkryl.android.animator.BoolAnimator;
import me.vkryl.android.animator.FactorAnimator;
import uz.unnarsx.cherrygram.chats.CGChatMenuInjector;
import uz.unnarsx.cherrygram.chats.helpers.ChatsHelper2;
import uz.unnarsx.cherrygram.chats.ui.GlassPopupBackground;
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramPrivacyConfig;
import uz.unnarsx.cherrygram.core.ui.CGBulletinCreator;
import uz.unnarsx.cherrygram.core.ui.mainTabs.MainTabsManager;
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper;
import uz.unnarsx.cherrygram.preferences.CherrygramPreferencesNavigator;
import uz.unnarsx.cherrygram.preferences.folders.FoldersPreferencesEntry;
import uz.unnarsx.cherrygram.preferences.folders.helpers.FolderIconHelper;

public class MainTabsActivity extends ViewPagerActivity implements NotificationCenter.NotificationCenterDelegate, FactorAnimator.Target {

    public static final int TABS_COUNT = 4;
    /**
     * The first two pages follow the news_feed app config: News, Chats when it lets this user have News; Chats, Contacts
     * when it doesn't. The app starts at Chats either way ({@link #getStartPosition}).
     */
    private int positionChats() {
//        return newsTabShown ? 1 : 0;
        return getTabPosition(MainTabsManager.TabType.CHATS);
    }
    private int positionNewsOrContacts() {
        return newsTabShown ? 0 : 1;
    }
    /** Settings, or Calls when the user asked for that tab; with News there is no Calls tab. */
    private static final int POSITION_CALLS_OR_SETTINGS = 2;
    private static final int POSITION_PROFILE = 3;

    private static final int INDEX_CHATS = 0;
    private static final int INDEX_NEWS = 1;
    private static final int INDEX_CONTACTS = 2;
    private static final int INDEX_SETTINGS = 3;
    private static final int INDEX_CALLS = 4;
    private static final int INDEX_PROFILE = 5;

    /** The tabs left to right: News before Chats, Contacts after it (only one of the two is shown). */
    private static final int[] TABS_ORDER = {INDEX_NEWS, INDEX_CHATS, INDEX_CONTACTS, INDEX_SETTINGS, INDEX_CALLS, INDEX_PROFILE};

    private int indexToPosition(int index) {
        switch (index) {
            case INDEX_CHATS: return positionChats();
            case INDEX_NEWS:
            case INDEX_CONTACTS: return positionNewsOrContacts();
            case INDEX_SETTINGS:
            case INDEX_CALLS: return POSITION_CALLS_OR_SETTINGS;
            default: return POSITION_PROFILE;
        }
    }

    /**
     * What the first two pages and the page at {@link #POSITION_CALLS_OR_SETTINGS} are now. Known from the constructor on:
     * {@link #prepareDialogsActivity} places Chats before the fragment is created.
     */
    private boolean newsTabShown, callsTabShown;
    /** A News change came while the pager moved: it is applied at the scroll's end. */
    private boolean optionalTabsPending;
    /** Pages of a kind that is no longer theirs: each is dropped once the pager rests on another page, see {@link #checkReplacedFragments}. */
    private final boolean[] replaceFragmentAtPosition = new boolean[MainTabsManager.TabType.values().length];

    private static final int ANIMATOR_ID_TABS_VISIBLE = 0;
    private final BoolAnimator animatorTabsVisible = new BoolAnimator(ANIMATOR_ID_TABS_VISIBLE,
        this, CubicBezierInterpolator.EASE_OUT_QUINT, 380, true);


    private IUpdateLayout updateLayout;

    private UpdateLayoutWrapper updateLayoutWrapper;
    private FrameLayout materialLayer;
    private StyleNavigation materialNavigation;
    private MainTabsLayout tabsView;
    private FrameLayout tabsViewWrapper;
    private StyleNavigation styleNavigation;
    private int miuixBottomInset;
    private int miuixInsetLeft;
    private int miuixInsetRight;
    private View miuixGestureTarget;
    private final Matrix miuixTouchMatrix = new Matrix();
    private BlurredBackgroundProvider materialSearchProvider;
    private boolean searchBackgroundIsMaterial;
    private BlurredBackgroundDrawable tabsViewBackground;
    private View fadeView;

    public MainTabsActivity() {
        super();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            iBlur3SourceTabGlass = createTabSource(false);
            iBlur3SourceTabFrosted = createTabSource(true);
        } else {
            iBlur3SourceTabGlass = null;
            iBlur3SourceTabFrosted = null;
        }

        iBlur3SourceColor = new GlassSourceColor();

        // the pages are made by these two, and checkOptionalTabs() keeps them, the tabs and the pages together
        newsTabShown = getMessagesController().newsFeedAllowed();
        callsTabShown = getMessagesController().callsTabShown();

        Bulletin.Delegate delegate = new Bulletin.Delegate() {
            @Override
            public int getBottomOffset(int tag) {
                return navigationBarHeight + dp(DialogsActivity.MAIN_TABS_HEIGHT + DialogsActivity.MAIN_TABS_MARGIN);
            }
        };

        Bulletin.addDelegate(this, delegate);
        Bulletin.addDelegate(contentView, delegate);
    }

    /** The pages under the tabs: an intermediate node over one or two of them, their glass or their frosted glass. */
    @RequiresApi(api = Build.VERSION_CODES.S)
    private GlassSourceRenderNode createTabSource(boolean frosted) {
        final GlassSourceRenderNode source = new GlassSourceRenderNode(null);
        source.setupRenderer(new RenderNodeWithHash.Renderer() {
            @Override
            public void renderNodeCalculateHash(IBlur3Hash hash) {
                hash.add(getThemedColor(Theme.key_windowBackgroundWhite));
                hash.add(SharedConfig.chatBlurEnabled());

                for (int a = 0, N = fragmentsArr.size(); a < N; a++) {
                    final FragmentState state = fragmentsArr.valueAt(a);
                    final BaseFragment fragment = state.fragment;
                    if (fragment.fragmentView == null) {
                        continue;
                    }
                    if (!ViewPositionWatcher.computeRectInParent(fragment.fragmentView, contentView, fragmentPosition)) {
                        continue;
                    }
                    if (fragmentPosition.right <= 0 || fragmentPosition.left >= fragmentView.getMeasuredWidth()) {
                        continue;
                    }

                    if (fragment instanceof TabFragmentDelegate) {
                        TabFragmentDelegate delegate = (TabFragmentDelegate) fragment;
                        final GlassSourceRenderNode pageSource = frosted ? delegate.getFrostedGlassSource() : delegate.getGlassSource();
                        if (pageSource != null) {
                            hash.addF(fragmentPosition.left);
                            hash.addF(fragmentPosition.top);
                            hash.addF(getAlphaInContentView(fragment.fragmentView));
                            hash.add(fragment.getClassGuid());
                            hash.add(pageSource.getCaptureNodeCount());
                        }
                    }
                }
            }

            @Override
            public void renderNodeUpdateDisplayList(Canvas canvas) {
                final int width = fragmentView.getMeasuredWidth();
                final int height = fragmentView.getMeasuredHeight();

                canvas.drawColor(getThemedColor(Theme.key_windowBackgroundWhite));

                // During a Pixel transition the incoming page is added last and fades in on top.
                glassFragments.clear();
                for (int a = 0, N = fragmentsArr.size(); a < N; a++) {
                    final BaseFragment fragment = fragmentsArr.valueAt(a).fragment;
                    if (fragment.fragmentView != null && fragment instanceof TabFragmentDelegate
                            && (frosted ? ((TabFragmentDelegate) fragment).getFrostedGlassSource() : ((TabFragmentDelegate) fragment).getGlassSource()) != null) {
                        glassFragments.add(fragment);
                    }
                }
                Collections.sort(glassFragments, (f1, f2) -> Integer.compare(getPagerChildIndex(f1.fragmentView), getPagerChildIndex(f2.fragmentView)));

                for (int a = 0, N = glassFragments.size(); a < N; a++) {
                    final BaseFragment fragment = glassFragments.get(a);
                    if (!ViewPositionWatcher.computeRectInParent(fragment.fragmentView, contentView, fragmentPosition)
                            || fragmentPosition.right <= 0 || fragmentPosition.left >= width) {
                        continue;
                    }
                    final float alpha = getAlphaInContentView(fragment.fragmentView);
                    if (alpha <= 0f) continue;
                    TabFragmentDelegate delegate = (TabFragmentDelegate) fragment;
                    final GlassSourceRenderNode pageSource = frosted ? delegate.getFrostedGlassSource() : delegate.getGlassSource();
                    if (pageSource == null) continue;
                    canvas.save();
                    canvas.translate(fragmentPosition.left, fragmentPosition.top);
                    pageSource.draw(canvas, 0, 0, width, height);
                    canvas.restore();
                }
            }
        });
        return source;
    }

    @Override
    protected FrameLayout createContentView(Context context) {
        return new FrameLayout(context) {
            @Override
            protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                super.onLayout(changed, left, top, right, bottom);
                if (materialLayer != null && tabsView.getWidth() > 0) {
                    int x = tabsViewWrapper.getLeft() + tabsView.getLeft() + (tabsContainer == null ? 0 : tabsContainer.getLeft());
                    int margin = dp(DialogsActivity.MAIN_TABS_MARGIN);
                    materialLayer.setPadding(x + margin, margin, getWidth() - x - tabsView.getWidth() + margin, margin);
                    materialNavigation.syncSlots(tabsView);
                }
                checkUi_tabsPosition();
                checkUi_fadeView();
                blur3_updateFragmentsGlass();
                if (styleNavigation == null && getWidth() > 0 && getHeight() > 0) {
                    blur3_invalidateBlur();
                }
            }

            @Override
            protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
                // The Compose bar is transparent. Draw the captured strip at its z-order, after
                // the pager and before the bar itself, so page content remains visible beneath it.
                if (styleNavigation != null && child == styleNavigation.getView()) {
                    drawMiuixBackground(canvas, child);
                }
                return super.drawChild(canvas, child, drawingTime);
            }

            private final RectF invalidatedBounds = new RectF();
            private final Utilities.Callback<Boolean> onPowerSaverChanged = enabled -> {
                if (this == contentView && styleNavigation != null) {
                    if (enabled && miuixCapturing) releaseTabCaptures();
                    invalidate();
                }
            };

            @Override
            protected void onAttachedToWindow() {
                super.onAttachedToWindow();
                LiteMode.addOnPowerSaverAppliedListener(onPowerSaverChanged);
            }

            @Override
            public void onDescendantInvalidated(@NonNull View child, @NonNull View target) {
                super.onDescendantInvalidated(child, target);
                if (styleNavigation == null || child != viewPager || !(miuixCapturing || canBlurMiuixBar())) return;
                // The live pager node updates independently. Don't re-record the strip for
                // a blinking caret or animated avatar well outside the sampled region.
                if (miuixCapturing && target != viewPager && target.getMatrix().isIdentity()
                        && ViewPositionWatcher.computeRectInParent(target, this, invalidatedBounds)
                        && invalidatedBounds.bottom < styleNavigation.getView().getY() - dp(72)) return;
                invalidate();
            }

            @Override
            protected void onDetachedFromWindow() {
                LiteMode.removeOnPowerSaverAppliedListener(onPowerSaverChanged);
                if (this == contentView && styleNavigation != null) releaseTabCaptures();
                super.onDetachedFromWindow();
            }

            @Override
            protected void dispatchDraw(@NonNull Canvas canvas) {
                final int color = getEstBackgroundColor();
                if (insetLeft != 0) {
                    canvas.drawRect(0, 0, insetLeft, getHeight(), Theme.fillingPaint(color));
                }
                if (insetRight != 0) {
                    canvas.drawRect(getWidth() - insetRight, 0, getWidth(), getHeight(), Theme.fillingPaint(color));
                }

                super.dispatchDraw(canvas);
                if (styleNavigation == null) blur3_invalidateBlur();
                blur3_updateFadeColors();
            }
        };
    }

    private int getEstBackgroundColor() {
        return getThemedColor(Theme.key_windowBackgroundWhite);
        /*return ColorUtils.blendARGB(
                getThemedColor(Theme.key_windowBackgroundGray),
                getThemedColor(Theme.key_windowBackgroundWhite),
                viewPager != null ? viewPager.getPositionVisibility(positionChats()) : 1);*/
    }

    /** The fade over the content behind the tabs; a menu's item lifted out of the content passes under it too. */
    private static class FadeView extends View implements ItemOptions.ScrimOverlay {
        FadeView(Context context) {
            super(context);
        }
    }

    private boolean tabletLayout;
    public void updateLayout() {
//        if (tabletLayout == AndroidUtilities.isTablet()) return;
//        tabletLayout = AndroidUtilities.isTablet();
//
//        final boolean isUpdateLayoutVisible = updateLayoutWrapper.isUpdateLayoutVisible();
//        final int updateLayoutHeight = isUpdateLayoutVisible ? dp(UpdateLayoutWrapper.HEIGHT) : 0;
//        int bottomMargin = isUpdateLayoutVisible ? (navigationBarHeight + updateLayoutHeight) : 0;
//        if (tabletLayout) {
//            bottomMargin = Math.max(bottomMargin, navigationBarHeight + dp(DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS));
//        }
//        final FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.FILL);
//        if (tabletLayout) {
//            lp.leftMargin = dp(6);
//            lp.rightMargin = dp(6);
//            lp.topMargin = dp(6);
//        }
//        lp.bottomMargin = bottomMargin;
//
//        viewPager.setLayoutParams(lp);
//        viewPager.setTabletLayout(tabletLayout);
//        checkUi_fadeView();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateLayout();
    }

    @Override
    public void onResume() {
        super.onResume();
        blur3_updateColors();
        checkContactsTabBadge();
        checkUnreadCount(true);
        checkOptionalTabs();
        checkReplacedFragments(false);

        Bulletin.Delegate delegate = new Bulletin.Delegate() {
            @Override
            public int getBottomOffset(int tag) {
                int offset = navigationBarHeight + dp(DialogsActivity.MAIN_TABS_HEIGHT + DialogsActivity.MAIN_TABS_MARGIN);

                if (CherrygramAppearanceConfig.INSTANCE.getFoldersAtBottom()) {
                    offset += dp(DialogsActivity.SEARCH_FIELD_HEIGHT);
                }

                return offset;
            }
        };

        Bulletin.addDelegate(this, delegate);
        Bulletin.addDelegate(contentView, delegate);

        showAccountChangeHint();
    }

    private void checkContactsTabBadge() {
        /*if (tabsView == null || tabs[INDEX_CONTACTS] == null) {
            return;
        }
        if (newsTabShown) {
            tabs[INDEX_CONTACTS].setCounter(null, true, false);
            return;
        }
        final boolean hasPermission = ContactsController.hasContactsPermission();
        if (hasPermission) {
            MessagesController.getGlobalNotificationsSettings().edit().putBoolean("askAboutContacts2", true).apply();
        }
        if (UserConfig.getInstance(currentAccount).syncContacts && !hasPermission && MessagesController.getGlobalNotificationsSettings().getBoolean("askAboutContacts2", true)) {
            tabs[INDEX_CONTACTS].setCounter("!", true, true);
        } else {
            tabs[INDEX_CONTACTS].setCounter(null, true, true);
        }*/

        int contactsPos = getTabPosition(MainTabsManager.TabType.CONTACTS);
        if (contactsPos != -1 && tabsView != null && tabs.length > contactsPos && tabs[contactsPos] != null) {
            final boolean hasPermission = ContactsController.hasContactsPermission();
            if (hasPermission) {
                MessagesController.getGlobalNotificationsSettings().edit().putBoolean("askAboutContacts2", true).apply();
            }
            String badge = UserConfig.getInstance(currentAccount).syncContacts && !hasPermission ? "!" : null;
            tabs[contactsPos].setCounter(badge, true, styleNavigation == null);
            if (styleNavigation != null) styleNavigation.badge(contactsPos, badge);
            if (materialNavigation != null) materialNavigation.badge(contactsPos, badge);
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        cancelMiuixTouch();
        if (styleNavigation != null) releaseTabCaptures();
        if (accountSwitchHint != null) {
            accountSwitchHint.hide();
        }
    }

    @Override
    public View createView(Context context) {
        final List<MainTabsManager.TabType> newTabTypes = MainTabsManager.INSTANCE.getEnabledTabTypes(currentAccount);
        if (appliedTabTypes != null && !appliedTabTypes.equals(newTabTypes)) {
            initialFragmentPosition = applyTabTypes(newTabTypes, initialFragmentPosition);
        }
        appliedTabTypes = newTabTypes;

        cancelMiuixTouch();
        styleNavigation = null;
        materialNavigation = null;
        materialLayer = null;
        tabsContainer = null;
        searchButton = null;
        searchButtonBackground = null;
        materialSearchProvider = null;
        searchBackgroundIsMaterial = false;

        super.createView(context);
        viewPager.setPixelManualScroll(CherrygramCoreConfig.INSTANCE.getNavigationAnimation() == CherrygramCoreConfig.ANIMATION_PIXEL);
        tabletLayout = false;

        tabsView = new MainTabsLayout(context, resourceProvider);
        tabsView.setForMainTabsCG(true);
        tabsView.setClipChildren(false);
        tabsView.setPadding(dp(DialogsActivity.MAIN_TABS_MARGIN + 4), dp(DialogsActivity.MAIN_TABS_MARGIN + 4), dp(DialogsActivity.MAIN_TABS_MARGIN + 4), dp(DialogsActivity.MAIN_TABS_MARGIN + 4));
        tabsView.setMaxWidth(dp(400 + DialogsActivity.MAIN_TABS_MARGIN * 2));

        /*tabs = new GlassTabView[INDEX_PROFILE + 1];
        tabs[INDEX_CHATS] = GlassTabView.createMainTab(context, resourceProvider, GlassTabView.TabAnimation.CHATS, R.string.MainTabsChats);
        tabs[INDEX_NEWS] = GlassTabView.createMainTab(context, resourceProvider, GlassTabView.TabAnimation.NEWS, R.string.NewsTitle);
        tabs[INDEX_CONTACTS] = GlassTabView.createMainTab(context, resourceProvider, GlassTabView.TabAnimation.CONTACTS, R.string.MainTabsContacts);
        tabs[INDEX_SETTINGS] = GlassTabView.createMainTab(context, resourceProvider, GlassTabView.TabAnimation.SETTINGS, R.string.Settings);
        tabs[INDEX_CALLS] = GlassTabView.createMainTab(context, resourceProvider, GlassTabView.TabAnimation.CALLS, R.string.MainTabsCalls);
        tabs[INDEX_PROFILE] = GlassTabView.createAvatar(context, resourceProvider, currentAccount, R.string.MainTabsProfile);
        tabs[INDEX_CHATS].setOnLongClickListener(this::openFoldersSelector);
        tabs[INDEX_NEWS].setOnLongClickListener(this::openNewsSettings);
        tabs[INDEX_CONTACTS].setOnLongClickListener(this::openContactsSelector);
        tabs[INDEX_CALLS].setOnLongClickListener(this::openCallsSelector);
        tabs[INDEX_PROFILE].setOnLongClickListener(this::openAccountSelector);

        tabsView.addTabToIgnoreClick(tabs[INDEX_CHATS]);
        tabsView.addTabToIgnoreClick(tabs[INDEX_NEWS]);
        tabsView.addTabToIgnoreClick(tabs[INDEX_CONTACTS]);
        tabsView.addTabToIgnoreClick(tabs[INDEX_CALLS]);
        tabsView.addTabToIgnoreClick(tabs[INDEX_PROFILE]);

        for (final int index : TABS_ORDER) {
            final GlassTabView view = tabs[index];

            tabs[index].setOnClickListener(v -> {
                if (viewPager.isManualScrolling() || viewPager.isTouch()) {
                    return;
                }

                final int position = indexToPosition(index); // News moves Chats: the position is the one now

                if (viewPager.getCurrentPosition() == position) {
                    final BaseFragment fragment = getCurrentVisibleFragment();
                    if (fragment instanceof MainTabsActivity.TabFragmentDelegate) {
                        ((MainTabsActivity.TabFragmentDelegate) fragment).onParentScrollToTop();
                    }
                    return;
                }

                selectTab(position, true);
                viewPager.scrollToPosition(position);
            });

            tabsView.addView(tabs[index]);
            tabsView.setViewVisible(view, true, false);
        }
        checkUi_optionalTabsVisible(false);*/

        updateTabs();

        selectTab(viewPager.getCurrentPosition(), false);

        iBlur3SourceColor.setColor(getThemedColor(Theme.key_windowBackgroundWhite));

        final ViewPositionWatcher viewPositionWatcher = new ViewPositionWatcher(contentView);

        BlurredBackgroundDrawableViewFactory iBlur3FactoryGlass = new BlurredBackgroundDrawableViewFactory(
            iBlur3SourceTabGlass != null ? iBlur3SourceTabGlass : iBlur3SourceColor,
            iBlur3SourceTabFrosted != null ? iBlur3SourceTabFrosted : iBlur3SourceColor,
            iBlur3SourceColor);
        iBlur3FactoryGlass.setSourceRootView(viewPositionWatcher, contentView);
        // Enable QWEA0/Liquid-Glass-Android lens refraction on AIOS/Default navigation tabs.
        // Material You stays blur-only (enforced by GlassEngine) and MIUIX keeps native MIUIX glass.
        iBlur3FactoryGlass.setLiquidGlassEffectAllowed(!InterfaceStyle.isModern());

        tabsViewBackground = iBlur3FactoryGlass.create(tabsView, BlurredBackgroundProviderImpl.mainTabs(resourceProvider));
        tabsViewBackground.setRadius(dp(DialogsActivity.MAIN_TABS_HEIGHT / 2f));
        tabsViewBackground.setPadding(dp(DialogsActivity.MAIN_TABS_MARGIN - 0.334f));
        tabsView.setBackground(tabsViewBackground);

        BlurredBackgroundDrawableViewFactory iBlur3FactoryFade = new BlurredBackgroundDrawableViewFactory(iBlur3SourceColor);
        iBlur3FactoryFade.setSourceRootView(viewPositionWatcher, contentView);

        fadeView = new FadeView(context);
        BlurredBackgroundWithFadeDrawable fadeDrawable = new BlurredBackgroundWithFadeDrawable(iBlur3FactoryFade.create(fadeView, null));
        fadeDrawable.setFadeHeight(dp(60), true);
        fadeView.setBackground(fadeDrawable);

        contentView.addView(fadeView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 0, Gravity.BOTTOM));

        tabsViewWrapper = new FrameLayout(context);
        tabsViewWrapper.setOnClickListener(v -> {});
        if (CherrygramAppearanceConfig.INSTANCE.getShowSearchInTabs()) {
            tabsContainer = new LinearLayout(context);
            tabsContainer.setOrientation(LinearLayout.HORIZONTAL);
            tabsContainer.setGravity(Gravity.CENTER_VERTICAL | Gravity.CENTER_HORIZONTAL);

            LinearLayout.LayoutParams tabsParams = LayoutHelper.createLinear(0, DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS, 1.0f);
            tabsContainer.addView(tabsView, tabsParams);

            searchButton = GlassTabView.createStaticTab(
                    context,
                    key -> InterfaceStyle.isMaterial() && (key == Theme.key_glass_tabUnselected
                            || key == Theme.key_glass_tabSelected || key == Theme.key_glass_tabSelectedText)
                            ? InterfaceStyle.materialOnPrimaryContainer() : Theme.getColor(key, resourceProvider),
                    R.drawable.outline_header_search,
                    R.string.Search,
                    false
            );
            searchButton.setOnClickListener(v -> onSearchButtonClick());
            searchButton.setOnLongClickListener(v -> {
                CGChatMenuInjector.INSTANCE.openArchivedChats(this);
                return true;
            });
            searchButtonBackground = iBlur3FactoryGlass.create(searchButton, BlurredBackgroundProviderImpl.mainTabs(resourceProvider));
            searchButtonBackground.setRadius(dp(DialogsActivity.MAIN_TABS_HEIGHT / 2f));
            searchButtonBackground.setPadding(dp(DialogsActivity.MAIN_TABS_MARGIN - 0.334f));
            searchButton.setBackground(searchButtonBackground);

            int searchSize = DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS;
            tabsContainer.addView(searchButton, LayoutHelper.createLinear(searchSize, searchSize, -dp(2), 0, 0, 0));

            tabsViewWrapper.addView(tabsContainer, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS, Gravity.BOTTOM));
            tabsContainer.setPadding(dp(8), 0, dp(8), 0);
        } else {
            tabsViewWrapper.addView(tabsView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 12, 0, 12, 0));
        }
        tabsViewWrapper.setClipToPadding(false);
        contentView.addView(tabsViewWrapper, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.BOTTOM));

        updateLayoutWrapper = new UpdateLayoutWrapper(context);
        contentView.addView(updateLayoutWrapper, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.BOTTOM));

        updateLayout = ApplicationLoader.applicationLoaderInstance.takeUpdateLayout(getParentActivity(), updateLayoutWrapper);
        if (updateLayout != null) {
            updateLayout.updateAppUpdateViews(currentAccount, false);
        }

        updateLayout();
        checkUnreadCount(false);
        final View root = contentView;
        InterfaceStyle.observe(root, () -> {
            if (root == fragmentView && root == contentView) updateNavigationStyle();
        });
        return contentView;
    }

    @Override
    public void clearViews() {
        cancelMiuixTouch();
        if (styleNavigation != null) releaseTabCaptures();
        super.clearViews();
        removeMaterialLayer();
        if (styleNavigation != null) {
            AndroidUtilities.removeFromParent(styleNavigation.getView());
            styleNavigation = null;
        }
    }

    private void removeMaterialLayer() {
        if (materialLayer == null) return;
        AndroidUtilities.removeFromParent(materialLayer);
        materialNavigation = null;
        materialLayer = null;
        tabsView.setMaterialContent(false);
    }

    private void updateNavigationStyle() {
        viewPager.setPixelManualScroll(CherrygramCoreConfig.INSTANCE.getNavigationAnimation() == CherrygramCoreConfig.ANIMATION_PIXEL);
        if (!InterfaceStyle.isMaterial()) removeMaterialLayer();
        if (InterfaceStyle.isMiuix()) {
            if (styleNavigation == null) {
                releaseTabCaptures();
                List<MainTabsManager.TabType> types = new ArrayList<>(getTabTypes());
                if (searchButton != null) types.add(MainTabsManager.TabType.SEARCH);
                styleNavigation = new StyleNavigation(contentView.getContext(), types, currentAccount, index -> {
                    if (styleNavigation == null || !styleNavigation.getView().isEnabled()) return;
                    if (index >= 0 && index < tabs.length) tabs[index].performClick();
                    else if (index == tabs.length && searchButton != null) searchButton.performClick();
                }, index -> {
                    if (styleNavigation == null || !styleNavigation.getView().isEnabled()) return;
                    if (index == tabs.length && searchButton != null) searchButton.performLongClick();
                    else tabsView.performTabStationaryLongPress(index);
                });
                styleNavigation.setTouchHandler((bar, event) -> styleNavigation != null
                        && styleNavigation.getView() == bar && dispatchMiuixTouch(bar, event, types.size()));
                styleNavigation.syncAvatars(tabsView);
                contentView.addView(styleNavigation.getView(), contentView.indexOfChild(updateLayoutWrapper),
                        LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.BOTTOM));
                applyMiuixPadding();
                styleNavigation.select(viewPager.getCurrentPosition());
                checkUnreadCount(false);
                checkContactsTabBadge();
            }
        } else if (styleNavigation != null) {
            cancelMiuixTouch();
            releaseTabCaptures();
            contentView.removeView(styleNavigation.getView());
            styleNavigation = null;
            setGestureSelectedOverride(0, false);
            selectTab(viewPager.getCurrentPosition(), false);
            blur3_onFragmentGlassCaptured();
        }
        if (InterfaceStyle.isMaterial() && materialLayer == null) {
            // The original tabs retain hit testing, accessibility, scrub tracking and menu anchors.
            materialLayer = new FrameLayout(contentView.getContext()) {
                @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) { return false; }
            };
            materialLayer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            materialLayer.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            materialNavigation = new StyleNavigation(contentView.getContext(), new ArrayList<>(getTabTypes()), currentAccount,
                    index -> tabs[index].performClick(), tabsView::performTabStationaryLongPress);
            materialNavigation.syncAvatars(tabsView);
            materialLayer.addView(materialNavigation.getView());
            contentView.addView(materialLayer, contentView.indexOfChild(updateLayoutWrapper),
                    LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS, Gravity.BOTTOM));
            tabsView.setMaterialContent(true);
            materialNavigation.select(viewPager.getCurrentPosition());
            checkUnreadCount(false);
            checkContactsTabBadge();
        }
        updateSearchSurface();
        checkUi_tabsPosition();
        checkUi_fadeView();
    }

    private void applyMiuixPadding() {
        if (styleNavigation == null) return;
        final View bar = styleNavigation.getView();
        final int gutter = dp(MiuixTokens.GLASS_BAR_GUTTER);
        final int bottom = miuixBottomInset > 0 ? miuixBottomInset : Math.max(navigationBarHeight, dp(MiuixTokens.GLASS_BAR_BOTTOM));
        bar.setPadding(Math.max(insetLeft, miuixInsetLeft) + gutter, 0, Math.max(insetRight, miuixInsetRight) + gutter, bottom);
    }

    private void updateMiuixInsets(View view, WindowInsetsCompat insets) {
        final Insets safe = insets.getInsets(WindowInsetsCompat.Type.navigationBars()
                | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.captionBar());
        int gap = dp(MiuixTokens.GLASS_BAR_BOTTOM);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && view.getRootWindowInsets() != null) {
            android.view.RoundedCorner corner = view.getRootWindowInsets().getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_LEFT);
            if (corner == null) corner = view.getRootWindowInsets().getRoundedCorner(android.view.RoundedCorner.POSITION_BOTTOM_RIGHT);
            if (corner != null && corner.getRadius() > 0) {
                gap = MathUtils.clamp(Math.round(corner.getRadius() * 0.38f), dp(12), dp(28));
            }
        }
        miuixInsetLeft = safe.left;
        miuixInsetRight = safe.right;
        miuixBottomInset = Math.max(gap, Math.max(navigationBarHeight, safe.bottom));
        applyMiuixPadding();
    }

    private boolean dispatchMiuixTouch(View bar, MotionEvent event, int count) {
        if (!bar.isEnabled()) {
            cancelMiuixTouch();
            return true;
        }
        final int action = event.getActionMasked();
        final int inset = Math.round(MiuixTokens.GLASS_BAR_PADDING * bar.getResources().getDisplayMetrics().density);
        final int width = bar.getWidth() - bar.getPaddingLeft() - bar.getPaddingRight() - 2 * inset;
        final int height = bar.getHeight() - bar.getPaddingBottom();
        if (action == MotionEvent.ACTION_CANCEL || count == 0 || width <= 0 || height <= 0) {
            cancelMiuixTouch();
            return true;
        }
        final boolean rtl = bar.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        final int start = rtl ? bar.getWidth() - bar.getPaddingRight() - inset : bar.getPaddingLeft() + inset;
        final float x = event.getX();
        final float y = event.getY();
        final float localX = rtl ? start - x : x - start;
        final float radius = height * 0.5f;
        final float dx = Math.max(0f, Math.max(radius - inset - localX, localX - width - inset + radius));
        final float dy = y - radius;
        final boolean inside = dx * dx + dy * dy <= radius * radius;
        final int index = MathUtils.clamp((int) Math.floor(localX * count / width), 0, count - 1);
        if (action == MotionEvent.ACTION_DOWN) {
            cancelMiuixTouch();
            if (!inside) return false;
            miuixGestureTarget = index >= tabs.length ? searchButton : tabsView;
        }
        final boolean released = action == MotionEvent.ACTION_UP;
        styleNavigation.press(released || !inside ? -1 : index);
        final View target = miuixGestureTarget;
        if (target != null) {
            final MotionEvent mapped = MotionEvent.obtain(event);
            final float scaleX;
            final float scaleY;
            final float offsetX;
            final float offsetY;
            if (target == searchButton) {
                scaleX = (rtl ? -count : count) * target.getWidth() / (float) width;
                scaleY = target.getHeight() / (float) height;
                offsetX = -tabs.length * target.getWidth() - start * scaleX;
                offsetY = 0;
            } else {
                // Native slots may have different widths (notably the profile tab).
                // Map each equal MIUIX slot into its matching native child without
                // starting a second gesture when the finger crosses a boundary.
                final int nativeIndex = MathUtils.clamp(index, 0, tabs.length - 1);
                final View child = tabs[nativeIndex];
                scaleX = (rtl ? -count : count) * child.getWidth() / (float) width;
                scaleY = child.getHeight() / (float) height;
                offsetX = child.getLeft() - nativeIndex * child.getWidth() - start * scaleX;
                offsetY = child.getTop();
            }
            // Transform every pointer, preserving pointer IDs, action index and
            // pressure; setLocation alone would leave inter-pointer distances unscaled.
            miuixTouchMatrix.setScale(scaleX, scaleY);
            // Keep the end caps inside the outer native tabs, including on mirrored layouts.
            final float edge = inside ? MathUtils.clamp(localX, 0.5f, width - 0.5f) - localX : 0f;
            miuixTouchMatrix.postTranslate(offsetX + edge * Math.abs(scaleX), offsetY);
            mapped.transform(miuixTouchMatrix);
            target.dispatchTouchEvent(mapped);
            mapped.recycle();
        }
        if (released) miuixGestureTarget = null;
        return true;
    }

    private void cancelMiuixTouch() {
        if (miuixGestureTarget != null) {
            final long now = android.os.SystemClock.uptimeMillis();
            final MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0, 0, 0);
            miuixGestureTarget.dispatchTouchEvent(cancel);
            cancel.recycle();
            miuixGestureTarget = null;
        }
        if (styleNavigation != null) styleNavigation.press(-1);
    }

    private void updateSearchSurface() {
        if (searchButton == null) return;
        if (searchButtonBackground == null) return;
        if (InterfaceStyle.isMaterial() && !searchBackgroundIsMaterial) {
            if (materialSearchProvider == null) {
                materialSearchProvider = new BlurredBackgroundProviderBuilder(resourceProvider)
                        .setBackgroundColor((r, dark) -> InterfaceStyle.materialPrimaryContainer())
                        .setStrokeColorTop(0x18000000, 0x20FFFFFF)
                        .setStrokeColorBottom(0x22000000, 0x18FFFFFF)
                        .setShadowColor(0x24000000, 0x08000000)
                        .setShadowLayer(dp(2.667f), 0, dp(0.85f))
                        .setStrokeWidth(dp(0.4f), dp(0.4f))
                        .build();
            }
            searchButtonBackground.setRadius(dp(MaterialExpressiveTokens.LARGE_INCREASED));
            searchButtonBackground.setColorProvider(materialSearchProvider);
            searchBackgroundIsMaterial = true;
        } else if (!InterfaceStyle.isMaterial() && searchBackgroundIsMaterial) {
            searchButtonBackground.setRadius(dp(DialogsActivity.MAIN_TABS_HEIGHT / 2f));
            searchButtonBackground.setColorProvider(BlurredBackgroundProviderImpl.mainTabs(resourceProvider));
            searchBackgroundIsMaterial = false;
        }
        searchButtonBackground.updateColors();
        searchButton.updateColorsLottie();
    }

    private void checkUnreadCount(boolean animated) {
        if (tabsView == null) {
            return;
        }

        final int unreadCount = CherrygramAppearanceConfig.INSTANCE.getTabsNoUnread() ? 0
                : MessagesStorage.getInstance(currentAccount).getMainUnreadCount();

        int chatsPos = getTabPosition(MainTabsManager.TabType.CHATS);
        if (chatsPos != -1 && tabsView != null && tabs.length > chatsPos && tabs[chatsPos] != null) {
            String badge = unreadCount > 0 ? LocaleController.formatNumber(unreadCount, ',') : null;
            tabs[chatsPos].setCounter(badge, false, animated && styleNavigation == null);
            if (styleNavigation != null) styleNavigation.badge(chatsPos, badge);
            if (materialNavigation != null) materialNavigation.badge(chatsPos, badge);
        }

    }

    public boolean openContactsSelector(View anchor) {
        if (getContext() == null || getParentActivity() == null) return false;
        final ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.msg_contact_add, getString(R.string.NewContact), () -> {
            new NewContactBottomSheet(this, getContext()).show();
        });
        o.add(R.drawable.msg_calls, getString(R.string.VoipChatRecentCalls), () -> {
            Bundle args = new Bundle();
            args.putBoolean("needFinishFragment", false);
            presentFragment(new CallLogActivity(args));
        });
        o.setBlur(true, false);
        o.translate(0, -dp(4));
        o.setGravity(Gravity.LEFT);
        if (!InterfaceStyle.isModern()) {
            final ShapeDrawable bg = Theme.createRoundRectDrawable(dp(28), getThemedColor(Theme.key_windowBackgroundWhite));
            bg.getPaint().setShadowLayer(dp(6), 0, dp(1), Theme.multAlpha(0xFF000000, 0.15f));
            o.setScrimViewBackground(bg);
        }
        GlassPopupBackground.apply(o, getResourceProvider());
        o.show();
        return true;
    }

    /** [NEWS-SETTINGS] A long press on News opens its settings, through the feed when it is open (it follows a change). */
    private boolean openNewsSettings(View anchor) {
        if (getContext() == null || getParentActivity() == null || !newsTabShown) return false;
        anchor.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS, android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
        for (int a = 0, N = fragmentsArr.size(); a < N; a++) {
            final BaseFragment fragment = fragmentsArr.valueAt(a).fragment;
            if (fragment instanceof NewsActivity) {
                ((NewsActivity) fragment).openNewsSettings();
                return true;
            }
        }
        presentFragment(new NewsSettingsActivity(null));
        return true;
    }

    public boolean openCallsSelector(View anchor) {
        if (getContext() == null || getParentActivity() == null) return false;
        final ItemOptions o = ItemOptions.makeOptions(this, anchor);
        o.add(R.drawable.menu_call_create, getString(R.string.GroupCallCreate2), () -> CallLogActivity.openCreateCall(this));
        /*o.add(R.drawable.msg_archive_hide, getString(R.string.HideCallTab), () -> {
            getUserConfig().setShowCallsTab(false);
            NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.callTabsVisibleToggled);
        });*/
        o.setBlur(true, false);
        o.translate(0, -dp(4));
        if (!InterfaceStyle.isModern()) {
            final ShapeDrawable bg = Theme.createRoundRectDrawable(dp(28), getThemedColor(Theme.key_windowBackgroundWhite));
            bg.getPaint().setShadowLayer(dp(6), 0, dp(1), Theme.multAlpha(0xFF000000, 0.15f));
            o.setScrimViewBackground(bg);
        }
        GlassPopupBackground.apply(o, getResourceProvider());
        o.show();
        return true;
    }

    private Integer pendingFolderId;

    private boolean openFoldersSelector(View anchor) {
        if (getContext() == null || getParentActivity() == null) return false;
        final ArrayList<MessagesController.DialogFilter> filters = getMessagesController().getDialogFilters();
        if (filters == null || filters.size() <= 1) return false;

        final ItemOptions o = ItemOptions.makeOptions(this, anchor);
        for (int i = 0; i < filters.size(); i++) {
            final MessagesController.DialogFilter folder = filters.get(i);
            final ActionBarMenuSubItem folderItem = new ActionBarMenuSubItem(getParentActivity(), 2, false, false, getResourceProvider());
            folderItem.setPadding(dp(18), 0, dp(18), 0);
            CharSequence title = folder.isDefault() ? getString(R.string.FilterAllChats) : folder.name;
            title = Emoji.replaceEmoji(title, folderItem.getTextView().getPaint().getFontMetricsInt(), false);
            if (!folder.isDefault()) {
                title = MessageObject.replaceAnimatedEmoji(title, folder.entities, folderItem.getTextView().getPaint().getFontMetricsInt());
            }
            final int unreadCount = folder.isDefault()
                    ? MessagesStorage.getInstance(currentAccount).getMainUnreadCount()
                    : folder.unreadCount;
            if (unreadCount > 0) {
                final SpannableStringBuilder titleWithCounter = new SpannableStringBuilder(title);
                final int counterStart = titleWithCounter.length();
                titleWithCounter.append(String.valueOf(unreadCount));
                titleWithCounter.setSpan(
                        new FolderCounterSpan(unreadCount, hasUnmutedUnreadDialogs(folder)),
                        counterStart,
                        titleWithCounter.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                );
                title = titleWithCounter;
                folderItem.setContentDescription(
                        TextUtils.concat(
                                folder.isDefault() ? getString(R.string.FilterAllChats) : folder.name,
                                "\n",
                                LocaleController.formatPluralString("AccDescrUnreadCount", unreadCount)
                        )
                );
            }
            folderItem.setEmojiCacheType(folder.title_noanimate ? AnimatedEmojiDrawable.CACHE_TYPE_NOANIMATE_FOLDER : AnimatedEmojiDrawable.CACHE_TYPE_MESSAGES);
            final int color = getMessagesController().folderTags ? folder.color : -1;
            folderItem.setTextAndIcon(title, 0, new FolderDrawable(getContext(), R.drawable.msg_folders, color));
            folderItem.getTextView().setEmojiColor(getThemedColor(Theme.key_featuredStickers_addButton));
            folderItem.setMinimumWidth(160);
            folderItem.setOnClickListener(e -> {
                o.dismiss();
                openFolder(folder.id);
            });
            o.addView(folderItem, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }
//        o.setBlur(true);
        o.translate(-dp(8), -dp(4));
        o.setMaxHeight(dp(400));
        final ShapeDrawable bg = Theme.createRoundRectDrawable(dp(28), getThemedColor(Theme.key_windowBackgroundWhite));
        bg.getPaint().setShadowLayer(dp(6), 0, dp(1), Theme.multAlpha(0xFF000000, 0.15f));
        o.setScrimViewBackground(bg);
        o.setGravity(Gravity.LEFT);
        o.show();

        return true;
    }

    private boolean hasUnmutedUnreadDialogs(MessagesController.DialogFilter folder) {
        final MessagesController messagesController = getMessagesController();
        final ArrayList<TLRPC.Dialog> dialogs = folder.isDefault()
                ? messagesController.getDialogs(0)
                : messagesController.getAllDialogs();
        for (int i = 0; i < dialogs.size(); i++) {
            final TLRPC.Dialog dialog = dialogs.get(i);
            if (!folder.isDefault()) {
                long dialogId = dialog.id;
                if (DialogObject.isEncryptedDialog(dialogId)) {
                    final TLRPC.EncryptedChat encryptedChat = messagesController.getEncryptedChat(DialogObject.getEncryptedChatId(dialogId));
                    if (encryptedChat != null) {
                        dialogId = encryptedChat.user_id;
                    }
                }
                if (!folder.includesDialog(getAccountInstance(), dialogId, dialog)) {
                    continue;
                }
            }
            if ((messagesController.getDialogUnreadCount(dialog) > 0 || dialog.unread_mark)
                    && !messagesController.isDialogMuted(dialog.id, 0)) {
                return true;
            }
        }
        return false;
    }

    private class FolderCounterSpan extends ReplacementSpan {

        private static final float HEIGHT_DP = 17.333f;
        private final String count;
        private final boolean hasUnmutedUnreadDialogs;
        private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint backgroundPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float counterWidth;

        FolderCounterSpan(int count, boolean hasUnmutedUnreadDialogs) {
            this.count = String.valueOf(count);
            this.hasUnmutedUnreadDialogs = hasUnmutedUnreadDialogs;
            textPaint.setTextSize(AndroidUtilities.dpf2(11));
            textPaint.setTypeface(AndroidUtilities.bold());
            counterWidth = Math.max(dp(HEIGHT_DP - 10), textPaint.measureText(this.count)) + dp(10);
        }

        @Override
        public int getSize(@NonNull Paint paint, CharSequence text, int start, int end, @Nullable Paint.FontMetricsInt fm) {
            return (int) Math.ceil(dp(5) + counterWidth);
        }

        @Override
        public void draw(@NonNull Canvas canvas, CharSequence text, int start, int end, float x, int top, int y, int bottom, @NonNull Paint paint) {
            final float left = x + dp(5);
            final float centerY = (top + bottom) / 2f + dp(1);
            final float halfHeight = dp(HEIGHT_DP) / 2f;
            backgroundPaint.setColor(getThemedColor(
                hasUnmutedUnreadDialogs ?
                    (Theme.hasThemeKey(Theme.key_chats_tabBadgeText) ? Theme.key_chats_tabUnreadActiveBackground : Theme.key_featuredStickers_addButton) :
                    Theme.key_chats_tabUnreadUnactiveBackground
            ));
            textPaint.setColor(getThemedColor(hasUnmutedUnreadDialogs ? Theme.key_chats_tabBadgeText : Theme.key_actionBarDefault));
            AndroidUtilities.rectTmp.set(left, centerY - halfHeight, left + counterWidth, centerY + halfHeight);
            canvas.drawRoundRect(AndroidUtilities.rectTmp, halfHeight, halfHeight, backgroundPaint);
            final Paint.FontMetrics fontMetrics = textPaint.getFontMetrics();
            final float baseline = centerY - (fontMetrics.ascent + fontMetrics.descent) / 2f;
            canvas.drawText(count, left + (counterWidth - textPaint.measureText(count)) / 2f, baseline, textPaint);
        }
    }

    private void openFolder(int folderId) {
        if (viewPager.getCurrentPosition() == positionChats() && dialogsActivity != null) {
            dialogsActivity.scrollToFolder(folderId);
        } else {
            if (dialogsActivity == null) {
                prepareDialogsActivity(null);
            }
            pendingFolderId = folderId;
            selectTab(positionChats(), true);
            viewPager.scrollToPosition(positionChats());
        }
    }

    public boolean openAccountSelector(View button) {
        final ArrayList<Integer> accountNumbers = new ArrayList<>();

        accountNumbers.clear();
        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            if (UserConfig.getInstance(a).isClientActivated()) {
                accountNumbers.add(a);
            }
        }
        Collections.sort(accountNumbers, (o1, o2) -> {
            long l1 = UserConfig.getInstance(o1).loginTime;
            long l2 = UserConfig.getInstance(o2).loginTime;
            if (l1 > l2) {
                return 1;
            } else if (l1 < l2) {
                return -1;
            }
            return 0;
        });

        ItemOptions o = ItemOptions.makeOptions(this, button);
        if (UserConfig.getActivatedAccountsCount() < UserConfig.MAX_ACCOUNT_COUNT) {
            o.add(R.drawable.msg_addbot, getString(R.string.AddAccount), () -> {
                int freeAccounts = 0;
                Integer availableAccount = null;
                for (int a = UserConfig.MAX_ACCOUNT_COUNT - 1; a >= 0; a--) {
                    if (!UserConfig.getInstance(a).isClientActivated()) {
                        freeAccounts++;
                        if (availableAccount == null) {
                            availableAccount = a;
                        }
                    }
                }
                if (!UserConfig.hasPremiumOnAccounts()) {
                    freeAccounts -= (UserConfig.MAX_ACCOUNT_COUNT - UserConfig.MAX_ACCOUNT_DEFAULT_COUNT);
                }
                if (freeAccounts > 0 && availableAccount != null) {
                    int activeAccountsCount = UserConfig.getActivatedAccountsCount();

                    if (activeAccountsCount >= 4) {
                        int finalAvailableAccount = availableAccount;
                        PopupHelper.showLoginWarning(
                                getContext(), () -> presentFragment(new LoginActivity(finalAvailableAccount))
                        );
                    } else {
                        presentFragment(new LoginActivity(availableAccount));
                    }
                } else if (!UserConfig.hasPremiumOnAccounts()) {
                    showDialog(new LimitReachedBottomSheet(this, getContext(), TYPE_ACCOUNTS, currentAccount, null));
                }
            });
        }

        if (BuildConfig.DEBUG_PRIVATE_VERSION) {
            o.add(R.drawable.menu_download_round, "Dump Canvas", () -> AndroidUtilities.runOnUIThread(this::dumpCanvas, 1000));
            o.add(R.drawable.menu_feature_paid, "Test", () -> presentFragment(new NestedRecyclerCoordinatorTestActivity()));
        }

        if (accountNumbers.size() > 0) {
            if (o.getItemsCount() > 0) o.addGap();
            for (int acc : accountNumbers) {
                final int account = acc;
                final View btn = accountView(acc, currentAccount == acc);
                btn.setOnClickListener(v -> {
                    if (currentAccount == account) return;
                    o.dismiss();
                    if (LaunchActivity.instance != null) {
                        LaunchActivity.instance.switchToAccount(account, true);
                        CGBulletinCreator.INSTANCE.createSwitchAccountBulletin(account);
                    }
                });
                o.addView(btn, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48));
            }
        }

        me.s0nd3r.rustgram.plugins.PluginMenus.main(o, button.getContext(), currentAccount, getResourceProvider());
        o.addSpaceGap();
        o.add(R.drawable.tabs_reorder, getString(R.string.CP_MainTabs_Header), () -> CherrygramPreferencesNavigator.INSTANCE.createTabs(this));

        o.setBlur(true, false);
        o.translate(-dp(8), -dp(4));
        o.setGravity(Gravity.LEFT);

        final ShapeDrawable bg = Theme.createRoundRectDrawable(dp(28), getThemedColor(Theme.key_windowBackgroundWhite));
        bg.getPaint().setShadowLayer(dp(6), 0, dp(1), Theme.multAlpha(0xFF000000, 0.15f));
        o.setScrimViewBackground(bg);
        GlassPopupBackground.apply(o, getResourceProvider());
        o.show();

        HintsController.Hint.AccountSwitchHint.doNotShowAgain();

        return true;
    }

    public LinearLayout accountView(int account, boolean selected) {
        final LinearLayout btn = new LinearLayout(getContext());
        btn.setOrientation(LinearLayout.HORIZONTAL);
        ThemeBind.selectorBackground(btn, Theme.createRadSelectorDrawable(getThemedColor(Theme.key_listSelector), 0, 0), null, ThemeBind.of(Theme.key_listSelector), getResourceProvider());

        final TLRPC.User user = UserConfig.getInstance(account).getCurrentUser();

        final AvatarDrawable avatarDrawable = new AvatarDrawable();
        avatarDrawable.setInfo(user);

        final FrameLayout avatarContainer = new FrameLayout(getContext()) {
            private final Paint selectedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override
            protected void dispatchDraw(@NonNull Canvas canvas) {
                if (selected) {
                    selectedPaint.setStyle(Paint.Style.STROKE);
                    selectedPaint.setStrokeWidth(dp(1.33f));
                    selectedPaint.setColor(getThemedColor(Theme.key_featuredStickers_addButton));
                    canvas.drawCircle(getWidth() / 2.0f, getHeight() / 2.0f, dp(16), selectedPaint);
                }
                super.dispatchDraw(canvas);
            }
        };
        btn.addView(avatarContainer, LayoutHelper.createLinear(34, 34, Gravity.CENTER_VERTICAL, 12, 0, 0, 0));

        final BackupImageView avatarView = new BackupImageView(getContext());
        if (selected) {
            avatarView.setScaleX(0.833f);
            avatarView.setScaleY(0.833f);
        }
        avatarView.setRoundRadius(dp(16));
        avatarView.getImageReceiver().setCurrentAccount(account);
        avatarView.setForUserOrChat(user, avatarDrawable);
        avatarContainer.addView(avatarView, LayoutHelper.createLinear(32, 32, Gravity.CENTER, 1, 1, 1, 1));

        final TextView textView = new TextView(getContext());
        textView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        ThemeBind.textColor(textView, Theme.key_dialogTextBlack, getResourceProvider());
        textView.setMaxLines(2);
        textView.setEllipsize(TextUtils.TruncateAt.END);

        CharSequence name = UserObject.getUserName(user);
        final int unreadCount = MessagesStorage.getInstance(account).getMainUnreadCount();

        if (unreadCount > 0) {
            SpannableStringBuilder nameWithCounter = new SpannableStringBuilder(name);
            final int counterStart = nameWithCounter.length();
            nameWithCounter.append(String.valueOf(unreadCount));

            nameWithCounter.setSpan(
                    new FolderCounterSpan(unreadCount, true),
                    counterStart,
                    nameWithCounter.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            );
            textView.setText(nameWithCounter);
        } else {
            textView.setText(name);
        }
        btn.addView(textView, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f, Gravity.CENTER_VERTICAL, 13, 0, 14, 0));

        return btn;
    }

    @Override
    protected void onViewPagerScrollEnd() {
        if (tabsView != null) {
            selectTab(viewPager.getCurrentPosition(), true);
            setGestureSelectedOverride(0, false);
        }
        blur3_invalidateBlur();

        if (viewPager != null) {
            final int currentPosition = viewPager.getCurrentPosition();
            checkReplacedFragments(true);
            /*if (currentPosition != POSITION_PROFILE) {
                dropFragmentAtPosition(POSITION_PROFILE);
            }*/

            int profilePos = getTabPosition(MainTabsManager.TabType.PROFILE);
            if (profilePos != -1 && currentPosition != profilePos) {
                dropFragmentAtPosition(profilePos);
            }
            if (pendingFolderId != null && currentPosition == positionChats() && dialogsActivity != null) {
                dialogsActivity.scrollToFolder(pendingFolderId);
                pendingFolderId = null;
            }
        }
        if (optionalTabsPending) {
            // the pager is still ending its scroll: the pages swap after that
            optionalTabsPending = false;
            AndroidUtilities.runOnUIThread(this::checkOptionalTabs);
        }
    }

    @Override
    protected void onViewPagerTabAnimationUpdate(boolean manual) {
        final boolean isDragByGesture = !manual;

        if (tabsView != null) {
            final float position = viewPager.getPositionAnimated();
            setGestureSelectedOverride(position, isDragByGesture);
            if (isDragByGesture) {
                selectTab(Math.round(position), true);
            }
        }

        checkUi_fadeView();
        blur3_invalidateBlur();
        contentView.invalidate();
    }


    @Override
    protected int getFragmentsCount() {
//        return TABS_COUNT;
        return getTabTypes().size();
    }

    @Override
    protected int getStartPosition() {
//        return positionChats();
//        return MainTabsManager.getPosition(MainTabsManager.TabType.CHATS);
        int start = getTabPosition(MainTabsManager.TabType.CHATS);
        return start != -1 ? start : 0;
    }

    private DialogsActivity dialogsActivity;

    @Override
    public boolean onBackPressed(boolean invoked) {
        final boolean result = super.onBackPressed(invoked);
        if (result) {
            final int startPosition = getStartPosition();
            if (viewPager.getCurrentPosition() != startPosition) {
                if (invoked) {
                    viewPager.scrollToPosition(startPosition);
                }
                return false;
            }
        }
        return result;
    }

    public DialogsActivity prepareDialogsActivity(Bundle bundle) {
        if (bundle == null) {
            bundle = new Bundle();
        }

        bundle.putBoolean("hasMainTabs", true);
        dialogsActivity = new DialogsActivity(bundle);
        dialogsActivity.setMainTabsActivityController(new MainTabsActivityControllerImpl());
//        putFragmentAtPosition(positionChats(), dialogsActivity);

        putFragmentAtPosition(getTabPosition(MainTabsManager.TabType.CHATS), dialogsActivity);
        return dialogsActivity;
    }

    /*@Override
    protected BaseFragment createBaseFragmentAt(int position) {
        if (position == positionNewsOrContacts()) {
            if (newsTabShown) {
                return new NewsActivity();
            }
            Bundle args = new Bundle();
            args.putBoolean("needPhonebook", true);
            args.putBoolean("needFinishFragment", false);
            args.putBoolean("hasMainTabs", true);
            return new ContactsActivity(args);
        } else if (position == POSITION_CALLS_OR_SETTINGS) {
            if (callsTabShown) {
                Bundle args = new Bundle();
                args.putBoolean("needFinishFragment", false);
                args.putBoolean("hasMainTabs", true);
                return new CallLogActivity(args);
            }
            Bundle args = new Bundle();
            args.putBoolean("hasMainTabs", true);
            return new SettingsActivity(args);
        } else if (position == positionChats()) {
            Bundle args = new Bundle();
            args.putBoolean("hasMainTabs", true);
            dialogsActivity = new DialogsActivity(args);
            dialogsActivity.setMainTabsActivityController(new MainTabsActivityControllerImpl());
            return dialogsActivity;
        } else if (position == POSITION_PROFILE) {
            Bundle args = new Bundle();
            args.putLong("user_id", UserConfig.getInstance(currentAccount).getClientUserId());
            args.putBoolean("my_profile", true);
            // args.putBoolean("expandPhoto", true);
            args.putBoolean("hasMainTabs", true);
            return new ProfileActivity(args);
        }
        return null;
    }*/

    /** [NEWS-PREVIEW] A tab (News) hides the tab bar while its preview stands over the blurred screen. */
    public void setTabsVisibleByTab(boolean visible) {
        animatorTabsVisible.setValue(visible, true);
    }

    public DialogsActivity getDialogsActivity() {
        return dialogsActivity;
    }

    /* */

    public GlassTabView[] tabs;

    /*public void selectTab(int position, boolean animated) {
        for (int a = 0; a < tabs.length; a++) {
            GlassTabView tab = tabs[a];
            tab.setSelected(indexToPosition(a) == position, animated);
        }
    }

    public void setGestureSelectedOverride(float animatedPosition, boolean allow) {
        for (int index = 0; index < tabs.length; index++) {
            final int position = indexToPosition(index);
            final float visibility = Math.max(0, 1f - Math.abs(position - animatedPosition));
            tabs[index].setGestureSelectedOverride(visibility, allow);
        }
        tabsView.invalidate();
    }*/


    /* * */

    public interface TabFragmentDelegate {
        default boolean canParentTabsSlide(MotionEvent ev, boolean forward) {
            return false;
        }

        default void onParentScrollToTop() {

        }

        default void onParentTabAppear() {

        }

        default GlassSourceRenderNode getGlassSource() {
            return null;
        }

        default GlassSourceRenderNode getFrostedGlassSource() {
            return null;
        }
    }

    @Override
    protected boolean canScrollForward(MotionEvent ev) {
        return canScrollInternal(ev, true);
    }

    @Override
    protected boolean canScrollBackward(MotionEvent ev) {
        return canScrollInternal(ev, false);
    }

    private boolean canScrollInternal(MotionEvent ev, boolean forward) {
        final BaseFragment fragment = getCurrentVisibleFragment();

        if (CherrygramAppearanceConfig.INSTANCE.getShowMainTabs()) {
            if (fragment instanceof TabFragmentDelegate) {
                final TabFragmentDelegate delegate = (TabFragmentDelegate) fragment;
                return delegate.canParentTabsSlide(ev, forward);
            }
        } else {
            if (CherrygramAppearanceConfig.INSTANCE.getOpenSettingsBySwipe()) {

                if (fragment instanceof SettingsActivity) {
                    return forward;
                }

                if (fragment instanceof DialogsActivity) {
                    if (!forward && getDialogsActivity() != null) {

                        boolean isFirstTab = getDialogsActivity().getFilterTabsView() != null && getDialogsActivity().getFilterTabsView().isFirstTab();
                        boolean isTopic = getDialogsActivity().getRightSlidingProgress() > 0.5f;
                        boolean inSearchMode = getDialogsActivity().searching || getDialogsActivity().searchIsShowed;

                        return isFirstTab && !isTopic && !inSearchMode;
                    }
                }
            }
        }
        return false;
    }


    /* * */

    private int navigationBarHeight;
    private int insetLeft;
    private int insetRight;

    @NonNull
    @Override
    protected WindowInsetsCompat onApplyWindowInsets(@NonNull View v, @NonNull WindowInsetsCompat insets) {
        final Insets systemInsets = AndroidUtilities.getDefaultWindowInsets(insets, false);

        insetLeft = systemInsets.left;
        insetRight = systemInsets.right;

        navigationBarHeight = systemInsets.bottom;
        updateMiuixInsets(v, insets);
        final boolean isUpdateLayoutVisible = updateLayoutWrapper.isUpdateLayoutVisible();
        final int updateLayoutHeight = isUpdateLayoutVisible ? dp(UpdateLayoutWrapper.HEIGHT) : 0;
        updateLayoutWrapper.setPadding(0, 0, 0, navigationBarHeight);

        ViewGroup.MarginLayoutParams lp;
        {
            final int height = navigationBarHeight + updateLayoutHeight + dp(DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS);
            lp = (ViewGroup.MarginLayoutParams) fadeView.getLayoutParams();
            if (lp.height != height) {
                lp.height = height;
                fadeView.setLayoutParams(lp);
            }
        }
        {
            int bottomMargin = isUpdateLayoutVisible ? (navigationBarHeight + updateLayoutHeight) : 0;
            if (tabletLayout) {
                bottomMargin = Math.max(bottomMargin, navigationBarHeight + dp(DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS));
            }
            lp = (ViewGroup.MarginLayoutParams) viewPager.getLayoutParams();
            if (lp.bottomMargin != bottomMargin || lp.leftMargin != systemInsets.left || lp.rightMargin != systemInsets.right) {
                lp.leftMargin = systemInsets.left;
                lp.rightMargin = systemInsets.right;
                lp.bottomMargin = bottomMargin;
                viewPager.setLayoutParams(lp);
            }
        }

        tabsViewWrapper.setPadding(systemInsets.left, 0, systemInsets.right, navigationBarHeight);

        final WindowInsetsCompat consumed = isUpdateLayoutVisible ?
            insets.inset(0, 0, 0, navigationBarHeight) : insets;

        checkUi_tabsPosition();
        checkUi_fadeView();

        return super.onApplyWindowInsets(v, consumed);
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.notificationsCountUpdated || id == NotificationCenter.updateInterfaces) {
            checkUnreadCount(fragmentView != null && fragmentView.isAttachedToWindow());
        } else if (id == NotificationCenter.appUpdateLoading) {
            if (updateLayout != null) {
                updateLayout.updateFileProgress(null);
                updateLayout.updateAppUpdateViews(currentAccount, true);
            }
        } else if (id == NotificationCenter.fileLoaded) {
            String path = (String) args[0];
            if (SharedConfig.isAppUpdateAvailable()) {
                String name = FileLoader.getAttachFileName(SharedConfig.pendingAppUpdate.document);
                if (name.equals(path) && updateLayout != null) {
                    updateLayout.updateAppUpdateViews(currentAccount, true);
                }
            }
        } else if (id == NotificationCenter.fileLoadFailed) {
            String path = (String) args[0];
            if (SharedConfig.isAppUpdateAvailable()) {
                String name = FileLoader.getAttachFileName(SharedConfig.pendingAppUpdate.document);
                if (name.equals(path) && updateLayout != null) {
                    updateLayout.updateAppUpdateViews(currentAccount, true);
                }
            }
        } else if (id == NotificationCenter.fileLoadProgressChanged) {
            if (updateLayout != null) {
                updateLayout.updateFileProgress(args);
            }
        } else if (id == NotificationCenter.appUpdateAvailable) {
            if (updateLayout != null && LaunchActivity.instance != null) {
                updateLayout.updateAppUpdateViews(currentAccount, LaunchActivity.instance.getMainFragmentsStackSize() == 1);
            }
        } else if (id == NotificationCenter.needSetDayNightTheme) {
            clearAllHiddenFragments();
        } else if (id == NotificationCenter.mainUserInfoChanged) {
            if (tabs != null) {
                for (GlassTabView tab : tabs) {
                    if (tab != null) {
                        tab.updateUserAvatar(currentAccount);
                    }
                }
            }
        } else if (id == NotificationCenter.contactsPermissionBadgeCheck) {
            checkContactsTabBadge();
        } else if (id == NotificationCenter.appConfigUpdated || id == NotificationCenter.currentUserPremiumStatusChanged || id == NotificationCenter.callTabsVisibleToggled || id == NotificationCenter.cgTabsUpdated) {
            checkOptionalTabs();
        }
    }

    /** News or Contacts, Calls or Settings: the tabs and their pages follow the news_feed app config and the user's Calls tab setting. */
    private void checkOptionalTabs() {
        /*final boolean news = getMessagesController().newsFeedAllowed();
        final boolean calls = getMessagesController().callsTabShown();
        final boolean newsChanged = news != newsTabShown, callsChanged = calls != callsTabShown;
        if (!newsChanged && !callsChanged) {
            return;
        }
        if (destroyed) {
            return; // a deferred check after the tabs were closed
        }
        if (newsChanged && fragmentView != null && viewPager != null && (viewPager.isTouch() || viewPager.isManualScrolling())) {
            // News moves Chats between the first and the second page: the pages swap only while the pager rests. A second
            // page left from a drag the pager refused doesn't hold it up: setPosition() removes it.
            optionalTabsPending = true;
            return;
        }
        newsTabShown = news;
        callsTabShown = calls;
        if (newsChanged) {
            // Chats and the page that was News or Contacts change places, each with its fragment (Chats keeps its state
            // and stays on screen if it was); then that page, of the wrong kind now, is replaced as Calls or Settings is.
            swapFragmentPositions(0, 1);
            final boolean replaceFirst = replaceFragmentAtPosition[0];
            replaceFragmentAtPosition[0] = replaceFragmentAtPosition[1];
            replaceFragmentAtPosition[1] = replaceFirst;
            replaceFragmentAtPosition[positionNewsOrContacts()] = true;
        }
        if (callsChanged) replaceFragmentAtPosition[POSITION_CALLS_OR_SETTINGS] = true;
        if (fragmentView != null && tabsView != null) {
            checkUi_optionalTabsVisible(fragmentView.isAttachedToWindow());
            checkContactsTabBadge();
            if (newsChanged) selectTab(viewPager.getCurrentPosition(), false);

        }
        checkReplacedFragments(false);*/

        final List<MainTabsManager.TabType> newTabTypes = MainTabsManager.INSTANCE.getEnabledTabTypes(currentAccount);
        if (newTabTypes.equals(getTabTypes()) || destroyed) {
            return;
        }
        if (fragmentView == null || viewPager == null) {
            return;
        }
        if (viewPager.isTouch() || viewPager.isManualScrolling()) {
            optionalTabsPending = true; // applied at the scroll's end
            return;
        }
        final int currentPosition = viewPager.getCurrentPosition();
        if (!newTabTypes.contains(getTabTypes().get(currentPosition))) {
            replaceFragmentAtPosition[currentPosition] = true;
            optionalTabsPending = true;
            checkReplacedFragments(false);
            return;
        }
        resetStyleNavigationForTabChange();
        final int newPosition = applyTabTypes(newTabTypes, currentPosition);
        viewPager.setPosition(newPosition);
        if (tabsView != null) {
            tabsView.removeAllViews();
            updateTabs();
            updateNavigationStyle();
            selectTab(newPosition, false);
            checkContactsTabBadge();
            checkUnreadCount(false);
            tabsView.post(() -> {
                if (materialNavigation != null) materialNavigation.syncSlots(tabsView);
            });
        }
    }

    private void resetStyleNavigationForTabChange() {
        cancelMiuixTouch();
        // Cancel before replacing either native targets or their Compose projection.
        final long now = android.os.SystemClock.uptimeMillis();
        final MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0, 0, 0);
        if (tabsView != null) tabsView.dispatchTouchEvent(cancel);
        if (searchButton != null) searchButton.dispatchTouchEvent(cancel);
        if (styleNavigation != null) styleNavigation.getView().dispatchTouchEvent(cancel);
        cancel.recycle();
        if (styleNavigation != null) {
            releaseTabCaptures();
            AndroidUtilities.removeFromParent(styleNavigation.getView());
            styleNavigation = null;
        }
        removeMaterialLayer();
    }

    /**
     * Drops the pages marked in {@link #replaceFragmentAtPosition}: each is made anew, of its new kind, when it is next opened.
     * A page is never dropped while the pager shows it: the one the pager rests on first gives way to Chats, and while the pager
     * moves (a swipe, or a scroll to a tab, may hold the page as one of its two) the scroll's end comes back here.
     */
    private void checkReplacedFragments(boolean fromScrollEnd) {
        if (fragmentView == null || viewPager == null) {
            // no views: the pager made with them binds the new page
            for (int position = 0; position < replaceFragmentAtPosition.length; position++) {
                if (replaceFragmentAtPosition[position]) {
                    dropFragmentAtPosition(position);
                    replaceFragmentAtPosition[position] = false;
                }
            }
            return;
        }
        if (viewPager.isTouch() || viewPager.isManualScrolling() || viewPager.getViewPages()[1] != null) {
            return;
        }
        final int currentPosition = viewPager.getCurrentPosition();
        for (int position = 0; position < replaceFragmentAtPosition.length; position++) {
            if (!replaceFragmentAtPosition[position]) {
                continue;
            }
            if (currentPosition != position) {
                dropFragmentAtPosition(position);
                replaceFragmentAtPosition[position] = false;
            } else if (fromScrollEnd) {
                // the pager is still ending its scroll: it starts the next one after that
                AndroidUtilities.runOnUIThread(() -> checkReplacedFragments(false));
            } else {
                viewPager.scrollToPosition(positionChats());
                selectTab(positionChats(), true);
            }
        }
    }

    private void checkUi_optionalTabsVisible(boolean animated) {
        if (tabsView != null) {
            tabsView.setViewVisible(tabs[INDEX_NEWS], newsTabShown, animated);
            tabsView.setViewVisible(tabs[INDEX_CONTACTS], !newsTabShown, animated);
            tabsView.setViewVisible(tabs[INDEX_SETTINGS], !callsTabShown, animated);
            tabsView.setViewVisible(tabs[INDEX_CALLS], callsTabShown, animated);
        }
    }

    private NotificationCenter.ObserversGroup observersGroup;

    @Override
    public boolean onFragmentCreate() {
        observersGroup = NotificationCenter.getInstance(currentAccount)
            .createObserversGroup(this)
            .add(NotificationCenter.fileLoaded)
            .add(NotificationCenter.fileLoadProgressChanged)
            .add(NotificationCenter.fileLoadFailed)
            .add(NotificationCenter.notificationsCountUpdated)
            .add(NotificationCenter.updateInterfaces)
            .add(NotificationCenter.mainUserInfoChanged)
            .add(NotificationCenter.contactsPermissionBadgeCheck)
            .add(NotificationCenter.appConfigUpdated)
            .add(NotificationCenter.currentUserPremiumStatusChanged)
            .add(NotificationCenter.callTabsVisibleToggled)
            .addGlobal(NotificationCenter.cgTabsUpdated)
            .addGlobal(NotificationCenter.appUpdateAvailable)
            .addGlobal(NotificationCenter.appUpdateLoading)
            .addGlobal(NotificationCenter.needSetDayNightTheme);

        // newsTabShown and callsTabShown are set in the constructor (Chats may already be placed); a change since then
        // goes through checkOptionalTabs(), which moves the pages with them
        checkOptionalTabs();

        return super.onFragmentCreate();
    }

    private boolean destroyed;

    @Override
    public void onFragmentDestroy() {
        cancelMiuixTouch();
        if (styleNavigation != null) releaseTabCaptures();
        destroyed = true;
        Bulletin.removeDelegate(this);
        Bulletin.removeDelegate(contentView);

        if (observersGroup != null) {
            observersGroup.removeAllObservers();
            observersGroup = null;
        }

        super.onFragmentDestroy();
    }

    @Override
    public void onFactorChanged(int id, float factor, float fraction, FactorAnimator callee) {
        if (id == ANIMATOR_ID_TABS_VISIBLE) {
            checkUi_tabsPosition();
            checkUi_fadeView();
        }
    }

    private void checkUi_fadeView() {
        if (viewPager == null || fadeView == null) {
            return;
        }

        int profilePos = getTabPosition(MainTabsManager.TabType.PROFILE);

        final float animatedPosition = viewPager.getPositionAnimated();
        final float isProfile = 1f - MathUtils.clamp(Math.abs(profilePos - animatedPosition), 0, 1);
        final float hide = 1f - AndroidUtilities.getNavigationBarThirdButtonsFactor(0, 1f, navigationBarHeight);
        float alpha = (1f - isProfile * hide) * animatorTabsVisible.getFloatValue();
        if (tabletLayout) {
            alpha = 0.0f;
        }

        fadeView.setAlpha(alpha);
        fadeView.setTranslationY(isProfile * dp(48));
        fadeView.setVisibility(styleNavigation == null && alpha > 0 ? View.VISIBLE : View.GONE);
    }

    private void checkUi_tabsPosition() {
        final View nativeTabsView = tabsContainer != null ? tabsContainer : tabsView;
        if (tabsViewWrapper == null) return;

        final boolean isUpdateLayoutVisible = updateLayoutWrapper.isUpdateLayoutVisible();
        final int updateLayoutHeight = isUpdateLayoutVisible ? dp(UpdateLayoutWrapper.HEIGHT) : 0;
        final int normalY = -(updateLayoutHeight);
        final int hiddenY = normalY + dp(40);

        final float factor = animatorTabsVisible.getFloatValue();
        if (styleNavigation != null && factor <= 0.9f) cancelMiuixTouch();
        tabsViewWrapper.setTranslationY(lerp(hiddenY, normalY, factor));
        tabsViewWrapper.setVisibility(styleNavigation != null ? View.INVISIBLE : factor > 0 ? View.VISIBLE : View.GONE);
        tabsViewWrapper.setAlpha(1f);
        nativeTabsView.setClickable(factor > 0.9f);
        nativeTabsView.setEnabled(factor > 0.9f);
        View finalTabsView = nativeTabsView;
        if (styleNavigation != null) {
            // Keep the glass tabs laid out as anchors for the original long-press menus.
            finalTabsView = styleNavigation.getView();
            if (factor <= 0 && finalTabsView.getVisibility() != View.GONE) {
                cancelMiuixTouch();
                releaseTabCaptures();
            }
            contentView.invalidate();
        }

        // Styled overlays are siblings of the inset-owning native wrapper.
        // Only the wrapper consumes system navigation insets for the native bar.
        if (styleNavigation != null) finalTabsView.setTranslationY(lerp(hiddenY, normalY, factor));
        finalTabsView.setClickable(factor > 0.9f);
        finalTabsView.setEnabled(factor > 0.9f);
        if (materialLayer != null) {
            materialLayer.setTranslationY(lerp(hiddenY, normalY, factor) - navigationBarHeight);
            materialLayer.setAlpha(factor);
            materialLayer.setVisibility(factor > 0 ? View.VISIBLE : View.GONE);
        }
        finalTabsView.setAlpha(factor);
        finalTabsView.setVisibility(factor > 0 ? View.VISIBLE : View.GONE);
    }

    private void checkUi_callTabVisible(boolean callTabsVisible, boolean animated) {
        /*if (tabsView != null) {
            tabsView.setViewVisible(tabs[INDEX_SETTINGS], !callTabsVisible, animated);
            tabsView.setViewVisible(tabs[INDEX_CALLS], callTabsVisible, animated);
        }*/
    }

    @Override
    public ArrayList<ThemeDescription> getThemeDescriptions() {
        ArrayList<ThemeDescription> themeDescriptions = super.getThemeDescriptions();

        ThemeDescription.ThemeDescriptionDelegate cellDelegate = this::blur3_updateColors;

        return themeDescriptions;
    }

    /* * */

    private class MainTabsActivityControllerImpl implements MainTabsActivityController {
        @Override
        public void setTabsVisible(boolean visible) {
            animatorTabsVisible.setValue(visible, true);
        }
    }


    /* Slide */

    @Override
    public boolean canBeginSlide() {
        final BaseFragment fragment = getCurrentVisibleFragment();
        return fragment != null && fragment.canBeginSlide();
    }

    @Override
    public void onBeginSlide() {
        super.onBeginSlide();
        final BaseFragment fragment = getCurrentVisibleFragment();
        if (fragment != null) {
            fragment.onBeginSlide();
        }
    }

    @Override
    public void onSlideProgress(boolean isOpen, float progress) {
        final BaseFragment fragment = getCurrentVisibleFragment();
        if (fragment != null) {
            fragment.onSlideProgress(isOpen, progress);
        }
    }

    @Override
    public Animator getCustomSlideTransition(boolean topFragment, boolean backAnimation, float distanceToMove) {
        final BaseFragment fragment = getCurrentVisibleFragment();
        return fragment != null ? fragment.getCustomSlideTransition(topFragment, backAnimation, distanceToMove) : null;
    }

    @Override
    public void prepareFragmentToSlide(boolean topFragment, boolean beginSlide) {
        final BaseFragment fragment = getCurrentVisibleFragment();
        if (fragment != null) {
            fragment.prepareFragmentToSlide(topFragment, beginSlide);
        }
    }


    private HintView2 accountSwitchHint;
    private boolean accountSwitchHintShown;

    private void showAccountChangeHint() {
        if (accountSwitchHintShown || getTabPosition(MainTabsManager.TabType.PROFILE) == -1) return;

        if (accountSwitchHint == null && HintsController.Hint.AccountSwitchHint.show()) {
            AndroidUtilities.runOnUIThread(() -> {
                if (getContext() == null || tabs == null) return;

                View v = null;

                int profilePos = getTabPosition(MainTabsManager.TabType.PROFILE);
                if (profilePos != -1 && tabsView != null && tabs.length > profilePos && tabs[profilePos] != null) {
                    v = tabs[profilePos];
                }

                if (v == null) return;

                final float translate = (contentView.getWidth() - ((tabsView.getX() + v.getX()) + v.getWidth()) + v.getWidth() / 2f) / AndroidUtilities.density;

                accountSwitchHint = new HintView2(getContext(), HintView2.DIRECTION_BOTTOM);
                accountSwitchHint.setTranslationY(-navigationBarHeight + dp(4));
                accountSwitchHint.setPadding(dp(7.33f), 0, dp(7.33f), 0);
                accountSwitchHint.setMultilineText(false);
                accountSwitchHint.setCloseButton(true);
                accountSwitchHint.setText(getString(R.string.SwitchAccountHint));
                accountSwitchHint.setJoint(1, -translate + 7.33f);
                contentView.addView(accountSwitchHint, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 100, Gravity.BOTTOM | Gravity.FILL_HORIZONTAL, 0, 0, 0, DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS));
                accountSwitchHint.setOnHiddenListener(() -> AndroidUtilities.removeFromParent(accountSwitchHint));
                accountSwitchHint.setDuration(8000);
                accountSwitchHint.show();

                HintsController.Hint.AccountSwitchHint.increment();
            }, 1500);
        }

        accountSwitchHintShown = true;
    }


    /* * */

    private final @NonNull GlassSourceColor iBlur3SourceColor;
    private final @Nullable GlassSourceRenderNode iBlur3SourceTabGlass;
    private final @Nullable GlassSourceRenderNode iBlur3SourceTabFrosted;

    /** The one the tabs draw now; null with the blur off, they are on the color then. */
    @Nullable
    private GlassSourceRenderNode getActiveTabSource() {
        if (styleNavigation != null) return canBlurMiuixBar() ? iBlur3SourceTabFrosted : null;
        final GlassSettings settings = GlassEngine.getCurrentGlassSettings();
        if (!settings.isBlurEnabled) {
            return null;
        }
        if (settings.isLiquidGlassEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && iBlur3SourceTabGlass != null) {
            return iBlur3SourceTabGlass;
        }
        return iBlur3SourceTabFrosted;
    }

    private final RectF fragmentPosition = new RectF();
    private final RectF tabsCapturePosition = new RectF();
    private final Runnable onFragmentGlassCaptured = this::blur3_onFragmentGlassCaptured;
    private boolean miuixCapturing;
    private int miuixBlurRadius;
    private final RectF miuixBarBounds = new RectF();
    private final Path miuixBarClip = new Path();
    private final Paint miuixLightGlass = createGlassFilter(5);
    private final Paint miuixDarkGlass = createGlassFilter(26);

    private static Paint createGlassFilter(int subtract) {
        // The first glass layer is black PlusDarker. Subtract its alpha from
        // each channel before compositing the remaining two material layers.
        final Paint paint = new Paint();
        paint.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[] {
                1, 0, 0, 0, -subtract,
                0, 1, 0, 0, -subtract,
                0, 0, 1, 0, -subtract,
                0, 0, 0, 1, 0
        }));
        return paint;
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private boolean drawMiuixGlass(Canvas canvas, int top, int bottom, int width) {
        if (!canBlurMiuixBar()) return false;
        final boolean dark = resourceProvider != null ? resourceProvider.isDark() : Theme.isCurrentThemeDark();
        final int layer = canvas.saveLayer(miuixBarBounds, dark ? miuixDarkGlass : miuixLightGlass);
        final boolean captured;
        try {
            captured = drawMiuixStrip(canvas, top, bottom, width);
        } finally {
            canvas.restoreToCount(layer);
        }
        if (!captured) return false;
        canvas.drawColor(dark ? 0x66565656 : 0x99FFFFFF,
                dark ? android.graphics.BlendMode.LUMINOSITY : android.graphics.BlendMode.SOFT_LIGHT);
        final int dynamicSurface = InterfaceStyle.miuixDynamicSurface(dark);
        if (dynamicSurface != 0) {
            canvas.drawColor(ColorUtils.setAlphaComponent(dynamicSurface, 153));
        } else {
            canvas.drawColor(dark ? 0x993F3F3F : 0x66FFFFFF,
                    dark ? android.graphics.BlendMode.OVERLAY : android.graphics.BlendMode.HARD_LIGHT);
        }
        return true;
    }

    private void releaseTabCaptures() {
        miuixCapturing = false;
        if (iBlur3SourceTabFrosted == null) return;
        if (miuixBlurRadius != 0) {
            iBlur3SourceTabFrosted.setBlur(0);
            // Drop the reference to the pager display list when leaving this capture path.
            if (!iBlur3SourceTabFrosted.inRecording()) {
                iBlur3SourceTabFrosted.beginRecording(1, 1);
                iBlur3SourceTabFrosted.endRecording();
            }
            miuixBlurRadius = 0;
        }
        for (int i = 0; i < fragmentsArr.size(); i++) {
            BaseFragment fragment = fragmentsArr.valueAt(i).fragment;
            if (fragment instanceof TabFragmentDelegate) fragment.setParentGlass(null, null);
        }
        iBlur3SourceTabFrosted.invalidateRenderer();
    }

    private boolean canBlurMiuixBar() {
        final boolean dark = resourceProvider != null ? resourceProvider.isDark() : Theme.isCurrentThemeDark();
        final boolean disabledForTheme = dark
                ? getMessagesController().config.disableBlurInDarkTheme.get()
                : getMessagesController().config.disableBlurInLightTheme.get();
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && iBlur3SourceTabFrosted != null
                && contentView != null && contentView.isAttachedToWindow() && contentView.isHardwareAccelerated()
                && !isPaused() && animatorTabsVisible.getFloatValue() > 0f
                && SharedConfig.canBlurChat() && (LiteMode.getValue() & LiteMode.FLAG_CHAT_BLUR) != 0
                && !disabledForTheme;
    }

    private int miuixSurface() {
        // Use the navigation surface mapped by the active palette.
        return ColorUtils.setAlphaComponent(getThemedColor(Theme.key_glass_targetMainTabs), 255);
    }

    // Record the pager directly. Replaying its cached parent node in a second render tree
    // can leave the filtered layer stale when content changes below the navigation bar.
    @RequiresApi(Build.VERSION_CODES.S)
    private boolean drawMiuixStrip(Canvas canvas, int top, int bottom, int width) {
        final GlassSourceRenderNode source = getActiveTabSource();
        if (source == null || source.inRecording() || viewPager == null || !viewPager.isShown()
                || viewPager.getAlpha() <= 0 || width <= 0 || bottom <= top) return false;
        boolean visible = false;
        for (int i = 0; i < fragmentsArr.size(); i++) {
            View page = fragmentsArr.valueAt(i).fragment.fragmentView;
            if (page != null && page.isAttachedToWindow() && page.isShown() && getPagerChildIndex(page) >= 0
                    && getAlphaInContentView(page) > 0
                    && ViewPositionWatcher.computeRectInParent(page, contentView, fragmentPosition)
                    && fragmentPosition.intersects(0, top, width, bottom)) {
                visible = true;
                break;
            }
        }
        if (!visible) return false;

        final int scale = 4;
        final int radius = dp(MiuixTokens.GLASS_BLUR_RADIUS);
        final int origin = Math.max(0, top - radius * 2);
        final int w = (width + scale - 1) / scale;
        final int h = (Math.min(contentView.getHeight(), bottom + radius * 2) - origin + scale - 1) / scale;
        if (h <= 0) return false;
        source.updateLiveBlur(radius / (float) scale);
        miuixBlurRadius = radius;
        Canvas strip = source.beginRecording(w, h);
        try {
            strip.drawColor(miuixSurface());
            strip.scale(1f / scale, 1f / scale);
            strip.translate(viewPager.getLeft(), viewPager.getTop() - origin);
            strip.concat(viewPager.getMatrix());
            strip.clipRect(0, 0, viewPager.getWidth(), viewPager.getHeight());
            // ViewGroup.draw records the current child nodes and its overlay without
            // drawing the sibling navigation controls or re-entering the parent.
            viewPager.draw(strip);
        } finally {
            source.endRecording();
        }
        if (source.needUpdateDisplayList(w, h)) return false;
        canvas.save();
        canvas.translate(0, origin);
        canvas.scale(scale, scale);
        source.draw(canvas, 0, 0, w, h);
        canvas.restore();
        return true;
    }

    private void drawMiuixBackground(Canvas canvas, View bar) {
        final float alpha = bar.getAlpha();
        if (alpha <= 0 || bar.getHeight() == 0 || !bar.isShown()) {
            if (miuixCapturing) releaseTabCaptures();
            return;
        }
        final int surface = miuixSurface();
        final int top = Math.round(bar.getY());
        final int bottom = Math.min(contentView.getHeight(), top + bar.getHeight() - bar.getPaddingBottom());
        final int width = contentView.getWidth();
        final float left = bar.getX() + bar.getPaddingLeft();
        final float right = bar.getX() + bar.getWidth() - bar.getPaddingRight();
        if (right <= left || bottom <= top) return;
        miuixBarBounds.set(left, top, right, bottom);
        miuixBarClip.rewind();
        final float radius = miuixBarBounds.height() * 0.5f;
        miuixBarClip.addRoundRect(miuixBarBounds, radius, radius, Path.Direction.CW);
        final int save = canvas.save();
        canvas.clipPath(miuixBarClip);
        if (alpha < 1f) canvas.saveLayerAlpha(0, top, width, bottom, Math.round(alpha * 255));
        miuixCapturing = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canvas.isHardwareAccelerated()
                && drawMiuixGlass(canvas, top, bottom, width);
        // An opaque surface keeps labels legible when capture is unavailable.
        if (!miuixCapturing) {
            if (miuixBlurRadius != 0) releaseTabCaptures();
            canvas.drawColor(surface);
        }
        canvas.restoreToCount(save);
    }

    private void blur3_onFragmentGlassCaptured() {
        if (fragmentView == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && iBlur3SourceTabGlass != null) {
            iBlur3SourceTabGlass.invalidateRenderer();
            iBlur3SourceTabFrosted.invalidateRenderer();
            iBlur3SourceTabGlass.invalidateDisplayListForDrawables();
            iBlur3SourceTabFrosted.invalidateDisplayListForDrawables();
            blur3_invalidateBlur();
            if (tabsView != null) tabsView.invalidate();
            if (searchButton != null) searchButton.invalidate();
        }
    }

    /** The tabs go to the capture of the page under them: the full width, the place of the shown tabs whatever they do. */
    private void blur3_updateFragmentsGlass() {
        if (fragmentView == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S || iBlur3SourceTabGlass == null || contentView == null) {
            return;
        }

        if (styleNavigation != null) return;
        final int updateLayoutHeight = updateLayoutWrapper != null && updateLayoutWrapper.isUpdateLayoutVisible() ? dp(UpdateLayoutWrapper.HEIGHT) : 0;
        final int barBottom = contentView.getHeight() - navigationBarHeight - updateLayoutHeight;
        final int bottom = barBottom - dp(DialogsActivity.MAIN_TABS_MARGIN);
        final int top = bottom - dp(DialogsActivity.MAIN_TABS_HEIGHT);

        for (int a = 0, N = fragmentsArr.size(); a < N; a++) {
            final BaseFragment fragment = fragmentsArr.valueAt(a).fragment;
            final View view = fragment.fragmentView;
            if (view == null || view.getWidth() <= 0 || !(fragment instanceof TabFragmentDelegate)) {
                continue;
            }
            if (top >= view.getHeight()) {
                fragment.setParentGlass(null, null);
            } else {
                tabsCapturePosition.set(0, top - dp(1), view.getWidth(), bottom + dp(1));
                fragment.setParentGlass(tabsCapturePosition, onFragmentGlassCaptured);
            }
        }
    }

    private void blur3_invalidateBlur() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || iBlur3SourceTabGlass == null || fragmentView == null) {
            return;
        }

        final int width = fragmentView.getMeasuredWidth();
        final int height = fragmentView.getMeasuredHeight();
        if (width <= 0 || height <= 0) {
            return;
        }

        if (styleNavigation != null) {
            if (contentView != null) contentView.invalidate();
            return;
        }
        blur3_updateFragmentsGlass();
        final GlassSourceRenderNode source = getActiveTabSource();
        if (source != null) {
            source.setSize(width, height);
            if (source.updateDisplayListIfNeeded()) {
                source.invalidateDisplayListForDrawables();
                if (tabsView != null) tabsView.invalidate();
                if (searchButton != null) searchButton.invalidate();
            }
        }
    }

    private void blur3_updateFadeColors() {
        final int color = getEstBackgroundColor();
        if (iBlur3SourceColor.getColor() != color) {
            iBlur3SourceColor.setColor(color);
            if (fadeView != null) {
                fadeView.invalidate();
            }
        }
    }

    private void blur3_updateColors() {
        if (iBlur3SourceColor == null || tabsViewBackground == null || fadeView == null || tabsView == null || tabs == null) {
            return;
        }
        blur3_updateFadeColors();
        if (tabsViewBackground != null) {
            tabsViewBackground.updateColors();
        }
        if (searchButtonBackground != null) {
            searchButtonBackground.updateColors();
        }
        blur3_invalidateBlur();
        if (fadeView != null) {
            fadeView.invalidate();
        }
        if (tabsView != null) {
            tabsView.invalidate();
        }
        if (tabs != null) {
            for (GlassTabView tabView : tabs) {
                tabView.updateColorsLottie();
            }
        }
        updateSearchSurface();
        if (styleNavigation != null && contentView != null) contentView.invalidate();
    }

    @Override
    public EdgeToEdgeSupportMode getEdgeToEdgeSupportMode() {
        return EdgeToEdgeSupportMode.FULL;
    }

    @Override
    public void onThemeColorsChanged() {
        try {
            super.onThemeColorsChanged();
            blur3_updateColors();
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    /** theme editor: colors this page shows (former ThemeDescription keys) */
    @Override
    public void addThemeColorKeys(HashSet<Integer> keys) {
        super.addThemeColorKeys(keys);
        keys.add(Theme.key_dialogBackground);
        keys.add(Theme.key_windowBackgroundWhite);
    }

    /** RustGram start */
    private LinearLayout tabsContainer;
    private GlassTabView searchButton;
    private BlurredBackgroundDrawable searchButtonBackground;

    private final ArrayList<BaseFragment> glassFragments = new ArrayList<>();

    private List<MainTabsManager.TabType> appliedTabTypes;

    private List<MainTabsManager.TabType> getTabTypes() {
        if (appliedTabTypes == null) {
            appliedTabTypes = MainTabsManager.INSTANCE.getEnabledTabTypes(currentAccount);
        }
        return appliedTabTypes;
    }

    private int getTabPosition(MainTabsManager.TabType type) {
        return getTabTypes().indexOf(type);
    }

    private int applyTabTypes(List<MainTabsManager.TabType> newTabTypes, int position) {
        final List<MainTabsManager.TabType> oldTabTypes = getTabTypes();
        for (int i = 0; i < oldTabTypes.size(); i++) {
            if (!newTabTypes.contains(oldTabTypes.get(i))) {
                dropFragmentAtPosition(i);
            }
        }
        final SparseArray<FragmentState> states = fragmentsArr.clone();
        fragmentsArr.clear();
        for (int a = 0; a < states.size(); a++) {
            final int oldPosition = states.keyAt(a);
            if (oldPosition < 0 || oldPosition >= oldTabTypes.size()) continue;
            final int newPosition = newTabTypes.indexOf(oldTabTypes.get(oldPosition));
            if (newPosition >= 0) fragmentsArr.put(newPosition, states.valueAt(a));
        }
        Arrays.fill(replaceFragmentAtPosition, false);
        appliedTabTypes = newTabTypes;

        final int newPosition = position >= 0 && position < oldTabTypes.size() ? newTabTypes.indexOf(oldTabTypes.get(position)) : -1;
        if (newPosition >= 0) return newPosition;
        final int chatsPosition = newTabTypes.indexOf(MainTabsManager.TabType.CHATS);
        return chatsPosition >= 0 ? chatsPosition : MathUtils.clamp(position, 0, newTabTypes.size() - 1);
    }

    private float getAlphaInContentView(View view) {
        float alpha = 1f;
        while (view != null && view != contentView) {
            alpha *= view.getAlpha();
            view = view.getParent() instanceof View ? (View) view.getParent() : null;
        }
        return alpha;
    }

    private int getPagerChildIndex(View view) {
        while (view != null && view.getParent() != viewPager) {
            view = view.getParent() instanceof View ? (View) view.getParent() : null;
        }
        return view != null ? viewPager.indexOfChild(view) : -1;
    }

    private void updateTabs() {
        if (tabsView == null) return;

        List<MainTabsManager.TabType> tabTypes = getTabTypes();
        tabs = new GlassTabView[tabTypes.size()];

        final long[] lastProfileClickTime = {0};
        final long[] lastChatsClickTime = {0};

        boolean hasProfile = getTabPosition(MainTabsManager.TabType.PROFILE) != -1;
        boolean hasSettings = getTabPosition(MainTabsManager.TabType.SETTINGS) != -1;
        boolean bothProfileAndSettingsTabsEnabled = hasProfile && hasSettings;

        for (int i = 0; i < tabTypes.size(); i++) {
            final int index = i;
            final MainTabsManager.TabType type = tabTypes.get(i);

            GlassTabView view = MainTabsManager.INSTANCE.createTabView(
                    getContext(),
                    getResourceProvider(),
                    getCurrentAccount(),
                    type,
                    false,
                    false
            );

            view.setOnClickListener(v -> {
                if ((!hasProfile && type == MainTabsManager.TabType.SETTINGS) || type == MainTabsManager.TabType.PROFILE) {
                    long currentTime = System.currentTimeMillis();
                    if (currentTime - lastProfileClickTime[0] < 500) {
                        switchToNextAccount();
                        lastProfileClickTime[0] = 0;
                        return;
                    }
                    lastProfileClickTime[0] = currentTime;
                }

                if (type == MainTabsManager.TabType.CHATS) {
                    long currentTime = System.currentTimeMillis();
                    if (currentTime - lastChatsClickTime[0] < 500) {
                        presentFragment(ChatActivity.of(ChatsHelper2.INSTANCE.getCustomChatID()));
                        lastChatsClickTime[0] = 0;
                        return;
                    }
                    lastChatsClickTime[0] = currentTime;
                }

                if (viewPager != null && viewPager.getCurrentPosition() == index) {
                    BaseFragment fragment = getCurrentVisibleFragment();
                    if (fragment instanceof MainTabsActivity.TabFragmentDelegate && fragment.getFragmentView() != null) {
                        try {
                            ((MainTabsActivity.TabFragmentDelegate) fragment).onParentScrollToTop();
                        } catch (Exception e) {
                            FileLog.e(e);
                        }
                    }
                    return;
                }

                selectTab(index, true);
                if (viewPager != null) {
                    viewPager.scrollToPosition(index);
                }
            });

            tabs[i] = view;
            tabsView.addView(view);
            tabsView.setViewVisible(view, true, false);
        }

        final boolean finalBothProfileAndSettings = bothProfileAndSettingsTabsEnabled;
        tabsView.setOnTabScrubListener(new MainTabsLayout.OnTabScrubListener() {
            @Override
            public void onTabScrubbed(int position, View tabView) {
                if (position < 0 || position >= tabs.length) return;
                selectTab(position, true);
                if (viewPager != null && viewPager.getCurrentPosition() != position) {
                    viewPager.scrollToPosition(position);
                }
            }

            @Override
            public void onTabStationaryLongPress(int position, View tabView) {
                if (position < 0 || position >= tabTypes.size()) return;
                MainTabsManager.TabType tabType = tabTypes.get(position);
                switch (tabType) {
                    case SETTINGS:
                        if (!finalBothProfileAndSettings) {
                            openAccountSelector(tabView);
                        }
                        break;
                    case PROFILE:
                        openAccountSelector(tabView);
                        break;
                    case CHATS:
                        processChatsTabLongClick(tabView);
                        break;
                    case CONTACTS:
                        openContactsSelector(tabView);
                        break;
                    case CALLS:
                        openCallsSelector(tabView);
                        break;
                    case NEWS:
                        openNewsSettings(tabView);
                        break;
                }
            }
        });

        tabsView.requestLayout();
    }

    public void selectTab(int position, boolean animated) {
        animated = animated && styleNavigation == null;
        if (tabsView != null && position >= 0 && position < tabs.length) {
            // The layout owns the shared selection pill as well as the tab
            // colors. Updating only the children leaves the pill on the old tab.
            tabsView.setTabSelected(tabs[position], animated);
            if (styleNavigation != null) styleNavigation.select(position);
            if (materialNavigation != null) materialNavigation.select(position);
        } else {
            for (int a = 0; a < tabs.length; a++) {
                tabs[a].setSelected(a == position, animated);
            }
        }
    }

    public void setGestureSelectedOverride(float value, boolean allow) {
        if (styleNavigation != null) return;
        for (int a = 0; a < tabs.length; a++) {
            final float visibility = Math.max(0, 1f - Math.abs(a - value));
            tabs[a].setGestureSelectedOverride(visibility, allow);
        }
        tabsView.invalidate();
    }

    @Override
    protected BaseFragment createBaseFragmentAt(int position) {
        MainTabsManager.TabType type = getTabTypes().get(position);

        switch (type) {
            case CONTACTS: {
                Bundle args = new Bundle();
                args.putBoolean("needPhonebook", true);
                args.putBoolean("needFinishFragment", false);
                args.putBoolean("hasMainTabs", true);
                return new ContactsActivity(args);
            }

            case SETTINGS: {
                Bundle args = new Bundle();
                args.putBoolean("hasMainTabs", true);
                return new SettingsActivity(args);
            }

            case CALLS: {
                Bundle args = new Bundle();
                args.putBoolean("needFinishFragment", false);
                args.putBoolean("hasMainTabs", true);
                return new CallLogActivity(args);
            }

            case NEWS: {
                return new NewsActivity();
            }

            case CHATS: {
                if (dialogsActivity != null) {
                    return dialogsActivity;
                }

                Bundle args = new Bundle();
                args.putBoolean("hasMainTabs", true);
                dialogsActivity = new DialogsActivity(args);
                dialogsActivity.setMainTabsActivityController(new MainTabsActivityControllerImpl());
                return dialogsActivity;
            }

            case PROFILE: {
                Bundle args = new Bundle();
                args.putLong("user_id", UserConfig.getInstance(currentAccount).getClientUserId());
                args.putBoolean("my_profile", true);
                // args.putBoolean("expandPhoto", true);
                args.putBoolean("hasMainTabs", true);
                return new ProfileActivity(args);
            }
        }
        return null;
    }

    private void switchToNextAccount() {
        final ArrayList<Integer> accountNumbers = new ArrayList<>();

        for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
            if (UserConfig.getInstance(a).isClientActivated()) {
                accountNumbers.add(a);
            }
        }

        accountNumbers.sort((o1, o2) -> {
            long l1 = UserConfig.getInstance(o1).loginTime;
            long l2 = UserConfig.getInstance(o2).loginTime;
            return Long.compare(l1, l2);
        });

        if (accountNumbers.size() <= 1) return;

        int index = accountNumbers.indexOf(UserConfig.selectedAccount);
        if (index == -1) return;

        int nextIndex = (index + 1) % accountNumbers.size();
        int nextAccount = accountNumbers.get(nextIndex);

        if (LaunchActivity.instance != null) {
            LaunchActivity.instance.switchToAccount(nextAccount, true);
            CGBulletinCreator.INSTANCE.createSwitchAccountBulletin(nextAccount);
        }
    }

    private boolean openChatsTab(boolean animated) {
        final int chatsPos = getTabPosition(MainTabsManager.TabType.CHATS);
        if (chatsPos != -1) {
            selectTab(chatsPos, animated);
            if (viewPager != null) viewPager.scrollToPosition(chatsPos);
            return true;
        }
        return false;
    }

    private void onSearchButtonClick() {
        if (CherrygramAppearanceConfig.INSTANCE.getMainTabsForceOpenChats()) {
            openSearchChats();
            return;
        }
        BaseFragment fragment = getCurrentVisibleFragment();
        if (fragment instanceof SettingsActivity settingsActivity) {
            settingsActivity.searchItem.openSearch(true);
        } else if (fragment instanceof ContactsActivity contactsActivity) {
            final SimpleActionBar simpleActionBar = contactsActivity.getSimpleActionBar();
            if (simpleActionBar != null && !simpleActionBar.openSearchField(true, true) && simpleActionBar.isSearchFieldVisible()) {
                simpleActionBar.getSearchField().requestFocus();
                AndroidUtilities.showKeyboard(simpleActionBar.getSearchField());
            }
        } else if (fragment instanceof NewsActivity newsActivity) {
            newsActivity.openSearch();
        } else {
            openSearchChats();
        }
    }

    private void openSearchChats() {
        if (openChatsTab(true)) {
            AndroidUtilities.runOnUIThread(() -> {
                if (getDialogsActivity() != null) {
                    getDialogsActivity().search("", true);

                    if (getDialogsActivity().getFragmentSearchField() != null) {
                        getDialogsActivity().getFragmentSearchField().editText.requestFocus();
                        AndroidUtilities.showKeyboard(getDialogsActivity().getFragmentSearchField().editText);
                    }
                }
            }, 100);
        }
    }

    public boolean processChatsTabLongClick(View button) {
        ItemOptions o = ItemOptions.makeOptions(this, button);

        boolean showFolders = getMessagesController() != null && getMessagesController().dialogFilters != null && getMessagesController().dialogFilters.size() > 1;

        if (showFolders) {
            ActionBarMenuSubItem selectedItemView = null;

            o.add(R.drawable.msg2_folder, getString(R.string.FilterEditAll), () -> presentFragment(new FoldersPreferencesEntry()));
            o.addSpaceGap();

            LinearLayout container = new LinearLayout(getParentActivity());
            container.setOrientation(LinearLayout.VERTICAL);

            ArrayList<MessagesController.DialogFilter> folders = new ArrayList<>();

            for (MessagesController.DialogFilter f : getMessagesController().dialogFilters) {
                if (CherrygramAppearanceConfig.INSTANCE.getTabsHideAllChats() && (f.isDefault() || f.id == 0)) {
                    continue;
                }
                folders.add(f);
            }

            final FilterTabsView tabsView = dialogsActivity.getFilterTabsView();
            final int currentStableId = tabsView != null ? tabsView.getCurrentTabStableId() : -1;
            final boolean currentIsDefault = tabsView != null && tabsView.currentTabIsDefault();

            final int foldersCount = folders.size();
            for (int i = 0; i < foldersCount; ++i) {
                MessagesController.DialogFilter folder = folders.get(i);

                CharSequence title = folder.isDefault() ? getString(R.string.AllChats) : folder.name;

                final boolean isDefaultFolder = folder.isDefault() || folder.id == 0;
                final boolean selectedFolder = isDefaultFolder
                        ? currentIsDefault
                        : !currentIsDefault && folder.localId == currentStableId;

                ActionBarMenuSubItem folderItem = new ActionBarMenuSubItem(getParentActivity(), 2, false, false, null);
                folderItem.setChecked(selectedFolder);
                title = Emoji.replaceEmoji(title, folderItem.getTextView().getPaint().getFontMetricsInt(), false);
                title = MessageObject.replaceAnimatedEmoji(title, folder.entities, folderItem.getTextView().getPaint().getFontMetricsInt());

                final int unreadCount = folder.isDefault()
                        ? MessagesStorage.getInstance(currentAccount).getMainUnreadCount()
                        : folder.unreadCount;
                if (unreadCount > 0) {
                    final SpannableStringBuilder titleWithCounter = new SpannableStringBuilder(title);
                    final int counterStart = titleWithCounter.length();
                    titleWithCounter.append(String.valueOf(unreadCount));
                    titleWithCounter.setSpan(
                            new FolderCounterSpan(unreadCount, hasUnmutedUnreadDialogs(folder)),
                            counterStart,
                            titleWithCounter.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    );
                    title = titleWithCounter;
                    folderItem.setContentDescription(
                            TextUtils.concat(
                                    folder.isDefault() ? getString(R.string.FilterAllChats) : folder.name,
                                    "\n",
                                    LocaleController.formatPluralString("AccDescrUnreadCount", unreadCount)
                            )
                    );
                }

                folderItem.setEmojiCacheType(folder.title_noanimate ? AnimatedEmojiDrawable.CACHE_TYPE_NOANIMATE_FOLDER : AnimatedEmojiDrawable.CACHE_TYPE_MESSAGES);
                folderItem.setTextAndIcon(
                        title,
                        0,
                        new FolderDrawable(getContext(), FolderIconHelper.getTabIcon(folder.emoticon), folder.color)
                );
                folderItem.getTextView().setEmojiColor(getThemedColor(Theme.key_featuredStickers_addButton));

                final int folderStableId = folder.localId;
                folderItem.setOnClickListener(e -> {
                    o.dismiss();
                    if (selectedFolder) {
                        return;
                    }
                    AndroidUtilities.runOnUIThread(() -> {
                        FilterTabsView tv = dialogsActivity.getFilterTabsView();
                        if (tv == null) {
                            return;
                        }
                        if (isDefaultFolder) {
                            tv.selectDefaultTab();
                        } else {
                            tv.scrollToTabWithStableId(folderStableId);
                        }
                    }, 100);
                });

                if (selectedFolder) {
                    selectedItemView = folderItem;
                }

                Drawable background;
                Drawable foreground;

                boolean isFirst = i == 0;
                boolean isLast = i == foldersCount - 1;

                if (isFirst && isLast) {
                    background = Theme.createRadSelectorDrawable(getThemedColor(Theme.key_actionBarDefaultSubmenuBackground), 12, 12);
                    foreground = Theme.createRadSelectorDrawable(getThemedColor(Theme.key_listSelector), 12, 12);
                } else if (isFirst) {
                    background = Theme.createRadSelectorDrawable(getThemedColor(Theme.key_actionBarDefaultSubmenuBackground), 12, 0);
                    foreground = Theme.createRadSelectorDrawable(getThemedColor(Theme.key_listSelector), 12, 0);
                } else if (isLast) {
                    background = Theme.createRadSelectorDrawable(getThemedColor(Theme.key_actionBarDefaultSubmenuBackground), 0, 12);
                    foreground = Theme.createRadSelectorDrawable(getThemedColor(Theme.key_listSelector), 0, 12);
                } else {
                    background = Theme.createRadSelectorDrawable(getThemedColor(Theme.key_actionBarDefaultSubmenuBackground), 0, 0);
                    foreground = Theme.createRadSelectorDrawable(getThemedColor(Theme.key_listSelector), 0, 0);
                }
                folderItem.setBackground(background);
                folderItem.setForeground(foreground);

                container.addView(folderItem);
            }
            ActionBarMenuSubItem finalSelectedItemView = selectedItemView;

            ScrollView scrollView = new ScrollView(getParentActivity());
            scrollView.setFillViewport(true);
            scrollView.setVerticalScrollBarEnabled(false);
            scrollView.addView(container);

            scrollView.post(() -> {
                if (finalSelectedItemView != null) {
                    int top = finalSelectedItemView.getTop();
                    int bottom = finalSelectedItemView.getBottom();

                    int scrollY = scrollView.getScrollY();
                    int height = scrollView.getHeight();

                    if (top < scrollY) {
                        scrollView.smoothScrollTo(0, top);
                    } else if (bottom > scrollY + height) {
                        scrollView.smoothScrollTo(0, bottom - height);
                    }
                }
            });

            FrameLayout foldersWrapper = new FrameLayout(getParentActivity()) {
                @Override
                protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                    int maxHeight = (int) (AndroidUtilities.displaySize.y * 0.55f);

                    int newHeightSpec = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST);
                    super.onMeasure(widthMeasureSpec, newHeightSpec);
                }
            };
            foldersWrapper.addView(scrollView);

            o.addView(foldersWrapper);
            o.addSpaceGap();
        }

        o.addIf(
                !CherrygramPrivacyConfig.INSTANCE.getHideArchiveFromChatsList(),
                R.drawable.msg_archive,
                getString(R.string.ArchivedChats),
                () -> CGChatMenuInjector.INSTANCE.openArchivedChats(this)
        );

        o.add(R.drawable.msg_saved, getString(R.string.SavedMessages), () -> presentFragment(ChatActivity.of(ChatsHelper2.INSTANCE.getCustomChatID())));

        o.setBlur(true, false);
        if (!showFolders) {
            o.addGap();
            o.add(R.drawable.tabs_reorder, getString(R.string.CP_MainTabs_Header), () -> CherrygramPreferencesNavigator.INSTANCE.createTabs(this));
        }

        o.translate(-dp(8), -dp(4));
        o.setGravity(Gravity.LEFT);

        final ShapeDrawable bg = Theme.createRoundRectDrawable(dp(28), getThemedColor(Theme.key_windowBackgroundWhite));
        bg.getPaint().setShadowLayer(dp(6), 0, dp(1), Theme.multAlpha(0xFF000000, 0.15f));
        o.setScrimViewBackground(bg);

        GlassPopupBackground.apply(o, getResourceProvider());
        o.show();

        return true;
    }
    /** RustGram finish */

}
