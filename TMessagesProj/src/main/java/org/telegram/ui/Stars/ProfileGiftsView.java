/*
 * This is the source code of Cherrygram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright github.com/arsLan4k1390, 2022-2026.
 *
 * Licensed under the GNU GPL v. 3 or later, with the additional terms
 * in ADDITIONAL_TERMS.md at the root of the repository.
 *
 * Source: https://github.com/arsLan4k1390/Cherrygram/blob/254241cfe5aa1ee6b73c991c4cd6818cc2c932c4/TMessagesProj/src/main/java/org/telegram/ui/Stars/ProfileGiftsView.java
 * RustGram modifications: compatibility with existing configuration, screen-space
 * gesture routing, and suspension/cleanup when the profile is hidden.
 */
package org.telegram.ui.Stars;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.AndroidUtilities.dpf2;
import static org.telegram.messenger.AndroidUtilities.lerp;
import static org.telegram.ui.Stars.StarsController.findAttribute;

import android.animation.TimeInterpolator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.AnimationUtils;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LiteMode;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_stars;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AnimatedEmojiDrawable;
import org.telegram.ui.Components.AnimatedFloat;
import org.telegram.ui.Components.ButtonBounce;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.ProfileActivity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;

public class ProfileGiftsView extends View implements NotificationCenter.NotificationCenterDelegate {

    private static final boolean BUBBLES_SUPPORTED = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU;
    private boolean bubbles = BUBBLES_SUPPORTED;
    private static final float BUBBLE_RADIUS = 21, BUBBLE_GLOW = 10, BUBBLE_GIFT = 26;
    private static final double ORBIT_ELEVATION = Math.toRadians(22);
    private static final float ORBIT_PERSPECTIVE = 0.24f;
    private static final long ORBIT_PERIOD = 26_000;
    private static final float[] ORBIT_ROLL = {-24, 16, -8, 28, -16, 6};
    private static final float[] ORBIT_SIZE = {1.0f, 0.9f, 1.06f, 0.95f, 1.03f, 0.88f};
    private static final float ORBIT_SPEED = (float) (2 * Math.PI / ORBIT_PERIOD);
    private static final float SPIN_FADE = 1700;
    private static final float SPIN_MAX = (float) (2 * Math.PI / 400);
    private static final float ROLL_BY_SPEED = 0.35f, ROLL_EASE = 220;

    private final int currentAccount;
    private final long dialogId;
    private final View avatarContainer;
    private final ProfileActivity.AvatarImageView avatarImage;
    private final Theme.ResourcesProvider resourcesProvider;

    private boolean active = true;
    public void setActive(boolean f) {
        this.active = f;
        if (!f) stopOrbitInteraction();
        syncEmojiObservers();
        invalidate();
    }

    public ProfileGiftsView(Context context, int currentAccount, long dialogId, @NonNull View avatarContainer, ProfileActivity.AvatarImageView avatarImage, Theme.ResourcesProvider resourcesProvider) {
        super(context);

        this.currentAccount = currentAccount;
        this.dialogId = dialogId;

        this.avatarContainer = avatarContainer;
        this.avatarImage = avatarImage;

        this.resourcesProvider = resourcesProvider;
    }

    private View frontLayer;

    /** Select before loading gifts. Older Android versions retain the flat layout. */
    public void setBubbles(boolean enabled) {
        bubbles = BUBBLES_SUPPORTED && enabled;
    }

    /** Front bubbles sit immediately above the avatar, below profile text and controls. */
    public View getFrontLayer() {
        return bubbles ? requireFrontLayer() : null;
    }

