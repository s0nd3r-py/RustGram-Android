package org.telegram.ui.Stars;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.AndroidUtilities.dpf2;
import static org.telegram.messenger.AndroidUtilities.lerp;
import static org.telegram.ui.Stars.StarsController.findAttribute;

import android.animation.TimeInterpolator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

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
import java.util.HashSet;

import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;

public class ProfileGiftsView extends View implements NotificationCenter.NotificationCenterDelegate {

    private final int currentAccount;
    private final long dialogId;
    private final View avatarContainer;
    private final ProfileActivity.AvatarImageView avatarImage;
    private final Theme.ResourcesProvider resourcesProvider;

    private static final float BASE_ORBIT_OMEGA_RAD_PER_SEC = 0.30f;
    private static final float ORBIT_TILT_COS = 0.9945f; // cos(-6 deg)
    private static final float ORBIT_TILT_SIN = -0.1045f; // sin(-6 deg)

    private boolean active = true;
    private boolean windowVisible = true;
    private float orbitAngleRad = -0.45f;
    private float orbitVelocity = BASE_ORBIT_OMEGA_RAD_PER_SEC;
    private long lastOrbitFrameMs = 0L;
    private float lastOrbitRx = 1f;
    private final float touchSlop;

    private final Paint bubbleShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bubbleGlassPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bubbleRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int[] sortedOrder = new int[8];
    private float[] giftPosX = new float[8];
    private float[] giftPosY = new float[8];
    private float[] giftDepth = new float[8];
    private float[] giftScale = new float[8];
    private float[] giftAlpha = new float[8];

    public void setActive(boolean f) {
        if (this.active != f) {
            this.active = f;
            if (f) {
                lastOrbitFrameMs = 0L;
                invalidate();
            }
        }
    }

    public ProfileGiftsView(Context context, int currentAccount, long dialogId, @NonNull View avatarContainer, ProfileActivity.AvatarImageView avatarImage, Theme.ResourcesProvider resourcesProvider) {
        super(context);

        this.currentAccount = currentAccount;
        this.dialogId = dialogId;

        this.avatarContainer = avatarContainer;
        this.avatarImage = avatarImage;

        this.resourcesProvider = resourcesProvider;
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        bubbleShadowPaint.setColor(0xFF000000);
        bubbleGlassPaint.setColor(0xFFFFFFFF);
        bubbleRimPaint.setStyle(Paint.Style.STROKE);
        bubbleRimPaint.setStrokeWidth(dpf2(1.05f));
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

        for (Gift gift : gifts) {
            if (gift.emojiDrawable != null) {
                gift.emojiDrawable.addView(this);
            }
        }

        lastOrbitFrameMs = 0L;
        update();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();

        NotificationCenter.getInstance(currentAccount).removeObserver(this, NotificationCenter.starUserGiftsLoaded);

        for (Gift gift : gifts) {
            if (gift.emojiDrawable != null) {
                gift.emojiDrawable.removeView(this);
            }
        }
        lastOrbitFrameMs = 0L;
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        windowVisible = visibility == VISIBLE;
        if (windowVisible && shouldAnimateOrbit()) {
            lastOrbitFrameMs = 0L;
            invalidate();
        }
    }

