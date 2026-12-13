#!/usr/bin/env python3
"""Host regressions for banner positioning, remote replacement and decoder repeats.

Compiles production layout/playback helpers and the settings greeting against Android lifecycle fakes.
The decoder fake embeds checkRepeat() from production AnimatedFileDrawable, so
losing its attached parent on the first wrap reproduces the original freeze.
ProfileActivity's banner selection and loader run against queued media callbacks.
This does not exercise native video decoding or Android Canvas rendering.
"""
from pathlib import Path
import os
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
PRESENCE = JAVA / "me/s0nd3r/rustgram/presence"
decoder = (JAVA / "org/telegram/ui/Components/AnimatedFileDrawable.java").read_text()
start = decoder.index("    public void checkRepeat() {")
end = decoder.index("\n    private int decoderTryCount", start)
repeat_policy = decoder[start:end]
receiver = (JAVA / "org/telegram/messenger/ImageReceiver.java").read_text()
start = receiver.index("    public void invalidate() {")
invalidate = receiver[start:receiver.index("\n    public void getParentPosition(", start)]

profile = (JAVA / "org/telegram/ui/ProfileActivity.java").read_text()
start = profile.index("    private float rustBannerScale")
banner_fields = profile[start:profile.index("    private long lastRustFetchMs", start)]
start = profile.index("    private void applyRustRemoteProfile(")
start = profile.index("        me.s0nd3r.rustgram.presence.RemoteBannerInfo b =", start)
banner_selection = profile[start:profile.index("\n        if (topView != null) {", start)]
start = profile.index("    private void loadRustRemoteBanner(")
remote_loader = profile[start:profile.index("    private static android.graphics.Bitmap decodeRustProfileBanner(", start)]

