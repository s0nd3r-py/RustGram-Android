package org.telegram.ui;

import static org.telegram.ui.ActionBar.ActionBarLayout.findScrollingChild;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Build;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewParent;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.core.view.ViewCompat;
import androidx.dynamicanimation.animation.FloatValueHolder;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.AnimationNotificationsLocker;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.INavigationLayout;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.CubicBezierInterpolator;

public abstract class RightSlidingDialogContainer extends FrameLayout {

    BaseFragment currentFragment;
    View currentFragmentView;
    View currentFragmentFullscreenView;
    ActionBar currentActionBarView;

    float openedProgress = 0;
    boolean isOpenned;
    ValueAnimator openAnimator;
    private AnimationNotificationsLocker notificationsLocker = new AnimationNotificationsLocker();
    private int currentAccount = UserConfig.selectedAccount;
    public static long fragmentDialogId;
    boolean isPaused;
    public int fragmentViewPadding;
    INavigationLayout navigationLayout;

    public RightSlidingDialogContainer(@NonNull Context context) {
        super(context);
    }

    public void presentFragment(INavigationLayout navigationLayout, BaseFragment fragment) {
        if (isPaused) {
            return;
        }
        finishPendingTransitions();
        this.navigationLayout = navigationLayout;
        if (fragment.onFragmentCreate()) {
            fragment.setInPreviewMode(true);
            fragment.setParentLayout(navigationLayout);
            View view = fragment.performCreateView(getContext());

            fragment.onResume();
            fragment.setPreviewDelegate(this::finishPreview);
            BaseFragment oldFragment = currentFragment;
            View oldFullscreenView = currentFragmentFullscreenView;
            if (oldFragment != null) {
                oldFragment.setPreviewDelegate(null);
                if (currentActionBarView != null) {
                    currentActionBarView.listenToBackgroundUpdate(null);
                }
            }
            currentActionBarView = null;
            currentFragmentFullscreenView = null;
            addView(currentFragmentView = view);
            if (fragment instanceof BaseFragmentWithFullscreen) {
                currentFragmentFullscreenView = ((BaseFragmentWithFullscreen) fragment).getFullscreenView();
                addView(currentFragmentFullscreenView);
            }
            currentFragment = fragment;

            fragmentDialogId = 0;
            if (currentFragment instanceof TopicsFragment) {
                fragmentDialogId = -((TopicsFragment) currentFragment).chatId;
            }
            if (fragment.getActionBar() != null) {
                addView(currentActionBarView = fragment.getActionBar());
                currentActionBarView.listenToBackgroundUpdate(this::invalidate);
            }


            if (oldFragment != null) {
                animateReplace(oldFragment, oldFullscreenView);
            } else if (!isOpenned) {
                isOpenned = true;
                if (!SharedConfig.animationsEnabled()) {
                    openAnimationStarted(true);
                    fragment.onTransitionAnimationStart(true, false);
                    fragment.onTransitionAnimationEnd(true, false);
                    openedProgress = 1f;
                    updateOpenAnimationProgress();
                    openAnimationFinished(false);
                    ViewCompat.requestApplyInsets(this);
                    return;
                }
                notificationsLocker.lock();
                openAnimator = ValueAnimator.ofFloat(0, 1f);
                openedProgress = 0;
                openAnimationStarted(true);
                updateOpenAnimationProgress();
                fragment.onTransitionAnimationStart(true, false);
                openAnimator.addUpdateListener(animation -> {
                    openedProgress = (float) animation.getAnimatedValue();
                    updateOpenAnimationProgress();
                });
                openAnimator.addListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        if (openAnimator == null) {
                            return;
                        }
                        openAnimator = null;
                        notificationsLocker.unlock();
                        fragment.onTransitionAnimationEnd(true, false);
                        openedProgress = 1f;
                        updateOpenAnimationProgress();
                        openAnimationFinished(false);
                    }
                });
                openAnimator.setDuration(250);
                openAnimator.setInterpolator(CubicBezierInterpolator.DEFAULT);
                openAnimator.setStartDelay(SharedConfig.getDevicePerformanceClass() >= SharedConfig.PERFORMANCE_CLASS_HIGH ? 50 : 150);
                openAnimator.start();
            }

            ViewCompat.requestApplyInsets(this);
        }
    }

    private SpringAnimation replaceAnimation;

    // A previous end listener must finish against the views it actually owns.
    private void finishPendingTransitions() {
        if (openAnimator != null) {
            openAnimator.end();
        }
        if (replaceAnimation != null) {
            replaceAnimation.cancel();
        }
    }

    private void removeReplacedFragment(BaseFragment oldFragment, View oldFullscreenView) {
        View oldView = oldFragment.getFragmentView();
        ActionBar oldBar = oldFragment.getActionBar();
        oldFragment.onPause();
        oldFragment.onFragmentDestroy();
        if (oldView != null) {
            removeView(oldView);
        }
        if (oldBar != null) {
            removeView(oldBar);
        }
        if (oldFullscreenView != null) {
            removeView(oldFullscreenView);
        }
    }

    private void animateReplace(BaseFragment oldFragment, View oldFullscreenView) {
        BaseFragment currentFragment = this.currentFragment;

        if (!SharedConfig.animationsEnabled()) {
            currentFragment.onTransitionAnimationStart(true, false);
            currentFragment.onTransitionAnimationEnd(true, false);
            setReplaceProgress(oldFragment, currentFragment, 1f);
            removeReplacedFragment(oldFragment, oldFullscreenView);
            return;
        }
        currentFragment.onTransitionAnimationStart(true, false);
        notificationsLocker.lock();
        replaceAnimation = new SpringAnimation(new FloatValueHolder(0f));
        replaceAnimation.setSpring(new SpringForce(1000f)
                .setStiffness(400f)
                .setDampingRatio(1f));

        setReplaceProgress(oldFragment, currentFragment, 0f);
        replaceAnimation.addUpdateListener((animation, value, velocity) ->
                setReplaceProgress(oldFragment, currentFragment, value / 1000f));
        replaceAnimation.addEndListener((animation, canceled, value, velocity) -> {
            if (replaceAnimation == null) {
                return;
            }
            replaceAnimation = null;
            currentFragment.onTransitionAnimationEnd(true, false);
            setReplaceProgress(oldFragment, currentFragment, 1f);
            removeReplacedFragment(oldFragment, oldFullscreenView);
            notificationsLocker.unlock();
        });
        replaceAnimation.start();
    }

    private void setReplaceProgress(BaseFragment oldFragment, BaseFragment currentFragment, float p) {
        View oldView = oldFragment.getFragmentView();
        View newView = currentFragment.getFragmentView();
        int width = oldView != null ? oldView.getMeasuredWidth() : getMeasuredWidth();
        if (oldView != null) {
            oldView.setAlpha(1f - p);
            oldView.setTranslationX(width * 0.6f * p);
        }
        oldFragment.setPreviewOpenedProgress(1f - p);
        if (newView != null) {
            newView.setAlpha(1f);
            newView.setTranslationX(width * (1f - p));
        }
        currentFragment.setPreviewReplaceProgress(p);
    }

    protected void updateOpenAnimationProgress() {
        if (replaceAnimation != null || !hasFragment()) {
            return;
        }
        setOpenProgress(openedProgress);
        if (currentFragmentView != null) {
            currentFragmentView.setTranslationX((getMeasuredWidth() - AndroidUtilities.dp(getRightPaddingSize())) * (1f - openedProgress));
        }
        if (currentActionBarView != null) {
            currentActionBarView.setTranslationX(AndroidUtilities.dp(48) * (1f - openedProgress));
        }
        if (currentFragment != null) {
            currentFragment.setPreviewOpenedProgress(openedProgress);
        }
        invalidate();
    }

    int lastSize;

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int stausBarHeight = getOccupyStatusbar() ?  AndroidUtilities.statusBarHeight : 0;
        if (currentFragmentView != null) {
            LayoutParams layoutParams = (LayoutParams) currentFragmentView.getLayoutParams();
            layoutParams.leftMargin = AndroidUtilities.dp(getRightPaddingSize());
            layoutParams.topMargin = ActionBar.getCurrentActionBarHeight() + stausBarHeight + fragmentViewPadding;
        }
        if (currentActionBarView != null) {
            LayoutParams layoutParams = (LayoutParams) currentActionBarView.getLayoutParams();
            layoutParams.topMargin = stausBarHeight;
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        int size = getMeasuredHeight() + getMeasuredWidth() << 16;
        if (lastSize != size) {
            lastSize = size;
            updateOpenAnimationProgress();
        }
    }

    void setOpenProgress(float progress) {

    }

    public boolean hasFragment() {
        return currentFragment != null;
    }

    public void finishPreview() {
        if (!isOpenned) {
            return;
        }
        finishPendingTransitions();
        openAnimationStarted(false);
        finishPreviewInernal();
    }

    private void releaseCurrentFragment() {
        if (currentFragment == null) {
            return;
        }
        currentFragment.setPreviewDelegate(null);
        if (currentActionBarView != null) {
            currentActionBarView.listenToBackgroundUpdate(null);
        }
        if (currentFragment instanceof TopicsFragment && fragmentDialogId == -((TopicsFragment) currentFragment).chatId) {
            fragmentDialogId = 0;
        }
        currentFragment.onPause();
        currentFragment.onFragmentDestroy();
        removeAllViews();
        currentFragment = null;
        currentFragmentView = null;
        currentFragmentFullscreenView = null;
        currentActionBarView = null;
        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.needCheckSystemBarColors);
    }

    public void finishPreviewInernal() {
        isOpenned = false;
        if (!SharedConfig.animationsEnabled()) {
            openedProgress = 0;
            updateOpenAnimationProgress();
            releaseCurrentFragment();
            openAnimationFinished(false);

            return;
        }
        notificationsLocker.lock();
        openAnimator = ValueAnimator.ofFloat(openedProgress, 0);
        openAnimator.addUpdateListener(animation -> {
            openedProgress = (float) animation.getAnimatedValue();
            updateOpenAnimationProgress();
        });
        openAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (openAnimator == null) {
                    return;
                }
                openAnimator = null;
                openedProgress = 0;
                updateOpenAnimationProgress();
                notificationsLocker.unlock();
                releaseCurrentFragment();
                openAnimationFinished(false);

            }
        });
        openAnimator.setDuration(250);
        openAnimator.setInterpolator(CubicBezierInterpolator.DEFAULT);
        openAnimator.start();
    }

    public interface BaseFragmentWithFullscreen {
        View getFullscreenView();
    }

    private int startedTrackingPointerId;
    private boolean maybeStartTracking;
    protected boolean startedTracking;
    private int startedTrackingX;
    private int startedTrackingY;
    private VelocityTracker velocityTracker;
    public boolean enabled = true;
    float swipeBackX;

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        return onTouchEvent(ev);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (navigationLayout != null && navigationLayout.isInPreviewMode()) {
            return false;
        }
        if (isOpenned && hasFragment() && enabled) {
            if (ev != null && ev.getAction() == MotionEvent.ACTION_DOWN) {
                startedTrackingPointerId = ev.getPointerId(0);
                maybeStartTracking = true;
                startedTrackingX = (int) ev.getX();
                startedTrackingY = (int) ev.getY();
                if (velocityTracker != null) {
                    velocityTracker.clear();
                }
            } else if (ev != null && ev.getAction() == MotionEvent.ACTION_MOVE && ev.getPointerId(0) == startedTrackingPointerId) {
                if (velocityTracker == null) {
                    velocityTracker = VelocityTracker.obtain();
                }
                int dx = Math.max(0, (int) (ev.getX() - startedTrackingX));
                int dy = Math.abs((int) ev.getY() - startedTrackingY);
                velocityTracker.addMovement(ev);
                if (maybeStartTracking && !startedTracking && dx >= AndroidUtilities.getPixelsInCM(0.4f, true) && Math.abs(dx) / 3 > dy) {
//                    BaseFragment currentFragment = fragmentsStack.get(fragmentsStack.size() - 1);
                    if (findScrollingChild(this, ev.getX(), ev.getY()) == null) {
                        prepareForMoving(ev);
                    } else {
                        maybeStartTracking = false;
                    }
                } else if (startedTracking) {
//                    if (!beginTrackingSent) {
//                        if (parentActivity.getCurrentFocus() != null) {
//                            AndroidUtilities.hideKeyboard(parentActivity.getCurrentFocus());
//                        }
//                        BaseFragment currentFragment = fragmentsStack.get(fragmentsStack.size() - 1);
//                        currentFragment.onBeginSlide();
//                        beginTrackingSent = true;
//                    }
//                    containerView.setTranslationX(dx);
                    swipeBackX = dx;
                    openedProgress = Utilities.clamp(1f - swipeBackX / getMeasuredWidth(), 1f, 0);
                    updateOpenAnimationProgress();
//                    setInnerTranslationX(dx);
                }
            } else if (ev != null && ev.getPointerId(0) == startedTrackingPointerId && (ev.getAction() == MotionEvent.ACTION_CANCEL || ev.getAction() == MotionEvent.ACTION_UP || ev.getAction() == MotionEvent.ACTION_POINTER_UP)) {
                if (velocityTracker == null) {
                    velocityTracker = VelocityTracker.obtain();
                }
                velocityTracker.computeCurrentVelocity(1000);

                if (startedTracking) {
                    float x = swipeBackX;
                    float velX = velocityTracker.getXVelocity();
                    float velY = velocityTracker.getYVelocity();
                    final boolean backAnimation = x < getMeasuredWidth() / 3.0f && (velX < 3500 || velX < velY);

                    if (!backAnimation) {
                        finishPreviewInernal();
                    } else {
                        openAnimator = ValueAnimator.ofFloat(openedProgress, 1f);
                        openAnimator.addUpdateListener(animation -> {
                            openedProgress = (float) animation.getAnimatedValue();
                            updateOpenAnimationProgress();
                        });
                        openAnimator.addListener(new AnimatorListenerAdapter() {
                            @Override
                            public void onAnimationEnd(Animator animation) {
                                if (openAnimator == null) {
                                    return;
                                }
                                openAnimator = null;
                                openAnimationFinished(true);
                            }
                        });
                        openAnimator.setDuration(250);
                        openAnimator.setInterpolator(CubicBezierInterpolator.DEFAULT);
                        openAnimator.start();
                    }
                }
                maybeStartTracking = false;
                startedTracking = false;

                if (velocityTracker != null) {
                    velocityTracker.recycle();
                    velocityTracker = null;
                }
            } else if (ev == null) {
                maybeStartTracking = false;
                startedTracking = false;
                if (velocityTracker != null) {
                    velocityTracker.recycle();
                    velocityTracker = null;
                }
            }
            return startedTracking;
        }
        return false;
    }

    private void prepareForMoving(MotionEvent ev) {
        finishPendingTransitions();
        maybeStartTracking = false;
        startedTracking = true;
        startedTrackingX = (int) ev.getX();
        openAnimationStarted(false);
    }

    float currentTop;
    public void setCurrentTop(int top) {
        if (currentTop != top && getOverlayAlpha() > 0f) {
            invalidate();
        }
        currentTop = top;
        if (currentFragmentView != null) {
            currentFragmentView.setTranslationY(top - currentFragmentView.getTop() + fragmentViewPadding);
        }
        if (currentFragmentFullscreenView != null) {
            currentFragmentFullscreenView.setTranslationY(top - currentFragmentFullscreenView.getTop());
        }
    }

    public void openAnimationFinished(boolean backward) {

    }

    abstract boolean getOccupyStatusbar();

    public void openAnimationStarted(boolean open) {

    }

    public long getCurrentFragmetDialogId() {
        return fragmentDialogId;
    }

    public static int getRightPaddingSize() {
        return SharedConfig.useThreeLinesLayout ? 74 : 76;
    }

    public View getFragmentView() {
        return currentFragmentView;
    }

    public void onPause() {
        isPaused = true;
        if (currentFragment != null) {
            currentFragment.onPause();
        }
    }

    public void onResume() {
        isPaused = false;
        if (currentFragment != null) {
            currentFragment.onResume();
        }
    }

    public BaseFragment getFragment() {
        return currentFragment;
    }

    private Paint actionModePaint;

    private float getOverlayAlpha() {
        if (currentActionBarView == null || openedProgress <= 0f) {
            return 0f;
        }
        View actionMode = currentActionBarView.getActionMode();
        return openedProgress * Math.max(actionMode == null ? 0f : actionMode.getAlpha(), currentActionBarView.searchFieldVisibleAlpha);
    }

    // The overlay is recorded in this container's display list. Refresh it when the bar
    // changes (including its cursor and back drawable), without polling while idle.
    @android.annotation.TargetApi(26)
    @Override
    public void onDescendantInvalidated(@NonNull View child, @NonNull View target) {
        super.onDescendantInvalidated(child, target);
        if (child == currentActionBarView && getOverlayAlpha() > 0f) {
            invalidate();
        }
    }

    @Override
    public ViewParent invalidateChildInParent(int[] location, Rect dirty) {
        if (Build.VERSION.SDK_INT < 26 && getOverlayAlpha() > 0f) {
            invalidate();
        }
        return super.invalidateChildInParent(location, dirty);
    }

    @Override
    protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
        if (child == currentActionBarView && currentActionBarView.getActionMode() != null && currentActionBarView.getActionMode().getAlpha() == 1f) {
            // Returning true tells ViewGroup to schedule another animation frame.
            return false;
        }
        return super.drawChild(canvas, child, drawingTime);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        float alpha = getOverlayAlpha();
        if (currentFragment != null && currentActionBarView != null && alpha > 0) {
            if (actionModePaint == null) {
                actionModePaint = new Paint();
            }
            actionModePaint.setColor(Theme.getColor(Theme.key_actionBarActionModeDefault));
            if (alpha == 1) {
                canvas.save();
            } else {
                canvas.saveLayerAlpha(0, 0, getMeasuredWidth(), currentTop, (int) (255 * alpha), Canvas.ALL_SAVE_FLAG);
            }
            canvas.drawRect(0, 0, getMeasuredWidth(), currentTop, actionModePaint);

            canvas.translate(currentActionBarView.getX(), currentActionBarView.getY());

            View backButton = currentActionBarView.getBackButton();
            if (backButton != null) {
                canvas.save();
                canvas.translate(backButton.getX(), backButton.getY());
                backButton.draw(canvas);
                canvas.restore();
            }

            if (currentActionBarView.getActionMode() != null) {
                if (alpha != openedProgress * currentActionBarView.getActionMode().getAlpha()) {
                    currentActionBarView.draw(canvas);
                    canvas.saveLayerAlpha(0, 0, getMeasuredWidth(), currentTop, (int) (255 * currentActionBarView.getActionMode().getAlpha()), Canvas.ALL_SAVE_FLAG);
                    currentActionBarView.getActionMode().draw(canvas);
                    canvas.restore();
                } else {
                    currentActionBarView.getActionMode().draw(canvas);
                }
            } else {
                currentActionBarView.draw(canvas);
            }
            canvas.restore();
        }
    }

    public boolean isActionModeShowed() {
        return currentFragment != null && currentActionBarView != null && currentActionBarView.isActionModeShowed();
    }

    public void setFragmentViewPadding(int fragmentViewPadding) {
        this.fragmentViewPadding = fragmentViewPadding;
    }

    public void setTransitionPaddingBottom(int transitionPadding) {
        if (currentFragment instanceof TopicsFragment) {
            ((TopicsFragment)currentFragment).setTransitionPadding(transitionPadding);
        }
    }

    @Override
    public void removeViewInLayout(View view) {
        super.removeViewInLayout(view);
        if (view == currentFragmentView) {
            finishPreview();
        }
    }

    @Override
    public void removeView(View view) {
        super.removeView(view);
        if (view == currentFragmentView) {
            finishPreview();
        }
    }
}
