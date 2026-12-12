#!/usr/bin/env python3
"""Host regressions for banner positioning and the actual decoder repeat policy.

Compiles production layout/playback helpers against small Android lifecycle fakes.
The decoder fake embeds checkRepeat() from production AnimatedFileDrawable, so
losing its attached parent on the first wrap reproduces the original freeze.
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

SOURCES = {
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
    public ImageReceiver(View host) {}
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
        System.out.println("Banner regressions passed: 400 wraps, attach/hide/release, 80 layouts");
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
