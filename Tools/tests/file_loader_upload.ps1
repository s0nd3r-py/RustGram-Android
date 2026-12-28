$ErrorActionPreference = 'Stop'
$root = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$source = Get-Content (Join-Path $root 'TMessagesProj/src/main/java/org/telegram/messenger/FileLoader.java') -Raw
$uploadSource = Get-Content (Join-Path $root 'TMessagesProj/src/main/java/org/telegram/messenger/FileUploadOperation.java') -Raw

function Extract-BracedBody([string] $marker, [string] $document = $source) {
    $start = $document.IndexOf($marker, [StringComparison]::Ordinal)
    if ($start -lt 0) { throw "Missing production method: $marker" }
    $start = $document.IndexOf('{', $start)
    $depth = 1
    for ($i = $start + 1; $i -lt $document.Length; $i++) {
        if ($document[$i] -eq '{') { $depth++ }
        if ($document[$i] -eq '}') { $depth-- }
        if ($depth -eq 0) { return $document.Substring($start + 1, $i - $start - 1) }
    }
    throw "Unbalanced method: $marker"
}

$cancel = Extract-BracedBody 'public void cancelFileUpload(final String location, final boolean enc)'
$failure = Extract-BracedBody 'public void didFailedUploadingFile(final FileUploadOperation operation)'
$cleanup = Extract-BracedBody 'private void finishFailedUpload('
$operationStart = Extract-BracedBody 'public void start()' $uploadSource
$operationCancel = Extract-BracedBody 'public void cancel()' $uploadSource
$operationCleanup = Extract-BracedBody 'private void cleanup()' $uploadSource
$lockSource = Extract-BracedBody 'private void lockUploadSource()' $uploadSource
$unlockSource = Extract-BracedBody 'private void unlockUploadSource()' $uploadSource
$java = @'
import java.util.*;
import java.util.concurrent.*;

