#!/usr/bin/env python3
"""Run the production download ownership and stream-reader paths on a host JVM."""
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory


src = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java/org/telegram/messenger'
loader = (src / 'FileLoader.java').read_text(encoding='utf-8')
stream = (src / 'FileStreamLoadOperation.java').read_text(encoding='utf-8')


def section(source, start, end):
    pos = source.index(start)
    return source[pos:source.index(end, pos)]


def method(signature):
    return section(loader, '    ' + signature, '\n    }') + '\n    }\n'


fields = ''.join(line for line in loader.splitlines(keepends=True) if any(key in line for key in (
    '> loadOperationPaths =', '> loadOperationPathsUI =', '> activeStreams =')))
methods = ''.join(map(method, [
    'private void cancelLoadFile(final', 'public void cancel(FileLoadOperation',
    'public void cancelLoadAllFiles(', 'public boolean isLoadingFile(final',
    'private static String downloadFileName(', 'private void loadFile(final',
    'private static final class LoadOperationUIObject',
])) + section(loader, '    protected FileLoadOperation loadStreamFile(', '    public void setDelegate(')
open_signature = section(loader, '    private FileLoadOperation loadFileInternal(', ' {')
reader = section(stream, '    private volatile FileLoadOperation loadOperation;', '    public FileStreamLoadOperation()')
reader += section(stream, '    public long open(DataSpec dataSpec)', '    public static void setPriorityForDocument(').replace('@Override', '')

