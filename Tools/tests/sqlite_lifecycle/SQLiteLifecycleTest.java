package org.telegram.SQLite;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;
import org.telegram.messenger.BuildVars;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.OutputSerializedData;
import org.telegram.tgnet.TLObject;

public final class SQLiteLifecycleTest {
    private interface Action { void run() throws Exception; }
    private static native boolean registerBuffersNative();
    private static native void setTransactionFaults(long handle, int deniedOperations);
    private static native boolean sqliteAutocommit(long handle);

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void rejects(String message, boolean unchecked, Action action) throws Exception {
        try {
            action.run();
        } catch (SQLiteException error) {
            check(!unchecked && message.equals(error.getMessage()), "wrong SQLite failure: " + error);
            return;
        } catch (IllegalStateException error) {
            check(unchecked && message.equals(error.getMessage()), "wrong unchecked failure: " + error);
            return;
        }
        throw new AssertionError("disposed operation returned normally");
    }

    private static final TLObject UNUSED_OBJECT = new TLObject() {
        @Override public int getObjectSize() { throw new AssertionError("disposed bind serialized a TL object"); }
        @Override public void serializeToStream(OutputSerializedData stream) { throw new AssertionError(); }
    };

    private static void statement(String op) throws Exception {
        SQLiteDatabase db = new SQLiteDatabase(":memory:");
        SQLitePreparedStatement stmt = db.executeFast("SELECT ?1");
        stmt.dispose();
        stmt.dispose();
        rejects("Prepared query finalized", false, () -> {
            switch (op) {
                case "step": stmt.step(); break;
                case "stepThis": stmt.stepThis(); break;
                case "query": stmt.query(new Object[]{1}); break;
                case "requery": stmt.requery(); break;
                case "integer": stmt.bindInteger(1, 1); break;
                case "double": stmt.bindDouble(1, 1); break;
                case "long": stmt.bindLong(1, 1); break;
                case "string": stmt.bindString(1, "text"); break;
                case "null": stmt.bindNull(1); break;
                case "direct": stmt.bindByteBuffer(1, (ByteBuffer) null); break;
                case "native": stmt.bindByteBuffer(1, (NativeByteBuffer) null); break;
                case "tl": stmt.bindTlObject(1, UNUSED_OBJECT); break;
                default: throw new AssertionError(op);
            }
        });
        check(stmt.getStatementHandle() == 0, "finalized statement retained its handle");
        db.close();
        check(db.getSQLiteHandle() == 0, "database did not close");
    }

    private static void cursor(String op) throws Exception {
        SQLiteDatabase db = new SQLiteDatabase(":memory:");
        SQLiteCursor cursor = db.queryFinalized("SELECT 42");
        check(cursor.getColumnCount() == 1, "column count requires a row unexpectedly");
        check(cursor.next(), "expected row");
        if (op.equals("external")) cursor.getPreparedStatement().dispose();
        else {
            cursor.dispose();
            cursor.dispose();
        }
        rejects("Prepared query finalized", op.equals("count"), () -> {
            switch (op) {
                case "next": cursor.next(); break;
                case "count": cursor.getColumnCount(); break;
                case "type": cursor.getTypeOf(0); break;
                case "null": cursor.isNull(0); break;
                case "integer": case "external": cursor.intValue(0); break;
                case "long": cursor.longValue(0); break;
                case "double": cursor.doubleValue(0); break;
                case "string": cursor.stringValue(0); break;
                case "array": cursor.byteArrayValue(0); break;
                case "buffer": cursor.byteBufferValue(0); break;
                case "tl": cursor.tlObjectValue(0, (data, constructor, exception) -> null, true); break;
                default: throw new AssertionError(op);
            }
        });
        check(cursor.getStatementHandle() == 0, "disposed cursor retained statement handle");
        cursor.dispose();
        db.close();
    }