public class FileLoaderUploadRegression {
    final ConcurrentHashMap<String, FileUploadOperation> uploadOperationPaths = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String, FileUploadOperation> uploadOperationPathsEnc = new ConcurrentHashMap<>();
    final Map<String, Long> uploadSizes = new HashMap<>();
    final Map<String, Object> recentCompletedUploads = new HashMap<>();
    final Queue<FileUploadOperation> uploadOperationQueue = new ArrayDeque<>();
    final Queue<FileUploadOperation> uploadSmallOperationQueue = new ArrayDeque<>();
    int currentUploadOperationsCount;
    int currentUploadSmallOperationsCount;
    int failures;
    final HashSet<FileUploadOperation> uploadSmallOperations = new HashSet<>();
    final StageQueue fileLoaderQueue = new StageQueue();
    final Delegate delegate = (location, encrypted) -> failures++;
    interface Delegate { void fileDidFailedUpload(String location, boolean encrypted); }
    static class StageQueue {
        final Queue<Runnable> pending = new ArrayDeque<>();
        boolean postRunnable(Runnable callback) { return pending.add(callback); }
        void drain() { while (!pending.isEmpty()) pending.remove().run(); }
    }
    static class AutoDeleteMediaTask {
        static final Set<String> usingFilePaths = new HashSet<>();
        static void lockFile(String path) { usingFilePaths.add(path); }
        static void unlockFile(String path) { usingFilePaths.remove(path); }
    }
    // Only Android/storage/network dependencies are stubbed. The production
    // start/cancel/cleanup and upload-source ownership methods are extracted.
    static class Utilities { static final StageQueue stageQueue = new StageQueue(); }
    static class Activity { static final int MODE_PRIVATE = 0; }
    static class Preferences {
        Preferences edit() { return this; }
        Preferences remove(String key) { return this; }
        void apply() {}
    }
    static class Context { Preferences getSharedPreferences(String name, int mode) { return new Preferences(); } }
    static class ApplicationLoader { static final Context applicationContext = new Context(); }
    static class CherrygramCoreConfig {
        static final CherrygramCoreConfig INSTANCE = new CherrygramCoreConfig();
        boolean getSlowNetworkMode() { return false; }
    }
    static class BuildVars { static final boolean LOGS_ENABLED = false; }
    static class FileLog { static void d(String text) {} static void e(Exception error) { throw new AssertionError(error); } }
    static class ConnectionsManager {
        static ConnectionsManager getInstance(int account) { return new ConnectionsManager(); }
        void cancelRequest(int token, boolean server) {}
    }
    static class RequestTokens { int size() { return 0; } int valueAt(int index) { return 0; } }
    interface OperationDelegate { void didFailedUploadingFile(FileUploadOperation operation); }
    class FileUploadOperation {
        final String location;
        final boolean encrypted, small;
        final String uploadingFilePath;
        private static final HashMap<String, Integer> uploadSourceOwners = new HashMap<>();
        private boolean ownsUploadSource;
        int state;
        int currentAccount;
        boolean slowNetwork;
        int initialRequestsSlowNetworkCount = 1, initialRequestsCount = 1;
        Preferences preferences;
        String fileKey = "test";
        java.io.InputStream stream;
        final RequestTokens requestTokens = new RequestTokens();
        final OperationDelegate delegate;
        int starts, cancels;
        boolean cancelFinished;
        FileUploadOperation canceledPredecessor;
        FileUploadOperation(String location, boolean encrypted, boolean small) {
            this.location = location; this.encrypted = encrypted; this.small = small;
            this.uploadingFilePath = location;
            this.delegate = operation -> fail(operation, this.location, this.encrypted, this.small);
        }
        void cancelRequests() {}
        void failUpload() { throw new AssertionError("Unexpected initialization failure"); }
        void startUploadRequest() {}
        void startUploadRequests() {}
        void start() {
            if (canceledPredecessor != null) {
                check(canceledPredecessor.cancelFinished, "successor must start after cancel/cleanup returned");
            }
            if (state == 0) starts++;
            productionStart();
        }
        void cancel() { cancels++; productionCancel(); cancelFinished = true; }
        void productionStart() {
__OP_START__
        }
        void productionCancel() {
__OP_CANCEL__
        }
        void cleanup() {
__OP_CLEANUP__
        }
        private void lockUploadSource() {
__LOCK_SOURCE__
        }
        private void unlockUploadSource() {
__UNLOCK_SOURCE__
        }
        void failedOnStageQueue() {
            Utilities.stageQueue.postRunnable(() -> {
                state = 4;
                delegate.didFailedUploadingFile(this);
                cleanup();
            });
        }
    }
    public void cancelFileUpload(final String location, final boolean enc) {
__CANCEL__
    }
    void fail(final FileUploadOperation operation, final String location, final boolean encrypted, final boolean small) {
__FAILURE__
    }
    void finishFailedUpload(FileUploadOperation operation, String location, boolean encrypted, boolean small) {
__CLEANUP__
    }
    FileUploadOperation add(String location, boolean encrypted, boolean small, boolean active) {
        FileUploadOperation op = new FileUploadOperation(location, encrypted, small);
        if (small) uploadSmallOperations.add(op);
        (encrypted ? uploadOperationPathsEnc : uploadOperationPaths).put(location, op);
        if (active) {
            if (small) currentUploadSmallOperationsCount++; else currentUploadOperationsCount++;
            op.start();
        } else (small ? uploadSmallOperationQueue : uploadOperationQueue).add(op);
        return op;
    }
    int active(boolean small) { return small ? currentUploadSmallOperationsCount : currentUploadOperationsCount; }
    static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    public static void main(String[] args) {
        for (boolean small : new boolean[]{false, true}) {
            for (boolean encrypted : new boolean[]{false, true}) {
                FileLoaderUploadRegression h = new FileLoaderUploadRegression();
                FileUploadOperation active = h.add("active", encrypted, small, true);
                FileUploadOperation waiting = h.add("waiting", encrypted, small, false);
                FileUploadOperation next = h.add("next", encrypted, small, false);
                h.cancelFileUpload("waiting", encrypted);
                h.fileLoaderQueue.drain();
                check(waiting.cancels == 1 && waiting.starts == 0, "waiting canceled without starting");
                check(h.active(small) == 1 && next.starts == 0 && active.starts == 1, "waiting cancel retained active slot");
                h.fail(waiting, "waiting", encrypted, small);
                h.fileLoaderQueue.drain();
                check(h.failures == 1 && h.active(small) == 1, "duplicate waiting failure ignored");
                h.fail(active, "active", encrypted, small);
                h.fileLoaderQueue.drain();
                check(h.active(small) == 1 && next.starts == 1, "active failure released exactly one slot");
                active.state = 4;
                active.cleanup();
                h.fail(active, "active", encrypted, small);
                h.fileLoaderQueue.drain();
                check(h.failures == 2 && h.active(small) == 1 && next.starts == 1, "duplicate active failure ignored");
                h.cancelFileUpload("next", encrypted);
                h.fileLoaderQueue.drain();
                check(h.active(small) == 0, "last active cancellation released slot");
                FileUploadOperation old = h.add("reupload", encrypted, small, true);
                h.cancelFileUpload("reupload", encrypted);
                // Model uploadFile's containsKey check in the immediately next
                // queue turn, before the cancellation failure callback runs.
                h.fileLoaderQueue.postRunnable(() -> {
                    check(!(encrypted ? h.uploadOperationPathsEnc : h.uploadOperationPaths).containsKey("reupload"), "cancel cleared map before queued reupload");
                    h.add("reupload", encrypted, small, true);
                });
                h.fileLoaderQueue.drain();
                check(h.active(small) == 1 && (encrypted ? h.uploadOperationPathsEnc : h.uploadOperationPaths).get("reupload") != old, "queued reupload survived old failure callback");
                h.cancelFileUpload("reupload", encrypted);
                h.fileLoaderQueue.drain();
            }
        }
        FileLoaderUploadRegression h = new FileLoaderUploadRegression();
        FileUploadOperation plain = h.add("same", false, false, true);
        FileUploadOperation encrypted = h.add("same", true, true, true);
        h.cancelFileUpload("same", false);
        h.fileLoaderQueue.drain();
        check(!h.uploadOperationPaths.containsKey("same"), "plain map removed");
        check(h.uploadOperationPathsEnc.get("same") == encrypted && encrypted.cancels == 0, "encrypted map preserved");
        check(h.currentUploadOperationsCount == 0 && h.currentUploadSmallOperationsCount == 1, "independent active slots");
        // A stale callback must not delete a replacement at the same location.
        FileUploadOperation replacement = h.add("same", false, false, true);
        h.fail(plain, "same", false, false);
        h.fileLoaderQueue.drain();
        check(h.uploadOperationPaths.get("same") == replacement && h.currentUploadOperationsCount == 1, "replacement survived stale failure");
        h.cancelFileUpload("same", true);
        h.fileLoaderQueue.drain();
        check(h.uploadOperationPaths.get("same") == replacement && h.currentUploadSmallOperationsCount == 0, "encrypted cancel preserved plain map");
        h.cancelFileUpload("same", false);
        h.fileLoaderQueue.drain();
        for (boolean small : new boolean[]{false, true}) {
            for (boolean encryptedFirst : new boolean[]{false, true}) {
                FileLoaderUploadRegression ordered = new FileLoaderUploadRegression();
                String path = "source-" + small + encryptedFirst;
                FileUploadOperation old = ordered.add(path, encryptedFirst, small, true);
                FileUploadOperation successor = ordered.add(path, !encryptedFirst, small, false);
                successor.canceledPredecessor = old;
                ordered.cancelFileUpload(path, encryptedFirst);
                ordered.fileLoaderQueue.drain();
                check(successor.starts == 1 && ordered.active(small) == 1, "same-path successor took exactly one slot");
                check(AutoDeleteMediaTask.usingFilePaths.contains(path), "cancel/cleanup did not unlock same-path successor");
                // A late stage-queue error from the canceled request must not
                // unlock the successor or alter its map/counter.
                old.failedOnStageQueue();
                Utilities.stageQueue.drain();
                ordered.fileLoaderQueue.drain();
                check(AutoDeleteMediaTask.usingFilePaths.contains(path) && ordered.active(small) == 1, "late cleanup preserved successor ownership");
                check((!encryptedFirst ? ordered.uploadOperationPathsEnc : ordered.uploadOperationPaths).get(path) == successor, "independent successor map survived");
                ordered.cancelFileUpload(path, !encryptedFirst);
                ordered.fileLoaderQueue.drain();
                Utilities.stageQueue.drain();
                check(!AutoDeleteMediaTask.usingFilePaths.contains(path) && ordered.active(small) == 0, "last owner released source and slot");

                String failedPath = path + "-failure";
                FileUploadOperation failed = ordered.add(failedPath, encryptedFirst, small, true);
                FileUploadOperation afterFailure = ordered.add(failedPath, !encryptedFirst, small, false);
                // The file-loader thread may process the failure callback
                // before the stage-queue thread reaches terminal cleanup.
                failed.state = 4;
                failed.delegate.didFailedUploadingFile(failed);
                ordered.fileLoaderQueue.drain();
                check(afterFailure.starts == 1 && ordered.active(small) == 1, "failure handed off exactly one active slot");
                failed.cleanup();
                check(AutoDeleteMediaTask.usingFilePaths.contains(failedPath), "terminal cleanup retained successor source lock");
                ordered.cancelFileUpload(failedPath, !encryptedFirst);
                ordered.fileLoaderQueue.drain();
                Utilities.stageQueue.drain();
                check(!AutoDeleteMediaTask.usingFilePaths.contains(failedPath), "failure successor released last owner");
            }
        }
        FileLoaderUploadRegression concurrent = new FileLoaderUploadRegression();
        FileUploadOperation first = concurrent.add("shared", false, false, true);
        FileUploadOperation second = concurrent.add("shared", true, true, true);
        // cleanup while reinitializing the network must retain the source.
        first.cleanup();
        check(AutoDeleteMediaTask.usingFilePaths.contains("shared"), "network cleanup retained active ownership");
        concurrent.cancelFileUpload("shared", false);
        concurrent.fileLoaderQueue.drain();
        first.cleanup();
        check(AutoDeleteMediaTask.usingFilePaths.contains("shared"), "one of two active owners retained protection");
        concurrent.cancelFileUpload("shared", true);
        concurrent.fileLoaderQueue.drain();
        check(!AutoDeleteMediaTask.usingFilePaths.contains("shared"), "both active owners released protection");
        FileLoaderUploadRegression waitingLock = new FileLoaderUploadRegression();
        waitingLock.add("waiting-source", false, false, true);
        waitingLock.add("waiting-source", true, false, false);
        waitingLock.cancelFileUpload("waiting-source", true);
        waitingLock.fileLoaderQueue.drain();
        check(AutoDeleteMediaTask.usingFilePaths.contains("waiting-source"), "waiting cancel cannot unlock an active owner");
        waitingLock.cancelFileUpload("waiting-source", false);
        waitingLock.fileLoaderQueue.drain();
        Utilities.stageQueue.drain();
        check(FileUploadOperation.uploadSourceOwners.isEmpty(), "all upload source owners released");
        check(AutoDeleteMediaTask.usingFilePaths.isEmpty(), "all upload source locks released");
        System.out.println("FileLoader production upload cancellation/failure regressions passed");
    }
}
'@
$java = $java.Replace('__CANCEL__', $cancel).Replace('__FAILURE__', $failure).Replace('__CLEANUP__', $cleanup)
$java = $java.Replace('__OP_START__', $operationStart).Replace('__OP_CANCEL__', $operationCancel).Replace('__OP_CLEANUP__', $operationCleanup)
$java = $java.Replace('__LOCK_SOURCE__', $lockSource).Replace('__UNLOCK_SOURCE__', $unlockSource)
$testDir = Join-Path ([IO.Path]::GetTempPath()) ('rustgram-upload-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $testDir | Out-Null
try {
    $file = Join-Path $testDir 'FileLoaderUploadRegression.java'
    [IO.File]::WriteAllText($file, $java)
    & javac -d $testDir $file
    if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
    & java -cp $testDir FileLoaderUploadRegression
    if ($LASTEXITCODE -ne 0) { throw 'Java upload regression failed' }
} finally {
    Remove-Item -Recurse -Force $testDir
}
