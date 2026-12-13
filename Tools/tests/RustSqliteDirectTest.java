import java.nio.ByteBuffer;
import java.util.Arrays;
import org.telegram.SQLite.SQLiteCursor;
import org.telegram.SQLite.SQLiteDatabase;
import org.telegram.SQLite.SQLiteException;
import org.telegram.SQLite.SQLitePreparedStatement;

public final class RustSqliteDirectTest {
    private static final SQLitePreparedStatement statements = new SQLitePreparedStatement();
    private static final SQLiteCursor cursor = new SQLiteCursor();

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static ByteBuffer direct(byte... bytes) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(bytes.length);
        buffer.put(bytes).clear();
        return buffer;
    }

    private static byte[] bytes(ByteBuffer buffer) {
        if (buffer == null) return null;
        byte[] result = new byte[buffer.capacity()];
        buffer.duplicate().clear().get(result);
        return result;
    }

    private static void row(long statement) throws SQLiteException {
        check(statements.step(statement) == 0, "expected SQLite row");
    }

    private static void blob(long statement, byte[] expected, String label) throws SQLiteException {
        row(statement);
        check(Arrays.equals(expected, cursor.columnByteArrayValue(statement, 0)), label + " blob mismatch");
        check(statements.step(statement) == 1, label + " did not finish");
        statements.reset(statement);
    }

    private static void reject(long statement, int index, ByteBuffer input, int length, String label)
            throws SQLiteException {
        byte[] previous = {23, 42, 0, (byte) 255};
        statements.bindByteBuffer(statement, 1, direct(previous), previous.length);
        byte[] before = bytes(input);
        int position = input == null ? 0 : input.position();
        int limit = input == null ? 0 : input.limit();
        boolean rejected = false;
        try {
            statements.bindByteBuffer(statement, index, input, length);
        } catch (SQLiteException expected) {
            rejected = true;
        }
        check(rejected, label + " accepted");
        check(Arrays.equals(before, bytes(input)), label + " changed input bytes");
        check(input == null || (input.position() == position && input.limit() == limit),
            label + " changed input cursors");
        blob(statement, previous, label + " changed previous binding");
    }

    private static void buffers(long db) throws SQLiteException {
        long statement = statements.prepare(db, "SELECT ?1");
        try {
            ByteBuffer owner = direct((byte) 99, (byte) 1, (byte) 0, (byte) 128, (byte) 255, (byte) 88);
            ByteBuffer slice = owner.duplicate().position(1).limit(5).slice();
            slice.position(1).limit(2);
            byte[] original = bytes(owner);
            statements.bindByteBuffer(statement, 1, slice, 4);
            blob(statement, new byte[]{1, 0, (byte) 128, (byte) 255}, "slice base/capacity");
            check(slice.position() == 1 && slice.limit() == 2, "bind changed slice cursors");
            check(Arrays.equals(original, bytes(owner)), "bind changed backing storage");

            ByteBuffer readOnly = slice.asReadOnlyBuffer();
            statements.bindByteBuffer(statement, 1, readOnly, 3);
            blob(statement, new byte[]{1, 0, (byte) 128}, "read-only prefix");
            check(readOnly.position() == 1 && readOnly.limit() == 2, "bind changed read-only cursors");

            ByteBuffer copied = direct((byte) 7, (byte) 8, (byte) 9);
            statements.bindByteBuffer(statement, 1, copied, 3);
            copied.put(0, (byte) 111);
            blob(statement, new byte[]{7, 8, 9}, "SQLITE_TRANSIENT copy");

            reject(statement, 1, slice, -1, "negative length");
            reject(statement, 1, slice, Integer.MIN_VALUE, "minimum length");
            reject(statement, 1, slice, 5, "length beyond slice capacity but inside owner");
            reject(statement, 1, slice, Integer.MAX_VALUE, "maximum length");
            reject(statement, 1, readOnly, 5, "oversized read-only buffer");
            reject(statement, 1, ByteBuffer.allocate(4), 4, "heap buffer");
            reject(statement, 1, ByteBuffer.allocate(0), 0, "empty heap buffer");
            reject(statement, 1, null, 0, "null buffer");
            reject(statement, 1, ByteBuffer.allocateDirect(0), 1, "nonempty length with empty buffer");
            reject(statement, 0, slice, 4, "zero bind index");
            reject(statement, 2, slice, 4, "bind index beyond parameter count");
        } finally {
            statements.finalize(statement);
        }
    }

    private static void emptyAndNull(long db) throws SQLiteException {
        long statement = statements.prepare(db, "SELECT ?1, typeof(?1), length(?1)");
        try {
            for (ByteBuffer buffer : new ByteBuffer[]{ByteBuffer.allocateDirect(0), direct((byte) 1)}) {
                statements.bindByteBuffer(statement, 1, buffer, 0);
                row(statement);
                check("blob".equals(cursor.columnStringValue(statement, 1)), "empty blob became NULL");
                check(cursor.columnIntValue(statement, 2) == 0, "empty blob length changed");
                check(cursor.columnByteArrayValue(statement, 0) == null, "empty array contract changed");
                check(cursor.columnByteBufferValue(statement, 0) == 0, "empty pooled buffer contract changed");
                statements.reset(statement);
            }
            statements.bindNull(statement, 1);
            row(statement);
            check("null".equals(cursor.columnStringValue(statement, 1)), "SQL NULL changed");
            check(cursor.columnByteArrayValue(statement, 0) == null, "NULL array contract changed");
            check(cursor.columnByteBufferValue(statement, 0) == 0, "NULL pooled buffer contract changed");
            statements.reset(statement);
            statements.bindString(statement, 1, null);
            row(statement);
            check("null".equals(cursor.columnStringValue(statement, 1)), "null string binding changed");
        } finally {
            statements.finalize(statement);
        }
    }

    private static void strings(long db) throws SQLiteException {
        long statement = statements.prepare(db, "SELECT hex(?1), ?1, '\u0416\u00e9'");
        try {
            // GetStringUTFChars uses modified UTF-8. Keep its existing bytes intact,
            // including encoded NUL and the surrogate pair for a supplementary character.
            statements.bindString(statement, 1, "A\u0000B\ud83d\ude00");
            row(statement);
            check("41C08042EDA0BDEDB880".equals(cursor.columnStringValue(statement, 0)),
                "modified UTF-8 binding bytes changed");
            statements.reset(statement);
            String text = "RustGram \u0416\u00e9";
            statements.bindString(statement, 1, text);
            row(statement);
            check(text.equals(cursor.columnStringValue(statement, 1)), "BMP text round-trip changed");
            check("\u0416\u00e9".equals(cursor.columnStringValue(statement, 2)), "SQL literal encoding changed");
        } finally {
            statements.finalize(statement);
        }
    }

    public static void main(String[] args) throws SQLiteException {
        System.load(args[0]);
        SQLiteDatabase database = new SQLiteDatabase();
        long db = database.opendb(":memory:", System.getProperty("java.io.tmpdir"));
        check(db != 0, "database did not open");
        try {
            buffers(db);
            emptyAndNull(db);
            strings(db);
        } finally {
            database.closedb(db);
        }
        System.out.println("SQLite JNI checks passed: real exports, blob bounds, rejected binding preservation, "
            + "slices, cursors, read-only inputs, transient copies, empty/NULL blobs and string encoding.");
    }
}
