package org.telegram.SQLite;

// Host declarations only: names and descriptors match the production native methods.
public final class SQLiteDatabase {
    public native long opendb(String fileName, String tempDir) throws SQLiteException;
    public native void closedb(long sqliteHandle) throws SQLiteException;
}
