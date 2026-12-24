/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.ui.Components;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.AndroidUtilities.dpf2;

import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;

import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LiteMode;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.Theme;

import java.util.ArrayList;

import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;

public class SnowflakesEffect {
    private final BatchParticlesDrawHelper.BatchParticlesBuffer batchParticlesBuffer;
    private Paint batchParticlesPaint;

    private final Paint particlePaint;
    private final Paint particleThinPaint;
    private final Paint bitmapPaint = new Paint();
    private int colorKey = Theme.key_actionBarDefaultTitle;
    private int forcedColor;
    private final int viewType;
    private final int maxCount;
    private int particleStyle;

    Bitmap particleBitmap;

    private long lastAnimationTime;
    private boolean paused;
    private float rainSpawnCredit = 1f;

    public void setPaused(boolean paused) {
        if (this.paused != paused) {
            this.paused = paused;
            this.lastAnimationTime = 0;
        }
    }

    private class Particle {
        float x;
        float y;
        float vx;
        float vy;
        float velocity;
        float alpha;
        float lifeTime;
        float currentTime;
        float scale;
        float swayPhase;
        int type;
        int colorIdx;

        public void draw(Canvas canvas) {
            int pColor = palette[colorIdx % palette.length];
            final float effAlpha = Math.max(0f, Math.min(1f, alpha * getOpacityCap()));
            switch (type) {
                case 0: {
                    if (particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_SNOW) {
                        particlePaint.setColor(pColor);
                        particlePaint.setAlpha((int) (255 * effAlpha));
                        canvas.drawPoint(x, y, particlePaint);
                        break;
                    }
                    // Fall through to textured fallback for shaped styles
                }
                case 1:
                default: {
                    if (particleBitmap == null) {
                        particleBitmap = createParticlesBitmap(false, particleStyle);
                    }
                    bitmapPaint.setColorFilter(paletteFilters[colorIdx % palette.length]);
                    bitmapPaint.setAlpha((int) (255 * effAlpha));
                    final float drawScale = scale * getStyleSizeScale(particleStyle, viewType);
                    canvas.save();
                    if (particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_SAKURA
                            || particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_LEAVES) {
                        final float rot = (float) Math.sin(currentTime * 0.0022f + swayPhase) * 32f;
                        canvas.rotate(rot, x, y);
                    } else if (particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_RAIN) {
                        canvas.rotate(-12f, x, y);
                    }
                    canvas.scale(drawScale, drawScale, x, y);
                    canvas.drawBitmap(particleBitmap, x - particleBitmap.getWidth() * 0.5f, y - particleBitmap.getHeight() * 0.5f, bitmapPaint);
                    canvas.restore();
                    break;
                }
            }

        }
    }

    private final ArrayList<Particle> particles = new ArrayList<>(40);
    private final ArrayList<Particle> freeParticles = new ArrayList<>(40);

    private int color;
    private final int[] palette = new int[] { 0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF };
    private final PorterDuffColorFilter[] paletteFilters = new PorterDuffColorFilter[3];

    public SnowflakesEffect(int viewType) {
        this.viewType = viewType;
        this.maxCount = viewType == 0 ? 11 : 38;
        this.particleStyle = CherrygramAppearanceConfig.INSTANCE.getFallingParticleStyle();
        particlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        particlePaint.setStrokeWidth(dp(1.5f));
        particlePaint.setStrokeCap(Paint.Cap.ROUND);
        particlePaint.setStyle(Paint.Style.STROKE);

        particleThinPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        particleThinPaint.setStrokeWidth(dp(0.5f));
        particleThinPaint.setStrokeCap(Paint.Cap.ROUND);
        particleThinPaint.setStyle(Paint.Style.STROKE);

        if (BatchParticlesDrawHelper.isAvailable()) {
            batchParticlesBuffer = new BatchParticlesDrawHelper.BatchParticlesBuffer(maxCount);
            batchParticlesPaint = BatchParticlesDrawHelper.createBatchParticlesPaint(createParticlesBitmap(true, particleStyle));
        } else {
            batchParticlesBuffer = null;
            batchParticlesPaint = null;
        }

        updateColors();

        for (int a = 0; a < maxCount; a++) {
            freeParticles.add(new Particle());
        }
    }