    protected final View requireFrontLayer() {
        if (frontLayer == null) {
            frontLayer = new View(getContext()) {
                @Override
                protected void onDraw(@NonNull Canvas canvas) {
                    drawFrontLayer(canvas);
                }
            };
            frontLayer.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        return frontLayer;
    }

    protected void drawFrontLayer(@NonNull Canvas canvas) {
        if (!canDrawGifts()) return;
        final float alpha = getAlpha();
        if (alpha < 1f) {
            canvas.saveLayerAlpha(0, 0, frontLayer.getWidth(), frontLayer.getHeight(), (int) (0xFF * alpha));
        }
        drawBubbles(canvas, true);
        if (alpha < 1f) canvas.restore();
    }

    @Override
    public void invalidate() {
        super.invalidate();
        if (frontLayer != null) frontLayer.invalidate();
    }

    @Override
    public void setAlpha(float alpha) {
        super.setAlpha(alpha);
        if (alpha <= 0f) stopOrbitInteraction();
        syncEmojiObservers();
        if (frontLayer != null) frontLayer.invalidate();
    }

    public float expandProgress, collapseProgress;
    public boolean isOpening;

    public void setExpandProgress(float progress) {
        if (this.expandProgress != progress) {
            this.expandProgress = progress;
            invalidate();
        }
    }

    public void setCollapseProgress(float progress, boolean isOpening) {
        this.isOpening = isOpening;
        float newProgress = Utilities.clamp01((progress - 0.3f) / 0.7f);
        if (this.collapseProgress != newProgress) {
            this.collapseProgress = newProgress;
            invalidate();
        }
    }

    private float actionBarProgress;

    public void setActionBarActionMode(float progress) {
//        if (Theme.isCurrentThemeDark()) {
//            return;
//        }
        actionBarProgress = progress;
        invalidate();
    }


    private float left, right, cy;
    private float expandY, maxExpandY;
    private final AnimatedFloat rightAnimated = new AnimatedFloat(this, 0, 350, CubicBezierInterpolator.EASE_OUT_QUINT);

    public void setBounds(float left, float right, float cy, boolean animated, int maxExpandY) {
        boolean changed = Math.abs(left - this.left) > 0.1f || Math.abs(right - this.right) > 0.1f || Math.abs(cy - this.cy) > 0.1f;
        this.left = left;
        this.right = right;
        if (!animated) {
            this.rightAnimated.set(this.right, true);
        }
        this.cy = cy;
        this.maxExpandY = maxExpandY + cy;
        if (changed) {
            invalidate();
        }
    }

    public void setExpandCoords(float y) {
        if (this.expandY == y) return;
        this.expandY = y;
        invalidate();
    }

    private float progressToInsets = 1f;

    public void setProgressToStoriesInsets(float progressToInsets) {
        if (this.progressToInsets == progressToInsets) {
            return;
        }
        this.progressToInsets = progressToInsets;
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();

        NotificationCenter.getInstance(currentAccount).addWeakObserver(this, NotificationCenter.starUserGiftsLoaded);

        syncEmojiObservers();

        update();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        stopOrbitInteraction();

        NotificationCenter.getInstance(currentAccount).removeObserver(this, NotificationCenter.starUserGiftsLoaded);

        for (Gift gift : gifts) {
            if (gift.emojiDrawable != null) gift.emojiDrawable.removeView(this);
        }
        emojiObserversAttached = false;
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.starUserGiftsLoaded) {
            if ((long) args[0] == dialogId) {
                update();
            }
        }
    }

    public final class Gift {

        public final long id;
        public final TLRPC.Document document;
        public final long documentId;
        public final int color, edgeColor;
        public final String slug;
        private StarsReactionsSheet.Particles particles;

        public int position = -1;

        public Gift(TL_stars.TL_starGiftUnique gift) {
            id = gift.id;
            document = gift.getDocument();
            documentId = document == null ? 0 : document.id;
            final TL_stars.starGiftAttributeBackdrop backdrop = findAttribute(gift.attributes, TL_stars.starGiftAttributeBackdrop.class);
            color = backdrop.center_color | 0xFF000000;
            edgeColor = backdrop.edge_color | 0xFF000000;
            slug = gift.slug;
            initParticles();
        }

        public Gift(TLRPC.TL_emojiStatusCollectible status) {
            id = status.collectible_id;
            document = null;
            documentId = status.document_id;
            color = status.center_color | 0xFF000000;
            edgeColor = status.edge_color | 0xFF000000;
            slug = status.slug;
            initParticles();
        }

        private void initParticles() {
            particles = new StarsReactionsSheet.Particles(StarsReactionsSheet.Particles.TYPE_RADIAL, 6);
            final float gsz = dp(36);
            particles.bounds.set(-gsz / 2.0f, -gsz / 2.0f, gsz / 2.0f, gsz / 2.0f);
        }

        public boolean equals(Gift b) {
            return b != null && b.id == id;
        }

        public RadialGradient gradient;
        public final Matrix gradientMatrix = new Matrix();
        public Paint gradientPaint;
        public Paint bubblePaint;
        public AnimatedEmojiDrawable emojiDrawable;
        public AnimatedFloat animatedFloat;

        public final RectF bounds = new RectF();
        public final ButtonBounce bounce = new ButtonBounce(ProfileGiftsView.this);

        public void copy(Gift b) {
            gradient = b.gradient;
            emojiDrawable = b.emojiDrawable;
            gradientPaint = b.gradientPaint;
            bubblePaint = b.bubblePaint;
            animatedFloat = b.animatedFloat;
            particles = b.particles;
            position = b.position;
        }

