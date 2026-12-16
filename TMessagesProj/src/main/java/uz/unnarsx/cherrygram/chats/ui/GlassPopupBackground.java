package uz.unnarsx.cherrygram.chats.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.view.View;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LiteMode;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.ActionBarPopupWindow.ActionBarPopupWindowLayout;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.ItemOptions;
import org.telegram.ui.Components.blur3.drawable.BlurredBackgroundDrawable;
import org.telegram.ui.Components.blur3.drawable.color.BlurredBackgroundColorProvider;
import org.telegram.ui.Components.blur3.drawable.color.BlurredBackgroundProviderBuilder;
import org.telegram.utils.glass.source.GlassSourceBitmap;

/** Bridges legacy popup windows and ItemOptions to the existing menu glass renderer. */
public final class GlassPopupBackground {
    private GlassPopupBackground() {
    }

    private static boolean blurEnabled(int account, Theme.ResourcesProvider resources) {
        // Read the saved flag with power saving applied. Style preprocessing may disable
        // liquid glass while still allowing a frosted MIUIX menu.
        if (!SharedConfig.canBlurChat() || (LiteMode.getValue() & LiteMode.FLAG_CHAT_BLUR) == 0) {
            return false;
        }
        final boolean dark = resources != null ? resources.isDark() : Theme.isCurrentThemeDark();
        return dark
                ? !MessagesController.getInstance(account).config.disableBlurInDarkTheme.get()
                : !MessagesController.getInstance(account).config.disableBlurInLightTheme.get();
    }

    public static ItemOptions apply(ItemOptions options, Theme.ResourcesProvider resources) {
        final boolean enabled = blurEnabled(UserConfig.selectedAccount, resources);
        // ItemOptions owns capture, popup positioning, disposal and the menu overlay.
        // Set the look first: setMenuGlassLook itself turns menu blur on.
        return options.setMenuGlassLook(enabled ? colors(resources) : null).setBlur(enabled);
    }

    public static BlurredBackgroundColorProvider colors(Theme.ResourcesProvider resources) {
        // Match scrimMenuBackground, including its light/dark tint, stroke and shadow.
        // The opaque role is used only when blur has been disabled by the user/device.
        final int account = UserConfig.selectedAccount;
        return new BlurredBackgroundProviderBuilder(resources)
                .setBackgroundColor((r, dark) -> {
                    final int color = Theme.getColor(Theme.key_actionBarDefaultSubmenuBackground, r);
                    return blurEnabled(account, r) ? Theme.multAlpha(color, dark ? 0.85f : 0.825f) : color;
                })
                .setStrokeColorTop(0x44FFFFFF, 0)
                .setStrokeColorBottom(0x22FFFFFF, 0)
                .setShadowColor(0x26000000, 0)
                .setShadowLayer(AndroidUtilities.dpf2(4f), 0, 0)
                .setStrokeWidth(AndroidUtilities.dpf2(2 / 3f), AndroidUtilities.dpf2(2 / 3f))
                .build();
    }

    public static void apply(ActionBarPopupWindowLayout layout, BlurredBackgroundColorProvider colors) {
        if (layout.getBackgroundDrawable() instanceof PopupGlass) {
            return;
        }
        final PopupGlass glass = new PopupGlass(layout, colors);
        layout.setBackgroundDrawable(glass);
        layout.addOnAttachStateChangeListener(glass);
        // Capture before this popup is shown, so it cannot sample itself. This is the
        // same global bitmap blur used by ItemOptions, including older Android APIs.
        glass.capture();
    }

    private static final class PopupGlass extends BlurredBackgroundDrawable implements View.OnAttachStateChangeListener {
        private final ActionBarPopupWindowLayout layout;
        private final Theme.ResourcesProvider resources;
        private final int account = UserConfig.selectedAccount;
        private final GlassSourceBitmap bitmapSource;
        private final Drawable fallback;
        private final int[] position = new int[2];
        private boolean disposed;

        PopupGlass(ActionBarPopupWindowLayout layout, BlurredBackgroundColorProvider colors) {
            this(layout, colors, new GlassSourceBitmap());
        }

        private PopupGlass(ActionBarPopupWindowLayout layout, BlurredBackgroundColorProvider colors, GlassSourceBitmap source) {
            super(source);
            this.layout = layout;
            resources = layout.getResourcesProvider();
            bitmapSource = source;
            fallback = layout.getBackgroundDrawable();
            setColorProvider(colors);
            setPadding(AndroidUtilities.dp(8));
            setHasPadding(true);
            setRadius(AndroidUtilities.dp(12));
            // This permits the renderer's existing Liquid Glass path; its current
            // GlassSettings still decide whether liquid or frosted rendering is used.
            setLiquidGlassEffectAllowed();
        }

        void capture() {
            if (disposed || !blurEnabled(account, resources)) return;
            AndroidUtilities.makeGlobalBlurBitmap(bitmap -> {
                if (disposed || !blurEnabled(account, resources)) {
                    if (bitmap != null) bitmap.recycle();
                    return;
                }
                bitmapSource.setBitmap(bitmap);
                layout.invalidate();
            }, 15f);
        }

        @Override
        public void draw(Canvas canvas) {
            final Bitmap bitmap = bitmapSource.getBitmap();
            if (!disposed && canvas.isHardwareAccelerated() && blurEnabled(account, resources)
                    && bitmap != null && !bitmap.isRecycled()) {
                // The snapshot uses screen coordinates; popup animation bounds remain
                // local to this layout. Recompute the origin as the window moves.
                bitmapSource.getMatrix().setScale(
                        AndroidUtilities.displaySize.x / (float) bitmap.getWidth(),
                        (AndroidUtilities.displaySize.y + AndroidUtilities.statusBarHeight
                                + AndroidUtilities.navigationBarHeight) / (float) bitmap.getHeight());
                layout.getLocationOnScreen(position);
                setSourceOffset(position[0], position[1]);
                super.draw(canvas);
            } else if (fallback != null) {
                // Retain the original themed popup shape/shadow if capture is absent,
                // software rendering is used, or blur becomes disabled while open.
                fallback.setBounds(getBounds());
                fallback.setAlpha(getAlpha());
                fallback.setColorFilter(Theme.getColor(Theme.key_actionBarDefaultSubmenuBackground, resources),
                        android.graphics.PorterDuff.Mode.MULTIPLY);
                fallback.draw(canvas);
            }
        }

        @Override
        public void onViewAttachedToWindow(View view) {
        }

        @Override
        public void onViewDetachedFromWindow(View view) {
            disposed = true;
            final Bitmap bitmap = bitmapSource.getBitmap();
            bitmapSource.setBitmap(null);
            if (bitmap != null) bitmap.recycle();
            layout.setBackgroundDrawable(fallback);
            layout.removeOnAttachStateChangeListener(this);
        }
    }
}