    private static void database(String op) throws Exception {
        SQLiteDatabase db = new SQLiteDatabase(":memory:");
        db.beginTransaction();
        db.commitTransaction();
        db.close();
        db.close();
        rejects("Database closed", op.equals("commit") || op.equals("rollback") || op.equals("state"), () -> {
            switch (op) {
                case "fast": db.executeFast("SELECT 1"); break;
                case "statement": new SQLitePreparedStatement(db, "SELECT 1"); break;
                case "query": db.queryFinalized("SELECT 1"); break;
                case "integer": db.executeInt("SELECT 1"); break;
                case "table": db.tableExists("test"); break;
                case "explain": db.explainQuery("SELECT 1"); break;
                case "begin": db.beginTransaction(); break;
                case "commit": db.commitTransaction(); break;
                case "rollback": db.rollbackTransaction(); break;
                case "state": db.isInTransaction(); break;
                default: throw new AssertionError(op);
            }
        });
        check(db.getSQLiteHandle() == 0, "closed database retained its handle");
    }

    private static void busyClose() throws Exception {
        SQLiteDatabase db = new SQLiteDatabase(":memory:");
        SQLitePreparedStatement stmt = db.executeFast("SELECT 73");
        long address = db.getSQLiteHandle();
        db.close(); // SQLITE_BUSY: close() has always logged rather than thrown.
        check(db.getSQLiteHandle() == address, "busy close lost the live database");
        check(stmt.step() == 0, "busy close invalidated the outstanding statement");
        check(db.executeInt("SELECT 91") == 91, "busy close made database unusable");
        db.beginTransaction();
        db.commitTransaction();
        stmt.dispose();
        db.close();
        check(db.getSQLiteHandle() == 0, "retry after finalization did not close");
        db.close();
    }

    private static void rowState() throws Exception {
        SQLiteDatabase db = new SQLiteDatabase(":memory:");
        SQLiteCursor cursor = db.queryFinalized("SELECT 42");
        rejects("You must call next before", false, () -> cursor.intValue(0));
        check(cursor.next() && cursor.intValue(0) == 42, "valid row changed");
        cursor.getPreparedStatement().requery();
        rejects("You must call next before", false, () -> cursor.intValue(0));
        check(cursor.next() && cursor.intValue(0) == 42, "reset did not restore stepping");
        check(!cursor.next(), "query did not finish");
        rejects("You must call next before", false, () -> cursor.intValue(0));
        cursor.dispose();
        db.close();
    }

    private static void registerBuffers() throws Exception {
        check(registerBuffersNative(), "buffer registration failed");
    }

    private static void valid() throws Exception {
        registerBuffers();
        SQLiteDatabase db = new SQLiteDatabase(":memory:");
        SQLitePreparedStatement stmt = db.executeFast("SELECT ?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8");
        stmt.bindInteger(1, 17);
        stmt.bindDouble(2, 1.25);
        stmt.bindLong(3, 1234567890123L);
        stmt.bindString(4, "A\u0000B\ud83d\ude00");
        stmt.bindNull(5);
        ByteBuffer direct = ByteBuffer.allocateDirect(4);
        direct.put(new byte[]{1, 0, 2, 3}).position(2);
        stmt.bindByteBuffer(6, direct);
        direct.put(0, (byte) 99);
        check(direct.position() == 2 && direct.limit() == 4, "bind changed direct-buffer cursors");
        NativeByteBuffer nativeBuffer = new NativeByteBuffer(4);
        nativeBuffer.writeBytes(new byte[]{4, 0, 5, 6});
        stmt.bindByteBuffer(7, nativeBuffer);
        nativeBuffer.reuse();
        stmt.bindTlObject(8, new TLObject() {
            @Override public int getObjectSize() { return 4; }
            @Override public void serializeToStream(OutputSerializedData stream) { stream.writeInt32(0x78563412); }
        });
        SQLiteCursor cursor = stmt.query(new Object[0]); // Reset preserves existing bindings.
        check(cursor.getColumnCount() == 8 && cursor.next(), "valid statement did not produce its row");
        check(cursor.intValue(0) == 17 && cursor.getTypeOf(0) == SQLiteCursor.FIELD_TYPE_INT, "integer changed");
        check(cursor.doubleValue(1) == 1.25 && cursor.getTypeOf(1) == SQLiteCursor.FIELD_TYPE_FLOAT, "double changed");
        check(cursor.longValue(2) == 1234567890123L, "long changed");
        check("A\u0000B\ud83d\ude00".equals(cursor.stringValue(3)), "text binding changed");
        check(cursor.isNull(4) && cursor.getTypeOf(4) == SQLiteCursor.FIELD_TYPE_NULL, "NULL changed");
        check(Arrays.equals(cursor.byteArrayValue(5), new byte[]{1, 0, 2, 3}), "direct blob not copied");
        check(Arrays.equals(cursor.byteArrayValue(6), new byte[]{4, 0, 5, 6}), "native blob not copied");
        check(Arrays.equals(cursor.byteArrayValue(7), new byte[]{0x12, 0x34, 0x56, 0x78}), "TL serialization changed");
        check(!cursor.next(), "valid statement did not finish");
        cursor.dispose();
        db.close();
    }