        public void draw(
                Canvas canvas,
                float cx, float cy,
                float ascale, float rotate,
                float alpha,
                float gradientAlpha
        ) {
            if (alpha <= 0.0f) return;
            final float gsz = dp(45);
            bounds.set(cx - gsz / 2, cy - gsz / 2, cx + gsz / 2, cy + gsz / 2);
            canvas.save();
            canvas.translate(cx, cy);
            canvas.rotate(rotate);
            final float scale = ascale * bounce.getScale(0.1f);
            canvas.scale(scale, scale);
            particles.process();
            particles.draw(canvas, color, alpha);
            if (gradientPaint != null) {
                gradientPaint.setAlpha((int) (0xFF * alpha * gradientAlpha));
                canvas.drawRect(-gsz / 2.0f, -gsz / 2.0f, gsz / 2.0f, gsz / 2.0f, gradientPaint);
            }
            if (emojiDrawable != null) {
                final int sz = dp(24);
                emojiDrawable.setBounds(-sz / 2, -sz / 2, sz / 2, sz / 2);
                emojiDrawable.setAlpha((int) (0xFF * alpha));
                emojiDrawable.draw(canvas);
            }
            canvas.restore();
        }
        float bubbleX, bubbleY, bubbleScale, bubbleDepth, bubbleAlpha;

        void drawBubble(Canvas canvas) {
            if (bubbleAlpha <= 0f) return;
            final float scale = bubbleScale * bounce.getScale(0.1f);
            final float radius = dp(BUBBLE_RADIUS) * scale;
            bounds.set(bubbleX - radius, bubbleY - radius, bubbleX + radius, bubbleY + radius);
            canvas.save();
            canvas.translate(bubbleX, bubbleY);
            canvas.scale(scale, scale);
            if (bubblePaint != null && canvas.isHardwareAccelerated()) {
                bubblePaint.setAlpha((int) (0xFF * bubbleAlpha));
                canvas.drawCircle(0, 0, dp(BUBBLE_RADIUS) + dp(BUBBLE_GLOW), bubblePaint);
            } else if (gradientPaint != null) {
                gradientPaint.setAlpha((int) (0xFF * bubbleAlpha));
                canvas.drawCircle(0, 0, dp(BUBBLE_RADIUS) + dp(BUBBLE_GLOW), gradientPaint);
            }
            if (LiteMode.isEnabled(LiteMode.FLAG_PARTICLES)) {
                particles.process();
                particles.draw(canvas, Theme.multAlpha(0xFFFFFFFF, 0.9f), bubbleAlpha);
            }
            if (emojiDrawable != null) {
                final int sz = dp(BUBBLE_GIFT);
                emojiDrawable.setBounds(-sz / 2, -sz / 2, sz / 2, sz / 2);
                emojiDrawable.setAlpha((int) (0xFF * bubbleAlpha));
                emojiDrawable.draw(canvas);
            }
            canvas.restore();
        }
    }

    private StarsController.GiftsList list;

    public final ArrayList<Gift> oldGifts = new ArrayList<>();
    public final ArrayList<Gift> gifts = new ArrayList<>();
    public final HashSet<Long> giftIds = new HashSet<>();
    public int maxCount;