    private boolean shouldAnimateOrbit() {
        return active && windowVisible && isAttachedToWindow() && !gifts.isEmpty()
                && expandProgress < 0.99f && collapseProgress > 0.01f && getAlpha() > 0.01f;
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
        public final int color;
        public final int edgeColor;
        public final int rimColor;
        public final String slug;
        public final TL_stars.SavedStarGift savedGift;
        public final float bobPhase;
        private StarsReactionsSheet.Particles particles;

        public int position = -1;

        public Gift(TL_stars.SavedStarGift savedStarGift, TL_stars.TL_starGiftUnique gift) {
            this.savedGift = savedStarGift;
            id = gift.id;
            document = gift.getDocument();
            documentId = document == null ? 0 : document.id;
            final TL_stars.starGiftAttributeBackdrop backdrop = findAttribute(gift.attributes, TL_stars.starGiftAttributeBackdrop.class);
            color = backdrop != null ? (backdrop.center_color | 0xFF000000) : 0xFF5A6578;
            edgeColor = backdrop != null ? (backdrop.edge_color | 0xFF000000) : color;
            rimColor = ColorUtils.blendARGB(edgeColor, Color.WHITE, 0.55f);
            slug = gift.slug;
            bobPhase = (float) ((Math.abs(id) % 628L) * 0.01f);
            initParticles();
        }

        public Gift(TLRPC.TL_emojiStatusCollectible status) {
            this.savedGift = null;
            id = status.collectible_id;
            document = null;
            documentId = status.document_id;
            color = status.center_color | 0xFF000000;
            edgeColor = status.edge_color | 0xFF000000;
            rimColor = ColorUtils.blendARGB(edgeColor, Color.WHITE, 0.55f);
            slug = status.slug;
            bobPhase = (float) ((Math.abs(id) % 628L) * 0.01f);
            initParticles();
        }

        private void initParticles() {
            particles = new StarsReactionsSheet.Particles(StarsReactionsSheet.Particles.TYPE_RADIAL, 5);
            final float gsz = dp(38);
            particles.bounds.set(-gsz / 2.0f, -gsz / 2.0f, gsz / 2.0f, gsz / 2.0f);
        }

        public boolean equals(Gift b) {
            return b != null && b.id == id;
        }

        public RadialGradient gradient;
        public final Matrix gradientMatrix = new Matrix();
        public Paint gradientPaint;
        public AnimatedEmojiDrawable emojiDrawable;
        public AnimatedFloat animatedFloat;

        public final RectF bounds = new RectF();
        public final ButtonBounce bounce = new ButtonBounce(ProfileGiftsView.this);

        public void copy(Gift b) {
            gradient = b.gradient;
            emojiDrawable = b.emojiDrawable;
            gradientPaint = b.gradientPaint;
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
            if (alpha <= 0.01f) return;
            final float bubbleR = dpf2(19.0f);
            final float hitR = dpf2(23.0f);
            bounds.set(cx - hitR, cy - hitR, cx + hitR, cy + hitR);

            canvas.save();
            canvas.translate(cx, cy);
            if (rotate != 0f) {
                canvas.rotate(rotate);
            }
            final float scale = ascale * bounce.getScale(0.1f);
            canvas.scale(scale, scale);

            bubbleShadowPaint.setAlpha((int) (42 * alpha));
            canvas.drawCircle(0, dpf2(1.5f), bubbleR + dpf2(1.2f), bubbleShadowPaint);

            if (gradientPaint != null) {
                gradientPaint.setAlpha((int) (0xFF * alpha * gradientAlpha));
                canvas.drawCircle(0, 0, bubbleR, gradientPaint);
            }

            bubbleGlassPaint.setAlpha((int) (36 * alpha));
            canvas.drawCircle(0, -dpf2(0.8f), bubbleR - dpf2(1.0f), bubbleGlassPaint);

            bubbleRimPaint.setColor(rimColor);
            bubbleRimPaint.setAlpha((int) (175 * alpha));
            canvas.drawCircle(0, 0, bubbleR - dpf2(0.5f), bubbleRimPaint);

            if (LiteMode.isEnabled(LiteMode.FLAGS_ANIMATED_EMOJI) && particles != null) {
                particles.process();
                particles.draw(canvas, color, alpha * 0.85f);
            }

            if (emojiDrawable != null) {
                final int sz = dp(23);
                emojiDrawable.setBounds(-sz / 2, -sz / 2, sz / 2, sz / 2);
                emojiDrawable.setAlpha((int) (0xFF * alpha));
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
        if (CherrygramAppearanceConfig.INSTANCE.getDisablePremiumStatuses()) return;

        if (!MessagesController.getInstance(currentAccount).enableGiftsInProfile) {
            return;
        }

        maxCount = MessagesController.getInstance(currentAccount).stargiftsPinnedToTopLimit;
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
                    final Gift gift = new Gift(savedGift, (TL_stars.TL_starGiftUnique) savedGift.gift);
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
                g.gradient = new RadialGradient(
                        0, 0, dp(20),
                        new int[]{
                                Theme.multAlpha(g.color, 0.94f),
                                Theme.multAlpha(g.edgeColor, 0.68f),
                                Theme.multAlpha(g.edgeColor, 0.34f)
                        },
                        new float[]{0f, 0.68f, 1f},
                        Shader.TileMode.CLAMP
                );
                g.gradientPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                g.gradientPaint.setShader(g.gradient);
                if (g.document != null) {
                    g.emojiDrawable = AnimatedEmojiDrawable.make(currentAccount, AnimatedEmojiDrawable.CACHE_TYPE_MESSAGES, g.document);
                } else {
                    g.emojiDrawable = AnimatedEmojiDrawable.make(currentAccount, AnimatedEmojiDrawable.CACHE_TYPE_MESSAGES, g.documentId);
                }
                g.animatedFloat = new AnimatedFloat(this, 0, 320, CubicBezierInterpolator.EASE_OUT_QUINT);
                g.animatedFloat.force(0.0f);
                if (isAttachedToWindow() && g.emojiDrawable != null) {
                    g.emojiDrawable.addView(this);
                }
            }
            g.position = i;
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
            if (newGift == null && g.emojiDrawable != null) {
                g.emojiDrawable.removeView(this);
                g.emojiDrawable = null;
                g.gradient = null;
            }
        }

        if (changed) {
            lastOrbitFrameMs = 0L;
            invalidate();
        }
    }

