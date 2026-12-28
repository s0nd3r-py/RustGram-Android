package me.s0nd3r.rustgram.presence;

import android.view.View;

import org.telegram.messenger.ImageReceiver;
import org.telegram.ui.Components.AnimatedFileDrawable;

/** Owns the attached decoder parent required by AnimatedFileDrawable.checkRepeat(). */
public final class RustBannerPlayback implements View.OnAttachStateChangeListener {
    private final View host;
    private final ImageReceiver parent;
    private final AnimatedFileDrawable drawable;
    private boolean visible;
    private boolean playing;
    private boolean released;

    public RustBannerPlayback(View host, AnimatedFileDrawable drawable) {
        this.host = host;
        this.drawable = drawable;
        parent = new ImageReceiver(host);
        parent.ignoreNotifications = true;
        // The host draws the banner directly. The receiver has no image bounds,
        // so its default dirty rectangle would be empty on every frame tick.
        parent.setInvalidateAll(true);
        parent.setAutoRepeatCount(0); // Unlimited, independent of other image receivers.
        host.addOnAttachStateChangeListener(this);
    }

    public void setVisible(boolean visible) {
        this.visible = visible;
        update();
    }

    private void update() {
        if (released) return;
        setPlaying(visible && host.isAttachedToWindow() && host.isShown());
    }

    // The profile reports the visible region on every draw, including glass captures.
    // The receiver and decoder only need to change on a visibility transition.
    private void setPlaying(boolean play) {
        if (playing == play) return;
        playing = play;
        if (play) {
            parent.onAttachedToWindow();
            drawable.addParent(parent);
            drawable.start();
        } else {
            drawable.stop();
            drawable.removeParent(parent);
            parent.onDetachedFromWindow();
        }
    }

    public void release() {
        if (released) return;
        visible = false;
        update();
        released = true;
        host.removeOnAttachStateChangeListener(this);
    }

    @Override
    public void onViewAttachedToWindow(View view) {
        update();
    }

    @Override
    public void onViewDetachedFromWindow(View view) {
        setPlaying(false);
    }
}
