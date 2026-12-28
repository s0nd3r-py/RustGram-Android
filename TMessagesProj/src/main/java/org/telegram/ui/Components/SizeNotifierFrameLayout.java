/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.ui.Components;

import org.telegram.utils.wallpaper.drawable.MotionBackgroundDrawable;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;


import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LiteMode;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AdjustPanLayoutHelper;
import org.telegram.ui.ActionBar.INavigationLayout;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ChatBackgroundDrawable;

import java.util.ArrayList;

import uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig;
import uz.unnarsx.cherrygram.misc.CGSnowflakesEffect;

public class SizeNotifierFrameLayout extends FrameLayout implements Theme.Colorable {

    private Rect rect = new Rect();
    private Drawable backgroundDrawable;
    private boolean backgroundMotion;
    private Drawable oldBackgroundDrawable;
    private boolean oldBackgroundMotion;

    protected int keyboardHeight;
    private int bottomClip;
    protected SizeNotifierFrameLayoutDelegate delegate;
    protected final ArrayList<SizeNotifierFrameLayoutDelegate> delegates = new ArrayList<>();
    private boolean occupyStatusBar = true;
    private WallpaperParallaxEffect parallaxEffect;
    private float translationX;
    private float translationY;
    private float bgAngle;
    private float parallaxScale = 1.0f;
    private int backgroundTranslationY;
    private boolean paused = true;
    private INavigationLayout parentLayout;
    public AdjustPanLayoutHelper adjustPanLayoutHelper;
    private int emojiHeight;
    private float emojiOffset;
    private boolean animationInProgress;
    private boolean skipBackgroundDrawing;
    CGSnowflakesEffect snowflakesEffect;
    private boolean scrollSettling;
    public View backgroundView;
    private GiftContainer giftContainer;
    private GiftView giftView;
    boolean attached;
    private AnimatedFileDrawable animatedWallpaperDrawable;
    private int animatedWallpaperVersion = -1;
    private boolean animatedWallpaperLoading;
    private float animatedWallpaperScale = 1f;
    private float animatedWallpaperOffsetX = 0f;
    private float animatedWallpaperOffsetY = 0f;
    private float animatedWallpaperDimAlpha = 0f;
    private int animatedWallpaperPrefsVersion = -1;
    private final android.graphics.Paint animatedWallpaperDimPaint = new android.graphics.Paint();


    private long backgroundTransitionStart;

    public void invalidateBackground() {
        if (backgroundView != null) {
            backgroundView.invalidate();
        }
    }

    public int getBottomPadding() {
        return 0;
    }


    public interface SizeNotifierFrameLayoutDelegate {
        void onSizeChanged(int keyboardHeight, boolean isWidthGreater);
    }

    public SizeNotifierFrameLayout(Context context) {
        this(context, null);
    }

    public SizeNotifierFrameLayout(Context context, INavigationLayout layout) {
        super(context);
        setWillNotDraw(false);
        parentLayout = layout;
        adjustPanLayoutHelper = createAdjustPanLayoutHelper();
    }

    private class BackgroundView extends View {
        public BackgroundView(Context context) {
            super(context);
        }

        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (backgroundView == this) checkLayerType();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            checkLayerType();
        }