    public void update() {
        if (CherrygramAppearanceConfig.INSTANCE.getDisablePremiumStatuses() && !CherrygramAppearanceConfig.INSTANCE.getNewProfileDesign()) return;

        if (!MessagesController.getInstance(currentAccount).config.enableGiftsInProfile.get()) {
            return;
        }

        maxCount = MessagesController.getInstance(currentAccount).config.stargiftsPinnedToTopLimit.get();
        oldGifts.clear();
        oldGifts.addAll(gifts);
        gifts.clear();
        giftIds.clear();

        final TLRPC.EmojiStatus emojiStatus;
        if (dialogId >= 0) {
            final TLRPC.User user = MessagesController.getInstance(currentAccount).getUser(dialogId);
            emojiStatus = user == null ? null : user.emoji_status;
        } else {
            final TLRPC.Chat chat = MessagesController.getInstance(currentAccount).getChat(-dialogId);
            emojiStatus = chat == null ? null : chat.emoji_status;
        }
        if (emojiStatus instanceof TLRPC.TL_emojiStatusCollectible) {
            giftIds.add(((TLRPC.TL_emojiStatusCollectible) emojiStatus).collectible_id);
        }
        list = StarsController.getInstance(currentAccount).getProfileGiftsList(dialogId);
        if (list != null) {
            for (int i = 0; i < list.gifts.size(); i++) {
                final TL_stars.SavedStarGift savedGift = list.gifts.get(i);
                if (!savedGift.unsaved && savedGift.pinned_to_top && savedGift.gift instanceof TL_stars.TL_starGiftUnique) {
                    final Gift gift = new Gift((TL_stars.TL_starGiftUnique) savedGift.gift);
                    if (!giftIds.contains(gift.id)) {
                        gifts.add(gift);
                        giftIds.add(gift.id);
                    }
                }
            }
        }

        boolean changed = false;
        if (gifts.size() != oldGifts.size()) {
            changed = true;
        } else for (int i = 0; i < gifts.size(); i++) {
            if (!gifts.get(i).equals(oldGifts.get(i))) {
                changed = true;
                break;
            }
        }

        for (int i = 0; i < gifts.size(); i++) {
            final Gift g = gifts.get(i);
            Gift oldGift = null;
            for (int j = 0; j < oldGifts.size(); ++j) {
                if (oldGifts.get(j).id == g.id) {
                    oldGift = oldGifts.get(j);
                    break;
                }
            }

            if (oldGift != null) {
                g.copy(oldGift);
            } else {
                g.gradient = new RadialGradient(0, 0, dp(22.5f), new int[]{g.color, Theme.multAlpha(g.color, 0.0f)}, new float[]{0, 1}, Shader.TileMode.CLAMP);
                g.gradientPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                g.gradientPaint.setShader(g.gradient);
                if (bubbles) {
                    g.bubblePaint = GiftBubbleShader.createPaint(g.color, g.edgeColor, dp(BUBBLE_RADIUS), dp(BUBBLE_GLOW));
                }
                if (g.document != null) {
                    g.emojiDrawable = AnimatedEmojiDrawable.make(currentAccount, AnimatedEmojiDrawable.CACHE_TYPE_MESSAGES, g.document);
                } else {
                    g.emojiDrawable = AnimatedEmojiDrawable.make(currentAccount, AnimatedEmojiDrawable.CACHE_TYPE_MESSAGES, g.documentId);
                }
                g.animatedFloat = new AnimatedFloat(this, 0, 320, null);
                g.animatedFloat.force(0.0f);
                if (emojiObserversAttached) {
                    g.emojiDrawable.addView(this);
                }
            }
        }

        List<Integer> positions = new ArrayList<>();
        for (int i = 0; i < maxCount; i++) {
            positions.add(i);
        }

        for (int i = 0; i < oldGifts.size(); i++) {
            final Gift g = oldGifts.get(i);
            Gift newGift = null;
            for (int j = 0; j < gifts.size(); ++j) {
                if (gifts.get(j).id == g.id) {
                    newGift = gifts.get(j);
                    break;
                }
            }
            if (newGift == null) {
                g.emojiDrawable.removeView(this);
                g.emojiDrawable = null;
                g.gradient = null;
            } else {
                positions.remove((Object) g.position);
            }
        }

        if (!positions.isEmpty()) {
            BagRandomizer<Integer> bagRandomizer = new BagRandomizer<>(positions);
            for (int i = 0; i < gifts.size(); ++i) {
                final Gift g = gifts.get(i);
                if (g.position == -1) {
                    g.position = bagRandomizer.next();
                }
            }
        }

        if (changed)
            invalidate();
    }

    private final TimeInterpolator giftCollapseXInterpolator = new DecelerateInterpolator();
    private final TimeInterpolator giftCollapseYInterpolator = new LinearInterpolator();

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        if (!canDrawGifts()) {
            bubblesVisible = false;
            stopOrbitInteraction();
            return;
        }
        if (bubbles) {
            layoutBubbles();
            drawBubbles(canvas, false);
            if (frontLayer != null) frontLayer.invalidate();
            return;
        }
        if (gifts.isEmpty() || expandProgress >= 1.0f || collapseProgress <= 0f) return;

        final float realX = avatarContainer.getX();
        final float realY = avatarContainer.getY();
        final float realW = (avatarContainer.getWidth()) * avatarContainer.getScaleX();
        final float realH = (avatarContainer.getHeight()) * avatarContainer.getScaleY();

        final float sz = dpf2(96);
        final float ax = Math.min(realX, (getWidth() - sz) / 2f);
        final float ay = Math.max(realY, (maxExpandY - sz) / 2f);
        final float aw = Math.max(realW, sz);
        final float ah = Math.max(realH, sz);


        canvas.save();
        canvas.clipRect(0, 0, getWidth(), expandY);

        final float acx = ax + aw / 2.0f;
        final float acy = ay + ah / 2.0f;

        final float realCX = realX + realW / 2.0f;
        final float realCY = realY + realH / 2.0f;

        float expandScale = expandY / maxExpandY;
        float closedAlpha = Utilities.clamp01((expandY - (AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight())) / dp(50));

