/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.SQLite;

import android.os.SystemClock;

import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLObject;

import java.nio.ByteBuffer;

public class SQLitePreparedStatement {

    private boolean isFinalized = false;
    private long sqliteStatementHandle;
    private final SQLiteDatabase database;
    private boolean hasRow;

    private long startTime;
    private String query;

    public long getStatementHandle() {
        return sqliteStatementHandle;
    }

    public SQLitePreparedStatement(SQLiteDatabase db, String sql) throws SQLiteException {
        database = db;
        db.checkOpened();
        boolean success = false;
        try {
            sqliteStatementHandle = prepare(db.getSQLiteHandle(), sql);
            success = true;
        } finally {
            if (!success) {
                database.onTransactionError();
            }
        }
        if (BuildVars.LOGS_ENABLED) {
            query = sql;
            startTime = SystemClock.elapsedRealtime();
            /*if (BuildVars.DEBUG_PRIVATE_VERSION) {
                if (hashMap == null) {
                    hashMap = new HashMap<>();
                }
                hashMap.put(this, sql);
            }*/
        }
    }


    public SQLiteCursor query(Object[] args) throws SQLiteException {
        checkFinalized();
        boolean success = false;
        try {
            if (args == null) {
                throw new IllegalArgumentException();
            }
            hasRow = false;
            reset(sqliteStatementHandle);

            int i = 1;
            for (int a = 0; a < args.length; a++) {
                Object obj = args[a];
                if (obj == null) {
                    bindNull(sqliteStatementHandle, i);
                } else if (obj instanceof Integer) {
                    bindInt(sqliteStatementHandle, i, (Integer) obj);
                } else if (obj instanceof Double) {
                    bindDouble(sqliteStatementHandle, i, (Double) obj);
                } else if (obj instanceof String) {
                    bindString(sqliteStatementHandle, i, (String) obj);
                } else if (obj instanceof Long) {
                    bindLong(sqliteStatementHandle, i, (Long) obj);
                } else {
                    throw new IllegalArgumentException();
                }
                i++;
            }

            SQLiteCursor cursor = new SQLiteCursor(this);
            success = true;
            return cursor;
        } finally {
            if (!success) {
                database.onTransactionError();
            }
        }
    }

    public int step() throws SQLiteException {
        checkFinalized();
        hasRow = false;
        boolean success = false;
        try {
            int result = step(sqliteStatementHandle);
            hasRow = result == 0;
            success = result != -1;
            return result;
        } finally {
            if (!success) {
                database.onTransactionError();
            }
        }
    }

    public SQLitePreparedStatement stepThis() throws SQLiteException {
        step();
        return this;
    }

    public void requery() throws SQLiteException {
        checkFinalized();
        hasRow = false;
        boolean success = false;
        try {
            reset(sqliteStatementHandle);
            success = true;
        } finally {
            if (!success) {
                database.onTransactionError();
            }
        }
    }

    public void dispose() {
        finalizeQuery();
    }

    void checkFinalized() throws SQLiteException {
        if (isFinalized) {
            throw new SQLiteException("Prepared query finalized");
        }
        database.checkOpened();
    }

    void checkFinalizedUnchecked() {
        try {
            checkFinalized();
        } catch (SQLiteException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    boolean hasRow() {
        return hasRow;
    }

    public void finalizeQuery() {
        if (isFinalized) {
            return;
        }
        isFinalized = true;
        hasRow = false;
        long handle = sqliteStatementHandle;
        sqliteStatementHandle = 0;
        if (BuildVars.LOGS_ENABLED) {
            long diff = SystemClock.elapsedRealtime() - startTime;
            if (diff > 500) {
                FileLog.d("sqlite query " + query + " took " + diff + "ms");
            }
        }
        try {
            // sqlite3_finalize destroys the statement even if it reports an error.
            finalize(handle);
        } catch (SQLiteException e) {
            database.onTransactionError();
            if (BuildVars.LOGS_ENABLED) {
                FileLog.e(e.getMessage(), e);
            }
        }
    }

    public void bindInteger(int index, int value) throws SQLiteException {
        checkFinalized();
        boolean success = false;
        try {
            bindInt(sqliteStatementHandle, index, value);
            success = true;
        } finally {
            if (!success) {
                database.onTransactionError();
            }
        }
    }

    public void bindDouble(int index, double value) throws SQLiteException {
        checkFinalized();
        boolean success = false;
        try {
            bindDouble(sqliteStatementHandle, index, value);
            success = true;
        } finally {
            if (!success) {
                database.onTransactionError();
            }
        }
    }

    public void bindByteBuffer(int index, ByteBuffer value) throws SQLiteException {
        checkFinalized();
        boolean success = false;
        try {
            bindByteBuffer(sqliteStatementHandle, index, value, value.limit());
            success = true;
        } finally {
            if (!success) {
                database.onTransactionError();
            }
        }
    }

    public void bindByteBuffer(int index, NativeByteBuffer value) throws SQLiteException {
        checkFinalized();
        boolean success = false;
        try {
            bindByteBuffer(sqliteStatementHandle, index, value.buffer, value.limit());
            success = true;
        } finally {
            if (!success) {
                database.onTransactionError();
            }
        }
    }

    public void bindTlObject(int index, TLObject object) throws Exception {
        checkFinalized();
        boolean success = false;
        try {
            NativeByteBuffer data = new NativeByteBuffer(object.getObjectSize());
            try {
                object.serializeToStream(data);
                bindByteBuffer(index, data);
            } finally {
                data.reuse();
            }
            success = true;
        } finally {
            if (!success) {
                database.onTransactionError();
            }
        }
    }

    public void bindString(int index, String value) throws SQLiteException {
        checkFinalized();
        boolean success = false;
        try {
            bindString(sqliteStatementHandle, index, value);
            success = true;
        } finally {
            if (!success) {
                database.onTransactionError();
            }
        }
    }

    public void bindLong(int index, long value) throws SQLiteException {
        checkFinalized();
        boolean success = false;
        try {
            bindLong(sqliteStatementHandle, index, value);
            success = true;
        } finally {
            if (!success) {
                database.onTransactionError();
            }
        }
    }

    public void bindNull(int index) throws SQLiteException {
        checkFinalized();
        boolean success = false;
        try {
            bindNull(sqliteStatementHandle, index);
            success = true;
        } finally {
            if (!success) {
                database.onTransactionError();
            }
        }
    }

    // Implementation-only raw handles: the guarded wrappers and database must be
    // used on one serialized queue. Arbitrary/stale integers are not valid handles.
    native void bindByteBuffer(long statementHandle, int index, ByteBuffer value, int length) throws SQLiteException;
    native void bindString(long statementHandle, int index, String value) throws SQLiteException;
    native void bindInt(long statementHandle, int index, int value) throws SQLiteException;
    native void bindLong(long statementHandle, int index, long value) throws SQLiteException;
    native void bindDouble(long statementHandle, int index, double value) throws SQLiteException;
    native void bindNull(long statementHandle, int index) throws SQLiteException;
    native void reset(long statementHandle) throws SQLiteException;
    native long prepare(long sqliteHandle, String sql) throws SQLiteException;
    native void finalize(long statementHandle) throws SQLiteException;
    native int step(long statementHandle) throws SQLiteException;
}
