package uz.unnarsx.cherrygram.profile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;

public class CGProfileAvatarEffectsLayout extends FrameLayout {

    public interface MusicPlayingCallback {
        void onMusicPlaying(boolean playing);
    }

    private CGProfileGiftsView giftsView;
    private View avatarGooey;
    private View avatarContainer;
    private View storyView;
    private View topView;
    private MusicPlayingCallback musicPlayingCallback;
    private float storyRingDim;
    private final Paint pulsePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private long pulseStartMs;

    public CGProfileAvatarEffectsLayout(@NonNull Context context) {
        super(context);
        pulsePaint.setStyle(Paint.Style.STROKE);
        pulsePaint.setColor(Color.argb(64, 255, 255, 255));
        CGProfileMusicBeat.addListener(beat -> {
            if (beat > 0.25f) {
                pulseStartMs = System.currentTimeMillis();
                postInvalidateOnAnimation();
            }
            if (musicPlayingCallback != null) {
                musicPlayingCallback.onMusicPlaying(beat > 0.02f);
            }
        });
    }

    public void setGiftsView(
            int currentAccount,
            CGProfileGiftsView cgGiftsView,
            View avatarGooey,
            View avatarContainer,
            View storyView,
            View topView,
            MusicPlayingCallback musicPlayingCallback
    ) {
        this.giftsView = cgGiftsView;
        this.avatarGooey = avatarGooey;
        this.avatarContainer = avatarContainer;
        this.storyView = storyView;
        this.topView = topView;
        this.musicPlayingCallback = musicPlayingCallback;
    }

    public void setStoryRingDim(float dim) {
        this.storyRingDim = Math.max(0f, Math.min(1f, dim));
        if (storyView != null) {
            storyView.setAlpha(1f - 0.35f * this.storyRingDim);
        }
        invalidate();
    }

    public void applyPatternPulse(Canvas canvas, View target) {
        if (canvas == null || target == null || pulseStartMs == 0L) {
            return;
        }
        long elapsed = System.currentTimeMillis() - pulseStartMs;
        if (elapsed < 0L || elapsed > 550L) {
            return;
        }
        float t = elapsed / 550f;
        float cx = target.getWidth() * 0.5f;
        float cy = target.getHeight() * 0.5f;
        float radius = (Math.min(target.getWidth(), target.getHeight()) * 0.35f) * (1f + 0.35f * t);
        pulsePaint.setStrokeWidth(Math.max(2f, 6f * (1f - t)));
        pulsePaint.setAlpha((int) (72 * (1f - t)));
        canvas.drawCircle(cx, cy, radius, pulsePaint);
        target.postInvalidateOnAnimation();
    }

    public boolean dispatchGiftTouch(MotionEvent ev) {
        if (ev == null || giftsView == null || giftsView.getVisibility() != VISIBLE) {
            return false;
        }
        if (giftsView.isInCarouselZoneOnScreen(ev.getRawX(), ev.getRawY())) {
            return giftsView.dispatchTouchEvent(ev);
        }
        return false;
    }
}
