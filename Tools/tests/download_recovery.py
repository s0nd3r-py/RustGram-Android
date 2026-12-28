#!/usr/bin/env python3
"""CI host regressions for the Java download queue and stage callback ordering."""
from pathlib import Path
import subprocess
import tempfile


MESSENGER = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java/org/telegram/messenger'
source = (MESSENGER / 'FileLoadOperation.java').read_text(encoding='utf-8')


def section(start, end, after=''):
    pos = source.index(start, source.index(after) + len(after))
    return source[pos:source.index(end, pos)]


# Keep the real queue, callback up to file-reference handling, range bookkeeping,
# offset selection and resume decision. Observe sends and finalization at their
# boundaries without an Android looper, a live DC or a real account.
fixture = r'''
package org.telegram.messenger;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;

interface FileLoadOperationStream { void newDataAvailable(); }
class Utilities { static final DispatchQueue2 stageQueue = new DispatchQueue2(); }
class DispatchQueue2 extends Thread {
    boolean rejected;
    boolean postRunnable(Runnable r) { if (rejected) return false; r.run(); return true; }
    final List<Runnable> work = new ArrayList<>();
    void cancelRunnable(Runnable r) { work.remove(r); }
    boolean postRunnable(Runnable r, long delay) { return work.add(r); }
    void drain() { while (!work.isEmpty()) work.remove(0).run(); }
}
class MessagesController {
    static class IntValue {
        int value;
        IntValue(int value) { this.value = value; }
        int get() { return value; }
        void set(int value) { this.value = value; }
    }
    static class Config {
        final IntValue largeQueueMaxActiveOperations = new IntValue(2);
        final IntValue smallQueueMaxActiveOperations = new IntValue(5);
    }
    final Config config = new Config();
    private static final Map<Integer, MessagesController> instances = new HashMap<>();
    static MessagesController getInstance(int account) { return instances.computeIfAbsent(account, key -> new MessagesController()); }
}
class DownloadSpeedEstimator { static boolean isFast() { return false; } }
class UserConfig {
    static UserConfig getInstance(int account) { return new UserConfig(); }
    boolean isPremium() { return false; }
}
class Policy {
    static int queries;
    static Policy recommendFilePolicy(int account, long size, boolean stream, boolean premium, boolean small) {
        queries++;
        return new Policy();
    }
    int getChunkSize() { return 512 * 1024; }
    int getMaxRequests() { return 8; }
}
class AndroidUtilities {
    static void runOnUIThread(Runnable r) { r.run(); }
    static boolean isFilNotFoundException(Exception e) { return e instanceof FileNotFoundException; }
}
class BuildVars { static final boolean LOGS_ENABLED = false, DEBUG_VERSION = false; }
class FileLog { static void e(Exception e) {} static void d(String s) {} static void e(String s) {} static void e(Exception e, boolean report) {} }
class FileRefController { static boolean isFileRefError(String s) { return false; } }
class ConnectionsManager {
    static final int DownloadConnectionsCount = 4, ConnectionTypeDownload = 2, ConnectionTypeGeneric = 1;
    static final List<java.util.function.BiConsumer<Object, TLRPC.TL_error>> metadata = new ArrayList<>();
    int sendRequest(TLRPC.TL_upload_getCdnFileHashes request,
                    java.util.function.BiConsumer<Object, TLRPC.TL_error> callback,
                    Object ack, Object write, int flags, int dc, int type, boolean immediate) {
        metadata.add(callback);
        return 500 + metadata.size();
    }
    static final DispatchQueue2 cancellations = new DispatchQueue2();
    static ConnectionsManager getInstance(int account) { return new ConnectionsManager(); }
    static final List<Integer> dropped = new ArrayList<>();
    static final List<String> discarded = new ArrayList<>();
    static boolean immediate;
    void cancelRequest(int token, boolean notify) { dropped.add(token); }
    void cancelRequest(int token, boolean notify, Runnable done) {
        if (immediate) done.run(); else cancellations.postRunnable(done, 0);
    }
    void discardConnection(int dc, int type) { discarded.add(dc + "/" + (type >>> 16)); }
}
class Vector<T> { final ArrayList<T> objects = new ArrayList<>(); }
class TLRPC {
    static class TL_upload_getCdnFileHashes { byte[] file_token; long offset; }
    static class TL_fileHash { long offset; TL_fileHash(long offset) { this.offset = offset; } }
    static class TL_error { int code = -2000; String text = "CANCELLED_REQUEST"; }
    static class TL_upload_file { boolean disableFree = true; int frees; void freeResources() { if (!disableFree) frees++; } }
    static class TL_upload_webFile extends TL_upload_file {}
    static class TL_upload_cdnFile extends TL_upload_file {}
}
class FileLoadOperation {
    __TYPES__
    __STATES__
    __RANGES__
    __RECOVERY__
    __CANCEL__
    __CDN_OFFSETS__
    byte[] cdnToken;
    HashMap<Long,TLRPC.TL_fileHash> cdnHashes;
    boolean processRequestResult(RequestInfo info, TLRPC.TL_error error) {
        accepted.add(info.requestToken);
        return false;
    }
    __FLOOR__
    __STREAM_STATE__
    __STREAM_ATTACH__
    __STREAM_REMOVE__
    __STREAM_NOTIFY__
    __READERS__
    ArrayList<Range> notLoadedBytesRangesCopy;
    boolean cacheFileFinalReady, preloadFinished;
    __STREAM_START__
    static final int CHUNK = 32768, FINISH_CODE_FILE_ALREADY_EXIST = 1;
    static final boolean FULL_LOGS = false;
    int currentAccount, datacenterId, cdnDatacenterId, requestsCount, currentMaxDownloadRequests = 4;
    int state = stateDownloading, currentDownloadChunkSize = CHUNK, preloadPrefixSize;
    boolean isStory, preFinished, paused, forceSmallChunk, isCdn, isPreloadVideoOperation;
    long requestedBytesCount, downloadedBytes, totalBytesCount, totalPreloadedBytes, preloadNotRequestedBytesCount;
    __PRIORITY_FIELD__
    long streamStartOffset;
    Object parentObject;
    String fileName = "fixture";
    File cacheFileFinal, cacheFileTemp, cacheFileParts;
    RandomAccessFile filePartsStream;
    ArrayList<Range> notLoadedBytesRanges, notRequestedBytesRanges;
    final HashMap<Long,Integer> requestedPreloadedBytesRanges = new HashMap<>();
    ArrayList<RequestInfo> requestInfos = new ArrayList<>();
    final ArrayList<RequestInfo> cancelledRequestInfos = new ArrayList<>(), delayedRequestInfos = new ArrayList<>();
    final ArrayList<Integer> uiRequestTokens = new ArrayList<>();
    RequestInfo priorityRequestInfo;
    int starts, cancels, finishes, preloads;
    final List<Long> sends = new ArrayList<>();
    final List<Integer> accepted = new ArrayList<>();
    boolean hasStoryStartData() { return true; }
    int getPriority() { return 65536; }
    boolean wasStarted() { return starts > 0; }
    boolean start(FileLoadOperationStream stream, long offset, boolean priority) {
        starts++;
        if (stream != null) applyStreamSeek(stream, offset, priority);
        return true;
    }
    void pause() { paused = true; }
    int getMaxCancelledBytesPerConnection() { return 1024 * 1024; }
    boolean canFinishPreload() { return isStory; }
    int failures;
    void cleanup() { retireRequests(); }
    __FAILURE_STATE__
        if (reason == 1) cancels++; else failures++;
    }
    void onFinishLoadingFile(boolean increment, int code, boolean preload) {
        if (isPreloadVideoOperation || preload) preloads++; else finishes++;
    }
    void startDownloadRequest(int connectionType) {
        __REQUEST_STATE__
        for (int i = 0; i < 1; i++) {
            long downloadOffset;
            if (isPreloadVideoOperation) { downloadOffset = 0;
            __OFFSET__
            sends.add(downloadOffset);
        }
    }
    void callback(RequestInfo requestInfo) {
        callback(requestInfo, new TLRPC.TL_error());
    }
    void callback(RequestInfo requestInfo, TLRPC.TL_error error) {
        int connectionType = 2;
        __CALLBACK__
                throw new AssertionError("unexpected reference request");
            }
            throw new AssertionError("unexpected error");
        }
        // Observe admission to processRequestResult before any file writes.
        __REMOVE__
        accepted.add(requestToken);
        if (requestInfo.whenCancelled != null) requestInfo.whenCancelled.run();
    }
    boolean limitInvalid(RequestInfo requestInfo) {
        TLRPC.TL_error error = new TLRPC.TL_error();
        error.text = "LIMIT_INVALID";
        __REMOVE__
        __LIMIT__
        }
        return false;
    }
    void resume(Path dir, boolean video) throws Exception {
        File tempPath = dir.toFile();
        String fileNameParts = notLoadedBytesRanges == null ? null : "fixture.pt", fileNameIv = null;
        boolean newKeyGenerated = false;
        cacheFileTemp = dir.resolve("fixture.temp").toFile();
        __PARTS__
        __RESUME__
        if (filePartsStream != null) filePartsStream.close();
        boolean[] preloaded = {video};
        __FINISH__
    }
    RequestInfo pending(int token, long offset, int size) {
        RequestInfo info = new RequestInfo();
        info.offset = offset; info.chunkSize = size; info.requestToken = token;
        requestInfos.add(info); uiRequestTokens.add(token); requestedBytesCount += size;
        return info;
    }
    void ranged() { notLoadedBytesRanges = new ArrayList<>(); notRequestedBytesRanges = new ArrayList<>(); }
    static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    void policy(boolean useDownloadByteBudget, boolean bigChunk) {
        boolean isStream = false;
        currentDownloadChunkSize = CHUNK;
        __POLICY__
    }
    static void policyChecks() {
        FileLoadOperation op = new FileLoadOperation();
        op.totalBytesCount = 12000;
        op.policy(false, false);
        op.totalBytesCount = 20L << 20;
        op.policy(true, true);
        check(Policy.queries == 0 && op.currentDownloadChunkSize == CHUNK, "unused Rust policy request");
        op.policy(false, true);
        check(Policy.queries == 1 && op.currentDownloadChunkSize == 512 * 1024 && op.currentMaxDownloadRequests == 8, "large file policy skipped");
    }
    static void queue() {
        DispatchQueue2 worker = new DispatchQueue2();
        FileLoaderPriorityQueue q = new FileLoaderPriorityQueue(0, "small", 0, worker);
        FileLoadOperation[] ops = new FileLoadOperation[6];
        for (int i = 0; i < ops.length; i++) q.add(ops[i] = new FileLoadOperation());
        q.checkLoadingOperations(); worker.drain();
        check(ops[4].starts == 1 && ops[5].starts == 0, "fixture must saturate small queue");
        for (int i = 0; i < 5; i++) q.cancel(ops[i]);
        q.cancel(ops[0]); worker.drain();
        check(ops[0].cancels == 1 && ops[5].starts == 1, "cancel must release waiting work without another enqueue");
        MessagesController.getInstance(1).config.smallQueueMaxActiveOperations.set(1);
        FileLoaderPriorityQueue limited = new FileLoaderPriorityQueue(1, "small", 0, worker);
        FileLoadOperation first = new FileLoadOperation(), second = new FileLoadOperation();
        limited.add(first); limited.add(second); limited.checkLoadingOperations(); worker.drain();
        check(first.starts == 1 && second.starts == 0, "mutable account queue limit ignored");
        MessagesController.getInstance(1).config.smallQueueMaxActiveOperations.set(2);
        limited.checkLoadingOperations(); worker.drain();
        check(second.starts == 1, "updated typed queue limit ignored");
    }
    static void streamOwnership() {
        FileLoadOperation sequential = new FileLoadOperation();
        int[] woken = {0};
        sequential.setStream(() -> woken[0]++, false, 0);
        sequential.publishPart(null, false);
        check(woken[0] == 1, "sequential reader stalled until EOF");
        sequential.publishPart(null, true);
        check(woken[0] == 1, "last part woke a reader before file commit");
        sequential.notLoadedBytesRanges = new ArrayList<>(List.of(new Range(CHUNK, 4L * CHUNK)));
        sequential.publishPart(snapshotRanges(sequential.notLoadedBytesRanges), false);
        sequential.notLoadedBytesRanges.get(0).start = 2L * CHUNK;
        sequential.publishPart(null, false);
        check(woken[0] == 2 && sequential.notLoadedBytesRangesCopy.get(0).start == CHUNK,
                "duplicate part signalled or later write mutated the published snapshot");

        FileLoadOperation op = new FileLoadOperation();
        op.totalBytesCount = 3L * CHUNK + 7;
        op.ranged();
        int[] signals = {0, 0};
        FileLoadOperationStream first = () -> signals[0]++, second = () -> signals[1]++;
        op.setStream(first, true, 2L * CHUNK);
        op.removeStreamListener(first);
        op.start();
        op.notifyStreamListeners();
        check(op.canCancelUnusedStream() && signals[0] == 0 && op.streamPriorityStartOffset == -1,
                "start restored a closed reader");
        op.setStream(first, true, 0);
        op.setStream(first, true, 0);
        op.setStream(second, true, CHUNK + 1);
        op.start();
        check(op.streamPriorityStartOffset == CHUNK && signals[0] == 0 && signals[1] == 0, "newest seek lost or spurious wakeup");
        op.streamPriorityStartOffset = -1;
        op.start();
        check(op.streamPriorityStartOffset == -1, "seek replayed on unrelated queue pass");
        op.notifyStreamListeners();
        check(signals[0] == 1 && signals[1] == 1, "duplicate stream registration");
        op.removeStreamListener(second);
        check(!op.canCancelUnusedStream(), "second reader cancelled the first");
        ConnectionsManager.dropped.clear();
        RequestInfo old = op.priorityRequestInfo = op.pending(211, 3L * CHUNK, 1024);
        op.requestsCount = 1;
        op.setStream(first, true, 0);
        op.setStream(null, false, 123);
        op.start();
        check(old.cancelled && op.requestInfos.isEmpty() && op.uiRequestTokens.isEmpty() && op.requestsCount == 0
                && ConnectionsManager.dropped.equals(List.of(211)), "displaced seek kept a native reservation");
        check(op.requestedBytesCount == 0 && op.streamPriorityStartOffset == 0
                && op.notRequestedBytesRanges.size() == 1 && op.notRequestedBytesRanges.get(0).start == 3L * CHUNK
                && op.notRequestedBytesRanges.get(0).end == op.totalBytesCount, "seek did not restore exact EOF range");
        op.removeStreamListener(first);
        check(!op.canCancelUnusedStream(), "closed reader cancelled a standalone download");
        op.state = stateFinished;
        op.setStream(second, false, 0);
        check(signals[1] == 2, "late reader not notified of terminal state");
        ConnectionsManager.dropped.clear();
    }
    static void cancellationOwnership() {
        FileLoadOperation idle = new FileLoadOperation();
        int[] finished = {0};
        idle.requestInfos = null;
        idle.cancelRequests(() -> finished[0]++);
        check(finished[0] == 1, "cancel before start never completed");
        idle.state = stateIdle;
        idle.cancel();
        check(idle.state == stateCanceled && idle.cancels == 1, "idle operation leaked after cancellation");
        FileLoadOperation active = new FileLoadOperation();
        active.pending(5, 0, CHUNK);
        ConnectionsManager.immediate = false;
        active.cancel();
        active.cancel();
        check(active.state == stateCancelling && active.cancels == 0
                && ConnectionsManager.cancellations.work.size() == 1, "double cancellation queued or finished early");
        ConnectionsManager.cancellations.drain();
        active.cancel();
        check(active.state == stateCanceled && active.cancels == 1, "duplicate terminal callback");
        check(active.requestInfos.isEmpty() && active.uiRequestTokens.isEmpty(), "cancel retained chunk tokens");
        for (boolean immediate : new boolean[]{false, true}) {
            ConnectionsManager.immediate = immediate;
            ConnectionsManager.discarded.clear();
            FileLoadOperation op = new FileLoadOperation();
            op.datacenterId = 12;
            RequestInfo a = op.pending(6, 0, 700000);
            RequestInfo b = op.pending(7, 700000, 700000);
            RequestInfo c = op.pending(8, 1400000, 700000);
            a.sentDatacenterId = b.sentDatacenterId = 4; c.sentDatacenterId = 12;
            a.connectionType = b.connectionType = c.connectionType = (2 << 16) | 2;
            finished[0] = 0;
            op.cancelRequests(() -> {
                check(a.cancelled && b.cancelled && c.cancelled, "cancel completion overtook a listener");
                finished[0]++;
            });
            check(finished[0] == (immediate ? 1 : 0), "wrong completion timing");
            ConnectionsManager.cancellations.drain();
            check(finished[0] == 1, "duplicate or missing cancellation");
            check(ConnectionsManager.discarded.equals(List.of("4/2")), "discarded new DC instead of original connection");
        }
        ConnectionsManager.immediate = false;
        ConnectionsManager.discarded.clear();
        FileLoadOperation op = new FileLoadOperation();
        op.datacenterId = 4; op.downloadedBytes = CHUNK; op.requestedBytesCount = 2L * CHUNK;
        RequestInfo speculative = op.pending(9, 2L * CHUNK, 2 << 20);
        speculative.sentDatacenterId = 4;
        RequestInfo failed = new RequestInfo(); failed.sentDatacenterId = 4; failed.offset = CHUNK; failed.chunkSize = CHUNK;
        check(op.retryInDatacenter(failed, "FILE_MIGRATE_12"), "redirect rejected");
        check(ConnectionsManager.discarded.equals(List.of("4/0")) && op.datacenterId == 12,
                "redirect cancelled a socket on its destination DC");
    }
    static void terminalRequests() {
        ConnectionsManager.dropped.clear();
        ConnectionsManager.metadata.clear();
        FileLoadOperation op = new FileLoadOperation();
        RequestInfo chunk = op.priorityRequestInfo = op.pending(79, CHUNK, CHUNK);
        RequestInfo late = new RequestInfo();
        late.whenCancelled = () -> { throw new AssertionError("retired listener ran"); };
        op.cancelledRequestInfos.add(late);
        op.requestFileOffsets(0);
        op.requestFileOffsets(CHUNK);
        check(ConnectionsManager.metadata.size() == 1, "duplicate hash lookup");
        op.reuploadingCdn = new CdnRequest(); op.reuploadingCdn.token = 81;
        op.onFail(false, 0);
        op.onFail(false, -1);
        check(op.state == stateFailed && op.failures == 1 && op.cancels == 0, "duplicate failure");
        check(op.requestInfos.isEmpty() && op.uiRequestTokens.isEmpty() && op.cancelledRequestInfos.isEmpty()
                && op.priorityRequestInfo == null && chunk.cancelled && late.cancelled && late.whenCancelled == null,
                "failed transfer retained a chunk or listener");
        check(ConnectionsManager.dropped.equals(List.of(501, 81, 79)), "terminal failure left native tokens");
        op.callback(chunk, null);
        ConnectionsManager.metadata.get(0).accept(new Vector<>(), null);
        check(op.accepted.isEmpty() && op.cdnHashes == null, "late data received after failure");

        ConnectionsManager.dropped.clear();
        FileLoadOperation resumed = new FileLoadOperation();
        resumed.requestFileOffsets(0);
        resumed.clearOperation(null, false, true);
        resumed.requestFileOffsets(CHUNK);
        CdnRequest current = resumed.requestingCdnOffsets;
        ConnectionsManager.metadata.get(1).accept(null, new TLRPC.TL_error());
        check(current != null && resumed.requestingCdnOffsets == current && resumed.failures == 0
                && ConnectionsManager.dropped.equals(List.of(502)), "stale CDN response cancelled new lookup");
        RequestInfo waiting = new RequestInfo(); waiting.requestToken = 82;
        waiting.responseCdn = new TLRPC.TL_upload_cdnFile();
        resumed.delayedRequestInfos.add(waiting);
        Vector<TLRPC.TL_fileHash> hashes = new Vector<>();
        hashes.objects.add(new TLRPC.TL_fileHash(CHUNK));
        ConnectionsManager.metadata.get(2).accept(hashes, null);
        check(resumed.requestingCdnOffsets == null && resumed.accepted.equals(List.of(82))
                && waiting.responseCdn.frees == 1 && resumed.delayedRequestInfos.isEmpty(), "CDN chunk never resumed");
        for (Object response : new Object[]{new Vector<>(), hashes, null}) {
            FileLoadOperation invalid = new FileLoadOperation();
            invalid.requestFileOffsets(0);
            int requests = ConnectionsManager.metadata.size();
            ConnectionsManager.metadata.get(requests - 1).accept(response, null);
            check(invalid.state == stateFailed && invalid.failures == 1 && invalid.requestingCdnOffsets == null
                    && ConnectionsManager.metadata.size() == requests, "missing CDN hash spun or stalled");
        }
        ConnectionsManager.dropped.clear();
        FileLoadOperation complete = new FileLoadOperation();
        complete.pending(83, CHUNK, CHUNK);
        complete.state = stateFinished;
        complete.cleanup(); complete.cleanup();
        check(ConnectionsManager.dropped.equals(List.of(83)), "finished preload kept or re-cancelled speculative read");
        ConnectionsManager.dropped.clear();
        ConnectionsManager.metadata.clear();
    }
    static void lateStoryChunk() {
        for (boolean resumeFirst : new boolean[]{false, true}) {
            FileLoadOperation story = new FileLoadOperation(); story.ranged(); story.isStory = true;
            story.totalBytesCount = 3 * CHUNK;
            RequestInfo old = story.pending(21, CHUNK, CHUNK);
            story.pause(); story.clearOperation(null, false, true);
            if (!resumeFirst) {
                story.callback(old, null);
                check(story.accepted.isEmpty(), "late paused chunk counted while its range is still queued");
            }
            story.paused = false; story.startDownloadRequest(-1);
            check(story.sends.equals(List.of((long)CHUNK)), "resume lost the cancelled range");
            story.notRequestedBytesRanges.clear(); // the single range is now reserved
            ConnectionsManager.dropped.clear();
            RequestInfo replacement = story.priorityRequestInfo = story.pending(22, CHUNK, CHUNK);
            if (resumeFirst) story.callback(old, null);
            story.callback(replacement, null);
            ConnectionsManager.cancellations.drain();
            check(story.accepted.equals(List.of(resumeFirst ? 21 : 22)), "range must be admitted exactly once");
            check(ConnectionsManager.dropped.equals(resumeFirst ? List.of(22) : List.of())
                    && replacement.cancelled == resumeFirst, "replacement socket slot was not released exactly once");
            check(old.cancelled && story.cancelledRequestInfos.isEmpty() && story.requestInfos.isEmpty(), "stale request still active");
            check(story.priorityRequestInfo == null && story.uiRequestTokens.isEmpty(), "superseded request still owns stream priority or UI token");
        }
        for (boolean cancelling : new boolean[]{false, true}) {
            FileLoadOperation story = new FileLoadOperation(); story.ranged(); story.isStory = true;
            story.totalBytesCount = 3 * CHUNK;
            RequestInfo old = story.pending(23, CHUNK, CHUNK);
            story.clearOperation(null, false, true);
            story.notRequestedBytesRanges.clear();
            RequestInfo replacement = story.pending(24, CHUNK, CHUNK);
            TLRPC.TL_error timeout = new TLRPC.TL_error(); timeout.code = -123; timeout.text = "RETRY_LIMIT";
            if (cancelling) story.state = stateCancelling;
            story.callback(old, cancelling ? null : timeout);
            ConnectionsManager.cancellations.drain();
            check(story.accepted.isEmpty() && story.requestInfos.equals(List.of(replacement)) && story.uiRequestTokens.equals(List.of(24)), "late timeout or terminal cancellation stole the live request");
            check(old.cancelled && story.cancelledRequestInfos.isEmpty() && story.sends.isEmpty(), "obsolete callback restarted download or lost waiter");
        }
    }
    static void redirectsAndEof() throws Exception {
        FileLoadOperation op = new FileLoadOperation(); op.datacenterId = 4;
        RequestInfo info = new RequestInfo(); info.offset = 0; info.chunkSize = CHUNK; info.sentDatacenterId = 4;
        check(!op.canFinishAtEof(info), "empty file accepted");
        op.downloadedBytes = CHUNK; op.requestedBytesCount = 2L * CHUNK;
        check(!op.canFinishAtEof(info), "out of order EOF");
        info.offset = CHUNK;
        check(op.canFinishAtEof(info), "unknown length at chunk boundary");
        op.totalBytesCount = CHUNK + 1;
        check(!op.canFinishAtEof(info), "accepted truncated known file");
        op.totalBytesCount = CHUNK;
        check(op.canFinishAtEof(info), "exact length");
        op.totalBytesCount = 4L * CHUNK;
        for (String error : List.of("FILE_MIGRATE_", "FILE_MIGRATE_0", "FILE_MIGRATE_4", "FILE_MIGRATE_2x", "FILE_MIGRATE_-1", "FILE_MIGRATE_2147483648"))
            check(!op.retryInDatacenter(info, error), "invalid destination " + error);
        op.pending(2, 2L * CHUNK, CHUNK);
        check(op.retryInDatacenter(info, "FILE_MIGRATE_12") && op.datacenterId == 12 && op.downloadedBytes == CHUNK
                && op.sends.equals(List.of((long) CHUNK)) && op.requestInfos.isEmpty(), "redirect lost committed bytes");
        info.sentDatacenterId = 12;
        check(op.retryInDatacenter(info, "FILE_MIGRATE_2"), "second redirect");
        info.sentDatacenterId = 2;
        check(!op.retryInDatacenter(info, "FILE_MIGRATE_12"), "redirect loop");
        op.clearOperation(null, false, false);
        check(op.downloadedBytes == CHUNK && op.requestedBytesCount == CHUNK, "empty reset lost cursor");
        op.ranged(); op.notLoadedBytesRanges.add(new Range(0, CHUNK)); op.totalBytesCount = CHUNK;
        check(!op.canFinishAtEof(info), "sparse file accepted");
        class Writer implements java.nio.channels.WritableByteChannel {
            int written; boolean stalled;
            public int write(java.nio.ByteBuffer b) { if (stalled) return 0; b.get(); written++; return 1; }
            public boolean isOpen() { return true; }
            public void close() {}
        }
        Writer writer = new Writer(); writeFully(writer, java.nio.ByteBuffer.allocate(15));
        check(writer.written == 15, "partial channel write truncated file");
        writer.stalled = true;
        try { writeFully(writer, java.nio.ByteBuffer.allocate(1)); throw new AssertionError("zero write accepted"); }
        catch (IOException expected) {}
    }
    static void cancelledOperationsStayTerminal() {
        for (int terminal : new int[]{stateCancelling, stateCanceled, stateFailed, stateFinished}) {
            for (boolean success : new boolean[]{false, true}) {
                FileLoadOperation op = new FileLoadOperation();
                RequestInfo req = op.pending(88, 0, CHUNK);
                op.state = terminal;
                op.startDownloadRequest(-1);
                check(op.state == terminal && op.sends.isEmpty(), "timer resumed a terminal request");
                int[] completions = {0};
                req.whenCancelled = () -> { req.whenCancelled = null; completions[0]++; };
                op.callback(req, success ? null : new TLRPC.TL_error());
                op.callback(req, null);
                check(completions[0] == 1 && op.accepted.isEmpty() && op.sends.isEmpty(), "late chunk wrote after cancellation or stranded a listener");
            }
        }
        FileLoadOperation seek = new FileLoadOperation(); seek.ranged();
        seek.totalBytesCount = 2 * CHUNK;
        seek.notRequestedBytesRanges.add(new Range(0, 2 * CHUNK));
        seek.streamStartOffset = CHUNK;
        seek.startDownloadRequest(-1);
        seek.streamPriorityStartOffset = 0;
        seek.startDownloadRequest(-1);
        check(seek.sends.equals(List.of((long) CHUNK, 0L)), "priority seek to the first frame was mistaken for an unset offset");
        seek.priorityRequestInfo = seek.pending(89, 0, CHUNK);
        seek.clearOperation(null, false, false);
        check(seek.priorityRequestInfo == null, "a migration retained an obsolete priority request");
    }
    static void recovery() {
        FileLoadOperation op = new FileLoadOperation(); op.totalBytesCount = 1234;
        RequestInfo only = op.priorityRequestInfo = op.pending(1, 0, CHUNK);
        op.callback(only); op.callback(only);
        check(op.sends.equals(List.of(0L)) && op.uiRequestTokens.isEmpty() && op.priorityRequestInfo == null, "resume before failure must retry once");
        FileLoadOperation stale = new FileLoadOperation();
        RequestInfo old = stale.pending(1, 0, CHUNK);
        stale.requestInfos.clear(); stale.requestedBytesCount = 0; stale.cancelledRequestInfos.add(old);
        old.cancelling = true; old.whenCancelled = () -> stale.cancelledRequestInfos.remove(old);
        RequestInfo replacement = stale.pending(2, 0, CHUNK);
        stale.callback(old);
        check(stale.requestInfos.equals(List.of(replacement)) && stale.requestedBytesCount == CHUNK && stale.sends.isEmpty() && stale.cancelledRequestInfos.isEmpty(), "late error stole replacement");
        FileLoadOperation paused = new FileLoadOperation(); paused.paused = true; paused.ranged();
        paused.totalBytesCount = CHUNK + 19; paused.downloadedBytes = paused.requestedBytesCount = CHUNK;
        paused.callback(paused.pending(3, CHUNK, CHUNK));
        check(paused.sends.isEmpty() && paused.notRequestedBytesRanges.size() == 1 && paused.notRequestedBytesRanges.get(0).end == CHUNK + 19, "paused final range must stay within EOF");
        paused.paused = false; paused.startDownloadRequest(-1);
        check(paused.sends.equals(List.of((long)CHUNK)), "resume lost the tail");
        FileLoadOperation preload = new FileLoadOperation(); preload.isPreloadVideoOperation = true;
        preload.requestedPreloadedBytesRanges.put(0L, 1); preload.paused = true;
        preload.callback(preload.pending(9, 0, CHUNK));
        check(preload.requestedPreloadedBytesRanges.isEmpty() && preload.preloadNotRequestedBytesCount == CHUNK && preload.requestedBytesCount == 0 && preload.sends.isEmpty(), "paused preload lost its request budget");
        FileLoadOperation cancelling = new FileLoadOperation(); cancelling.state = stateCancelling;
        RequestInfo cancelled = cancelling.pending(4, 0, CHUNK);
        cancelled.whenCancelled = () -> cancelling.state = stateCanceled;
        cancelling.callback(cancelled);
        check(cancelling.state == stateCanceled && cancelling.sends.isEmpty(), "cancel waiter or state lost");
        for (boolean limit : new boolean[]{false, true}) {
            FileLoadOperation seq = new FileLoadOperation(); seq.currentDownloadChunkSize = 4 * CHUNK;
            seq.downloadedBytes = seq.requestedBytesCount = 4 * CHUNK;
            RequestInfo gap = seq.pending(5, 4 * CHUNK, 4 * CHUNK);
            RequestInfo later = seq.pending(6, 8 * CHUNK, 4 * CHUNK);
            RequestInfo held = seq.pending(7, 12 * CHUNK, 4 * CHUNK);
            seq.requestInfos.remove(held); seq.delayedRequestInfos.add(held); held.response = new TLRPC.TL_upload_file();
            if (limit) seq.limitInvalid(gap); else seq.callback(gap);
            check(seq.sends.equals(List.of(4L * CHUNK)) && seq.downloadedBytes == 4 * CHUNK, "retry skipped gap or rewound committed prefix");
            check(later.cancelled && held.response.frees == 1 && seq.delayedRequestInfos.isEmpty(), "later sequential chunks still own bytes");
            if (limit) check(seq.currentDownloadChunkSize == CHUNK, "limit fallback did not shrink request");
        }
        FileLoadOperation image = new FileLoadOperation(); image.totalBytesCount = 17000;
        image.limitInvalid(image.pending(8, 0, CHUNK));
        check(image.sends.equals(List.of(0L)), "single-chunk limit fallback skipped first request");
        FileLoadOperation ranged = new FileLoadOperation(); ranged.ranged(); ranged.totalBytesCount = 8 * CHUNK;
        RequestInfo first = ranged.pending(10, 0, 4 * CHUNK);
        RequestInfo second = ranged.pending(11, 4 * CHUNK, 4 * CHUNK);
        ranged.limitInvalid(first);
        check(ranged.requestInfos.equals(List.of(second)) && ranged.sends.equals(List.of(0L)) && ranged.notRequestedBytesRanges.get(0).end == 4 * CHUNK, "fallback overlapped independent range");
    }
    static void completion(Path dir) throws Exception {
        Files.write(dir.resolve("fixture.temp"), new byte[3 * CHUNK + 10]);
        FileLoadOperation stale = new FileLoadOperation(); stale.totalBytesCount = CHUNK + 23;
        stale.resume(dir, false);
        check(stale.downloadedBytes == CHUNK && stale.sends.equals(List.of((long) CHUNK)), "stale tail advanced resume past EOF");
        try (RandomAccessFile reader = new RandomAccessFile(stale.cacheFileTemp, "r")) {
            try {
                stale.prepareDownloadFile(reader);
                throw new AssertionError("truncate failure was ignored");
            } catch (java.io.IOException expected) {
                check(reader.length() == 3 * CHUNK + 10, "resume modified the temp before opening the writer");
            }
        }
        try (RandomAccessFile writer = new RandomAccessFile(stale.cacheFileTemp, "rw")) {
            stale.prepareDownloadFile(writer);
            check(writer.length() == CHUNK, "stale tail was left after opening the writer");
        }
        Files.write(dir.resolve("fixture.temp"), new byte[CHUNK]);
        FileLoadOperation full = new FileLoadOperation(); full.totalBytesCount = CHUNK; full.resume(dir, false);
        check(full.finishes == 1 && full.preloads == 0 && full.sends.isEmpty(), "ordinary full temp must reach finalization");
        FileLoadOperation prefix = new FileLoadOperation(); prefix.isStory = true; prefix.preloadPrefixSize = CHUNK;
        prefix.totalBytesCount = 2 * CHUNK; prefix.resume(dir, false);
        check(prefix.preloads == 1 && prefix.finishes == 0, "partial story published");
        FileLoadOperation video = new FileLoadOperation(); video.isPreloadVideoOperation = true;
        video.totalBytesCount = 4 * CHUNK; video.resume(dir, true);
        check(video.preloads == 1 && video.finishes == 0, "video preload published");
        // Only the middle chunk reached disk before the asynchronous .pt write.
        try (RandomAccessFile temp = new RandomAccessFile(dir.resolve("fixture.temp").toFile(), "rw")) {
            temp.setLength(0); temp.seek(CHUNK); temp.write(new byte[CHUNK]);
        }
        FileLoadOperation partial = new FileLoadOperation(); partial.totalBytesCount = 3 * CHUNK; partial.ranged(); partial.resume(dir, false);
        check(partial.downloadedBytes == 0 && partial.sends.equals(List.of(0L)), "partial sparse temp skipped the unwritten first chunk");
        FileLoadOperation sparse = new FileLoadOperation(); sparse.totalBytesCount = 2 * CHUNK; sparse.ranged(); sparse.resume(dir, false);
        check(sparse.finishes == 0 && sparse.sends.equals(List.of(0L)), "sparse file length alone cannot prove completion");
        Files.write(dir.resolve("fixture.temp"), new byte[2 * CHUNK]);
        try (DataOutputStream parts = new DataOutputStream(Files.newOutputStream(dir.resolve("fixture.pt")))) {
            parts.writeInt(1); parts.writeLong(2L * CHUNK); parts.writeLong(3L * CHUNK);
        }
        FileLoadOperation mapped = new FileLoadOperation(); mapped.totalBytesCount = 3 * CHUNK; mapped.ranged(); mapped.resume(dir, false);
        check(mapped.downloadedBytes == 2L * CHUNK && mapped.sends.equals(List.of(2L * CHUNK)), "valid range map lost the committed prefix");
        // A crash can leave the first range intact but truncate the remaining records.
        try (DataOutputStream parts = new DataOutputStream(Files.newOutputStream(dir.resolve("fixture.pt")))) {
            parts.writeInt(2); parts.writeLong(CHUNK); parts.writeLong(2L * CHUNK);
        }
        FileLoadOperation torn = new FileLoadOperation(); torn.totalBytesCount = 3 * CHUNK; torn.ranged(); torn.resume(dir, false);
        check(torn.downloadedBytes == 0 && torn.sends.equals(List.of(0L)), "partial range map trusted a missing record");
        try (DataOutputStream parts = new DataOutputStream(Files.newOutputStream(dir.resolve("fixture.pt")))) {
            parts.writeInt(2); parts.writeLong(CHUNK); parts.writeLong(3L * CHUNK);
            parts.writeLong(2L * CHUNK); parts.writeLong(3L * CHUNK);
        }
        FileLoadOperation overlap = new FileLoadOperation(); overlap.totalBytesCount = 3 * CHUNK; overlap.ranged(); overlap.resume(dir, false);
        check(overlap.sends.equals(List.of(0L)), "overlapping ranges double counted missing bytes");
        Files.write(dir.resolve("fixture.temp"), new byte[CHUNK + 7]);
        Files.write(dir.resolve("fixture.pt"), new byte[4]);
        FileLoadOperation tail = new FileLoadOperation(); tail.totalBytesCount = CHUNK + 7; tail.ranged(); tail.resume(dir, false);
        check(tail.finishes == 1 && tail.sends.isEmpty(), "complete short final chunk needlessly requested again");
        Files.write(dir.resolve("fixture.temp"), new byte[2 * CHUNK]);
        Files.write(dir.resolve("fixture.pt"), new byte[4]); // zero missing ranges
        FileLoadOperation complete = new FileLoadOperation(); complete.totalBytesCount = 2 * CHUNK; complete.ranged(); complete.resume(dir, false);
        check(complete.finishes == 1 && complete.preloads == 0, "confirmed complete ranges were stranded");
    }
    static void publication(Path base) throws Exception {
        Path dir = Files.createDirectory(base.resolve("commits"));
        Path shared = Files.writeString(dir.resolve("avatar.photo.jpg"), "old");
        check(DownloadFileCommit.hasKnownFile(shared.toFile(), false), "known path not restored");
        check(!DownloadFileCommit.hasKnownFile(shared.toFile(), true), "other document with same basename selected");
        check(!DownloadFileCommit.hasKnownFile(dir.toFile(), false), "directory selected as media");
        // Two queues choose the same display name concurrently. Both payloads and the old one must survive.
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            List<java.util.concurrent.Future<File>> results = new ArrayList<>();
            for (String payload : List.of("one", "two")) {
                File src = Files.writeString(dir.resolve(payload + ".tmp"), payload).toFile();
                results.add(pool.submit(() -> {
                    ready.countDown();
                    ready.await();
                    return DownloadFileCommit.publish(src, shared.toFile(), true, false);
                }));
            }
            File one = results.get(0).get(), two = results.get(1).get();
            check(Set.of(one.getName(), two.getName()).equals(Set.of("avatar.photo (1).jpg", "avatar.photo (2).jpg")), "colliding final names");
            check(Files.readString(shared).equals("old") && Files.readString(one.toPath()).equals("one")
                    && Files.readString(two.toPath()).equals("two"), "overwrote a file with the same display name");
        } finally {
            pool.shutdownNow();
        }
        byte[] content = new byte[3 * 65536 + 17];
        new Random(313).nextBytes(content);
        File source = new File(Files.write(dir.resolve("cross.tmp"), content).toString()) {
            @Override public boolean renameTo(File dest) { return false; } // different mount
        };
        File target = dir.resolve("movie").toFile();
        File destination = DownloadFileCommit.publish(source, target, false, false);
        check(!source.exists() && destination.equals(target) && Arrays.equals(content, Files.readAllBytes(target.toPath())), "cross-volume commit lost bytes");
        check(DownloadFileCommit.publish(target, target, false, false).exists(), "same-file commit removed source");
        File theme = dir.resolve("theme.attheme").toFile();
        DownloadFileCommit.publish(target, theme, false, true);
        check(target.exists() && Arrays.equals(content, Files.readAllBytes(theme.toPath())), "theme copy removed its source");
        File blocked = Files.createDirectory(dir.resolve("blocked")).toFile();
        try {
            DownloadFileCommit.publish(target, blocked, false, true);
            throw new AssertionError("invalid target appeared complete");
        } catch (IOException expected) {
            check(target.exists() && blocked.isDirectory(), "failed move removed source or target");
        }
        try (java.util.stream.Stream<Path> entries = Files.list(dir)) {
            check(entries.noneMatch(p -> p.toString().endsWith(".part")), "staging file leaked");
        }
        File compressed = dir.resolve("sticker.tgs").toFile();
        File output = dir.resolve("sticker.raw").toFile();
        check(DownloadFileCommit.unpackIfNeeded(target, output).equals(target) && !output.exists(), "plain vector changed");
        try (java.util.zip.GZIPOutputStream gzip = new java.util.zip.GZIPOutputStream(new FileOutputStream(compressed))) {
            gzip.write(content);
        }
        byte[] damaged = Files.readAllBytes(compressed.toPath());
        DownloadFileCommit.unpackIfNeeded(compressed, output);
        check(!compressed.exists() && Arrays.equals(content, Files.readAllBytes(output.toPath())), "valid vector not unpacked");
        output.delete();
        damaged[damaged.length - 8] ^= 1;
        Files.write(compressed.toPath(), damaged);
        try {
            DownloadFileCommit.unpackIfNeeded(compressed, output);
            throw new AssertionError("bad checksum published");
        } catch (IOException expected) {
            check(!compressed.exists() && !output.exists(), "invalid compressed payload can be resumed");
        }
        try (java.util.zip.GZIPOutputStream gzip = new java.util.zip.GZIPOutputStream(new FileOutputStream(compressed))) {
            gzip.write(new byte[2 * 1024 * 1024 + 1]);
        }
        try {
            DownloadFileCommit.unpackIfNeeded(compressed, output);
            throw new AssertionError("oversized vector was silently truncated");
        } catch (IOException expected) {
            check(!compressed.exists() && !output.exists(), "oversized vector can be resumed or partially read");
        }

        FileLoadOperation op = new FileLoadOperation();
        op.cacheFileFinal = target;
        op.cacheFileTemp = source;
        op.state = stateFinished;
        check(op.getCurrentFile().equals(source) && Arrays.equals(op.getDownloadedLengthFromOffset(0, 20), new long[]{0, 0}), "path visible before commit");
        op.cacheFileFinalReady = true;
        check(op.getCurrentFile().equals(target) && Arrays.equals(op.getDownloadedLengthFromOffset(0, 20), new long[]{20, 1}), "committed path unavailable");
        op.notLoadedBytesRangesCopy = new ArrayList<>();
        op.totalBytesCount = 5L << 30;
        check(op.getDownloadedLengthFromOffset(0.75f) == 1f, "completed progress exceeded 100 percent");
        op.preloadFinished = true;
        op.downloadedBytes = 17;
        check(op.getCurrentFile().equals(source) && Arrays.equals(op.getDownloadedLengthFromOffset(15, 20), new long[]{2, 0}), "preload exposed missing bytes");
        op.state = stateDownloading;
        op.downloadedBytes = 3L << 30;
        check(op.getDownloadedLengthFromOffset(0.75f) == 0.75f, "seek position narrowed to 32 bits");
        Utilities.stageQueue.rejected = true;
        try {
            op.getDownloadedLengthFromOffset(0, 20);
            throw new AssertionError("stage rejection did not terminate the reader");
        } catch (IllegalStateException expected) {
            Utilities.stageQueue.rejected = false;
        }
    }
    public static void main(String[] args) throws Exception {
        publication(Path.of(args[0]));
        policyChecks(); queue(); streamOwnership(); cancelledOperationsStayTerminal(); recovery(); redirectsAndEof();
        cancellationOwnership(); terminalRequests(); lateStoryChunk(); completion(Path.of(args[0]));
        System.out.println("Download recovery checks passed");
    }
}
'''

