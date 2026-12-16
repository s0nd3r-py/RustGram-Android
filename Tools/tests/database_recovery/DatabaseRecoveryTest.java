package org.telegram.messenger;

import android.system.Os;
import java.io.File;
import java.io.RandomAccessFile;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.Set;
import org.telegram.SQLite.SQLiteCursor;
import org.telegram.SQLite.SQLiteDatabase;
import org.telegram.SQLite.SQLitePreparedStatement;
import me.s0nd3r.rustgram.core.RustEventDispatcher;

public final class DatabaseRecoveryTest {
    private static Path fixture;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void sql(SQLiteDatabase db, String query) throws Exception {
        SQLitePreparedStatement statement = db.executeFast(query);
        try { check(statement.step() != -1, "fixture SQL was busy"); } finally { statement.dispose(); }
    }

    private static SQLiteDatabase seed(Path path) throws Exception {
        SQLiteDatabase db = new SQLiteDatabase(path.toString());
        MessagesStorage.createTables(db);
        for (String line : Files.readAllLines(fixture.resolve("seed.sql"))) {
            if (!line.isBlank() && !line.startsWith("--")) sql(db, line);
        }
        return db;
    }

    private static Set<String> rows(SQLiteDatabase db, String query) throws Exception {
        Set<String> values = new HashSet<>();
        SQLiteCursor cursor = db.queryFinalized(query);
        try { while (cursor.next()) values.add(cursor.stringValue(0)); }
        finally { cursor.dispose(); }
        return values;
    }

    private static Object helper(String name, Class<?> parameter, Object value) throws Exception {
        Method method = DatabaseMigrationHelper.class.getDeclaredMethod(name, parameter);
        method.setAccessible(true);
        try { return method.invoke(null, value); }
        catch (InvocationTargetException error) {
            if (error.getCause() instanceof Exception) throw (Exception) error.getCause();
            throw error;
        }
    }

    private static File staged(Path root) { return root.resolve("cache4.db.recover").toFile(); }
    private static File backup(Path root) { return root.resolve("cache4.db.recovery-backup").toFile(); }

    private static MessagesStorage storage(Path file) throws Exception {
        return storage(file, true);
    }

    private static MessagesStorage storage(Path file, boolean open) throws Exception {
        MessagesStorage result = new MessagesStorage();
        result.cacheFile = file.toFile();
        result.walCacheFile = Path.of(file + "-wal").toFile();
        result.shmCacheFile = Path.of(file + "-shm").toFile();
        if (open) result.database = new SQLiteDatabase(file.toString());
        return result;
    }

    private static void persistedParams(SQLiteDatabase db, int seq) throws Exception {
        check(rows(db, "SELECT seq || ':' || pts || ':' || date || ':' || qts || ':' || lsv || ':' || sg || ':' || hex(pbytes) FROM params WHERE id=1")
            .equals(Set.of(seq + ":222:333:444:555:3:00FF01807F112233445566778899AABBCC")),
            "persisted sync counters or secret DH params changed");
    }

    private static void liveParams(MessagesStorage owner) {
        check(owner.lastSeqValue == 111 && owner.lastPtsValue == 222 && owner.lastDateValue == 333 && owner.lastQtsValue == 444,
            "recovery did not reload sync counters after clearing state");
        check(owner.lastSecretVersion == 555 && owner.secretG == 3 &&
            Arrays.equals(owner.secretPBytes, HexFormat.of().parseHex("00FF01807F112233445566778899AABBCC")),
            "recovery did not reload secret DH params after clearing state");
    }

