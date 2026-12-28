package me.s0nd3r.rustgram.features;

import android.animation.ValueAnimator;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.graphics.Canvas;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.CharacterStyle;
import android.widget.EditText;

import java.util.ArrayList;

/** Draw-only opacity spans: native layout, cursor, emoji and IME remain in charge. */
public final class RustTypingEffect {
    private final EditText host;
    private final ArrayList<Reveal> reveals = new ArrayList<>();
    private ValueAnimator animator;
    private int activeStyle;
    private String replaced;
    private Runnable pending;

    public RustTypingEffect(EditText host) {
        this.host = host;
        host.addOnAttachStateChangeListener(new android.view.View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(android.view.View view) {}
            public void onViewDetachedFromWindow(android.view.View view) { stop(); }
        });
    }

    public static boolean motionAllowed(android.content.Context context) {
        if (Build.VERSION.SDK_INT >= 26) return ValueAnimator.areAnimatorsEnabled();
        return Settings.Global.getFloat(context.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f;
    }

    public void beforeChanged(CharSequence text, int start, int count, int after) {
        replaced = count > 0 && count <= 128 && after > count && start >= 0
                && start + count == text.length() ? text.subSequence(start, start + count).toString() : null;
    }

    public void inserted(int start, int before, int count) {
        String previousText = replaced;
        replaced = null;
        Editable text = host.getText();
        // IMEs commonly replace the composing word on every key. Only its unchanged
        // prefix followed by newly appended text is an insertion, never autocorrection.
        if (before > 0 && previousText != null && count > before && start >= 0 && start + count == text.length()
                && previousText.contentEquals(text.subSequence(start, start + before))) {
            start += before;
            count -= before;
            before = 0;
        }
        int style = RustChatEffectsConfig.typingStyle();
        if (style != activeStyle) stop();
        activeStyle = style;
        // Replacements/autocorrection must appear immediately. Never replay a word.
        if (style == 0 || before != 0 || count <= 0 || count > 8 || start < 0
                || start + count != text.length() || !host.isShown() || !host.isAttachedToWindow()
                || !host.hasFocus()
                || !motionAllowed(host.getContext())) {
            stop();
            return;
        }
        // Use one span for an insertion, preserving shaping and complete emoji clusters.
        // Extending an existing cluster (ZWJ, combining mark or surrogate) reveals it natively.
        if (start > 0) {
            int cp = Character.codePointAt(text, start);
            int type = Character.getType(cp);
            int previous = Character.codePointBefore(text, start);
            if (Character.isLowSurrogate(text.charAt(start)) || cp == 0x200D || previous == 0x200D
                    || type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                    || type == Character.ENCLOSING_MARK || cp >= 0x1F3FB && cp <= 0x1F3FF
                    || cp >= 0x1F1E6 && cp <= 0x1F1FF || cp >= 0xE0020 && cp <= 0xE007F) {
                stop();
                return;
            }
        }
        // Run after InputConnection has installed composing/selection spans. Never add
        // our appearance span to the incoming composing text or alter IME ownership.
        if (pending != null) host.removeCallbacks(pending);
        final int insertionStart = start, insertionEnd = start + count;
        pending = () -> {
            pending = null;
            if (host.getText() != text || insertionEnd != text.length() || !host.isAttachedToWindow()
                    || !host.isShown() || !host.hasFocus() || host.getSelectionStart() != insertionEnd
                    || host.getSelectionEnd() != insertionEnd || RustChatEffectsConfig.typingStyle() != style
                    || !motionAllowed(host.getContext())) return;
            reveal(text, insertionStart, insertionEnd, style);
        };
        host.post(pending);
    }

    private void reveal(Editable text, int start, int end, int style) {
        cancelAnimator();
        if (reveals.size() >= 8) remove(reveals.remove(0));
        Reveal reveal = new Reveal(style);
        reveals.add(reveal);
        text.setSpan(reveal, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ValueAnimator nextAnimator = ValueAnimator.ofFloat(0f, 1f);
        animator = nextAnimator;
        nextAnimator.setDuration(450);
        nextAnimator.addUpdateListener(value -> { if (animator == value) tick(); });
        nextAnimator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                // System duration scale can end the animator before wall-clock fades
                // expire. An old/cancelled animator must never clear a newer reveal.
                if (animator != animation) return;
                animator = null;
                clearReveals();
            }
        });
        // Existing spans retain their own timestamps when another character arrives.
        nextAnimator.start();
    }

    private void tick() {
        long now = SystemClock.uptimeMillis();
        Editable text = host.getText();
        if (!host.isShown() || !host.hasFocus() || activeStyle != RustChatEffectsConfig.typingStyle()
                || !motionAllowed(host.getContext())) {
            stop();
            return;
        }
        for (int i = reveals.size() - 1; i >= 0; i--) {
            Reveal reveal = reveals.get(i);
            if (now - reveal.started >= reveal.duration || text.getSpanStart(reveal) < 0) {
                reveals.remove(i);
                remove(reveal);
            } else {
                // Notify TextView's hardware text cache as well as invalidating the view.
                // Updating this draw-only span does not change text, metrics or selection.
                text.setSpan(reveal, text.getSpanStart(reveal), text.getSpanEnd(reveal), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        if (reveals.isEmpty()) cancelAnimator();
        host.invalidate();
    }

    public void draw(Canvas canvas, Runnable drawEditor) {
        // Exactly one native editor draw. Selection, cursor and hint never fade or move.
        if (!reveals.isEmpty() && (activeStyle != RustChatEffectsConfig.typingStyle()
                || !host.hasFocus() || !motionAllowed(host.getContext()))) stop();
        drawEditor.run();
    }

    private void remove(Reveal reveal) { host.getText().removeSpan(reveal); }

    private void cancelAnimator() {
        ValueAnimator previous = animator;
        animator = null;
        if (previous != null) previous.cancel();
    }

    private void clearReveals() {
        ArrayList<Reveal> previous = new ArrayList<>(reveals);
        reveals.clear();
        for (Reveal reveal : previous) remove(reveal);
        if (!previous.isEmpty()) host.invalidate();
    }

    public void stop() {
        if (pending != null) { host.removeCallbacks(pending); pending = null; }
        replaced = null;
        cancelAnimator();
        clearReveals();
    }

    private static final class Reveal extends CharacterStyle implements android.text.NoCopySpan, android.text.style.UpdateAppearance {
        final long started = SystemClock.uptimeMillis();
        final int duration;
        final float initialAlpha;

        Reveal(int style) {
            duration = style == 2 ? 380 : style == 3 ? 420 : 320;
            initialAlpha = style == 2 ? .12f : style == 3 ? .18f : .08f;
        }

        @Override public void updateDrawState(TextPaint paint) {
            float t = Math.min(1f, (SystemClock.uptimeMillis() - started) / (float) duration);
            float inv = 1f - t;
            float eased = 1f - inv * inv;
            paint.setAlpha(Math.round(paint.getAlpha() * (initialAlpha + (1f - initialAlpha) * eased)));
        }
    }
}