parts_start = source.rindex('\n\n', 0, source.index('            if (fileNameParts != null)'))
failure_end = source.index('\n    }\n', source.index('    protected void onFail(')) + len('\n    }\n')
pieces = {
    'POLICY': section('                updateDownloadByteBudget();', '\n            }', 'boolean bigChunk = totalBytesCount').replace('updateDownloadByteBudget();', '').replace('me.s0nd3r.rustgram.core.FileChunkPolicy', 'Policy').replace('me.s0nd3r.rustgram.core.RustEventDispatcher', 'Policy'),
    'TYPES': section('    protected static class RequestInfo', '    private static class PreloadRange'),
    'STATES': section('    private final static int stateIdle', '    private int downloadChunkSize ='),
    'RANGES': section('    private void removePart(', '    long totalTime;'),
    'RECOVERY': source[failure_end:source.index('    private void requestReference(')],
    'CANCEL': section('    public void cancel()', '    private void cleanup()'),
    'CDN_OFFSETS': section('    private void requestFileOffsets(', '    protected boolean processRequestResult('),
    'FAILURE_STATE': section('    protected void onFail(', '        if (delegate != null)'),
    'FLOOR': section('    public static long floorDiv(', '\n    }\n') + '\n    }',
    'STREAM_STATE': section('    private static final class StreamState', '    public static volatile DispatchQueue2 filesQueue'),
    'STREAM_ATTACH': section('    public void setStream(', '    public int getPositionInQueue('),
    'STREAM_REMOVE': section('    protected void removeStreamListener(', '    private void copyNotLoadedRanges('),
    'STREAM_NOTIFY': section('    private static ArrayList<Range> snapshotRanges(', '    protected File getCacheFileFinal('),
    'READERS': section('    protected File getCurrentFile()', '    public String getFileName()'),
    'STREAM_START': section('    public boolean start()', '    // Snapshot the policy'),
    'PRIORITY_FIELD': next(line for line in source.splitlines() if 'private long streamPriorityStartOffset' in line),
    'REQUEST_STATE': section('        if (state != stateDownloading)', '        if (paused || reuploadingCdn', '    protected void startDownloadRequest('),
    'OFFSET': section('            } else {', '            if (!isPreloadVideoOperation && notRequestedBytesRanges', 'preloadNotRequestedBytesCount -= currentDownloadChunkSize;'),
    'CALLBACK': section('                if (requestInfo.cancelled)', '                    requestReference(requestInfo);', 'sendRequestSync(request,'),
    'REMOVE': section('        final int requestToken = requestInfo.requestToken;', '        if (error == null)', '    protected boolean processRequestResult('),
    'LIMIT': section('            if (error.text.contains("LIMIT_INVALID")', '            } else if (error.text.contains("FILE_MIGRATE_")'),
    'PARTS': source[parts_start:source.index('            if (fileMetadata != null)', parts_start)],
    'RESUME': section('            if (cacheFileTemp.exists())', '            if (BuildVars.LOGS_ENABLED)', 'saveFileDialogId(cacheFileTemp, fileMetadata);'),
    'FINISH': section('                boolean videoPreloaded =', '            });'),
}
for name, code in pieces.items():
    fixture = fixture.replace(f'__{name}__', code)

with tempfile.TemporaryDirectory() as tmp:
    path = Path(tmp) / 'FileLoadOperation.java'
    path.write_text(fixture, encoding='utf-8')
    subprocess.run(['javac', '-encoding', 'UTF-8', '-d', tmp, MESSENGER / 'FileLoaderPriorityQueue.java',
                    MESSENGER / 'FileRangesStage1.java', MESSENGER / 'DownloadFileCommit.java', path], check=True)
    subprocess.run(['java', '-cp', tmp, 'org.telegram.messenger.FileLoadOperation', tmp], check=True, timeout=30)
