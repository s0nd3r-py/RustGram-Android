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

package uz.unnarsx.cherrygram.core.firebase.crashlytics;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.app.Activity;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.LauncherIconController;
import org.telegram.ui.Stories.recorder.ButtonWithCounterView;

import uz.unnarsx.cherrygram.core.firebase.FirebaseAnalyticsHelper;
import uz.unnarsx.cherrygram.core.helpers.AppRestartHelper;
import uz.unnarsx.cherrygram.helpers.ui.OnceBottomSheetHelper;
import uz.unnarsx.cherrygram.preferences.cells.LauncherIconDrawable;

public class CrashReportBottomSheet extends OnceBottomSheetHelper {

    public CrashReportBottomSheet(BaseFragment fragment) {
        super(fragment.getParentActivity(), false);

        final Activity activity = fragment.getParentActivity();
        final int textColor = Theme.getColor(Theme.key_dialogTextBlack, resourcesProvider);
        final int subColor = Theme.getColor(Theme.key_dialogTextGray2, resourcesProvider);
        final int cardBg = ColorUtils.setAlphaComponent(textColor, Theme.isCurrentThemeDark() ? 18 : 10);

        FrameLayout frameLayout = new FrameLayout(activity);
        LinearLayout linearLayout = new LinearLayout(activity);
        linearLayout.setOrientation(LinearLayout.VERTICAL);
        linearLayout.setPadding(dp(20), dp(16), dp(20), dp(16));
        frameLayout.addView(linearLayout, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        ImageView imageView = new ImageView(activity);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        android.graphics.Bitmap customIcon = me.s0nd3r.rustgram.core.RustCustomIconManager.isCustomIconActive()
                ? me.s0nd3r.rustgram.core.RustCustomIconManager.loadBitmap(256)
                : null;
        if (customIcon != null) {
            imageView.setImageBitmap(customIcon);
            imageView.setClipToOutline(true);
            imageView.setBackground(Theme.createRoundRectDrawable(dp(18), 0));
        } else {
            Drawable activeIcon = null;
            try {
                LauncherIconController.LauncherIcon currentIcon = LauncherIconController.getCurrentIcon();
                if (currentIcon != null) {
                    activeIcon = new LauncherIconDrawable(activity, currentIcon, dp(76));
                }
            } catch (Throwable ignored) {
            }
            if (activeIcon == null) {
                activeIcon = ContextCompat.getDrawable(activity, R.drawable.cg_logo_notch);
            }
            imageView.setImageDrawable(activeIcon);
        }
        linearLayout.addView(imageView, LayoutHelper.createLinear(76, 76, Gravity.CENTER_HORIZONTAL, 0, 8, 0, 14));

        TextView title = new TextView(activity);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        title.setTextColor(textColor);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        title.setTypeface(AndroidUtilities.bold());
        title.setText(getString(R.string.CG_AppCrashed));
        linearLayout.addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 8));

        TextView description = new TextView(activity);
        description.setGravity(Gravity.CENTER_HORIZONTAL);
        description.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        description.setTextColor(subColor);
        description.setLineSpacing(dp(2), 1.0f);
        description.setText(getString(R.string.CG_AppCrashedDesc));
        linearLayout.addView(description, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 4, 0, 4, 16));

        String preview = Crashlytics.getReportMessage();
        if (!TextUtils.isEmpty(preview)) {
            TextView metaView = new TextView(activity);
            metaView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
            metaView.setTextColor(subColor);
            metaView.setMaxLines(4);
            metaView.setEllipsize(TextUtils.TruncateAt.END);
            metaView.setPadding(dp(12), dp(10), dp(12), dp(10));
            metaView.setBackground(Theme.createRoundRectDrawable(dp(12), cardBg));
            metaView.setText(preview.trim());
            linearLayout.addView(metaView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 0, 0, 16));
        }

        ButtonWithCounterView sendLogsButton = new ButtonWithCounterView(getContext(), resourcesProvider);
        sendLogsButton.setRound();
        sendLogsButton.setText(getString(R.string.DebugSendLogs));
        sendLogsButton.setOnClickListener(view -> Crashlytics.sendCrashLogs(activity, this));
        linearLayout.addView(sendLogsButton, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 48, 0, 0, 0, 10));

        LinearLayout secondaryRow = new LinearLayout(activity);
        secondaryRow.setOrientation(LinearLayout.HORIZONTAL);

        TextView copyButton = createSecondaryButton(activity, getString(R.string.Copy), cardBg, textColor);
        copyButton.setOnClickListener(view -> {
            AndroidUtilities.addToClipboard(Crashlytics.getReportMessage() + "\n\n#crash");
            BulletinFactory.of(fragment).createCopyBulletin(getString(R.string.CG_ReportDetailsCopied)).show();
        });
        secondaryRow.addView(copyButton, LayoutHelper.createLinear(0, 44, 1f, 0, 0, 6, 0));

        TextView restartButton = createSecondaryButton(activity, getString(R.string.CG_Restart), cardBg, textColor);
        restartButton.setOnClickListener(view -> AppRestartHelper.restartApp(activity));
        secondaryRow.addView(restartButton, LayoutHelper.createLinear(0, 44, 1f, 6, 0, 0, 0));

        linearLayout.addView(secondaryRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 0, 0, 0, 10));

        TextView cancelButton = new TextView(activity);
        cancelButton.setGravity(Gravity.CENTER);
        cancelButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        cancelButton.setTypeface(AndroidUtilities.bold());
        cancelButton.setTextColor(subColor);
        cancelButton.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(12), 0, ColorUtils.setAlphaComponent(textColor, 20)));
        cancelButton.setText(getString(R.string.Cancel));
        cancelButton.setOnClickListener(view -> {
            dismiss();
            Crashlytics.deleteCrashLogs();
        });
        linearLayout.addView(cancelButton, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 42, 0, 0, 0, 2));

        ScrollView scrollView = new ScrollView(activity);
        scrollView.addView(frameLayout);
        setCustomView(scrollView);

        FirebaseAnalyticsHelper.INSTANCE.trackEventWithEmptyBundle("crash_screen");
    }

    private static TextView createSecondaryButton(Activity activity, CharSequence label, int bgColor, int textColor) {
        TextView btn = new TextView(activity);
        btn.setGravity(Gravity.CENTER);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        btn.setTypeface(AndroidUtilities.bold());
        btn.setTextColor(textColor);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(12), bgColor, ColorUtils.setAlphaComponent(textColor, 34)));
        btn.setText(label);
        return btn;
    }

    public static void checkBottomSheet(BaseFragment fragment) {
        try {
            CrashReportBottomSheet dialog = new CrashReportBottomSheet(fragment);
            dialog.setCancelable(false);
            dialog.show();
        } catch (Exception ignored) {
        }
    }

}