    private final TimeInterpolator giftCollapseXInterpolator = new DecelerateInterpolator();
    private final TimeInterpolator giftCollapseYInterpolator = new LinearInterpolator();

    private void ensureOrderCapacity(int count) {
        if (sortedOrder.length >= count) {
            return;
        }
        sortedOrder = new int[count];
        giftPosX = new float[count];
        giftPosY = new float[count];
        giftDepth = new float[count];
        giftScale = new float[count];
        giftAlpha = new float[count];
    }

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        final int count = gifts.size();
        if (count == 0 || expandProgress >= 1.0f || collapseProgress <= 0f || getAlpha() <= 0.01f) {
            lastOrbitFrameMs = 0L;
            return;
        }

        final long nowMs = SystemClock.uptimeMillis();
        if (lastOrbitFrameMs > 0L && shouldAnimateOrbit()) {
            final float dt = Math.min(0.048f, Math.max(0f, (nowMs - lastOrbitFrameMs) * 0.001f));
            if (!draggingOrbit && pressedGift == null) {
                orbitAngleRad += orbitVelocity * dt;
                if (orbitAngleRad > Math.PI * 200f || orbitAngleRad < -Math.PI * 200f) {
                    orbitAngleRad = (float) (orbitAngleRad % (Math.PI * 2.0));
                }
                final float decay = (float) Math.exp(-3.6f * dt);
                orbitVelocity = BASE_ORBIT_OMEGA_RAD_PER_SEC + (orbitVelocity - BASE_ORBIT_OMEGA_RAD_PER_SEC) * decay;
            }
        }
        lastOrbitFrameMs = nowMs;

        final float realX = avatarContainer.getX();
        final float realY = avatarContainer.getY();
        final float realW = avatarContainer.getWidth() * avatarContainer.getScaleX();
        final float realH = avatarContainer.getHeight() * avatarContainer.getScaleY();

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

