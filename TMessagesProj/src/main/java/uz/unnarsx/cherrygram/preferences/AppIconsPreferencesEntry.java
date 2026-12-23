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

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.ui.Cells.AppIconsSelectorCell;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.Components.Bulletin;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.LauncherIconController;
import org.telegram.ui.LauncherIconController.LauncherIcon;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import me.s0nd3r.rustgram.core.RustCustomIconManager;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

public class AppIconsPreferencesEntry extends BaseCGPreferencesEntry {
    private static final int REQ_PICK_CUSTOM_ICON = 7915;
    private static final int APPLY = 1, CHOOSE = 2, PIN = 3, REMOVE = 4;
    private final Rect selectorBounds = new Rect();
    private IconPickerSelection<LauncherIcon> selection;
    private AppIconsSelectorCell selector;
    private Bitmap customIcon;
    private boolean busy;
    private int customIconRevision;

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.AppIcon);
    }

    @Override
    protected String getKey() {
        return DeeplinkHelper.DeepLinksRepo.CG_App_Icon;
    }

    @Override
    public View createView(Context context) {
        List<LauncherIcon> icons = Build.VERSION.SDK_INT < 27
                ? new ArrayList<>(Arrays.asList(LauncherIcon.CHERRY, LauncherIcon.PREMIUM, LauncherIcon.TURBO))
                : new ArrayList<>(Arrays.asList(LauncherIcon.values()));
        // Older installations can still resolve the retired alias.
        icons.remove(LauncherIcon.NOX);
        selection = new IconPickerSelection<>(icons, LauncherIconController.getCurrentIcon(),
                selection == null ? null : selection.preview());
        selector = new AppIconsSelectorCell(context, this, getCurrentAccount(), icons, selection.preview(), icon -> {
            if (selection.select(icon)) updateRows(true);
        });
        selector.setOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (recyclerView != selector) return;
                boolean enabled = selection.canApply();
                selection.setScrolling(newState != RecyclerView.SCROLL_STATE_IDLE);
                if (enabled != selection.canApply()) {
                    recyclerView.post(() -> {
                        if (!isFinished && recyclerView == selector) updateRows(true);
                    });
                }
            }
        });
        if (!busy) updateCustomIcon(0, null);
        return super.createView(context);
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(SettingsHelper.asCustomWithBackground(selector, LayoutHelper.WRAP_CONTENT));
        items.add(UItem.asButton(APPLY, getString(R.string.Apply), getString(selection.preview().title))
                .accent().setEnabled(selection.canApply() && !busy));
        items.add(UItem.asShadow(null));
        items.add(UItem.asHeader(getString(R.string.RG_CompactCustomIcon)));
        if (customIcon == null) {
            items.add(UItem.asButton(CHOOSE, R.drawable.msg_gallery, getString(R.string.RG_CompactChooseIcon)).setEnabled(!busy));
        } else {
            Bitmap image = customIcon;
            UItem replace = UItem.asButton(CHOOSE, getString(R.string.RG_CompactReplaceIcon)).setEnabled(!busy);
            replace.object = image;
            items.add(replace.onBind(view -> {
                BitmapDrawable thumbnail = new BitmapDrawable(view.getResources(), image) {
                    @Override public int getIntrinsicWidth() { return dp(30); }
                    @Override public int getIntrinsicHeight() { return dp(30); }
                };
                ((TextCell) view).setTextAndValueDrawable(replace.text, thumbnail, true);
            }));
            items.add(UItem.asButton(PIN, getString(R.string.AddShortcut)).accent().setEnabled(!busy));
            items.add(UItem.asButton(REMOVE, getString(R.string.RG_CompactRemoveIcon)).red().setEnabled(!busy));
        }
        items.add(UItem.asShadow(getString(R.string.RG_CompactShortcutInfo)));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (busy || getParentActivity() == null) return;
        if (item.id == APPLY && selection.canApply()) {
            if (selection.apply(LauncherIconController::trySetIcon)) {
                RustCustomIconManager.setCustomIconActive(false);
                updateRows(true);
                NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.showBulletin,
                        Bulletin.TYPE_APP_ICON, selection.active());
            } else {
                showError(R.string.ErrorOccurred);
            }
        } else if (item.id == CHOOSE) {
            pickImage();
        } else if (item.id == PIN && customIcon != null) {
            if (!RustCustomIconManager.requestPinShortcut(getParentActivity(), getString(R.string.CG_AppName), customIcon)) {
                showError(R.string.RG_CompactPinUnavailable);
            }
        } else if (item.id == REMOVE) {
            updateCustomIcon(REMOVE, null);
        }
    }

    private void pickImage() {
        if (busy || getParentActivity() == null) return;
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("image/*");
            startActivityForResult(intent, REQ_PICK_CUSTOM_ICON);
        } catch (RuntimeException e) {
            showError(R.string.ErrorOccurred);
        }
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_PICK_CUSTOM_ICON && resultCode == Activity.RESULT_OK
                && data != null && data.getData() != null && !isFinished) {
            updateCustomIcon(CHOOSE, data.getData());
        }
    }

    private void updateCustomIcon(int action, Uri uri) {
        final int revision = ++customIconRevision;
        busy = true;
        if (action != 0) updateRows(true);
        // Serialize imports with deletion and the initial read, including across recreation.
        Utilities.themeQueue.postRunnable(() -> {
            boolean ok = action == CHOOSE ? RustCustomIconManager.importFromUri(ApplicationLoader.applicationContext, uri)
                    : action != REMOVE || RustCustomIconManager.clearCustomIcon();
            Bitmap bitmap = RustCustomIconManager.loadBitmap(192);
            AndroidUtilities.runOnUIThread(() -> {
                if (revision != customIconRevision) return;
                busy = false;
                if (isFinished || getContext() == null) return;
                customIcon = bitmap;
                updateRows(true);
                if (!ok) showError(action == CHOOSE ? R.string.RG_CompactIconInvalid : R.string.ErrorOccurred);
            });
        });
    }

    private void showError(int message) {
        if (!isPaused() && !isFinished) BulletinFactory.of(this).createErrorBulletin(getString(message)).show();
    }

    @Override
    public boolean isSwipeBackEnabled(MotionEvent event) {
        return event == null || selector == null || !selector.getGlobalVisibleRect(selectorBounds)
                || !selectorBounds.contains((int) event.getRawX(), (int) event.getRawY());
    }
}
