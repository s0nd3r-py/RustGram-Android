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

import static org.telegram.messenger.LocaleController.getString;

import android.content.Intent;
import android.os.Build;
import android.provider.Settings;
import android.view.View;

import androidx.biometric.BiometricPrompt;
import androidx.fragment.app.FragmentActivity;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.UsersSelectActivity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

import uz.unnarsx.cherrygram.core.CGBiometricPrompt;
import uz.unnarsx.cherrygram.core.configs.CherrygramPrivacyConfig;
import uz.unnarsx.cherrygram.core.helpers.AppRestartHelper;
import uz.unnarsx.cherrygram.core.helpers.DeeplinkHelper;
import uz.unnarsx.cherrygram.preferences.helpers.SettingsHelper;

public class PrivacyPreferencesEntry extends BaseCGPreferencesEntry {

    private final int hideArchiveFromChatsListRow = 1;
    private final int askBiometricsToOpenDialogsRow = 2;
    private final int askBiometricsToOpenChatsRow = 3;
    private final int askBiometricsToOpenSecretChatsRow = 4;
    private final int askBiometricsToOpenArchivedChatsRow = 5;

    private final int lockedChatsRow = 6;
    private final int requireBiometricsToDeleteChatsRow = 7;
    private final int allowSystemPinRow = 8;
    private final int testFingerprintRow = 9;

    private final int deleteAccountRow = 11;

    private final int hideArchivedStoriesRow = 10;
    private final int ghostDontReadRow = 12;
    private final int ghostDontTypingRow = 13;
    private final int saveDeletedMsgsRow = 14;
    private final int saveEditHistoryRow = 15;
    private final int stripUrlTrackersRow = 16;
    private final int openVaultRow = 17;
    private final int ghostModeRow = 18;
    private final int ghostDontOnlineRow = 19;
    private final int ghostDontReadStoriesRow = 20;
    private final int saveDisappearingMediaRow = 21;
    private final int urlShieldRow = 22;

    private boolean expandedBiometricSection = false;
    private CGBiometricPrompt.SettingsPrompt settingsPrompt;