    private void ensureStyleUpToDate() {
        final int targetStyle = CherrygramAppearanceConfig.INSTANCE.getFallingParticleStyle();
        if (targetStyle != particleStyle) {
            particleStyle = targetStyle;
            for (int a = 0; a < particles.size() && freeParticles.size() < 40; a++) {
                freeParticles.add(particles.get(a));
            }
            particles.clear();
            rainSpawnCredit = 1f;
            if (particleBitmap != null) {
                particleBitmap.recycle();
                particleBitmap = null;
            }
            if (batchParticlesBuffer != null && batchParticlesPaint != null && particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_SNOW) {
                batchParticlesPaint = BatchParticlesDrawHelper.createBatchParticlesPaint(createParticlesBitmap(true, particleStyle));
            } else {
                batchParticlesPaint = null;
            }
            this.color = 0;
        }
    }

    public void setForcedColor(int forcedColor) {
        this.forcedColor = forcedColor;
        updateColors();
    }

    public void setColorKey(int key) {
        colorKey = key;
        updateColors();
    }

    public void updateColors() {
        ensureStyleUpToDate();
        final int baseColor = forcedColor != 0 ? forcedColor : (Theme.getColor(colorKey) & 0xffe6e6e6);
        final int resolvedColor;
        if (particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_SNOW) {
            resolvedColor = baseColor;
            palette[0] = resolvedColor;
            palette[1] = resolvedColor;
            palette[2] = resolvedColor;
        } else {
            final boolean isLightSurface = viewType == 0
                    ? ColorUtils.calculateLuminance(baseColor) < 0.45
                    : !Theme.isCurrentThemeDark();
            switch (particleStyle) {
                case CherrygramAppearanceConfig.PARTICLE_STYLE_SAKURA:
                    if (isLightSurface) {
                        palette[0] = 0xFFD95F87;
                        palette[1] = 0xFFE87EA1;
                        palette[2] = 0xFFC2436E;
                    } else {
                        palette[0] = 0xFFFFB7CE;
                        palette[1] = 0xFFFF8CB3;
                        palette[2] = 0xFFFFDCE8;
                    }
                    break;
                case CherrygramAppearanceConfig.PARTICLE_STYLE_LEAVES:
                    if (isLightSurface) {
                        palette[0] = 0xFFC9681A;
                        palette[1] = 0xFFB83E14;
                        palette[2] = 0xFFA87D12;
                    } else {
                        palette[0] = 0xFFF29F4B;
                        palette[1] = 0xFFE35D2F;
                        palette[2] = 0xFFE8BE4A;
                    }
                    break;
                case CherrygramAppearanceConfig.PARTICLE_STYLE_RAIN:
                    if (isLightSurface) {
                        palette[0] = 0xFF668394;
                        palette[1] = 0xFF587586;
                        palette[2] = 0xFF7893A1;
                    } else {
                        palette[0] = 0xFFB0C6D2;
                        palette[1] = 0xFF9EB8C8;
                        palette[2] = 0xFFC2D3DC;
                    }
                    break;
                case CherrygramAppearanceConfig.PARTICLE_STYLE_STARS:
                    if (isLightSurface) {
                        palette[0] = 0xFFD19317;
                        palette[1] = 0xFFCC7A00;
                        palette[2] = 0xFF3B7DD8;
                    } else {
                        palette[0] = 0xFFFFE082;
                        palette[1] = 0xFFFFF59D;
                        palette[2] = 0xFF90CAF9;
                    }
                    break;
                case CherrygramAppearanceConfig.PARTICLE_STYLE_HEARTS:
                    if (isLightSurface) {
                        palette[0] = 0xFFD43F66;
                        palette[1] = 0xFFB8254B;
                        palette[2] = 0xFFE35D82;
                    } else {
                        palette[0] = 0xFFFF7A9A;
                        palette[1] = 0xFFFF4D79;
                        palette[2] = 0xFFFF9EB5;
                    }
                    break;
                default:
                    palette[0] = baseColor;
                    palette[1] = baseColor;
                    palette[2] = baseColor;
                    break;
            }
            resolvedColor = palette[0];
        }
        if (this.color != resolvedColor) {
            this.color = resolvedColor;
            particlePaint.setColor(resolvedColor);
            particleThinPaint.setColor(resolvedColor);
            for (int i = 0; i < palette.length; i++) {
                paletteFilters[i] = new PorterDuffColorFilter(palette[i], PorterDuff.Mode.SRC_IN);
            }
        }
    }