        for (int i = 0; i < gifts.size(); ++i) {
            final Gift gift = gifts.get(i);
            final float enter = gift.animatedFloat.set(1.0f);
            float scale = lerp(0.5f, 1.0f, enter);
            final float alpha = enter * (1.0f - expandProgress) * (1.0f - actionBarProgress) * (closedAlpha);

            float gx, gy;
            float delayValue;

            switch (gift.position) {
                case 0: // left
                    gx = acx / 2f - (dp(20) * expandScale);
                    gy = acy - dp(13);
                    delayValue = 1.6f;
                    break;
                case 1: // top left
                    gx = acx * 2f / 3f - (dp(6) * expandScale);
                    gy = ay - dp(4);
                    delayValue = 0;
                    break;
                case 2: // bottom left
                    gx = acx * 2f / 3f - (dp(12) * expandScale);
                    gy = ay + ah - dp(16);
                    delayValue = 0.9f;
                    break;
                case 3: // right
                    gx = acx * 1.5f + (dp(20) * expandScale);
                    gy = acy - dp(13);
                    delayValue = 1.6f;
                    break;
                case 4: // top right
                    gx = acx * 4f / 3f + (dp(12) * expandScale);
                    gy = ay - dp(4);
                    delayValue = 0.9f;
                    break;
                default: // bottom right
                    gx = acx * 4f / 3f + (dp(12) * expandScale);
                    gy = ay + ah - dp(16);
                    delayValue = 0;
                    break;
            }

            final float collapseProgressWithEnter;
            if (isOpening || enter >= 1f) {
                collapseProgressWithEnter = collapseProgress;
            } else {
                collapseProgressWithEnter = Math.min(enter, collapseProgress);
            }

            final float delayFraction = 0.2f;
            final float maxDelayFraction = 1.6f * delayFraction;
            final float intervalFraction = 1f - maxDelayFraction;

            float delay = delayValue * delayFraction;
            float collapse = collapseProgressWithEnter >= 1f - delay ? 1f
                    : Utilities.clamp01((collapseProgressWithEnter - maxDelayFraction + delay) / intervalFraction);
            if (collapse < 1f) {
                gx = AndroidUtilities.lerp(realCX, gx, giftCollapseXInterpolator.getInterpolation(collapse));
                gy = AndroidUtilities.lerp(realCY, gy, giftCollapseYInterpolator.getInterpolation(collapse));
                scale = AndroidUtilities.lerp(scale / 2f, scale, collapse);
            }

            gift.draw(canvas, gx, gy, scale, 0, alpha, 1f);
        }

