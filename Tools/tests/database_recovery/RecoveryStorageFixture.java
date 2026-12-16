package org.telegram.messenger;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import org.telegram.SQLite.SQLiteDatabase;

// Only services/fields needed by the extracted outer method and transaction blocks.
class RecoveryStorageFixture {
    protected SQLiteDatabase database;
    protected File cacheFile;
    protected File walCacheFile;
    protected File shmCacheFile;
    protected int currentAccount;
    protected boolean databaseCreated;
    protected String unreadIndexedBy = "", unreadTopicsIndexedBy = "";
    // Optional index scheduling is exercised by upstream_117_storage.py.
    protected void checkDeferredIndexes() {}
    protected Throwable lastError;
    protected int lastDateValue, lastSeqValue, lastPtsValue, lastQtsValue;
    protected int lastSecretVersion, secretG;
    protected byte[] secretPBytes;
    protected int lastSavedSeq, lastSavedPts, lastSavedDate, lastSavedQts;
    protected int mainUnreadCount, archiveUnreadCount, pendingMainUnreadCount, pendingArchiveUnreadCount;
    protected final ArrayList<Object> dialogFilters = new ArrayList<>();
    protected final HashMap<Object, Object> dialogFiltersMap = new HashMap<>();
    protected final HashMap<Object, Object> unknownDialogsIds = new HashMap<>();

    // reset()/clearDatabaseValues() themselves are extracted from production.
    protected FixtureUserConfig getUserConfig() { return new FixtureUserConfig(); }
    protected NotificationCenter getNotificationCenter() { return NotificationCenter.getInstance(currentAccount); }
    protected MediaDataController getMediaDataController() { return new MediaDataController(); }
    protected FixtureMessagesController getMessagesController() { return new FixtureMessagesController(); }

    static final class FixtureUserConfig {
        public void setDialogsLoadOffset(int folder, int id, int date, int user, int chat, int channel, long access) {}
        public void setTotalDialogsCount(int folder, int count) {}
        public void clearFilters() {}
        public void clearPinnedDialogsLoaded() {}
    }

    static final class FixtureMessagesController {
        public FixtureStoriesController getStoriesController() { return new FixtureStoriesController(); }
    }

    static final class FixtureStoriesController {
        public void cleanup() {}
    }

    protected void cleanupInternal(boolean deleteFiles) {
        throw new AssertionError("recovery must not run destructive fallback");
    }
    protected void openDatabase(int tries) {
        throw new AssertionError("recovery must reopen explicitly without empty-DB fallback");
    }
    public void checkSQLException(Throwable error) { lastError = error; }

    protected void writeBatchRow(int value) throws Exception {
        Method method = MessagesStorage.class.getDeclaredMethod("executeMessageStatement", SQLiteDatabase.class, String.class);
        method.setAccessible(true);
        method.invoke(null, database, "INSERT INTO audit_batch VALUES(" + value + ")");
    }

    protected boolean recoverForTest() throws Exception {
        Method method = MessagesStorage.class.getDeclaredMethod("recoverDatabase");
        method.setAccessible(true);
        return (boolean) method.invoke(this);
    }

    protected void reopenForTest() throws Exception {
        Method method = MessagesStorage.class.getDeclaredMethod("openDatabaseAfterRecovery");
        method.setAccessible(true);
        method.invoke(this);
    }
}
