/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.messenger;


import static androidx.media3.common.util.Assertions.checkNotNull;
import static androidx.media3.common.util.Util.castNonNull;

import android.net.Uri;

import androidx.annotation.Nullable;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;

import org.telegram.tgnet.TLRPC;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;

@OptIn(markerClass = UnstableApi.class)
public class FileStreamLoadOperation implements DataSource, FileLoadOperationStream {

    private volatile FileLoadOperation loadOperation;

    private Uri uri;
    private long bytesRemaining;
    private long bytesTransferred;
    private long requestedLength;
    private volatile boolean opened;
    private long currentOffset;
    private volatile CountDownLatch countDownLatch;
    private RandomAccessFile file;
    private TLRPC.Document document;
    private Object parentObject;
    private int currentAccount;
    File currentFile;

    private static final ConcurrentHashMap<Long, Integer> priorityMap = new ConcurrentHashMap<>();

    public FileStreamLoadOperation() {
        this.isNetwork = true;
        this.listeners = new ArrayList<>(/* initialCapacity= */ 1);
    }

    @Deprecated
    public FileStreamLoadOperation(@Nullable TransferListener listener) {
        this();
        if (listener != null) {
            addTransferListener(listener);
        }
    }

    public static int getStreamPrioriy(TLRPC.Document document) {
        if (document == null) {
            return FileLoader.PRIORITY_HIGH;
        }
        Integer integer = priorityMap.get(document.id);
        if (integer == null) {
            return FileLoader.PRIORITY_HIGH;
        }
        return integer;
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException {
        uri = dataSpec.uri;
        transferInitializing(dataSpec);
        currentAccount = Utilities.parseInt(uri.getQueryParameter("account"));
        parentObject = FileLoader.getInstance(currentAccount).getParentObject(Utilities.parseInt(uri.getQueryParameter("rid")));
        document = new TLRPC.TL_document();
        document.access_hash = Utilities.parseLong(uri.getQueryParameter("hash"));
        document.id = Utilities.parseLong(uri.getQueryParameter("id"));
        document.size = Utilities.parseLong(uri.getQueryParameter("size"));
        document.dc_id = Utilities.parseInt(uri.getQueryParameter("dc"));
        document.mime_type = uri.getQueryParameter("mime");
        document.file_reference = Utilities.hexToBytes(uri.getQueryParameter("reference"));
        TLRPC.TL_documentAttributeFilename filename = new TLRPC.TL_documentAttributeFilename();
        filename.file_name = uri.getQueryParameter("name");
        document.attributes.add(filename);
        if (document.mime_type.startsWith("video")) {
            document.attributes.add(new TLRPC.TL_documentAttributeVideo());
        } else if (document.mime_type.startsWith("audio")) {
            document.attributes.add(new TLRPC.TL_documentAttributeAudio());
        }
        isNetwork = true;
        currentOffset = dataSpec.position;
        requestedLength = dataSpec.length;
        FileLoader loader = FileLoader.getInstance(currentAccount);
        loadOperation = loader.loadStreamFile(this, document, null, parentObject, currentOffset, false, getCurrentPriority());
        if (loadOperation == null) throw new IOException("Stream download unavailable");
        loader.activeStreams.put(document.id, this);
        bytesTransferred = 0;
        bytesRemaining = document.size - dataSpec.position;
        if (requestedLength != C.LENGTH_UNSET) {
            bytesRemaining = Math.min(bytesRemaining, requestedLength - bytesTransferred);
        }
        opened = true;
        transferStarted(dataSpec);
        currentFile = loadOperation.getCurrentFile();
        if (currentFile != null && currentFile.exists()) {
            try {
                openStreamFile();
            } catch (IOException e) {
                // The final rename may race this first open. read() resolves the path again.
                if (currentFile.exists()) {
                    close();
                    throw e;
                }
            }
        }
        return bytesRemaining;
    }

    private int getCurrentPriority() {
        Integer priority = priorityMap.getOrDefault(document.id, null);
        if (priority != null) {
            return priority;
        }
        return FileLoader.PRIORITY_HIGH;
    }

    private void openStreamFile() throws IOException {
        RandomAccessFile input = new RandomAccessFile(currentFile, "r");
        long finishedLength;
        try {
            input.seek(currentOffset);
            // An open descriptor survives the final rename, the old pathname does not.
            finishedLength = loadOperation.isFinished() && !loadOperation.isPreloadFinished() ? input.length() : -1;
        } catch (IOException e) {
            input.close();
            throw e;
        }
        synchronized (this) {
            if (!opened) {
                input.close();
                return;
            }
            file = input;
        }
        if (finishedLength >= 0) {
            isNetwork = false;
            bytesRemaining = Math.max(0, finishedLength - currentOffset);
            if (requestedLength != C.LENGTH_UNSET) {
                bytesRemaining = Math.min(bytesRemaining, requestedLength - bytesTransferred);
            }
        }
    }

    private void refreshStream() throws IOException {
        FileLoadOperation next = FileLoader.getInstance(currentAccount).loadStreamFile(this,
                document, null, parentObject, currentOffset, false, getCurrentPriority());
        if (next == null) throw new IOException("Stream download unavailable");
        synchronized (this) {
            if (!opened) {
                next.removeStreamListener(this);
            } else if (loadOperation != next) {
                loadOperation.removeStreamListener(this);
                loadOperation = next;
            }
        }
    }

    private int availableBytes(int length) throws IOException, InterruptedException {
        int available = (int) loadOperation.getDownloadedLengthFromOffset(currentOffset, length)[0];
        if (available > 0 || !opened) return available;
        if (loadOperation.hasFailed()) throw new IOException("Stream download failed");
        CountDownLatch waiter = new CountDownLatch(1);
        countDownLatch = waiter;
        try {
            if (!opened) return 0;
            if (!loadOperation.isPublishing()) refreshStream();
            // A chunk may have arrived between the first range check and registering this waiter.
            available = (int) loadOperation.getDownloadedLengthFromOffset(currentOffset, length)[0];
            if (available == 0 && opened) {
                if (loadOperation.hasFailed()) throw new IOException("Stream download failed");
                waiter.await();
            }
            return available;
        } finally {
            countDownLatch = null;
        }
    }

    @Override
    public int read(byte[] buffer, int offset, int readLength) throws IOException {
        if (readLength == 0) {
            return 0;
        } else if (bytesRemaining == 0) {
            return C.RESULT_END_OF_INPUT;
        } else {
            int availableLength = 0;
            int bytesRead;
            try {
                if (bytesRemaining < readLength) {
                    readLength = (int) bytesRemaining;
                }
                while (opened && (availableLength == 0 || file == null)) {
                    availableLength = availableBytes(readLength);
                    if (!opened || availableLength == 0) continue;
                    File path = loadOperation.getCurrentFileFast();
                    if (path == null) throw new IOException("Stream file unavailable");
                    if (file == null || !Objects.equals(currentFile, path)) {
                        if (file != null) {
                            file.close();
                            file = null;
                        }
                        currentFile = path;
                        try {
                            openStreamFile();
                        } catch (IOException e) {
                            if (!loadOperation.isFinished() || currentFile.exists()) throw e;
                            if (!loadOperation.isPublishing() && Objects.equals(currentFile, loadOperation.getCurrentFileFast())) {
                                FileLoader.getInstance(currentAccount).cancel(loadOperation);
                                refreshStream();
                            }
                        }
                    }
                }
                if (!opened || bytesRemaining == 0) return C.RESULT_END_OF_INPUT;
                bytesRead = file.read(buffer, offset, (int) Math.min(availableLength, bytesRemaining));
                if (bytesRead > 0) {
                    currentOffset += bytesRead;
                    bytesRemaining -= bytesRead;
                    bytesTransferred += bytesRead;
                    bytesTransferred(bytesRead);
                }
            } catch (InterruptedException e) {
                FileLog.e(e);
                return C.RESULT_NOTHING_READ;
            } catch (Exception e) {
                throw new IOException(e);
            }
            return bytesRead;
        }
    }

    @Override
    public Uri getUri() {
        return uri;
    }

    @Override
    public void close() {
        final boolean wasOpen;
        synchronized (this) {
            wasOpen = opened;
            opened = false;
        }
        newDataAvailable();
        if (loadOperation != null) {
            loadOperation.removeStreamListener(this);
        }
        if (file != null) {
            try {
                file.close();
            } catch (Exception e) {
                FileLog.e(e);
            }
            file = null;
        }
        uri = null;
        if (document != null) {
            FileLoader.getInstance(currentAccount).activeStreams.remove(document.id, this);
        }
        if (wasOpen) transferEnded();
    }

    @Override
    public void newDataAvailable() {
        CountDownLatch latch = countDownLatch;
        if (latch != null) {
            latch.countDown();
        }
    }

    public static void setPriorityForDocument(TLRPC.Document document, int priority) {
        if (document != null) {
            priorityMap.put(document.id, priority);
        }
    }

    @Nullable
    public static Uri prepareUri(int currentAccount, TLRPC.Document document, Object parent) {
        String attachFileName = FileLoader.getAttachFileName(document);
        File file = FileLoader.getInstance(currentAccount).getPathToAttach(document);

        if (file != null && file.exists()) {
            return Uri.fromFile(file);
        }
        try {
            String params =
                "?account=" + currentAccount +
                "&id=" + document.id +
                "&hash=" + document.access_hash +
                "&dc=" + document.dc_id +
                "&size=" + document.size +
                "&mime=" + URLEncoder.encode(document.mime_type, "UTF-8") +
                "&rid=" + FileLoader.getInstance(currentAccount).getFileReference(parent) +
                "&name=" + URLEncoder.encode(FileLoader.getDocumentFileName(document), "UTF-8") +
                "&reference=" + Utilities.bytesToHex(document.file_reference != null ? document.file_reference : new byte[0]);
            return Uri.parse("tg://" + attachFileName + params);
        } catch (UnsupportedEncodingException e) {
            FileLog.e(e);
        }
        return null;
    }




    protected boolean isNetwork;
    private final ArrayList<TransferListener> listeners;

    private int listenerCount;
    @Nullable private DataSpec dataSpec;

    @Override
    public final void addTransferListener(TransferListener transferListener) {
        checkNotNull(transferListener);
        if (!listeners.contains(transferListener)) {
            listeners.add(transferListener);
            listenerCount++;
        }
    }

    /**
     * Notifies listeners that data transfer for the specified {@link DataSpec} is being initialized.
     *
     * @param dataSpec {@link DataSpec} describing the data for initializing transfer.
     */
    protected final void transferInitializing(DataSpec dataSpec) {
        for (int i = 0; i < listenerCount; i++) {
            listeners.get(i).onTransferInitializing(/* source= */ this, dataSpec, isNetwork);
        }
    }

    /**
     * Notifies listeners that data transfer for the specified {@link DataSpec} started.
     *
     * @param dataSpec {@link DataSpec} describing the data being transferred.
     */
    protected final void transferStarted(DataSpec dataSpec) {
        this.dataSpec = dataSpec;
        for (int i = 0; i < listenerCount; i++) {
            listeners.get(i).onTransferStart(/* source= */ this, dataSpec, isNetwork);
        }
    }

    /**
     * Notifies listeners that bytes were transferred.
     *
     * @param bytesTransferred The number of bytes transferred since the previous call to this method
     *     (or if the first call, since the transfer was started).
     */
    protected final void bytesTransferred(int bytesTransferred) {
        DataSpec dataSpec = castNonNull(this.dataSpec);
        for (int i = 0; i < listenerCount; i++) {
            listeners
                    .get(i)
                    .onBytesTransferred(/* source= */ this, dataSpec, isNetwork, bytesTransferred);
        }
    }

    /** Notifies listeners that a transfer ended. */
    protected final void transferEnded() {
        DataSpec dataSpec = castNonNull(this.dataSpec);
        for (int i = 0; i < listenerCount; i++) {
            listeners.get(i).onTransferEnd(/* source= */ this, dataSpec, isNetwork);
        }
        this.dataSpec = null;
    }
}
