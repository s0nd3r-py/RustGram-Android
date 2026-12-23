#!/usr/bin/env python3
"""Host regressions for banner positioning, remote replacement and decoder repeats.

Compiles production layout/playback helpers against small Android lifecycle fakes.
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
start = profile.index("    private void applyRustAvatarGradient(")
avatar_gradient = profile[start:profile.index("    private boolean shouldUseWhiteBannerForeground()", start)]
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
        static final int BANNER_MODE_CUSTOM = 2, BANNER_MODE_OFF = 0, BANNER_MODE_AUTO = 1;
        boolean showOthers = true;
        boolean getShowOtherBannersEnabled() { return showOthers; }
        static class OwnerPreferences extends CherrygramAppearanceConfig {
            int getProfileBannerMode() { return BANNER_MODE_AUTO; }
            String getAutoBannerGradient() { return "#765432|#111111"; }
        }
        OwnerPreferences forOwnerUid(long uid) {
            if (uid != 7) throw new AssertionError("Read private preferences for another user");
            return new OwnerPreferences();
        }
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
        boolean hasImageLoaded() { return false; }
        String getBitmap() { throw new AssertionError(); }
    }
    Avatar avatarImage;
    void maybeUpdateBannerFromAvatarBitmap(String bitmap) { throw new AssertionError(); }
    int currentAccount = 0;
    long userId = 42;
    record UserConfig(long getClientUserId) {}
    UserConfig getUserConfig() { return new UserConfig(7); }
    String rustBannerBitmap;
    String rustBannerVideoPath = "";
    Object rustBannerMovie, rustBannerVideoDrawable;
    android.view.View topView = new android.view.View();
    Object getParentActivity() { return this; }
    void refreshRustBannerForegroundColors() {}
    void setRustBannerMedia(String bitmap, java.io.File gif, java.io.File video) { rustBannerBitmap = bitmap; }
""" + banner_fields + avatar_gradient + remote_loader + """
    void applyOther(RemoteBannerInfo banner) {
        boolean isSelf = userId == getUserConfig().getClientUserId();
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

        p.userId = 7;
        CherrygramAppearanceConfig.INSTANCE.showOthers = false;
        p.rustBannerBitmap = "retired";
        p.applyOther(new RemoteBannerInfo(7, "", 1f, 0f, 0f, "off"));
        require(p.rustBannerVisible && p.rustBannerBitmap == null && p.rustBannerGradColor1 == 0x765432,
                "Peer visibility or stale server response hid the owner's local auto gradient");
        int frames = p.topView.redraws;
        p.applyRustAvatarGradient("#765432|#111111");
        require(p.topView.redraws == frames, "Unchanged gradient scheduled an unnecessary frame");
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
    public int adds, removes, starts, stops;
    public void addParent(ImageReceiver parent) { adds++; parents.add(parent); }
    public void removeParent(ImageReceiver parent) { removes++; parents.remove(parent); }
    public void start() { starts++; if (!parents.isEmpty()) running = true; }
    public void stop() { stops++; running = false; }
""" + repeat_policy + "\n}\n",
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
        for (int i = 0; i < 120; i++) playback.setVisible(true);
        require(drawable.adds == 1 && drawable.starts == 1, "Unchanged visibility reattached a running decoder");
        wraps(drawable);
        int before = host.redraws;
        drawable.parents.iterator().next().invalidate();
        require(host.redraws > before, "Decoder tick invalidated an empty region");
        for (int i = 0; i < 120; i++) playback.setVisible(false);
        require(drawable.removes == 1 && drawable.stops == 1, "Repeatedly stopped a hidden decoder");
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
        System.out.println("Banner regressions passed: 400 wraps, redraw, attach/hide/release, 80 layouts, remote replacement");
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
    subprocess.run(["javac", "-d", str(tmp / "classes"), *sources], check=True)
    subprocess.run(["java", "-cp", str(tmp / "classes"), "BannerHeaderTest"], check=True)
