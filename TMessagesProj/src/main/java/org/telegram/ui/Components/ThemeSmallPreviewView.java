package org.telegram.ui.Components;

import org.telegram.utils.wallpaper.drawable.MotionBackgroundDrawable;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.animation.AnimationUtils;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.DocumentObject;
import org.telegram.messenger.Emoji;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.ImageReceiver;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.EmojiThemes;
import org.telegram.ui.ActionBar.MessageDrawable;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.ActionBar.theme.ITheme;
import org.telegram.ui.ChatBackgroundDrawable;

import org.telegram.utils.wallpaper.WallpaperMaskLoader;
import me.s0nd3r.rustgram.core.RustThemePreview;
import me.s0nd3r.rustgram.design.ThemeHairline;

import java.lang.ref.WeakReference;
import java.util.List;

public class ThemeSmallPreviewView extends FrameLayout implements NotificationCenter.NotificationCenterDelegate, Theme.Colorable {

    private final static int PATTERN_BITMAP_MAXWIDTH = 120;
    private final static int PATTERN_BITMAP_MAXHEIGHT = 140;

    public final static int TYPE_DEFAULT = 0;
    public final static int TYPE_GRID = 1;
    public final static int TYPE_QR = 2;
    public final static int TYPE_CHANNEL = 3;
    public final static int TYPE_GRID_CHANNEL = 4;

    private final float STROKE_RADIUS = AndroidUtilities.dp(8);
    private final float INNER_RADIUS = AndroidUtilities.dp(6);
    private final float INNER_RECT_SPACE = AndroidUtilities.dp(4);
    private final float BUBBLE_HEIGHT = AndroidUtilities.dp(21);
    private final float BUBBLE_WIDTH = AndroidUtilities.dp(41);

    ThemeDrawable themeDrawable = new ThemeDrawable();
    ThemeDrawable animateOutThemeDrawable;
    private float changeThemeProgress = 1f;
    private long transitionStart;

    Paint outlineBackgroundPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint backgroundFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF rectF = new RectF();
    private final Path clipPath = new Path();
    private final Theme.ResourcesProvider resourcesProvider;

    private ValueAnimator strokeAlphaAnimator;
    private TextPaint noThemeTextPaint;
    private StaticLayout textLayout;
    public ChatThemeBottomSheet.ChatThemeItem chatThemeItem;
    private BackupImageView backupImageView;
    private boolean hasAnimatedEmoji;
    private final int currentAccount;
    Runnable animationCancelRunnable;
    private int currentType;
    int patternColor;
    private float selectionProgress;
    ChatBackgroundDrawable chatBackgroundDrawable;
    boolean attached;

    private final ImageReceiver avatarImageReceiver;
    private AvatarDrawable avatarDrawable;

