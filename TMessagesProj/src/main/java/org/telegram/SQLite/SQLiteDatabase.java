/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.SQLite;

import org.telegram.messenger.BuildVars;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ApplicationLoader;

public class SQLiteDatabase {

	// Database, statements and cursors are used on the same serialized storage queue.
	// Raw handles returned by the accessors do not extend their native lifetime.
	private long sqliteHandle;

	private boolean isOpen;
    private boolean inTransaction;
    // A known failure forbids implicit commits by close() or a later BEGIN.
    // An explicit commit remains available for deliberate recovery/retry.
    private boolean transactionFailed;

	public long getSQLiteHandle() {
		return sqliteHandle;
	}

	public SQLiteDatabase(String fileName) throws SQLiteException {
		sqliteHandle = opendb(fileName, ApplicationLoader.getFilesDirFixed().getPath());
		isOpen = true;
	}

	public boolean tableExists(String tableName) throws SQLiteException {
		checkOpened();
		String s = "SELECT rowid FROM sqlite_master WHERE type='table' AND name=?;";
		return executeInt(s, tableName) != null;
	}

    public SQLitePreparedStatement executeFast(String sql) throws SQLiteException {
        checkOpened();
        return new SQLitePreparedStatement(this, sql);
    }

	public Integer executeInt(String sql, Object... args) throws SQLiteException {
		checkOpened();
		SQLiteCursor cursor = queryFinalized(sql, args);
		try {
			if (!cursor.next()) {
				return null;
			}
			return cursor.intValue(0);
		} finally {
			cursor.dispose();
		}
	}

	public void explainQuery(String sql, Object... args) throws SQLiteException {
		checkOpened();
		SQLiteCursor cursor = new SQLitePreparedStatement(this, "EXPLAIN QUERY PLAN " + sql).query(args);
		while (cursor.next()) {
			int count = cursor.getColumnCount();
			StringBuilder builder = new StringBuilder();
			for (int a = 0; a < count; a++) {
			    builder.append(cursor.stringValue(a)).append(", ");
            }
            FileLog.d("EXPLAIN QUERY PLAN " + builder.toString());
		}
		cursor.dispose();
	}

	public SQLiteCursor queryFinalized(String sql, Object... args) throws SQLiteException {
		checkOpened();
		return new SQLitePreparedStatement(this, sql).query(args);
	}

	public void close() {
		if (isOpen) {
			try {
                if (transactionFailed) {
                    rollbackTransaction();
                } else {
                    commitTransaction();
                }
				closedb(sqliteHandle);
				sqliteHandle = 0;
				isOpen = false;
			} catch (SQLiteException e) {
				if (BuildVars.LOGS_ENABLED) {
					FileLog.e(e.getMessage(), e);
				}
			}
		}
	}

	void checkOpened() throws SQLiteException {
		if (!isOpen) {
			throw new SQLiteException("Database closed");
		}
	}

	void checkOpenedUnchecked() {
		try {
			checkOpened();
		} catch (SQLiteException e) {
			throw new IllegalStateException(e.getMessage(), e);
		}
	}

	public void finalize() throws Throwable {
        super.finalize();
		close();
	}

    public void beginTransaction() throws SQLiteException {
        checkOpened();
        if (inTransaction) {
			if (transactionFailed) {
				throw new SQLiteException("Transaction failed; rollback or explicit commit required");
			}
			if (BuildVars.DEBUG_PRIVATE_VERSION) {
				throw new SQLiteException("database already in transaction");
			} else {
				commitTransaction();
			}
        }
        beginTransaction(sqliteHandle);
        inTransaction = true;
        transactionFailed = false;
    }

    // JNI can propagate SQLiteException at runtime without changing this existing
    // source-compatible signature. Callers must treat only a normal return as commit.
    public void commitTransaction() {
        checkOpenedUnchecked();
        if (!inTransaction) {
            return;
        }
        try {
            commitTransaction(sqliteHandle);
            inTransaction = false;
            transactionFailed = false;
        } finally {
            if (inTransaction) {
                onTransactionError();
            }
        }
    }

    // Like commitTransaction(), native failures propagate as SQLiteException.
    // Failure retains ownership while SQLite still has an active transaction.
    public void rollbackTransaction() {
        checkOpenedUnchecked();
        if (!inTransaction) {
            return;
        }
        try {
            rollbackTransaction(sqliteHandle);
            inTransaction = false;
            transactionFailed = false;
        } finally {
            if (inTransaction) {
                onTransactionError();
            }
        }
    }

    public boolean isInTransaction() {
        checkOpenedUnchecked();
        return inTransaction;
    }

    void onTransactionError() {
        if (inTransaction) {
            // Some statement/I/O errors cause SQLite to roll back automatically.
            // Preserve ownership after BUSY/AUTH, but do not invent a transaction
            // after SQLite has already ended it.
            inTransaction = isTransactionActive(sqliteHandle);
            transactionFailed = inTransaction;
        }
    }

	native long opendb(String fileName, String tempDir) throws SQLiteException;
	native void closedb(long sqliteHandle) throws SQLiteException;
    native void beginTransaction(long sqliteHandle);
    native void commitTransaction(long sqliteHandle);
    native void rollbackTransaction(long sqliteHandle);
    native boolean isTransactionActive(long sqliteHandle);
}