    private static void blobCopy() throws Exception {
        registerBuffers();
        SQLiteDatabase db = new SQLiteDatabase(":memory:");
        SQLiteCursor cursor = db.queryFinalized("SELECT X'110022FF'");
        check(cursor.next(), "blob row absent");
        NativeByteBuffer copy = cursor.byteBufferValue(0);
        cursor.dispose();
        db.close();
        check(copy.limit() == 4 && copy.buffer.get(0) == 17 && copy.buffer.get(3) == (byte) 255,
            "owned column copy did not survive cursor/database disposal");
        copy.reuse();
        copy.reuse();
    }

    private static String scalar(SQLiteDatabase db, String sql) throws Exception {
        SQLiteCursor cursor = db.queryFinalized(sql);
        try {
            check(cursor.next(), "missing scalar row");
            return cursor.stringValue(0);
        } finally { cursor.dispose(); }
    }

    private static void text(Path path) throws Exception {
        String[] values = {"", null, "RustGram \u0416\u00e9", "\ud83d\ude00", "A\u0000B\ud83d\ude00",
            "high\ud800end", "low\udc00end", "\udc00\ud800", "\u0000\u0000"};
        SQLiteDatabase db = new SQLiteDatabase(path.toString());
        db.executeFast("CREATE TABLE text_values (id INTEGER PRIMARY KEY, value TEXT)").stepThis().dispose();
        SQLitePreparedStatement insert = db.executeFast("INSERT INTO text_values VALUES (?1, ?2)");
        for (int i = 0; i < values.length; i++) {
            insert.requery();
            insert.bindInteger(1, i);
            insert.bindString(2, values[i]);
            insert.step();
        }
        insert.dispose();
        // Frozen bytes from the former C++ GetStringUTFChars binder, plus standard
        // SQLite UTF-8, literal NUL, unpaired UTF-16, and mixed segments in one row.
        String[] hex = {"41C08042EDA0BDEDB880", "F09F9880", "410042", "EDA080", "EDB080",
            "41C080F09F9880EDA0BDEDB88000", "F0808080", "E282", "EDA0"};
        String[] expected = {"A\u0000B\ud83d\ude00", "\ud83d\ude00", "A\u0000B", "\ud800", "\udc00",
            "A\u0000\ud83d\ude00\ud83d\ude00\u0000", "\ufffd\ufffd\ufffd\ufffd", "\ufffd\ufffd", "\ufffd\ufffd"};
        for (int i = 0; i < hex.length; i++) {
            db.executeFast("INSERT INTO text_values VALUES (" + (100 + i) + ", CAST(X'" + hex[i] + "' AS TEXT))")
                .stepThis().dispose();
        }
        check("41C08042EDA0BDEDB880".equals(scalar(db, "SELECT hex(value) FROM text_values WHERE id=4")),
            "binding changed the persisted modified UTF-8 contract");
        db.close();
        check(db.getSQLiteHandle() == 0, "file database did not close");
        db = new SQLiteDatabase(path.toString());
        for (int i = 0; i < values.length; i++) {
            check(Objects.equals(values[i], scalar(db, "SELECT value FROM text_values WHERE id=" + i)),
                "UTF-16 round trip changed at row " + i);
        }
        for (int i = 0; i < hex.length; i++) {
            check(expected[i].equals(scalar(db, "SELECT value FROM text_values WHERE id=" + (100 + i))),
                "legacy/standard/mixed text changed at fixture " + i);
            check(hex[i].equals(scalar(db, "SELECT hex(value) FROM text_values WHERE id=" + (100 + i))),
                "reading rewrote legacy/standard bytes at fixture " + i);
        }
        check("null".equals(scalar(db, "SELECT typeof(value) FROM text_values WHERE id=1")), "NULL became empty");
        check("text".equals(scalar(db, "SELECT typeof(value) FROM text_values WHERE id=0")), "empty became NULL");
        db.close();
    }

