package org.telegram.messenger;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Exercise production I/O and callbacks without an Android process or a server. */
public class FileUploadOperationTest implements FileUploadOperation.FileUploadOperationDelegate {
    private int completions, failures, partCount;
    private long progress;
    private final File source;
    private final FileUploadOperation upload;
    private final byte[] data;

    FileUploadOperationTest(Path directory, int length, boolean growing, boolean encrypted) throws IOException {
        data = new byte[length];
        new Random(length).nextBytes(data);
        source = Files.createTempFile(directory, "video", ".mp4").toFile();
        Files.write(source.toPath(), data);
        upload = new FileUploadOperation(1, source.getPath(), encrypted, growing ? 1 : 0, ConnectionsManager.FileTypeVideo);
        upload.setDelegate(this);
    }

    public void didFinishUploadingFile(FileUploadOperation operation, TLRPC.InputFile file,
            TLRPC.InputEncryptedFile encrypted, byte[] key, byte[] iv) {
        assert !AutoDeleteMediaTask.locked.contains(source.getPath());
        assert ++completions == 1 && failures == 0;
        partCount = file == null ? encrypted.parts : file.parts;
        assert progress == data.length;
    }
    public void didFailedUploadingFile(FileUploadOperation operation) {
        assert !AutoDeleteMediaTask.locked.contains(source.getPath());
        assert ++failures == 1 && completions == 0;
    }
    public void didChangedUploadProgress(FileUploadOperation operation, long count, long size) {
        assert count > progress && count <= size;
        progress = count;
    }

    void run(boolean encrypted, boolean queued) throws Exception {
        ConnectionsManager network = ConnectionsManager.instance;
        int length = data.length;
        try (RandomAccessFile writer = new RandomAccessFile(source, "rw")) {
            writer.writeByte(~data[0]);
            if (!queued) upload.start();
            upload.checkNewDataAvailable(length, 0, null);
            if (encrypted || queued || length <= 1048576) assert network.sent.isEmpty();
            for (TLObject request : network.sent) {
                assert request.file_part > 0 && request.file_total_parts == -1;
            }
            upload.onNetworkChanged(true);
            upload.onNetworkChanged(false);
            writer.seek(0);
            writer.writeByte(data[0]);
        }
        upload.checkNewDataAvailable(length, length, null);
        if (queued) upload.start();
        network.reverseAcks();
        assert completions == 1 && failures == 0 && network.sent.size() == partCount;
        int pos = 0;
        long id = network.sent.get(0).file_id;
        network.sent.sort(Comparator.comparingInt(x -> x.file_part));
        for (int i = 0; i < partCount; i++) {
            TLObject request = network.sent.get(i);
            assert request.file_part == i && request.file_id == id;
            if (request instanceof TLRPC.TL_upload_saveBigFilePart && i == partCount - 1) {
                assert request.file_total_parts == partCount;
            }
            byte[] payload = request.bytes.buffer;
            int n = Math.min(payload.length, length - pos);
            assert Arrays.equals(data, pos, pos + n, payload, 0, n);
            pos += n;
        }
        assert pos == length && upload.requestTokens.size() == 0 && upload.uiRequestTokens.isEmpty();
        upload.cancel();
        assert failures == 0;
        network.reset();
        Files.delete(source.toPath());
    }