        @Override
        public void setVisibility(int visibility) {
            super.setVisibility(visibility);
            if (giftContainer != null) {
                giftContainer.updateVisibility();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (backgroundDrawable == null || skipBackgroundDrawing) {
                if (giftContainer != null) {
                    giftContainer.hide();
                }
                return;
            }
            if (me.s0nd3r.rustgram.core.RustAnimatedWallpaper.isEnabled()) {
                final int ver = me.s0nd3r.rustgram.core.RustAnimatedWallpaper.getVersion();
                if (ver != animatedWallpaperVersion && !animatedWallpaperLoading) {
                    animatedWallpaperLoading = true;
                    requestLayerTypeCheck();
                    final int targetW = getMeasuredWidth();
                    final int targetH = getMeasuredHeight();
                    final View targetView = this;
                    org.telegram.messenger.Utilities.globalQueue.postRunnable(() -> {
                        final AnimatedFileDrawable next = me.s0nd3r.rustgram.core.RustAnimatedWallpaper.createDrawable(targetView, targetW, targetH);
                        AndroidUtilities.runOnUIThread(() -> {
                            animatedWallpaperLoading = false;
                            requestLayerTypeCheck();
                            if (!attached || ver != me.s0nd3r.rustgram.core.RustAnimatedWallpaper.getVersion()
                                    || !me.s0nd3r.rustgram.core.RustAnimatedWallpaper.isEnabled()) {
                                me.s0nd3r.rustgram.core.RustAnimatedWallpaper.detachAndRecycle(next);
                                if (attached) postInvalidateOnAnimation();
                                return;
                            }
                            if (animatedWallpaperDrawable != null) {
                                me.s0nd3r.rustgram.core.RustAnimatedWallpaper.detachAndRecycle(animatedWallpaperDrawable);
                            }
                            animatedWallpaperDrawable = next;
                            animatedWallpaperVersion = ver;
                            if (animatedWallpaperDrawable != null) {
                                me.s0nd3r.rustgram.core.RustAnimatedWallpaper.attachAndStart(animatedWallpaperDrawable);
                                if (paused) {
                                    animatedWallpaperDrawable.stop();
                                }
                            }
                            invalidate();
                        });
                    });
                }
                if (animatedWallpaperDrawable != null) {
                    if (giftContainer != null) {
                        giftContainer.hide();
                    }
                    if (!paused && attached && !animatedWallpaperDrawable.isRunning()) {
                        me.s0nd3r.rustgram.core.RustAnimatedWallpaper.attachAndStart(animatedWallpaperDrawable);
                    }
                    final int curPrefsVer = me.s0nd3r.rustgram.core.RustAnimatedWallpaper.getVersion();
                    if (animatedWallpaperPrefsVersion != curPrefsVer) {
                        animatedWallpaperPrefsVersion = curPrefsVer;
                        animatedWallpaperScale = me.s0nd3r.rustgram.core.RustAnimatedWallpaper.getScale();
                        animatedWallpaperOffsetX = me.s0nd3r.rustgram.core.RustAnimatedWallpaper.getOffsetX();
                        animatedWallpaperOffsetY = me.s0nd3r.rustgram.core.RustAnimatedWallpaper.getOffsetY();
                        animatedWallpaperDimAlpha = me.s0nd3r.rustgram.core.RustAnimatedWallpaper.getDimAlpha();
                    }
                    final int savedClip = canvas.save();
                    final int bgH = Math.max(getMeasuredHeight(), getMeasuredHeight() - backgroundTranslationY);
                    if (backgroundTranslationY != 0) {
                        canvas.translate(0, backgroundTranslationY * 0.2f);
                    }
                    me.s0nd3r.rustgram.core.RustAnimatedWallpaper.drawScaled(
                            canvas,
                            animatedWallpaperDrawable,
                            getMeasuredWidth(),
                            bgH,
                            animatedWallpaperScale,
                            animatedWallpaperOffsetX,
                            animatedWallpaperOffsetY,
                            animatedWallpaperDimAlpha,
                            animatedWallpaperDimPaint
                    );
                    canvas.restoreToCount(savedClip);
                    checkSnowflake(canvas);
                    return;
                }
            } else if (animatedWallpaperDrawable != null) {
                me.s0nd3r.rustgram.core.RustAnimatedWallpaper.detachAndRecycle(animatedWallpaperDrawable);
                animatedWallpaperDrawable = null;
                animatedWallpaperVersion = -1;
                requestLayerTypeCheck();
            }
            Drawable newDrawable = getNewDrawable();
            boolean newMotion = getNewDrawableMotion();
            if (newDrawable != backgroundDrawable && newDrawable != null) {
                replaceBackground(newDrawable, newMotion);
            } else if (backgroundMotion != newMotion) {
                backgroundMotion = newMotion;
                checkMotion();
            }
            // A glass capture can draw this view several times within one display frame.
            final float themeAnimationValue = oldBackgroundDrawable == null ? 1f :
                    Math.min(1f, (SystemClock.uptimeMillis() - backgroundTransitionStart) / 200f);
            if (oldBackgroundDrawable != null && themeAnimationValue >= 1f) {
                detachWallpaper(oldBackgroundDrawable);
                oldBackgroundDrawable = null;
                oldBackgroundMotion = false;
                checkMotion();
            }
            for (int a = 0; a < 2; a++) {
                Drawable drawable = a == 0 ? oldBackgroundDrawable : backgroundDrawable;
                if (drawable == null) {
                    continue;
                }
                if (a == 1 && oldBackgroundDrawable != null && parentLayout != null) {
                    drawable.setAlpha((int) (255 * themeAnimationValue));
                } else {
                    drawable.setAlpha(255);
                }
                float parallaxScale;
                float translationX;
                float translationY;
                boolean drawMotion = a == 0 ? oldBackgroundMotion : backgroundMotion;
                if (drawMotion) {
                    parallaxScale = SizeNotifierFrameLayout.this.parallaxScale;
                    translationX = SizeNotifierFrameLayout.this.translationX;
                    translationY = SizeNotifierFrameLayout.this.translationY;
                } else {
                    parallaxScale = 1.0f;
                    translationX = 0;
                    translationY = 0;
                }
                if (drawable instanceof MotionBackgroundDrawable) {
                    MotionBackgroundDrawable motionBackgroundDrawable = (MotionBackgroundDrawable) drawable;
                    if (motionBackgroundDrawable.hasPattern()) {
                        int actionBarHeight = (isActionBarVisible() ? ActionBar.getCurrentActionBarHeight() : 0) + (isStatusBarVisible() && occupyStatusBar ? AndroidUtilities.statusBarHeight : 0);
                        int viewHeight = useRootView() ? getRootView().getMeasuredHeight() - actionBarHeight : getHeight();
                        float scaleX = (float) getMeasuredWidth() / (float) drawable.getIntrinsicWidth();
                        float scaleY = (float) (viewHeight) / (float) drawable.getIntrinsicHeight();
                        float scale = Math.max(scaleX, scaleY);
                        int width = (int) Math.ceil(drawable.getIntrinsicWidth() * scale * parallaxScale);
                        int height = (int) Math.ceil(drawable.getIntrinsicHeight() * scale * parallaxScale);
                        // the pattern starts at the left edge, where the wallpaper has always drawn it
                        int x = (int) translationX;
                        int y = backgroundTranslationY + (viewHeight - height) / 2 + actionBarHeight + (int) translationY;
                        canvas.save();
                        canvas.clipRect(0, actionBarHeight, width, getMeasuredHeight() - bottomClip);
                        drawable.setBounds(x, y, x + width, y + height);
                        drawable.draw(canvas);
                        checkSnowflake(canvas);
                        canvas.restore();
                        if (a == 1) {
                            placeGift(motionBackgroundDrawable);
                        }
                    } else {
                        if (a == 1 && giftContainer != null) {
                            giftContainer.hide();
                        }
                        if (bottomClip != 0) {
                            canvas.save();
                            canvas.clipRect(0, 0, getMeasuredWidth(), getRootView().getMeasuredHeight() - bottomClip);
                        }
                        // the background is moved by its bounds: the drawable never draws outside them
                        int bottom = (int) (getRootView().getMeasuredHeight() - backgroundTranslationY + translationY);
                        drawable.setBounds(0, backgroundTranslationY, getMeasuredWidth(), backgroundTranslationY + bottom);
                        drawable.draw(canvas);
                        checkSnowflake(canvas);
                        if (bottomClip != 0) {
                            canvas.restore();
                        }
                    }
                } else if (drawable instanceof ColorDrawable) {
                    if (bottomClip != 0) {
                        canvas.save();
                        canvas.clipRect(0, 0, getMeasuredWidth(), getMeasuredHeight() - bottomClip);
                    }
                    drawable.setBounds(0, 0, getMeasuredWidth(), getRootView().getMeasuredHeight());
                    drawable.draw(canvas);
                    checkSnowflake(canvas);
                    if (bottomClip != 0) {
                        canvas.restore();
                    }
                } else if (drawable instanceof GradientDrawable) {
                    if (bottomClip != 0) {
                        canvas.save();
                        canvas.clipRect(0, 0, getMeasuredWidth(), getRootView().getMeasuredHeight() - bottomClip);
                    }
                    drawable.setBounds(0, backgroundTranslationY, getMeasuredWidth(), backgroundTranslationY + getRootView().getMeasuredHeight());
                    drawable.draw(canvas);
                    checkSnowflake(canvas);
                    if (bottomClip != 0) {
                        canvas.restore();
                    }
                } else if (drawable instanceof BitmapDrawable) {
                    BitmapDrawable bitmapDrawable = (BitmapDrawable) drawable;
                    if (bitmapDrawable.getTileModeX() == Shader.TileMode.REPEAT) {
                        canvas.save();
                        float scale = 2.0f / AndroidUtilities.density;
                        canvas.scale(scale, scale);
                        drawable.setBounds(0, 0, (int) Math.ceil(getMeasuredWidth() / scale), (int) Math.ceil(getRootView().getMeasuredHeight() / scale));
                        drawable.draw(canvas);
                        checkSnowflake(canvas);
                        canvas.restore();
                    } else {
                        int actionBarHeight = (isActionBarVisible() ? ActionBar.getCurrentActionBarHeight() : 0) + (isStatusBarVisible() && occupyStatusBar ? AndroidUtilities.statusBarHeight : 0);
                        int viewHeight = useRootView() ? getRootView().getMeasuredHeight() - actionBarHeight : getHeight();
                        float scaleX = (float) getMeasuredWidth() / (float) drawable.getIntrinsicWidth();
                        float scaleY = (float) (viewHeight) / (float) drawable.getIntrinsicHeight();
                        float scale = Math.max(scaleX, scaleY);
                        int width = (int) Math.ceil(drawable.getIntrinsicWidth() * scale * parallaxScale);
                        int height = (int) Math.ceil(drawable.getIntrinsicHeight() * scale * parallaxScale);
                        int x = (getMeasuredWidth() - width) / 2 + (int) translationX;
                        int y = backgroundTranslationY + (viewHeight - height) / 2 + actionBarHeight + (int) translationY;
                        canvas.save();
                        canvas.clipRect(0, actionBarHeight, width, getMeasuredHeight() - bottomClip);
                        drawable.setBounds(x, y, x + width, y + height);
                        drawable.draw(canvas);
                        checkSnowflake(canvas);
                        canvas.restore();
                    }
                } else {
                    if (bottomClip != 0) {
                        canvas.save();
                        canvas.clipRect(0, 0, getMeasuredWidth(), getRootView().getMeasuredHeight() - bottomClip);
                    }
                    if (drawable instanceof ChatBackgroundDrawable) {
                        ((ChatBackgroundDrawable) drawable).setParent(this);
                    }
                    float x = -getMeasuredWidth() * (parallaxScale - 1f) / 2f + translationX;
                    float y = -getRootView().getMeasuredHeight() * (parallaxScale - 1f) / 2f + translationY;
                    drawable.setBounds(
                            (int) x,
                            (int) (backgroundTranslationY + y),
                            (int) (getMeasuredWidth() * parallaxScale + x),
                            (int) (backgroundTranslationY + getRootView().getMeasuredHeight() * parallaxScale + y)
                    );

                    drawable.draw(canvas);
                    checkSnowflake(canvas);
                    if (bottomClip != 0) {
                        canvas.restore();
                    }
                }
                if (a == 1 && giftContainer != null) {
                    if (!(drawable instanceof MotionBackgroundDrawable)) {
                        giftContainer.hide();
                    }
                    giftContainer.setAlpha(oldBackgroundDrawable != null && parentLayout != null ? themeAnimationValue : 1f);
                }
            }
            if (themeAnimationValue != 1f) {
                backgroundView.invalidate();
            }
        }

        @Override
        public void invalidate() {
            super.invalidate();
            onBackgroundViewInvalidate();
        }
    }

