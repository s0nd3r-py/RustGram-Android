/**
 * This file is part of RustGram for Android.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 *
 * Repository: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.core.updater;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.formatString;
import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DocumentObject;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.SvgHelper;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.BottomSheet;
import org.telegram.ui.ActionBar.SimpleTextView;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.Components.AnimatedTextView;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.ColoredImageSpan;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.TranslateAlert2;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalRecyclerView;
import org.telegram.ui.LaunchActivity;
import org.telegram.ui.Stories.recorder.ButtonWithCounterView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import uz.unnarsx.cherrygram.core.CherrygramLogger;
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig;
import uz.unnarsx.cherrygram.core.helpers.CGResourcesHelper;
import uz.unnarsx.cherrygram.helpers.ui.FontHelper;
import uz.unnarsx.cherrygram.preferences.AboutPreferencesEntry;

public class UpdaterBottomSheet extends BottomSheet implements UpdateHelper.DownloadListener {

    private final int currentVersionRow = 1;
    private final int buildTypeRow = 2;

    private Runnable stickerUpdateRunnable;
    private static final int NO_UPDATE_STICKER_NUM = 7;

    private static final int HEADER_ICON_SIZE_DP = 60;

    private static final String CHANGELOG_BLOCK_SEPARATOR = "\n\n";

    private BaseFragment fragment;
    private Theme.ResourcesProvider resourcesProvider;
    private ButtonWithCounterView checkUpdatesButton;
    private ButtonWithCounterView downloadButton;

    private final TLRPC.TL_help_appUpdate update;

    private final boolean available;
    private boolean isForce = false;

    private File downloadedApkFile = null;
    private boolean gpUpdateDownloaded = false;
    private boolean gpUpdateDownloading = false;
    private int gpDownloadProgress = 0;

    public UpdaterBottomSheet(BaseFragment fragment, Context context, Theme.ResourcesProvider resourcesProvider, boolean available, TLRPC.TL_help_appUpdate update) {
        super(context, false, resourcesProvider);

        this.available = available;
        this.update = update;

        if (fragment == null) fragment = LaunchActivity.getSafeLastFragment();

        this.fragment = fragment;
        this.resourcesProvider = resourcesProvider;

        setOpenNoDelay(true);
        fixNavigationBar();

        UniversalRecyclerView listView = new UniversalRecyclerView(fragment, this::fillItems, this::onClick, null) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                int maxHeight = (int) (AndroidUtilities.displaySize.y * 0.65F);
                int height = MeasureSpec.getSize(heightSpec);
                if (height > maxHeight) {
                    heightSpec = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST);
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        listView.setSections();
        setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray, resourcesProvider));

        LinearLayout container = new LinearLayout(getContext());
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(0, 0, 0, 0);

        if (available) {
            container.addView(addUpdateAvailableHeader(), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        } else {
            container.addView(addDefaultHeder(), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }

        container.addView(listView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f, Gravity.CENTER, 0, 0, 0, available ? -dp(2) : 0));

        container.addView(createBottomButtonsView(), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        setCustomView(container);

        if (available) {
            initOtaUpdater();
        }
    }

    public static void showAlert(BaseFragment fragment, boolean available, TLRPC.TL_help_appUpdate update) {
        UpdaterBottomSheet alert = new UpdaterBottomSheet(fragment, fragment.getContext(), fragment.getResourceProvider(), available, update);
        alert.setFragmentParams(fragment);
        if (fragment.getParentActivity() != null) {
            fragment.showDialog(alert);
        }
    }

    public void setFragmentParams(BaseFragment fragment) {
        this.fragment = fragment;
        this.resourcesProvider = fragment.getResourceProvider();
    }

    @Override
    public void onBackPressed() {
        if (!isForce) {
            if (attachedFragment == null) {
                super.onBackPressed();
            } else {
                dismiss();
            }
        }
    }

    @Override
    public void dismiss() {
        if (!isForce) {
            if (stickerUpdateRunnable != null) {
                AndroidUtilities.cancelRunOnUIThread(stickerUpdateRunnable);
            }
            unregisterOtaListener();
            super.dismiss();
        }
    }

    private void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        if (available) {
            addChangelogSection(items);
            applyForceUpdateFlagsIfNeeded();
        } else {
            addSettingsSection(items);
        }
    }

    private void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == currentVersionRow) {
            copyText(getString(R.string.UP_CurrentVersion) + ": " + CGResourcesHelper.getCherryVersion());
        } else if (item.id == buildTypeRow) {
            final String bType = CGResourcesHelper.getBuildType() + " | " + CGResourcesHelper.getAbiCode();
            copyText(getString(R.string.UP_BuildType) + ": " + bType);
        }
    }

    private LinearLayout createHeaderContainer() {
        LinearLayout header = new LinearLayout(getContext());
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), dp(8), dp(16), dp(8));
        return header;
    }

    private View createHeader(View icon, CharSequence title, CharSequence subtitle) {
        LinearLayout header = createHeaderContainer();

        header.addView(icon, LayoutHelper.createLinear(HEADER_ICON_SIZE_DP, HEADER_ICON_SIZE_DP, Gravity.CENTER_VERTICAL, 0, 0, 12, 0));

        LinearLayout texts = new LinearLayout(getContext());
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);

        texts.addView(createHeaderTitleView(title.toString()), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 26));
        texts.addView(createHeaderSubtitleView(subtitle), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 18));

        header.addView(texts, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        return header;
    }

    private View addUpdateAvailableHeader() {
        setCanDismissWithSwipe(false);
        setCanDismissWithTouchOutside(false);

        String subtitle = getString(R.string.CG_AppName) + " " + update.build_flavor + " " + update.version + " | " + update.release_date;
        return createHeader(createUpdateStickerView(), getString(R.string.UP_UpdateAvailable), subtitle);
    }

    private View addDefaultHeder() {
        return createHeader(createStaticStickerView(NO_UPDATE_STICKER_NUM), getString(R.string.UP_Category_Updates), AboutPreferencesEntry.getLastCheckUpdateTime());
    }

    private View createBottomButtonsView() {
        LinearLayout container = new LinearLayout(getContext());
        container.setOrientation(LinearLayout.VERTICAL);

        LinearLayout buttonsView = new LinearLayout(getContext());
        buttonsView.setOrientation(LinearLayout.HORIZONTAL);
        buttonsView.setPadding(dp(4), available ? dp(12) : dp(8), dp(4), dp(12));
        buttonsView.setGravity(Gravity.CENTER_VERTICAL);

        if (available) {
            addDownloadButton(buttonsView);
        } else {
            addCheckUpdatesButton(buttonsView);
        }

        addSecondaryButtons(buttonsView);

        container.addView(buttonsView, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        if (available && !isForce) {
            container.addView(createScheduleLaterButtonWrapper(), LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        }
        return container;
    }

    private View createUpdateStickerView() {
        if (update.sticker == null) {
            return createRandomStickerView();
        }

        BackupImageView imageView = new BackupImageView(getContext());
        SvgHelper.SvgDrawable svgThumb = DocumentObject.getSvgThumb(update.sticker.thumbs, Theme.key_windowBackgroundGray, 1.0f);
        if (svgThumb != null) {
            imageView.setImage(ImageLocation.getForDocument(update.sticker), "250_250", svgThumb, 0, "update");
        } else {
            TLRPC.PhotoSize thumb = FileLoader.getClosestPhotoSizeWithSize(update.sticker.thumbs, 90);
            ImageLocation imageLocation = ImageLocation.getForDocument(thumb, update.sticker);
            imageView.setImage(ImageLocation.getForDocument(update.sticker), "250_250", imageLocation, null, 0, "update");
        }
        return imageView;
    }

    private View createRandomStickerView() {
        return createStaticStickerView(NO_UPDATE_STICKER_NUM);
    }

    private View createStaticStickerView(int stickerNum) {
        android.widget.ImageView imageView = new android.widget.ImageView(getContext());
        imageView.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        imageView.setImageDrawable(new uz.unnarsx.cherrygram.preferences.cells.LauncherIconDrawable(
                getContext(),
                org.telegram.ui.LauncherIconController.getCurrentIcon(),
                dp(HEADER_ICON_SIZE_DP)
        ));
        return imageView;
    }

    private SimpleTextView createHeaderTitleView(String text) {
        SimpleTextView titleView = new SimpleTextView(getContext());
        titleView.setTextSize(20);
        titleView.setTypeface(FontHelper.createTypeface2(FontHelper.TYPEFACE_GILROY_EXTRABOLD));
        titleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider));
        titleView.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        titleView.setText(text);
        return titleView;
    }

    private AnimatedTextView createHeaderSubtitleView(CharSequence text) {
        AnimatedTextView subtitleView = new AnimatedTextView(getContext(), true, true, false);
        subtitleView.setAnimationProperties(0.7f, 0, 450, CubicBezierInterpolator.EASE_OUT_QUINT);
        subtitleView.setIgnoreRTL(!LocaleController.isRTL);
        subtitleView.adaptWidth = false;
        subtitleView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText, resourcesProvider));
        subtitleView.setTextSize(dp(13));
        subtitleView.setTypeface(AndroidUtilities.bold());
        subtitleView.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        subtitleView.setText(text);
        return subtitleView;
    }

    private void addChangelogSection(ArrayList<UItem> items) {
//        items.add(UItem.asShadow(null));
        if (update == null) return;
        List<ChangelogPart> parts = splitChangelogParts();
        for (int i = 0; i < parts.size(); i++) {
            ChangelogPart part = parts.get(i);

            if (!TextUtils.isEmpty(part.headerText)) {
                SpannableStringBuilder whatsNew = new SpannableStringBuilder(part.headerText);
                MessageObject.addEntitiesToText(whatsNew, part.headerEntities, false, true, false, false);
                MessageObject.replaceAnimatedEmoji(whatsNew, part.headerEntities, Theme.chat_namePaint.getFontMetricsInt());

                TextCell headerCell = new TextCell(getContext(), dp(5), false, false, resourcesProvider);
                headerCell.heightDp = dp(10);
                headerCell.textView.setTextSize(14);
                headerCell.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueHeader, resourcesProvider));
                headerCell.setText(whatsNew, false);
                items.add(UItem.asFullyCustom(headerCell));
            }

            items.add(UItem.asCustom(createChangelogScrollView(part)));

            if (i < parts.size() - 1) {
                UItem space = UItem.asSpace(dp(10));
                space.transparent = true;
                items.add(space);
//                items.add(UItem.asShadow(null));
            }
        }
    }

    private ScrollView createChangelogScrollView(ChangelogPart part) {
        TextView changelogTextView = createChangelogTextView(part);

        ScrollView changelogScrollView = new ScrollView(getContext());
        changelogScrollView.setVerticalScrollBarEnabled(false);

        changelogTextView.measure(
                View.MeasureSpec.makeMeasureSpec(AndroidUtilities.displaySize.x - AndroidUtilities.dp(46), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.UNSPECIFIED
        );
        int textHeight = changelogTextView.getMeasuredHeight();
        int maxHeight = (int) (AndroidUtilities.displaySize.y * 0.65F);

        LinearLayout.LayoutParams scrollParams = LayoutHelper.createLinear(
                LayoutHelper.MATCH_PARENT,
                LayoutHelper.WRAP_CONTENT,
                0,
                23, 0, 23, 8
        );
        scrollParams.height = Math.min(textHeight, maxHeight);
        changelogScrollView.setLayoutParams(scrollParams);
        changelogScrollView.addView(changelogTextView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        changelogScrollView.setPadding(35, 23, 23, 23);
        return changelogScrollView;
    }

    private TextView createChangelogTextView(ChangelogPart part) {
        TextView changelogTextView = new TextViewEffects(getContext());
        changelogTextView.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider));
        changelogTextView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        changelogTextView.setMovementMethod(new AndroidUtilities.LinkMovementMethodMy());
        changelogTextView.setLinkTextColor(Theme.getColor(Theme.key_dialogTextLink, resourcesProvider));
        changelogTextView.setLineSpacing(AndroidUtilities.dp(2), 1.0f);

        if (TextUtils.isEmpty(part.text)) {
            changelogTextView.setText(AndroidUtilities.replaceTags(LocaleController.getString(R.string.AppUpdateChangelogEmpty)));
        } else {
            SpannableStringBuilder builder;
            if (part.entities != null && !part.entities.isEmpty()) {
                builder = new SpannableStringBuilder(part.text);
                MessageObject.addEntitiesToText(builder, part.entities, false, true, false, false);
                MessageObject.replaceAnimatedEmoji(builder, part.entities, changelogTextView.getPaint().getFontMetricsInt());
                changelogTextView.setText(builder);
            } else {
                changelogTextView.setText(ChangelogRichFormatter.format(part.text, getContext(), resourcesProvider));
            }
        }
        return changelogTextView;
    }

    private List<ChangelogPart> splitChangelogParts() {
        String fullText = update.text;
        if (TextUtils.isEmpty(fullText)) {
            return Collections.singletonList(new ChangelogPart(null, null, "", null));
        }

        List<ChangelogPart> parts = new ArrayList<>();
        int lastIndex = 0;
        int separatorLength = CHANGELOG_BLOCK_SEPARATOR.length();

        while (true) {
            int nextSeparator = fullText.indexOf(CHANGELOG_BLOCK_SEPARATOR, lastIndex);
            String blockText;
            int blockEndIndex;

            if (nextSeparator < 0) {
                blockText = fullText.substring(lastIndex);
                blockEndIndex = fullText.length();
            } else {
                blockText = fullText.substring(lastIndex, nextSeparator);
                blockEndIndex = nextSeparator;
            }

            String headerText = null;
            String bodyText = blockText;
            int bodyAbsoluteStart = lastIndex;

            int lineBreakIndex = blockText.indexOf("\n");
            if (lineBreakIndex > 0) {
                String potentialHeader = blockText.substring(0, lineBreakIndex).trim();
                if (
                        potentialHeader.toLowerCase().contains("what's new")
                        || potentialHeader.toLowerCase().contains("changelog")
                        || potentialHeader.toLowerCase().contains("что нового")
                        || potentialHeader.toLowerCase().contains("список изменений")
                ) {
                    headerText = potentialHeader;
                    int bodyStartIndex = lineBreakIndex + 1;
                    bodyText = blockText.substring(bodyStartIndex);
                    bodyAbsoluteStart = lastIndex + bodyStartIndex;
                }
            }

            ArrayList<TLRPC.MessageEntity> headerEntities = new ArrayList<>();
            ArrayList<TLRPC.MessageEntity> bodyEntities = new ArrayList<>();

            if (update.entities != null) {
                for (TLRPC.MessageEntity entity : update.entities) {
                    if (headerText != null && entity.offset >= lastIndex && (entity.offset + entity.length) < bodyAbsoluteStart) {
                        headerEntities.add(cloneEntityWithOffset(entity, entity.offset - lastIndex));
                    } else if (entity.offset >= bodyAbsoluteStart && (entity.offset + entity.length) <= blockEndIndex) {
                        bodyEntities.add(cloneEntityWithOffset(entity, entity.offset - bodyAbsoluteStart));
                    }
                }
            }

            parts.add(new ChangelogPart(headerText, headerEntities, bodyText, bodyEntities));

            if (nextSeparator < 0) {
                break;
            }
            lastIndex = nextSeparator + separatorLength;
        }

        return parts;
    }

    private TLRPC.MessageEntity cloneEntityWithOffset(TLRPC.MessageEntity original, int newOffset) {
        try {
            NativeByteBuffer buffer = new NativeByteBuffer(original.getObjectSize());
            original.serializeToStream(buffer);
            buffer.position(0);
            int constructor = buffer.readInt32(true);
            TLRPC.MessageEntity clone = TLRPC.MessageEntity.TLdeserialize(buffer, constructor, true);
            buffer.reuse();
            clone.offset = newOffset;
            return clone;
        } catch (Exception e) {
            CherrygramLogger.e(e);
            return null;
        }
    }

    private record ChangelogPart(
            CharSequence headerText,
            ArrayList<TLRPC.MessageEntity> headerEntities,
            String text,
            ArrayList<TLRPC.MessageEntity> entities
    ) {}

    private void addDownloadButton(LinearLayout buttonsView) {
        downloadButton = new ButtonWithCounterView(getContext(), resourcesProvider).setRound();
        downloadButton.setFilled(true);
        downloadButton.setText(getDownloadButtonText(), true);
        downloadButton.setOnClickListener(v -> {
            if (gpUpdateDownloaded) {
                completeGooglePlayUpdate();
            } else if (!gpUpdateDownloading) {
                startGooglePlayUpdate();
            }
        });

        buttonsView.addView(downloadButton, flexButtonLayoutParams());
    }

    private void applyForceUpdateFlagsIfNeeded() {
        if (update.can_not_skip) {
            setCancelable(false);
            isForce = true;
            CherrygramCoreConfig.INSTANCE.setAutoOTA(true);
        }
        CherrygramCoreConfig.INSTANCE.setForceFound(update.can_not_skip);
    }

    private StringBuilder getDownloadButtonText() {
        StringBuilder sb = new StringBuilder();

        if (gpUpdateDownloaded) {
            sb.append(getString(R.string.AppUpdateNow));
        } else if (gpUpdateDownloading) {
            sb.append(formatString(R.string.AppUpdateDownloading, gpDownloadProgress));
        } else {
            sb.append(getString(R.string.AppUpdateDownloadNow));
        }
        return sb;
    }

    private FrameLayout createScheduleLaterButtonWrapper() {
        ButtonWithCounterView scheduleButton = new ButtonWithCounterView(getContext(), resourcesProvider);
        scheduleButton.setFilled(false);
        scheduleButton.setText(getString(R.string.AppUpdateRemindMeLater), false);
        scheduleButton.setOnClickListener(v -> {
            dismiss();

            SharedConfig.lastUpdateCheckTime = System.currentTimeMillis();
            SharedConfig.pendingAppUpdate = null;
            SharedConfig.saveConfig();
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.appUpdateAvailable);
        });

        FrameLayout wrapper = new FrameLayout(getContext());
        wrapper.setPadding(dp(16), dp(8), dp(16), dp(8));
        wrapper.addView(scheduleButton, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 25, Gravity.CENTER));
        return wrapper;
    }

    private void addSettingsSection(ArrayList<UItem> items) {
        String buildType = CGResourcesHelper.getBuildType() + " | " + CGResourcesHelper.getAbiCode();

        items.add(UItem.asShadow(null));
        items.add(UItem.asButton(currentVersionRow, R.drawable.msg_info, getString(R.string.UP_CurrentVersion), CGResourcesHelper.getCherryVersion()));
        items.add(UItem.asButton(buildTypeRow, R.drawable.msg_customize, getString(R.string.UP_BuildType), buildType));
        items.add(UItem.asShadow(null));

        if (CherrygramCoreConfig.isDevBuild()) {
            items.add(UItem.asCustom(createInstallBetasCell()));
        }
        items.add(UItem.asCustom(createCheckOnLaunchCell()));
        items.add(UItem.asShadow(null));
    }

    private TextCell createInstallBetasCell() {
        TextCell installBetas = new TextCell(getContext(), 23, false, true, resourcesProvider);
        installBetas.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector, resourcesProvider), 100, 0));
        installBetas.setTextAndCheckAndIcon(getString(R.string.UP_InstallBetas), CherrygramCoreConfig.INSTANCE.getInstallBetas(), R.drawable.test_tube_solar, false);
        installBetas.setOnClickListener(v -> {
            CherrygramCoreConfig.INSTANCE.setInstallBetas(!CherrygramCoreConfig.INSTANCE.getInstallBetas());
            installBetas.setChecked(!installBetas.isChecked());
            checkUpdatesButton.callOnClick();
        });
        return installBetas;
    }

    private TextCell createCheckOnLaunchCell() {
        TextCell checkOnLaunch = new TextCell(getContext(), 23, false, true, resourcesProvider);
        checkOnLaunch.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector, resourcesProvider), 100, 0));
        checkOnLaunch.setTextAndCheckAndIcon(getString(R.string.UP_Auto_OTA), CherrygramCoreConfig.INSTANCE.getAutoOTA(), R.drawable.msg_retry, false);
        checkOnLaunch.setOnClickListener(v -> {
            CherrygramCoreConfig.INSTANCE.setAutoOTA(!CherrygramCoreConfig.INSTANCE.getAutoOTA());
            checkOnLaunch.setChecked(!checkOnLaunch.isChecked());
        });
        return checkOnLaunch;
    }

    private void addCheckUpdatesButton(LinearLayout buttonsView) {
        checkUpdatesButton = new ButtonWithCounterView(getContext(), resourcesProvider).setRound();
        checkUpdatesButton.text.setAnimationProperties(.7f, 0, 500, CubicBezierInterpolator.EASE_OUT_QUINT);
        checkUpdatesButton.setText(getString(R.string.UP_CheckForUpdates), true);
        checkUpdatesButton.setOnClickListener(v -> onCheckUpdatesClick());

        buttonsView.addView(checkUpdatesButton, flexButtonLayoutParams());
    }

    private void onCheckUpdatesClick() {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append("+ ");
        sb.setSpan(new ColoredImageSpan(Objects.requireNonNull(ContextCompat.getDrawable(getContext(), R.drawable.msg_retry_solar))), 0, 1, 0);
        checkUpdatesButton.setText(sb, true);
        SharedConfig.lastUpdateCheckTime = System.currentTimeMillis();

        if (fragment != null && fragment.getParentActivity() instanceof LaunchActivity launchActivity) {
            launchActivity.checkAppUpdate(true, new Browser.Progress() {
                @Override
                public void end() {
                    checkUpdatesButton.setText(getString(R.string.UP_CheckForUpdates), true);
                    if (SharedConfig.isAppUpdateAvailable()) {
                        dismiss();
                    } else {
                        BulletinFactory.of(getContainer(), resourcesProvider).createErrorBulletin(getString(R.string.YourVersionIsLatest)).show();
                    }
                }
            });
        } else {
            UpdateHelper.getInstance().checkNewVersionAvailable((serverRes, error) -> {
                checkUpdatesButton.setText(getString(R.string.UP_CheckForUpdates), true);
                if (serverRes != null) {
                    SharedConfig.setNewAppVersionAvailable(serverRes);
                    NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.appUpdateAvailable);
                    dismiss();
                    UpdaterBottomSheet.showAlert(fragment, true, serverRes);
                } else {
                    String msg = !TextUtils.isEmpty(error) ? error : getString(R.string.YourVersionIsLatest);
                    BulletinFactory.of(getContainer(), resourcesProvider).createErrorBulletin(msg).show();
                }
            });
        }
    }

    private void addSecondaryButtons(LinearLayout buttonsView) {
        LinearLayout.LayoutParams secondaryButtonParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        secondaryButtonParams.rightMargin = dp(8);

        if (available) {
            buttonsView.addView(createTranslateButton(), secondaryButtonParams);
        }

        ButtonWithCounterView apkButton = createApkButton();
        buttonsView.addView(apkButton, secondaryButtonParams);
    }

    private ButtonWithCounterView createTranslateButton() {
        ButtonWithCounterView translateButton = new ButtonWithCounterView(getContext(), resourcesProvider).setRound();
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append("+");
        sb.setSpan(new ColoredImageSpan(ContextCompat.getDrawable(getContext(), R.drawable.msg_translate_filled_solar)), 0, 1, 0);
        translateButton.setText(sb, false);
        translateButton.setOnClickListener(v -> onTranslateClick());
        return translateButton;
    }

    private void onTranslateClick() {
        String fromLang = "en";
        String toLang = TranslateAlert2.getToLanguage();

        TranslateAlert2.showAlert(getContext(), fragment, currentAccount, fromLang, toLang, update.text, update.entities, false, span -> {
            if (span != null) {
                Browser.openUrl(getContext(), span.getURL());
                return true;
            }
            return false;
        }, () -> {
            if (isForce) return;
            AndroidUtilities.runOnUIThread(() -> UpdaterBottomSheet.showAlert(fragment, true, SharedConfig.pendingAppUpdate), 200);
        });
    }

    private ButtonWithCounterView createApkButton() {
        ButtonWithCounterView apkButton = new ButtonWithCounterView(getContext(), resourcesProvider).setRound();
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append("+");
        sb.setSpan(new ColoredImageSpan(ContextCompat.getDrawable(getContext(), R.drawable.msg_folders_channels_solar)), 0, 1, 0);
        apkButton.setText(sb, false);
        apkButton.setOnClickListener(v -> openApkChannel());
        return apkButton;
    }

    private void openApkChannel() {
        dismiss();
        String url = (update != null && !TextUtils.isEmpty(update.url)) ? update.url : UpdateHelper.GITHUB_RELEASES_URL;
        Browser.openUrl(getContext(), url);
    }

    private LinearLayout.LayoutParams flexButtonLayoutParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(48), 1f);
        params.rightMargin = dp(8);
        params.leftMargin = dp(8);
        return params;
    }

    private void copyText(CharSequence text) {
        AndroidUtilities.addToClipboard(text);
        BulletinFactory.of(getContainer(), resourcesProvider).createCopyBulletin(getString(R.string.TextCopied)).show();
    }

    private void initOtaUpdater() {
        UpdateHelper helper = UpdateHelper.getInstance();
        helper.addDownloadListener(this);
        downloadedApkFile = helper.getDownloadedUpdateFile(update);
        gpUpdateDownloaded = downloadedApkFile != null;
        gpUpdateDownloading = helper.isDownloading();
        gpDownloadProgress = helper.getDownloadProgress();
        updateDownloadButton();
    }

    @Override
    public void onDownloadStateChanged(boolean downloading, int progress, File downloadedFile, String error) {
        gpUpdateDownloading = downloading;
        gpDownloadProgress = progress;
        if (downloadedFile != null) {
            downloadedApkFile = downloadedFile;
            gpUpdateDownloaded = true;
        }
        updateDownloadButton();
        if (!TextUtils.isEmpty(error)) {
            BulletinFactory.of(getContainer(), resourcesProvider).createErrorBulletin(error).show();
        }
    }

    private void updateDownloadButton() {
        if (downloadButton == null) {
            return;
        }
        downloadButton.setText(getDownloadButtonText(), true);
    }

    private void startGooglePlayUpdate() {
        if (update == null || TextUtils.isEmpty(update.url)) {
            BulletinFactory.of(getContainer(), resourcesProvider).createErrorBulletin(getString(R.string.YourVersionIsLatest)).show();
            return;
        }
        if (update.url.toLowerCase(java.util.Locale.US).contains(".apk")) {
            UpdateHelper.getInstance().downloadUpdateApk(update);
        } else {
            Browser.openUrl(getContext(), update.url);
        }
    }

    private void completeGooglePlayUpdate() {
        if (downloadedApkFile == null) {
            downloadedApkFile = UpdateHelper.getInstance().getDownloadedUpdateFile(update);
        }
        if (downloadedApkFile != null && ApplicationLoader.applicationLoaderInstance != null) {
            if (!ApplicationLoader.applicationLoaderInstance.checkApkInstallPermissions(getContext())) {
                return;
            }
            if (fragment != null && fragment.getParentActivity() != null) {
                ApplicationLoader.applicationLoaderInstance.openApkInstallFile(fragment.getParentActivity(), downloadedApkFile);
            }
        }
    }

    private void unregisterOtaListener() {
        UpdateHelper.getInstance().removeDownloadListener(this);
    }

}