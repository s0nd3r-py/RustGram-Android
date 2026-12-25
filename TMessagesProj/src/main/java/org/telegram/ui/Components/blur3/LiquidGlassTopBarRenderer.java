package org.telegram.ui.Components.blur3;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.utils.glass.GlassEngine;
import org.telegram.utils.glass.source.GlassSource;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Full-width top-curtain renderer with beveled bottom-lip refraction, spectral dispersion,
 * vibrancy and specular rim adapted from QWEA0/Liquid-Glass-Android (MIT, 09006632).
 *
 * <p>Zero per-frame allocations: holds one reusable RenderNode and RuntimeShader and rebuilds
 * the cached RenderEffect only when quantized geometry or material uniforms change.
 * Falls back permanently to the caller's frosted blur path if AGSL fails on a device driver.
 */
@RequiresApi(api = Build.VERSION_CODES.TIRAMISU)
public final class LiquidGlassTopBarRenderer {

    private static final float DEFAULT_LIGHT_X = 0.866f;
    private static final float DEFAULT_LIGHT_Y = 0.5f;
    private static final AtomicBoolean failureLogged = new AtomicBoolean();
    private static volatile boolean shaderUnsupported;
    private static volatile String cachedShaderSource;

    private final RenderNode node = new RenderNode("LiquidGlassTopCurtain");
    private RuntimeShader shader;
    private RenderEffect cachedEffect;

    private int lastW = -1;
    private int lastH = -1;
    private int lastCornerQ = -1;
    private int lastBevelQ = -1;
    private int lastRefractQ = -1;
    private int lastTint = 0;
    private int lastSpecQ = -1;
    private int lastDispQ = -1;
    private int lastFadeQ = -1;

    private static String getShaderSource() {
        String source = cachedShaderSource;
        if (source == null) {
            source = AndroidUtilities.readRes(R.raw.liquid_glass_curtain_shader);
            cachedShaderSource = source;
        }
        return source;
    }

    public static boolean isAvailable() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && !shaderUnsupported
                && GlassEngine.getCurrentGlassSettings().isLiquidGlassEnabled;
    }

    /**
     * Draws a refracting top glass curtain over {@code [left, top, right, bottom]} using
     * {@code source} captured at {@code (left, top + scrollY, right, bottom + scrollY)}.
     *
     * @return {@code true} if drawn with real AGSL refraction; {@code false} if caller should
     *         fall back to standard frosted blur.
     */
    public boolean draw(
            @NonNull Canvas canvas,
            @NonNull GlassSource source,
            float left, float top, float right, float bottom,
            float scrollY,
            float cornerRadius,
            int tintColor,
            float bevelPx,
            float refractPx,
            float dispersion,
            float specStrength,
            float fadeRatio
    ) {
        if (!isAvailable() || !canvas.isHardwareAccelerated()) {
            return false;
        }
        final int w = Math.round(right - left);
        final int h = Math.round(bottom - top);
        if (w <= 2 || h <= 2) {
            return false;
        }

        // Adapt bevel and refraction to curtain height when collapsed.
        final float effBevel = Math.max(4f, Math.min(bevelPx, h * 0.42f));
        final float effRefract = Math.max(0f, Math.min(refractPx, h * 0.35f));
        final float effCorner = Math.max(0f, Math.min(cornerRadius, Math.min(w * 0.5f, h * 0.48f)));

        try {
            if (shader == null) {
                shader = new RuntimeShader(getShaderSource());
            }
            final int cornerQ = Math.round(effCorner * 2f);
            final int bevelQ = Math.round(effBevel * 2f);
            final int refractQ = Math.round(effRefract * 2f);
            final int specQ = Math.round(specStrength * 100f);
            final int dispQ = Math.round(dispersion * 200f);
            final int fadeQ = Math.round(fadeRatio * 100f);

            if (cachedEffect == null
                    || lastW != w || lastH != h
                    || lastCornerQ != cornerQ
                    || lastBevelQ != bevelQ
                    || lastRefractQ != refractQ
                    || lastTint != tintColor
                    || lastSpecQ != specQ
                    || lastDispQ != dispQ
                    || lastFadeQ != fadeQ) {
                lastW = w;
                lastH = h;
                lastCornerQ = cornerQ;
                lastBevelQ = bevelQ;
                lastRefractQ = refractQ;
                lastTint = tintColor;
                lastSpecQ = specQ;
                lastDispQ = dispQ;
                lastFadeQ = fadeQ;

                final float a = Color.alpha(tintColor) / 255f;
                final float r = Color.red(tintColor) / 255f * a;
                final float g = Color.green(tintColor) / 255f * a;
                final float b = Color.blue(tintColor) / 255f * a;

                shader.setFloatUniform("viewSize", (float) w, (float) h);
                shader.setFloatUniform("sampleLo", 1f, 1f);
                shader.setFloatUniform("sampleHi", Math.max(1f, w - 1f), Math.max(1f, h - 1f));
                shader.setFloatUniform("cornerRadius", effCorner);
                shader.setFloatUniform("bevel", effBevel);
                shader.setFloatUniform("refractPx", effRefract);
                shader.setFloatUniform("falloff", 2.0f);
                shader.setFloatUniform("dispersion", dispersion);
                shader.setFloatUniform("satFactor", 1.03f);
                shader.setFloatUniform("tintColor", r, g, b, a);
                shader.setFloatUniform("lightDir", DEFAULT_LIGHT_X, DEFAULT_LIGHT_Y);
                shader.setFloatUniform("specStrength", specStrength);
                shader.setFloatUniform("fadeRatio", fadeRatio);

                cachedEffect = RenderEffect.createRuntimeShaderEffect(shader, "img");
                node.setRenderEffect(cachedEffect);
            }

            node.setPosition(0, 0, w, h);
            final RecordingCanvas rc = node.beginRecording(w, h);
            try {
                rc.translate(-left, -(top + scrollY));
                source.draw(rc, left, top + scrollY, right, bottom + scrollY);
            } finally {
                node.endRecording();
            }

            canvas.save();
            canvas.translate(left, top);
            canvas.drawRenderNode(node);
            canvas.restore();
            return true;
        } catch (RuntimeException | LinkageError error) {
            shaderUnsupported = true;
            cachedEffect = null;
            shader = null;
            node.setRenderEffect(null);
            if (failureLogged.compareAndSet(false, true)) {
                FileLog.e(error);
            }
            return false;
        }
    }

    public void discard() {
        node.discardDisplayList();
        node.setRenderEffect(null);
        cachedEffect = null;
        shader = null;
        lastW = -1;
        lastH = -1;
    }
}