    public static void main(String[] args) throws Exception {
        Path dir = Paths.get(args[0]);
        for (int length : new int[] {1, 1024, 1025, 131072, 1048576, 1048577, 1572864, 1987654, 11111111}) {
            for (boolean encrypted : new boolean[] {true, false}) {
                for (boolean queued : new boolean[] {true, false}) {
                    new FileUploadOperationTest(dir, length, true, encrypted).run(encrypted, queued);
                }
            }
        }
        ConnectionsManager network = ConnectionsManager.instance;
        for (boolean cancel : new boolean[] {true, false}) {
            FileUploadOperationTest test = new FileUploadOperationTest(dir, 1048576, false, false);
            test.upload.start();
            network.ack(0, true);
            assert ApplicationLoader.preferences.values.containsValue(131072L);
            if (cancel) test.upload.cancel(); else network.ack(0, false);
            network.reverseAcks(); // stale successes after failure or cancellation
            assert test.failures == 1 && test.completions == 0 && network.canceled > 0;
            assert ApplicationLoader.preferences.values.isEmpty();
            Files.delete(test.source.toPath());
            network.reset();
        }
        for (String fault : List.of("queue", "settings", "measure", "send", "cancel", "queued-length", "active-length", "limit", "stream-limit")) {
            FileUploadOperationTest test = new FileUploadOperationTest(dir, 2 * 1024 * 1024,
                    fault.endsWith("length") || fault.equals("stream-limit"), false);
            FileLog.expectedErrors = fault.equals("queue") ? 0 : 1;
            int reuses = NativeByteBuffer.reused;
            switch (fault) {
                case "queue" -> Utilities.stageQueue.reject = true;
                case "settings" -> ApplicationLoader.failSettings = true;
                case "measure" -> TLObject.badSize = true;
                case "send" -> network.rejectAt = 2;
                case "cancel" -> network.failCancel = true;
                case "queued-length" -> test.upload.checkNewDataAvailable(test.data.length, test.data.length + 1, null);
                case "limit" -> MessagesController.uploadMaxFileParts.set(3);
            }
            test.upload.start();
            Utilities.stageQueue.reject = false;
            ApplicationLoader.failSettings = false;
            TLObject.badSize = false;
            if (fault.equals("active-length") || fault.equals("stream-limit")) {
                test.upload.checkNewDataAvailable(test.data.length, 0, null);
                assert !network.sent.isEmpty();
                boolean reduceLimit = fault.equals("stream-limit");
                if (reduceLimit) MessagesController.uploadMaxFileParts.set(3);
                test.upload.checkNewDataAvailable(test.data.length, test.data.length + (reduceLimit ? 0 : -1), null);
            }
            MessagesController.uploadMaxFileParts.set(4000);
            if (fault.equals("cancel")) test.upload.cancel();
            if (fault.equals("measure") || fault.equals("send")) assert NativeByteBuffer.reused == reuses + 1;
            assert test.failures == 1 && test.completions == 0 : fault;
            assert network.canceled == network.sent.size() : fault;
            network.reverseAcks();
            assert test.progress == 0 && test.upload.requestTokens.size() == 0 && test.upload.uiRequestTokens.isEmpty();
            network.reset();
            Files.delete(test.source.toPath());
        }
        FileUploadOperationTest duplicate = new FileUploadOperationTest(dir, 8 * 131072, false, false);
        duplicate.upload.start();
        RequestDelegate first = network.callbacks.get(0);
        FileLog.expectedErrors = 2;
        ApplicationLoader.preferences.failNextWrite = true;
        network.ack(0, true);
        first.run(new TLRPC.TL_boolTrue(), null);
        assert duplicate.progress == 131072 && duplicate.completions == 0;
        network.ack(3, true);
        network.ack(2, true);
        network.ack(1, true);
        network.ack(0, true);
        assert ApplicationLoader.preferences.values.containsValue(5L * 131072);
        ApplicationLoader.preferences.failNextWrite = true;
        network.reverseAcks();
        assert duplicate.completions == 1 && duplicate.progress == duplicate.data.length;
        network.reset();
        Files.delete(duplicate.source.toPath());
        System.out.println("Upload callbacks, byte integrity, cancellation and injected I/O failures passed");
    }
}

