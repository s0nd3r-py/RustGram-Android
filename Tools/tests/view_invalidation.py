#!/usr/bin/env python3
"""Exercise the production frame scheduling logic with deterministic Android clocks in CI."""
from pathlib import Path
import subprocess
import tempfile


UI = Path(__file__).resolve().parents[2] / "TMessagesProj/src/main/java/org/telegram/ui"
strip = (UI / "Components/ReactionsContainerLayout.java").read_text(encoding="utf-8")
cell = (UI / "Cells/ChatActionCell.java").read_text(encoding="utf-8")
chat = (UI / "ChatActivity.java").read_text(encoding="utf-8")
proxy = (UI / "ProxySettingsActivity.java").read_text(encoding="utf-8")
animated = (UI / "Components/AnimatedFloat.java").read_text(encoding="utf-8")


def section(source, start, end):
    first = source.index(start)
    return source[first:source.index(end, first)]


# Cover the original loops even when their surrounding Android code isn't in the host harness.
assert "invalidate();" not in section(proxy, "linearLayout2 = new SectionsScrollView.", "scrollView.setDrawBackground(")
assert "invalidate();" not in section(strip, "drawBubbles(canvas, br, cPr, sr, 255);", "public void drawBubbles(")
assert "else {" not in section(cell, "starParticlesDrawable.onDraw(canvas);", "if (messageObject.settingAvatar && buttonProgress == null)")
assert "buttonProgress.force(false)" in section(cell, "public void setMessageObject(MessageObject messageObject, boolean force)", "final boolean walletStateChanged")
holder = strip[strip.index("public final class ReactionHolderView"):]
detach = section(holder, "protected void onDetachedFromWindow()", "public boolean play(")
assert "cancelPendingInput();" in detach and "cancelPendingEnter();" in detach
assert "cancelRunOnUIThread(longPressRunnable)" in section(holder, "private void cancelPendingInput()", "private void cancelPendingEnter()")
assert "cancelRunOnUIThread(playRunnable)" in section(holder, "private void cancelPendingEnter()", "private boolean enterFinished(")
assert "onLoopFrameReady();" in section(holder, "loopImageView = new BackupImageView(", "enterImageView.getImageReceiver().setAutoRepeat(")