    private static void execute(SQLiteDatabase db, String sql) throws Exception {
        SQLitePreparedStatement stmt = db.executeFast(sql);
        try { check(stmt.step() == 1, "SQL did not complete: " + sql); }
        finally { stmt.dispose(); }
    }

    private static SQLiteException sqliteFailure(int code, Action action) throws Exception {
        try { action.run(); }
        catch (SQLiteException error) {
            if (code >= 0) check(error.errorCode == code, "wrong native SQLite code: " + error.errorCode + " " + error);
            return error;
        }
        throw new AssertionError("failed native transaction/statement returned normally");
    }

    private static void transactionState(SQLiteDatabase db, boolean active) {
        check(db.isInTransaction() == active, "Java transaction state disagrees with expected ownership");
        check(sqliteAutocommit(db.getSQLiteHandle()) != active, "actual SQLite transaction state disagrees");
    }

    private static SQLiteDatabase openFile(Path path) throws Exception {
        SQLiteDatabase db = new SQLiteDatabase(path.toString());
        check("delete".equals(scalar(db, "PRAGMA journal_mode=DELETE")), "fixture requires rollback journal mode");
        check("0".equals(scalar(db, "PRAGMA busy_timeout=0")), "fixture requires immediate busy errors");
        return db;
    }

    private static SQLiteDatabase transactionDatabase(Path path) throws Exception {
        SQLiteDatabase db = openFile(path);
        execute(db, "CREATE TABLE tx(value INTEGER PRIMARY KEY)");
        execute(db, "INSERT INTO tx VALUES(0)");
        return db;
    }

    private static void rows(SQLiteDatabase db, int expected) throws Exception {
        check(db.executeInt("SELECT count(*) FROM tx") == expected, "wrong committed/pending row count");
    }

    private static void reopenedAndIndependent(Path path, int expected, int nextValue) throws Exception {
        SQLiteDatabase db = openFile(path);
        rows(db, expected);
        transactionState(db, false);
        db.beginTransaction();
        execute(db, "INSERT INTO tx VALUES(" + nextValue + ")");
        db.commitTransaction();
        transactionState(db, false);
        db.close();
        check(db.getSQLiteHandle() == 0, "independent transaction database did not close");
        SQLiteDatabase reopened = openFile(path);
        rows(reopened, expected + 1);
        reopened.close();
    }