    private static void quickReplyRows(SQLiteDatabase db) throws Exception {
        check(db.executeInt("SELECT count(*) FROM onchain_offer_intents WHERE slug='offer-fixture' AND amount=123456789 AND duration=3600 AND random_id=9223372036854775000 AND used_at=987654321")==1,
            "offer random-id history changed during recovery");
        check(rows(db,"SELECT feed_type || ':' || pos || ':' || uid || ':' || mid || ':' || date || ':' || hex(data) FROM news_feed_messages")
            .equals(Set.of("1:0:10:100:123:00FF01807F","2:3:20:201:456:AB00CDFF")),"feed message rows/bytes changed during recovery");
        check(rows(db,"SELECT feed_type || ':' || coalesce(hex(offset_pos),'') || ':' || hex(read_pos) || ':' || updated_at FROM news_feed_state")
            .equals(Set.of("1:00FF0102:80FE0003:987654321","2::AB00FF:123456789")),"feed state bytes changed during recovery");
        check(db.executeInt("SELECT count(*) FROM news_feed_state WHERE feed_type=2 AND offset_pos IS NULL")==1,"feed null position changed");
        check(rows(db, "SELECT topic_id || ':' || mid FROM quick_replies_messages").equals(Set.of(
            "71:-21", "71:-22", "71:-23", "71:29", "71:30", "72:-21")), "quick reply payload rows lost");
        check(rows(db, "SELECT m.topic_id || ':' || m.mid || ':' || b.name FROM quick_replies_messages AS m JOIN business_replies AS b ON b.topic_id=m.topic_id WHERE (m.mid<0 AND m.send_state=1) OR (m.mid>0 AND m.send_state=3)")
            .equals(Set.of("71:-21:queued_fixture", "71:29:queued_fixture", "72:-21:other_fixture")),
            "pending quick reply lost its shortcut-name join");
        check(db.executeInt("SELECT COUNT(*) FROM quick_replies_messages WHERE topic_id=71 AND mid=-21 AND ttl=23 AND reply_to_message_id=301 AND hex(replydata)='AB00FF' AND hex(data)='717569636B2D717565756564'") == 1,
            "quick reply attachment/reply payload changed");
        check(db.executeInt("SELECT COUNT(*) FROM business_replies WHERE topic_id=71 AND order_value=4 AND count=5") == 1,
            "business reply metadata lost");
        check(db.executeInt("SELECT COUNT(*) FROM stickersets2 WHERE id=91 AND hash=12345 AND date=23456 AND short_name='fixture_stickers' AND hex(data)='00FF0102'") == 1,
            "current sticker-set table was not recovered");
    }

    private static void freshSchema(Path main) throws Exception {
        SQLiteDatabase db = new SQLiteDatabase(main.toString());
        try {
            MessagesStorage.createTables(db);
            check(!db.tableExists("quick_replies") && !db.tableExists("stickersets"), "fixture invented stale table aliases");
            check(new HashSet<>(Arrays.asList(MessagesStorage.DATABASE_TABLES)).containsAll(
                Set.of("quick_replies_messages", "business_replies", "stickersets2", "onchain_offer_intents", "news_feed_messages", "news_feed_state")), "recovery list omits current payload/join tables");
            // Validate the actual fresh schema before adding fixture rows. A bad
            // production recovery list must fail here, not be patched in tests.
            DatabaseMigrationHelper.validateRecoveredDatabase(db);
        } finally {
            db.close();
        }
    }

    private static void recoveredRows(SQLiteDatabase db) throws Exception {
        persistedParams(db, 111);
        quickReplyRows(db);
        check(rows(db, "SELECT uid || ':' || mid FROM messages_v2").equals(Set.of(
            "10:100", "10:101", "10:-1", "10:-2", "10:-3", "10:3", "10:4", "20:-1",
            "20:201", "20:202", "30:-7", "4611686018427387909:500", "4611686018427387909:501")),
            "recovery lost local/anchor/encrypted rows or changed the prior history policy");
        check(rows(db, "SELECT uid || ':' || mid FROM scheduled_messages_v2").equals(Set.of(
            "10:-10", "10:-11", "10:-12", "10:15", "20:-10")), "scheduled local work lost");
        check(db.executeInt("SELECT COUNT(*) FROM randoms_v2") == 4, "random-ID joins lost");
        check(db.executeInt("SELECT COUNT(*) FROM messages_seq") == 2, "sequence joins lost");
        check(db.executeInt("SELECT COUNT(*) FROM enc_tasks_v4") == 1, "task metadata lost");
        check(rows(db, "SELECT uid || ':' || mid FROM media_v4").equals(Set.of(
            "10:-1", "20:-1", "4611686018427387909:500")), "local media metadata lost");
        check(rows(db, "SELECT topic_id || ':' || mid FROM messages_topics").equals(Set.of("50:-1")), "topic message lost");
        check(db.executeInt("SELECT COUNT(*) FROM media_topics WHERE topic_id=50 AND mid=-1") == 1, "topic media lost");
        check(db.executeInt("SELECT COUNT(*) FROM topics WHERE topic_id=50") == 1, "topic metadata lost");
        check(db.executeInt("SELECT COUNT(*) FROM pending_tasks WHERE id=42 AND hex(data)='010203040506'") == 1, "pending-task bytes lost");
        check(db.executeInt("SELECT COUNT(*) FROM download_queue WHERE parent='fixture/queued.bin'") == 1, "attachment metadata lost");
        check(db.executeInt("SELECT COUNT(*) FROM messages_v2 WHERE mid=-1 AND uid=10 AND hex(custom_params)='010203' AND hex(replydata)='0405' AND group_id=77") == 1, "message payload metadata changed");
        check(db.executeInt("SELECT COUNT(*) FROM messages_holes WHERE uid=4611686018427387909 AND start=1 AND end=499") == 1, "encrypted history holes lost");
    }

