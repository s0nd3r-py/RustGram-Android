package org.telegram.ui.Components.blur3;

import android.graphics.Color;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;

import androidx.annotation.RequiresApi;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;

import java.util.Arrays;

@RequiresApi(api = 33)
public class LiquidGlassEffect {

    private final RenderNode node;
    // the arrow costs the shader a lot: a shape without it keeps the plain one
    private RuntimeShader plainShader;
    private RuntimeShader arrowShader;
    private RuntimeShader shader;
    private RenderEffect effect;

    /** The effects by the phase of the node on the grid of the downsample, they keep the uniforms they were made with. */
    private RenderEffect[] effectPool;
    private float[] effectPoolCenterX;
    private float[] effectPoolCenterY;

    public LiquidGlassEffect(RenderNode node) {
        this.node = node;
    }

    // Cache immutable source only. Uniforms belong to an individual drawable.
    private static final class Sources {
        static final String OPTICS = AndroidUtilities.readRes(R.raw.liquid_glass_optics) + "\n";
        static final String PLAIN = OPTICS + AndroidUtilities.readRes(R.raw.liquid_glass_shader);
        static final String ARROW = OPTICS + AndroidUtilities.readRes(R.raw.liquid_glass_arrow_shader);
    }

    private static volatile boolean plainUnsupported, arrowUnsupported;

    private RuntimeShader getShader(boolean arrow) {
        if (arrow) {
            if (arrowShader == null) arrowShader = new RuntimeShader(Sources.ARROW);
            return arrowShader;
        }
        if (plainShader == null) plainShader = new RuntimeShader(Sources.PLAIN);
        return plainShader;
    }

    private int downsample;
    private float width, height;
    private float radiusLeftTop;
    private float radiusRightTop;
    private float radiusRightBottom;
    private float radiusLeftBottom;
    private float thickness;
    private float intensity;
    private boolean highlightTop, highlightBottom;
    private int foregroundColor;

    private float arrowHeight, arrowTipRadius, arrowFilletRadius, arrowStripe;
    private float arrowAxisX, arrowAxisY, arrowDirX, arrowDirY;
    private boolean arrowChanged;

    /**
     * An arrow on a side of the shape (a hint), see {@link org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable#setArrow}.
     * In the pixels of the screen: the point of the edge on the arrow's axis from the shape's center, the direction out of
     * it, the half width of the stripe of the edge the arrow changes.
     */
    public void setArrow(float axisX, float axisY, float dirX, float dirY, float height, float tipRadius, float filletRadius, float stripe) {
        if (arrowAxisX != axisX || arrowAxisY != axisY || arrowDirX != dirX || arrowDirY != dirY
                || arrowHeight != height || arrowTipRadius != tipRadius || arrowFilletRadius != filletRadius || arrowStripe != stripe) {
            arrowAxisX = axisX;
            arrowAxisY = axisY;
            arrowDirX = dirX;
            arrowDirY = dirY;
            arrowHeight = height;
            arrowTipRadius = tipRadius;
            arrowFilletRadius = filletRadius;
            arrowStripe = stripe;
            arrowChanged = true;
        }
    }

    public void clearArrow() {
        setArrow(0, 0, 0, 0, 0, 0, 0, 0);
    }

    /**
     * Sizes are of the shape on the screen, its rect {@code bodyX, bodyY} from the shape's origin (the arrow is out of it).
     * The node may be downsampled: {@code downsample} pixels of the screen in a pixel of it, its origin {@code nodeOffset}
     * away from the shape's. The shader works in the pixels of the node.
     */
    public boolean update(
        float width, float height,
        float bodyX, float bodyY,
        float radiusLeftTop, float radiusRightTop, float radiusRightBottom, float radiusLeftBottom,

        float thickness,
        float intensity,
        boolean highlightTop, boolean highlightBottom,
        int foregroundColor,

        float nodeOffsetX, float nodeOffsetY,
        int downsample
    ) {
        final boolean arrow = arrowHeight > 0;
        final boolean inputsValid = downsample > 0
            && Float.isFinite(width) && width > 0
            && Float.isFinite(height) && height > 0
            && Float.isFinite(thickness) && thickness > 0
            && Float.isFinite(intensity) && intensity > 0
            && Float.isFinite(bodyX) && Float.isFinite(bodyY)
            && Float.isFinite(nodeOffsetX) && Float.isFinite(nodeOffsetY)
            && Float.isFinite(radiusLeftTop) && Float.isFinite(radiusRightTop)
            && Float.isFinite(radiusRightBottom) && Float.isFinite(radiusLeftBottom);
        if (inputsValid && !(arrow ? arrowUnsupported : plainUnsupported)) {
            RuntimeShader compiled = null;
            try {
                compiled = getShader(arrow);
            } catch (RuntimeException e) {
                if (arrow) arrowUnsupported = true;
                else plainUnsupported = true;
                FileLog.e(e);
            }
            if (compiled != null) {
                try {
                    apply(compiled, width, height, bodyX, bodyY,
                        radiusLeftTop, radiusRightTop, radiusRightBottom, radiusLeftBottom,
                        thickness, intensity, highlightTop, highlightBottom, foregroundColor,
                        nodeOffsetX, nodeOffsetY, downsample);
                    return true;
                } catch (RuntimeException e) {
                    // Reset local shader/effect cache so the next frame retries instead of
                    // disabling Liquid Glass for the entire process on a transient failure.
                    FileLog.e(e);
                }
            }
        }
        if (effect != null) node.setRenderEffect(null);
        shader = null;
        effect = null;
        return false;
    }

