package org.telegram.ui.Cells;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;

import androidx.annotation.Keep;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.ui.Components.BackgroundGradientDrawable;
import org.telegram.utils.wallpaper.WallpaperMaskLoader;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import androidx.core.graphics.ColorUtils;
import me.s0nd3r.rustgram.core.RustThemePreview;
import me.s0nd3r.rustgram.design.ThemeHairline;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.EmojiThemes;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ActionBar.ThemeBind;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.utils.wallpaper.drawable.MotionBackgroundDrawable;
import org.telegram.ui.Components.RadioButton;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.ThemeActivity;
import org.telegram.ui.ThemeSetUrlActivity;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

import uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig;

public class ThemesHorizontalListCell extends RecyclerListView {

    private boolean drawDivider;
    private LinearLayoutManager horizontalLayoutManager;
    private Theme.ThemeInfo prevThemeInfo;
    private int prevThemeIndex = -1;
    private ThemesListAdapter adapter;

    private ArrayList<Theme.ThemeInfo> customThemes;
    private ArrayList<Theme.ThemeInfo> defaultThemes;
    private int currentType;
    private int prevCount;
    private BaseFragment fragment;

    private class ThemesListAdapter extends RecyclerListView.SelectionAdapter {

        private Context mContext;

        ThemesListAdapter(Context context) {
            mContext = context;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return true;
        }

        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            return new RecyclerListView.Holder(new InnerThemeView(mContext));
        }