    protected void onBackgroundViewInvalidate() {

    }

    private final MotionBackgroundDrawable.GiftPlacement giftPlacement = new MotionBackgroundDrawable.GiftPlacement();

    /** Moves the gift view to the gift of the current wallpaper, whose bounds are set. */
    private void placeGift(MotionBackgroundDrawable drawable) {
        if (giftContainer == null) {
            return;
        }
        if (!drawable.getGiftPlacement(giftPlacement)) {
            giftContainer.hide();
            return;
        }
        giftContainer.place(giftPlacement);
    }

    /** The views that draw the wallpaper: they stay in place when the content moves. */
    public boolean isBackgroundChild(View child) {
        return child != null && (child == backgroundView || child == giftContainer);
    }

    /**
     * The animated gift of a gift wallpaper, over the background view but not in it: the gift invalidates only
     * its own area, and the wallpaper under it can be kept in a layer. The container is the gift's bounding box
     * and clips to it: the chat's content view does not clip its children, so without it an invalidated gift
     * would damage the whole window. It is moved to the gift with translation, in the background view's
     * coordinates whatever the parent's layout does; the gift inside is rotated around the container's center.
     */
    private final class GiftContainer extends FrameLayout {
        final GiftView gift;
        private float centerX, centerY;
        private boolean placed;

