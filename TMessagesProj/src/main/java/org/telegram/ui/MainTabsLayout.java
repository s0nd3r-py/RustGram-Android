package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.AndroidUtilities.dpf2;
import static org.telegram.messenger.AndroidUtilities.lerp;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Build;
import android.view.HapticFeedbackConstants;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.FloatPropertyCompat;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import android.util.Log;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AnimatedLinearLayout;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable;
import org.telegram.ui.Components.glass.GlassTabView;

import java.util.HashSet;
import java.util.Set;

import me.vkryl.android.animator.BoolAnimator;
import me.s0nd3r.rustgram.design.InterfaceStyle;
import me.vkryl.android.animator.ListAnimator;
import me.vkryl.android.util.ClickHelper;

import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;

@SuppressLint("ViewConstructor")
/** The tab bar's glass pill floats over the content: a menu's item lifted out of the content passes under it. */
public class MainTabsLayout extends AnimatedLinearLayout implements ItemOptions.ScrimOccluder {

    @Override
    public void getScrimOcclusions(Utilities.Callback<Path> shapes) {
        if (getBackground() instanceof BlurredBackgroundDrawable) shapes.run(((BlurredBackgroundDrawable) getBackground()).getPath());
    }


    private final Theme.ResourcesProvider resourcesProvider;

    public MainTabsLayout(Context context, Theme.ResourcesProvider resourcesProvider) {
        super(context);
        this.resourcesProvider = resourcesProvider;
    }

    private static final float[] PASS_TEXT_SIZES_DP = {12f, 12f, 10f};
    private static final int[] PASS_PADDINGS_DP = {16, 8, 4};

    private int maxWidthPx;