fixture = """
public class FrameRequests {
    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    static class SystemClock {
        static long now;
        static long elapsedRealtime() { return now; }
        static long uptimeMillis() { return now; }
    }
    static class ViewConfiguration { static int getLongPressTimeout() { return 500; } }
    static class View {
        static final int VISIBLE = 0, INVISIBLE = 4;
        int frames, visibility;
        void invalidate() { frames++; }
        int getVisibility() { return visibility; }
        void setVisibility(int value) { visibility = value; }
    }
    interface TimeInterpolator { float getInterpolation(float x); }
    static class CubicBezierInterpolator { static final TimeInterpolator DEFAULT = x -> x; }
    static class MathUtils { static float clamp(float x, float a, float b) { return Math.max(a, Math.min(b, x)); } }
    static class AndroidUtilities {
        static Runnable pending;
        static void runOnUIThread(Runnable task) { pending = task; }
        static float lerp(float a, float b, float t) { return a + (b - a) * t; }
    }
    static """ + animated[animated.index("public class AnimatedFloat {"):] + """
    static class Message {
        boolean settingAvatar, isStar;
        int getId() { return 45; }
    }
    static class BaseCell extends View { }
    static class ChatActionCell extends BaseCell {
        Message messageObject = new Message();
        Message getMessageObject() { return messageObject; }
        AnimatedFloat buttonProgress;
        RadialProgressView progressView;
        Object getContext() { return this; }
        int dp(int dp) { return dp; }
        static class Graphics {
            void save() {} void restore() {} void scale(float x, float y, int a, int b) {}
            int centerX() { return 0; } int centerY() { return 0; }
        }
        static class Theme { static int key_chat_serviceText; static int getColor(int key) { return key; } }
        static class RadialProgressView {
            RadialProgressView(Object context) {} void setSize(int n) {} void setProgressColor(int c) {}
            void draw(Graphics g, int x, int y) {}
        }
        Graphics canvas = new Graphics(), giftButtonRect = new Graphics();
        float drawButton() {
            frames = 0;
""" + section(cell, "if (messageObject.settingAvatar && buttonProgress == null)", "if (progressToProgress != 1f && giftPremiumButtonLayout") + """
            return progressToProgress;
        }
    }
    Message message;
    BaseCell visible;
    BaseCell findMessageCell(int id, boolean filtered) { return visible; }
""" + section(chat, "private void setApplyingPhoto(boolean applying)", "@Override") + """
    static class Strip extends View {
        static final int TYPE_MESSAGE_EFFECTS = 4;
        int type;
        Message pressedReaction;
        boolean clicked;
        long pressedAt;
        Object cancelPressedAnimation;
        float pressedProgress;
        Strip delegate = this;
        boolean allowLongPress() { return true; }
""" + section(strip, "private void updatePressProgress()", "@Override") + """
        static class RLottieDrawable {
            int frame, starts;
            boolean running, bitmap;
            boolean isRunning() { return running; }
            boolean isGeneratingCache() { return false; }
            boolean hasBitmap() { return bitmap; }
            boolean isLastFrame() { return frame == getFramesCount() - 1; }
            int getCurrentFrame() { return frame; }
            int getFramesCount() { return 60; }
            void setCurrentFrame(int n, boolean async, boolean reset) { frame = n; }
            void start() { starts++; running = true; }
        }
        static class Image extends View {
            Image imageReceiver = this;
            RLottieDrawable drawable = new RLottieDrawable();
            Image getImageReceiver() { return this; }
            RLottieDrawable getLottieAnimation() { return drawable; }
        }
        Image enterImageView = new Image(), loopImageView = new Image(), imageReceiver = enterImageView;
        boolean animationEnabled = true, shouldSwitchToLoopView = true, switchedToLoopView, waitingAnimation;
        Runnable onSwitchedToLoopView;
""" + section(holder, "private boolean enterFinished(", "private void onEnterFrameReady(") + section(holder, "private void onLoopFrameReady(", "Runnable playRunnable =") + """
        void drawEnter() {
""" + section(holder, "RLottieDrawable enter = imageReceiver.getLottieAnimation();", "@Override") + """
    }

    void button() {
        ChatActionCell cell = new ChatActionCell();
        visible = cell;
        message = cell.messageObject;
        check(cell.drawButton() == 0 && cell.frames == 0, "idle button");
        setApplyingPhoto(true);
        check(cell.frames == 1, "wake up only the active message");
        check(cell.drawButton() == 0 && cell.frames == 1, "start spinner");
        SystemClock.now += 75;
        check(cell.drawButton() == .5f && cell.frames == 1, "fade in");
        SystemClock.now += 75;
        check(cell.drawButton() == 1f && cell.frames == 1, "keep spinner moving");
        setApplyingPhoto(false);
        check(cell.drawButton() == 1f && cell.frames == 1, "fade out");
        SystemClock.now += 150;
        check(cell.drawButton() == 0 && cell.frames == 0, "stop requesting frames");
        visible = new ChatActionCell();
        setApplyingPhoto(true);
        check(visible.frames == 0, "another account or recycled cell with same message id");
        visible = null;
        setApplyingPhoto(false);
        check(!message.settingAvatar, "completion while detached");
    }

    static void press(int hz, boolean star) {
        Strip s = new Strip();
        s.updatePressProgress();
        check(s.frames == 0, "idle reaction menu");
        s.pressedReaction = new Message();
        s.pressedReaction.isStar = star;
        s.pressedAt = SystemClock.now;
        long duration = star ? 500 : 1500;
        for (int frame = 0; ; frame++) {
            long elapsed = frame * 1000L / hz;
            SystemClock.now = s.pressedAt + elapsed;
            s.frames = 0;
            s.updatePressProgress();
            if (elapsed >= duration) break;
            check(s.pressedProgress < 1f && s.frames == 1, "premature hold at " + hz);
        }
        check(s.pressedProgress == 1f && s.frames == 0, "end of hold at " + hz);
        s.pressedProgress = .25f;
        s.cancelPressedAnimation = new Object();
        s.updatePressProgress();
        check(s.pressedProgress == .25f && s.frames == 0, "cancellation owns the animation");
    }

    static void lateLoop(int last) {
        Strip s = new Strip();
        s.enterImageView.drawable.frame = last;
        s.drawEnter();
        check(s.enterImageView.drawable.starts == 0 && s.frames == 0 && !s.switchedToLoopView, "wait without polling");
        s.loopImageView.drawable.bitmap = true;
        s.onLoopFrameReady();
        check(s.enterImageView.frames == 1, "wake when the first loop bitmap arrives");
        s.drawEnter();
        check(s.switchedToLoopView && AndroidUtilities.pending != null, "switch once");
        s.switchedToLoopView = false;
        AndroidUtilities.pending.run();
        check(s.enterImageView.visibility == View.VISIBLE, "do not hide a recycled holder");
    }

    public static void main(String[] args) {
        new FrameRequests().button();
        for (int hz : new int[]{30, 60, 90, 120, 144}) { press(hz, false); press(hz, true); }
        lateLoop(59);
        lateLoop(58);
    }
}
"""

with tempfile.TemporaryDirectory() as directory:
    test = Path(directory) / "FrameRequests.java"
    test.write_text(fixture, encoding="utf-8")
    subprocess.run(["java", "-Dfile.encoding=UTF-8", str(test)], check=True)
print("Frame requests passed for service buttons, delayed reactions, cancellation and holds at 30–144 Hz")
