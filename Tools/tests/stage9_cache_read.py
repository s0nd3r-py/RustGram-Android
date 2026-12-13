#!/usr/bin/env python3
"""Exercise the extracted production MessagesStorage Rust-user read path.

This is a host regression for the Java caller and its SQL fallback. The small
Rust-cache adapter is synthetic; source assertions separately pin the current
production adapter to authenticated storage sessions and generation-bound
writers. No database, Android runtime, account data, or network is used.
Requires Python 3 and a JDK (javac/java).
"""

from pathlib import Path
import re
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]
STORAGE = ROOT / "TMessagesProj/src/main/java/org/telegram/messenger/MessagesStorage.java"
DISPATCHER = ROOT / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustEventDispatcher.kt"


def java_block(source: str, start: int) -> str:
    opening = source.index("{", start)
    depth = 0
    token_re = re.compile(r'"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*[\s\S]*?\*/|[{}]')
    for token in token_re.finditer(source[opening:]):
        if token.group() == "{":
            depth += 1
        elif token.group() == "}":
            depth -= 1
            if depth == 0:
                return source[start:opening + token.end()]
    raise ValueError("Unterminated Java method")


def methods(source: str, name: str) -> list[str]:
    declarations = list(re.finditer(
        r"(?m)^    (?:public|private|protected)[^\n]*\b" + re.escape(name) + r"\([^\n]*\)\s*(?:throws [^{]+)?\{",
        source,
    ))
    if not declarations:
        raise ValueError(f"Missing production Java method: {name}")
    return [java_block(source, match.start()) for match in declarations]


def region(source: str, begin: str, end: str) -> str:
    left, right = f"// BEGIN {begin}", f"// END {end}"
    if source.count(left) != 1 or source.count(right) != 1:
        raise ValueError(f"Missing unique production region {begin}")
    return source.split(left, 1)[1].split(right, 1)[0]


def production_source_checks(storage: str, dispatcher: str) -> None:
    # The exercised reader is in the production storage class and its Rust hit
    # is only the fast path: missing ids continue into the original SQL query.
    rust_reader = methods(storage, "loadCachedUserFromRust")[0]
    assert "RustEventDispatcher.getCachedUserBuffer(currentAccount, uid, rustStatus)" in rust_reader
    user_readers = methods(storage, "getUsersInternal")
    array_reader = next(method for method in user_readers if "ArrayList<Long> userIds" in method and "boolean putUnknown" in method)
    set_reader = next(method for method in user_readers if "HashSet<Long> userIds" in method)
    for method in (array_reader, set_reader):
        assert "loadCachedUserFromRust" in method
        assert method.index("loadCachedUserFromRust") < method.index("database.queryFinalized")
        assert "if (!userIds.isEmpty())" in method

    # Cache population and status-only updates carry the generation captured by
    # their storage task; reads are bound to the currently authenticated session.
    user_writer = methods(storage, "putUsersInternal")[0]
    status_writer = methods(storage, "updateUsersInternal")[0]
    assert "cacheUserBuffer(currentAccount, user.id, data.getAddress(), statusExpires,\n                    storageGeneration)" in user_writer
    assert "updateUserStatusL1(currentAccount, user.id, st,\n                            storageGeneration)" in status_writer
    direct_cache = region(dispatcher, "DIRECT CACHE IDENTITY", "DIRECT CACHE IDENTITY")
    assert re.search(r"fun getCachedUserBuffer\(account: Int, userId: Long, outStatus: IntArray\).*?withStorageSession\(account", direct_cache, re.S)
    assert "nativeGetCachedUserBuffer(account, userId, outStatus)" in direct_cache
    session_identity = region(dispatcher, "ACCOUNT STORAGE IDENTITY", "ACCOUNT STORAGE IDENTITY")
    assert "current.identity == identity && current.path == path" in session_identity
    assert "current.identity != authenticatedIdentity(account)" in session_identity
    assert "current.generation.toLong() != generation" in session_identity


