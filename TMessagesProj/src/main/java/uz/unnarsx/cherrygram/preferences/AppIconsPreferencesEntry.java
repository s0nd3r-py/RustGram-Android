/**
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
 * Modified for RustGram: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.preferences;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;
import static org.telegram.ui.Components.LayoutHelper.MATCH_PARENT;
import static org.telegram.ui.Components.LayoutHelper.WRAP_CONTENT;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.viewpager.widget.PagerAdapter;
import androidx.viewpager.widget.ViewPager;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.LauncherIconController;
import org.telegram.ui.LauncherIconController.LauncherIcon;
import org.telegram.ui.Stories.recorder.ButtonWithCounterView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import uz.unnarsx.cherrygram.core.firebase.FirebaseAnalyticsHelper;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.preferences.cells.LauncherIconDrawable;

public class AppIconsPreferencesEntry extends BaseCGPreferencesEntry {
    private final Rect pagerBounds = new Rect();
    private IconPickerSelection<LauncherIcon> selection;
    private LinearLayout root;
    private ViewPager pager;
    private ImageButton previous, next;
    private TextView position;
    private static final int REQ_PICK_CUSTOM_ICON = 7915;
    private ButtonWithCounterView apply;
    private TextView customIconBtn;

    @Override
    protected CharSequence getTitle() {
        FirebaseAnalyticsHelper.INSTANCE.trackEventWithEmptyBundle("app_icon_preferences_screen");
        return getString(R.string.AppIcon);
    }

    @Override
    protected String getKey() {
        return DeeplinkHelper.DeepLinksRepo.CG_App_Icon;
    }

    @Override
    public View createView(Context context) {
        View view = super.createView(context);
        listView.setVisibility(View.GONE);
        List<LauncherIcon> icons = Build.VERSION.SDK_INT < 27
                ? new ArrayList<>(Arrays.asList(LauncherIcon.CHERRY, LauncherIcon.PREMIUM, LauncherIcon.TURBO))
                : new ArrayList<>(Arrays.asList(LauncherIcon.values()));
        // Keep the legacy alias resolvable for existing selections, but omit the last Nox option.
        icons.remove(LauncherIcon.NOX);
        boolean rtl = LocaleController.isRTL;
        selection = new IconPickerSelection<>(icons, rtl, LauncherIconController.getCurrentIcon(),
                selection == null ? null : selection.preview());

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        contentView.addView(root, 1, LayoutHelper.createFrame(MATCH_PARENT, MATCH_PARENT));
        updateInsets(mSystemInsets.left, mSystemInsets.top, mSystemInsets.right, mSystemInsets.bottom);

        ViewPager.PageTransformer stack = (viewPage, offset) -> {
            // Cancel the default horizontal scroll for the two cards tucked under the front one.
            float depth = Math.max(0, rtl ? -offset : offset);
            float scale = 1f - .065f * depth;
            IconPage page = (IconPage) viewPage;
            page.setTranslationX(depth == 0 ? 0 : -offset * page.getWidth());
            page.card.setPivotX(page.card.getWidth() * .5f);
            page.card.setScaleX(scale);
            page.card.setScaleY(scale);
            page.card.setTranslationY(-Math.min(2f, depth) * page.step);
            page.card.setAlpha(depth <= 2 ? 1f - .2f * depth : Math.max(0, .6f * (3f - depth)));
        };
        pager = new ViewPager(context) {
            @Override
            protected void onLayout(boolean changed, int l, int t, int r, int b) {
                super.onLayout(changed, l, t, r, b);
                // ViewPager can attach the new back card after its last scroll callback.
                if (getWidth() == 0) return;
                for (int i = 0; i < getChildCount(); i++) {
                    View page = getChildAt(i);
                    stack.transformPage(page, (page.getLeft() - getScrollX()) / (float) getWidth());
                }
            }
        };
        pager.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        pager.setOffscreenPageLimit(2);
        pager.setPageTransformer(!rtl, stack, View.LAYER_TYPE_NONE);
        pager.setAdapter(new PagerAdapter() {
            @Override
            public int getCount() {
                return icons.size();
            }

            @NonNull
            @Override
            public Object instantiateItem(@NonNull ViewGroup container, int page) {
                IconPage item = new IconPage(context, selection.iconAtPage(page));
                container.addView(item);
                return item;
            }

            @Override
            public void destroyItem(@NonNull ViewGroup container, int page, @NonNull Object item) {
                container.removeView((View) item);
            }

            @Override
            public boolean isViewFromObject(@NonNull View view, @NonNull Object item) {
                return item == view;
            }
        });
        pager.setCurrentItem(selection.pageFor(selection.index()), false);
        root.addView(pager, LayoutHelper.createLinear(MATCH_PARENT, 0, 1f));

        LinearLayout controls = new LinearLayout(context) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                boolean compact = MeasureSpec.getSize(heightSpec) < dp(320) && MeasureSpec.getSize(widthSpec) >= dp(420);
                setOrientation(compact ? HORIZONTAL : VERTICAL);
                LayoutParams params = (LayoutParams) apply.getLayoutParams();
                params.width = compact ? 0 : MATCH_PARENT;
                params.weight = compact ? 1 : 0;
                params.topMargin = compact ? 0 : dp(8);
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        controls.setGravity(Gravity.CENTER);
        root.addView(controls, LayoutHelper.createLinear(MATCH_PARENT, WRAP_CONTENT));
        LinearLayout navigation = new LinearLayout(context);
        navigation.setLayoutDirection(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        navigation.setGravity(Gravity.CENTER);
        previous = navigationButton(context, -1, R.string.AccDescrPrevious);
        next = navigationButton(context, 1, R.string.Next);
        navigation.addView(previous, LayoutHelper.createLinear(48, 48));
        position = new TextView(context);
        position.setGravity(Gravity.CENTER);
        position.setMinWidth(dp(96));
        position.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        position.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        navigation.addView(position, LayoutHelper.createLinear(WRAP_CONTENT, WRAP_CONTENT));
        navigation.addView(next, LayoutHelper.createLinear(48, 48));
        controls.addView(navigation, LayoutHelper.createLinear(WRAP_CONTENT, 48));

        apply = new ButtonWithCounterView(context, getResourceProvider()).setRound();
        apply.setText(getString(R.string.Apply));
        apply.setOnClickListener(v -> applySelection());
        controls.addView(apply, LayoutHelper.createLinear(MATCH_PARENT, 48));

        customIconBtn = new TextView(context);
        customIconBtn.setText(me.s0nd3r.rustgram.core.RustCustomIconManager.hasCustomIconFile()
                ? "Своя иконка (PNG) · Ярлык / Обновить"
                : "Загрузить свою иконку (PNG)");
        customIconBtn.setGravity(Gravity.CENTER);
        customIconBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        customIconBtn.setTypeface(AndroidUtilities.bold());
        customIconBtn.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlueText));
        customIconBtn.setBackground(Theme.createSimpleSelectorRoundRectDrawable(
                dp(12),
                androidx.core.graphics.ColorUtils.setAlphaComponent(getThemedColor(Theme.key_windowBackgroundWhiteBlueText), 20),
                androidx.core.graphics.ColorUtils.setAlphaComponent(getThemedColor(Theme.key_windowBackgroundWhiteBlueText), 40)
        ));
        customIconBtn.setOnClickListener(v -> openCustomIconActions());
        controls.addView(customIconBtn, LayoutHelper.createLinear(MATCH_PARENT, 44, 0, 8, 0, 0));

        pager.addOnPageChangeListener(new ViewPager.SimpleOnPageChangeListener() {
            @Override
            public void onPageSelected(int page) {
                selection.setPage(page);
                updateControls();
            }

            @Override
            public void onPageScrollStateChanged(int state) {
                selection.setScrolling(state != ViewPager.SCROLL_STATE_IDLE);
                apply.setEnabled(selection.canApply());
            }
        });
        updateColors();
        updateControls();
        return view;
    }

    private ImageButton navigationButton(Context context, int direction, int label) {
        ImageButton button = new ImageButton(context);
        button.setImageResource(R.drawable.msg_arrowright);
        button.setScaleX(LocaleController.isRTL ? -direction : direction);
        button.setContentDescription(getString(label));
        button.setOnClickListener(v -> {
            boolean animate = SharedConfig.animationsEnabled()
                    && (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled());
            pager.setCurrentItem(selection.pageFor(selection.index() + direction), animate);
        });
        return button;
    }

    private void updateControls() {
        int index = selection.index();
        int count = pager.getAdapter().getCount();
        previous.setEnabled(index > 0);
        previous.setAlpha(previous.isEnabled() ? 1f : .35f);
        next.setEnabled(index < count - 1);
        next.setAlpha(next.isEnabled() ? 1f : .35f);
        String progress = LocaleController.formatString(R.string.Of, index + 1, count);
        position.setText(progress);
        String name = getString(selection.preview().title);
        String current = selection.preview() == selection.active() ? ", " + getString(R.string.AP_AppIcon_Current_Desc) : "";
        pager.setContentDescription(name + ", " + progress + current);
        apply.setContentDescription(getString(R.string.Apply) + ", " + name);
        apply.setEnabled(selection.canApply());
    }

    private void applySelection() {
        if (!selection.canApply()) return;
        boolean changed = selection.apply(LauncherIconController::trySetIcon);
        updateControls();
        for (int i = 0; i < pager.getChildCount(); i++) {
            ((IconPage) pager.getChildAt(i)).updateCheck();
        }
        if (changed) {
            me.s0nd3r.rustgram.core.RustCustomIconManager.setCustomIconActive(false);
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.showBulletin,
                    Bulletin.TYPE_APP_ICON, selection.active());
        } else {
            BulletinFactory.of(this).createErrorBulletin(getString(R.string.ErrorOccurred)).show();
        }
    }

    private void openCustomIconActions() {
        if (getParentActivity() == null) return;
        if (!me.s0nd3r.rustgram.core.RustCustomIconManager.hasCustomIconFile()) {
            pickCustomIconPng();
            return;
        }
        CharSequence[] items = new CharSequence[]{
                "Выбрать другой PNG",
                "Создать ярлык на главном экране",
                "Сбросить свою иконку"
        };
        new org.telegram.ui.ActionBar.AlertDialog.Builder(getParentActivity(), getResourceProvider())
                .setTitle("Своя иконка приложения")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        pickCustomIconPng();
                    } else if (which == 1) {
                        boolean ok = me.s0nd3r.rustgram.core.RustCustomIconManager.requestPinShortcut(getParentActivity(), "RustGram");
                        if (ok) {
                            BulletinFactory.of(this).createSuccessBulletin("Запрос на создание ярлыка отправлен").show();
                        } else {
                            BulletinFactory.of(this).createErrorBulletin("Лаунчер не поддерживает закрепление ярлыков").show();
                        }
                    } else if (which == 2) {
                        me.s0nd3r.rustgram.core.RustCustomIconManager.clearCustomIcon();
                        if (customIconBtn != null) {
                            customIconBtn.setText("Загрузить свою иконку (PNG)");
                        }
                        BulletinFactory.of(this).createSimpleBulletin(R.raw.info, "Своя иконка удалена").show();
                    }
                })
                .setNegativeButton(getString(R.string.Cancel), null)
                .show();
    }

    private void pickCustomIconPng() {
        if (getParentActivity() == null) return;
        try {
            android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            intent.setType("image/*");
            startActivityForResult(intent, REQ_PICK_CUSTOM_ICON);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, android.content.Intent data) {
        if (requestCode != REQ_PICK_CUSTOM_ICON || resultCode != android.app.Activity.RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final android.net.Uri uri = data.getData();
        final Context ctx = getContext();
        if (ctx == null) return;
        org.telegram.messenger.Utilities.globalQueue.postRunnable(() -> {
            final boolean ok = me.s0nd3r.rustgram.core.RustCustomIconManager.importFromUri(ctx, uri);
            AndroidUtilities.runOnUIThread(() -> {
                if (ok) {
                    if (customIconBtn != null) {
                        customIconBtn.setText("Своя иконка (PNG) · Ярлык / Обновить");
                    }
                    BulletinFactory.of(this).createSuccessBulletin("Иконка сохранена! Создайте ярлык для главного экрана.").show();
                    openCustomIconActions();
                } else {
                    BulletinFactory.of(this).createErrorBulletin("Не удалось прочитать изображение").show();
                }
            });
        });
    }

    @Override
    public boolean isSwipeBackEnabled(MotionEvent event) {
        return event == null || pager == null || !pager.getGlobalVisibleRect(pagerBounds)
                || !pagerBounds.contains((int) event.getRawX(), (int) event.getRawY());
    }

    @Override
    public void onInsets(int left, int top, int right, int bottom) {
        super.onInsets(left, top, right, bottom);
        if (root != null) updateInsets(left, top, right, bottom);
    }

    private void updateInsets(int left, int top, int right, int bottom) {
        int safeTop = Math.max(top, AndroidUtilities.statusBarHeight);
        root.setPadding(left + dp(16), safeTop + ActionBar.getCurrentActionBarHeight(), right + dp(16), bottom + dp(12));
    }

    @Override
    public void onThemeColorsChanged() {
        super.onThemeColorsChanged();
        if (apply != null) updateColors();
    }

    private void updateColors() {
        position.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteGrayText));
        for (ImageButton button : new ImageButton[]{previous, next}) {
            button.setColorFilter(getThemedColor(Theme.key_windowBackgroundWhiteBlueText), PorterDuff.Mode.SRC_IN);
            button.setBackground(Theme.createSelectorDrawable(getThemedColor(Theme.key_listSelector)));
        }
        apply.updateColors();
        for (int i = 0; i < pager.getChildCount(); i++) {
            ((IconPage) pager.getChildAt(i)).updateColors();
        }
    }

    private class IconPage extends FrameLayout {
        private final LauncherIcon icon;
        private final LinearLayout card;
        private final TextView title;
        private final ImageView check;
        private int step;

        IconPage(Context context, LauncherIcon icon) {
            super(context);
            this.icon = icon;
            setClipToPadding(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            card = new LinearLayout(context);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setGravity(Gravity.CENTER);
            card.setPivotY(0);
            card.setElevation(dp(2));
            addView(card, LayoutHelper.createFrame(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER));

            FrameLayout artwork = new FrameLayout(context);
            ImageView image = new ImageView(context);
            image.setImageDrawable(new LauncherIconDrawable(context, icon, dp(136)));
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            artwork.addView(image, LayoutHelper.createFrame(MATCH_PARENT, MATCH_PARENT));
            check = new ImageView(context);
            check.setImageResource(R.drawable.checkbig);
            check.setPadding(dp(4), dp(4), dp(4), dp(4));
            artwork.addView(check, LayoutHelper.createFrame(26, 26, Gravity.TOP | Gravity.END));
            card.addView(artwork, LayoutHelper.createLinear(MATCH_PARENT, 0, 1f));

            title = new TextView(context);
            title.setText(getString(icon.title));
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            title.setTypeface(AndroidUtilities.bold());
            title.setGravity(Gravity.CENTER);
            card.addView(title, LayoutHelper.createLinear(MATCH_PARENT, WRAP_CONTENT, 0, 8, 0, 0));
            updateColors();
            updateCheck();
        }

        void updateCheck() {
            check.setVisibility(icon == selection.active() ? VISIBLE : GONE);
        }

        void updateColors() {
            card.setBackground(Theme.createRoundRectDrawable(dp(24), getThemedColor(Theme.key_windowBackgroundWhite)));
            title.setTextColor(getThemedColor(Theme.key_windowBackgroundWhiteBlackText));
            check.setBackground(Theme.createCircleDrawable(dp(26), getThemedColor(Theme.key_checkbox)));
            check.setColorFilter(getThemedColor(Theme.key_checkboxCheck), PorterDuff.Mode.SRC_IN);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int height = MeasureSpec.getSize(heightSpec);
            step = Math.min(dp(13), height / 14);
            int w = Math.min(dp(292), width - width / 8);
            int h = Math.min(dp(312), height - 2 * step - dp(12));
            int x = (width - w) / 2;
            int y = (height - Math.max(0, h)) / 2;
            setPadding(x, y + step, x, y - step);
            int gap = Math.max(0, Math.min(dp(28), h / 10));
            card.setPadding(dp(12), gap, dp(12), gap);
            super.onMeasure(widthSpec, heightSpec);
        }
    }
}
