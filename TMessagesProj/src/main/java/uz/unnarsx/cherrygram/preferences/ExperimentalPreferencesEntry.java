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

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.view.View;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ImageLoader;
import org.telegram.messenger.R;
import org.telegram.messenger.SharedConfig;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.TableView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.LaunchActivity;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;

import uz.unnarsx.cherrygram.camera.CameraXUtils;
import uz.unnarsx.cherrygram.core.configs.CherrygramCameraConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramDebugConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramExperimentalConfig;
import uz.unnarsx.cherrygram.core.configs.CherrygramFirebaseConfig;
import uz.unnarsx.cherrygram.core.firebase.FirebaseAnalyticsHelper;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.core.memory.MemoryMonitor;
import uz.unnarsx.cherrygram.core.memory.MemoryStressTest;
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

public class ExperimentalPreferencesEntry extends BaseCGPreferencesEntry {

    private final int oomSectionRow = 1;
    private final int cleanupHeapRow = 2;
    private final int restartPopupRow = 3;
    private final int testOOMNotificationRow = 4;
    private boolean expandedOomSectionRow = false;

    private final int toastRpcRow = 5;
    private final int oldTimeStyleRow = 6;
    private final int safeStarsRow = 7;
    private final int safeSurfRow = 8;
    private final int performanceClassRow = 9;
    private final int fixCallsNotifRow = 10;

    private final int replacePunctuationRow = 11;
    private final int editTextFixRow = 12;
    private final int fixChineseKeyboardsRow = 13;
    private final int fixZoomSlider = 14;

    private final int audioSourceRow = 15;
    private final int sendMaxQualityRow = 16;
    private final int playGifAsVideoRow = 17;
    private final int hideTimestampRow = 18;

    private static final Set<String> OOM_SECTION_SLUG = Set.of(
            "cleanupHeap",
            "oomPopup",
            "oomThreshold",
            "testOOMNotification"
    );

