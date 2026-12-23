package me.s0nd3r.rustgram.presence;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Movie;
import android.graphics.PorterDuff;
import android.os.SystemClock;
import android.view.View;

/** UI-thread fallback for GIFs that the native video decoder could not open. */
@SuppressWarnings("deprecation")
public final class RustBannerMovie implements Runnable {
    private static final int FRAME_MS = 33;
    private final View host;
    private final Movie movie;
    private final Bitmap bitmap;
    private final Canvas canvas;
    private final int duration;
    private long started = -1;
    private long nextFrame;
    private boolean pending;
    private boolean failed;

    public RustBannerMovie(View host, Movie movie, Bitmap bitmap) {
        this.host = host;
        this.movie = movie;
        this.bitmap = bitmap;
        duration = movie.duration();
        canvas = new Canvas(bitmap);
        canvas.scale(bitmap.getWidth() / (float) Math.max(1, movie.width()),
                bitmap.getHeight() / (float) Math.max(1, movie.height()));
    }

    /** A glass pass samples the last frame. Scroll and particle redraws share a single timer. */
    public Bitmap frame(boolean playing, boolean capturing) {
        if (failed || bitmap.isRecycled()) return null;
        final boolean advance = playing && !capturing && duration > 0;
        final long now = SystemClock.uptimeMillis();
        if (started < 0 || (advance && now >= nextFrame)) {
            final boolean first = started < 0;
            if (first) started = now;
            try {
                if (movie.setTime(duration > 0 ? (int) ((now - started) % duration) : 0) || first) {
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
                    movie.draw(canvas, 0f, 0f);
                }
            } catch (RuntimeException | OutOfMemoryError error) {
                failed = true;
                pause();
                return null;
            }
            nextFrame = now + FRAME_MS;
        }
        if (advance && !pending) {
            pending = host.postDelayed(this, Math.max(1L, nextFrame - SystemClock.uptimeMillis()));
        } else if (!playing && !capturing) {
            pause();
        }
        return bitmap;
    }

    @Override
    public void run() {
        pending = false;
        if (!failed && !bitmap.isRecycled() && host.isShown()) host.invalidate();
    }

    public void pause() {
        if (pending) {
            host.removeCallbacks(this);
            pending = false;
        }
    }

    public void release() {
        pause();
        if (!bitmap.isRecycled()) bitmap.recycle();
    }
}
