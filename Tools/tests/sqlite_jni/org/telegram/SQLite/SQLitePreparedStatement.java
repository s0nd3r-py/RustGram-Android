package org.telegram.SQLite;

import java.nio.ByteBuffer;

public final class SQLitePreparedStatement {
    public native long prepare(long sqliteHandle, String sql) throws SQLiteException;
    public native void bindByteBuffer(long statementHandle, int index, ByteBuffer value, int length) throws SQLiteException;
    public native void bindString(long statementHandle, int index, String value) throws SQLiteException;
    public native void bindNull(long statementHandle, int index) throws SQLiteException;
    public native int step(long statementHandle) throws SQLiteException;
    public native void reset(long statementHandle) throws SQLiteException;
    public native void finalize(long statementHandle) throws SQLiteException;
}