        @Override
        public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
            InnerThemeView view = (InnerThemeView) holder.itemView;
            ArrayList<Theme.ThemeInfo> arrayList;
            int p = position;
            if (position < defaultThemes.size()) {
                arrayList = defaultThemes;
            } else {
                arrayList = customThemes;
                p -= defaultThemes.size();
            }
            view.setTheme(arrayList.get(p), position == getItemCount() - 1, position == 0);
        }

        @Override
        public int getItemCount() {
            return defaultThemes.size() + customThemes.size();
        }
    }

    private class InnerThemeView extends FrameLayout implements Theme.Colorable {

        private RadioButton button;
        private Theme.ThemeInfo themeInfo;
        private final RectF rect = new RectF();
        private Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Drawable optionsDrawable;

        private TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private Drawable inDrawable;
        private Drawable outDrawable;
        private boolean isLast;
        private boolean isFirst;

        private float placeholderAlpha;

        private int inColor;
        private int outColor;
        private int backColor;
        private int accentId;

        private int oldInColor;
        private int oldOutColor;
        private int oldBackColor;

        private boolean accentColorChanged;

        private ObjectAnimator accentAnimator;
        private float accentState;
        private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Drawable inOutline, outOutline;
        private int photoColor, inOutlineColor, outOutlineColor;

        private Drawable backgroundDrawable;
        private Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private int selectorBackground;
        private int lastSurface, lastRadio, outlineColor;
        private String title;
        private float titleWidth;
        private Matrix shaderMatrix;

        private Drawable loadingDrawable;
        private int loadingColor;

        private long lastDrawTime;

        private boolean pressed;

        public InnerThemeView(Context context) {
            super(context);
            setWillNotDraw(false);

            inDrawable = context.getResources().getDrawable(R.drawable.minibubble_in).mutate();
            outDrawable = context.getResources().getDrawable(R.drawable.minibubble_out).mutate();

            inOutline = context.getResources().getDrawable(R.drawable.minibubble_in).mutate();
            outOutline = context.getResources().getDrawable(R.drawable.minibubble_out).mutate();
            outlinePaint.setStyle(Paint.Style.STROKE);
            outlinePaint.setStrokeWidth(1f);
            textPaint.setTextSize(AndroidUtilities.dp(13));

            button = new RadioButton(context);
            button.setSize(AndroidUtilities.dp(20));
            addView(button, LayoutHelper.createFrame(22, 22, Gravity.LEFT | Gravity.TOP, 27, 75, 0, 0));
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            super.onMeasure(MeasureSpec.makeMeasureSpec(AndroidUtilities.dp(76 + (isLast ? 22 : 15) + (isFirst ? 22 : 0)), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(AndroidUtilities.dp(148), MeasureSpec.EXACTLY));
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (optionsDrawable == null || themeInfo == null || themeInfo.info != null && !themeInfo.themeLoaded || currentType != ThemeActivity.THEME_TYPE_BASIC) {
                return super.onTouchEvent(event);
            }
            int action = event.getActionMasked();
            boolean inside = event.getX() > rect.centerX() && event.getX() < rect.right + AndroidUtilities.dp(7)
                    && event.getY() < rect.centerY() - AndroidUtilities.dp(10);
            if (action == MotionEvent.ACTION_DOWN) {
                pressed = inside;
                return pressed;
            }
            if (!pressed) return false;
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
                pressed = false;
                if (action == MotionEvent.ACTION_UP && inside) {
                    if (!CherrygramChatsConfig.INSTANCE.getDisableVibration()) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    }
                    showOptionsForTheme(themeInfo);
                }
            }
            return true;
        }

        private int generation;
        private int wallpaperBase, stop1, stop2, stop3;

        private void applyTheme() {
            final Theme.ThemeInfo info = themeInfo;
            if (info.pathToFile == null) {
                updateColors(false);
                optionsDrawable = null;
            } else {
                optionsDrawable = hasOptionsForTheme(info) ? getResources().getDrawable(R.drawable.preview_dots).mutate() : null;
                accentColorChanged = true;
                accentState = 1f;
                oldInColor = inColor = info.getPreviewInColor();
                oldOutColor = outColor = info.getPreviewOutColor();
                oldBackColor = backColor = info.getPreviewBackgroundColor();
            }

            updateWallpaper();
        }

        private void updateWallpaper() {
            final Theme.ThemeInfo info = themeInfo;
            final int token = ++generation;
            bitmapPaint.setShader(null);
            backgroundDrawable = null;
            photoColor = 0;
            final Theme.ThemeAccent accent = info.pathToFile == null ? info.getAccent(false) : null;
            final boolean custom = accent != null && (int) accent.backgroundOverrideColor != 0;
            final boolean bundled = backColor == 0 && info.pathToWallpaper == null && info.previewWallpaperOffset <= 0;
            final int bg = wallpaperBase = bundled ? 0xffdbddbb : backColor;
            stop1 = bundled ? 0xff6ba587 : custom ? (int) accent.backgroundGradientOverrideColor1 : info.previewBackgroundGradientColor1;
            stop2 = bundled ? 0xffd5d88d : custom ? (int) accent.backgroundGradientOverrideColor2 : info.previewBackgroundGradientColor2;
            stop3 = bundled ? 0xff88b884 : custom ? (int) accent.backgroundGradientOverrideColor3 : info.previewBackgroundGradientColor3;
            final int rotation = custom ? accent.backgroundRotation : info.previewBackgroundGradientRotation;
            final String slug = custom ? accent.patternSlug : info.slug;
            final int intensity = bundled ? 34 : custom ? Math.round(accent.patternIntensity * 100f) : info.patternIntensity;
            final boolean pattern = bundled || ((custom || info.patternBgColor != 0) && !TextUtils.isEmpty(slug));
            selectorBackground = bg;
            if (pattern || stop2 != 0) {
                final MotionBackgroundDrawable drawable = new MotionBackgroundDrawable(bg, stop1, stop2, stop3, rotation, true);
                drawable.setRoundRadius(AndroidUtilities.dp(6));
                Bitmap gradient = drawable.getBitmap();
                selectorBackground = gradient.getPixel(gradient.getWidth() / 2, gradient.getHeight() * 3 / 4);
                backgroundDrawable = drawable;
                if (pattern) {
                    final WeakReference<InnerThemeView> owner = new WeakReference<>(this);
                    WallpaperMaskLoader.loadPreview(info.account, bundled ? null : slug, custom && !bundled ? accent.pattern : null, holder -> {
                        InnerThemeView view = owner.get();
                        if (holder == null || view == null || view.generation != token || view.backgroundDrawable != drawable) return;
                        drawable.setPatternBitmap(intensity, holder.bitmap);
                        drawable.setPatternColorFilter(drawable.getPatternColor());
                        view.invalidate();
                    });
                }
            } else if (stop1 != 0) {
                GradientDrawable drawable = new GradientDrawable(BackgroundGradientDrawable.getGradientOrientation(rotation), new int[]{bg, stop1});
                drawable.setCornerRadius(AndroidUtilities.dp(6));
                Rect endpoints = BackgroundGradientDrawable.getGradientPoints(drawable.getOrientation(), 76, 97);
                int dx = endpoints.right - endpoints.left, dy = endpoints.bottom - endpoints.top;
                float t = ((38 - endpoints.left) * dx + (75 - endpoints.top) * dy) / (float) Math.max(1, dx * dx + dy * dy);
                selectorBackground = ColorUtils.blendARGB(bg, stop1, Math.min(1f, Math.max(0f, t)));
                backgroundDrawable = drawable;
            }
            if (info.previewWallpaperOffset > 0 || info.pathToWallpaper != null) {
                final WeakReference<InnerThemeView> owner = new WeakReference<>(this);
                RustThemePreview.thumbnail(info, bitmap -> {
                    InnerThemeView view = owner.get();
                    if (bitmap == null || view == null || view.generation != token || view.themeInfo != info) return;
                    view.setThumbnail(bitmap);
                    view.photoColor = bitmap.getPixel(bitmap.getWidth() / 2, bitmap.getHeight() * 3 / 4);
                    view.selectorBackground = view.photoColor;
                    view.accentColorChanged = true;
                    view.invalidate();
                });
            }
            invalidate();
        }

        private void setThumbnail(Bitmap bitmap) {
            backgroundDrawable = null;
            BitmapShader shader = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            float scale = Math.max(rect.width() / bitmap.getWidth(), rect.height() / bitmap.getHeight());
            if (shaderMatrix == null) shaderMatrix = new Matrix();
            shaderMatrix.setScale(scale, scale);
            shaderMatrix.postTranslate(rect.centerX() - bitmap.getWidth() * scale * 0.5f,
                    rect.centerY() - bitmap.getHeight() * scale * 0.5f);
            shader.setLocalMatrix(shaderMatrix);
            bitmapPaint.setShader(shader);
        }

        public void setTheme(Theme.ThemeInfo theme, boolean last, boolean first) {
            themeInfo = theme;
            title = TextUtils.ellipsize(getThemeName(), textPaint, AndroidUtilities.dp(76), TextUtils.TruncateAt.END).toString();
            titleWidth = textPaint.measureText(title);
            button.setChecked(themeInfo == getSelectedTheme(), false);
            boolean widthChanged = isFirst != first || isLast != last;
            isFirst = first;
            isLast = last;
            accentId = theme.currentAccentId;
            int x = first ? AndroidUtilities.dp(22) : 0;
            int y = AndroidUtilities.dp(11);
            rect.set(x, y, x + AndroidUtilities.dp(76), y + AndroidUtilities.dp(97));
            FrameLayout.LayoutParams layoutParams = (FrameLayout.LayoutParams) button.getLayoutParams();
            int leftMargin = x + AndroidUtilities.dp(27);
            if (layoutParams.leftMargin != leftMargin) {
                layoutParams.leftMargin = leftMargin;
                button.setLayoutParams(layoutParams);
            } else if (widthChanged) {
                requestLayout();
            }
            placeholderAlpha = 0.0f;

            ++generation;
            if (accentAnimator != null) {
                accentAnimator.cancel();
                accentAnimator = null;
            }
            loadingDrawable = null;
            pressed = false;
            if (themeInfo.info != null && themeInfo.info.document == null) {
                loadingDrawable = getResources().getDrawable(R.drawable.preview_custom).mutate();
                Theme.setDrawableColor(loadingDrawable, loadingColor = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText7));
            } else if (themeInfo.pathToFile != null && !themeInfo.previewParsed) {
                loadPreview();
                return;
            }
            applyTheme();
        }

        private void loadPreview() {
            final Theme.ThemeInfo info = themeInfo;
            final int token = ++generation;
            placeholderAlpha = 1.0f;
            optionsDrawable = null;
            backgroundDrawable = null;
            bitmapPaint.setShader(null);
            loadingDrawable = getResources().getDrawable(R.drawable.msg_theme).mutate();
            Theme.setDrawableColor(loadingDrawable, loadingColor = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText7));
            final WeakReference<InnerThemeView> owner = new WeakReference<>(this);
            RustThemePreview.load(info, () -> {
                InnerThemeView view = owner.get();
                if (view == null || view.generation != token || view.themeInfo != info || !info.previewParsed) return;
                view.lastDrawTime = SystemClock.elapsedRealtime();
                view.applyTheme();
            });
            invalidate();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            refreshAccent(false);
            button.setChecked(themeInfo == getSelectedTheme(), false);
        }

        @Override
        protected void onDetachedFromWindow() {
            if (accentAnimator != null) {
                accentAnimator.cancel();
                accentAnimator = null;
                setAccentState(1f);
            }
            super.onDetachedFromWindow();
        }

        public void updateCurrentThemeCheck(Theme.ThemeInfo selected) {
            refreshAccent(isShown());
            button.setChecked(themeInfo == selected, true);
        }

        @Override
        public void updateColors() {
            refreshAccent(isShown());
        }

        private void refreshAccent(boolean animate) {
            if (themeInfo == null || accentId == themeInfo.currentAccentId || themeInfo.pathToFile != null) return;
            updateColors(animate);
            updateWallpaper();
        }

        void updateColors(boolean animate) {
            oldInColor = inColor;
            oldOutColor = outColor;
            oldBackColor = backColor;

            Theme.ThemeAccent accent = themeInfo.getAccent(false);

            int accentColor;
            int myAccentColor;
            if (accent != null) {
                accentColor = accent.accentColor;
                myAccentColor = accent.myMessagesAccentColor != 0 ? accent.myMessagesAccentColor : accentColor;
            } else {
                accentColor = 0;
                myAccentColor = 0;
            }
            inColor = Theme.changeColorAccent(themeInfo, accentColor, themeInfo.getPreviewInColor());
            outColor = Theme.changeColorAccent(themeInfo, myAccentColor, themeInfo.getPreviewOutColor());
            backColor = accent != null && (int) accent.backgroundOverrideColor != 0
                    ? (int) accent.backgroundOverrideColor
                    : Theme.changeColorAccent(themeInfo, accentColor, themeInfo.getPreviewBackgroundColor());
            accentId = themeInfo.currentAccentId;

            if (accentAnimator != null) {
                accentAnimator.cancel();
            }

            if (animate) {
                accentAnimator = ObjectAnimator.ofFloat(this, "accentState", 0f, 1f);
                accentAnimator.setDuration(200);
                accentAnimator.start();
            } else {
                setAccentState(1f);
            }
        }

        @Keep
        public float getAccentState() {
            return accentState;
        }

        @Keep
        public void setAccentState(float state) {
            accentState = state;
            accentColorChanged = true;
            invalidate();
        }

        private int bubbleOutline(int color) {
            if (photoColor != 0) return ThemeHairline.between(color, photoColor);
            return ThemeHairline.onWallpaper(color, wallpaperBase, stop1, stop2, stop3);
        }

        private void drawBubble(Canvas canvas, Drawable bubble, Drawable outline, int line, int left, int top) {
            int right = left + AndroidUtilities.dp(43);
            int bottom = top + AndroidUtilities.dp(14);
            if (line != 0) {
                outline.setBounds(left - 1, top - 1, right + 1, bottom + 1);
                outline.draw(canvas);
            }
            bubble.setBounds(left, top, right, bottom);
            bubble.draw(canvas);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int x = (int) rect.left;
            int y;

            textPaint.setColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            canvas.drawText(title, x + (AndroidUtilities.dp(76) - titleWidth) / 2, AndroidUtilities.dp(131), textPaint);

            boolean drawContent = themeInfo.themeLoaded && (themeInfo.info == null || themeInfo.info.document != null);

            if (drawContent) {
                paint.setColor(blend(oldBackColor, backColor));

                boolean changed = accentColorChanged;
                if (changed) {
                    int incoming = blend(oldInColor, inColor);
                    int outgoing = blend(oldOutColor, outColor);
                    inDrawable.setTint(incoming);
                    outDrawable.setTint(outgoing);
                    int inLine = bubbleOutline(incoming);
                    int outLine = bubbleOutline(outgoing);
                    if (inOutlineColor != inLine) inOutline.setTint(inOutlineColor = inLine);
                    if (outOutlineColor != outLine) outOutline.setTint(outOutlineColor = outLine);
                    accentColorChanged = false;
                }

                boolean photo = bitmapPaint.getShader() != null;
                if (photo) {
                    canvas.drawRoundRect(rect, AndroidUtilities.dp(6), AndroidUtilities.dp(6), bitmapPaint);
                } else if (backgroundDrawable != null) {
                    backgroundDrawable.setBounds((int) rect.left, (int) rect.top, (int) rect.right, (int) rect.bottom);
                    backgroundDrawable.draw(canvas);
                } else {
                    canvas.drawRoundRect(rect, AndroidUtilities.dp(6), AndroidUtilities.dp(6), paint);
                }

                int radio = Theme.getColor(Theme.key_radioBackgroundChecked);
                int surface = Theme.getColor(currentType == ThemeActivity.THEME_TYPE_OTHER
                        ? Theme.key_dialogBackground : Theme.key_windowBackgroundWhite);
                if (changed || lastRadio != radio) {
                    lastRadio = radio;
                    int underneath = photo || backgroundDrawable != null ? selectorBackground : paint.getColor();
                    int ink = ThemeHairline.selectionMark(0, 0, underneath);
                    int circle = ink == 0xffffffff ? 0x66ffffff : 0xffb3b3b3;
                    int selected = ThemeHairline.selectionMark(blend(oldOutColor, outColor), radio, underneath);
                    if (button.getColor() != circle || button.getCheckedColor() != selected) {
                        button.setColor(circle, selected);
                    }
                }
                if (changed || lastSurface != surface) {
                    lastSurface = surface;
                    outlineColor = photoColor != 0 ? ThemeHairline.between(photoColor, surface) : ThemeHairline.onWallpaper(
                            surface, wallpaperBase, stop1, stop2, stop3);
                }
                if (outlineColor != 0) {
                    outlinePaint.setColor(outlineColor);
                    canvas.drawRoundRect(rect, AndroidUtilities.dp(6), AndroidUtilities.dp(6), outlinePaint);
                }
                drawBubble(canvas, inDrawable, inOutline, inOutlineColor, x + AndroidUtilities.dp(6), AndroidUtilities.dp(22));
                drawBubble(canvas, outDrawable, outOutline, outOutlineColor, x + AndroidUtilities.dp(27), AndroidUtilities.dp(41));

                if (optionsDrawable != null && currentType == ThemeActivity.THEME_TYPE_BASIC) {
                    x = (int) rect.right - AndroidUtilities.dp(16);
                    y = (int) rect.top + AndroidUtilities.dp(6);
                    optionsDrawable.setBounds(x, y, x + optionsDrawable.getIntrinsicWidth(), y + optionsDrawable.getIntrinsicHeight());
                    optionsDrawable.draw(canvas);
                }
            }

            if (themeInfo.info != null && themeInfo.info.document == null) {
                button.setAlpha(0.0f);
                outlinePaint.setColor(0x2bb0b5ba);
                canvas.drawRoundRect(rect, AndroidUtilities.dp(6), AndroidUtilities.dp(6), outlinePaint);
                if (loadingDrawable != null) {
                    int newColor = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText7);
                    if (loadingColor != newColor) {
                        Theme.setDrawableColor(loadingDrawable, loadingColor = newColor);
                    }
                    x = (int) (rect.centerX() - loadingDrawable.getIntrinsicWidth() / 2);
                    y = (int) (rect.centerY() - loadingDrawable.getIntrinsicHeight() / 2);
                    loadingDrawable.setBounds(x, y, x + loadingDrawable.getIntrinsicWidth(), y + loadingDrawable.getIntrinsicHeight());
                    loadingDrawable.draw(canvas);
                }
            } else if (!themeInfo.themeLoaded || placeholderAlpha > 0.0f) {
                button.setAlpha(1.0f - placeholderAlpha);
                paint.setColor(Theme.getColor(Theme.key_windowBackgroundGray));
                paint.setAlpha((int) (placeholderAlpha * 255));
                canvas.drawRoundRect(rect, AndroidUtilities.dp(6), AndroidUtilities.dp(6), paint);
                if (loadingDrawable != null) {
                    int newColor = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText7);
                    if (loadingColor != newColor) {
                        Theme.setDrawableColor(loadingDrawable, loadingColor = newColor);
                    }
                    x = (int) (rect.centerX() - loadingDrawable.getIntrinsicWidth() / 2);
                    y = (int) (rect.centerY() - loadingDrawable.getIntrinsicHeight() / 2);
                    loadingDrawable.setAlpha((int) (placeholderAlpha * 255));
                    loadingDrawable.setBounds(x, y, x + loadingDrawable.getIntrinsicWidth(), y + loadingDrawable.getIntrinsicHeight());
                    loadingDrawable.draw(canvas);
                }
                if (themeInfo.themeLoaded) {
                    long newTime = SystemClock.elapsedRealtime();
                    long dt = Math.max(0, newTime - lastDrawTime);
                    lastDrawTime = newTime;
                    placeholderAlpha -= dt / 180.0f;
                    if (placeholderAlpha < 0.0f) {
                        placeholderAlpha = 0.0f;
                    }
                    invalidate();
                }
            } else if (button.getAlpha() != 1.0f) {
                button.setAlpha(1.0f);
            }
        }

        private String getThemeName() {
            String name = themeInfo.getName();
            if (name.regionMatches(true, name.length() - 8, ".attheme", 0, 8)) {
                name = name.substring(0, name.lastIndexOf('.'));
            }
            return name;
        }

        private int blend(int color1, int color2) {
            if (accentState == 1.0f) {
                return color2;
            } else {
                return ColorUtils.blendARGB(color1, color2, accentState);
            }
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setText(getThemeName());
            info.setClassName(android.widget.RadioButton.class.getName());
            info.setChecked(button.isChecked());
            info.setCheckable(true);
            info.setEnabled(true);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
                if (hasOptionsForTheme(themeInfo)) {
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, LocaleController.getString(R.string.AccDescrMoreOptions)));
                }
            }
        }
    }

    public ThemesHorizontalListCell(Context context, BaseFragment fragment, int type, ArrayList<Theme.ThemeInfo> def, ArrayList<Theme.ThemeInfo> custom) {
        super(context);

        customThemes = custom;
        defaultThemes = def;
        currentType = type;
        this.fragment = fragment;

        if (type == ThemeActivity.THEME_TYPE_OTHER) {
            ThemeBind.backgroundColor(this, Theme.key_dialogBackground);
        } else {
            ThemeBind.backgroundColor(this, Theme.key_windowBackgroundWhite);
        }
        setItemAnimator(null);
        setLayoutAnimation(null);
        horizontalLayoutManager = new LinearLayoutManager(context) {
            @Override
            public boolean supportsPredictiveItemAnimations() {
                return false;
            }
        };
        setPadding(0, 0, 0, 0);
        setClipToPadding(false);
        horizontalLayoutManager.setOrientation(LinearLayoutManager.HORIZONTAL);
        setLayoutManager(horizontalLayoutManager);
        setAdapter(adapter = new ThemesListAdapter(context));
        setOnItemClickListener((view1, position) -> {
            selectTheme(((InnerThemeView) view1).themeInfo, view1);
            int left = view1.getLeft();
            int right = view1.getRight();
            if (left < 0) {
                smoothScrollBy(left - AndroidUtilities.dp(8), 0);
            } else if (right > getMeasuredWidth()) {
                smoothScrollBy(right - getMeasuredWidth(), 0);
            }
        });
        setOnItemLongClickListener((view12, position) -> {
            InnerThemeView innerThemeView = (InnerThemeView) view12;
            if (!innerThemeView.themeInfo.themeLoaded || !hasOptionsForTheme(innerThemeView.themeInfo)) return false;
            showOptionsForTheme(innerThemeView.themeInfo);
            return true;
        });
    }

    public void selectTheme(Theme.ThemeInfo themeInfo) {
        selectTheme(themeInfo, null);
    }

    /** @param from the tapped item the theme switch reveal starts from (null: top middle of the screen) */
    public void selectTheme(Theme.ThemeInfo themeInfo, View from) {
        if (!themeInfo.themeLoaded) {
            if (from instanceof InnerThemeView) ((InnerThemeView) from).loadPreview();
            return;
        }
        if (themeInfo.info != null) {
            if (themeInfo.info.document == null) {
                if (fragment != null) {
                    fragment.presentFragment(new ThemeSetUrlActivity(themeInfo, null, true));
                }
                return;
            }
        }

        SharedPreferences.Editor editor = ApplicationLoader.applicationContext.getSharedPreferences("themeconfig", Activity.MODE_PRIVATE).edit();
        editor.putString(currentType == ThemeActivity.THEME_TYPE_NIGHT || themeInfo.isDark() ? "lastDarkTheme" : "lastDayTheme", themeInfo.getKey());
        editor.apply();

        if (currentType == ThemeActivity.THEME_TYPE_NIGHT) {
            if (themeInfo == Theme.getCurrentNightTheme()) {
                return;
            }
            Theme.setCurrentNightTheme(themeInfo);
        } else {
            if (themeInfo == Theme.getCurrentTheme() && !me.s0nd3r.rustgram.core.RustThemeController.hasCustomRustScheme()) {
                return;
            }
            me.s0nd3r.rustgram.core.RustThemeController.clearCustomSchemeForStockTheme();
            Theme.switchThemeWithReveal(themeInfo, false, -1, from);
        }
        updateRows();
        updateCurrentThemeChecks();
        EmojiThemes.saveCustomTheme(themeInfo, themeInfo.currentAccentId);

        if (currentType != ThemeActivity.THEME_TYPE_NIGHT) {
            Theme.turnOffAutoNight(fragment);
        }
    }

    public void updateCurrentThemeChecks() {
        updateCurrentThemeChecks(getSelectedTheme());
    }

    private void updateCurrentThemeChecks(Theme.ThemeInfo selected) {
        int count = getChildCount();
        for (int a = 0; a < count; a++) {
            View child = getChildAt(a);
            if (child instanceof InnerThemeView) {
                ((InnerThemeView) child).updateCurrentThemeCheck(selected);
            }
        }
    }

    public void setDrawDivider(boolean draw) {
        drawDivider = draw;
    }

    public void notifyDataSetChanged(int width) {
        notifyDataSetChanged(width, false);
    }

    public void notifyDataSetChanged(int width, boolean contentsChanged) {
        int count = adapter.getItemCount();
        Theme.ThemeInfo selected = getSelectedTheme();
        if (contentsChanged || count != prevCount) {
            prevCount = count;
            adapter.notifyDataSetChanged();
        } else {
            updateCurrentThemeChecks(selected);
        }
        int index = themeIndex(selected);
        if (prevThemeInfo != selected || prevThemeIndex != index) {
            scrollToTheme(selected, index, width, false);
        }
    }

    private int themeIndex(Theme.ThemeInfo selected) {
        int index = defaultThemes.indexOf(selected);
        if (index >= 0) return index;
        index = customThemes.indexOf(selected);
        return index < 0 ? -1 : index + defaultThemes.size();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        // Suppress the fragment's swipe-back gesture without excluding the scrolling page.
        android.view.ViewParent page = getParent();
        if (page != null && !(page instanceof RecyclerListView)) page = page.getParent();
        if (page != null && page.getParent() != null) {
            page.getParent().requestDisallowInterceptTouchEvent(canScrollHorizontally(-1));
        }
        return super.onInterceptTouchEvent(e);
    }

    @Override
    public void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (drawDivider) {
            canvas.drawLine(LocaleController.isRTL ? 0 : AndroidUtilities.dp(20), getMeasuredHeight() - 1, getMeasuredWidth() - (LocaleController.isRTL ? AndroidUtilities.dp(20) : 0), getMeasuredHeight() - 1, Theme.dividerPaint);
        }
    }

    @Override
    public void setBackgroundColor(int color) {
        super.setBackgroundColor(color);
        invalidateViews();
    }

    public void scrollToCurrentTheme(int width, boolean animated) {
        Theme.ThemeInfo selected = getSelectedTheme();
        scrollToTheme(selected, themeIndex(selected), width, animated);
    }

    private void scrollToTheme(Theme.ThemeInfo selected, int index, int width, boolean animated) {
        if (width == 0) {
            View parent = (View) getParent();
            if (parent != null) {
                width = parent.getMeasuredWidth();
            }
        }
        if (width == 0) {
            return;
        }
        prevThemeInfo = selected;
        prevThemeIndex = index;
        if (index < 0) return;
        if (animated) {
            smoothScrollToPosition(index);
        } else {
            horizontalLayoutManager.scrollToPositionWithOffset(index, (width - AndroidUtilities.dp(76)) / 2);
        }
    }

    protected Theme.ThemeInfo getSelectedTheme() {
        return currentType == ThemeActivity.THEME_TYPE_NIGHT ? Theme.getCurrentNightTheme() : Theme.getCurrentTheme();
    }

    protected boolean hasOptionsForTheme(Theme.ThemeInfo themeInfo) {
        return true;
    }

    protected void showOptionsForTheme(Theme.ThemeInfo themeInfo) {

    }

    protected void updateRows() {

    }
}