    private void updateParticles(long dt) {
        int count = particles.size();
        for (int a = 0; a < count; a++) {
            Particle particle = particles.get(a);
            if (particle.currentTime >= particle.lifeTime) {
                if (freeParticles.size() < 40) {
                    freeParticles.add(particle);
                }
                particles.remove(a);
                a--;
                count--;
                continue;
            }
            if (particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_RAIN) {
                // Brief edge fades keep drops visible while they cross the viewport.
                particle.alpha = Math.min(1f, Math.min(particle.currentTime / 120f,
                        (particle.lifeTime - particle.currentTime) / 180f));
            } else if (viewType == 0) {
                if (particle.currentTime < 200.0f) {
                    particle.alpha = AndroidUtilities.accelerateInterpolator.getInterpolation(particle.currentTime / 200.0f);
                } else {
                    particle.alpha = 1.0f - AndroidUtilities.decelerateInterpolator.getInterpolation((particle.currentTime - 200.0f) / (particle.lifeTime - 200.0f));
                }
            } else {
                if (particle.currentTime < 200.0f) {
                    particle.alpha = AndroidUtilities.accelerateInterpolator.getInterpolation(particle.currentTime / 200.0f);
                } else if (particle.lifeTime - particle.currentTime < 2000) {
                    particle.alpha = AndroidUtilities.decelerateInterpolator.getInterpolation((particle.lifeTime - particle.currentTime) / 2000);
                } else {
                    particle.alpha = 1.0f;
                }
            }
            if (particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_STARS) {
                final float twinkle = 0.65f + 0.35f * (float) Math.sin(particle.currentTime * 0.006f + particle.swayPhase);
                particle.alpha *= twinkle;
            }
            float swayVx = 0f;
            if (particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_SAKURA || particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_HEARTS) {
                swayVx = 0.32f * (float) Math.sin(particle.currentTime * 0.0028f + particle.swayPhase);
            } else if (particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_LEAVES) {
                swayVx = 0.48f * (float) Math.sin(particle.currentTime * 0.0024f + particle.swayPhase);
            }
            particle.x += (particle.vx + swayVx) * particle.velocity * dt / 500.0f;
            particle.y += particle.vy * particle.velocity * dt / 500.0f;
            particle.currentTime += dt;
        }
    }

    private static float getStyleSizeScale(int style, int viewType) {
        if (style == CherrygramAppearanceConfig.PARTICLE_STYLE_SNOW) {
            return viewType == 0 ? 0.40f : 0.48f;
        }
        if (style == CherrygramAppearanceConfig.PARTICLE_STYLE_RAIN) {
            return viewType == 0 ? 0.72f : 0.85f;
        }
        return viewType == 0 ? 0.62f : 0.78f;
    }

    private float getOpacityCap() {
        return particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_RAIN
                ? (viewType == 0 ? 0.48f : 0.58f) : (viewType == 0 ? 0.78f : 0.86f);
    }