    public void setMaxWidth(int maxWidthPx) {
        if (this.maxWidthPx != maxWidthPx) {
            this.maxWidthPx = maxWidthPx;
            requestLayout();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (isForMainTabsCG) {
            onMeasureMainTabsCG(widthMeasureSpec, heightMeasureSpec);
            return;
        }
        int width = MeasureSpec.getSize(widthMeasureSpec);
        final int height = MeasureSpec.getSize(heightMeasureSpec);
        final int tabHeight = height - getPaddingTop() - getPaddingBottom();

        if (maxWidthPx > 0 && width > maxWidthPx) {
            width = maxWidthPx;
        }

        final int maxTotalWidthForTabs = width - getPaddingLeft() - getPaddingRight();
        final int minTotalWidthForTabs = Math.min(dp(320), maxTotalWidthForTabs);

        int chosenPass = PASS_TEXT_SIZES_DP.length - 1;
        float lastMeasuredTextSize = -1;
        for (int pass = 0; pass < PASS_TEXT_SIZES_DP.length; pass++) {
            if (PASS_TEXT_SIZES_DP[pass] != lastMeasuredTextSize) {
                measureTabTexts(PASS_TEXT_SIZES_DP[pass]);
                lastMeasuredTextSize = PASS_TEXT_SIZES_DP[pass];
            }
            final int padding = dp(PASS_PADDINGS_DP[pass]);
            float total = 0;
            for (int a = 0, N = getChildCount(); a < N; a++) {
                if (!isViewVisible(getChildAt(a))) continue;
                final float withMargin = tabsTextWidth[a] + padding * 2;
                total += withMargin;
            }
            final boolean fits = total <= maxTotalWidthForTabs;
            if (fits || pass == PASS_TEXT_SIZES_DP.length - 1) {
                chosenPass = pass;
                break;
            }
        }

        applyPassTextSize(chosenPass);

        final int tabPadding = dp(PASS_PADDINGS_DP[chosenPass]);
        final int maxTabTextWidthIfEq = (maxTotalWidthForTabs / Math.max(1, visibleChildCount)) - tabPadding * 2;

        float totalWidth = 0;
        int totalWeight = 0;
        for (int a = 0, N = getChildCount(); a < N; a++) {
            final View child = getChildAt(a);
            if (!isViewVisible(child)) {
                tabsTextWidth[a] = tabsTextWidthWithMargin[a] = 0;
                tabsWeight[a] = 0;
                continue;
            }

            tabsTextWidthWithMargin[a] = tabsTextWidth[a] + tabPadding * 2;
            tabsWeight[a] = tabsTextWidthWithMargin[a] > (maxTabTextWidthIfEq + tabPadding * 2) ? 0 : 1;

            totalWidth += tabsTextWidthWithMargin[a];
            totalWeight += tabsWeight[a];
        }

        if (totalWeight == 0) {
            for (int a = 0, N = getChildCount(); a < N; a++) {
                tabsWeight[a] = isViewVisible(getChildAt(a)) ? 1 : 0;
            }
            totalWeight = visibleChildCount;
        }

        if (totalWidth > maxTotalWidthForTabs) {
            final float m = maxTotalWidthForTabs / totalWidth;
            for (int a = 0, N = getChildCount(); a < N; a++) {
                tabsTextWidthWithMargin[a] *= m;
            }
        } else if (totalWidth < minTotalWidthForTabs) {
            final float growW = minTotalWidthForTabs - totalWidth;
            final float growP = growW / totalWeight;

            for (int a = 0, N = getChildCount(); a < N; a++) {
                tabsTextWidthWithMargin[a] += growP * tabsWeight[a];
            }
        }

        int l = 0;
        for (int a = 0, N = getChildCount(); a < N; a++) {
            if (!isViewVisible(getChildAt(a))) {
                continue;
            }

            tabsWidth[a] = Math.round(tabsTextWidthWithMargin[a]);
            tabsLeftPos[a] = l;
            l += tabsWidth[a];
        }
        setMeasuredDimension(l + getPaddingLeft() + getPaddingRight(), height);
        for (int a = 0, N = getChildCount(); a < N; a++) {
            final View child = getChildAt(a);
            child.measure(
                MeasureSpec.makeMeasureSpec(tabsWidth[a], MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(tabHeight, MeasureSpec.EXACTLY));
        }

        calculateTotalSizesAfterMeasure();
    }

    public interface Tab {
        float measureTextWidth();
        default float measureTextWidth(float textSizeDp) { return measureTextWidth(); }
        default void setTextSizeDp(float textSizeDp) {}
    }



    // fills tabsTextWidth[] and return visible child count;

    private float[] tabsTextWidth;
    private float[] tabsTextWidthWithMargin;
    private int[] tabsWeight;
    private int[] tabsWidth;

    private int[] tabsLeftPos;


    private int visibleChildCount;
    private int biggestTabTextWidth;

    private void measureTabTexts(float textSizeDp) {
        final int childCount = getChildCount();
        if (tabsTextWidth == null || tabsTextWidth.length < childCount) {
            tabsTextWidth = new float[childCount];
            tabsTextWidthWithMargin = new float[childCount];
            tabsWeight = new int[childCount];
            tabsLeftPos = new int[childCount];
            tabsWidth = new int[childCount];
        }

        float maxTabWidthF = 0;
        int index = 0;

        for (int a = 0; a < childCount; a++) {
            final View child = getChildAt(a);
            if (!isViewVisible(child)) {
                tabsTextWidth[a] = -1;
                continue;
            }

            final float tabWidth;
            if (child instanceof MainTabsLayout.Tab) {
                tabWidth = ((MainTabsLayout.Tab) child).measureTextWidth(textSizeDp);
            } else {
                tabWidth = 0;
            }

            tabsTextWidth[a] = tabWidth;
            maxTabWidthF = Math.max(maxTabWidthF, tabWidth);
            index++;
        }

        biggestTabTextWidth = (int) Math.ceil(maxTabWidthF);
        visibleChildCount = index;
    }

    private void applyPassTextSize(int pass) {
        final float textSizeDp = PASS_TEXT_SIZES_DP[pass];
        for (int a = 0, N = getChildCount(); a < N; a++) {
            final View child = getChildAt(a);
            if (child instanceof MainTabsLayout.Tab) {
                ((MainTabsLayout.Tab) child).setTextSizeDp(textSizeDp);
            }
        }
    }

    @Override
    protected void setChildVisibilityFactor(View view, float factor) {
        final float s = lerp(0.7f, 1f, factor);
        view.setAlpha(factor);
        view.setScaleX(s);
        view.setScaleY(s);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        checkVisualWidth();
        if (isForMainTabsCG && !isInLongPress && !selectedTabPositionX.isRunning()) {
            View selected = findSelectedTab();
            if (selected != null && selected.getWidth() > 0) {
                animatedLongSelectedViewCenterX = selected.getX() + selected.getWidth() * 0.5f;
                animatedLongSelectedViewOffsetX = 0f;
                setSkipDrawSelector(true);
            }
        }
    }

    @Override
    protected void onItemsChanged() {
        super.onItemsChanged();
        checkVisualWidth();
    }

    private void checkVisualWidth() {
        for (int a = 0, N = getEntriesCount(); a < N; a++) {
            final ListAnimator.Entry<Holder> entry = getEntry(a);
            final float width = entry.getRectF().width();
            ((GlassTabView) entry.item.view).setVisualWidth(width);
        }
    }








    public void setTabSelected(View tab, boolean animated) {
        for (int a = 0, N = getChildCount(); a < N; a++) {
            final View child = getChildAt(a);
            if (child instanceof GlassTabView) {
                ((GlassTabView) child).setSelected(child == tab, animated);
            }
        }
        if (isForMainTabsCG && tab != null && !isInLongPress && tab.getWidth() > 0) {
            setSkipDrawSelector(true);
            final float targetX = tab.getX() + tab.getWidth() * 0.5f;
            animatedLongSelectedViewOffsetX = 0f;
            if (animated && isAttachedToWindow()) {
                selectedTabPositionX.animateToFinalPosition(targetX);
            } else {
                selectedTabPositionX.cancel();
                animatedLongSelectedViewCenterX = targetX;
                invalidate();
            }
        }
    }

    private View findSelectedTab() {
        for (int a = 0, N = getChildCount(); a < N; a++) {
            final View child = getChildAt(a);
            if (child.getVisibility() != View.VISIBLE) {
                continue;
            }

            if (child instanceof GlassTabView) {
                if (((GlassTabView) child).isTabSelected()) {
                    return child;
                }
            }
        }
        return null;
    }

    private final Runnable restoreDrawSelector = this::onRestoreDrawSelector;

    private void onRestoreDrawSelector() {
        if (!isForMainTabsCG) {
            setSkipDrawSelector(false);
        }
    }

    private boolean drawCustomSelector;
    private void setSkipDrawSelector(boolean skipDrawSelector) {
        drawCustomSelector = skipDrawSelector;
        for (int a = 0, N = getChildCount(); a < N; a++) {
            final View child = getChildAt(a);
            if (child.getVisibility() != View.VISIBLE) {
                continue;
            }

            if (child instanceof GlassTabView) {
                ((GlassTabView) child).setSkipDrawSelector(skipDrawSelector);
            }
        }
        invalidate();
    }

    private boolean materialContent;

    public void setMaterialContent(boolean visible) {
        if (materialContent == visible) return;
        materialContent = visible;
        requestLayout();
        invalidate();
    }

    private final Paint selectorRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float longPressLens;
    private android.animation.ValueAnimator longPressLensAnimator;
    private void animateLongPressLens(boolean active) {
        if (longPressLensAnimator != null) {
            longPressLensAnimator.cancel();
            longPressLensAnimator = null;
        }
        final float target = active ? 1f : 0f;
        if (Math.abs(longPressLens - target) < 0.005f) {
            longPressLens = target;
            invalidate();
            return;
        }
        longPressLensAnimator = android.animation.ValueAnimator.ofFloat(longPressLens, target);
        longPressLensAnimator.setDuration(active ? 190 : 240);
        longPressLensAnimator.setInterpolator(active ? org.telegram.ui.Components.CubicBezierInterpolator.EASE_OUT_QUINT
                : new android.view.animation.OvershootInterpolator(1.1f));
        longPressLensAnimator.addUpdateListener(a -> {
            longPressLens = (float) a.getAnimatedValue();
            invalidate();
        });
        longPressLensAnimator.start();
    }

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        if (materialContent) return;
        if (drawCustomSelector) {
            final float x = animatedLongSelectedViewCenterX + animatedLongSelectedViewOffsetX;
            final float sWidth = getInterpolatedWidthByX(x, this);
            final float sHeight = getHeight() - getPaddingTop() - getPaddingBottom();
            if (sWidth > 0f && sHeight > 0f) {
                selectorRectF.set(
                        x - sWidth / 2f, (getHeight() - sHeight) / 2f,
                        x + sWidth / 2f, (getHeight() + sHeight) / 2f
                );
                final boolean isIos = InterfaceStyle.isIos();
                final float lens = longPressLens;
                if (isForMainTabsCG) {
                    if (isIos && lens > 0.001f) {
                        // FlowTab-CMP / iOS 26 Liquid Glass lens: expands taller & wider than the bar while held.
                        final float expandX = dp(2.5f) - dp(9.5f) * lens;
                        final float expandY = dp(3.5f) - dp(11.5f) * lens;
                        selectorRectF.inset(expandX, expandY);
                    } else {
                        selectorRectF.inset(dp(2.5f), dp(3.5f));
                    }
                }
                final float r = Math.min(selectorRectF.width(), selectorRectF.height()) / 2f;
                final boolean isDarkTabs = resourcesProvider != null ? resourcesProvider.isDark() : Theme.isCurrentThemeDark();
                if (isMaterialMainTabs()) {
                    selectorPaint.setColor(InterfaceStyle.materialIndicator());
                    canvas.drawRoundRect(selectorRectF, r, r, selectorPaint);
                } else if (isIos) {
                    // Luminous translucent glass pill with specular rim instead of flat dark fill.
                    final int glassFill = isDarkTabs
                            ? androidx.core.graphics.ColorUtils.setAlphaComponent(0xFFFFFFFF, Math.round(32 + 24 * lens))
                            : androidx.core.graphics.ColorUtils.setAlphaComponent(0xFFFFFFFF, Math.round(110 + 70 * lens));
                    selectorPaint.setColor(glassFill);
                    canvas.drawRoundRect(selectorRectF, r, r, selectorPaint);
                    selectorRimPaint.setStyle(Paint.Style.STROKE);
                    selectorRimPaint.setStrokeWidth(dpf2(0.85f + 0.55f * lens));
                    final int rimColor = isDarkTabs
                            ? androidx.core.graphics.ColorUtils.setAlphaComponent(0xFFFFFFFF, Math.round(58 + 72 * lens))
                            : androidx.core.graphics.ColorUtils.setAlphaComponent(0xFFFFFFFF, Math.round(135 + 85 * lens));
                    selectorRimPaint.setColor(rimColor);
                    canvas.drawRoundRect(selectorRectF, r, r, selectorRimPaint);
                } else {
                    selectorPaint.setColor(isDarkTabs ? 0x42000000 : 0x16000000);
                    canvas.drawRoundRect(selectorRectF, r, r, selectorPaint);
                }
            }
        }

        super.dispatchDraw(canvas);
    }

    final Paint selectorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    final RectF selectorRectF = new RectF();
    final SpringAnimation scaleX = new SpringAnimation(this, DynamicAnimation.SCALE_X, 1f);
    final SpringAnimation scaleY = new SpringAnimation(this, DynamicAnimation.SCALE_Y, 1f);

    final SpringAnimation selectedTabPositionOffsetX = new SpringAnimation(this, new FloatPropertyCompat<MainTabsLayout>("selectedTabPositionOffsetX") {
        @Override
        public float getValue(MainTabsLayout object) {
            return object.animatedLongSelectedViewOffsetX;
        }

        @Override
        public void setValue(MainTabsLayout object, float value) {
            object.animatedLongSelectedViewOffsetX = value;
            object.invalidate();
        }
    });
    final SpringAnimation selectedTabPositionX = new SpringAnimation(this, new FloatPropertyCompat<MainTabsLayout>("selectedTabPositionX") {
        @Override
        public float getValue(MainTabsLayout object) {
            return object.animatedLongSelectedViewCenterX;
        }

        @Override
        public void setValue(MainTabsLayout object, float value) {
            object.animatedLongSelectedViewCenterX = value;
            object.invalidate();
        }
    });

    {
        selectedTabPositionOffsetX.setSpring(new SpringForce(1)
            .setStiffness(SpringForce.STIFFNESS_MEDIUM)
            .setDampingRatio(SpringForce.DAMPING_RATIO_LOW_BOUNCY));
        scaleX.setSpring(new SpringForce(1f)
            .setStiffness(250)
            .setDampingRatio(0.25f));
        scaleY.setSpring(new SpringForce(1f)
            .setStiffness(250)
            .setDampingRatio(0.25f));
        selectedTabPositionX.setSpring(new SpringForce(1f)
            .setStiffness(SpringForce.STIFFNESS_MEDIUM)
            .setDampingRatio(SpringForce.DAMPING_RATIO_LOW_BOUNCY));
    }

    private float animatedLongSelectedViewCenterX;
    private float animatedLongSelectedViewOffsetX;

    private boolean isInLongPress;
    private float lastLongSelectedViewCenterX;
    private float lastLongSelectedViewWidth;
    private View lastLongSelectedView;




    public static View findChildUnder(ViewGroup parent, float x, float y) {
        for (int i = parent.getChildCount() - 1; i >= 0; i--) {
            View child = parent.getChildAt(i);

            if (child.getVisibility() != View.VISIBLE) continue;

            if (x >= child.getLeft() && x <= child.getRight()
                    && y >= child.getTop() && y <= child.getBottom()) {
                return child;
            }
        }
        return null;
    }

    public interface OnTabScrubListener {
        void onTabScrubbed(int index, View tabView);
        default void onTabStationaryLongPress(int index, View tabView) {}
    }

    private OnTabScrubListener onTabScrubListener;

    public void setOnTabScrubListener(OnTabScrubListener listener) {
        this.onTabScrubListener = listener;
    }

    void performTabStationaryLongPress(int index) {
        View tab = getChildAt(index);
        if (tab != null && onTabScrubListener != null) {
            onTabScrubListener.onTabStationaryLongPress(index, tab);
        }
    }

    private float longPressStartX;
    private boolean hasDraggedInLongPress;
    private boolean childTouchCancelledForLongPress;

    private void checkLongMove(float x_, float y, boolean start, boolean end) {
        final float x = clampXToChildrenCenters(x_, this);
        final View found = findNearestVisibleChildByX(x, this);
        if (start) {
            longPressStartX = x_;
            hasDraggedInLongPress = false;
            View selected = findSelectedTab();
            if (selected != null) {
                animatedLongSelectedViewCenterX = selected.getX() + selected.getWidth() / 2f;
                animatedLongSelectedViewOffsetX = animatedLongSelectedViewCenterX - x;
                selectedTabPositionOffsetX.animateToFinalPosition(0);
            } else if (found != null) {
                animatedLongSelectedViewCenterX = found.getX() + found.getWidth() / 2f;
                animatedLongSelectedViewOffsetX = 0f;
            }
            lastLongSelectedView = selected != null ? selected : found;
            selectedTabPositionX.cancel();
        } else if (!end && Math.abs(x_ - longPressStartX) > dp(8)) {
            hasDraggedInLongPress = true;
        }

        if (!end) {
            animatedLongSelectedViewCenterX = x;
            invalidate();
        }

        if (found != null) {
            final boolean changedTab = lastLongSelectedView != found;
            lastLongSelectedView = found;
            setTabSelected(found, true);
            if (changedTab && !start) {
                performHapticFeedback(
                        Build.VERSION.SDK_INT >= 27 ? HapticFeedbackConstants.KEYBOARD_PRESS : HapticFeedbackConstants.KEYBOARD_TAP,
                        HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                );
                if (onTabScrubListener != null) {
                    onTabScrubListener.onTabScrubbed(indexOfChild(found), found);
                }
            }

            if (end) {
                final float vw = found.getWidth();
                final float cx = found.getX() + vw / 2f;
                animatedLongSelectedViewOffsetX = 0f;
                selectedTabPositionX.animateToFinalPosition(cx);
                lastLongSelectedViewWidth = vw;
                lastLongSelectedViewCenterX = cx;
            }
        }
    }

    private final Set<View> tabsWithIgnoreClick = new HashSet<>();
    public void addTabToIgnoreClick(View v) {
        tabsWithIgnoreClick.add(v);
    }

    private final BoolAnimator animatorIsScaled = new BoolAnimator(0, (a, factor, c, g) -> {
        setScaleX(lerp(1, 1.019f, factor));
        setScaleY(lerp(1, 1.019f, factor));
    }, CubicBezierInterpolator.EASE_OUT_QUINT, 380);

    private final ClickHelper clickHelper = new ClickHelper(new ClickHelper.Delegate() {
        @Override
        public boolean needClickAt(View view, float x, float y) {
            lastLongSelectedView = null;
            final View found = findChildUnder(MainTabsLayout.this, x, y);
            return found != null && !tabsWithIgnoreClick.contains(found);
        }

        @Override
        public void onClickAt(View view, float x, float y) {
        }

        @Override
        public boolean needLongPress(float x, float y) {
            return true;
        }

        @Override
        public boolean needCancelTouchBySlopMove() {
            return false;
        }


        @Override
        public boolean onLongPressRequestedAt(View view, float x, float y) {
            checkPivot(view, x, y);
            isInLongPress = true;
            AndroidUtilities.cancelRunOnUIThread(restoreDrawSelector);
            setSkipDrawSelector(true);
            checkLongMove(x, y, true, false);
            invalidate();
            longTouchStart();
            return true;
        }

        @Override
        public void onLongPressMove(View view, MotionEvent e, float x, float y, float startX, float startY) {
            checkPivot(view, x, y);
            checkLongMove(x, y, false, false);
            invalidate();
        }

        @Override
        public long getLongPressDuration() {
            return ClickHelper.Delegate.super.getLongPressDuration() * 750 / 1000;
        }

        @Override
        public void onLongPressFinish(View view, float x, float y) {
            checkPivot(view, x, y);
            checkLongMove(x, y, false, true);
            isInLongPress = false;
            AndroidUtilities.runOnUIThread(restoreDrawSelector, 450);
            final View target = lastLongSelectedView;
            final boolean dragged = hasDraggedInLongPress;
            lastLongSelectedView = null;
            hasDraggedInLongPress = false;
            invalidate();
            longTouchEnd();
            if (target != null && onTabScrubListener != null) {
                if (dragged) {
                    onTabScrubListener.onTabScrubbed(indexOfChild(target), target);
                } else {
                    onTabScrubListener.onTabStationaryLongPress(indexOfChild(target), target);
                }
            } else if (target != null && dragged) {
                target.performClick();
            }
        }

        @Override
        public void onLongPressCancelled(View view, float x, float y) {
            checkPivot(view, x, y);
            isInLongPress = false;
            AndroidUtilities.runOnUIThread(restoreDrawSelector, 450);
            lastLongSelectedView = null;
            hasDraggedInLongPress = false;
            invalidate();
            longTouchEnd();
        }

        private void longTouchStart() {
            animatorIsScaled.setValue(true, true);
            animateLongPressLens(true);
        }

        private void longTouchEnd() {
            animatorIsScaled.setValue(false, true);
            animateLongPressLens(false);
        }
    });

    @Override
    public void setScaleY(float scaleY) {
        super.setScaleY(scaleY);
        checkLayerType();
    }

    @Override
    public void setScaleX(float scaleX) {
        super.setScaleX(scaleX);
        checkLayerType();
    }

    private void checkLayerType() {
        final int layerType = Math.abs(getScaleX() - 1f) < 0.0001f && Math.abs(getScaleY() - 1f) < 0.0001f ?
            View.LAYER_TYPE_NONE : View.LAYER_TYPE_HARDWARE;

        if (getLayerType() != layerType) {
            setLayerType(layerType, null);
            invalidate();
        }
    }


    private void checkPivot(View view, float x, float y) {
        float w = view.getWidth();
        float h = view.getHeight();

        if (w <= 0f || h <= 0f) {
            return;
        }

        float cx = w * 0.5f;
        float cy = h * 0.5f;

        float dx = x - cx;
        float dy = y - cy;

        float halfW = w * 0.5f;
        float halfH = h * 0.5f;

        float nx = dx / halfW;
        float ny = dy / halfH;

        float r = (float) Math.sqrt(nx * nx + ny * ny);

        float pivotX;
        float pivotY;

        if (r > 1e-4f) {
            float mappedR = 1.5f * r / (r + 0.5f);

            float scale = mappedR / r;
            pivotX = cx + dx * scale;
            pivotY = cy + dy * scale;
        } else {
            pivotX = cx;
            pivotY = cy;
        }

        pivotX = lerp(cx, pivotX, 1f);
        pivotY = lerp(cy, pivotY, 3f);

        view.setPivotX(pivotX);
        view.setPivotY(pivotY);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            clickHelper.abort(this, ev.getX(), ev.getY());
            childTouchCancelledForLongPress = false;
        }
        final int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) {
            clickHelper.abort(this, ev.getX(), ev.getY());
            childTouchCancelledForLongPress = false;
            super.dispatchTouchEvent(ev);
            return true;
        }
        if ((action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)
                && (ev.getX() < 0 || ev.getX() >= getWidth() || ev.getY() < 0 || ev.getY() >= getHeight())) {
            MotionEvent cancel = MotionEvent.obtain(ev);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            clickHelper.abort(this, ev.getX(), ev.getY());
            super.dispatchTouchEvent(cancel);
            cancel.recycle();
            childTouchCancelledForLongPress = true;
            return true;
        }
        clickHelper.onTouchEvent(this, ev);
        if (isInLongPress) {
            if (!childTouchCancelledForLongPress) {
                childTouchCancelledForLongPress = true;
                MotionEvent cancel = MotionEvent.obtain(ev);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
            return true;
        }
        if (childTouchCancelledForLongPress && (ev.getActionMasked() == MotionEvent.ACTION_UP || ev.getActionMasked() == MotionEvent.ACTION_CANCEL)) {
            childTouchCancelledForLongPress = false;
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }


    private static float clampXToChildrenCenters(float x, ViewGroup parent) {
        if (parent == null || parent.getChildCount() == 0) {
            return x;
        }

        float min = Float.MAX_VALUE;
        float max = -Float.MAX_VALUE;
        boolean found = false;

        for (int i = 0; i < parent.getChildCount(); i++) {
            View view = parent.getChildAt(i);
            if (view == null || view.getVisibility() != View.VISIBLE) {
                continue;
            }

            float centerX = view.getX() + view.getWidth() * 0.5f;

            if (centerX < min) min = centerX;
            if (centerX > max) max = centerX;

            found = true;
        }

        if (!found) {
            return x;
        }

        if (x < min) return min;
        if (x > max) return max;
        return x;
    }

    @Nullable
    private static View findNearestVisibleChildByX(float x, ViewGroup parent) {
        if (parent == null || parent.getChildCount() == 0) {
            return null;
        }

        View nearest = null;
        float nearestDistance = Float.MAX_VALUE;

        for (int i = 0; i < parent.getChildCount(); i++) {
            View view = parent.getChildAt(i);
            if (view == null || view.getVisibility() != View.VISIBLE) {
                continue;
            }

            float centerX = view.getX() + view.getWidth() * 0.5f;
            float distance = Math.abs(centerX - x);

            if (distance < nearestDistance) {
                nearestDistance = distance;
                nearest = view;
            }
        }

        return nearest;
    }

    private static float getInterpolatedWidthByX(float x, ViewGroup parent) {
        if (parent == null || parent.getChildCount() == 0) {
            return 0f;
        }

        View left = null;
        View right = null;

        for (int i = 0; i < parent.getChildCount(); i++) {
            View view = parent.getChildAt(i);
            if (view == null || view.getVisibility() != View.VISIBLE) {
                continue;
            }

            float centerX = view.getX() + view.getWidth() * 0.5f;

            if (centerX <= x && (left == null || centerX > getCenterX(left))) {
                left = view;
            }

            if (centerX >= x && (right == null || centerX < getCenterX(right))) {
                right = view;
            }
        }

        if (left == null && right == null) {
            return 0f;
        }

        if (left == null) {
            return right.getWidth();
        }

        if (right == null) {
            return left.getWidth();
        }

        float leftX = getCenterX(left);
        float rightX = getCenterX(right);

        if (left == right || leftX == rightX) {
            return left.getWidth();
        }

        float ratio = (x - leftX) / (rightX - leftX);
        return lerp(left.getWidth(), right.getWidth(), ratio);
    }

    private static float getCenterX(View v) {
        return v.getX() + v.getWidth() * 0.5f;
    }

    /** RustGram start */
    private boolean isForMainTabsCG = false;

    public boolean isMaterialMainTabs() {
        return isForMainTabsCG && InterfaceStyle.isMaterial();
    }

    public void setForMainTabsCG(boolean cherrygramMainTabs) {
        if (isForMainTabsCG != cherrygramMainTabs) {
            isForMainTabsCG = cherrygramMainTabs;
            requestLayout();
        }
    }

    private void onMeasureMainTabsCG(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        final int height = MeasureSpec.getSize(heightMeasureSpec);
        final int tabHeight = height - getPaddingTop() - getPaddingBottom();
        final int tabWidth = dp(!CherrygramAppearanceConfig.INSTANCE.getShowMainTabsTitle() ? 12 : 24);

        if (maxWidthPx > 0 && width > maxWidthPx) {
            width = maxWidthPx;
        }

        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        int searchOffset = dp(DialogsActivity.MAIN_TABS_HEIGHT_WITH_MARGINS);
        int absoluteMaxLimit = screenWidth - dp(DialogsActivity.MAIN_TABS_MARGIN * 2);
        final int parentLimit = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
                ? absoluteMaxLimit : MeasureSpec.getSize(widthMeasureSpec);
        final int effectiveWidth = Math.min(parentLimit, width > 0 ? Math.min(width, absoluteMaxLimit) : Math.max(dp(160), screenWidth - searchOffset - dp(DialogsActivity.MAIN_TABS_MARGIN * 2)));
        final int maxTotalWidthForTabs = Math.max(dp(120), effectiveWidth - getPaddingLeft() - getPaddingRight());
        final int minTotalWidthForTabs = Math.min(maxTotalWidthForTabs, Math.max(dp(220), (int) (maxTotalWidthForTabs * 0.92f)));

        if (materialContent) {
            measureMaterialSlots(maxTotalWidthForTabs, height, tabHeight);
            return;
        }

        int chosenPass = PASS_TEXT_SIZES_DP.length - 1;
        float lastMeasuredTextSize = -1;
        for (int pass = 0; pass < PASS_TEXT_SIZES_DP.length; pass++) {
            if (PASS_TEXT_SIZES_DP[pass] != lastMeasuredTextSize) {
                measureTabTexts(PASS_TEXT_SIZES_DP[pass]);
                lastMeasuredTextSize = PASS_TEXT_SIZES_DP[pass];
            }
            final int padding = dp(PASS_PADDINGS_DP[pass]);
            float total = 0;
            for (int a = 0, N = getChildCount(); a < N; a++) {
                if (!isViewVisible(getChildAt(a))) continue;
                final float withMargin = tabsTextWidth[a] + padding * 2;
                total += withMargin;
            }
            final boolean fits = total <= maxTotalWidthForTabs;
            if (fits || pass == PASS_TEXT_SIZES_DP.length - 1) {
                chosenPass = pass;
                break;
            }
        }

        applyPassTextSize(chosenPass);

        final int tabPadding = dp(PASS_PADDINGS_DP[chosenPass]);
        final int maxTabTextWidthIfEq = (maxTotalWidthForTabs / Math.max(1, visibleChildCount)) - tabPadding * 2;

        float totalWidth = 0;
        int totalWeight = 0;
        for (int a = 0, N = getChildCount(); a < N; a++) {
            final View child = getChildAt(a);
            if (!isViewVisible(child)) {
                tabsTextWidth[a] = tabsTextWidthWithMargin[a] = 0;
                tabsWeight[a] = 0;
                continue;
            }

            float baseTabWidth = tabWidth + dp(12) * 2;
            final float w = Math.max(tabsTextWidth[a], baseTabWidth);

            if (w > maxTabTextWidthIfEq) {
                tabsTextWidthWithMargin[a] = w + dp(13) * 2;
            } else {
                tabsTextWidthWithMargin[a] = w + dp(16) * 2;
            }

            tabsWeight[a] = 1;
            totalWidth += tabsTextWidthWithMargin[a];
            totalWeight += tabsWeight[a];
        }

        if (totalWeight == 0) {
            for (int a = 0, N = getChildCount(); a < N; a++) {
                tabsWeight[a] = isViewVisible(getChildAt(a)) ? 1 : 0;
            }
            totalWeight = visibleChildCount;
        }

        if (totalWidth > maxTotalWidthForTabs) {
            final float m = maxTotalWidthForTabs / totalWidth;
            for (int a = 0, N = getChildCount(); a < N; a++) {
                tabsTextWidthWithMargin[a] *= m;
            }
        } else if (totalWidth < minTotalWidthForTabs) {

            float targetWidth;

            if (visibleChildCount == 1) {
                targetWidth = totalWidth + tabWidth;
                targetWidth = Math.min(targetWidth, maxTotalWidthForTabs * 0.5f);
            } else {
                targetWidth = minTotalWidthForTabs;
            }

            final float growW = targetWidth - totalWidth;
            final float growP = growW / totalWeight;

            for (int a = 0, N = getChildCount(); a < N; a++) {
                tabsTextWidthWithMargin[a] += growP * tabsWeight[a];
            }
        }

        int l = 0;
        for (int a = 0, N = getChildCount(); a < N; a++) {
            if (!isViewVisible(getChildAt(a))) {
                continue;
            }

            tabsWidth[a] = Math.round(tabsTextWidthWithMargin[a]);
            tabsLeftPos[a] = l;
            l += tabsWidth[a];
        }
        setMeasuredDimension(l + getPaddingLeft() + getPaddingRight(), height);
        for (int a = 0, N = getChildCount(); a < N; a++) {
            final View child = getChildAt(a);
            child.measure(
                MeasureSpec.makeMeasureSpec(tabsWidth[a], MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(tabHeight, MeasureSpec.EXACTLY));
        }

        calculateTotalSizesAfterMeasure();
    }

    // Compose draws the destinations, while these views own touch, scrubbing and menu anchors.
    private void measureMaterialSlots(int available, int height, int tabHeight) {
        final boolean labels = CherrygramAppearanceConfig.INSTANCE.getShowMainTabsTitle();
        measureTabTexts(12f);
        final int count = Math.max(1, visibleChildCount);
        final float minimum = Math.min(dp(56), available / (float) count);
        float extra = 0;
        for (int i = 0; i < getChildCount(); i++) {
            if (tabsTextWidth[i] < 0) continue;
            // A single long translation must not squeeze adjacent touch targets.
            final float desired = labels ? Math.min(dp(120), tabsTextWidth[i] + dp(10)) : minimum;
            tabsTextWidthWithMargin[i] = Math.max(0, desired - minimum);
            extra += tabsTextWidthWithMargin[i];
        }
        final float spare = Math.max(0, available - minimum * count);
        final float scale = extra > spare ? spare / extra : 1f;
        final float base = minimum + Math.max(0, spare - extra) / count;
        float edge = 0;
        for (int i = 0; i < getChildCount(); i++) {
            tabsLeftPos[i] = Math.round(edge);
            if (tabsTextWidth[i] >= 0) edge += base + tabsTextWidthWithMargin[i] * scale;
            tabsWidth[i] = Math.round(edge) - tabsLeftPos[i];
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(tabsWidth[i], MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(tabHeight, MeasureSpec.EXACTLY));
        }
        setMeasuredDimension(available + getPaddingLeft() + getPaddingRight(), height);
        calculateTotalSizesAfterMeasure();
    }

    /** RustGram finish */

}