    private static final Set<String> BIOMETRIC_SECTION_SLUGS = Set.of(
            "lockChats", "lockSecretChats", "lockArchivedChats"
    );

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.SettingsPrivacySecurity);
    }

    @Override
    protected String getKey() {
        return DeeplinkHelper.DeepLinksRepo.CG_Privacy;
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(getString(R.string.RG_Header_ArchiveAndStories)));
        items.add(SettingsHelper.asSwitchCG(hideArchivedStoriesRow, getString(R.string.RG_CompactHideArchivedStories),
                        getString(R.string.RG_CompactHideArchivedStoriesInfo))
                .setChecked(CherrygramPrivacyConfig.INSTANCE.getHideArchivedStories())
                .slug("hideArchivedStories"));
        items.add(SettingsHelper.asSwitchCG(hideArchiveFromChatsListRow, getString(R.string.SP_HideArchive), getString(R.string.SP_HideArchive_Desc))
                .setChecked(CherrygramPrivacyConfig.INSTANCE.getHideArchiveFromChatsList())
                .slug("hideArchive")
        );
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.Passcode)));
        if (getChatsPasswordHelper().checkBiometricAvailable()) {
            items.add(
                    SettingsHelper.asExpandableSwitch(
                            askBiometricsToOpenDialogsRow,
                            R.drawable.msg_pin_code,
                            getString(R.string.Passcode),
                            getBiometricCountText()
                    )
                    .setChecked(
                            CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenChat() ||
                            CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenEncrypted() ||
                            CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenArchive()
                    )
                    .setCollapsed(!expandedBiometricSection)
                    .setClickCallback(v -> confirmSetting(() -> {
                        boolean newValue = !(
                                CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenChat() ||
                                CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenEncrypted() ||
                                CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenArchive()
                        );

                        CherrygramPrivacyConfig.INSTANCE.setAskBiometricsToOpenChat(newValue);
                        CherrygramPrivacyConfig.INSTANCE.setAskBiometricsToOpenEncrypted(newValue);
                        CherrygramPrivacyConfig.INSTANCE.setAskBiometricsToOpenArchive(newValue);

                        expandedBiometricSection = !expandedBiometricSection;
                        updateRows(true);
                    }))
                    .slug("passcodeLock")
            );
            if (expandedBiometricSection) {
                items.add(UItem.asRoundCheckbox(askBiometricsToOpenChatsRow, getString(R.string.FilterChats))
                        .setChecked(CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenChat())
                        .setPad(1).slug("lockChats")
                );

                items.add(UItem.asRoundCheckbox(askBiometricsToOpenSecretChatsRow, getString(R.string.SecretChat))
                        .setChecked(CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenEncrypted())
                        .setPad(1).slug("lockSecretChats")
                );

                items.add(UItem.asRoundCheckbox(askBiometricsToOpenArchivedChatsRow, getString(R.string.ArchivedChats))
                        .setChecked(CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenArchive())
                        .setPad(1).slug("lockArchivedChats")
                );
            }

            items.add(UItem.asShadow(getString(R.string.SP_AskBioToOpenChats_Desc)));

            if (CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenChat()) {
                items.add(UItem.asButton(lockedChatsRow, R.drawable.msg_discussion, getString(R.string.SP_LockedChats), String.valueOf(getChatsPasswordHelper().getLockedChatsCount()))
                        .slug("lockedChats")
                );
            }
            items.add(SettingsHelper.asSwitchCG(requireBiometricsToDeleteChatsRow, getString(R.string.SP_AskPinBeforeDelete), getString(R.string.SP_AskPinBeforeDelete_Desc))
                    .setChecked(CherrygramPrivacyConfig.INSTANCE.getAskPasscodeBeforeDelete())
                    .slug("askPasscodeToDelete")
            );
            items.add(SettingsHelper.asSwitchCG(allowSystemPinRow, getString(R.string.SP_AllowUseSystemPasscode))
                    .setChecked(CherrygramPrivacyConfig.INSTANCE.getAllowSystemPasscode())
                    .slug("useSystemPin")
            );
        }
        items.add(UItem.asButton(testFingerprintRow, R.drawable.fingerprint, getString(R.string.SP_TestFingerprint))
                .slug("testFingerprint")
        );
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_GhostAndVault_Header)));
        items.add(SettingsHelper.asSwitchCG(ghostModeRow, getString(R.string.RG_GhostMode))
                .setChecked(CherrygramPrivacyConfig.INSTANCE.isGhostModeEnabled())
                .slug("ghostMode")
        );
        items.add(SettingsHelper.asSwitchCG(ghostDontReadRow, getString(R.string.RG_GhostDontRead))
                .setChecked(CherrygramPrivacyConfig.INSTANCE.getGhostDontReadMessages())
                .slug("ghostDontRead")
        );
        items.add(SettingsHelper.asSwitchCG(ghostDontReadStoriesRow, getString(R.string.RG_GhostDontReadStories))
                .setChecked(CherrygramPrivacyConfig.INSTANCE.getGhostDontReadStories())
                .slug("ghostDontReadStories")
        );
        items.add(SettingsHelper.asSwitchCG(ghostDontTypingRow, getString(R.string.RG_GhostDontTyping))
                .setChecked(CherrygramPrivacyConfig.INSTANCE.getGhostDontSendTyping())
                .slug("ghostDontTyping")
        );
        items.add(SettingsHelper.asSwitchCG(ghostDontOnlineRow, getString(R.string.RG_GhostDontOnline))
                .setChecked(CherrygramPrivacyConfig.INSTANCE.getGhostDontSendOnline())
                .slug("ghostDontOnline")
        );
        items.add(SettingsHelper.asSwitchCG(saveDeletedMsgsRow, getString(R.string.RG_SaveDeletedMsgs))
                .setChecked(CherrygramPrivacyConfig.INSTANCE.getSaveDeletedMessages())
                .slug("saveDeletedMsgs")
        );
        items.add(SettingsHelper.asSwitchCG(saveDisappearingMediaRow, getString(R.string.RG_SaveDisappearingMedia))
                .setChecked(CherrygramPrivacyConfig.INSTANCE.getSaveDisappearingMedia())
                .slug("saveDisappearingMedia")
        );
        items.add(SettingsHelper.asSwitchCG(saveEditHistoryRow, getString(R.string.RG_SaveEditHistory))
                .setChecked(CherrygramPrivacyConfig.INSTANCE.getSaveEditHistory())
                .slug("saveEditHistory")
        );
        items.add(UItem.asButton(openVaultRow, R.drawable.msg_archive, getString(R.string.RG_Vault_Title),
                        RustEnginePreferencesEntry.getVaultSummaryText(currentAccount))
                .slug("openVault")
        );
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Header_LinkProtection)));
        items.add(SettingsHelper.asSwitchCG(stripUrlTrackersRow, getString(R.string.RG_StripTrackers))
                .setChecked(CherrygramPrivacyConfig.INSTANCE.getStripUrlTrackers())
                .slug("stripUrlTrackers")
        );
        items.add(SettingsHelper.asSwitchCG(urlShieldRow, getString(R.string.RG_UrlShield_Title))
                .setChecked(uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig.INSTANCE.getUrlSafetyGuard())
                .slug("urlShield")
        );
        items.add(UItem.asShadow(null));

        items.add(UItem.asHeader(getString(R.string.RG_Header_Account)));
        items.add(UItem.asButton(deleteAccountRow, R.drawable.msg_delete, getString(R.string.SP_DeleteAccount))
                .red().slug("deleteAccount"));
        items.add(UItem.asShadow(null));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == hideArchivedStoriesRow) {
            CherrygramPrivacyConfig.INSTANCE.setHideArchivedStories(!CherrygramPrivacyConfig.INSTANCE.getHideArchivedStories());
            SettingsHelper.updateCheckState(item, view, CherrygramPrivacyConfig.INSTANCE.getHideArchivedStories());

            showRestartBulletin();
        } else if (item.id == hideArchiveFromChatsListRow) {
            boolean hide = !CherrygramPrivacyConfig.INSTANCE.getHideArchiveFromChatsList();
            Runnable change = () -> {
                CherrygramPrivacyConfig.INSTANCE.setHideArchiveFromChatsList(hide);
                if (hide && getChatsPasswordHelper().checkBiometricAvailable()) {
                    CherrygramPrivacyConfig.INSTANCE.setAskBiometricsToOpenArchive(true);
                }
                updateRows(true);
                showRestartBulletin();
            };
            if (CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenArchive() || getChatsPasswordHelper().checkBiometricAvailable()) {
                confirmSetting(change);
            } else {
                change.run();
            }
        } else if (item.id == askBiometricsToOpenDialogsRow) {
            expandedBiometricSection = !expandedBiometricSection;
            item.collapsed = !item.collapsed;

            updateRows(true);
        } else if (item.id == askBiometricsToOpenChatsRow) {
            confirmSetting(() -> {
                CherrygramPrivacyConfig.INSTANCE.setAskBiometricsToOpenChat(!CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenChat());
                updateRows(true);
            });
        } else if (item.id == askBiometricsToOpenSecretChatsRow) {
            confirmSetting(() -> {
                CherrygramPrivacyConfig.INSTANCE.setAskBiometricsToOpenEncrypted(!CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenEncrypted());
                updateRows(true);
            });
        } else if (item.id == askBiometricsToOpenArchivedChatsRow) {
            confirmSetting(() -> {
                CherrygramPrivacyConfig.INSTANCE.setAskBiometricsToOpenArchive(!CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenArchive());
                updateRows(true);
            });
        } else if (item.id == lockedChatsRow) {
            int account = getCurrentAccount();
            long owner = getUserConfig().getClientUserId();
            confirmSetting(() ->
                    AndroidUtilities.runOnUIThread(() -> editLockedChats(account, owner), 300));
        } else if (item.id == requireBiometricsToDeleteChatsRow) {
            confirmSetting(() -> {
                CherrygramPrivacyConfig.INSTANCE.setAskPasscodeBeforeDelete(!CherrygramPrivacyConfig.INSTANCE.getAskPasscodeBeforeDelete());
                updateRows(true);
            });
        } else if (item.id == allowSystemPinRow) {
            confirmSetting(() -> {
                CherrygramPrivacyConfig.INSTANCE.setAllowSystemPasscode(!CherrygramPrivacyConfig.INSTANCE.getAllowSystemPasscode());
                updateRows(true);
            });
        } else if (item.id == testFingerprintRow) {
            testFingerprint();
        } else if (item.id == ghostModeRow) {
            boolean next = !CherrygramPrivacyConfig.INSTANCE.isGhostModeEnabled();
            CherrygramPrivacyConfig.INSTANCE.setGhostModeEnabled(next);
            getMessagesController().updateTimerProc();
            updateRows(true);
        } else if (item.id == ghostDontReadRow) {
            CherrygramPrivacyConfig.INSTANCE.setGhostDontReadMessages(!CherrygramPrivacyConfig.INSTANCE.getGhostDontReadMessages());
            updateRows(true);
        } else if (item.id == ghostDontReadStoriesRow) {
            CherrygramPrivacyConfig.INSTANCE.setGhostDontReadStories(!CherrygramPrivacyConfig.INSTANCE.getGhostDontReadStories());
            updateRows(true);
        } else if (item.id == ghostDontTypingRow) {
            CherrygramPrivacyConfig.INSTANCE.setGhostDontSendTyping(!CherrygramPrivacyConfig.INSTANCE.getGhostDontSendTyping());
            updateRows(true);
        } else if (item.id == ghostDontOnlineRow) {
            CherrygramPrivacyConfig.INSTANCE.setGhostDontSendOnline(!CherrygramPrivacyConfig.INSTANCE.getGhostDontSendOnline());
            getMessagesController().updateTimerProc();
            updateRows(true);
        } else if (item.id == saveDeletedMsgsRow) {
            CherrygramPrivacyConfig.INSTANCE.setSaveDeletedMessages(!CherrygramPrivacyConfig.INSTANCE.getSaveDeletedMessages());
            SettingsHelper.updateCheckState(item, view, CherrygramPrivacyConfig.INSTANCE.getSaveDeletedMessages());
        } else if (item.id == saveDisappearingMediaRow) {
            CherrygramPrivacyConfig.INSTANCE.setSaveDisappearingMedia(!CherrygramPrivacyConfig.INSTANCE.getSaveDisappearingMedia());
            SettingsHelper.updateCheckState(item, view, CherrygramPrivacyConfig.INSTANCE.getSaveDisappearingMedia());
        } else if (item.id == saveEditHistoryRow) {
            CherrygramPrivacyConfig.INSTANCE.setSaveEditHistory(!CherrygramPrivacyConfig.INSTANCE.getSaveEditHistory());
            SettingsHelper.updateCheckState(item, view, CherrygramPrivacyConfig.INSTANCE.getSaveEditHistory());
        } else if (item.id == stripUrlTrackersRow) {
            CherrygramPrivacyConfig.INSTANCE.setStripUrlTrackers(!CherrygramPrivacyConfig.INSTANCE.getStripUrlTrackers());
            SettingsHelper.updateCheckState(item, view, CherrygramPrivacyConfig.INSTANCE.getStripUrlTrackers());
        } else if (item.id == urlShieldRow) {
            boolean next = !uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig.INSTANCE.getUrlSafetyGuard();
            uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig.INSTANCE.setUrlSafetyGuard(next);
            SettingsHelper.updateCheckState(item, view, next);
        } else if (item.id == openVaultRow) {
            RustEnginePreferencesEntry.showVaultViewer(this);
        } else if (item.id == deleteAccountRow) {
            if (getChatsPasswordHelper().checkBiometricAvailable()) {
                confirmSetting(() -> DeleteAccountDialog.showDeleteAccountDialog(this));
            } else {
                DeleteAccountDialog.showDeleteAccountDialog(this);
            }
        }
    }

    @Override
    public void scrollToRow(String slug, Runnable unknown) {
        if (slug != null && (BIOMETRIC_SECTION_SLUGS.contains(slug) || "passcodeLock".equals(slug)
                || "lockedChats".equals(slug) || "askPasscodeToDelete".equals(slug) || "useSystemPin".equals(slug))) {
            if (!getChatsPasswordHelper().checkBiometricAvailable()) slug = "testFingerprint";
            else if ("lockedChats".equals(slug) && !CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenChat()) slug = "lockChats";
        }
        boolean needsExpand = false;
        if (slug != null && BIOMETRIC_SECTION_SLUGS.contains(slug) && !expandedBiometricSection) {
            expandedBiometricSection = true;
            needsExpand = true;
        }
        if (needsExpand) {
            updateRows(true);
        }
        super.scrollToRow(slug, unknown);
    }

    private String getBiometricCountText() {
        int count = 0;

        if (CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenChat()) count++;
        if (CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenEncrypted()) count++;
        if (CherrygramPrivacyConfig.INSTANCE.getAskBiometricsToOpenArchive()) count++;

        return count + "/3";
    }

    private boolean isCurrentOwner(int account, long owner) {
        return !isFinished && account == getCurrentAccount() && account == UserConfig.selectedAccount
                && owner != 0 && owner == getUserConfig().getClientUserId();
    }

    private void editLockedChats(int account, long owner) {
        if (!isCurrentOwner(account, owner) || isPaused() || getParentActivity() == null) return;
        var helper = getChatsPasswordHelper();
        String key = helper.getPasscodeArray();
        ArrayList<Long> visible = new ArrayList<>();
        Set<String> unseen = new HashSet<>();
        // UsersSelectActivity skips unloaded peers. An edit must keep their existing locks.
        for (String value : helper.getArrayList(key)) {
            long id;
            try {
                id = Long.parseLong(value);
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (DialogObject.isUserDialog(id) && getMessagesController().getUser(id) != null
                    || DialogObject.isChatDialog(id) && getMessagesController().getChat(-id) != null) {
                visible.add(id);
            } else {
                unseen.add(value);
            }
        }
        UsersSelectActivity activity = new UsersSelectActivity(true, visible, 0).asLockedChats();
        activity.setCurrentAccount(account);
        activity.setDelegate((ids, type) -> {
            if (!isCurrentOwner(account, owner)) return;
            Set<String> locked = new HashSet<>(unseen);
            for (long id : ids) {
                if (DialogObject.isUserDialog(id) || DialogObject.isChatDialog(id)) {
                    locked.add(String.valueOf(id));
                }
            }
            helper.saveArrayList(new ArrayList<>(locked), key);
            updateRows(false);
        });
        presentFragment(activity);
    }

    @Override
    public void onFragmentDestroy() {
        if (settingsPrompt != null) {
            settingsPrompt.cancel();
            settingsPrompt = null;
        }
        super.onFragmentDestroy();
    }

    private void testFingerprint() {
        confirmSetting(null);
    }

    private void confirmSetting(Runnable change) {
        if (settingsPrompt != null || !(getParentActivity() instanceof FragmentActivity) || isPaused()) return;
        int account = getCurrentAccount();
        long owner = getUserConfig().getClientUserId();
        if (!isCurrentOwner(account, owner)) return;
        try {
            settingsPrompt = new CGBiometricPrompt.SettingsPrompt((FragmentActivity) getParentActivity(), new CGBiometricPrompt.CGBiometricListener() {
                @Override
                public void onSuccess(BiometricPrompt.AuthenticationResult result) {
                    settingsPrompt = null;
                    if (!isCurrentOwner(account, owner) || getParentActivity() == null) return;
                    if (change != null) {
                        // Returning from the system PIN screen can briefly leave the fragment paused.
                        AndroidUtilities.runOnUIThread(() -> {
                            if (isCurrentOwner(account, owner) && getParentActivity() != null && !isPaused()) change.run();
                        }, isPaused() ? 250 : 0);
                        return;
                    }
                    CGBiometricPrompt.reloadFingerprintState();
                    if (isFinished || getParentActivity() == null) return;
                    if (listView != null && listView.adapter != null) updateRows(true);
                    if (!CGBiometricPrompt.hasFingerprintCached()) {
                        showFingerprintError(null);
                        return;
                    }
                    AndroidUtilities.runOnUIThread(() -> {
                        if (isFinished || isPaused() || getParentActivity() == null) return;
                        BulletinFactory.of(PrivacyPreferencesEntry.this).createSimpleBulletin(
                                R.raw.chats_infotip,
                                getString(R.string.SP_BiometricUnavailable_Test_Fixed),
                                getString(R.string.CG_RestartToApply),
                                getString(R.string.OK),
                                () -> AppRestartHelper.restartApp(getContext())
                        ).show();
                    }, 300);
                }

                @Override
                public void onFailed() {
                    // Android keeps the prompt open for another attempt.
                }

                @Override
                public void onError(int error, CharSequence message) {
                    settingsPrompt = null;
                    if (error != BiometricPrompt.ERROR_CANCELED && error != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                            && error != BiometricPrompt.ERROR_USER_CANCELED) {
                        showFingerprintError(message);
                    }
                }
            });
            settingsPrompt.start(change == null);
        } catch (RuntimeException error) {
            if (settingsPrompt != null) settingsPrompt.cancel();
            settingsPrompt = null;
            showFingerprintError(null);
        }
    }

    private void showFingerprintError(CharSequence message) {
        if (isFinished || isPaused() || getParentActivity() == null) return;
        BulletinFactory.of(this).createSimpleBulletin(
                R.raw.chats_infotip,
                getString(R.string.SP_TestFingerprint),
                message == null || message.length() == 0 ? getString(R.string.SP_BiometricUnavailable_Test_Wrong_Desc) : message,
                getString(R.string.Settings),
                this::openFingerprintSettings
        ).show();
    }

    private void openFingerprintSettings() {
        if (isFinished || getParentActivity() == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            String action = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ? Settings.ACTION_BIOMETRIC_ENROLL : Settings.ACTION_FINGERPRINT_ENROLL;
            try {
                getParentActivity().startActivity(new Intent(action));
                return;
            } catch (android.content.ActivityNotFoundException | SecurityException ignored) {
                // Older and vendor-specific builds may expose only the security section.
            }
        }
        try {
            getParentActivity().startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS));
        } catch (android.content.ActivityNotFoundException | SecurityException ignored) {
            BulletinFactory.of(this).createErrorBulletin(getString(R.string.ErrorOccurred)).show();
        }
    }

}