    public void onDraw(View parent, Canvas canvas) {
        if (parent == null || canvas == null || paused || ApplicationLoader.mainInterfacePaused || !parent.isShown()
                || parent.getWindowVisibility() != View.VISIBLE
                || !LiteMode.isEnabled(LiteMode.FLAG_CHAT_BACKGROUND)
                || !SharedConfig.animationsEnabled()
                || (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())) {
            lastAnimationTime = 0;
            return;
        }
        updateColors(); // cheap (cached), follows theme switches: owners never call it
        final long newTime = SystemClock.elapsedRealtime();
        final long dt = lastAnimationTime == 0 ? 0 : Math.max(0, Math.min(32, newTime - lastAnimationTime));
        lastAnimationTime = newTime;

        if (batchParticlesBuffer != null && batchParticlesPaint != null && particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_SNOW) {
            final int count = Math.min(maxCount, particles.size());
            final int texSize = dp(TEXTURE_SIZE_DP);
            final float sizeScale = getStyleSizeScale(particleStyle, viewType);
            final float opacityCap = getOpacityCap();

            for (int a = 0; a < count; a++) {
                Particle particle = particles.get(a);
                final float x = particle.x, y = particle.y;
                final float h = (particle.type == 0 && particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_SNOW)
                        ? (texSize * 0.22f)
                        : (texSize * 0.5f * sizeScale * particle.scale);
                final float tx = particle.type == 0 ? texSize : 0;

                int alpha = (int) (255f * particle.alpha * opacityCap);
                alpha = Math.max(0, Math.min(255, alpha));

                int pColor = palette[particle.colorIdx % palette.length];
                batchParticlesBuffer.setParticleColor(a, ColorUtils.setAlphaComponent(pColor, alpha));
                batchParticlesBuffer.setParticleVertexCords(a, x - h, y - h, x + h, y + h);
                batchParticlesBuffer.setParticleTextureCords(a, tx, 0, tx + texSize, texSize);
            }
            BatchParticlesDrawHelper.draw(canvas, batchParticlesBuffer, count, batchParticlesPaint);
        } else {
            final int count = particles.size();
            for (int a = 0; a < count; a++) {
                Particle particle = particles.get(a);
                particle.draw(canvas);
            }
        }

        final boolean rain = particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_RAIN;
        int createPerFrame = viewType == 0 ? 1 : 2;
        if (rain) {
            // Time-based emission avoids denser rain on high refresh rate displays.
            rainSpawnCredit = Math.min(2f, rainSpawnCredit + dt * (viewType == 0 ? 0.006f : 0.018f));
            createPerFrame = (int) rainSpawnCredit;
            rainSpawnCredit -= createPerFrame;
        }
        if (particles.size() < maxCount) {
            for (int i = 0; i < createPerFrame; i++) {
                if (particles.size() < maxCount && (rain || Utilities.random.nextFloat() > 0.7f)) {
                    int statusBarHeight = AndroidUtilities.statusBarHeight;
                    float cx = Utilities.random.nextFloat() * parent.getMeasuredWidth();
                    float cy;
                    if (viewType == 0) {
                        cy = statusBarHeight + Utilities.random.nextFloat() * (parent.getMeasuredHeight() - dp(20) - statusBarHeight);
                    } else {
                        cy = Utilities.random.nextFloat() * (parent.getMeasuredHeight());
                    }

                    final int angle;
                    if (particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_RAIN) {
                        angle = 80;
                    } else {
                        angle = Utilities.random.nextInt(40) - 20 + 90;
                    }
                    float vx = (float) Math.cos(Math.PI / 180.0 * angle);
                    float vy = (float) Math.sin(Math.PI / 180.0 * angle);

                    Particle newParticle;
                    if (!freeParticles.isEmpty()) {
                        newParticle = freeParticles.remove(freeParticles.size() - 1);
                    } else {
                        newParticle = new Particle();
                    }
                    newParticle.x = cx;
                    newParticle.y = cy;

                    newParticle.vx = vx;
                    newParticle.vy = vy;

                    newParticle.alpha = 0.0f;
                    newParticle.currentTime = 0;
                    newParticle.swayPhase = Utilities.random.nextFloat() * 6.28318f;

                    newParticle.scale = rain ? 0.8f + Utilities.random.nextFloat() * 0.35f
                            : 0.55f + Utilities.random.nextFloat() * 0.75f;
                    newParticle.type = Utilities.random.nextInt(2);
                    newParticle.colorIdx = Utilities.random.nextInt(3);

                    if (particleStyle == CherrygramAppearanceConfig.PARTICLE_STYLE_RAIN) {
                        newParticle.velocity = dpf2(100f + 40f * (newParticle.scale - 0.8f) / 0.35f);
                        newParticle.lifeTime = Math.max(300f,
                                (parent.getMeasuredHeight() - cy + dp(24)) * 500f / (vy * newParticle.velocity));
                    } else {
                        if (viewType == 0) {
                            newParticle.lifeTime = 2000 + Utilities.random.nextInt(100);
                        } else {
                            newParticle.lifeTime = 3000 + Utilities.random.nextInt(2000);
                        }
                        newParticle.velocity = 20.0f + Utilities.random.nextFloat() * 4.0f;
                    }
                    particles.add(newParticle);
                }
            }
        }

        updateParticles(dt);
        parent.postInvalidateOnAnimation();
    }