SOURCES = {
    "kotlin/Unit.java": "package kotlin; public enum Unit { INSTANCE }",
    "me/s0nd3r/rustgram/presence/RemoteBannerTest.java": """
package me.s0nd3r.rustgram.presence;
import java.util.ArrayDeque;
import java.util.function.Function;

record RemoteBannerInfo(long getUserId, String getImageVersion, float getScale,
                        float getOffsetX, float getOffsetY, String getBannerType) {
    RemoteBannerInfo(long uid, String version, float scale, float x, float y) {
        this(uid, version, scale, x, y, "custom");
    }
    long getTgDocId() { return 0; }
    String getGradientHex1() { return "#123456"; }
    String getGradientHex2() { return "#456789"; }
}
record RemoteProfileData(RemoteBannerInfo getBanner) {}
class RustPresenceSync {
    record BannerMediaResult(String getBitmap, java.io.File getGifFile, java.io.File getVideoFile) {}
    record Request(RemoteBannerInfo banner, Function<BannerMediaResult, kotlin.Unit> callback) {
        void complete(String bitmap) {
            callback.apply(bitmap == null ? null : new BannerMediaResult(bitmap, null, null));
        }
    }
    static final ArrayDeque<Request> requests = new ArrayDeque<>();
    static void loadBannerMedia(int account, RemoteBannerInfo banner, Function<BannerMediaResult, kotlin.Unit> callback) {
        requests.add(new Request(banner, callback));
    }
}
public final class RemoteBannerTest {
    static class CherrygramAppearanceConfig {
        static final CherrygramAppearanceConfig INSTANCE = new CherrygramAppearanceConfig();
        static final int BANNER_MODE_CUSTOM = 2, BANNER_MODE_OFF = 0;
        boolean getShowOtherBannersEnabled() { return true; }
        int getProfileBannerMode() { throw new AssertionError("Read local banner mode for another user"); }
        String getBannerLocalCachePath() { throw new AssertionError(); }
        float getBannerScale() { throw new AssertionError(); }
        float getBannerOffsetX() { throw new AssertionError(); }
        float getBannerOffsetY() { throw new AssertionError(); }
        String getBannerGradientHex1() { throw new AssertionError(); }
        String getBannerGradientHex2() { throw new AssertionError(); }
    }
    static class TextUtils { static boolean isEmpty(String s) { return s == null || s.isEmpty(); } }
    static class Color { static int parseColor(String s) { return Integer.decode(s); } }
    static class Avatar {
        Avatar getImageReceiver() { return this; }
        String getBitmap() { throw new AssertionError(); }
    }
    Avatar avatarImage;
    void maybeUpdateBannerFromAvatarBitmap(String bitmap) { throw new AssertionError(); }
    int currentAccount = 0;
    long userId = 42;
    record UserConfig(long getClientUserId) {}
    UserConfig getUserConfig() { return new UserConfig(7); }
    String rustBannerBitmap;
    Object rustBannerMovie, rustBannerVideoDrawable;
    android.view.View topView = new android.view.View();
    Object getParentActivity() { return this; }
    void refreshRustBannerForegroundColors() {}
    void setRustBannerMedia(String bitmap, java.io.File gif, java.io.File video) { rustBannerBitmap = bitmap; }
""" + banner_fields + remote_loader + """
    void applyOther(RemoteBannerInfo banner) {
        boolean isSelf = false;
        RemoteProfileData data = new RemoteProfileData(banner);
""" + banner_selection + """
    }
    static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    public static void run() {
        RemoteBannerTest p = new RemoteBannerTest();
        var requests = RustPresenceSync.requests;
        var a = new RemoteBannerInfo(42, "A", 1f, 0f, 0f);
        var b = new RemoteBannerInfo(42, "B", 1.5f, -0.25f, 0.5f);
        p.applyOther(a);
        requests.remove().complete("wide");
        require(p.rustBannerVisible && "wide".equals(p.rustBannerBitmap), "Initial banner missing");
        p.applyOther(new RemoteBannerInfo(42, "A", 1.25f, 0f, 0f));
        require(requests.isEmpty() && p.rustBannerScale == 1.25f, "Crop-only update reloaded or lost A");

        // A scroll can redraw cached A while B's media request is still pending.
        p.applyOther(b);
        require("wide".equals(p.rustBannerBitmap) && p.rustBannerScale == 1.25f
                        && p.rustBannerOffsetX == 0f && p.rustBannerOffsetY == 0f,
                "Pending B changed the framing of visible A");
        requests.remove().complete(null);
        require("wide".equals(p.rustBannerBitmap) && p.rustBannerScale == 1.25f
                        && p.rustBannerOffsetX == 0f && p.rustBannerOffsetY == 0f,
                "Failed replacement lost A or its crop");
        p.applyOther(b);
        require(requests.size() == 1 && requests.peek().banner().equals(b),
                "Failed replacement B was treated as loaded while A was displayed");
        // A cached JPEG that failed to decode yields a non-null result with no media.
        requests.remove().callback().apply(new RustPresenceSync.BannerMediaResult(null, null, null));
        require("wide".equals(p.rustBannerBitmap) && p.rustBannerScale == 1.25f,
                "Empty decode cleared the displayed banner");
        p.applyOther(b);
        requests.remove().complete("portrait");
        require(p.rustBannerVisible && "portrait".equals(p.rustBannerBitmap), "Retry did not display B");
        require(p.rustBannerScale == 1.5f && p.rustBannerOffsetX == -0.25f && p.rustBannerOffsetY == 0.5f,
                "Replacement lost the other user's crop");

        p.applyOther(a);
        var late = requests.remove();
        p.applyOther(new RemoteBannerInfo(42, "B", 2f, 0.5f, -0.5f));
        require(requests.isEmpty(), "Returning to the displayed B reloaded its media");
        late.complete("wide");
        require("portrait".equals(p.rustBannerBitmap) && p.rustBannerScale == 2f
                        && p.rustBannerOffsetX == 0.5f && p.rustBannerOffsetY == -0.5f,
                "Late A replaced the newer selection B or its crop");

        p.applyOther(a);
        p.applyOther(new RemoteBannerInfo(42, "", 1f, 0f, 0f, "auto"));
        requests.remove().complete("wide");
        require(p.rustBannerVisible && p.rustBannerBitmap == null, "Late A replaced the auto gradient");
    }
}
""",
    "android/view/View.java": """
package android.view;
import java.util.ArrayList;
public final class View {
    public interface OnAttachStateChangeListener {
        void onViewAttachedToWindow(View view);
        void onViewDetachedFromWindow(View view);
    }
    public boolean attached, shown = true;
    public final ArrayList<OnAttachStateChangeListener> listeners = new ArrayList<>();
    public boolean isAttachedToWindow() { return attached; }
    public boolean isShown() { return shown; }
    public int redraws;
    public void invalidate() { redraws++; }
    public void invalidate(int l, int t, int r, int b) { if (r > l && b > t) redraws++; }
    public void addOnAttachStateChangeListener(OnAttachStateChangeListener l) { listeners.add(l); }
    public void removeOnAttachStateChangeListener(OnAttachStateChangeListener l) { listeners.remove(l); }
    public void attach(boolean value) {
        attached = value;
        for (OnAttachStateChangeListener l : new ArrayList<>(listeners)) {
            if (value) l.onViewAttachedToWindow(this); else l.onViewDetachedFromWindow(this);
        }
    }
}
""",
    "org/telegram/messenger/ImageReceiver.java": """
package org.telegram.messenger;
import android.view.View;
public final class ImageReceiver {
    public boolean ignoreNotifications;
    public int animatedFileDrawableRepeatMaxCount;
    private boolean attached;
    private final View parentView;
    private boolean invalidateAll;
    private float imageX, imageY, imageW, imageH;
    public ImageReceiver(View host) { parentView = host; }
    public void setInvalidateAll(boolean value) { invalidateAll = value; }
""" + invalidate + """
    public void setAutoRepeatCount(int count) { animatedFileDrawableRepeatMaxCount = count; }
    public boolean isAttachedToWindow() { return attached; }
    public boolean onAttachedToWindow() { attached = true; return true; }
    public void onDetachedFromWindow() { attached = false; }
}
""",
    "org/telegram/ui/Components/AnimatedFileDrawable.java": """
package org.telegram.ui.Components;
import java.util.concurrent.CopyOnWriteArraySet;
import org.telegram.messenger.ImageReceiver;
public final class AnimatedFileDrawable {
    public final CopyOnWriteArraySet<ImageReceiver> parents = new CopyOnWriteArraySet<>();
    public int repeatCount;
    public boolean running;
    public void addParent(ImageReceiver parent) { parents.add(parent); }
    public void removeParent(ImageReceiver parent) { parents.remove(parent); }
    public void start() { if (!parents.isEmpty()) running = true; }
    public void stop() { running = false; }
""" + repeat_policy + "\n}\n",
    "android/content/Context.java": "package android.content; public class Context {}",
    "android/view/Gravity.java": "package android.view; public class Gravity { public static final int CENTER = 17; }",
    "android/os/Build.java": "package android.os; public class Build { public static class VERSION { public static int SDK_INT = 34; } }",
    "android/animation/ValueAnimator.java": """
package android.animation;
public class ValueAnimator {
    public static boolean enabled = true;
    public static boolean areAnimatorsEnabled() { return enabled; }
}
""",
    "org/telegram/messenger/AndroidUtilities.java": "package org.telegram.messenger; public class AndroidUtilities { public static int dp(int v) { return v; } }",
    "org/telegram/messenger/SharedConfig.java": """
package org.telegram.messenger;
public class SharedConfig {
    public static boolean enabled = true;
    public static boolean animationsEnabled() { return enabled; }
}
""",
    "org/telegram/ui/Components/CubicBezierInterpolator.java": """
package org.telegram.ui.Components;
public class CubicBezierInterpolator { public static final Object EASE_OUT_QUINT = new Object(); }
""",
    "org/telegram/ui/Components/AnimatedTextView.java": """
package org.telegram.ui.Components;
public class AnimatedTextView {
    protected static final int IMPORTANT_FOR_ACCESSIBILITY_NO = 2;
    public final java.util.ArrayList<Runnable> pending = new java.util.ArrayList<>();
    public String text;
    public boolean animating;
    public AnimatedTextView(android.content.Context context) {}
    public void setImportantForAccessibility(int mode) {}
    public void setGravity(int gravity) {}
    public void setIgnoreRTL(boolean ignore) {}
    public void setTextSize(float px) {}
    public void setAnimationProperties(float amplitude, long delay, long duration, Object interpolator) {}
    public void setAllowCancel(boolean allow) {}
    public void setText(String value, boolean animated) { text = value; animating = animated; }
    public void cancelAnimation() { animating = false; }
    public void onVisibilityAggregated(boolean visible) {}
    protected void onDetachedFromWindow() {}
    public void postDelayed(Runnable r, long delay) { pending.add(r); }
    public void removeCallbacks(Runnable r) { pending.removeIf(task -> task == r); }
}
""",
    "uz/unnarsx/cherrygram/preferences/GreetingTest.java": """
package uz.unnarsx.cherrygram.preferences;
public class GreetingTest {
    private static void stopped(RustGramSettingsBannerView view) {
        if (!view.pending.isEmpty() || view.animating || view.text.isEmpty())
            throw new AssertionError("Inactive greeting kept animating or disappeared");
    }
    public static void run() {
        var view = new RustGramSettingsBannerView(new android.content.Context());
        view.setActive(true);
        stopped(view);
        view.onVisibilityAggregated(true);
        view.setActive(true);
        String initial = view.text;
        StringBuilder sequence = new StringBuilder();
        do {
            if (view.pending.size() != 1 || sequence.length() > 60) throw new AssertionError("Broken greeting loop");
            sequence.append(view.text);
            view.pending.remove(0).run();
            if (!view.animating) throw new AssertionError("Missing text transition");
        } while (!view.text.equals(initial));
        if (!sequence.toString().equals("(^o^)<3:-):3:O:38-)")) throw new AssertionError(sequence);
        view.onVisibilityAggregated(false);
        stopped(view);
        view.onVisibilityAggregated(true);
        view.pending.remove(0).run();
        view.setActive(false);
        stopped(view);
        org.telegram.messenger.SharedConfig.enabled = false;
        view.setActive(true);
        stopped(view);
        org.telegram.messenger.SharedConfig.enabled = true;
        android.animation.ValueAnimator.enabled = false;
        view.setActive(true);
        stopped(view);
        android.animation.ValueAnimator.enabled = true;
        view.setActive(true);
        view.pending.remove(0).run();
        view.onDetachedFromWindow();
        stopped(view);
    }
}
""",
    "BannerHeaderTest.java": """
import android.view.View;
import me.s0nd3r.rustgram.presence.RustBannerLayout;
import me.s0nd3r.rustgram.presence.RustBannerPlayback;
import org.telegram.messenger.ImageReceiver;
import org.telegram.ui.Components.AnimatedFileDrawable;

public final class BannerHeaderTest {
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static void wraps(AnimatedFileDrawable drawable) {
        for (int i = 0; i < 100; i++) {
            drawable.repeatCount++;
            drawable.checkRepeat();
            require(drawable.running && drawable.parents.size() == 1, "Banner froze on wrap " + i);
        }
    }
    public static void main(String[] args) {
        // Confirm the production repeat policy reproduces the old detached-parent defect.
        AnimatedFileDrawable old = new AnimatedFileDrawable();
        old.addParent(new ImageReceiver(new View()));
        old.start();
        old.checkRepeat();
        old.checkRepeat();
        require(!old.running && old.parents.isEmpty(), "Original repeat defect not reproduced");

        View host = new View();
        AnimatedFileDrawable drawable = new AnimatedFileDrawable();
        RustBannerPlayback playback = new RustBannerPlayback(host, drawable);
        playback.setVisible(true);
        require(!drawable.running, "Started before host attachment");
        host.attach(true);
        wraps(drawable);
        int before = host.redraws;
        drawable.parents.iterator().next().invalidate();
        require(host.redraws > before, "Decoder tick invalidated an empty region");
        playback.setVisible(false);
        drawable.checkRepeat(); // An in-flight decode must not restart a hidden banner.
        require(!drawable.running && drawable.parents.isEmpty(), "Hidden banner restarted");
        playback.setVisible(true);
        wraps(drawable);
        host.attach(false);
        drawable.checkRepeat();
        require(!drawable.running && drawable.parents.isEmpty(), "Detached banner kept decoding");
        host.attach(true);
        wraps(drawable);
        host.shown = false;
        playback.setVisible(true);
        require(!drawable.running, "Invisible host kept decoding");
        host.shown = true;
        playback.setVisible(true);
        wraps(drawable);
        playback.release();
        playback.release();
        host.attach(false);
        host.attach(true);
        playback.setVisible(true);
        drawable.checkRepeat();
        require(!drawable.running && host.listeners.isEmpty(), "Released banner retained host");

        for (float h : new float[]{56, 100, 420, 900}) {
            for (float media : new float[]{1, 70, 420, 1800}) {
                for (float requested : new float[]{-2000, -10, 0, 40, 2000}) {
                    float top = RustBannerLayout.clampTop(requested, h, media);
                    require(top <= 0, "Empty strip above media");
                    if (media >= h) require(top + media >= h, "Tall image exposes bottom");
                    else require(top == 0, "Wide image must remain top aligned");
                }
            }
        }
        require(RustBannerLayout.clampTop(-60, 420, 800) == -60, "Valid crop changed");
        me.s0nd3r.rustgram.presence.RemoteBannerTest.run();
        uz.unnarsx.cherrygram.preferences.GreetingTest.run();
        System.out.println("Banner regressions passed: 400 wraps, redraw, attach/hide/release, 80 layouts, remote replacement, greeting lifecycle");
    }
}
""",
}

with tempfile.TemporaryDirectory(prefix="rustgram-banner-", dir=os.getenv("TMPDIR")) as folder:
    tmp = Path(folder)
    sources = []
    for name, text in SOURCES.items():
        path = tmp / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        sources.append(str(path))
    sources.extend(str(PRESENCE / name) for name in ("RustBannerLayout.java", "RustBannerPlayback.java"))
    sources.append(str(JAVA / "uz/unnarsx/cherrygram/preferences/RustGramSettingsBannerView.java"))
    subprocess.run(["javac", "-d", str(tmp / "classes"), *sources], check=True)
    subprocess.run(["java", "-cp", str(tmp / "classes"), "BannerHeaderTest"], check=True)