    private static void beginDenied(Path path) throws Exception {
        SQLiteDatabase db = transactionDatabase(path);
        setTransactionFaults(db.getSQLiteHandle(), 1); // SQLITE_AUTH for BEGIN, no invalid handles.
        sqliteFailure(23, db::beginTransaction);
        transactionState(db, false);
        db.commitTransaction(); // A failed BEGIN must not acquire Java transaction ownership.
        db.rollbackTransaction();
        transactionState(db, false);
        setTransactionFaults(db.getSQLiteHandle(), 0);
        db.beginTransaction();
        execute(db, "INSERT INTO tx VALUES(1)");
        db.commitTransaction();
        transactionState(db, false);
        db.close();
        reopenedAndIndependent(path, 2, 2);
    }

    private static void busyCommit(Path path, String recovery) throws Exception {
        SQLiteDatabase writer = transactionDatabase(path);
        SQLiteDatabase reader = openFile(path);
        reader.beginTransaction();
        SQLiteCursor held = reader.queryFinalized("SELECT value FROM tx");
        check(held.next(), "reader did not acquire its shared lock");
        writer.beginTransaction();
        execute(writer, "INSERT INTO tx VALUES(1)");
        sqliteFailure(5, writer::commitTransaction); // Real file-backed SQLITE_BUSY.
        transactionState(writer, true);
        rows(writer, 2);
        rows(reader, 1);
        sqliteFailure(-1, writer::beginTransaction); // Never implicitly retry a failed COMMIT.
        transactionState(writer, true);
        rows(reader, 1);
        if (recovery.equals("busy-rollback")) {
            writer.rollbackTransaction();
            transactionState(writer, false);
            rows(writer, 1);
            rows(reader, 1);
        }
        held.dispose();
        reader.rollbackTransaction();
        transactionState(reader, false);
        reader.close();
        int durable;
        if (recovery.equals("busy-retry")) {
            writer.commitTransaction(); // Explicit retry preserves the original successful batch.
            transactionState(writer, false);
            rows(writer, 2);
            durable = 2;
        } else {
            durable = 1;
        }
        // For busy-close the reader lock is gone, so an incorrect implicit retry
        // would now succeed and make the pending row durable. close must roll it back.
        writer.close();
        check(writer.getSQLiteHandle() == 0, "recovered writer did not close");
        reopenedAndIndependent(path, durable, 2);
    }

    private static void rollbackDenied(Path path) throws Exception {
        SQLiteDatabase db = transactionDatabase(path);
        db.beginTransaction();
        execute(db, "INSERT INTO tx VALUES(1)");
        setTransactionFaults(db.getSQLiteHandle(), 2);
        sqliteFailure(23, db::commitTransaction);
        transactionState(db, true);
        setTransactionFaults(db.getSQLiteHandle(), 4); // COMMIT is allowed; only ROLLBACK is denied.
        sqliteFailure(23, db::rollbackTransaction);
        transactionState(db, true);
        long address = db.getSQLiteHandle();
        db.close();
        check(db.getSQLiteHandle() == address, "failed close lost the live rollback-owned database");
        transactionState(db, true);
        rows(db, 2);
        SQLiteDatabase observer = openFile(path);
        rows(observer, 1);
        observer.close();
        setTransactionFaults(db.getSQLiteHandle(), 0);
        db.rollbackTransaction();
        transactionState(db, false);
        rows(db, 1);
        db.beginTransaction();
        execute(db, "INSERT INTO tx VALUES(2)");
        db.commitTransaction();
        transactionState(db, false);
        db.close();
        reopenedAndIndependent(path, 2, 3);
    }

    private static void successfulClose(Path path) throws Exception {
        SQLiteDatabase db = transactionDatabase(path);
        db.beginTransaction();
        execute(db, "INSERT INTO tx VALUES(1)");
        db.close(); // Preserve the existing successful implicit-commit-on-close contract.
        check(db.getSQLiteHandle() == 0, "successful transaction did not close");
        reopenedAndIndependent(path, 2, 2);
    }