    private static final int TEXTURE_SIZE_DP = 28;
    private static Bitmap createParticlesBitmap(boolean useFull, int style) {
        final int texSize = dp(TEXTURE_SIZE_DP);
        final Bitmap particleBitmap = Bitmap.createBitmap(useFull ? texSize * 2 : texSize, texSize, Bitmap.Config.ARGB_8888);
        final Canvas bitmapCanvas = new Canvas(particleBitmap);
        final float x = texSize * 0.5f;
        final float y = texSize * 0.5f;
        final float x2 = texSize * 1.5f;

        final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(0xE8FFFFFF);

        if (style == CherrygramAppearanceConfig.PARTICLE_STYLE_SAKURA) {
            drawSakuraPetal(bitmapCanvas, x, y, texSize * 0.34f, 22f, fillPaint);
            if (useFull) {
                drawSakuraPetal(bitmapCanvas, x2, y, texSize * 0.27f, -24f, fillPaint);
            }
            return particleBitmap;
        } else if (style == CherrygramAppearanceConfig.PARTICLE_STYLE_LEAVES) {
            drawLeaf(bitmapCanvas, x, y, texSize * 0.35f, 18f, fillPaint);
            if (useFull) {
                drawLeaf(bitmapCanvas, x2, y, texSize * 0.29f, -26f, fillPaint);
            }
            return particleBitmap;
        } else if (style == CherrygramAppearanceConfig.PARTICLE_STYLE_RAIN) {
            final Paint rainPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            rainPaint.setStrokeCap(Paint.Cap.ROUND);
            rainPaint.setStyle(Paint.Style.STROKE);
            rainPaint.setShader(new android.graphics.LinearGradient(
                    0f, y - texSize * 0.38f, 0f, y + texSize * 0.38f,
                    0x00FFFFFF, 0xD8FFFFFF, android.graphics.Shader.TileMode.CLAMP
            ));
            rainPaint.setStrokeWidth(dpf2(1.0f));
            bitmapCanvas.drawLine(x - texSize * 0.067f, y - texSize * 0.38f, x + texSize * 0.067f, y + texSize * 0.38f, rainPaint);
            if (useFull) {
                bitmapCanvas.drawLine(x2 - texSize * 0.067f, y - texSize * 0.38f, x2 + texSize * 0.067f, y + texSize * 0.38f, rainPaint);
            }
            return particleBitmap;
        } else if (style == CherrygramAppearanceConfig.PARTICLE_STYLE_STARS) {
            drawSparkleStar(bitmapCanvas, x, y, texSize * 0.35f, fillPaint, false);
            if (useFull) {
                drawSparkleStar(bitmapCanvas, x2, y, texSize * 0.27f, fillPaint, true);
            }
            return particleBitmap;
        } else if (style == CherrygramAppearanceConfig.PARTICLE_STYLE_HEARTS) {
            drawHeart(bitmapCanvas, x, y, texSize * 0.33f, -10f, fillPaint);
            if (useFull) {
                drawHeart(bitmapCanvas, x2, y, texSize * 0.26f, 14f, fillPaint);
            }
            return particleBitmap;
        }

        // Default Snowflakes
        final Paint particleThinPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        particleThinPaint.setStrokeWidth(dpf2(0.85f));
        particleThinPaint.setStrokeCap(Paint.Cap.ROUND);
        particleThinPaint.setStyle(Paint.Style.STROKE);
        particleThinPaint.setColor(0xFFFFFFFF);

        final float branchScale = texSize / Math.max(1f, dp(14));
        final float px = dpf2(2.0f) * 2.15f * branchScale;
        final float px1 = -dpf2(0.57f) * 2.15f * branchScale;
        final float py1 = dpf2(1.55f) * 2.15f * branchScale;
        final float angleDiff = (float) (Math.PI / 180 * 60);

        float angle = (float) -Math.PI / 2;
        for (int a = 0; a < 6; a++) {
            float x1 = (float) Math.cos(angle) * px;
            float y1 = (float) Math.sin(angle) * px;
            float cx = x1 * 0.66f;
            float cy = y1 * 0.66f;
            bitmapCanvas.drawLine(x, y, x + x1, y + y1, particleThinPaint);

            float angle2 = (float) (angle - Math.PI / 2);
            x1 = (float) (Math.cos(angle2) * px1 - Math.sin(angle2) * py1);
            y1 = (float) (Math.sin(angle2) * px1 + Math.cos(angle2) * py1);
            bitmapCanvas.drawLine(x + cx, y + cy, x + x1, y + y1, particleThinPaint);

            x1 = (float) (-Math.cos(angle2) * px1 - Math.sin(angle2) * py1);
            y1 = (float) (-Math.sin(angle2) * px1 + Math.cos(angle2) * py1);
            bitmapCanvas.drawLine(x + cx, y + cy, x + x1, y + y1, particleThinPaint);

            angle += angleDiff;
        }

        if (useFull) {
            final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            dotPaint.setStyle(Paint.Style.FILL);
            dotPaint.setColor(0xFFFFFFFF);
            bitmapCanvas.drawCircle(x2, y, dpf2(1.4f) * branchScale, dotPaint);
        }

        return particleBitmap;
    }