    private void apply(RuntimeShader next, float width, float height, float bodyX, float bodyY,
                       float radiusLeftTop, float radiusRightTop, float radiusRightBottom, float radiusLeftBottom,
                       float thickness, float intensity, boolean highlightTop, boolean highlightBottom,
                       int foregroundColor, float nodeOffsetX, float nodeOffsetY, int downsample) {
        if (
            shader != next || this.downsample != downsample ||
            Math.abs(this.width - width) > 0.1f ||
            Math.abs(this.height - height) > 0.1f ||
            Math.abs(this.radiusLeftTop - radiusLeftTop) > 0.1f ||
            Math.abs(this.radiusRightTop - radiusRightTop) > 0.1f ||
            Math.abs(this.radiusRightBottom - radiusRightBottom) > 0.1f ||
            Math.abs(this.radiusLeftBottom - radiusLeftBottom) > 0.1f ||
            Math.abs(this.thickness - thickness) > 0.1f ||
            this.intensity != intensity ||
            this.highlightTop != highlightTop || this.highlightBottom != highlightBottom ||
            this.foregroundColor != foregroundColor ||
            arrowChanged
        ) {
            arrowChanged = false;
            shader = next;
            this.foregroundColor = foregroundColor;

            final float a = Color.alpha(foregroundColor) / 255f;
            final float r = Color.red(foregroundColor) / 255f * a;
            final float g = Color.green(foregroundColor) / 255f * a;
            final float b = Color.blue(foregroundColor) / 255f * a;
            final float scale = 1f / downsample;

            this.downsample = downsample;
            this.width = width;
            this.height = height;
            this.radiusRightBottom = radiusRightBottom;
            this.radiusRightTop = radiusRightTop;
            this.radiusLeftBottom = radiusLeftBottom;
            this.radiusLeftTop = radiusLeftTop;
            this.thickness = thickness;
            this.intensity = intensity;
            this.highlightTop = highlightTop;
            this.highlightBottom = highlightBottom;

            shader.setFloatUniform("size", width / 2 * scale, height / 2 * scale);
            shader.setFloatUniform("radius", radiusRightBottom * scale, radiusRightTop * scale, radiusLeftBottom * scale, radiusLeftTop * scale);
            shader.setFloatUniform("thickness", thickness * scale);
            final float amount = Math.min(2f * thickness * Math.max(0f, intensity), Math.min(width, height) * 0.18f);
            shader.setFloatUniform("displacement", amount * scale);
            // Subtle edge highlights harmonized with full-resolution GlassRim layer.
            shader.setFloatUniform("highlights", highlightTop ? 0.18f : 0f, highlightBottom ? 0.12f : 0f);
            shader.setFloatUniform("foreground_color_premultiplied", r, g, b, a);
            shader.setFloatUniform("optics", 0.028f, 2.0f, scale, 1.04f);
            shader.setFloatUniform("light_dir", 0.866f, 0.5f);
            if (shader == arrowShader) {
                shader.setFloatUniform("arrow", arrowHeight * scale, arrowTipRadius * scale, arrowFilletRadius * scale, arrowStripe * scale);
                shader.setFloatUniform("arrow_axis", arrowAxisX * scale, arrowAxisY * scale, arrowDirX, arrowDirY);
            }

            // and the last one for a node off the grid of the screen, e.g. a view on its way
            final int poolSize = downsample * downsample + 1;
            if (effectPool == null || effectPool.length != poolSize) {
                effectPool = new RenderEffect[poolSize];
                effectPoolCenterX = new float[poolSize];
                effectPoolCenterY = new float[poolSize];
            } else {
                Arrays.fill(effectPool, null);
            }
        }

        final float centerX = (bodyX + width / 2 - nodeOffsetX) / downsample;
        final float centerY = (bodyY + height / 2 - nodeOffsetY) / downsample;
        final boolean onGrid = nodeOffsetX == (int) nodeOffsetX && nodeOffsetY == (int) nodeOffsetY;
        final int effectIndex = onGrid
            ? Math.floorMod((int) -nodeOffsetY, downsample) * downsample + Math.floorMod((int) -nodeOffsetX, downsample)
            : effectPool.length - 1;
        RenderEffect phaseEffect = effectPool[effectIndex];
        if (phaseEffect == null || effectPoolCenterX[effectIndex] != centerX || effectPoolCenterY[effectIndex] != centerY) {
            shader.setFloatUniform("center", centerX, centerY);
            phaseEffect = RenderEffect.createRuntimeShaderEffect(shader, "img");
            effectPool[effectIndex] = phaseEffect;
            effectPoolCenterX[effectIndex] = centerX;
            effectPoolCenterY[effectIndex] = centerY;
        }
        if (effect != phaseEffect) {
            node.setRenderEffect(effect = phaseEffect);
        }
    }

}
