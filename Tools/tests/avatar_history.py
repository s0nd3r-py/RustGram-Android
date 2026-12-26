"""Exercise production avatar pagination and SQL through a deterministic JVM/SQLite bridge."""
import sqlite3
from pathlib import Path
from subprocess import PIPE, Popen, run
from tempfile import TemporaryDirectory

SOURCE = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java/org/telegram/messenger'
controller = (SOURCE / 'MessagesController.java').read_text(encoding='utf-8')
storage = (SOURCE / 'MessagesStorage.java').read_text(encoding='utf-8')
history = controller[controller.index('private final LongSparseArray<DialogPhotos>'):controller.index('public void blockPeer(')]
cache = storage[storage.index('// BEGIN DIALOG PHOTO CACHE'):storage.index('// END DIALOG PHOTO CACHE')]
checks = storage[storage.index('private boolean isStorageTargetCurrent'):storage.index('private static boolean indexExists')]
checks += storage[storage.index('private static void stepStorageStatement'):storage.index('private boolean buildDeferredIndex')]
assert 'dialogPhotos.clear();' in controller[controller.index('public void cleanup()'):controller.index('private final LongSparseArray<DialogPhotos>')]

harness = r'''
import java.util.*;
import java.io.*;

class MessagesController {
    static class TLObject {}
    static class TLRPC {
        static class User {}
        static class Chat {}
        static class UserFull { Photo personal_photo, fallback_photo; }
        static class Photo {
            long id; byte[] file_reference;
            int getObjectSize() { return 8; }
            void serializeToStream(NativeByteBuffer data) { assert file_reference != null; data.id = id; }
            static Photo TLdeserialize(long id) { return photo(id); }
        }
        static class TL_photo extends Photo {}
        static class TL_photoEmpty extends Photo {}
        static class TL_photos_getUserPhotos extends TLObject { int offset, limit; Object user_id; }
        static class TL_messages_search extends TLObject { int add_offset, limit; Object filter, peer; String q; }
        static class TL_inputMessagesFilterChatPhotos {}
        static class photos_Photos extends TLObject {
            int count;
            ArrayList<Photo> photos = new ArrayList<>();
            ArrayList<User> users = new ArrayList<>();
        }
        static class messages_Messages extends TLObject {
            int count;
            ArrayList<Message> messages = new ArrayList<>();
            ArrayList<User> users = new ArrayList<>();
            ArrayList<Chat> chats = new ArrayList<>();
        }
        static class TL_messages_messagesNotModified extends messages_Messages {}
        static class Message { Action action; }
        static class Action { Photo photo; }
    }
    static class Dispatch {
        final Queue<Runnable> tasks = new ArrayDeque<>();
        boolean accepting = true;
        boolean postRunnable(Runnable task) { if (accepting) tasks.add(task); return accepting; }
        void next() { tasks.remove().run(); }
        void drain() { while (!tasks.isEmpty()) next(); }
    }
    static class StorageIdentity {
        static long epoch = 1;
        static long captureStorageGeneration(int account) { return epoch; }
        static boolean isStorageGenerationCurrent(int account, long generation) { return generation == epoch; }
    }
    static class SQLiteException extends Exception { SQLiteException(String text) { super(text); } }
    static class NativeByteBuffer {
        static int live;
        long id;
        NativeByteBuffer(int size) { live++; }
        void reuse() { assert --live >= 0; }
    }
    static class SQLiteDatabase {
        static final BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
        static int statements, cursors;
        int commits, rollbacks;
        boolean transaction, busyInsert;
        // The Python parent executes production SQL in an in-memory database, never an account file.
        String execute(String sql, Object... args) {
            StringBuilder line = new StringBuilder(sql);
            for (Object item : args) line.append('\t').append(item);
            System.out.println(line);
            try { return Objects.requireNonNull(input.readLine()); }
            catch (IOException e) { throw new AssertionError(e); }
        }
        Integer executeInt(String sql, Object... args) {
            String result = execute(sql, args);
            return result.isEmpty() ? null : Integer.valueOf(result);
        }
        SQLiteCursor queryFinalized(String sql, Object... args) { return new SQLiteCursor(execute(sql, args)); }
        SQLitePreparedStatement executeFast(String sql) { return new SQLitePreparedStatement(this, sql); }
        boolean isInTransaction() { return transaction; }
        void beginTransaction() { assert !transaction; execute("BEGIN"); transaction = true; }
        void commitTransaction() { assert transaction; execute("COMMIT"); commits++; transaction = false; }
        void rollbackTransaction() { assert transaction; execute("ROLLBACK"); rollbacks++; transaction = false; }
    }
    static class SQLitePreparedStatement {
        final SQLiteDatabase db; final String sql;
        Object[] args = new Object[0];
        SQLitePreparedStatement(SQLiteDatabase db, String sql) { this.db = db; this.sql = sql; SQLiteDatabase.statements++; }
        void requery() { args = new Object[4]; }
        void bindLong(int index, long n) { args[index-1] = n; }
        void bindInteger(int index, int n) { args[index-1] = n; }
        void bindByteBuffer(int index, NativeByteBuffer n) { args[index-1] = n.id; }
        int step() {
            if (db.busyInsert && args.length > 0) return -1;
            db.execute(sql, args);
            return 1;
        }
        void dispose() { SQLiteDatabase.statements--; }
    }
    static class SQLiteCursor {
        final String[] rows; String[] current; int pos;
        SQLiteCursor(String data) { rows = data.isEmpty() ? new String[0] : data.split(";"); SQLiteDatabase.cursors++; }
        boolean next() {
            if (pos == rows.length) return false;
            current = rows[pos++].split(","); return true;
        }
        int intValue(int column) { return Integer.parseInt(current[column]); }
        long longValue(int column) { return Long.parseLong(current[column]); }
        TLRPC.Photo tlObjectValue(int column, java.util.function.LongFunction<TLRPC.Photo> reader, boolean strict) {
            return reader.apply(longValue(column));
        }
        void dispose() { SQLiteDatabase.cursors--; }
    }
    static class MessagesStorage {
        int currentAccount = 1, errors;
        final Dispatch storageQueue = new Dispatch();
        final SQLiteDatabase database = new SQLiteDatabase();
        Dispatch getStorageQueue() { return storageQueue; }
        void checkSQLException(Throwable e) { errors++; }
        void putUsersAndChats(List<TLRPC.User> users, List<TLRPC.Chat> chats, boolean transaction, boolean queued) {}
        CHECKS_AND_CACHE
    }
    static class LongSparseArray<T> extends HashMap<Long,T> {}
    static class FileLog { static void e(Throwable error) {} }
    static class NotificationCenter {
        static int dialogPhotosUpdate = 1;
        int events;
        void postNotificationName(int id, DialogPhotos target) { assert id == dialogPhotosUpdate; events++; }
    }
    final NotificationCenter notifications = new NotificationCenter();
    final MessagesStorage storage = new MessagesStorage();
    final Dispatch ui = new Dispatch();
    MessagesStorage getMessagesStorage() { return storage; }
    NotificationCenter getNotificationCenter() { return notifications; }
    MessagesController getUserConfig() { return this; }
    long owner = 42;
    long getClientUserId() { return owner; }
    TLRPC.User user = new TLRPC.User();
    TLRPC.UserFull full = new TLRPC.UserFull();
    TLRPC.User getUser(long id) { return user; }
    TLRPC.UserFull getUserFull(long id) { return full; }
    Object getInputUser(TLRPC.User value) { return value; }
    Object getInputPeer(long id) { return id; }
    void putUsers(List<TLRPC.User> values, boolean cached) {}
    void putChats(List<TLRPC.Chat> values, boolean cached) {}
    void runOnStorageUiThread(Runnable task) { ui.postRunnable(task); }
    interface Reply { void run(TLObject result, Object error); }
    final Queue<Reply> calls = new ArrayDeque<>();
    boolean throwOnSend;
    int start, limit;
    int sendStorageRequest(TLObject request, Reply reply) {
        if (throwOnSend) throw new IllegalStateException();
        if (request instanceof TLRPC.TL_photos_getUserPhotos) {
            TLRPC.TL_photos_getUserPhotos q = (TLRPC.TL_photos_getUserPhotos) request;
            start = q.offset; limit = q.limit;
        } else {
            TLRPC.TL_messages_search q = (TLRPC.TL_messages_search) request;
            start = q.add_offset; limit = q.limit;
        }
        calls.add(reply); return 1;
    }
    HISTORY_CLASS
    static TLRPC.Photo photo(long id) {
        TLRPC.Photo item = new TLRPC.TL_photo(); item.id = id; return item;
    }
    static TLRPC.photos_Photos page(int count, long... ids) {
        TLRPC.photos_Photos items = new TLRPC.photos_Photos(); items.count = count;
        for (long id : ids) items.photos.add(photo(id));
        return items;
    }
    static TLRPC.messages_Messages search(int count, long... ids) {
        TLRPC.messages_Messages result = new TLRPC.messages_Messages(); result.count = count;
        for (long id : ids) {
            TLRPC.Message message = new TLRPC.Message();
            if (id != 0) { message.action = new TLRPC.Action(); message.action.photo = photo(id); }
            result.messages.add(message);
        }
        return result;
    }
    void reply(TLObject response) { calls.remove().run(response, response == null ? new Object() : null); ui.drain(); }
    static void ids(List<TLRPC.Photo> list, long... ids) {
        assert list.size() == ids.length : list.size();
        for (int i = 0; i < ids.length; i++) {
            assert ids[i] == 0 ? list.get(i) == null : list.get(i).id == ids[i] : i;
        }
    }
    void exercise() {
        final Dispatch queue = storage.storageQueue;
        final SQLiteDatabase db = storage.database;
        DialogPhotos h = getDialogPhotos(owner);
        user = null; h.loadAfter(0,true); assert calls.isEmpty();
        user = new TLRPC.User(); throwOnSend = true; h.loadAfter(0,true); assert calls.isEmpty();
        throwOnSend = false; h.loadAfter(0,true); h.loadAfter(0,true);
        assert calls.size() == 1 && start == 0 && limit == DialogPhotos.STEP;
        reply(null); h.loadAfter(0,true); reply(new TLObject()); h.loadAfter(0,true);
        reply(page(Integer.MAX_VALUE, 1)); assert !h.loaded;
        h.loadAfter(0,true); reply(page(6, 10, 11));
        assert h.loaded && !h.fromCache; ids(h.photos, 10,11,0,0,0,0);
        h.loadAfter(-1,false); assert start == 2 && limit == 4;
        reply(null); h.loadAfter(-1,false); assert start == 2 && limit == 4;
        reply(page(0, 12,13,14)); ids(h.photos, 10,11,12,13,14);
        h.load(3,80); reply(page(5, 13,14)); ids(h.photos,10,11,12,13,14);
        h.addPhotoAtStart(photo(14)); h.addPhotoAtStart(photo(14)); ids(h.photos,14,10,11,12,13);
        h.addPhotoAtStart(new TLRPC.TL_photoEmpty()); h.addPhotoAtStart(photo(0)); ids(h.photos,14,10,11,12,13);
        h.moveToStart(3); ids(h.photos,12,14,10,11,13);
        h.removePhoto(14); ids(h.photos,12,10,11,13);
        // The first pending write must still see the original snapshot, including unloaded positions.
        queue.next(); ids(storage.readDialogPhotos(owner), 10,11,0,0,0,0);
        queue.drain(); ids(storage.readDialogPhotos(owner),12,10,11,13);
        storage.clearUserPhoto(owner,10); storage.clearUserPhoto(owner,10); queue.drain();
        ids(storage.readDialogPhotos(owner),12,11,13);
        db.busyInsert = true; h.addPhotoAtStart(photo(20)); queue.drain(); db.busyInsert = false;
        assert storage.errors == 1 && db.rollbacks == 1 && !db.transaction;
        ids(storage.readDialogPhotos(owner),12,11,13);
        // Refuse another account's queued write and do not commit over an outer transaction.
        h.addPhotoAtStart(photo(21)); StorageIdentity.epoch++; queue.drain(); ids(storage.readDialogPhotos(owner),12,11,13);
        db.beginTransaction(); storage.clearUserPhotos(owner); queue.drain(); assert db.transaction; db.rollbackTransaction();
        ids(storage.readDialogPhotos(owner),12,11,13);
        // Exercise invalid slots, duplicate positions, mismatched blob IDs, sparse rows and a signed 64-bit ID.
        db.execute("REPLACE INTO dialog_photos_count VALUES(66,4)");
        db.execute("INSERT INTO dialog_photos VALUES(66,81,-1,81),(66,82,4,82),(66,83,0,88),(66,84,1,84),(66,85,1,85),(66,-5000000001,3,-5000000001)");
        ids(storage.readDialogPhotos(66),0,84,0,-5000000001L);
        db.execute("REPLACE INTO dialog_photos_count VALUES(66,2147483647)");
        ids(storage.readDialogPhotos(66));
        db.execute("REPLACE INTO dialog_photos_count VALUES(66,4)");
        DialogPhotos other = getDialogPhotos(66);
        other.addPhotoAtStart(photo(8)); assert other.photos.isEmpty() && calls.isEmpty();
        other.loadCache(); other.loadCache(); assert queue.tasks.size() == 1;
        queue.drain(); assert other.photos.isEmpty(); ui.drain();
        ids(other.photos,0,84,0,-5000000001L); assert other.fromCache && !other.loaded;
        assert calls.size() == 1 && start == 0;
        full.personal_photo = photo(33); reply(page(0,33,34,34,35)); ids(other.photos,34,35);
        full.personal_photo = null; full.fallback_photo = photo(99);
        h.addPhotoAtStart(photo(99)); assert h.photos.get(0).id == 21;
        full.fallback_photo = null; queue.drain();
        // Old cache, old network and old login callbacks must not overwrite newer state.
        dialogPhotos.clear(); h = getDialogPhotos(owner); h.loadCache(); queue.drain();
        h.addPhotoAtStart(photo(100)); ui.drain(); ids(h.photos,100); assert calls.size() == 1;
        ids(storage.readDialogPhotos(owner),12,11,13);
        h.reset(); assert !h.loaded && h.fromCache;
        h.loadAfter(0,true); assert calls.size() == 2;
        reply(page(0,101)); ids(h.photos); reply(page(0,102,103)); ids(h.photos,102,103);
        h.loadCache(); assert calls.size() == 1;
        h.addPhotoAtStart(photo(104)); assert calls.size() == 2;
        reply(page(0,102,103)); ids(h.photos,104,102,103);
        reply(page(0,104,102,103)); ids(h.photos,104,102,103);
        h.loadCache(); int before = notifications.events; owner = 43;
        reply(page(0,1000)); assert notifications.events == before && getDialogPhotos(42) != h;
        h.removePhoto(104); ids(h.photos,104,102,103);
        queue.drain();
        // Filtered service messages and duplicate photo IDs consume search offsets but no visible slot.
        DialogPhotos chat = getDialogPhotos(-3);
        chat.loadAfter(0,true); reply(new TLRPC.TL_messages_messagesNotModified());
        chat.loadAfter(0,true); reply(search(7,52,0,52,53)); ids(chat.photos,52,53,0,0,0);
        chat.loadAfter(2,true); assert start == 4 && limit == 3;
        reply(search(7,54,0,55)); ids(chat.photos,52,53,54,55);
        chat.moveToStart(3); ids(chat.photos,55,52,53,54);
        chat.addPhotoAtStart(photo(56)); ids(chat.photos,56,55,52,53,54);
        chat.loadAfter(0,false); assert calls.isEmpty(); queue.drain();
        ids(storage.readDialogPhotos(-3),56,55,52,53,54);
        // Reverse reads at position zero include that position, even with a loaded suffix.
        h = getDialogPhotos(owner); h.load(1,2); reply(page(3,7,8)); ids(h.photos,0,7,8);
        h.loadAfter(0,false); assert start == 0 && limit == 1;
        reply(page(3,6)); ids(h.photos,6,7,8);
        h.reset(); h.loadAfter(0,true); reply(page(200,1));
        assert start == 120 && limit == 80; reply(page(200,121));
        h.loadAfter(119,false); assert start == 40 && limit == 80; reply(null);
        h.loadAfter(1,true); assert start == 1 && limit == 80; reply(null);
        queue.drain(); queue.accepting = false;
        h = getDialogPhotos(67); h.loadCache(); assert start == 0 && limit == 80;
        reply(page(0)); h.loadAfter(0,true); assert calls.isEmpty();
        assert NativeByteBuffer.live == 0 && SQLiteDatabase.statements == 0 && SQLiteDatabase.cursors == 0;
        assert storage.errors == 1;
    }
    public static void main(String[] args) { new MessagesController().exercise(); }
}
'''
with TemporaryDirectory() as tmp:
    source = Path(tmp) / 'MessagesController.java'
    source.write_text(harness.replace('HISTORY_CLASS', history).replace('CHECKS_AND_CACHE', checks + cache)
                      .replace('me.s0nd3r.rustgram.core.RustEventDispatcher', 'StorageIdentity'), encoding='utf-8')
    run(['javac', '-encoding', 'UTF-8', '-d', tmp, source], check=True)
    db = sqlite3.connect(':memory:', isolation_level=None)
    for table in ('dialog_photos', 'dialog_photos_count'):
        schema = storage.split('"CREATE TABLE ' + table + '(', 1)[1].split('"', 1)[0]
        db.execute('CREATE TABLE ' + table + '(' + schema)
    with Popen(['java', '-ea', '-cp', tmp, 'MessagesController'], cwd=tmp,
               stdin=PIPE, stdout=PIPE, text=True) as process:
        for line in process.stdout:
            sql, *bindings = line.rstrip('\n').split('\t')
            rows = db.execute(sql, [int(n) for n in bindings]).fetchall()
            print(';'.join(','.join(str(n) for n in row) for row in rows), file=process.stdin, flush=True)
        if process.wait(timeout=10):
            raise RuntimeError('Avatar history regression')
    db.close()