JAVA_SOURCES = {
    "org/telegram/messenger/MessagesStorage.java": r'''package org.telegram.messenger;

import java.util.*;
import org.telegram.SQLite.SQLiteCursor;
import org.telegram.messenger.RustEventDispatcher;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLRPC;
import android.text.TextUtils;

public final class MessagesStorage {
    private final int currentAccount;
    final FakeDatabase database;
    private final MessagesController controller;
    MessagesStorage(int account, FakeDatabase database, MessagesController controller) {
        currentAccount = account; this.database = database; this.controller = controller;
    }
    private MessagesController getMessagesController() { return controller; }
    private void checkSQLException(Exception error) { throw new RuntimeException(error); }
    // Exact methods extracted from production MessagesStorage.java:
__PRODUCTION__
}
''',
    "org/telegram/messenger/MessagesController.java": r'''package org.telegram.messenger;
import java.util.HashMap;
import org.telegram.tgnet.TLRPC;
public final class MessagesController {
    private final HashMap<Long, TLRPC.User> users = new HashMap<>();
    TLRPC.User getUser(long id) { return users.get(id); }
    void putUser(TLRPC.User user, boolean fromCache, boolean update) { users.put(user.id, user); }
}
''',
    "org/telegram/messenger/FakeDatabase.java": r'''package org.telegram.messenger;
import java.util.*;
import org.telegram.SQLite.SQLiteCursor;
import org.telegram.tgnet.TLRPC;
public final class FakeDatabase {
    final Map<Long, TLRPC.User> users = new HashMap<>();
    int queries;
    String lastSql;
    SQLiteCursor queryFinalized(String sql) {
        queries++; lastSql = sql;
        ArrayList<TLRPC.User> rows = new ArrayList<>();
        int left = sql.indexOf("IN(") + 3, right = sql.indexOf(')', left);
        if (left >= 3 && right >= 0) {
            for (String token : sql.substring(left, right).split(",")) {
                try { TLRPC.User user = users.get(Long.parseLong(token.trim())); if (user != null) rows.add(user); }
                catch (NumberFormatException ignored) { }
            }
        }
        return new SQLiteCursor(rows);
    }
}
''',
    "org/telegram/messenger/RustEventDispatcher.java": r'''package org.telegram.messenger;
import java.util.*;
import org.telegram.tgnet.BufferPool;
public final class RustEventDispatcher {
    private static final class Session {
        final long owner, generation;
        final Map<Long, byte[]> bytes = new HashMap<>();
        final Map<Long, Integer> statuses = new HashMap<>();
        Session(long owner, long generation) { this.owner = owner; this.generation = generation; }
    }
    private static final Map<Integer, Session> sessions = new HashMap<>();
    public static boolean isReady() { return true; }
    public static void open(int account, long owner, long generation) { sessions.put(account, new Session(owner, generation)); }
    public static void seed(int account, long owner, long generation, long userId, byte[] bytes, int status) {
        Session s = sessions.get(account);
        if (s == null || s.owner != owner || s.generation != generation) throw new IllegalStateException("inactive test session");
        s.bytes.put(userId, bytes.clone()); s.statuses.put(userId, status);
    }
    public static long getCachedUserBuffer(int account, long userId, int[] outStatus) {
        Session s = sessions.get(account);
        if (s == null || s.owner != UserConfig.identity(account)) return 0;
        byte[] bytes = s.bytes.get(userId);
        if (bytes == null) return 0;
        if (outStatus.length != 0) outStatus[0] = s.statuses.getOrDefault(userId, 0);
        return BufferPool.allocate(bytes);
    }
}
''',
    "org/telegram/messenger/UserConfig.java": r'''package org.telegram.messenger;
public final class UserConfig {
    private static final long[] identities = new long[2];
    public static long identity(int account) { return identities[account]; }
    public static void setIdentity(int account, long identity) { identities[account] = identity; }
}
''',
    "org/telegram/messenger/FileLog.java": r'''package org.telegram.messenger;
public final class FileLog { public static void e(Exception error) { throw new AssertionError(error); } }
''',
    "android/text/TextUtils.java": r'''package android.text;
import java.util.Iterator;
public final class TextUtils {
    public static String join(CharSequence delimiter, Iterable<?> values) {
        StringBuilder out = new StringBuilder(); Iterator<?> it = values.iterator();
        while (it.hasNext()) { if (out.length() > 0) out.append(delimiter); out.append(it.next()); }
        return out.toString();
    }
}
''',
    "org/telegram/SQLite/SQLiteCursor.java": r'''package org.telegram.SQLite;
import java.util.*;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLRPC;
public final class SQLiteCursor {
    private final List<TLRPC.User> rows; private int index = -1;
    public SQLiteCursor(List<TLRPC.User> rows) { this.rows = rows; }
    public boolean next() { return ++index < rows.size(); }
    public NativeByteBuffer byteBufferValue(int column) { return NativeByteBuffer.fromUser(rows.get(index)); }
    public int intValue(int column) { return rows.get(index).status == null ? 0 : rows.get(index).status.expires; }
    public void dispose() { }
}
''',
    "org/telegram/tgnet/NativeByteBuffer.java": r'''package org.telegram.tgnet;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
public final class NativeByteBuffer {
    private final byte[] bytes; private int position;
    private NativeByteBuffer(byte[] bytes) { this.bytes = bytes.clone(); }
    public static NativeByteBuffer wrap(long address) { return new NativeByteBuffer(BufferPool.get(address)); }
    public static NativeByteBuffer fromUser(TLRPC.User user) { return new NativeByteBuffer(user.encode()); }
    public int readInt32(boolean exception) {
        if (position + 4 > bytes.length) throw new IllegalArgumentException("short buffer");
        int result = ByteBuffer.wrap(bytes, position, 4).order(ByteOrder.LITTLE_ENDIAN).getInt(); position += 4; return result;
    }
    public long readInt64() {
        if (position + 8 > bytes.length) throw new IllegalArgumentException("short buffer");
        long result = ByteBuffer.wrap(bytes, position, 8).order(ByteOrder.LITTLE_ENDIAN).getLong(); position += 8; return result;
    }
    public void reuse() { }
}
''',
    "org/telegram/tgnet/BufferPool.java": r'''package org.telegram.tgnet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
public final class BufferPool {
    private static final AtomicLong NEXT = new AtomicLong(1);
    private static final ConcurrentHashMap<Long, byte[]> BUFFERS = new ConcurrentHashMap<>();
    public static long allocate(byte[] bytes) { long id = NEXT.getAndIncrement(); BUFFERS.put(id, bytes.clone()); return id; }
    public static byte[] get(long id) { byte[] bytes = BUFFERS.get(id); if (bytes == null) throw new IllegalArgumentException("bad buffer"); return bytes.clone(); }
}
''',
    "org/telegram/tgnet/TLRPC.java": r'''package org.telegram.tgnet;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
public final class TLRPC {
    public static final int USER_MAGIC = 0x51A9B00B;
    public static final class UserStatus { public int expires; public UserStatus(int expires) { this.expires = expires; } }
    public static final class User {
        public long id; public UserStatus status; public String label;
        public static User TLdeserialize(NativeByteBuffer data, int constructor, boolean exception) {
            if (constructor != USER_MAGIC) throw new IllegalArgumentException("wrong constructor");
            User user = new User(); user.id = data.readInt64(); user.status = new UserStatus(data.readInt32(false));
            user.label = Integer.toString(data.readInt32(false)); return user;
        }
        public byte[] encode() {
            return ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).putInt(USER_MAGIC).putLong(id)
                    .putInt(status == null ? 0 : status.expires).putInt(label == null ? 0 : label.hashCode()).array();
        }
    }
}
''',
    "org/telegram/messenger/Stage9CacheReadTest.java": r'''package org.telegram.messenger;
import java.util.*;
import org.telegram.tgnet.TLRPC;
public final class Stage9CacheReadTest {
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    private static TLRPC.User user(long id, int status, String label) {
        TLRPC.User u = new TLRPC.User(); u.id = id; u.status = new TLRPC.UserStatus(status); u.label = label; return u;
    }
    private static void rustHitAndSqlFallback() throws Exception {
        int account = 0; long owner = 7101, generation = 14;
        UserConfig.setIdentity(account, owner); RustEventDispatcher.open(account, owner, generation);
        RustEventDispatcher.seed(account, owner, generation, 11, user(11, 5, "rust").encode(), 77);
        FakeDatabase db = new FakeDatabase(); db.users.put(22L, user(22, 88, "sqlite"));
        MessagesStorage storage = new MessagesStorage(account, db, new MessagesController());
        ArrayList<Long> requested = new ArrayList<>(List.of(11L, 22L));
        ArrayList<TLRPC.User> result = new ArrayList<>(); storage.getUsersInternal(requested, result);
        require(result.size() == 2, "Rust hit plus SQL fallback return both requested users");
        require(result.get(0).id == 11 && result.get(0).status.expires == 77, "Rust TL payload is decoded and L1 status is restored");
        require(result.get(1).id == 22 && result.get(1).status.expires == 88, "SQL fallback preserves its row status");
        require(db.queries == 1 && db.lastSql.contains("IN(22)"), "Rust hit is removed before the SQL query; only the miss is queried");
    }
    private static void accountReplacementFallsBack() throws Exception {
        int account = 0; long ownerA = 7101, ownerB = 7202, generationA = 31;
        UserConfig.setIdentity(account, ownerA); RustEventDispatcher.open(account, ownerA, generationA);
        RustEventDispatcher.seed(account, ownerA, generationA, 33, user(33, 6, "old-owner-rust").encode(), 66);
        UserConfig.setIdentity(account, ownerB); // Old account session is no longer an authorized read source.
        FakeDatabase db = new FakeDatabase(); db.users.put(33L, user(33, 99, "new-owner-sql"));
        MessagesStorage storage = new MessagesStorage(account, db, new MessagesController());
        ArrayList<Long> requested = new ArrayList<>(List.of(33L)); ArrayList<TLRPC.User> result = new ArrayList<>();
        storage.getUsersInternal(requested, result);
        require(result.size() == 1 && result.get(0).id == 33 && result.get(0).status.expires == 99,
                "replaced account cannot consume prior Rust cache data; the SQL row remains available");
        require(db.queries == 1, "unauthorized stale-session cache read takes the original SQL fallback");
    }
    public static void main(String[] args) throws Exception {
        rustHitAndSqlFallback(); accountReplacementFallsBack();
        System.out.println("Production getUsersInternal Rust-hit/SQL-miss and replaced-account fallback passed");
    }
}
''',
}


