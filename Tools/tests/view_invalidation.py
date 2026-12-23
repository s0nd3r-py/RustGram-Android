#!/usr/bin/env python3
"""Exercise the production frame scheduling logic with deterministic Android clocks in CI."""
from pathlib import Path
import subprocess
import tempfile


UI = Path(__file__).resolve().parents[2] / "TMessagesProj/src/main/java/org/telegram/ui"
strip = (UI / "Components/ReactionsContainerLayout.java").read_text(encoding="utf-8")
cell = (UI / "Cells/ChatActionCell.java").read_text(encoding="utf-8")
chat = (UI / "ChatActivity.java").read_text(encoding="utf-8")
dialog = (UI / "Cells/DialogCell.java").read_text(encoding="utf-8")
bulletin = (UI / "Components/Bulletin.java").read_text(encoding="utf-8")
timer = bulletin[bulletin.index("public static class TimerView extends View"):]
for path in ("Components/Bulletin.java", "Stories/LiveCommentsView.java", "Stars/StarsController.java"):
    assert "timerView.timeLeft =" not in (UI / path).read_text(encoding="utf-8"), path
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
thumb = section(dialog, "if (thumbSpoilers == null)", "canvas.restore();")
assert "effect.setParentView(this)" in thumb and "invalidate();" not in thumb
assert "advanceRowAnimations(getDrawingTime()," in dialog
dialog_detach = section(dialog, "protected void onDetachedFromWindow()", "public void resetPinnedArchiveState()")
assert "lastUpdateTime = 0;" in dialog_detach and "updateHelper.setWaitingForMessage(false);" in dialog_detach
holder = strip[strip.index("public final class ReactionHolderView"):]
detach = section(holder, "protected void onDetachedFromWindow()", "public boolean play(")
assert "cancelPendingInput();" in detach and "cancelPendingEnter();" in detach
assert "cancelRunOnUIThread(longPressRunnable)" in section(holder, "private void cancelPendingInput()", "private void cancelPendingEnter()")
assert "cancelRunOnUIThread(playRunnable)" in section(holder, "private void cancelPendingEnter()", "private boolean enterFinished(")
assert "onLoopFrameReady();" in section(holder, "loopImageView = new BackupImageView(", "enterImageView.getImageReceiver().setAutoRepeat(")

def nested(path, declaration):
    source = path.read_text(encoding="utf-8")
    return "static " + source[source.index(declaration):] + "\n"