        final float expandScale = maxExpandY > 0f ? Utilities.clamp(expandY / maxExpandY, 1.35f, 0.3f) : 1f;
        final float closedAlpha = Utilities.clamp01((expandY - (AndroidUtilities.statusBarHeight + ActionBar.getCurrentActionBarHeight())) / dp(50));

        final float halfAvatarW = aw * 0.5f;
        final float bubbleMargin = dpf2(22f);
        final float maxSafeRx = Math.max(halfAvatarW + dpf2(36f), getWidth() * 0.5f - bubbleMargin - dp(6));
        final float rx = Math.min(halfAvatarW + dpf2(72f), maxSafeRx) * expandScale;
        lastOrbitRx = Math.max(dpf2(40f), rx);
        final float ry = dpf2(35f) * expandScale;
        final float orbitCy = acy - dpf2(10f);
        final float stepAngle = (float) (Math.PI * 2.0 / count);

        ensureOrderCapacity(count);

        for (int i = 0; i < count; ++i) {
            final Gift gift = gifts.get(i);
            final float enter = gift.animatedFloat.set(1.0f);
            final float theta = orbitAngleRad + i * stepAngle;
            final float cosT = (float) Math.cos(theta);
            final float sinT = (float) Math.sin(theta);

            // depth: 0 on upper back arc, 1 on front lower-side arc
            final float depth = (sinT + 1f) * 0.5f;
            final float ox = rx * cosT;
            final float oy = ry * sinT;
            final float rotatedX = ox * ORBIT_TILT_COS - oy * ORBIT_TILT_SIN;
            final float rotatedY = ox * ORBIT_TILT_SIN + oy * ORBIT_TILT_COS;
            final float floatY = (float) Math.sin(orbitAngleRad * 2.3f + gift.bobPhase) * dpf2(2.0f) * collapseProgress;

            float gx = acx + rotatedX;
            float gy = orbitCy + rotatedY + floatY;
            float scale = lerp(0.55f, 1.0f, enter) * lerp(0.84f, 1.06f, depth);
            final float alpha = enter * (1.0f - expandProgress) * (1.0f - actionBarProgress) * closedAlpha * lerp(0.85f, 1.0f, depth);

            final float collapseProgressWithEnter = (isOpening || enter >= 1f) ? collapseProgress : Math.min(enter, collapseProgress);
            final float delayFraction = 0.16f;
            final float maxDelayFraction = 3f * delayFraction;
            final float intervalFraction = 1f - maxDelayFraction;
            final float delay = (i % 4) * delayFraction;
            final float collapse = collapseProgressWithEnter >= 1f - delay
                    ? 1f
                    : Utilities.clamp01((collapseProgressWithEnter - maxDelayFraction + delay) / intervalFraction);
            if (collapse < 1f) {
                gx = AndroidUtilities.lerp(realCX, gx, giftCollapseXInterpolator.getInterpolation(collapse));
                gy = AndroidUtilities.lerp(realCY, gy, giftCollapseYInterpolator.getInterpolation(collapse));
                scale = AndroidUtilities.lerp(scale * 0.45f, scale, collapse);
            }

            sortedOrder[i] = i;
            giftPosX[i] = gx;
            giftPosY[i] = gy;
            giftDepth[i] = depth;
            giftScale[i] = scale;
            giftAlpha[i] = alpha;
        }

        // Back-to-front insertion sort (count is small, zero allocation)
        for (int i = 1; i < count; ++i) {
            final int key = sortedOrder[i];
            final float keyDepth = giftDepth[key];
            int j = i - 1;
            while (j >= 0 && giftDepth[sortedOrder[j]] > keyDepth) {
                sortedOrder[j + 1] = sortedOrder[j];
                j--;
            }
            sortedOrder[j + 1] = key;
        }

        for (int i = 0; i < count; ++i) {
            final int idx = sortedOrder[i];
            gifts.get(idx).draw(canvas, giftPosX[idx], giftPosY[idx], giftScale[idx], 0f, giftAlpha[idx], 1f);
        }

