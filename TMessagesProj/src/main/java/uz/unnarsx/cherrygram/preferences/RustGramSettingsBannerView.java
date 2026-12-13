package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.animation.ValueAnimator;
import android.content.Context;
import android.os.Build;
import android.view.Gravity;

import org.telegram.messenger.SharedConfig;
import org.telegram.ui.Components.AnimatedTextView;
import org.telegram.ui.Components.CubicBezierInterpolator;

/** Decorative first row of the RustGram preferences list. */
final class RustGramSettingsBannerView extends AnimatedTextView {

    private static final long FRAME_DELAY_MS = 1800L;
    private static final String[] FACES = {"(^o^)", "<3", ":-)", ":3", ":O", ":3", "8-)"};

    private boolean active;
    private boolean visible;
    private int faceIndex;
    private final Runnable advanceFace = this::advance;

    RustGramSettingsBannerView(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setGravity(Gravity.CENTER);
        setIgnoreRTL(true);
        setTextSize(dp(22));
        setAnimationProperties(.4f, 0, 350, CubicBezierInterpolator.EASE_OUT_QUINT);
        setAllowCancel(true);
        setText(FACES[0], false);
    }

    void setActive(boolean active) {
        this.active = active;
        updatePlayback();
    }

    @Override
    public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        visible = isVisible;
        updatePlayback();
    }

    @Override
    protected void onDetachedFromWindow() {
        visible = false;
        updatePlayback();
        super.onDetachedFromWindow();
    }

    private boolean canAnimate() {
        return active && visible && SharedConfig.animationsEnabled()
                && (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled());
    }

    private void updatePlayback() {
        removeCallbacks(advanceFace);
        if (canAnimate()) {
            postDelayed(advanceFace, FRAME_DELAY_MS);
        } else {
            cancelAnimation();
        }
    }

    private void advance() {
        if (!canAnimate()) return;
        faceIndex = (faceIndex + 1) % FACES.length;
        setText(FACES[faceIndex], true);
        postDelayed(advanceFace, FRAME_DELAY_MS);
    }
}