def main() -> None:
    storage = STORAGE.read_text(encoding="utf-8")
    dispatcher = DISPATCHER.read_text(encoding="utf-8")
    production_source_checks(storage, dispatcher)
    extracted = "\n".join(method for name in ("loadCachedUserFromRust", "getUsersInternal") for method in methods(storage, name))
    extracted = extracted.replace("me.s0nd3r.rustgram.core.RustEventDispatcher", "RustEventDispatcher")
    if extracted.count("loadCachedUserFromRust") < 3:
        raise AssertionError("Expected the helper and both production collection overloads")
    javac, java = shutil.which("javac"), shutil.which("java")
    if not javac or not java:
        raise SystemExit("stage9 cache-read regression requires javac and java")
    with tempfile.TemporaryDirectory(prefix="rustgram-stage9-cache-read-") as temporary:
        base = Path(temporary)
        class_dir = base / "classes"
        class_dir.mkdir()
        sources = []
        for relative, template in JAVA_SOURCES.items():
            path = base / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            content = template
            if relative.endswith("MessagesStorage.java"):
                content = content.replace("__PRODUCTION__", extracted)
            path.write_text(content, encoding="utf-8")
            sources.append(path)
        subprocess.run([javac, "--release", "17", "-d", str(class_dir), *map(str, sources)], check=True)
        subprocess.run([java, "-ea", "-cp", str(class_dir), "org.telegram.messenger.Stage9CacheReadTest"], check=True)
    print("Production writer generation/session-bound read source checks passed")


if __name__ == "__main__":
    main()