        GiftContainer(Context context) {
            super(context);
            setVisibility(INVISIBLE);
            gift = new GiftView(context);
            addView(gift, new FrameLayout.LayoutParams(0, 0, Gravity.TOP | Gravity.LEFT));
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            applyPosition();
        }

        void place(MotionBackgroundDrawable.GiftPlacement p) {
            final int w = Math.max(1, (int) Math.ceil(p.width));
            final int h = Math.max(1, (int) Math.ceil(p.height));
            final double angle = Math.toRadians(p.rotation);
            final float cos = (float) Math.abs(Math.cos(angle)), sin = (float) Math.abs(Math.sin(angle));
            // the rotated gift's bounding box, one pixel wider on each side for the antialiased edges
            final int cw = (int) Math.ceil(p.width * cos + p.height * sin) + 2;
            final int ch = (int) Math.ceil(p.width * sin + p.height * cos) + 2;
            resize(this, cw, ch);
            resize(gift, w, h);
            gift.setScaleX(p.width / w);
            gift.setScaleY((p.mirrored ? -1 : 1) * p.height / h);
            gift.setRotation(p.rotation);
            gift.setTranslationX((cw - w) / 2f);
            gift.setTranslationY((ch - h) / 2f);
            centerX = p.centerX;
            centerY = p.centerY;
            applyPosition();
            placed = true;
            updateVisibility();
        }