    private static void partialFailure(Path path, String phase) throws Exception {
        SQLiteDatabase db = transactionDatabase(path);
        if (phase.equals("partial-step")) {
            execute(db, "CREATE TRIGGER fail_two BEFORE INSERT ON tx WHEN NEW.value=2 "
                + "BEGIN SELECT RAISE(ABORT, 'fixture abort'); END");
        }
        db.beginTransaction();
        execute(db, "INSERT INTO tx VALUES(1)");
        if (phase.equals("partial-prepare")) {
            sqliteFailure(-1, () -> db.executeFast("INSERT INTO missing_table VALUES(2)"));
        } else if (phase.equals("partial-bind")) {
            SQLitePreparedStatement stmt = db.executeFast("INSERT INTO tx VALUES(?1)");
            try { sqliteFailure(-1, () -> stmt.bindInteger(2, 2)); }
            finally { stmt.dispose(); }
        } else {
            sqliteFailure(-1, () -> execute(db, "INSERT INTO tx VALUES(2)"));
        }
        transactionState(db, true);
        rows(db, 2); // Successful later queries must not erase the known earlier failure.
        sqliteFailure(-1, db::beginTransaction);
        transactionState(db, true);
        db.close();
        check(db.getSQLiteHandle() == 0, "failed partial transaction did not roll back on close");
        reopenedAndIndependent(path, 1, 3);
    }

    private static void implicitRollback(Path path) throws Exception {
        SQLiteDatabase db = transactionDatabase(path);
        execute(db, "CREATE TRIGGER rollback_two BEFORE INSERT ON tx WHEN NEW.value=2 "
            + "BEGIN SELECT RAISE(ROLLBACK, 'fixture rollback'); END");
        db.beginTransaction();
        execute(db, "INSERT INTO tx VALUES(1)");
        sqliteFailure(-1, () -> execute(db, "INSERT INTO tx VALUES(2)"));
        transactionState(db, false); // SQLite itself ended this transaction on the statement error.
        db.rollbackTransaction();
        rows(db, 1);
        db.beginTransaction();
        execute(db, "INSERT INTO tx VALUES(3)");
        db.commitTransaction();
        transactionState(db, false);
        db.close();
        reopenedAndIndependent(path, 2, 4);
    }

    private static void transaction(String scenario, Path root) throws Exception {
        Path path = root.resolve(scenario + "-" + BuildVars.DEBUG_PRIVATE_VERSION + ".db");
        switch (scenario) {
            case "begin-denied": beginDenied(path); break;
            case "busy-retry": case "busy-rollback": case "busy-close": busyCommit(path, scenario); break;
            case "rollback-denied": rollbackDenied(path); break;
            case "successful-close": successfulClose(path); break;
            case "partial-prepare": case "partial-bind": case "partial-step": partialFailure(path, scenario); break;
            case "implicit-rollback": implicitRollback(path); break;
            default: throw new AssertionError(scenario);
        }
    }

    public static void main(String[] args) throws Exception {
        System.load(args[0]);
        String scenario = args[1];
        if (scenario.startsWith("statement:")) statement(scenario.substring(10));
        else if (scenario.startsWith("cursor:")) cursor(scenario.substring(7));
        else if (scenario.startsWith("database:")) database(scenario.substring(9));
        else if (scenario.startsWith("transaction:")) transaction(scenario.substring(12), Path.of(args[2]));
        else if (scenario.equals("busy-close")) busyClose();
        else if (scenario.equals("row-state")) rowState();
        else if (scenario.equals("valid")) valid();
        else if (scenario.equals("blob-copy")) blobCopy();
        else if (scenario.equals("text")) text(Path.of(args[2], "sqlite-text.db"));
        else throw new AssertionError(scenario);
        System.out.println("PASS " + scenario + " DEBUG_PRIVATE_VERSION=" + BuildVars.DEBUG_PRIVATE_VERSION);
    }
}
