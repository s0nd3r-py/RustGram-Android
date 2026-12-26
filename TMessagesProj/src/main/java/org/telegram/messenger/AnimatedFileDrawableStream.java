package org.telegram.messenger;

import org.telegram.tgnet.TLRPC;

import java.util.concurrent.CountDownLatch;

public class AnimatedFileDrawableStream implements FileLoadOperationStream {

    private final TLRPC.Document document;
    private final ImageLocation location;
    private final Object parentObject;
    private final int currentAccount;
    private final boolean preview;
    private final int loadingPriority;
    private final int cacheType;
    private final Object sync = new Object();
    private FileLoadOperation loadOperation;
    private volatile CountDownLatch countDownLatch;
    private volatile boolean canceled;
    private long generation;
    private boolean removeOnCancel;
    private boolean detached;
    private volatile boolean waitingForLoad;
    private volatile String finishedFilePath;

    public AnimatedFileDrawableStream(TLRPC.Document d, ImageLocation l, Object p, int a, boolean prev, int loadingPriority, int cacheType) {
        document = d;
        location = l;
        parentObject = p;
        currentAccount = a;
        preview = prev;
        this.loadingPriority = loadingPriority;
        this.cacheType = cacheType;
        loadOperation = FileLoader.getInstance(currentAccount).loadStreamFile(this, document, location, parentObject, 0, preview, loadingPriority, cacheType);
    }

    public boolean isFinishedLoadingFile() {
        return finishedFilePath != null;
    }

    public String getFinishedFilePath() {
        return finishedFilePath;
    }

    // A negative result means this reader still needs data. Zero ends the read.
    private int availableBytes(FileLoadOperation operation, long reading, int offset, int length) {
        long[] result = operation.getDownloadedLengthFromOffset(offset, length);
        synchronized (sync) {
            if (reading != generation || operation.hasFailed()) return 0;
            if (result[1] != 0) finishedFilePath = operation.getCacheFileFinal().getAbsolutePath();
            return result[0] > 0 || result[1] != 0 ? (int) result[0] : -1;
        }
    }

    // Decoders share a single wait slot. cancel/reset use a separate lock so a seek
    // can always wake a blocked decoder, even when reset follows immediately.
    public synchronized int read(int offset, int readLength) {
        if (readLength <= 0 || offset < 0) return 0;
        final long reading;
        boolean resubscribe;
        FileLoadOperation operation;
        synchronized (sync) {
            if (canceled || loadOperation == null) return 0;
            reading = generation;
            resubscribe = detached;
            operation = loadOperation;
        }
        FileLoader loader = FileLoader.getInstance(currentAccount);
        boolean refresh = true;
        boolean notified = false;
        try {
            for (;;) {
                // A seek may land in cached data after cancel(false). Reattach before
                // consuming it so another reader cannot retire this download.
                int available = resubscribe ? -1 : availableBytes(operation, reading, offset, readLength);
                if (available >= 0) return available;
                CountDownLatch waiter = new CountDownLatch(1);
                countDownLatch = waiter;
                try {
                    synchronized (sync) {
                        if (reading != generation) return 0;
                    }
                    if (refresh || operation.isPaused() || operation.isCanceled()) {
                        FileLoadOperation next = loader.loadStreamFile(this, document, location, parentObject,
                                offset, preview, loadingPriority, cacheType);
                        if (next == null) return 0;
                        synchronized (sync) {
                            if (reading != generation) {
                                next.removeStreamListener(this);
                                if (canceled && removeOnCancel) loader.cancelUnusedStream(next);
                                return 0;
                            }
                            detached = resubscribe = false;
                            if (operation != next) {
                                operation.removeStreamListener(this);
                                loadOperation = operation = next;
                            }
                        }
                        refresh = false;
                    }
                    // Recheck once subscribed. A final chunk may already have arrived.
                    available = availableBytes(operation, reading, offset, readLength);
                    if (available >= 0) return available;
                    synchronized (sync) {
                        if (reading != generation) return 0;
                        if (operation.isCanceled()) continue;
                        if (!preview && !notified) {
                            loader.setLoadingVideo(document, false, true);
                            notified = true;
                        }
                        waitingForLoad = true;
                    }
                    waiter.await();
                    synchronized (sync) {
                        if (reading != generation) return 0;
                    }
                } finally {
                    waitingForLoad = false;
                    countDownLatch = null;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            FileLog.e(e, false);
        }
        return 0;
    }

    public void cancel() {
        cancel(true);
    }

    public void cancel(boolean removeLoading) {
        synchronized (sync) {
            if (canceled && (!removeLoading || removeOnCancel)) return;
            canceled = true;
            generation++;
            boolean wasWaiting = waitingForLoad;
            newDataAvailable();
            FileLoader loader = FileLoader.getInstance(currentAccount);
            if (removeLoading && !preview && wasWaiting) {
                loader.removeLoadingVideo(document, false, true);
            }
            if (removeLoading && parentObject instanceof MessageObject) {
                MessageObject message = (MessageObject) parentObject;
                removeLoading = !DownloadController.getInstance(message.currentAccount).isDownloading(message.getId());
            }
            removeOnCancel = removeLoading;
            if (loadOperation != null) {
                detached = true;
                loadOperation.removeStreamListener(this);
                if (removeLoading) loader.cancelUnusedStream(loadOperation);
            }
        }
    }

    public void reset() {
        synchronized (sync) {
            canceled = false;
        }
    }

    public TLRPC.Document getDocument() {
        return document;
    }

    public ImageLocation getLocation() {
        return location;
    }

    public Object getParentObject() {
        return parentObject;
    }

    public boolean isPreview() {
        return preview;
    }

    public int getCurrentAccount() {
        return currentAccount;
    }

    public boolean isWaitingForLoad() {
        return waitingForLoad;
    }

    @Override
    public void newDataAvailable() {
        CountDownLatch waiter = countDownLatch;
        if (waiter != null) waiter.countDown();
    }

    public boolean isCanceled() {
        return canceled;
    }
}
