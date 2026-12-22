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
        assert ++completions == 1 && failures == 0;
        partCount = file == null ? encrypted.parts : file.parts;
        assert progress == data.length;
    }
    public void didFailedUploadingFile(FileUploadOperation operation) {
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
        System.out.println("Upload callbacks, byte integrity, network changes and cancellation passed");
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
class AutoDeleteMediaTask { static void lockFile(String s) {} static void unlockFile(String s) {} }
class CherrygramCoreConfig {
    static final CherrygramCoreConfig INSTANCE = new CherrygramCoreConfig();
    boolean getSlowNetworkMode() { return false; }
}
class FileLog { static void d(String s) {} static void e(Throwable e) { throw new AssertionError(e); } }
class BuildVars { static final boolean LOGS_ENABLED = false; }
class SparseArray<T> extends HashMap<Integer, T> {}
class SparseIntArray extends SparseArray<Integer> {
    int valueAt(int i) { return new ArrayList<>(values()).get(i); }
    void delete(int i) { remove(i); }
}
class SharedPreferences {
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
        void apply() {}
    }
}
class ApplicationLoader {
    static final ApplicationLoader applicationContext = new ApplicationLoader();
    static final SharedPreferences preferences = new SharedPreferences();
    SharedPreferences getSharedPreferences(String key, int mode) { return preferences; }
    static int getCurrentNetworkType() { return 0; }
}
class MessagesController {
    static MessagesController getInstance(int account) { return new MessagesController(); }
    final MessagesController config = this;
    final AtomicInteger uploadMaxFileParts = new AtomicInteger(4000), uploadMaxFilePartsPremium = new AtomicInteger(8000);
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
    void postRunnable(Runnable r) { r.run(); }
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
    void writeByte(int value) { buffer[pos++] = (byte) value; }
}
class TLObject {
    int networkType, file_part, file_total_parts, parts, key_fingerprint;
    long file_id, id;
    String md5_checksum, name;
    NativeByteBuffer bytes;
    int getObjectSize() { return bytes.buffer.length; }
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
class ConnectionsManager {
    static final ConnectionsManager instance = new ConnectionsManager();
    static final int UploadConnectionsCountPremium = 8, ConnectionTypeUpload = 4, FileTypeVideo = 1,
            FileTypeAudio = 2, FileTypeFile = 3, FileTypePhoto = 4, RequestFlagCanCompress = 1, DEFAULT_DATACENTER_ID = 0;
    static ConnectionsManager getInstance(int account) { return instance; }
    interface Callback { void onResult(TLObject response, Object error); }
    final List<TLObject> sent = new ArrayList<>();
    final List<Callback> callbacks = new ArrayList<>();
    int canceled;
    int sendRequest(TLObject request, Callback callback, Object unused, Runnable write, int flags, int dc, int type, boolean b) {
        sent.add(request);
        callbacks.add(callback);
        return sent.size();
    }
    void cancelRequest(int token, boolean server) { canceled++; }
    void ack(int i, boolean success) { callbacks.remove(i).onResult(success ? new TLRPC.TL_boolTrue() : null, null); }
    void reverseAcks() { while (!callbacks.isEmpty()) ack(callbacks.size() - 1, true); }
    void reset() { sent.clear(); callbacks.clear(); canceled = 0; }
}