    private static void prepareProtocol(Path root) throws Exception {
        Path main = root.resolve("cache4.db");
        SQLiteDatabase db = seed(main);
        sql(db, "PRAGMA journal_mode=WAL");
        sql(db, "PRAGMA wal_autocheckpoint=0");
        sql(db, "UPDATE params SET seq=112");
        // Quiescent cold snapshot of committed WAL, before close checkpoints it.
        for (String suffix : new String[]{"", "-wal", "-shm"}) {
            Path from = Path.of(main + suffix);
            if (Files.exists(from)) Files.copy(from, root.resolve("expected" + suffix), StandardCopyOption.REPLACE_EXISTING);
        }
        db.close();
        check(db.getSQLiteHandle() == 0, "source handle did not close");
        for (String suffix : new String[]{"", "-wal", "-shm"}) {
            Path from = root.resolve("expected" + suffix);
            if (Files.exists(from)) Files.copy(from, Path.of(main + suffix), StandardCopyOption.REPLACE_EXISTING);
        }
        db = seed(staged(root).toPath());
        sql(db, "UPDATE params SET seq=222");
        db.close();
        check(db.getSQLiteHandle() == 0, "stage handle did not close");
        Os.reset();
    }

    private static void checkOriginal(Path root) throws Exception {
        Path main = root.resolve("cache4.db");
        check(Arrays.equals(Files.readAllBytes(main), Files.readAllBytes(root.resolve("expected"))), "original main bytes changed");
        for (String suffix : new String[]{"-wal", "-shm"}) {
            Path expected = root.resolve("expected" + suffix);
            if (Files.exists(expected)) check(Arrays.equals(Files.readAllBytes(Path.of(main + suffix)), Files.readAllBytes(expected)), "original sidecar changed: " + suffix);
        }
    }

    private static void protocol(Path root, String mode) throws Exception {
        File main = root.resolve("cache4.db").toFile();
        boolean restoring = mode.startsWith("restore-");
        if (mode.contains("resume-")) {
            boolean expectOriginal = restoring || backup(root).exists() || staged(root).exists();
            check((boolean) helper("restoreDatabaseBackup", File.class, main), "restart restore failed");
            if (expectOriginal) checkOriginal(root);
            SQLiteDatabase db = new SQLiteDatabase(main.toString());
            persistedParams(db, expectOriginal ? 112 : 222);
            check(rows(db, "PRAGMA quick_check").equals(Set.of("ok")), "restarted generation not coherent");
            db.close();
            return;
        }
        prepareProtocol(root);
        if (restoring) helper("installRecoveredDatabase", File.class, main);
        Os.reset();
        if (mode.contains("crash-")) Os.crashAt = Integer.parseInt(mode.substring(mode.lastIndexOf('-') + 1));
        if (restoring) {
            check((boolean) helper("restoreDatabaseBackup", File.class, main), "restore failed");
            checkOriginal(root);
        } else {
            helper("installRecoveredDatabase", File.class, main);
            SQLiteDatabase db = new SQLiteDatabase(main.toString());
            persistedParams(db, 222);
            db.close();
            helper("completeDatabaseRecovery", File.class, main);
        }
        if (mode.endsWith("trace")) Files.write(root.resolve("events.txt"), Os.events);
        else throw new AssertionError("injected crash boundary was not reached");
    }

