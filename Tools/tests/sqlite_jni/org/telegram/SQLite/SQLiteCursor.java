package org.telegram.SQLite;

public final class SQLiteCursor {
    public native int columnIntValue(long statementHandle, int columnIndex);
    public native String columnStringValue(long statementHandle, int columnIndex);
    public native byte[] columnByteArrayValue(long statementHandle, int columnIndex);
    public native long columnByteBufferValue(long statementHandle, int columnIndex);
}