harness = '''
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

class LoaderQueue extends Thread {
    boolean defer, reject;
    ArrayDeque<Runnable> backlog = new ArrayDeque<>();
    boolean postRunnable(Runnable r) {
        if (reject) return false;
        if (defer) backlog.add(r); else r.run();
        return true;
    }
    void cancelRunnable(Runnable r) { backlog.remove(r); }
    void drain() { while (!backlog.isEmpty()) backlog.remove().run(); }
}
class Utilities {
    static LoaderQueue stageQueue = new LoaderQueue();
    static long parseLong(String s) { return Long.parseLong(s); }
    static int parseInt(String s) { return Integer.parseInt(s); }
    static byte[] hexToBytes(String s) { return new byte[0]; }
}
class FileLog { static void e(Exception e, boolean... flags) { throw new AssertionError(e); } }
class NotificationCenter { static int onDownloadingFilesChanged; void postNotificationName(int i) {} }
class AndroidUtilities { static void runOnUIThread(Runnable r) { r.run(); } }
class TextUtils { static boolean isEmpty(String s) { return s == null || s.isEmpty(); } }
class C { static final int LENGTH_UNSET = -1, RESULT_END_OF_INPUT = -1, RESULT_NOTHING_READ = -3; }
class Uri {
    int account;
    String getQueryParameter(String key) {
        if (key.equals("account")) return String.valueOf(account);
        return key.equals("mime") ? "video/mp4" : "7";
    }
}
class DataSpec {
    Uri uri = new Uri(); long position, length = -1;
    DataSpec(int account) { uri.account = account; }
}
class WebFile {}
class SecureDocument { public String toString() { return "secure"; } }
class ImageLocation { TLRPC.TL_fileLocationToBeDeprecated location; int currentSize; }
class TLRPC {
    static class FileLocation {}
    static class TL_fileLocationToBeDeprecated extends FileLocation {}
    static class Document {
        long id = 7, size, access_hash; int dc_id; String mime_type;
        byte[] file_reference; ArrayList<Object> attributes = new ArrayList<>();
        public String toString() { return Long.toString(id); }
    }
    static class TL_document extends Document {}
    static class TL_documentAttributeFilename { String file_name; }
    static class TL_documentAttributeVideo {}
    static class TL_documentAttributeAudio {}
}
interface FileLoadOperationStream { void newDataAvailable(); }
class FileLoaderPriorityQueue {
    void cancel(FileLoadOperation op) { op.cancels++; }
    boolean remove(FileLoadOperation op) { op.removed++; return true; }
    void checkLoadingOperations(boolean story) {}
}
class FileLoadOperation {
    final String name;
    boolean isStory, preload, failed;
    int cancels, removed, checks, readyAfter = Integer.MAX_VALUE;
    final CountDownLatch checkedTwice = new CountDownLatch(1);
    File file;
    FileLoadOperation(String name) { this.name = name; }
    String getFileName() { return name; }
    boolean isPreloadVideoOperation() { return preload; }
    boolean isPreloadFinished() { return false; }
    boolean isFinished() { return false; }
    boolean hasFailed() { return failed; }
    FileLoaderPriorityQueue getQueue() { return new FileLoaderPriorityQueue(); }
    File getCurrentFile() { return file; }
    File getCurrentFileFast() { return file; }
    void removeStreamListener(FileLoadOperationStream stream) {}
    long[] getDownloadedLengthFromOffset(long offset, long length) {
        int call = ++checks;
        if (call == 2) checkedTwice.countDown();
        return new long[]{call >= readyAfter ? 1 : 0};
    }
}
class FileStreamLoadOperation implements FileLoadOperationStream {
    boolean isNetwork;
    void transferInitializing(DataSpec spec) {}
    void transferStarted(DataSpec spec) {}
    void transferEnded() {}
    void bytesTransferred(int bytes) {}
''' + reader + '''
}
public class FileLoader {
    static final int PRIORITY_HIGH = 1;
    static final LoaderQueue fileLoaderQueue = new LoaderQueue();
    static final FileLoader[] accounts = { new FileLoader(), new FileLoader() };
    static FileLoader getInstance(int account) { return accounts[account]; }
    static String getAttachFileName(Object o, String... ext) { return o.toString(); }
    Object getParentObject(int id) { return null; }
    NotificationCenter getNotificationCenter() { return new NotificationCenter(); }
''' + fields + methods + open_signature + ''' {
        String name = downloadFileName(document, secureDocument, webDocument, location, locationExt);
        FileLoadOperation op = loadOperationPaths.computeIfAbsent(name, FileLoadOperation::new);
        trackDownload(name, op, cacheType, pending);
        return op;
    }
    static void check(boolean condition, String why) { if (!condition) throw new AssertionError(why); }
    void enqueue(TLRPC.Document doc) { loadFile(doc, null, null, null, null, null, null, 0, 0, 0); }
    void ownership() {
        TLRPC.Document doc = new TLRPC.Document();
        fileLoaderQueue.defer = true;
        enqueue(null);
        check(loadOperationPathsUI.isEmpty(), "invalid key");
        enqueue(doc);
        loadFile(null, new SecureDocument(), null, null, null, null, null, 0, 0, 0);
        check(isLoadingFile("7") && isLoadingFile("secure"), "pending markers");
        cancelLoadAllFiles();
        fileLoaderQueue.drain();
        check(loadOperationPathsUI.isEmpty() && loadOperationPaths.isEmpty(), "cancel pending tasks");
        enqueue(doc);
        fileLoaderQueue.drain();
        FileLoadOperation old = loadOperationPaths.get("7");
        cancel(old);
        enqueue(doc);
        int[] delivered = {0};
        finishDownload(old, () -> delivered[0]++);
        fileLoaderQueue.drain();
        FileLoadOperation fresh = loadOperationPaths.get("7");
        check(fresh != null && fresh != old && old.cancels == 1 && delivered[0] == 0, "superseded event");
        cancel(old);
        fresh.preload = true;
        finishDownload(fresh, null);
        fresh.preload = false;
        fileLoaderQueue.drain();
        check(fresh.cancels == 0 && fresh.removed == 0 && isLoadingFile("7"), "promotion or stale close");
        finishDownload(fresh, () -> delivered[0]++);
        enqueue(doc);
        fileLoaderQueue.backlog.remove().run();
        check(isLoadingFile("7"), "finish cleared newer pending UI");
        fileLoaderQueue.drain();
        cancelLoadAllFiles();
        fileLoaderQueue.drain();
        fileLoaderQueue.defer = false;
        fileLoaderQueue.reject = true;
        enqueue(doc);
        check(!isLoadingFile("7") && loadStreamFile(null, doc, null, null, 0, false, 1) == null,
                "rejected queue must not block or leave a marker");
        fileLoaderQueue.reject = false;
    }
    void readers(File file) throws Exception {
        FileStreamLoadOperation old = new FileStreamLoadOperation(), current = new FileStreamLoadOperation();
        FileStreamLoadOperation other = new FileStreamLoadOperation();
        old.open(new DataSpec(0));
        current.open(new DataSpec(0));
        other.open(new DataSpec(1));
        old.close();
        check(activeStreams.get(7L) == current && accounts[1].activeStreams.get(7L) == other, "account isolation");
        FileLoadOperation op = loadOperationPaths.get("7");
        op.file = file;
        op.readyAfter = 2;
        byte[] buf = new byte[1];
        check(current.read(buf, 0, 1) == 1 && buf[0] == 42, "last chunk raced waiter registration");
        op.readyAfter = Integer.MAX_VALUE;
        op.failed = true;
        try {
            current.read(buf, 0, 1);
            throw new AssertionError("failed download ignored");
        } catch (IOException expected) {}
        current.close();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> read = pool.submit(() -> other.read(buf, 0, 1));
            check(accounts[1].loadOperationPaths.get("7").checkedTwice.await(2, TimeUnit.SECONDS), "reader did not wait");
            other.close();
            check(read.get(2, TimeUnit.SECONDS) == C.RESULT_END_OF_INPUT, "close did not wake reader");
        } finally {
            pool.shutdownNow();
        }
        check(activeStreams.isEmpty() && accounts[1].activeStreams.isEmpty(), "closed stream retained");
    }
    public static void main(String[] args) throws Exception {
        accounts[0].ownership();
        accounts[0].readers(new File(args[0]));
    }
}
'''

with TemporaryDirectory() as temp:
    work = Path(temp)
    (work / 'FileLoader.java').write_text(harness, encoding='utf-8')
    (work / 'sample').write_bytes(bytes([42]))
    run(['javac', '-encoding', 'UTF-8', 'FileLoader.java'], cwd=work, check=True, timeout=30)
    run(['java', '-cp', '.', 'FileLoader', 'sample'], cwd=work, check=True, timeout=15)
print('Download ownership and stream wakeups passed')