    private static void batch(Path root, String mode) throws Exception {
        Path file = root.resolve("cache4.db");
        MessagesStorage owner = storage(file);
        sql(owner.database, "CREATE TABLE audit_batch(value INTEGER PRIMARY KEY)");
        sql(owner.database, "CREATE TRIGGER abort_second BEFORE INSERT ON audit_batch WHEN NEW.value=2 BEGIN SELECT RAISE(ABORT,'fixture second step'); END");
        Method run = MessagesStorage.class.getDeclaredMethod("runBatch" + mode.charAt(6), boolean.class, boolean.class);
        if (mode.endsWith("unowned")) {
            owner.database.beginTransaction();
            run.invoke(owner, false, true);
            check(owner.database.executeInt("SELECT COUNT(*) FROM audit_batch") == 1, "callee ended unowned transaction");
            owner.database.rollbackTransaction();
        } else if (mode.endsWith("nested")) {
            owner.database.beginTransaction();
            sql(owner.database, "INSERT INTO audit_batch VALUES(5)");
            run.invoke(owner, true, false);
            check(owner.lastError != null && owner.database.isInTransaction(), "nested BEGIN stole transaction ownership");
            check(owner.database.executeInt("SELECT COUNT(*) FROM audit_batch") == 1, "nested BEGIN changed caller work");
            owner.database.rollbackTransaction();
        } else if (mode.endsWith("busy-write")) {
            SQLiteDatabase writer = new SQLiteDatabase(file.toString());
            writer.beginTransaction();
            sql(writer, "INSERT INTO audit_batch VALUES(5)");
            run.invoke(owner, true, false);
            check(owner.lastError != null, "busy write was accepted as success");
            writer.rollbackTransaction();
            writer.close();
            check(owner.database.executeInt("SELECT COUNT(*) FROM audit_batch") == 0, "busy write batch persisted");
        } else if (mode.endsWith("busy-commit")) {
            sql(owner.database, "PRAGMA journal_mode=DELETE");
            SQLiteDatabase reader = new SQLiteDatabase(file.toString());
            SQLiteCursor cursor = reader.queryFinalized("SELECT COUNT(*) FROM audit_batch");
            cursor.next();
            run.invoke(owner, true, false);
            check(owner.lastError != null, "busy COMMIT was not observable");
            cursor.dispose();
            reader.close();
            check(owner.database.executeInt("SELECT COUNT(*) FROM audit_batch") == 0, "failed COMMIT left a batch");
        } else {
            boolean fail = mode.endsWith("failure");
            run.invoke(owner, true, fail);
            check((owner.lastError != null) == fail, "batch error handoff incorrect");
            check(owner.database.executeInt("SELECT COUNT(*) FROM audit_batch") == (fail ? 0 : 2), "failed batch was committed");
        }
        check(!owner.database.isInTransaction(), "owned transaction flag remained set");
        owner.database.beginTransaction();
        sql(owner.database, "INSERT INTO audit_batch VALUES(4)");
        owner.database.commitTransaction();
        owner.database.close();
        SQLiteDatabase db = new SQLiteDatabase(file.toString());
        check(db.executeInt("SELECT COUNT(*) FROM audit_batch WHERE value=4") == 1, "next batch failed");
        if (!mode.endsWith("success")) check(db.executeInt("SELECT COUNT(*) FROM audit_batch WHERE value IN(1,3)") == 0, "later work committed failed batch");
        db.close();
    }

    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        Method register = Class.forName("org.telegram.tgnet.NativeBufferOwnershipTest").getDeclaredMethod("register");
        register.setAccessible(true);
        check((boolean) register.invoke(null), "native buffer registration failed");
        fixture = Path.of(args[3]);
        String mode = args[1];
        String directory = mode.replace("restore-resume-", "restore-crash-").replace("resume-", "crash-");
        Path root = Path.of(args[2]).resolve(directory);
        Files.createDirectories(root);
        if (mode.equals("sync-path-type")) {
            Path regular = root.resolve("regular");
            Files.writeString(regular, "preserved");
            Method sync = DatabaseMigrationHelper.class.getDeclaredMethod("syncRecoveryPath", File.class, boolean.class);
            sync.setAccessible(true);
            Os.reset();
            int descriptors = Os.openDescriptorCount();
            try {
                sync.invoke(null, regular.toFile(), true);
                throw new AssertionError("directory sync accepted a regular file");
            } catch (InvocationTargetException expected) {
                check(expected.getCause() instanceof java.io.IOException, "wrong directory rejection");
            }
            check(Os.events.isEmpty(), "rejected regular file was synced");
            check(Os.openDescriptorCount() == descriptors, "directory rejection leaked descriptor");
            sync.invoke(null, root.toFile(), true);
            sync.invoke(null, regular.toFile(), false);
            check(Os.events.equals(java.util.List.of(
                    "before-sync:sync-path-type/", "after-sync:sync-path-type/",
                    "before-sync:regular", "after-sync:regular")), "file/directory fsync boundaries changed");
            check(Os.openDescriptorCount() == descriptors, "successful sync leaked descriptor");
            check(Files.readString(regular).equals("preserved"), "sync modified file content");
            System.out.println("PASS recovery directory type, fsync and descriptor cleanup");
            return;
        }
        if (mode.endsWith("trace") || mode.contains("crash-") || mode.contains("resume-")) {
            protocol(root, mode);
            return;
        }
        if (mode.startsWith("batch-")) {
            batch(root, mode);
            return;
        }
        Path main = root.resolve("cache4.db");
        if (mode.equals("fresh-schema")) {
            freshSchema(main);
            return;
        }
        if (mode.startsWith("restore-") || mode.startsWith("backup-")) {
            prepareProtocol(root);
            boolean restoring = mode.startsWith("restore-");
            if (restoring) helper("installRecoveredDatabase", File.class, main.toFile());
            AndroidUtilities.failCopy = mode.endsWith("copy-false");
            AndroidUtilities.shortCopy = mode.endsWith("short-copy");
            if (restoring) {
                check(!(boolean) helper("restoreDatabaseBackup", File.class, main.toFile()), "bad restore copy reported success");
                check(backup(root).exists(), "failed restore lost backup");
            } else {
                try { helper("installRecoveredDatabase", File.class, main.toFile()); throw new AssertionError("bad backup copy accepted"); }
                catch (Exception expected) { checkOriginal(root); }
            }
            AndroidUtilities.failCopy = AndroidUtilities.shortCopy = false;
            check((boolean) helper("restoreDatabaseBackup", File.class, main.toFile()), "restore could not retry");
            checkOriginal(root);
            return;
        }
        SQLiteDatabase db = seed(main);
        int corruptPage = 0;
        int pageSize = 0;
        if (mode.equals("corrupt-cache")) {
            corruptPage = db.executeInt("SELECT rootpage FROM sqlite_master WHERE name='media_counts_v2'");
            pageSize = db.executeInt("PRAGMA page_size");
        }
        if (mode.equals("version")) sql(db, "PRAGMA user_version=1");
        if (mode.equals("missing-params")) sql(db, "DELETE FROM params WHERE id=1");
        db.close();
        if (mode.equals("params-reopen")) {
            MessagesStorage owner = storage(main, false);
            owner.lastSeqValue = owner.lastPtsValue = owner.lastDateValue = owner.lastQtsValue = -1;
            owner.lastSecretVersion = owner.secretG = -1;
            owner.secretPBytes = new byte[]{42};
            owner.reopenForTest();
            liveParams(owner);
            persistedParams(owner.database, 111);
            owner.reset();
            check(owner.lastSeqValue == 0 && owner.lastSecretVersion == 0 && owner.secretPBytes == null,
                "fixture must execute the production state clear inside reset");
            owner.database.close();
            owner.reopenForTest();
            liveParams(owner);
            persistedParams(owner.database, 111);
            AndroidUtilities.drainUi();
            owner.database.close();
            return;
        }
        if (corruptPage != 0) {
            // Damage only an excluded derived-cache btree. Local payload pages
            // remain readable and must survive actual production salvage.
            try (RandomAccessFile damaged = new RandomAccessFile(main.toFile(), "rw")) {
                damaged.seek((long) (corruptPage - 1) * pageSize);
                damaged.write(0);
            }
        }
        if (mode.startsWith("invalid-stage")) {
            if (mode.equals("invalid-stage")) {
                Files.writeString(staged(root).toPath(), "not a SQLite database");
            } else {
                SQLiteDatabase invalid = seed(staged(root).toPath());
                sql(invalid, mode.endsWith("version") ? "PRAGMA user_version=1" : "DROP TABLE messages_v2");
                invalid.close();
            }
            byte[] original = Files.readAllBytes(main);
            try { helper("installRecoveredDatabase", File.class, main.toFile()); throw new AssertionError("invalid stage installed"); }
            catch (Exception expected) { check(Arrays.equals(original, Files.readAllBytes(main)), "invalid stage changed original"); }
            check(!backup(root).exists(), "invalid stage moved original");
            return;
        }
        if (mode.equals("checkpoint-busy")) {
            db = seed(staged(root).toPath());
            sql(db, "PRAGMA journal_mode=WAL");
            SQLiteDatabase reader = new SQLiteDatabase(staged(root).toString());
            SQLiteCursor cursor = reader.queryFinalized("SELECT seq FROM params");
            cursor.next();
            sql(db, "UPDATE params SET seq=333");
            try { helper("checkpointRecoveryDatabase", SQLiteDatabase.class, db); throw new AssertionError("busy checkpoint accepted"); }
            catch (Exception expected) { check(!backup(root).exists(), "busy checkpoint moved original"); }
            cursor.dispose();
            reader.close();
            db.close();
            return;
        }
        if (mode.equals("corrupt-source")) Files.writeString(main, "not a SQLite database");
        byte[] before = Files.readAllBytes(main);
        if (mode.equals("outer-install-failure")) Os.failRename = "cache4.db.recover->cache4.db";
        if (mode.equals("outer-reopen-failure")) Os.corruptInstalled = true;
        // A malformed-open recovery may have no usable initial Java connection.
        MessagesStorage owner = storage(main, !mode.equals("corrupt-source"));
        owner.lastSeqValue = owner.lastPtsValue = owner.lastDateValue = owner.lastQtsValue = -1;
        owner.lastSecretVersion = owner.secretG = -1;
        owner.secretPBytes = new byte[]{42};
        RustEventDispatcher.openObserver = () -> liveParams(owner);
        boolean recovered = owner.recoverForTest();
        AndroidUtilities.drainUi();
        if (mode.equals("recover") || mode.equals("corrupt-cache")) {
            check(recovered && owner.databaseCreated && NotificationCenter.resetEvents == 1, "outer recovery did not execute production reset");
            recoveredRows(owner.database);
            liveParams(owner);
            check(RustEventDispatcher.opens == 1, "recovered state was not checked before opening auxiliary storage");
            check(!backup(root).exists(), "completed recovery left rollback marker");
        } else if (mode.equals("outer-install-failure") || mode.equals("outer-reopen-failure")) {
            // Startup assigns this return value to databaseCreated. A restored,
            // validated original is usable success even when the candidate failed.
            check(recovered && owner.databaseCreated, "usable original fallback returned failure to startup");
            check(NotificationCenter.resetEvents == 0, "original fallback reset storage");
            check(Files.exists(main) && owner.database != null && owner.database.getSQLiteHandle() != 0,
                "usable original did not stay open");
            // WAL mode may change the SQLite header; compare persisted content.
            check(owner.database.executeInt("SELECT COUNT(*) FROM messages_v2") == 14, "failed install lost original history");
            check(owner.database.executeInt("SELECT COUNT(*) FROM scheduled_messages_v2") == 6, "failed install lost original scheduled rows");
            check(owner.database.executeInt("SELECT COUNT(*) FROM messages_v2 WHERE uid=10 AND mid=-1 AND hex(custom_params)='010203' AND hex(replydata)='0405'") == 1, "failed install changed original payload");
            persistedParams(owner.database, 111);
            quickReplyRows(owner.database);
            liveParams(owner);
            check(RustEventDispatcher.opens == 1, "usable original did not resume auxiliary storage");
            check(!backup(root).exists(), "successful original restoration left active rollback marker");
        } else {
            check(!recovered && !owner.databaseCreated, "unusable recovery reported success");
            check(NotificationCenter.resetEvents == 0 && RustEventDispatcher.opens == 0,
                "unusable recovery reset or resumed storage");
            check(Files.exists(main) && Arrays.equals(before, Files.readAllBytes(main)), "failed recovery changed unusable original");
        }
        if (owner.database != null) owner.database.close();
    }
}