    public ThemeSmallPreviewView(Context context, int currentAccount, Theme.ResourcesProvider resourcesProvider, int currentType) {
        super(context);
        this.currentType = currentType;
        this.currentAccount = currentAccount;
        this.resourcesProvider = resourcesProvider;
        this.avatarImageReceiver = new ImageReceiver(this);
        this.avatarImageReceiver.setRoundRadius(AndroidUtilities.dp(8));
        ThemeBind.backgroundColor(this, Theme.key_dialogBackgroundGray, resourcesProvider);
        backupImageView = new BackupImageView(context);
        backupImageView.getImageReceiver().setCrossfadeWithOldImage(true);
        backupImageView.getImageReceiver().setAllowStartLottieAnimation(false);
        backupImageView.getImageReceiver().setAutoRepeat(0);
        if (currentType == TYPE_DEFAULT || currentType == TYPE_CHANNEL || currentType == TYPE_QR) {
            addView(backupImageView, LayoutHelper.createFrame(34, 34, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM, 0, 0, 0, 10));
        } else {
            addView(backupImageView, LayoutHelper.createFrame(36, 36, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM, 0, 0, 0, 12));
        }

        outlineBackgroundPaint.setStrokeWidth(1f);
        outlineBackgroundPaint.setStyle(Paint.Style.STROKE);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (currentType == TYPE_GRID || currentType == TYPE_GRID_CHANNEL) {
            int width = MeasureSpec.getSize(widthMeasureSpec);
            int height = (int) (width * 1.2f);
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        } else {
            int width = AndroidUtilities.dp(currentType == TYPE_DEFAULT ? 77 : 83);
            int height = MeasureSpec.getSize(heightMeasureSpec);
            if (height == 0) {
                height = (int) (width * 1.35f);
            }
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        }

        backupImageView.setPivotY(backupImageView.getMeasuredHeight());
        backupImageView.setPivotX(backupImageView.getMeasuredWidth() / 2f);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w == oldw && h == oldh) {
            return;
        }
        rectF.set(INNER_RECT_SPACE, INNER_RECT_SPACE, w - INNER_RECT_SPACE, h - INNER_RECT_SPACE);
        clipPath.reset();
        clipPath.addRoundRect(rectF, INNER_RADIUS, INNER_RADIUS, Path.Direction.CW);
    }

    MessageDrawable messageDrawableOut = new MessageDrawable(MessageDrawable.TYPE_TEXT, true, false);
    MessageDrawable messageDrawableIn = new MessageDrawable(MessageDrawable.TYPE_TEXT, false, false);

    @Override
    protected void dispatchDraw(Canvas canvas) {
        if (chatThemeItem == null) {
            super.dispatchDraw(canvas);
            return;
        }
        if (chatBackgroundDrawable != null) {
            canvas.save();
            canvas.clipPath(clipPath);
            chatBackgroundDrawable.setBounds(0, 0, getMeasuredWidth(), getMeasuredHeight());
            chatBackgroundDrawable.draw(canvas);
            canvas.restore();
        }
        if (changeThemeProgress < 1f) {
            changeThemeProgress = Math.min(1f, (AnimationUtils.currentAnimationTimeMillis() - transitionStart) / 150f);
            if (changeThemeProgress < 1f) postInvalidateOnAnimation();
            else animateOutThemeDrawable = null;
        }
        if (changeThemeProgress != 1 && animateOutThemeDrawable != null) {
            animateOutThemeDrawable.drawBackground(canvas, 1f);
        }
        if (changeThemeProgress != 0) {
            themeDrawable.drawBackground(canvas, changeThemeProgress);
        }
        if (changeThemeProgress != 1 && animateOutThemeDrawable != null) {
            animateOutThemeDrawable.draw(canvas, 1f);
        }
        if (changeThemeProgress != 0) {
            themeDrawable.draw(canvas, changeThemeProgress);
        }
        super.dispatchDraw(canvas);
    }

    public TLRPC.WallPaper fallbackWallpaper;
    public void setFallbackWallpaper(TLRPC.WallPaper wallPaper) {
        if (fallbackWallpaper != wallPaper) {
            this.fallbackWallpaper = wallPaper;
            if (chatThemeItem != null && (chatThemeItem.chatTheme == null || chatThemeItem.chatTheme.wallpaper == null)) {
                ChatThemeBottomSheet.ChatThemeItem item = chatThemeItem;
                chatThemeItem = null;
                setItem(item, false);
            }
        }
    }

    private long themeUserByUserId;

    public int lastThemeIndex;
    public void setItem(ChatThemeBottomSheet.ChatThemeItem item, boolean animated) {
        setItem(item, 0, animated);
    }

    public void setItem(ChatThemeBottomSheet.ChatThemeItem item, long parentDialogId, boolean animated) {
        boolean itemChanged = chatThemeItem != item;
        boolean darkModeChanged = lastThemeIndex != item.themeIndex;
        lastThemeIndex = item.themeIndex;
        this.chatThemeItem = item;
        hasAnimatedEmoji = false;
        final TLRPC.Document document = item.chatTheme.getEmojiAnimatedSticker();

        themeUserByUserId = item.chatTheme.getBusyByUserId();
        if (parentDialogId == themeUserByUserId) {
            themeUserByUserId = 0;
        }
        if (themeUserByUserId != 0) {
            if (avatarDrawable == null) {
                avatarDrawable = new AvatarDrawable();
            }
            TLObject infoObject = MessagesController.getInstance(currentAccount).getUserOrChat(themeUserByUserId);
            avatarDrawable.setInfo(currentAccount, infoObject);
            avatarImageReceiver.setForUserOrChat(infoObject, avatarDrawable);
        } else {
            avatarImageReceiver.clearImage();
        }

        if (itemChanged) {
            if (animationCancelRunnable != null) {
                AndroidUtilities.cancelRunOnUIThread(animationCancelRunnable);
                animationCancelRunnable = null;
            }
            backupImageView.animate().cancel();
            backupImageView.setScaleX(1f);
            backupImageView.setScaleY(1f);
        }
        if (itemChanged) {
            Drawable thumb = null;
            if (document != null) {
                thumb = DocumentObject.getSvgThumb(document, Theme.key_emptyListPlaceholder, 0.2f);
            }
            if (thumb == null) {
                Emoji.preloadEmoji(item.chatTheme.getEmoticon());
                thumb = Emoji.getEmojiDrawable(item.chatTheme.getEmoticon());
            }
            backupImageView.setImage(ImageLocation.getForDocument(document), "50_50", thumb, null);
            TLRPC.WallPaper wallPaper = item.chatTheme.wallpaper;
            if (wallPaper == null) {
                wallPaper = fallbackWallpaper;
            }
            if (wallPaper != null) {
                if (attached && chatBackgroundDrawable != null) {
                    chatBackgroundDrawable.onDetachedFromWindow(ThemeSmallPreviewView.this);
                }
                chatBackgroundDrawable = new ChatBackgroundDrawable(wallPaper, false, true);
                chatBackgroundDrawable.setParent(this);
                if (attached) {
                    chatBackgroundDrawable.onAttachedToWindow(ThemeSmallPreviewView.this);
                }
            } else {
                if (attached && chatBackgroundDrawable != null) {
                    chatBackgroundDrawable.onDetachedFromWindow(ThemeSmallPreviewView.this);
                }
                chatBackgroundDrawable = null;
            }
        }
        backupImageView.setVisibility(item.chatTheme.isAnyStub() && fallbackWallpaper != null ? View.GONE : View.VISIBLE);

        if (itemChanged || darkModeChanged) {
            if (animated) {
                changeThemeProgress = 0f;
                transitionStart = AnimationUtils.currentAnimationTimeMillis();
                animateOutThemeDrawable = themeDrawable;
                themeDrawable = new ThemeDrawable();
                invalidate();
            } else {
                changeThemeProgress = 1f;
                animateOutThemeDrawable = null;
            }
            updatePreviewBackground(themeDrawable);
            final int boundIndex = lastThemeIndex;
            final long themeId = item.chatTheme.getThemeId(boundIndex);
            if (themeId != 0) {
                TLRPC.WallPaper wallPaper = item.chatTheme.getWallpaper(lastThemeIndex);
                if (wallPaper != null) {
                    final int intensity = wallPaper.settings == null ? 100 : wallPaper.settings.intensity;
                    item.chatTheme.loadWallpaperThumb(lastThemeIndex, result -> {
                        if (chatThemeItem == item && lastThemeIndex == boundIndex && result != null && result.first == themeId) {
                            if (item.previewDrawable instanceof MotionBackgroundDrawable) {
                                MotionBackgroundDrawable motionBackgroundDrawable = (MotionBackgroundDrawable) item.previewDrawable;
                                motionBackgroundDrawable.setPatternBitmap(intensity, prescaleBitmap(result.second), true);
                                motionBackgroundDrawable.setPatternColorFilter(patternColor);
                            }
                            invalidate();
                        }
                    });
                }
            } else {
                Theme.ThemeInfo themeInfo = item.chatTheme.getThemeInfo(lastThemeIndex);
                Theme.ThemeAccent accent = null;

                if (themeInfo != null && themeInfo.themeAccentsMap != null) {
                    accent = themeInfo.themeAccentsMap.get(item.chatTheme.getAccentId(lastThemeIndex));
                }

                if (accent != null && item.previewDrawable instanceof MotionBackgroundDrawable) {
                    TLRPC.WallPaper wallpaper = accent.info != null && !accent.info.settings.isEmpty()
                            ? accent.info.settings.get(0).wallpaper : accent.pattern;
                    int intensity = wallpaper != null && wallpaper.settings != null
                            ? wallpaper.settings.intensity : Math.round(accent.patternIntensity * 100f);
                    if (intensity != 0) {
                        loadPattern((MotionBackgroundDrawable) item.previewDrawable, accent.patternSlug, wallpaper, intensity);
                    }
                }
            }
        }

        if (!animated) {
            backupImageView.animate().cancel();
            backupImageView.setScaleX(1f);
            backupImageView.setScaleY(1f);
            AndroidUtilities.cancelRunOnUIThread(animationCancelRunnable);
            if (backupImageView.getImageReceiver().getLottieAnimation() != null) {
                backupImageView.getImageReceiver().getLottieAnimation().stop();
                backupImageView.getImageReceiver().getLottieAnimation().setCurrentFrame(0, false);
            }
        }

        if (chatThemeItem.chatTheme == null || chatThemeItem.chatTheme.isAnyStub()) {
            setContentDescription(LocaleController.getString(R.string.ChatNoTheme));
        } else {
            setContentDescription(chatThemeItem.chatTheme.getEmoticonOrSlug());
        }
    }

    boolean isSelected;

    public void setSelected(boolean selected, boolean animated) {
        if (!animated) {
            if (strokeAlphaAnimator != null) {
                strokeAlphaAnimator.cancel();
            }
            isSelected = selected;
            selectionProgress = selected ? 1f : 0;
            invalidate();
            return;
        }
        if (isSelected != selected) {
            float currentProgress = selectionProgress;
            if (strokeAlphaAnimator != null) {
                strokeAlphaAnimator.cancel();
            }
            strokeAlphaAnimator = ValueAnimator.ofFloat(currentProgress, selected ? 1f : 0);
            strokeAlphaAnimator.addUpdateListener(valueAnimator -> {
                selectionProgress = (float) valueAnimator.getAnimatedValue();
                invalidate();
            });
            strokeAlphaAnimator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    if (strokeAlphaAnimator != animation) return;
                    strokeAlphaAnimator = null;
                    selectionProgress = selected ? 1f : 0;
                    invalidate();
                }
            });
            strokeAlphaAnimator.setDuration(250);
            strokeAlphaAnimator.start();
        }
        isSelected = selected;
    }

    private Bitmap prescaleBitmap(Bitmap bitmap) {
        if (bitmap == null) {
            return null;
        }
        if (bitmap.getWidth() <= 0 || bitmap.getHeight() <= 0) return bitmap;
        float scale = Math.max(AndroidUtilities.dp(PATTERN_BITMAP_MAXWIDTH) / (float) bitmap.getWidth(),
                AndroidUtilities.dp(PATTERN_BITMAP_MAXHEIGHT) / (float) bitmap.getHeight());
        if (scale >= .9875f) return bitmap;
        int w = (int) (bitmap.getWidth() * scale);
        int h = (int) (bitmap.getHeight() * scale);
        if (h <= 0 || w <= 0) {
            return bitmap;
        }
        return Bitmap.createScaledBitmap(bitmap, w, h, true);
    }

    @Override
    public void updateColors() {
        try {
            backgroundFillPaint.setColor(getThemedColor(Theme.key_dialogBackgroundGray));
            if (noThemeTextPaint != null) {
                noThemeTextPaint.setColor(getThemedColor(Theme.key_chat_emojiPanelTrendingDescription));
            }
            invalidate();
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    @Override
    public void setBackgroundColor(int color) {
        backgroundFillPaint.setColor(getThemedColor(Theme.key_dialogBackgroundGray));
        if (noThemeTextPaint != null) {
            noThemeTextPaint.setColor(getThemedColor(Theme.key_chat_emojiPanelTrendingDescription));
        }
        invalidate();
    }

    private void fillOutBubblePaint(Paint paint, List<Integer> messageColors) {
        if (messageColors != null && messageColors.size() > 1) {
            int[] colors = new int[messageColors.size()];
            for (int i = 0; i != messageColors.size(); ++i) {
                colors[i] = messageColors.get(i) | 0xFF000000;
            }
            float top = INNER_RECT_SPACE + AndroidUtilities.dp(8);
            paint.setShader(new LinearGradient(0f, top, 0f, top + BUBBLE_HEIGHT, colors, null, Shader.TileMode.CLAMP));
        } else {
            paint.setShader(null);
        }
    }

    public void updatePreviewBackground(ThemeDrawable themeDrawable) {
        if (chatThemeItem == null || chatThemeItem.chatTheme == null) {
            return;
        }
        final ChatThemeBottomSheet.ChatThemeItem bound = chatThemeItem;
        final int index = bound.themeIndex;
        final EmojiThemes.ThemeItem themeItem = bound.chatTheme.getThemeItem(index);
        final Theme.ThemeInfo info = themeItem.themeInfo;
        final boolean fromFile = info != null && info.pathToFile != null && themeItem.getThemeId() == 0;
        if (fromFile && !info.previewParsed) {
            final WeakReference<ThemeSmallPreviewView> owner = new WeakReference<>(this);
            RustThemePreview.load(info, () -> {
                ThemeSmallPreviewView view = owner.get();
                if (view != null && view.chatThemeItem == bound && view.lastThemeIndex == index && info.previewParsed) {
                    view.updatePreviewBackground(view.themeDrawable);
                }
            });
        }
        final boolean parsed = fromFile && info.previewParsed;
        int color = parsed ? info.getPreviewInColor() : themeItem.inBubbleColor;
        if (themeUserByUserId != 0) {
            color = themeItem.patternBgColor;
        }
        themeDrawable.inBubblePaint.setColor(color);
        themeDrawable.outBubblePaintSecond.setShader(null);
        themeDrawable.outBubblePaintSecond.setColor(parsed ? info.getPreviewOutColor() : themeItem.outBubbleColor);

        int strokeColor = chatThemeItem.chatTheme.isAnyStub()
                ? getThemedColor(Theme.key_featuredStickers_addButton)
                : themeItem.outLineColor;
        int strokeAlpha = themeDrawable.strokePaint.getAlpha();
        themeDrawable.strokePaint.setColor(strokeColor);
        themeDrawable.strokePaint.setAlpha(strokeAlpha);


        final ITheme iTheme = chatThemeItem.chatTheme.getITheme(chatThemeItem.themeIndex);

        if (iTheme != null && iTheme.getThemeId() != 0) {
            int settingsIndex = chatThemeItem.chatTheme.getSettingsIndex(chatThemeItem.themeIndex);
            TLRPC.ThemeSettings themeSettings = settingsIndex >= 0 ? iTheme.getThemeSettings(settingsIndex) : null;
            if (themeSettings != null) {
                fillOutBubblePaint(themeDrawable.outBubblePaintSecond, themeSettings.message_colors);
            }
            getPreviewDrawable(themeSettings, themeItem);
        } else {
            getPreviewDrawable(themeItem, parsed);
            if (parsed && (info.pathToWallpaper != null || info.previewWallpaperOffset > 0)) {
                final WeakReference<ThemeSmallPreviewView> owner = new WeakReference<>(this);
                RustThemePreview.thumbnail(info, bitmap -> {
                    ThemeSmallPreviewView view = owner.get();
                    if (bitmap == null || view == null || view.chatThemeItem != bound || view.lastThemeIndex != index) return;
                    BitmapDrawable wallpaper = new BitmapDrawable(view.getResources(), bitmap);
                    wallpaper.setFilterBitmap(true);
                    view.themeDrawable.previewDrawable = bound.previewDrawable = wallpaper;
                    view.themeDrawable.setBackdrop(bitmap.getPixel(bitmap.getWidth() / 2, bitmap.getHeight() * 3 / 4), 0, 0, 0);
                    view.invalidate();
                });
            }
        }
        themeDrawable.inAlpha = themeDrawable.inBubblePaint.getAlpha();
        themeDrawable.outAlpha = themeDrawable.outBubblePaintSecond.getAlpha();
        themeDrawable.previewDrawable = chatThemeItem.previewDrawable;
        invalidate();
    }

    private void loadPattern(MotionBackgroundDrawable motion, String slug, TLRPC.WallPaper wallpaper, int intensity) {
        final WeakReference<ThemeSmallPreviewView> owner = new WeakReference<>(this);
        WallpaperMaskLoader.loadPreview(currentAccount, slug, wallpaper, holder -> {
            ThemeSmallPreviewView view = owner.get();
            if (holder == null || view == null || view.themeDrawable.previewDrawable != motion) return;
            motion.setPatternBitmap(intensity, holder.bitmap);
            motion.setPatternColorFilter(motion.getPatternColor());
            view.invalidate();
        });
    }

    private void getPreviewDrawable(TLRPC.ThemeSettings settings, EmojiThemes.ThemeItem item) {
        TLRPC.WallPaperSettings wallpaper = settings == null || settings.wallpaper == null ? null : settings.wallpaper.settings;
        if (wallpaper == null) {
            getPreviewDrawable(item, false);
            return;
        }
        int base = wallpaper.background_color | 0xff000000;
        int first = wallpaper.second_background_color != 0 ? wallpaper.second_background_color | 0xff000000 : 0;
        int second = wallpaper.third_background_color != 0 ? wallpaper.third_background_color | 0xff000000 : 0;
        int third = wallpaper.fourth_background_color != 0 ? wallpaper.fourth_background_color | 0xff000000 : 0;
        themeDrawable.setBackdrop(base, first, second, third);
        MotionBackgroundDrawable motion = new MotionBackgroundDrawable(base, first, second, third, wallpaper.rotation, true);
        patternColor = motion.getPatternColor();
        chatThemeItem.previewDrawable = motion;
    }

    private void getPreviewDrawable(EmojiThemes.ThemeItem item, boolean parsed) {
        final Theme.ThemeInfo info = item.themeInfo;
        final int color1 = parsed ? info.getPreviewBackgroundColor() : item.patternBgColor;
        final int color2 = parsed ? info.previewBackgroundGradientColor1 : item.patternBgGradientColor1;
        final int color3 = parsed ? info.previewBackgroundGradientColor2 : item.patternBgGradientColor2;
        final int color4 = parsed ? info.previewBackgroundGradientColor3 : item.patternBgGradientColor3;
        final int rotation = parsed ? info.previewBackgroundGradientRotation : item.patternBgRotation;
        final boolean pattern = parsed && info.patternBgColor != 0 && !TextUtils.isEmpty(info.slug);
        themeDrawable.setBackdrop(color1, color2, color3, color4);
        Drawable drawable = null;
        if (pattern || color3 != 0 || (color1 != 0 && info != null && info.getAccent(false) != null)) {
            MotionBackgroundDrawable motion = new MotionBackgroundDrawable(color1, color2, color3, color4, rotation, true);
            patternColor = motion.getPatternColor();
            drawable = motion;
            if (pattern && info.patternIntensity != 0) {
                loadPattern(motion, info.slug, null, info.patternIntensity);
            }
        } else if (color1 != 0 && color2 != 0) {
            drawable = new GradientDrawable(BackgroundGradientDrawable.getGradientOrientation(rotation), new int[] {color1, color2});
        } else if (color1 != 0) {
            drawable = new ColorDrawable(color1);
        } else if (!chatThemeItem.chatTheme.isAnyStub()) {
            MotionBackgroundDrawable motion = new MotionBackgroundDrawable(0xffdbddbb, 0xff6ba587, 0xffd5d88d, 0xff88b884, true);
            themeDrawable.setBackdrop(0xffdbddbb, 0xff6ba587, 0xffd5d88d, 0xff88b884);
            drawable = motion;
            loadPattern(motion, null, null, 34);
        }
        chatThemeItem.previewDrawable = drawable;
    }

    private StaticLayout getNoThemeStaticLayout() {
        if (textLayout != null) {
            return textLayout;
        }
        noThemeTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG + TextPaint.SUBPIXEL_TEXT_FLAG);
        noThemeTextPaint.setColor(getThemedColor(Theme.key_chat_emojiPanelTrendingDescription));
        noThemeTextPaint.setTextSize(AndroidUtilities.dp(noThemeStringTextSize()));
        noThemeTextPaint.setTypeface(AndroidUtilities.bold());
        int width = AndroidUtilities.dp(52);
        if (currentType == TYPE_CHANNEL || currentType == TYPE_GRID_CHANNEL) {
            width = AndroidUtilities.dp(77);
        }
        textLayout = StaticLayoutEx.createStaticLayout2(
                noThemeString(),
                noThemeTextPaint,
                width,
                Layout.Alignment.ALIGN_CENTER,
                1f, 0f, true,
                TextUtils.TruncateAt.END,
                width,
                3
        );
        return textLayout;
    }

    protected int noThemeStringTextSize() {
        return 14;
    }

    protected String noThemeString() {
        return LocaleController.getString(R.string.ChatNoTheme);
    }

    private int getThemedColor(int key) {
        return Theme.getColor(key, resourcesProvider);
    }


    public void playEmojiAnimation() {
        if (backupImageView.getImageReceiver().getLottieAnimation() != null) {
            AndroidUtilities.cancelRunOnUIThread(animationCancelRunnable);
            backupImageView.setVisibility(View.VISIBLE);
            if (!backupImageView.getImageReceiver().getLottieAnimation().isRunning) {
                backupImageView.getImageReceiver().getLottieAnimation().setCurrentFrame(0, true);
                backupImageView.getImageReceiver().getLottieAnimation().start();
            }
            backupImageView.animate().scaleX(2f).scaleY(2f).setDuration(300).setInterpolator(AndroidUtilities.overshootInterpolator).start();

            AndroidUtilities.runOnUIThread(animationCancelRunnable = () -> {
                animationCancelRunnable = null;
                backupImageView.animate().scaleX(1f).scaleY(1f).setDuration(150).setInterpolator(CubicBezierInterpolator.DEFAULT).start();
            }, 2500);
        }
    }

    public void cancelAnimation() {
        if (animationCancelRunnable != null) {
            AndroidUtilities.cancelRunOnUIThread(animationCancelRunnable);
            animationCancelRunnable.run();
        }
    }

    private class ThemeDrawable {

        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint outBubblePaintSecond = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint inBubblePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Drawable previewDrawable;
        Drawable rotateDrawable;

        int inAlpha = 255, outAlpha = 255;
        private int inLine, outLine, frame;

        void setBackdrop(int base, int first, int second, int third) {
            frame = ThemeHairline.onWallpaper(getThemedColor(Theme.key_windowBackgroundWhite), base, first, second, third);
            inLine = ThemeHairline.onWallpaper(inBubblePaint.getColor(), base, first, second, third);
            outLine = ThemeHairline.onWallpaper(outBubblePaintSecond.getColor(), base, first, second, third);
        }

        private void drawBubble(Canvas canvas, MessageDrawable shape, Paint fill, int border, float alpha) {
            if (shape != null) shape.draw(canvas, fill);
            else canvas.drawRoundRect(rectF, rectF.height() * .5f, rectF.height() * .5f, fill);
            if (border == 0) return;
            outlineBackgroundPaint.setColor(border);
            outlineBackgroundPaint.setAlpha(Math.round(Color.alpha(border) * alpha));
            if (shape != null) shape.draw(canvas, outlineBackgroundPaint);
            else canvas.drawRoundRect(rectF, rectF.height() * .5f, rectF.height() * .5f, outlineBackgroundPaint);
        }

        ThemeDrawable() {
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(AndroidUtilities.dp(2));
        }

        public void drawBackground(Canvas canvas, float alpha) {
            if (previewDrawable != null) {
                canvas.save();
                canvas.clipPath(clipPath);
                if (previewDrawable instanceof BitmapDrawable) {
                    int drawableW = previewDrawable.getIntrinsicWidth();
                    int drawableH = previewDrawable.getIntrinsicHeight();
                    if (drawableW / (float) drawableH >  getWidth() / (float) getHeight()) {
                        int w = Math.round(getHeight() * (float) drawableW / drawableH);
                        int padding = (getWidth() - w) / 2;
                        previewDrawable.setBounds(padding, 0, padding + w , getHeight());
                    } else {
                        int h = Math.round(getWidth() * (float) drawableH / drawableW);
                        int padding = (getHeight() - h) / 2;
                        previewDrawable.setBounds(0, padding, getWidth(), padding + h);
                    }
                } else {
                    previewDrawable.setBounds(0, 0, getWidth(), getHeight());
                }
                previewDrawable.setAlpha((int) (255 * alpha));
                previewDrawable.draw(canvas);
                if (frame != 0) {
                    outlineBackgroundPaint.setColor(frame);
                    outlineBackgroundPaint.setAlpha(Math.round(Color.alpha(frame) * alpha));
                    float padding = INNER_RECT_SPACE + .5f;
                    AndroidUtilities.rectTmp.set(padding, padding, getWidth() - padding, getHeight() - padding);
                    canvas.drawRoundRect(AndroidUtilities.rectTmp, INNER_RADIUS, INNER_RADIUS, outlineBackgroundPaint);
                }
                canvas.restore();
            } else if (!(chatThemeItem != null && chatThemeItem.chatTheme != null && chatThemeItem.chatTheme.isAnyStub() && chatBackgroundDrawable != null)) {
                canvas.drawRoundRect(rectF, INNER_RADIUS, INNER_RADIUS, backgroundFillPaint);
            }
        }

        public void draw(Canvas canvas, float alpha) {
            if (isSelected || strokeAlphaAnimator != null) {
                EmojiThemes.ThemeItem themeItem = chatThemeItem.chatTheme.getThemeItem(chatThemeItem.themeIndex);
                int strokeColor = chatThemeItem.chatTheme.isAnyStub()
                        ? getThemedColor(Theme.key_featuredStickers_addButton)
                        : themeItem.outLineColor;
                strokePaint.setColor(strokeColor);
                strokePaint.setAlpha((int) (selectionProgress * alpha * 255));
                float rectSpace = strokePaint.getStrokeWidth() * 0.5f + AndroidUtilities.dp(4) * (1f - selectionProgress);
                rectF.set(rectSpace, rectSpace, getWidth() - rectSpace, getHeight() - rectSpace);
                canvas.drawRoundRect(rectF, STROKE_RADIUS, STROKE_RADIUS, strokePaint);
            }
            outBubblePaintSecond.setAlpha(Math.round(outAlpha * alpha));
            inBubblePaint.setAlpha(Math.round(inAlpha * alpha));
            rectF.set(INNER_RECT_SPACE, INNER_RECT_SPACE, getWidth() - INNER_RECT_SPACE, getHeight() - INNER_RECT_SPACE);

            if (chatThemeItem.chatTheme == null || (chatThemeItem.chatTheme.isAnyStub() && chatThemeItem.chatTheme.wallpaper == null)) {
                if (fallbackWallpaper == null) {
                    canvas.drawRoundRect(rectF, INNER_RADIUS, INNER_RADIUS, backgroundFillPaint);
                    canvas.save();
                    StaticLayout textLayout = getNoThemeStaticLayout();
                    canvas.translate((getWidth() - textLayout.getWidth()) * 0.5f, AndroidUtilities.dp(18));
                    textLayout.draw(canvas);
                    canvas.restore();
                }
            } else if (currentType != TYPE_GRID_CHANNEL) {
                if (currentType == TYPE_QR) {
                    if (chatThemeItem.icon != null) {
                        float left = (getWidth() - chatThemeItem.icon.getWidth()) * 0.5f;
                        canvas.drawBitmap(chatThemeItem.icon, left, AndroidUtilities.dp(21), null);
                    }
                } else {
                    float bubbleTop = INNER_RECT_SPACE + AndroidUtilities.dp(8);
                    float bubbleLeft = INNER_RECT_SPACE + AndroidUtilities.dp(currentType == TYPE_CHANNEL ? 5 : 22);
                    if (currentType == TYPE_DEFAULT || currentType == TYPE_CHANNEL) {
                        rectF.set(bubbleLeft, bubbleTop, bubbleLeft + BUBBLE_WIDTH * (currentType == TYPE_CHANNEL ? 1.2f : 1f), bubbleTop + BUBBLE_HEIGHT);
                    } else {
                        bubbleTop = getMeasuredHeight() * 0.12f;
                        bubbleLeft = getMeasuredWidth() - getMeasuredWidth() * 0.65f;
                        float bubbleRight = getMeasuredWidth() - getMeasuredWidth() * 0.1f;
                        float bubbleBottom = getMeasuredHeight() * 0.32f;
                        rectF.set(bubbleLeft, bubbleTop, bubbleRight, bubbleBottom);
                    }

                    Paint paint = currentType == TYPE_CHANNEL ? inBubblePaint : outBubblePaintSecond;
                    if (currentType == TYPE_DEFAULT || currentType == TYPE_CHANNEL) {
                        drawBubble(canvas, null, paint, currentType == TYPE_CHANNEL ? inLine : outLine, alpha);
                    } else {
                        messageDrawableOut.setBounds((int) rectF.left, (int) rectF.top - AndroidUtilities.dp(2), (int) rectF.right + AndroidUtilities.dp(4), (int) rectF.bottom + AndroidUtilities.dp(2));
                        messageDrawableOut.setRoundRadius((int) (rectF.height() * 0.5f));
                        drawBubble(canvas, messageDrawableOut, paint, outLine, alpha);
                    }

                    if (currentType == TYPE_DEFAULT || currentType == TYPE_CHANNEL) {
                        bubbleLeft = INNER_RECT_SPACE + AndroidUtilities.dp(5);
                        bubbleTop += BUBBLE_HEIGHT + AndroidUtilities.dp(4);
                        rectF.set(bubbleLeft, bubbleTop, bubbleLeft + BUBBLE_WIDTH * (currentType == TYPE_CHANNEL ? 0.8f : 1f), bubbleTop + BUBBLE_HEIGHT);
                    } else {
                        bubbleTop = getMeasuredHeight() * 0.35f;
                        bubbleLeft = getMeasuredWidth() * 0.1f;
                        float bubbleRight = getMeasuredWidth() * 0.65f;
                        float bubbleBottom = getMeasuredHeight() * 0.55f;
                        rectF.set(bubbleLeft, bubbleTop, bubbleRight, bubbleBottom);
                    }

                    if (currentType == TYPE_DEFAULT || currentType == TYPE_CHANNEL) {
                        drawBubble(canvas, null, inBubblePaint, inLine, alpha);

                        if (themeUserByUserId != 0) {
                            float cy = rectF.centerY();
                            float cx = rectF.left + rectF.height() / 2f;
                            float cx2 = rectF.right - rectF.height() / 2f;
                            rectF.set(
                                cx - AndroidUtilities.dp(8),
                                cy - AndroidUtilities.dp(8),
                                cx + AndroidUtilities.dp(8),
                                cy + AndroidUtilities.dp(8)
                            );
                            avatarImageReceiver.setImageCoords(rectF);
                            avatarImageReceiver.draw(canvas);

                            if (rotateDrawable == null) {
                                rotateDrawable = getContext().getDrawable(R.drawable.mini_replace_16).mutate();
                            }
                            rotateDrawable.setBounds(
                                (int) cx2 - AndroidUtilities.dp(8),
                                (int) cy - AndroidUtilities.dp(8),
                                (int) cx2 + AndroidUtilities.dp(8),
                                (int) cy + AndroidUtilities.dp(8)
                            );
                            rotateDrawable.draw(canvas);
                        }
                    } else {
                        messageDrawableIn.setBounds((int) rectF.left - AndroidUtilities.dp(4), (int) rectF.top - AndroidUtilities.dp(2), (int) rectF.right, (int) rectF.bottom + AndroidUtilities.dp(2));
                        messageDrawableIn.setRoundRadius((int) (rectF.height() * 0.5f));
                        drawBubble(canvas, messageDrawableIn, inBubblePaint, inLine, alpha);
                    }
                }
            }
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        NotificationCenter.getGlobalInstance().addWeakObserver(this, NotificationCenter.emojiLoaded);
        attached = true;
        if (chatBackgroundDrawable != null) {
            chatBackgroundDrawable.onAttachedToWindow(ThemeSmallPreviewView.this);
        }
        avatarImageReceiver.onAttachedToWindow();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.emojiLoaded);
        attached = false;
        if (strokeAlphaAnimator != null) {
            strokeAlphaAnimator.cancel();
            strokeAlphaAnimator = null;
        }
        changeThemeProgress = 1f;
        animateOutThemeDrawable = null;
        if (animationCancelRunnable != null) {
            AndroidUtilities.cancelRunOnUIThread(animationCancelRunnable);
            animationCancelRunnable = null;
        }
        backupImageView.animate().cancel();
        backupImageView.setScaleX(1f);
        backupImageView.setScaleY(1f);
        if (backupImageView.getImageReceiver().getLottieAnimation() != null) {
            backupImageView.getImageReceiver().getLottieAnimation().stop();
        }
        if (chatBackgroundDrawable != null) {
            chatBackgroundDrawable.onDetachedFromWindow(ThemeSmallPreviewView.this);
        }
        avatarImageReceiver.onDetachedFromWindow();
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.emojiLoaded) {
            invalidate();
        }
    }

    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setEnabled(true);
        info.setSelected(isSelected);
    }
}