    private static final long REFRESH_INTERVAL_MS = CherrygramExperimentalConfig.INSTANCE.getOomHandlerPopup() ? 1000L : 200L;

    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (CherrygramExperimentalConfig.INSTANCE.getUse_CG_OOMHandler()) {
                if (expandedOomSectionRow && listView != null && listView.adapter != null) {
                    updateRows(false);
                }
                AndroidUtilities.runOnUIThread(this, REFRESH_INTERVAL_MS);
            }
        }
    };

    @Override
    protected CharSequence getTitle() {
        FirebaseAnalyticsHelper.INSTANCE.trackEventWithEmptyBundle("experimental_preferences_screen");
        return getString(R.string.EP_Category_Experimental);
    }

    @Override
    protected String getKey() {
        return DeeplinkHelper.DeepLinksRepo.CG_Experimental;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (CherrygramExperimentalConfig.INSTANCE.getUse_CG_OOMHandler()) {
            AndroidUtilities.runOnUIThread(refreshRunnable, REFRESH_INTERVAL_MS);
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        AndroidUtilities.cancelRunOnUIThread(refreshRunnable);
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        AndroidUtilities.cancelRunOnUIThread(refreshRunnable);
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        MemoryMonitor monitor = CherrygramExperimentalConfig.INSTANCE.getUse_CG_OOMHandler() ? MemoryMonitor.getInstance() : null;
        if (monitor != null) {
            items.add(
                    SettingsHelper.asExpandableSwitch(
                            oomSectionRow,
                            R.drawable.msg2_data,
                            getString(R.string.RG_Exp_OomHandler),
                            " "
                    )
                    .setCollapsed(!expandedOomSectionRow)
                    .setClickCallback(v -> {
                        expandedOomSectionRow = !expandedOomSectionRow;
                        updateRows(true);
                    })
                    .hideCheckbox(true)
                    .slug("oomHandler")
            );
            if (expandedOomSectionRow) {
                items.add(UItem.asShadow(null));
                final TableView tableView = new TableView(getContext(), getResourceProvider());
                tableView.setPadding(dp(15), dp(10), dp(15), dp(10));

                tableView.addFullRow("Heap", true, true, 15, false);
                tableView.addRow("Max", monitor.getMaxMemoryMb() + " MB");
                tableView.addRow("Used", monitor.getUsedMemoryMb() + " MB");
                tableView.addRow("Usage (%)", String.format(Locale.US, "%.1f%%", monitor.getCurrentUsagePercent()));

                items.add(SettingsHelper.asCustomWithBackground(tableView));
                items.add(UItem.asButton(cleanupHeapRow, getString(R.string.RG_Exp_CleanupHeap))
                        .slug("cleanupHeap")
                );
                items.add(SettingsHelper.asSwitchCG(restartPopupRow, getString(R.string.CG_LowMemoryWarning))
                        .setChecked(CherrygramExperimentalConfig.INSTANCE.getOomHandlerPopup())
                        .slug("oomPopup")
                );
                items.add(UItem.asShadow(null));

                if (CherrygramExperimentalConfig.INSTANCE.getOomHandlerPopup()) {
                    items.add(UItem.asHeader(getString(R.string.CG_LowMemoryWarning)));
                    items.add(
                            UItem.asIntSlideView(
                                    1,
                                    CherrygramCoreConfig.isDevBuild() ? 10 : 85,
                                    (int) CherrygramExperimentalConfig.INSTANCE.getOomHandlerPopupThreshold(),
                                    97,
                                    val -> val + "%",
                                    val -> {
                                        monitor.updateWarningThresholdRatio(val);
                                        CherrygramExperimentalConfig.INSTANCE.setOomHandlerPopupThreshold(val);
                                    }
                            )
                            .slug("oomThreshold")
                    );
                    items.add(UItem.asShadow(null));
                }

                if (CherrygramCoreConfig.isDevBuild()) {
                    items.add(UItem.asHeader("Debug"));
                    items.add(UItem.asButton(testOOMNotificationRow, "Test OOM notification")
                            .slug("testOOMNotification")
                    );
                    items.add(UItem.asShadow(null));
                }
            } else {
                items.add(UItem.asShadow(null));
            }
        }

        items.add(UItem.asHeader(getString(R.string.LocalMiscellaneousCache)));
        if (!CherrygramCoreConfig.isStandaloneStableBuild() && !CherrygramCoreConfig.isPlayStoreBuild()) {
            items.add(SettingsHelper.asSwitchCG(toastRpcRow, "RPC Toast Errors")
                    .setChecked(CherrygramDebugConfig.INSTANCE.getShowRPCErrors())
                    .slug("toastRpcErrors")
            );
        }
        items.add(SettingsHelper.asSwitchCG(oldTimeStyleRow, getString(R.string.RG_Exp_OldTimeStyle), getString(R.string.RG_Exp_OldTimeStyle_Desc))
                .setChecked(CherrygramDebugConfig.INSTANCE.getOldTimeStyle())
                .slug("oldTimeStyle")
        );
        if (CherrygramCoreConfig.isDevBuild()) {
            items.add(SettingsHelper.asSwitchCG(safeStarsRow, "SafeStars")
                    .setChecked(CherrygramFirebaseConfig.INSTANCE.getAllowSafeStars())
                    .slug("safeStars")
            );
            items.add(SettingsHelper.asSwitchCG(safeSurfRow, "SafeSurf")
                    .setChecked(CherrygramFirebaseConfig.INSTANCE.getAllowSafeSurf())
                    .slug("safeSurf")
            );
        }
        items.add(UItem.asButton(performanceClassRow, getString(R.string.RG_Exp_PerfClass), SharedConfig.performanceClassName(SharedConfig.getDevicePerformanceClass()))
                .slug("performanceClass")
        );
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            items.add(UItem.asButton(fixCallsNotifRow, getString(R.string.RG_Exp_FixCallsNotif))
                    .slug("fixCalls")
            );
        }
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.FilterChats)));
        items.add(SettingsHelper.asSwitchCG(replacePunctuationRow, getString(R.string.RG_Exp_ReplacePunct), getString(R.string.RG_Exp_ReplacePunct_Desc))
                .setChecked(CherrygramDebugConfig.INSTANCE.getReplacePunctuationMarks())
                .slug("replacePunctuation")
        );
        items.add(SettingsHelper.asSwitchCG(editTextFixRow, getString(R.string.RG_Exp_EditTextFix), getString(R.string.RG_Exp_EditTextFix_Desc))
                .setChecked(CherrygramDebugConfig.INSTANCE.getEditTextSuggestionsFix())
                .slug("editTextSuggestionsFix")
        );
        items.add(SettingsHelper.asSwitchCG(fixChineseKeyboardsRow, getString(R.string.RG_Exp_FixChineseKbd), getString(R.string.RG_Exp_FixChineseKbd_Desc))
                .setChecked(CherrygramDebugConfig.INSTANCE.getFixChineseKeyboards())
                .slug("fixChineseKeyboards")
        );
        if (CameraXUtils.isCurrentCameraCameraX()) {
            items.add(SettingsHelper.asSwitchCG(fixZoomSlider, getString(R.string.RG_Exp_FixZoom), getString(R.string.RG_Exp_FixZoom_Desc))
                    .setChecked(CherrygramCameraConfig.INSTANCE.getFixZoomSlider())
                    .slug("fixZoomSlider")
            );
        }
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.CP_Header_Record)));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            items.add(UItem.asButton(audioSourceRow, getString(R.string.RG_Exp_AudioSource), getAudioSourceValue())
                    .slug("audioSource")
            );
        }
        items.add(SettingsHelper.asSwitchCG(sendMaxQualityRow, getString(R.string.RG_Exp_SendMaxQuality), getString(R.string.RG_Exp_SendMaxQuality_Desc))
                .setChecked(CherrygramDebugConfig.INSTANCE.getSendVideosAtMaxQuality())
                .slug("sendVideosMaxQuality")
        );
        items.add(SettingsHelper.asSwitchCG(playGifAsVideoRow, getString(R.string.RG_Exp_PlayGifAsVideo))
                .setChecked(CherrygramDebugConfig.INSTANCE.getPlayGIFsAsVideos())
                .slug("playGifsAsVideos")
        );
        items.add(SettingsHelper.asSwitchCG(hideTimestampRow, getString(R.string.RG_Exp_HideTimestamp), getString(R.string.RG_Exp_HideTimestamp_Desc))
                .setChecked(CherrygramDebugConfig.INSTANCE.getHideVideoTimestamp())
                .slug("hideVideoTimestamp")
        );

        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == oomSectionRow) {
            expandedOomSectionRow = !expandedOomSectionRow;
            item.collapsed = !item.collapsed;

            updateRows(true);
        } else if (item.id == cleanupHeapRow) {
            ImageLoader.getInstance().clearMemory();

            AndroidUtilities.runOnUIThread(() -> {
                if (LaunchActivity.instance != null) {
                    LaunchActivity.instance.onLowMemory();
                }
            });

            System.gc();
        } else if (item.id == restartPopupRow) {
            CherrygramExperimentalConfig.INSTANCE.setOomHandlerPopup(!CherrygramExperimentalConfig.INSTANCE.getOomHandlerPopup());
            SettingsHelper.updateCheckState(view, CherrygramExperimentalConfig.INSTANCE.getOomHandlerPopup());

            if (listView != null && listView.adapter != null) {
                updateRows(true);
            }
        } else if (item.id == testOOMNotificationRow) {
            MemoryStressTest.fillHeapToTriggerMonitor();
        } else if (item.id == toastRpcRow) {
            CherrygramDebugConfig.INSTANCE.setShowRPCErrors(!CherrygramDebugConfig.INSTANCE.getShowRPCErrors());
            SettingsHelper.updateCheckState(view, CherrygramDebugConfig.INSTANCE.getShowRPCErrors());

            showRestartBulletin();
        } else if (item.id == oldTimeStyleRow) {
            CherrygramDebugConfig.INSTANCE.setOldTimeStyle(!CherrygramDebugConfig.INSTANCE.getOldTimeStyle());
            SettingsHelper.updateCheckState(view, CherrygramDebugConfig.INSTANCE.getOldTimeStyle());
        } else if (item.id == safeStarsRow) {
            CherrygramFirebaseConfig.INSTANCE.setAllowSafeStars(!CherrygramFirebaseConfig.INSTANCE.getAllowSafeStars());
            SettingsHelper.updateCheckState(view, CherrygramFirebaseConfig.INSTANCE.getAllowSafeStars());
        } else if (item.id == safeSurfRow) {
            CherrygramFirebaseConfig.INSTANCE.setAllowSafeSurf(!CherrygramFirebaseConfig.INSTANCE.getAllowSafeSurf());
            SettingsHelper.updateCheckState(view, CherrygramFirebaseConfig.INSTANCE.getAllowSafeSurf());
        } else if (item.id == performanceClassRow) {
            showPerformanceClassDialog(view);
        } else if (item.id == fixCallsNotifRow) {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT);
            intent.setData(Uri.parse("package:" + getContext().getPackageName()));
            getParentActivity().startActivity(intent);
        } else if (item.id == replacePunctuationRow) {
            CherrygramDebugConfig.INSTANCE.setReplacePunctuationMarks(!CherrygramDebugConfig.INSTANCE.getReplacePunctuationMarks());
            SettingsHelper.updateCheckState(view, CherrygramDebugConfig.INSTANCE.getReplacePunctuationMarks());

            showRestartBulletin();
        } else if (item.id == editTextFixRow) {
            CherrygramDebugConfig.INSTANCE.setEditTextSuggestionsFix(!CherrygramDebugConfig.INSTANCE.getEditTextSuggestionsFix());
            SettingsHelper.updateCheckState(view, CherrygramDebugConfig.INSTANCE.getEditTextSuggestionsFix());

            showRestartBulletin();
        } else if (item.id == fixChineseKeyboardsRow) {
            CherrygramDebugConfig.INSTANCE.setFixChineseKeyboards(!CherrygramDebugConfig.INSTANCE.getFixChineseKeyboards());
            SettingsHelper.updateCheckState(view, CherrygramDebugConfig.INSTANCE.getFixChineseKeyboards());

            showRestartBulletin();
        } else if (item.id == fixZoomSlider) {
            CherrygramCameraConfig.INSTANCE.setFixZoomSlider(!CherrygramCameraConfig.INSTANCE.getFixZoomSlider());
            SettingsHelper.updateCheckState(view, CherrygramCameraConfig.INSTANCE.getFixZoomSlider());
        } else if (item.id == audioSourceRow) {
            showAudioSourceDialog(() -> SettingsHelper.updateButtonValue(view, getAudioSourceValue()));
        } else if (item.id == sendMaxQualityRow) {
            CherrygramDebugConfig.INSTANCE.setSendVideosAtMaxQuality(!CherrygramDebugConfig.INSTANCE.getSendVideosAtMaxQuality());
            SettingsHelper.updateCheckState(view, CherrygramDebugConfig.INSTANCE.getSendVideosAtMaxQuality());
        } else if (item.id == playGifAsVideoRow) {
            CherrygramDebugConfig.INSTANCE.setPlayGIFsAsVideos(!CherrygramDebugConfig.INSTANCE.getPlayGIFsAsVideos());
            SettingsHelper.updateCheckState(view, CherrygramDebugConfig.INSTANCE.getPlayGIFsAsVideos());
        } else if (item.id == hideTimestampRow) {
            CherrygramDebugConfig.INSTANCE.setHideVideoTimestamp(!CherrygramDebugConfig.INSTANCE.getHideVideoTimestamp());
            SettingsHelper.updateCheckState(view, CherrygramDebugConfig.INSTANCE.getHideVideoTimestamp());
        }
    }

    @Override
    public void scrollToRow(String slug, Runnable unknown) {
        if (OOM_SECTION_SLUG.contains(slug) && !expandedOomSectionRow && CherrygramExperimentalConfig.INSTANCE.getUse_CG_OOMHandler()) {
            expandedOomSectionRow = true;
            updateRows(true);
        }
        super.scrollToRow(slug, unknown);
    }

    private void showPerformanceClassDialog(View view) {
        AlertDialog.Builder builder2 = new AlertDialog.Builder(getParentActivity(), getResourceProvider());
        builder2.setTitle(getString(R.string.RG_Exp_PerfClass));
        int currentClass = SharedConfig.getDevicePerformanceClass();
        int trueClass = SharedConfig.measureDevicePerformanceClass();
        builder2.setItems(new CharSequence[]{
                AndroidUtilities.replaceTags((currentClass == SharedConfig.PERFORMANCE_CLASS_HIGH ? "**HIGH**" : "HIGH") + (trueClass == SharedConfig.PERFORMANCE_CLASS_HIGH ? " (measured)" : "")),
                AndroidUtilities.replaceTags((currentClass == SharedConfig.PERFORMANCE_CLASS_AVERAGE ? "**AVERAGE**" : "AVERAGE") + (trueClass == SharedConfig.PERFORMANCE_CLASS_AVERAGE ? " (measured)" : "")),
                AndroidUtilities.replaceTags((currentClass == SharedConfig.PERFORMANCE_CLASS_LOW ? "**LOW**" : "LOW") + (trueClass == SharedConfig.PERFORMANCE_CLASS_LOW ? " (measured)" : ""))
        }, (dialog2, which2) -> {
            int newClass = 2 - which2;
            if (newClass == trueClass) {
                SharedConfig.overrideDevicePerformanceClass(-1);
            } else {
                SharedConfig.overrideDevicePerformanceClass(newClass);
            }

            SettingsHelper.updateButtonValue(view, SharedConfig.performanceClassName(SharedConfig.getDevicePerformanceClass()));

            showRestartBulletin();
        });
        builder2.setNegativeButton(getString(R.string.Cancel), null);
        builder2.show();
    }

    private void showAudioSourceDialog(Runnable runnable) {
        ArrayList<String> configStringKeys = new ArrayList<>();
        ArrayList<Integer> configValues = new ArrayList<>();

        configStringKeys.add("DEFAULT");
        configValues.add(CherrygramDebugConfig.AUDIO_SOURCE_DEFAULT);

        configStringKeys.add("CAMCORDER");
        configValues.add(CherrygramDebugConfig.AUDIO_SOURCE_CAMCORDER);

        configStringKeys.add("MIC");
        configValues.add(CherrygramDebugConfig.AUDIO_SOURCE_MIC);

        configStringKeys.add("REMOTE_SUBMIX");
        configValues.add(CherrygramDebugConfig.AUDIO_SOURCE_REMOTE_SUBMIX);

        configStringKeys.add("UNPROCESSED");
        configValues.add(CherrygramDebugConfig.AUDIO_SOURCE_UNPROCESSED);

        configStringKeys.add("VOICE_CALL");
        configValues.add(CherrygramDebugConfig.AUDIO_SOURCE_VOICE_CALL);

        configStringKeys.add("VOICE_COMMUNICATION");
        configValues.add(CherrygramDebugConfig.AUDIO_SOURCE_VOICE_COMMUNICATION);

        configStringKeys.add("VOICE_DOWNLINK");
        configValues.add(CherrygramDebugConfig.AUDIO_SOURCE_VOICE_DOWNLINK);

        configStringKeys.add("VOICE_PERFORMANCE");
        configValues.add(CherrygramDebugConfig.AUDIO_SOURCE_VOICE_PERFORMANCE);

        configStringKeys.add("VOICE_RECOGNITION");
        configValues.add(CherrygramDebugConfig.AUDIO_SOURCE_VOICE_RECOGNITION);

        configStringKeys.add("VOICE_UPLINK");
        configValues.add(CherrygramDebugConfig.AUDIO_SOURCE_VOICE_UPLINK);

        PopupHelper.show(configStringKeys, getString(R.string.RG_Exp_AudioSource), configValues.indexOf(CherrygramDebugConfig.INSTANCE.getAudioSource()), getContext(), i -> {
            CherrygramDebugConfig.INSTANCE.setAudioSource(configValues.get(i));
            if (runnable != null) runnable.run();
        });
    }

    private String getAudioSourceValue() {
        return switch (CherrygramDebugConfig.INSTANCE.getAudioSource()) {
            case CherrygramDebugConfig.AUDIO_SOURCE_CAMCORDER -> "CAMCORDER";
            case CherrygramDebugConfig.AUDIO_SOURCE_MIC -> "MIC";
            case CherrygramDebugConfig.AUDIO_SOURCE_REMOTE_SUBMIX -> "REMOTE_SUBMIX";
            case CherrygramDebugConfig.AUDIO_SOURCE_UNPROCESSED -> "UNPROCESSED";
            case CherrygramDebugConfig.AUDIO_SOURCE_VOICE_CALL -> "VOICE_CALL";
            case CherrygramDebugConfig.AUDIO_SOURCE_VOICE_COMMUNICATION -> "VOICE_COMMUNICATION";
            case CherrygramDebugConfig.AUDIO_SOURCE_VOICE_DOWNLINK -> "VOICE_DOWNLINK";
            case CherrygramDebugConfig.AUDIO_SOURCE_VOICE_PERFORMANCE -> "VOICE_PERFORMANCE";
            case CherrygramDebugConfig.AUDIO_SOURCE_VOICE_RECOGNITION -> "VOICE_RECOGNITION";
            case CherrygramDebugConfig.AUDIO_SOURCE_VOICE_UPLINK -> "VOICE_UPLINK";
            default -> "DEFAULT";
        };
    }

}