refs = UI.parents[2] / "me/vkryl/core/reference"
clock = UI.parent / "messenger/utils/Choreographer60FpsContent.java"
fixture = """
import java.lang.ref.*;
import java.util.*;
import java.util.concurrent.Semaphore;

public class FrameRequests {
    @interface Nullable { }
    @interface NonNull { }
    static class BuildConfig { static final boolean DEBUG_PRIVATE_VERSION = false, DEBUG_VERSION = false; }
    static class Looper {
        static Looper myLooper() { return null; }
        static Looper getMainLooper() { return null; }
    }
    static class Drawable {
        int frames;
        void invalidateSelf() { frames++; }
    }
    static class SparseArray<T> extends TreeMap<Integer,T> {
        T valueAt(int i) { return new ArrayList<>(values()).get(i); }
    }
    static class SparseArrayCompat<T> extends TreeMap<Integer,T> { }
    static class LongSparseArray<T> extends TreeMap<Long,T> { }
    static class Choreographer {
        interface FrameCallback { void doFrame(long time); }
        static final Choreographer instance = new Choreographer();
        static Choreographer getInstance() { return instance; }
        FrameCallback scheduled;
        void postFrameCallback(FrameCallback callback) {
            check(scheduled == null, "duplicate clock request");
            scheduled = callback;
        }
        void pulse(long time) {
            FrameCallback callback = scheduled;
            check(callback != null, "clock stopped prematurely");
            scheduled = null;
            callback.doFrame(time);
        }
    }
    """ + nested(refs / "ReferenceCreator.java", "public interface ReferenceCreator") + """
    """ + nested(refs / "ReferenceUtils.java", "public class ReferenceUtils") + """
    """ + nested(refs / "ReferenceList.java", "public final class ReferenceList") + """
    """ + nested(clock, "public final class Choreographer60FpsContent") + """
    static void cadence(int hz) {
        Choreographer vsync = Choreographer.getInstance();
        Choreographer60FpsContent clock = new Choreographer60FpsContent();
        check(vsync.scheduled == null, "idle clock on creation");
        View view = new View();
        Drawable full = new Drawable(), half = new Drawable();
        for (int i = 0; i < hz; i++) {
            clock.postInvalidateView(view);
            clock.postInvalidateView(view);
            clock.postInvalidateDrawable(full);
            clock.postInvalidateDrawable30fps(half);
            vsync.pulse(1_000_000_000L + i * 1_000_000_000L / hz);
        }
        check(view.frames == Math.min(60, hz) && full.frames == view.frames, "coalesced content at " + hz);
        if (hz >= 60) check(half.frames == 30, "30fps content at " + hz);
        for (int i = 0; i < 6 && vsync.scheduled != null; i++) vsync.pulse(2_000_000_000L + i * 17_000_000L);
        check(vsync.scheduled == null, "pending invalidation after settling");
    }
    static void subscriptions() {
        Choreographer vsync = Choreographer.getInstance();
        Choreographer60FpsContent clock = Choreographer60FpsContent.getInstance();
        long t = 1_000_000_000L, step = 17_000_000L;
        int[] count = {0};
        Runnable once = new Runnable() {
            public void run() {
                if (++count[0] == 1) clock.addFrameCallbackOnce(this, 60);
            }
        };
        clock.addFrameCallbackOnce(once, 60);
        vsync.pulse(t);
        vsync.pulse(t += step);
        check(count[0] == 2 && vsync.scheduled == null, "reentrant one-shot");
        clock.addFrameCallbackOnce(once, 60);
        clock.removeFrameCallbackOnce(once);
        vsync.pulse(t += step);
        check(count[0] == 2 && vsync.scheduled == null, "cancel one-shot");
        Choreographer60FpsContent.FrameCallback listener = time -> count[0]++;
        clock.addFrameCallback(listener);
        vsync.pulse(t += 2_000_000_000L);
        vsync.pulse(t += step);
        clock.removeFrameCallback(listener);
        vsync.pulse(t += step);
        check(count[0] == 4 && vsync.scheduled == null, "wake and remove frame listener");
        clock.addFrameCallback(once, 15);
        clock.mGroups.get(15).runnableCallbacks.items.get(0).clear();
        vsync.pulse(t += step);
        check(vsync.scheduled == null, "collection of sole weak listener");
        Reference.reachabilityFence(once);
        Reference.reachabilityFence(listener);
    }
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

    static class Countdown extends View {
        float timeReplaceProgress = 1f;
        """ + section(timer, "public long timeLeft;", "private String timeLeftString;") + """
        """ + section(timer, "public void setTimeLeft(long", "@Override") + """
        void draw() {
            updateTime(SystemClock.uptimeMillis());
            """ + section(timer, "if (timeLeft > 0 || timeReplaceProgress", "\n        }\n    }") + """
        }
    }

    static void countdown(int duration) {
        SystemClock.now = 100;
        Countdown timer = new Countdown();
        timer.setTimeLeft(duration);
        timer.draw();
        check(timer.prevSeconds == duration / 1000 && timer.timerDuration == duration, "full countdown");
        check(timer.timeReplaceProgress == 1, "immediately visible first digit");
        SystemClock.now += 1000;
        timer.draw();
        check(timer.prevSeconds == duration / 1000 - 1 && timer.timeReplaceProgress == 0, "new digit");
        SystemClock.now += 75;
        timer.draw();
        timer.draw();
        check(timer.timeReplaceProgress == .5f, "digit transition uses time, not draws");
        SystemClock.now += 20;
        timer.setTimeLeft(duration);
        timer.draw();
        check(timer.timeLeft == duration, "reset while active");
        SystemClock.now += duration + 300;
        timer.draw();
        check(timer.timeLeft == 0 && timer.prevSeconds == 0, "expired despite missed frames");
        int before = timer.frames;
        SystemClock.now += 150;
        timer.draw();
        SystemClock.now += 30_000;
        timer.draw();
        check(timer.frames == before && timer.timeReplaceProgress == 1, "countdown idle");
        timer.setTimeLeft(duration);
        check(timer.frames == before + 1, "wake on reuse");
        SystemClock.now += 55;
        timer.draw();
        check(timer.timeLeft == duration - 55, "reuse ignores idle time");
    }

    static class DialogRow {
        long lastUpdateTime;
        float translationX, rightFragmentOpenedProgress, cornerProgress, reorderIconProgress;
        float dialogMutedProgress, currentRevealProgress, currentRevealBounceProgress;
        boolean drawReorder, drawRevealBackground;
        Object typingLayout = new Object();
        Runnable pending;
        int wakeUps;
        void postDelayed(Runnable task, long ms) {
            check(ms == 100 && pending == null, "one typing timeout");
            pending = task;
        }
        void removeCallbacks(Runnable task) {
            check(task == pending, "cancel the current timeout");
            pending = null;
        }
        void invalidate() { wakeUps++; }
        final DialogUpdateHelper updateHelper = new DialogUpdateHelper();
        class DialogUpdateHelper {
            Integer lastDrawnPrintingType;
            float typingProgres;
""" + section(dialog, "private boolean waitingForMessage;", "public boolean update()") + """
""" + section(dialog, "private boolean updateAnimationValues(long", "\n    }\n\n    @Override") + """
        }
""" + section(dialog, "private boolean advanceRowAnimations(", "@SuppressLint(") + """
    }

    static void typing() {
        DialogRow row = new DialogRow();
        row.updateHelper.lastDrawnPrintingType = 0;
        check(row.advanceRowAnimations(1000, false, true), "begin typing");
        check(row.advanceRowAnimations(1100, false, true) && row.updateHelper.typingProgres == .5f,
                "typing transition runs for 200ms");
        check(!row.advanceRowAnimations(1200, false, true), "typing transition complete");
        row.updateHelper.lastDrawnPrintingType = null;
        row.updateHelper.setWaitingForMessage(true);
        row.updateHelper.setWaitingForMessage(true);
        check(!row.advanceRowAnimations(1240, false, true) && row.wakeUps == 0,
                "do not poll for an incoming message");
        row.updateHelper.setWaitingForMessage(false);
        check(row.pending == null, "new message or detach cancels wait");
        row.updateHelper.setWaitingForMessage(true);
        row.pending.run();
        check(row.wakeUps == 1 && row.advanceRowAnimations(1400, false, true), "delayed wake-up");
        check(!row.advanceRowAnimations(1600, false, true) && row.updateHelper.typingProgres == 0f,
                "typing line hidden");
    }

    static void swipe(int hz) {
        DialogRow row = new DialogRow();
        check(!row.advanceRowAnimations(1, false, true), "idle dialog");
        row.translationX = 100;
        row.drawReorder = row.drawRevealBackground = true;
        for (int frame = 0; ; frame++) {
            long elapsed = frame * 1000L / hz;
            boolean pending = row.advanceRowAnimations(1000 + elapsed, true, true);
            float reveal = Math.min(300, elapsed) / 300f;
            check(row.currentRevealProgress == reveal, "reveal at " + hz);
            check(row.currentRevealBounceProgress == Math.min(170, elapsed) / 170f, "bounce at " + hz);
            check(row.reorderIconProgress == row.currentRevealBounceProgress, "reorder at " + hz);
            check(row.cornerProgress == Math.min(150, elapsed) / 150f, "corners at " + hz);
            check(row.dialogMutedProgress == row.cornerProgress, "mute at " + hz);
            check(row.advanceRowAnimations(1000 + elapsed, true, true) == pending
                    && row.currentRevealProgress == reveal, "multiple passes per vsync");
            if (elapsed >= 300) {
                check(!pending && row.lastUpdateTime == 0, "stop on final frame");
                break;
            }
            check(pending, "unfinished reveal");
        }
        row.drawReorder = row.drawRevealBackground = false;
        row.translationX = 0;
        check(row.advanceRowAnimations(8000, false, true) && row.currentRevealProgress == 1,
                "do not carry idle elapsed time into next swipe");
        check(row.advanceRowAnimations(8075, false, true) && row.dialogMutedProgress == .5f
                && row.currentRevealProgress == .75f && row.currentRevealBounceProgress == 0,
                "reverse transitions");
        check(!row.advanceRowAnimations(9000, false, true) && row.currentRevealProgress == 0,
                "dropped frames complete without spinning");
        check(!row.advanceRowAnimations(9050, true, false), "invisible mute indicator");
        row.translationX = 1;
        row.rightFragmentOpenedProgress = 1;
        check(!row.advanceRowAnimations(9100, false, true), "covered dialogs");
    }

    public static void main(String[] args) {
        new FrameRequests().button();
        typing();
        subscriptions();
        countdown(3000);
        countdown(5000);
        for (int hz : new int[]{30, 60, 90, 120, 144}) { press(hz, false); press(hz, true); swipe(hz); cadence(hz); }
        lateLoop(59);
        lateLoop(58);
    }
}
"""

with tempfile.TemporaryDirectory() as directory:
    test = Path(directory) / "FrameRequests.java"
    test.write_text(fixture, encoding="utf-8")
    subprocess.run(["java", "-Dfile.encoding=UTF-8", str(test)], check=True)
print("Frame requests passed for service buttons, delayed reactions, cancellation, holds, countdowns, idle scheduler and dialog transitions at 30–144 Hz")