        canvas.restore();
    }

    private final ArrayList<Gift> sortedGifts = new ArrayList<>();
    private float avatarCX, avatarCY, avatarR;
    private boolean bubblesVisible;

    /** One frame's tilted orbit geometry, shared by the back and front layers. */
    private void layoutBubbles() {
        sortedGifts.clear();
        bubblesVisible = !gifts.isEmpty() && expandProgress < 1.0f && collapseProgress > 0f;
        if (!bubblesVisible) {
            stopOrbitInteraction();
            return;
        }
        final float realX = avatarContainer.getX(), realY = avatarContainer.getY();
        final float realW = avatarContainer.getWidth() * avatarContainer.getScaleX();
        final float realH = avatarContainer.getHeight() * avatarContainer.getScaleY();
        final float sz = dpf2(96);
        final float ax = Math.min(realX, (getWidth() - sz) / 2f);
        final float ay = Math.max(realY, (maxExpandY - sz) / 2f);
        final float aw = Math.max(realW, sz), ah = Math.max(realH, sz);
        final float acx = ax + aw / 2f, acy = ay + ah / 2f;
        final float realCX = realX + realW / 2f, realCY = realY + realH / 2f;
        avatarCX = realCX;
        avatarCY = realCY;
        avatarR = realW / 2f;
        final float orbit = Math.max(1f, Math.min(aw / 2f * 2.5f,
                getWidth() / 2f - dp(BUBBLE_RADIUS) * (1f + ORBIT_PERSPECTIVE) - dp(8)));
        final double turn = updateOrbitTurn();
        spinRadius = orbit / (1f - ORBIT_PERSPECTIVE * (float) Math.cos(ORBIT_ELEVATION));
        spinAreaCX = acx;
        spinAreaCY = acy + dp(4);
        spinAreaHalfW = spinAreaHalfH = 0;
        final float closedAlpha = Utilities.clamp01((expandY - (AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight())) / dp(50));
        final int places = Math.max(maxCount, 1);
        for (int i = 0; i < gifts.size(); ++i) {
            final Gift gift = gifts.get(i);
            final int place = Math.max(gift.position, 0);
            final float enter = gift.animatedFloat.set(1.0f);
            final float radius = orbit * ORBIT_SIZE[place % ORBIT_SIZE.length];
            final double angle = turn + 2 * Math.PI * place / places;
            final float u = (float) Math.cos(angle) * radius, v = (float) Math.sin(angle) * radius;
            final float depth = v * (float) Math.cos(ORBIT_ELEVATION) / radius;
            final float perspective = 1f / (1f - ORBIT_PERSPECTIVE * depth);
            final float sx = u * perspective, sy = v * (float) Math.sin(ORBIT_ELEVATION) * perspective;
            final double fullRoll = Math.toRadians(ORBIT_ROLL[place % ORBIT_ROLL.length]);
            final float maxPerspective = 1f / (1f - ORBIT_PERSPECTIVE * (float) Math.cos(ORBIT_ELEVATION));
            final float ea = radius * maxPerspective, eb = radius * (float) Math.sin(ORBIT_ELEVATION) * maxPerspective;
            final float bubble = dp(BUBBLE_RADIUS) * maxPerspective + dp(8);
            final float fullCos = (float) Math.cos(fullRoll), fullSin = (float) Math.sin(fullRoll);
            spinAreaHalfW = Math.max(spinAreaHalfW, (float) Math.hypot(ea * fullCos, eb * fullSin) + bubble);
            spinAreaHalfH = Math.max(spinAreaHalfH, (float) Math.hypot(ea * fullSin, eb * fullCos) + bubble);
            final double roll = fullRoll * rollFactor;
            final float cos = (float) Math.cos(roll), sin = (float) Math.sin(roll);
            float gx = acx + sx * cos - sy * sin;
            float gy = acy + dp(4) + sx * sin + sy * cos;
            float scale = lerp(0.5f, 1.0f, enter) * perspective;
            final float collapseWithEnter = isOpening || enter >= 1f ? collapseProgress : Math.min(enter, collapseProgress);
            final float delay = (place % 3) * 0.8f * 0.2f;
            final float collapse = collapseWithEnter >= 1f - delay ? 1f : Utilities.clamp01((collapseWithEnter - 0.32f + delay) / 0.68f);
            if (collapse < 1f) {
                gx = lerp(realCX, gx, giftCollapseXInterpolator.getInterpolation(collapse));
                gy = lerp(realCY, gy, giftCollapseYInterpolator.getInterpolation(collapse));
                scale = lerp(scale / 2f, scale, collapse);
            }
            gift.bubbleX = gx;
            gift.bubbleY = gy;
            gift.bubbleScale = scale;
            gift.bubbleDepth = depth;
            gift.bubbleAlpha = enter * (1f - expandProgress) * (1f - actionBarProgress) * closedAlpha * lerp(0.75f, 1f, (depth + 1f) / 2f);
            final float hitRadius = dp(BUBBLE_RADIUS) * scale;
            gift.bounds.set(gx - hitRadius, gy - hitRadius, gx + hitRadius, gy + hitRadius);
            sortedGifts.add(gift);
        }
        Collections.sort(sortedGifts, (a, b) -> Float.compare(a.bubbleDepth, b.bubbleDepth));
    }

    private void drawBubbles(Canvas canvas, boolean front) {
        if (!bubblesVisible || !canDrawGifts()) return;
        canvas.save();
        canvas.clipRect(0, 0, getWidth(), expandY);
        for (int i = 0; i < sortedGifts.size(); ++i) {
            final Gift gift = sortedGifts.get(i);
            if ((gift.bubbleDepth >= 0) == front) gift.drawBubble(canvas);
        }
        canvas.restore();
        if (!front && (LiteMode.isEnabled(LiteMode.FLAG_PARTICLES) || spinVelocity != 0 || spinDragging)) {
            postInvalidateOnAnimation();
        }
    }

    public Gift getGiftUnder(float x, float y) {
        if (!canDrawGifts() || expandProgress >= 1f || collapseProgress <= 0f || y > expandY) return null;
        if (bubbles) {
            for (int i = sortedGifts.size() - 1; i >= 0; --i) {
                final Gift gift = sortedGifts.get(i);
                if (gift.bubbleAlpha <= 0f || !gift.bounds.contains(x, y)) continue;
                if (gift.bubbleDepth < 0 && Math.hypot(x - avatarCX, y - avatarCY) < avatarR) continue;
                return gift;
            }
            return null;
        }
        for (int i = 0; i < gifts.size(); ++i) {
            if (gifts.get(i).bounds.contains(x, y)) return gifts.get(i);
        }
        return null;
    }

    private boolean renderingPaused;
    private boolean headerVisible = true;
    private boolean emojiObserversAttached;

    private void syncEmojiObservers() {
        // View callbacks can run during construction, before the lists exist.
        if (gifts == null) return;
        final boolean attach = isEffectivelyVisible();
        if (emojiObserversAttached == attach) return;
        emojiObserversAttached = attach;
        onGiftVisibilityChanged(attach);
        for (Gift gift : gifts) {
            if (gift.emojiDrawable == null) continue;
            if (attach) gift.emojiDrawable.addView(this);
            else gift.emojiDrawable.removeView(this);
        }
    }
    private boolean orbitInitialized;
    private double orbitTurn;
    private long orbitTime;
    private float spinVelocity;
    private float spinRadius = 1f;
    private float spinAreaCX, spinAreaCY, spinAreaHalfW, spinAreaHalfH;
    private boolean spinTracking, spinDragging;
    private boolean consumeCanceledSpinSequence;
    private float spinDownX, spinDownY, spinLastX;
    private long spinLastTime;
    private float dragSpeed;
    private float rollFactor = 1f;
    private VelocityTracker spinTracker;

    public void setRenderingPaused(boolean paused) {
        if (renderingPaused == paused) return;
        renderingPaused = paused;
        if (paused) stopOrbitInteraction();
        syncEmojiObservers();
        invalidate();
    }

    protected void onGiftVisibilityChanged(boolean visible) { }

    protected final boolean isEffectivelyVisible() {
        if (renderingPaused || !headerVisible || !active || !isAttachedToWindow() || !isShown() || getWindowVisibility() != VISIBLE || getAlpha() <= 0f) return false;
        for (android.view.ViewParent parent = getParent(); parent instanceof View; parent = parent.getParent()) {
            if (((View) parent).getAlpha() <= 0f) return false;
        }
        return true;
    }

    private boolean canDrawGifts() {
        return isEffectivelyVisible();
    }

    /** Call when the profile header changes an ancestor's alpha. */
    public void onHeaderVisibilityChanged(boolean visible) {
        if (headerVisible == visible) return;
        headerVisible = visible;
        if (!isEffectivelyVisible()) stopOrbitInteraction();
        syncEmojiObservers();
        invalidate();
    }

    private void stopOrbitInteraction() {
        consumeCanceledSpinSequence |= spinDragging;
        spinTracking = spinDragging = false;
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        spinVelocity = dragSpeed = 0;
        orbitTime = 0;
        if (spinTracker != null) {
            spinTracker.recycle();
            spinTracker = null;
        }
        if (pressedGift != null) {
            pressedGift.bounce.setPressed(false);
            pressedGift = null;
        }
    }

    @Override
    protected void onVisibilityChanged(@NonNull View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE) stopOrbitInteraction();
        syncEmojiObservers();
        if (frontLayer != null) frontLayer.invalidate();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) stopOrbitInteraction();
        syncEmojiObservers();
    }

    /** The time between frames is capped; resuming does not jump through a hidden interval. */
    private double updateOrbitTurn() {
        final boolean moving = LiteMode.isEnabled(LiteMode.FLAG_PARTICLES);
        final long now = AnimationUtils.currentAnimationTimeMillis();
        if (orbitTime == 0) {
            if (!orbitInitialized) {
                orbitTurn = moving ? 2 * Math.PI * (now % ORBIT_PERIOD) / ORBIT_PERIOD : 0;
                orbitInitialized = true;
            }
            orbitTime = now;
            return orbitTurn;
        }
        final long dt = Math.max(0, Math.min(now - orbitTime, 100));
        orbitTime = now;
        if (!spinDragging && dt > 0) {
            if (spinVelocity != 0) {
                final float fade = (float) Math.exp(-dt / SPIN_FADE);
                orbitTurn += spinVelocity * SPIN_FADE * (1f - fade);
                spinVelocity *= fade;
                if (Math.abs(spinVelocity) < ORBIT_SPEED * 0.005f) spinVelocity = 0;
            }
            if (moving) orbitTurn += ORBIT_SPEED * dt;
        }
        orbitTurn %= 2 * Math.PI;
        if (spinDragging && dt > 0 && now - spinLastTime > 40) dragSpeed *= (float) Math.exp(-dt / 80f);
        final float speed = spinDragging ? dragSpeed : (moving ? ORBIT_SPEED : 0f) + spinVelocity;
        final float ratio = Math.abs(speed) / ORBIT_SPEED;
        final float targetRoll = 1f / (1f + ROLL_BY_SPEED * Math.max(0f, ratio - 1f));
        if (dt > 0) rollFactor += (targetRoll - rollFactor) * (1f - (float) Math.exp(-dt / ROLL_EASE));
        if (Math.abs(rollFactor - targetRoll) > 0.001f) postInvalidateOnAnimation();
        else rollFactor = targetRoll;
        return orbitTurn;
    }

    public boolean isInSpinArea(float x, float y) {
        if (!bubbles || !canDrawGifts() || !bubblesVisible || getAlpha() < 1f || expandProgress > 0f || collapseProgress < 1f || y > expandY) return false;
        return Math.abs(x - spinAreaCX) <= spinAreaHalfW && Math.abs(y - spinAreaCY) <= spinAreaHalfH;
    }

    public boolean isSpinning() { return spinDragging; }

    public boolean isConsumingSpinSequence() { return spinDragging || consumeCanceledSpinSequence; }

    /** Root dispatch calls this before avatar/story taps and cancels them when the swipe starts. */
    public boolean onSpinTouchEvent(MotionEvent e, float x, float y) {
        final int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            consumeCanceledSpinSequence = false;
        } else {
            if (!canDrawGifts()) stopOrbitInteraction();
            if (consumeCanceledSpinSequence) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    consumeCanceledSpinSequence = false;
                }
                return true;
            }
        }
        if (!canDrawGifts()) {
            stopOrbitInteraction();
            return false;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                spinDragging = false;
                if (spinTracker != null) {
                    spinTracker.recycle();
                    spinTracker = null;
                }
                spinTracking = isInSpinArea(x, y);
                if (spinTracking) {
                    spinDownX = x;
                    spinDownY = y;
                    spinTracker = VelocityTracker.obtain();
                    spinTracker.addMovement(e);
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                }
                return false;
            case MotionEvent.ACTION_POINTER_DOWN:
                stopOrbitInteraction();
                return consumeCanceledSpinSequence;
            case MotionEvent.ACTION_MOVE:
                if (!spinTracking) return false;
                if (spinTracker != null) spinTracker.addMovement(e);
                if (!spinDragging) {
                    final float dx = x - spinDownX, dy = y - spinDownY;
                    final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                        spinDragging = true;
                        dragSpeed = (LiteMode.isEnabled(LiteMode.FLAG_PARTICLES) ? ORBIT_SPEED : 0f) + spinVelocity;
                        spinVelocity = 0;
                        spinLastX = x;
                        spinLastTime = e.getEventTime();
                        invalidate();
                        return true;
                    } else if (Math.abs(dy) > slop) {
                        stopOrbitInteraction();
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                    }
                    return false;
                }
                final float delta = -(x - spinLastX) / spinRadius;
                orbitTurn += delta;
                final long eventDt = e.getEventTime() - spinLastTime;
                if (eventDt > 0) dragSpeed = lerp(dragSpeed, delta / eventDt, Math.min(1f, eventDt / 60f));
                spinLastX = x;
                spinLastTime = e.getEventTime();
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                final boolean dragging = spinDragging;
                if (dragging) {
                    float speed = 0;
                    if (spinTracker != null && e.getActionMasked() == MotionEvent.ACTION_UP) {
                        spinTracker.addMovement(e);
                        spinTracker.computeCurrentVelocity(1);
                        speed = -spinTracker.getXVelocity() / spinRadius;
                    }
                    final float usual = LiteMode.isEnabled(LiteMode.FLAG_PARTICLES) ? ORBIT_SPEED : 0f;
                    spinVelocity = e.getActionMasked() == MotionEvent.ACTION_CANCEL ? 0 : Utilities.clamp(speed, SPIN_MAX, -SPIN_MAX) - usual;
                    orbitTime = AnimationUtils.currentAnimationTimeMillis();
                    invalidate();
                }
                spinDragging = spinTracking = false;
                if (spinTracker != null) {
                    spinTracker.recycle();
                    spinTracker = null;
                }
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return dragging;
        }
        return spinDragging;
    }

    private Gift pressedGift;

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!active) return false;
        final Gift hit = getGiftUnder(event.getX(), event.getY());
        if (event.getAction() == MotionEvent.ACTION_DOWN) {
            pressedGift = hit;
            if (pressedGift != null) {
                pressedGift.bounce.setPressed(true);
            }
        } else if (event.getAction() == MotionEvent.ACTION_MOVE) {
            if (pressedGift != hit && pressedGift != null) {
                pressedGift.bounce.setPressed(false);
                pressedGift = null;
            }
        } else if (event.getAction() == MotionEvent.ACTION_UP) {
            if (pressedGift != null) {
                onGiftClick(pressedGift);
                pressedGift.bounce.setPressed(false);
                pressedGift = null;
            }
        } else if (event.getAction() == MotionEvent.ACTION_CANCEL) {
            if (pressedGift != null) {
                pressedGift.bounce.setPressed(false);
                pressedGift = null;
            }
        }
        return pressedGift != null;
    }

    public void onGiftClick(Gift gift) {
        Browser.openUrl(getContext(), "https://t.me/nft/" + gift.slug);
    }
}