        canvas.restore();

        if (shouldAnimateOrbit()) {
            postInvalidateOnAnimation();
        }
    }

    public Gift getGiftUnder(float x, float y) {
        for (int i = gifts.size() - 1; i >= 0; --i) {
            final int idx = i < sortedOrder.length ? sortedOrder[i] : i;
            if (idx < gifts.size() && gifts.get(idx).bounds.contains(x, y)) {
                return gifts.get(idx);
            }
        }
        return null;
    }

    private Gift pressedGift;
    private boolean draggingOrbit;
    private float downX, downY, lastDragX;
    private long lastDragTimeMs;

    public boolean isTrackingInteraction() {
        return pressedGift != null || draggingOrbit;
    }

    public boolean handleTouchEvent(MotionEvent event) {
        if (!active || gifts.isEmpty() || expandProgress >= 0.5f || collapseProgress < 0.7f || getAlpha() <= 0.1f) {
            return false;
        }
        return onTouchEvent(event);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!active || gifts.isEmpty() || expandProgress >= 0.5f || collapseProgress < 0.7f) {
            return false;
        }
        final float x = event.getX();
        final float y = event.getY();
        final int action = event.getActionMasked();

        if (action == MotionEvent.ACTION_DOWN) {
            pressedGift = getGiftUnder(x, y);
            draggingOrbit = false;
            if (pressedGift != null) {
                downX = x;
                downY = y;
                lastDragX = x;
                lastDragTimeMs = SystemClock.uptimeMillis();
                pressedGift.bounce.setPressed(true);
                return true;
            }
            return false;
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (pressedGift == null && !draggingOrbit) {
                return false;
            }
            if (!draggingOrbit) {
                final float dx = x - downX;
                final float dy = y - downY;
                if (Math.hypot(dx, dy) > touchSlop) {
                    draggingOrbit = true;
                    if (pressedGift != null) {
                        pressedGift.bounce.setPressed(false);
                        pressedGift = null;
                    }
                    lastDragX = x;
                    lastDragTimeMs = SystemClock.uptimeMillis();
                }
            } else {
                final long now = SystemClock.uptimeMillis();
                final float dt = Math.max(0.008f, Math.min(0.064f, (now - lastDragTimeMs) * 0.001f));
                final float dx = x - lastDragX;
                final float dTheta = (dx / Math.max(dpf2(48f), lastOrbitRx)) * 1.15f;
                orbitAngleRad += dTheta;
                orbitVelocity = Utilities.clamp(dTheta / dt, 4.5f, -4.5f);
                lastDragX = x;
                lastDragTimeMs = now;
                invalidate();
            }
            return true;
        } else if (action == MotionEvent.ACTION_UP) {
            final boolean wasDragging = draggingOrbit;
            final Gift clicked = pressedGift;
            draggingOrbit = false;
            pressedGift = null;
            if (clicked != null) {
                clicked.bounce.setPressed(false);
                if (!wasDragging && getGiftUnder(x, y) == clicked) {
                    onGiftClick(clicked);
                }
                return true;
            }
            return wasDragging;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            final boolean wasTracking = pressedGift != null || draggingOrbit;
            if (pressedGift != null) {
                pressedGift.bounce.setPressed(false);
                pressedGift = null;
            }
            draggingOrbit = false;
            return wasTracking;
        }
        return false;
    }

    public void onGiftClick(Gift gift) {
        if (gift == null) return;
        if (gift.savedGift != null) {
            try {
                new StarGiftSheet(getContext(), currentAccount, dialogId, resourcesProvider)
                        .set(gift.savedGift, list)
                        .show();
                return;
            } catch (Throwable ignored) {}
        }
        if (gift.slug != null && !gift.slug.isEmpty()) {
            Browser.openUrl(getContext(), "https://t.me/nft/" + gift.slug);
        }
    }
}