    private static void drawSakuraPetal(Canvas canvas, float cx, float cy, float r, float deg, Paint paint) {
        canvas.save();
        canvas.rotate(deg, cx, cy);
        Path p = new Path();
        p.moveTo(cx, cy + r * 0.96f);
        p.cubicTo(cx - r * 0.92f, cy + r * 0.28f, cx - r * 0.80f, cy - r * 0.62f, cx - r * 0.20f, cy - r * 0.90f);
        p.quadTo(cx, cy - r * 0.56f, cx + r * 0.20f, cy - r * 0.90f);
        p.cubicTo(cx + r * 0.80f, cy - r * 0.62f, cx + r * 0.92f, cy + r * 0.28f, cx, cy + r * 0.96f);
        p.close();
        paint.setColor(0xD8FFFFFF);
        canvas.drawPath(p, paint);
        final Paint ribPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ribPaint.setStyle(Paint.Style.STROKE);
        ribPaint.setStrokeCap(Paint.Cap.ROUND);
        ribPaint.setStrokeWidth(Math.max(1f, r * 0.09f));
        ribPaint.setColor(0x55FFFFFF);
        canvas.drawLine(cx, cy + r * 0.62f, cx, cy - r * 0.28f, ribPaint);
        canvas.restore();
    }

    private static void drawLeaf(Canvas canvas, float cx, float cy, float r, float deg, Paint paint) {
        canvas.save();
        canvas.rotate(deg, cx, cy);
        Path p = new Path();
        p.moveTo(cx, cy - r);
        p.cubicTo(cx + r * 0.82f, cy - r * 0.30f, cx + r * 0.68f, cy + r * 0.55f, cx, cy + r * 0.90f);
        p.cubicTo(cx - r * 0.68f, cy + r * 0.55f, cx - r * 0.82f, cy - r * 0.30f, cx, cy - r);
        p.close();
        paint.setColor(0xD6FFFFFF);
        canvas.drawPath(p, paint);
        final Paint veinPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        veinPaint.setStyle(Paint.Style.STROKE);
        veinPaint.setStrokeCap(Paint.Cap.ROUND);
        veinPaint.setStrokeWidth(Math.max(1f, r * 0.08f));
        veinPaint.setColor(0xFFFFFFFF);
        canvas.drawLine(cx, cy - r * 0.66f, cx, cy + r * 1.04f, veinPaint);
        canvas.drawLine(cx, cy - r * 0.12f, cx + r * 0.26f, cy - r * 0.34f, veinPaint);
        canvas.drawLine(cx, cy + r * 0.20f, cx - r * 0.26f, cy - r * 0.04f, veinPaint);
        canvas.restore();
    }

    private static void drawSparkleStar(Canvas canvas, float cx, float cy, float r, Paint paint, boolean softHalo) {
        Path p = new Path();
        p.moveTo(cx, cy - r);
        p.quadTo(cx, cy, cx + r * 0.86f, cy);
        p.quadTo(cx, cy, cx, cy + r);
        p.quadTo(cx, cy, cx - r * 0.86f, cy);
        p.quadTo(cx, cy, cx, cy - r);
        p.close();
        if (softHalo) {
            paint.setColor(0x40FFFFFF);
            canvas.drawCircle(cx, cy, r * 0.36f, paint);
        }
        paint.setColor(0xF0FFFFFF);
        canvas.drawPath(p, paint);
    }

    private static void drawHeart(Canvas canvas, float cx, float cy, float r, float deg, Paint paint) {
        canvas.save();
        canvas.rotate(deg, cx, cy);
        Path p = new Path();
        p.moveTo(cx, cy + r * 0.84f);
        p.cubicTo(cx - r * 1.05f, cy + r * 0.16f, cx - r * 0.96f, cy - r * 0.82f, cx, cy - r * 0.30f);
        p.cubicTo(cx + r * 0.96f, cy - r * 0.82f, cx + r * 1.05f, cy + r * 0.16f, cx, cy + r * 0.84f);
        p.close();
        paint.setColor(0xDCFFFFFF);
        canvas.drawPath(p, paint);
        paint.setColor(0x66FFFFFF);
        canvas.drawCircle(cx - r * 0.32f, cy - r * 0.28f, r * 0.16f, paint);
        canvas.restore();
    }
}