// Minimal platform and protocol doubles. The secret-chat case checks sequencing only.
class Activity { static final int MODE_PRIVATE = 0; }
class ParcelFileDescriptor implements AutoCloseable {
    static ParcelFileDescriptor dup(FileDescriptor fd) { return new ParcelFileDescriptor(); }
    int getFd() { return 1; }
    public void close() {}
}
class AndroidUtilities {
    static void runOnUIThread(Runnable action) { action.run(); }
    static boolean isInternalUri(int fd) { return false; }
}
class FileLoader { static final long DEFAULT_MAX_FILE_SIZE = 2_000_000_000L; }
class AutoDeleteMediaTask {
    static final Set<String> locked = new HashSet<>();
    static void lockFile(String s) { assert locked.add(s); }
    static void unlockFile(String s) { assert locked.remove(s); }
}
class CherrygramCoreConfig {
    static final CherrygramCoreConfig INSTANCE = new CherrygramCoreConfig();
    boolean getSlowNetworkMode() { return false; }
}
class FileLog {
    static int expectedErrors;
    static void d(String s) {}
    static void e(Throwable e) { if (expectedErrors <= 0) throw new AssertionError(e); expectedErrors--; }
}
class BuildVars { static final boolean LOGS_ENABLED = false; }
class SparseArray<T> extends HashMap<Integer, T> {}
class SparseIntArray extends SparseArray<Integer> {
    int valueAt(int i) { return new ArrayList<>(values()).get(i); }
    int indexOfKey(int key) { return new ArrayList<>(keySet()).indexOf(key); }
    void removeAt(int i) { remove(new ArrayList<>(keySet()).get(i)); }
}
class SharedPreferences {
    boolean failNextWrite;
    final Map<String, Object> values = new HashMap<>();
    long getLong(String k, long d) { return (Long) values.getOrDefault(k, d); }
    int getInt(String k, int d) { return (Integer) values.getOrDefault(k, d); }
    String getString(String k, String d) { return (String) values.getOrDefault(k, d); }
    Editor edit() { return new Editor(); }
    class Editor {
        Editor putInt(String k, int v) { values.put(k, v); return this; }
        Editor putLong(String k, long v) { values.put(k, v); return this; }
        Editor putString(String k, String v) { values.put(k, v); return this; }
        Editor remove(String k) { values.remove(k); return this; }
        void apply() {
            if (failNextWrite) {
                failNextWrite = false;
                throw new IllegalStateException("checkpoint unavailable");
            }
        }
    }
}
class ApplicationLoader {
    static final ApplicationLoader applicationContext = new ApplicationLoader();
    static final SharedPreferences preferences = new SharedPreferences();
    static boolean failSettings;
    SharedPreferences getSharedPreferences(String key, int mode) {
        if (failSettings) throw new IllegalStateException("settings unavailable");
        return preferences;
    }
    static int getCurrentNetworkType() { return 0; }
}
class MessagesController {
    static MessagesController getInstance(int account) { return new MessagesController(); }
    final MessagesController config = this;
    static final AtomicInteger uploadMaxFileParts = new AtomicInteger(4000), uploadMaxFilePartsPremium = new AtomicInteger(8000);
}
class AccountInstance {
    static AccountInstance getInstance(int account) { return new AccountInstance(); }
    AccountInstance getUserConfig() { return this; }
    boolean isPremium() { return false; }
}
class StatsController {
    static final int TYPE_AUDIOS = 0, TYPE_VIDEOS = 1, TYPE_PHOTOS = 2, TYPE_MUSIC = 3, TYPE_FILES = 4;
    static StatsController getInstance(int account) { return new StatsController(); }
    void incrementSentBytesCount(int... args) {}
    void incrementSentItemsCount(int... args) {}
}
class Utilities {
    static final Random random = new Random(379);
    static final Utilities stageQueue = new Utilities();
    boolean reject;
    boolean postRunnable(Runnable r) { if (reject) return false; r.run(); return true; }
    static String MD5(String input) { return input; }
    static String bytesToHex(byte[] bytes) { return HexFormat.of().formatHex(bytes); }
    static byte[] hexToBytes(String input) { return HexFormat.of().parseHex(input); }
    static void aesIgeEncryption(byte[] buf, byte[] k, byte[] iv, boolean a, boolean b, int offset, int length) {}
}
class NativeByteBuffer {
    final byte[] buffer;
    int pos;
    NativeByteBuffer(int n) { buffer = new byte[n]; }
    void writeBytes(byte[] bytes, int start, int count) { System.arraycopy(bytes, start, buffer, pos, count); pos += count; }
    static int reused;
    void reuse() { reused++; }
    void writeByte(int value) { buffer[pos++] = (byte) value; }
}
class TLObject {
    int networkType, file_part, file_total_parts, parts, key_fingerprint;
    long file_id, id;
    String md5_checksum, name;
    NativeByteBuffer bytes;
    static boolean badSize;
    int getObjectSize() {
        if (badSize) throw new IllegalStateException("size unavailable");
        return bytes.buffer.length;
    }
}
class TLRPC {
    static class TL_upload_saveBigFilePart extends TLObject {}
    static class TL_upload_saveFilePart extends TLObject {}
    static class TL_boolTrue extends TLObject {}
    static class InputFile extends TLObject {}
    static class InputEncryptedFile extends TLObject {}
    static class TL_inputFileBig extends InputFile {}
    static class TL_inputFile extends InputFile {}
    static class TL_inputEncryptedFileBigUploaded extends InputEncryptedFile {}
    static class TL_inputEncryptedFileUploaded extends InputEncryptedFile {}
}
interface RequestDelegate { void run(TLObject response, Object error); }
class ConnectionsManager {
    static final ConnectionsManager instance = new ConnectionsManager();
    static final int UploadConnectionsCountPremium = 8, ConnectionTypeUpload = 4, FileTypeVideo = 1,
            FileTypeAudio = 2, FileTypeFile = 3, FileTypePhoto = 4, RequestFlagCanCompress = 1, DEFAULT_DATACENTER_ID = 0;
    static ConnectionsManager getInstance(int account) { return instance; }
    int rejectAt = -1;
    boolean failCancel;
    final List<TLObject> sent = new ArrayList<>();
    final List<RequestDelegate> callbacks = new ArrayList<>();
    int canceled;
    int sendRequest(TLObject request, RequestDelegate callback, Object unused, Runnable write, int flags, int dc, int type, boolean b) {
        if (sent.size() == rejectAt) {
            request.bytes.reuse();
            throw new IllegalStateException("submission failed");
        }
        sent.add(request);
        callbacks.add(callback);
        return sent.size();
    }
    void cancelRequest(int token, boolean server) {
        canceled++;
        if (failCancel && canceled == 1) throw new IllegalStateException("cancellation rejected");
    }
    void ack(int i, boolean success) { callbacks.remove(i).run(success ? new TLRPC.TL_boolTrue() : null, null); }
    void reverseAcks() { while (!callbacks.isEmpty()) ack(callbacks.size() - 1, true); }
    void reset() {
        assert AutoDeleteMediaTask.locked.isEmpty() && FileLog.expectedErrors == 0;
        assert ApplicationLoader.preferences.values.isEmpty();
        sent.clear(); callbacks.clear(); canceled = 0; rejectAt = -1; failCancel = false;
    }
}