        void hide() {
            placed = false;
            updateVisibility();
        }

        void updateVisibility() {
            final int visibility = placed && backgroundView != null ? backgroundView.getVisibility() : INVISIBLE;
            setVisibility(visibility == VISIBLE ? VISIBLE : INVISIBLE);
        }

        private void applyPosition() {
            if (backgroundView == null) {
                return;
            }
            setTranslationX(backgroundView.getLeft() + centerX - (getLeft() + getWidth() / 2f));
            setTranslationY(backgroundView.getTop() + centerY - (getTop() + getHeight() / 2f));
        }
    }

    /**
     * Sets a view's size at once, without waiting for a layout pass. The parent's next pass measures the same
     * size: the layout params say it, and requestLayout drops the sizes the view cached for earlier measure specs.
     */
    private static void resize(View view, int width, int height) {
        final ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp.width == width && lp.height == height && view.getWidth() == width && view.getHeight() == height) {
            return;
        }
        lp.width = width;
        lp.height = height;
        view.requestLayout();
        view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        view.layout(view.getLeft(), view.getTop(), view.getLeft() + width, view.getTop() + height);
    }

    /** Draws the gift of the current wallpaper into its own bounds. */
    private final class GiftView extends View {
        GiftView(Context context) {
            super(context);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (!(backgroundDrawable instanceof MotionBackgroundDrawable) || backgroundView == null) {
                return;
            }
            ((MotionBackgroundDrawable) backgroundDrawable).drawGift(canvas, getWidth(), getHeight());
        }
    }

    public void onUpdateBackgroundDrawable(Drawable drawable) {

    }


    public void setBackgroundImage(Drawable bitmap, boolean motion) {
        if (backgroundDrawable == bitmap) {
            if (bitmap != null && backgroundMotion != motion) {
                backgroundMotion = motion;
                checkMotion();
                backgroundView.invalidate();
            }
            return;
        }
        if (backgroundView == null) {
            addView(backgroundView = new BackgroundView(getContext()), 0, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
            addView(giftContainer = new GiftContainer(getContext()), 1, new FrameLayout.LayoutParams(0, 0, Gravity.TOP | Gravity.LEFT));
            giftView = giftContainer.gift;
        }
        replaceBackground(bitmap, motion);
        backgroundView.invalidate();
        checkLayerType();
    }

    private void attachWallpaper(Drawable drawable, boolean current) {
        if (!attached) {
            return;
        }
        if (drawable instanceof ChatBackgroundDrawable) {
            ((ChatBackgroundDrawable) drawable).onAttachedToWindow(backgroundView);
        } else if (drawable instanceof MotionBackgroundDrawable) {
            MotionBackgroundDrawable wallpaper = (MotionBackgroundDrawable) drawable;
            wallpaper.setParentView(backgroundView);
            wallpaper.setOnStaticChangedListener(current ? staticChangedListener : null);
            wallpaper.setGiftView(current ? giftView : null);
            if (!wallpaper.isAttached) {
                wallpaper.onAttachedToWindow();
            }
        }
    }

    private void detachWallpaper(Drawable drawable) {
        if (attached && drawable instanceof ChatBackgroundDrawable) {
            ((ChatBackgroundDrawable) drawable).onDetachedFromWindow(backgroundView);
        } else if (drawable instanceof MotionBackgroundDrawable) {
            MotionBackgroundDrawable wallpaper = (MotionBackgroundDrawable) drawable;
            // Another visible chat may already have taken ownership of the cached drawable.
            if (wallpaper.hasParentView(backgroundView)) {
                wallpaper.setParentView(null);
                wallpaper.setOnStaticChangedListener(null);
                wallpaper.setGiftView(null);
                if (wallpaper.isAttached) {
                    wallpaper.onDetachedFromWindow();
                }
            }
        }
    }

    private void replaceBackground(Drawable next, boolean motion) {
        // A quick second switch can interrupt the previous crossfade.
        detachWallpaper(oldBackgroundDrawable);
        oldBackgroundDrawable = null;
        oldBackgroundMotion = false;
        if (attached && backgroundDrawable != null && next != null && parentLayout != null && Theme.isAnimatingColor()) {
            oldBackgroundDrawable = backgroundDrawable;
            oldBackgroundMotion = backgroundMotion;
            if (backgroundDrawable instanceof MotionBackgroundDrawable) {
                MotionBackgroundDrawable old = (MotionBackgroundDrawable) backgroundDrawable;
                if (old.hasParentView(backgroundView)) {
                    old.setOnStaticChangedListener(null);
                    old.setGiftView(null);
                }
            }
        } else {
            detachWallpaper(backgroundDrawable);
        }
        backgroundDrawable = next;
        backgroundMotion = next != null && motion;
        attachWallpaper(next, true);
        if (oldBackgroundDrawable != null) backgroundTransitionStart = SystemClock.uptimeMillis();
        onUpdateBackgroundDrawable(backgroundDrawable);
        checkMotion();
    }

    private void checkMotion() {
        boolean motion = oldBackgroundMotion || backgroundMotion;
        if (motion) {
            if (parallaxEffect == null) {
                parallaxEffect = new WallpaperParallaxEffect(getContext());
                parallaxEffect.setCallback((offsetX, offsetY, angle) -> {
                    translationX = offsetX;
                    translationY = offsetY;
                    bgAngle = angle;
                    if (backgroundView != null) {
                        backgroundView.invalidate();
                    }
                });
                if (getMeasuredWidth() != 0 && getMeasuredHeight() != 0) {
                    parallaxScale = parallaxEffect.getScale(getMeasuredWidth(), getMeasuredHeight());
                }
            }
            if (!paused && attached) {
                parallaxEffect.setEnabled(true);
            }
        } else if (parallaxEffect != null) {
            parallaxEffect.setEnabled(false);
            parallaxEffect = null;
            parallaxScale = 1.0f;
            translationX = 0;
            translationY = 0;
        }
        requestLayerTypeCheck();
    }

    private final Runnable staticChangedListener = this::checkLayerType;
    private boolean layerCheckPosted;

    // Wallpaper changes can happen inside onDraw. Defer layer changes until the next frame.
    private void requestLayerTypeCheck() {
        if (attached && !layerCheckPosted) {
            layerCheckPosted = true;
            postOnAnimation(staticChangedListener);
        }
    }

    // Limit the separate RGBA layer to 16 MiB. The animated gift has its own view above this layer.
    private static final int MAX_LAYER_PIXELS = 4 * 1024 * 1024;

    private void checkLayerType() {
        if (layerCheckPosted) {
            removeCallbacks(staticChangedListener);
            layerCheckPosted = false;
        }
        if (backgroundView == null) return;
        final long pixels = (long) backgroundView.getWidth() * backgroundView.getHeight();
        final boolean cache = attached && !paused && !skipBackgroundDrawing
            && pixels > 0 && pixels <= MAX_LAYER_PIXELS
            && backgroundView.isShown() && backgroundView.isHardwareAccelerated()
            && backgroundDrawable instanceof MotionBackgroundDrawable
            && ((MotionBackgroundDrawable) backgroundDrawable).hasParentView(backgroundView)
            && ((MotionBackgroundDrawable) backgroundDrawable).isStatic()
            && parallaxEffect == null && oldBackgroundDrawable == null && snowflakesEffect == null
            && animatedWallpaperDrawable == null && !animatedWallpaperLoading
            && !me.s0nd3r.rustgram.core.RustAnimatedWallpaper.isEnabled();
        final int type = cache ? LAYER_TYPE_HARDWARE : LAYER_TYPE_NONE;
        if (backgroundView.getLayerType() != type) {
            backgroundView.setLayerType(type, null);
        }
    }

    public Drawable getBackgroundImage() {
        return backgroundDrawable;
    }

    public void setDelegate(SizeNotifierFrameLayoutDelegate delegate) {
        this.delegate = delegate;
    }
    public void addDelegate(SizeNotifierFrameLayoutDelegate delegate) {
        this.delegates.add(delegate);
    }
    public void removeDelegate(SizeNotifierFrameLayoutDelegate delegate) {
        this.delegates.remove(delegate);
    }


    public void setOccupyStatusBar(boolean value) {
        occupyStatusBar = value;
    }

    public void onPause() {
        if (parallaxEffect != null) {
            parallaxEffect.setEnabled(false);
        }
        paused = true;
        checkLayerType();
        if (snowflakesEffect != null) {
            snowflakesEffect.setPaused(true);
        }
        if (animatedWallpaperDrawable != null) {
            animatedWallpaperDrawable.stop();
        }
    }

    public void onResume() {
        if (parallaxEffect != null && attached) {
            parallaxEffect.setEnabled(true);
        }
        paused = false;
        if (attached && backgroundDrawable instanceof MotionBackgroundDrawable &&
                !((MotionBackgroundDrawable) backgroundDrawable).hasParentView(backgroundView)) {
            // A chat higher in the stack may have borrowed the process-wide wallpaper.
            attachWallpaper(backgroundDrawable, true);
            backgroundView.invalidate();
        }
        checkLayerType();
        if (animatedWallpaperDrawable != null && attached) {
            me.s0nd3r.rustgram.core.RustAnimatedWallpaper.attachAndStart(animatedWallpaperDrawable);
            if (backgroundView != null) {
                backgroundView.postInvalidateOnAnimation();
            }
        }
        if (snowflakesEffect != null) {
            snowflakesEffect.setPaused(false);
            if (backgroundView != null) {
                backgroundView.postInvalidateOnAnimation();
            }
        }
    }

    public boolean hasAnimatedWallpaper() {
        return animatedWallpaperDrawable != null && me.s0nd3r.rustgram.core.RustAnimatedWallpaper.isEnabled();
    }

    public void drawAnimatedWallpaper(Canvas canvas, int width, int height) {
        if (animatedWallpaperDrawable == null || width <= 0 || height <= 0) return;
        final int curPrefsVer = me.s0nd3r.rustgram.core.RustAnimatedWallpaper.getVersion();
        if (animatedWallpaperPrefsVersion != curPrefsVer) {
            animatedWallpaperPrefsVersion = curPrefsVer;
            animatedWallpaperScale = me.s0nd3r.rustgram.core.RustAnimatedWallpaper.getScale();
            animatedWallpaperOffsetX = me.s0nd3r.rustgram.core.RustAnimatedWallpaper.getOffsetX();
            animatedWallpaperOffsetY = me.s0nd3r.rustgram.core.RustAnimatedWallpaper.getOffsetY();
            animatedWallpaperDimAlpha = me.s0nd3r.rustgram.core.RustAnimatedWallpaper.getDimAlpha();
        }
        final int savedClip = canvas.save();
        final int bgH = Math.max(height, height - backgroundTranslationY);
        if (backgroundTranslationY != 0) {
            canvas.translate(0, backgroundTranslationY * 0.2f);
        }
        me.s0nd3r.rustgram.core.RustAnimatedWallpaper.drawScaled(
                canvas,
                animatedWallpaperDrawable,
                width,
                bgH,
                animatedWallpaperScale,
                animatedWallpaperOffsetX,
                animatedWallpaperOffsetY,
                animatedWallpaperDimAlpha,
                animatedWallpaperDimPaint
        );
        canvas.restoreToCount(savedClip);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        notifyHeightChanged();
    }

    public int measureKeyboardHeight() {
        View rootView = getRootView();
        getWindowVisibleDisplayFrame(rect);
        if (rect.bottom == 0 && rect.top == 0) {
            return 0;
        }
        int usableViewHeight = rootView.getHeight() - (rect.top != 0 ? AndroidUtilities.statusBarHeight : 0) - AndroidUtilities.getViewInset(rootView);
        return keyboardHeight = Math.max(0, usableViewHeight - (rect.bottom - rect.top));
    }

    public int getKeyboardHeight() {
        return keyboardHeight;
    }

    public void notifyHeightChanged() {
        if (parallaxEffect != null) {
            parallaxScale = parallaxEffect.getScale(getMeasuredWidth(), getMeasuredHeight());
        }
        if (delegate != null || !delegates.isEmpty()) {
            keyboardHeight = measureKeyboardHeight();
            final boolean isWidthGreater = AndroidUtilities.displaySize.x > AndroidUtilities.displaySize.y;
            post(() -> {
                if (delegate != null) {
                    delegate.onSizeChanged(keyboardHeight, isWidthGreater);
                }
                for (int i = 0; i < delegates.size(); ++i) {
                    delegates.get(i).onSizeChanged(keyboardHeight, isWidthGreater);
                }
            });
        }
    }

    public void setBottomClip(int value) {
        if (value != bottomClip) {
            bottomClip = value;
            if (backgroundView != null) {
                backgroundView.invalidate();
            }
        }
    }

    public void setBackgroundTranslation(int translation) {
        if (translation != backgroundTranslationY) {
            backgroundTranslationY = translation;
            if (backgroundView != null) {
                backgroundView.invalidate();
            }
        }
    }

    public int getBackgroundTranslationY() {
        if (backgroundDrawable instanceof MotionBackgroundDrawable) {
            return backgroundTranslationY;
        } else if (backgroundDrawable instanceof ChatBackgroundDrawable) {
            return backgroundTranslationY;
        }
        return 0;
    }

    public int getBackgroundSizeY() {
        int offset = 0;
        if (backgroundDrawable instanceof ChatBackgroundDrawable) {
            offset = backgroundTranslationY;
        }
        return getMeasuredHeight() - offset;
    }

    public int getHeightWithKeyboard() {
        return keyboardHeight + getMeasuredHeight();
    }

    public void setEmojiKeyboardHeight(int height) {
        if (emojiHeight != height) {
            emojiHeight = height;
            if (backgroundView != null) {
                backgroundView.invalidate();
            }
        }
    }

    public void setEmojiOffset(boolean animInProgress, float offset) {
        if (emojiOffset != offset || animationInProgress != animInProgress) {
            emojiOffset = offset;
            animationInProgress = animInProgress;
            if (backgroundView != null) {
                backgroundView.invalidate();
            }
        }
    }

    public void setScrollSettling(boolean settling) {
        // Retained for chat scroll listeners; capture is owned by the glass source now.
        this.scrollSettling = settling;
    }

    private void checkSnowflake(Canvas canvas) {
        if (backgroundView != null && CherrygramChatsConfig.INSTANCE.getDrawSnowInChat() /*Theme.canStartHolidayAnimation() && LiteMode.isEnabled(LiteMode.FLAG_CHAT_BACKGROUND)*/) {
            if (snowflakesEffect == null) {
                snowflakesEffect = new CGSnowflakesEffect(1);
                requestLayerTypeCheck();
                snowflakesEffect.setForcedColor(0xFFFFFFFF);
                snowflakesEffect.setPaused(paused);
            }
            snowflakesEffect.onDraw(backgroundView, canvas);
        } else if (snowflakesEffect != null) {
            snowflakesEffect.setPaused(true);
            snowflakesEffect = null;
            requestLayerTypeCheck();
        }
    }

    protected boolean useRootView() {
        return true;
    }

    protected boolean isActionBarVisible() {
        return true;
    }

    protected boolean isStatusBarVisible() {
        return true;
    }

    protected AdjustPanLayoutHelper createAdjustPanLayoutHelper() {
        return null;
    }

    public void setSkipBackgroundDrawing(boolean skipBackgroundDrawing) {
        if (this.skipBackgroundDrawing != skipBackgroundDrawing) {
            this.skipBackgroundDrawing = skipBackgroundDrawing;
            requestLayerTypeCheck();
            if (backgroundView != null) {
                backgroundView.invalidate();
            }
        }
    }

    protected Drawable getNewDrawable() {
        return Theme.getCachedWallpaperNonBlocking();
    }

    protected boolean getNewDrawableMotion() {
        return Theme.isWallpaperMotion();
    }

    @Override
    protected boolean verifyDrawable(Drawable who) {
        return who == getBackgroundImage() || super.verifyDrawable(who);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        attachWallpaper(oldBackgroundDrawable, false);
        attachWallpaper(backgroundDrawable, true);
        if (parallaxEffect != null && !paused) {
            parallaxEffect.setEnabled(true);
        }
        checkLayerType();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        detachWallpaper(backgroundDrawable);
        detachWallpaper(oldBackgroundDrawable);
        attached = false;
        checkLayerType();
        if (parallaxEffect != null) {
            parallaxEffect.setEnabled(false);
        }
        if (animatedWallpaperDrawable != null) {
            me.s0nd3r.rustgram.core.RustAnimatedWallpaper.detachAndRecycle(animatedWallpaperDrawable);
            animatedWallpaperDrawable = null;
            animatedWallpaperVersion = -1;
        }
    }

    @Override
    public void updateColors() {

    }
}
