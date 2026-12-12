package org.telegram.messenger;

import android.app.backup.BackupAgentHelper;
import android.app.backup.BackupManager;
import android.app.backup.SharedPreferencesBackupHelper;

public class BackupAgent extends BackupAgentHelper {

    private static BackupManager backupManager;

    @Override
    public void onCreate() {
        // Login authorizations are reusable credentials and must remain device-local.
        // Keep the legacy logout-token preference backup for compatibility, but never
        // copy saved_tokens_login to cloud/device restore storage.
        SharedPreferencesBackupHelper helper = new SharedPreferencesBackupHelper(this, "saved_tokens");
        addHelper("prefs", helper);
    }

    public static void requestBackup() {
        if (backupManager == null) {
            backupManager = new BackupManager(ApplicationLoader.applicationContext);
        }
        backupManager.dataChanged();
    }
}
