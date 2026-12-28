/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2013-2018.
 */

package org.telegram.messenger;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.ParcelFileDescriptor;
import android.util.SparseArray;
import android.util.SparseIntArray;

import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.RequestDelegate;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;

import uz.unnarsx.cherrygram.core.configs.CherrygramCoreConfig;

public class FileUploadOperation {

    private static class UploadCachedResult {
        private long bytesOffset;
        private byte[] iv;
    }

    private int currentAccount;
    private boolean isLastPart;
    private int operationGuid;
    private static final int minUploadChunkSize = 128;
    // Big files use the largest part the server accepts: each part costs roughly fixed time on the server.
    private static final int minUploadChunkSizeBig = 512;
    private static final int minUploadChunkSlowNetworkSize = 32;
    private static final int maxUploadingKBytes = 1024 * 8;
    private static final int maxUploadingSlowNetworkKBytes = 32;

    private int maxRequestsCount;
    private int uploadConnectionsCount = 4;
    private final int[] uploadRequestsPerConnection = new int[ConnectionsManager.UploadConnectionsCountPremium];
    private int uploadChunkSize = 64 * 1024;
    private boolean slowNetwork;
    private ArrayList<byte[]> freeRequestIvs;
    private int requestNum;
    private String uploadingFilePath;
    private volatile int state;
    private UploadPartPlan parts;
    private byte[] readBuffer;
    private FileUploadOperationDelegate delegate;
    public final SparseIntArray requestTokens = new SparseIntArray();
    public final ArrayList<Integer> uiRequestTokens = new ArrayList<>();
    private long currentFileId;
    private long totalFileSize;
    private int totalPartsCount;
    private long uploadedBytesCount;
    private byte[] key;
    private byte[] iv;
    private byte[] ivChange;
    private boolean isEncrypted;
    private int fingerprint;
    private boolean isBigFile;
    private boolean forceSmallFile;
    private String fileKey;
    private long estimatedSize;
    private int uploadStartTime;
    private RandomAccessFile stream;
    private int inFlight;
    private SharedPreferences preferences;
    private int currentType;
    private int lastSavedPartNum;
    private long availableSize;
    private SparseArray<UploadCachedResult> cachedResults = new SparseArray<>();
    private boolean[] recalculatedEstimatedSize = {false, false};
    protected long lastProgressUpdateTime;

    public volatile boolean caughtPremiumFloodWait;

    // Plain/encrypted uploads, including uploads in different accounts, can
    // share a source. AutoDeleteMediaTask itself only stores a set of paths.
    private static final java.util.HashMap<String, Integer> uploadSourceOwners = new java.util.HashMap<>();
    private boolean ownsUploadSource;

    private void lockUploadSource() {
        synchronized (uploadSourceOwners) {
            if (ownsUploadSource) { return; }
            int owners = uploadSourceOwners.getOrDefault(uploadingFilePath, 0);
            if (owners == 0) { AutoDeleteMediaTask.lockFile(uploadingFilePath); }
            uploadSourceOwners.put(uploadingFilePath, owners + 1);
            ownsUploadSource = true;
        }
    }

    private void unlockUploadSource() {
        synchronized (uploadSourceOwners) {
            if (!ownsUploadSource) { return; }
            int owners = uploadSourceOwners.get(uploadingFilePath);
            if (owners == 1) {
                uploadSourceOwners.remove(uploadingFilePath);
                AutoDeleteMediaTask.unlockFile(uploadingFilePath);
            } else {
                uploadSourceOwners.put(uploadingFilePath, owners - 1);
            }
            ownsUploadSource = false;
        }
    }

    public interface FileUploadOperationDelegate {
        void didFinishUploadingFile(FileUploadOperation operation, TLRPC.InputFile inputFile, TLRPC.InputEncryptedFile inputEncryptedFile, byte[] key, byte[] iv);
        void didFailedUploadingFile(FileUploadOperation operation);
        void didChangedUploadProgress(FileUploadOperation operation, long uploadedSize, long totalSize);
    }

    public FileUploadOperation(int instance, String location, boolean encrypted, long estimated, int type) {
        currentAccount = instance;
        uploadingFilePath = location;
        isEncrypted = encrypted;
        estimatedSize = estimated;
        currentType = type;
    }

    public long getTotalFileSize() {
        return totalFileSize;
    }

    public void setDelegate(FileUploadOperationDelegate fileUploadOperationDelegate) {
        delegate = fileUploadOperationDelegate;
    }

    public void start() {
        synchronized (this) {
            if (state != 0) return;
            state = 1;
            lockUploadSource();
        }
        if (!Utilities.stageQueue.postRunnable(() -> {
            if (state != 1) return;
            try {
                preferences = ApplicationLoader.applicationContext.getSharedPreferences("uploadinfo", Activity.MODE_PRIVATE);
                slowNetwork = CherrygramCoreConfig.INSTANCE.getSlowNetworkMode();
                if (BuildVars.LOGS_ENABLED) {
                    FileLog.d("start upload on slow network = " + slowNetwork);
                }
            } catch (RuntimeException e) {
                FileLog.e(e);
                failUpload();
                return;
            }
            startUploadRequest();
            startUploadRequests();
        })) {
            failUpload();
        }
    }

    // Keeps the whole budget in flight. Parts used to be added one per answer, plus one per
    // socket write, which is rarely reported, so uploads stayed at the initial request count.
    private void startUploadRequests() {
        while (state == 1 && inFlight < maxRequestsCount) {
            int count = inFlight;
            startUploadRequest();
            if (inFlight == count) {
                break;
            }
        }
    }

    protected void onNetworkChanged(final boolean slow) {
        if (state != 1) {
            return;
        }
        Utilities.stageQueue.postRunnable(() -> {
            if (state == 1 && slowNetwork != slow) {
                slowNetwork = slow;
                if (BuildVars.LOGS_ENABLED) {
                    FileLog.d("network changed to slow = " + slowNetwork);
                }
                // The transport reconnects existing requests. Changing the file id or
                // chunk size here used to throw away every acknowledged byte.
                if (stream != null) {
                    updateRequestLimit();
                    startUploadRequests();
                }
            }
        });
    }

    private void updateRequestLimit() {
        int budget = slowNetwork ? maxUploadingSlowNetworkKBytes : maxUploadingKBytes;
        maxRequestsCount = Math.max(1, budget * 1024 / uploadChunkSize);
        if (isEncrypted) {
            while (freeRequestIvs.size() + inFlight < maxRequestsCount) {
                freeRequestIvs.add(new byte[32]);
            }
        }
    }

    private void cancelRequests() {
        operationGuid++;
        for (int i = 0; i < requestTokens.size(); i++) {
            try {
                ConnectionsManager.getInstance(currentAccount).cancelRequest(requestTokens.valueAt(i), true);
            } catch (RuntimeException e) {
                FileLog.e(e);
            }
        }
        requestTokens.clear();
        AndroidUtilities.runOnUIThread(uiRequestTokens::clear);
    }

    public void cancel() {
        synchronized (this) {
            if (state >= 2) return;
            state = 2;
        }
        // Queue the close before a possible same-path successor starts reading.
        if (!Utilities.stageQueue.postRunnable(() -> {
            cancelRequests();
            cleanup();
        })) {
            cancelRequests();
            cleanup();
        }
        unlockUploadSource();
        delegate.didFailedUploadingFile(this);
    }

    private synchronized boolean finish(int terminalState) {
        if (state != 1) return false;
        state = terminalState;
        return true;
    }

    private void failUpload() {
        if (!finish(4)) return;
        cancelRequests();
        cleanup();
        delegate.didFailedUploadingFile(this);
    }

    private void cleanup() {
        if (fileKey != null && preferences != null) {
            try {
                preferences.edit().remove(fileKey + "_time")
                        .remove(fileKey + "_size").remove(fileKey + "_chunk").remove(fileKey + "_mtime")
                        .remove(fileKey + "_uploaded").remove(fileKey + "_id")
                        .remove(fileKey + "_iv").remove(fileKey + "_key").remove(fileKey + "_ivc").apply();
            } catch (RuntimeException e) {
                FileLog.e(e);
            }
            fileKey = null;
        }
        try {
            if (stream != null) {
                stream.close();
                stream = null;
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
        if (state != 1) { unlockUploadSource(); }
    }

    protected void checkNewDataAvailable(final long newAvailableSize, final long finalSize, final Float progress) {
        Utilities.stageQueue.postRunnable(() -> {
            if (state >= 2 || estimatedSize == 0) return;
            if (progress != null && finalSize == 0) {
                boolean needRecalculation = false;
                if (progress > 0.75f && !recalculatedEstimatedSize[0]) {
                    recalculatedEstimatedSize[0] = true;
                    needRecalculation = true;
                }
                if (progress > 0.95f && !recalculatedEstimatedSize[1]) {
                    recalculatedEstimatedSize[1] = true;
                    needRecalculation = true;
                }
                if (needRecalculation) {
                    estimatedSize = Math.max(1L, (long) (newAvailableSize / progress));
                }
            }

            if (finalSize > 0) {
                estimatedSize = 0;
                totalFileSize = finalSize;
                if (stream != null) {
                    try {
                        verifyFinalSize();
                        calcTotalPartsCount();
                    } catch (java.io.IOException | RuntimeException e) {
                        FileLog.e(e);
                        failUpload();
                        return;
                    }
                }
            }
            availableSize = finalSize > 0 ? finalSize : Math.max(availableSize, newAvailableSize);
            // Completion can arrive before start(), or while an encrypted upload is
            // waiting for the header to become immutable. Do not miss either wakeup.
            if (state == 1 && preferences != null) {
                if (stream == null) startUploadRequest();
                startUploadRequests();
            }
        });
    }

    private void storeFileUploadInfo() {
        SharedPreferences.Editor editor = preferences.edit();
        editor.putInt(fileKey + "_time", uploadStartTime);
        editor.putLong(fileKey + "_size", totalFileSize);
        editor.putInt(fileKey + "_chunk", uploadChunkSize);
        editor.putLong(fileKey + "_mtime", new File(uploadingFilePath).lastModified());
        editor.putLong(fileKey + "_id", currentFileId);
        editor.remove(fileKey + "_uploaded");
        if (isEncrypted) {
            editor.putString(fileKey + "_iv", Utilities.bytesToHex(iv));
            editor.putString(fileKey + "_ivc", Utilities.bytesToHex(ivChange));
            editor.putString(fileKey + "_key", Utilities.bytesToHex(key));
        }
        editor.apply();
    }

    private long maxUploadParts() {
        if (totalFileSize > FileLoader.DEFAULT_MAX_FILE_SIZE
                && AccountInstance.getInstance(currentAccount).getUserConfig().isPremium()) {
            return MessagesController.getInstance(currentAccount).config.uploadMaxFilePartsPremium.get();
        }
        return MessagesController.getInstance(currentAccount).config.uploadMaxFileParts.get();
    }

    private void verifyFinalSize() throws java.io.IOException {
        long length = stream.length();
        if (totalFileSize > 0 && length != totalFileSize) {
            throw new java.io.IOException("Upload source changed after finalization");
        }
        totalFileSize = length;
    }

    private void calcTotalPartsCount() {
        totalPartsCount = UploadPartPlan.count(totalFileSize, uploadChunkSize);
        if (estimatedSize == 0 && totalPartsCount > maxUploadParts()) {
            throw new IllegalArgumentException("Too many upload parts");
        }
    }

    private byte[] savedBytes(String suffix) {
        String hex = preferences.getString(fileKey + suffix, null);
        if (hex == null || hex.length() != 64) return null;
        for (int i = 0; i < hex.length(); i++) {
            if (Character.digit(hex.charAt(i), 16) < 0) return null;
        }
        return Utilities.hexToBytes(hex);
    }

    private long restoreCheckpoint(File file) {
        // A checkpoint describes a contiguous prefix of exactly this file, account
        // and part geometry. A growing encoder output must start a fresh session.
        if (estimatedSize != 0 || preferences.getLong(fileKey + "_size", 0) != totalFileSize
                || file.lastModified() == 0 || file.lastModified() != preferences.getLong(fileKey + "_mtime", 0)
                || uploadChunkSize != preferences.getInt(fileKey + "_chunk", 0)) return 0;
        long offset = preferences.getLong(fileKey + "_uploaded", 0);
        long id = preferences.getLong(fileKey + "_id", 0);
        int date = preferences.getInt(fileKey + "_time", 0);
        if (offset <= 0 || offset >= totalFileSize || offset % uploadChunkSize != 0 || id == 0
                || date > uploadStartTime || date < uploadStartTime - (isBigFile ? 86400 : 5400)) return 0;
        if (isEncrypted) {
            key = savedBytes("_key");
            iv = savedBytes("_iv");
            ivChange = savedBytes("_ivc");
            if (key == null || iv == null || ivChange == null) return 0;
        }
        currentFileId = id;
        return offset;
    }

    public void setForceSmallFile() {
        forceSmallFile = true;
    }

    private void startUploadRequest() {
        if (state != 1 || isLastPart || inFlight >= maxRequestsCount && maxRequestsCount > 0) return;
        // Secret chat parts are chained in file order. Never encrypt the placeholder
        // MP4 header. For plain uploads wait for a full, non-final body part.
        if (estimatedSize != 0 && (isEncrypted || forceSmallFile || availableSize <= 2L * 512 * 1024)) return;

        final UploadPartPlan.Part part;
        final TLObject finalRequest;
        final int currentRequestPartNum;

        final int currentRequestBytes;
        final byte[] currentRequestIv;
        final int requestSize;
        NativeByteBuffer sendBuffer = null;
        try {
            if (stream == null) {
                File cacheFile = new File(uploadingFilePath);
                stream = new RandomAccessFile(cacheFile, "r");
                try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.dup(stream.getFD())) {
                    if (AndroidUtilities.isInternalUri(descriptor.getFd())) {
                        throw new java.io.IOException("Cannot upload internal file");
                    }
                }
                if (estimatedSize != 0) {
                    totalFileSize = estimatedSize;
                } else {
                    verifyFinalSize();
                }
                isBigFile = !forceSmallFile && (estimatedSize != 0 || totalFileSize > 10 * 1024 * 1024);

                long maxUploadParts = maxUploadParts();
                if (maxUploadParts <= 0 || totalFileSize <= 0) throw new java.io.IOException("Invalid upload size");
                int minimum = estimatedSize != 0 ? minUploadChunkSizeBig
                        : slowNetwork ? minUploadChunkSlowNetworkSize : isBigFile ? minUploadChunkSizeBig : minUploadChunkSize;
                long required = 1 + (totalFileSize - 1) / (1024L * maxUploadParts);
                int chunkKb = minimum;
                while (chunkKb < required && chunkKb < 512) chunkKb *= 2;
                uploadChunkSize = chunkKb * 1024;
                // TDLib uploads premium files over 8 sessions.
                uploadConnectionsCount = AccountInstance.getInstance(currentAccount).getUserConfig().isPremium()
                        ? ConnectionsManager.UploadConnectionsCountPremium : 4;
                if (isEncrypted) freeRequestIvs = new ArrayList<>();
                updateRequestLimit();
                calcTotalPartsCount();
                readBuffer = new byte[uploadChunkSize];

                fileKey = Utilities.MD5(currentAccount + ":" + isEncrypted + ":" + uploadingFilePath);
                uploadStartTime = (int) (System.currentTimeMillis() / 1000);
                long acknowledged = restoreCheckpoint(cacheFile);
                parts = new UploadPartPlan(uploadChunkSize, estimatedSize != 0, acknowledged);
                if (acknowledged == 0) {
                    if (isEncrypted) {
                        iv = new byte[32];
                        key = new byte[32];
                        Utilities.random.nextBytes(iv);
                        Utilities.random.nextBytes(key);
                        ivChange = iv.clone();
                    }
                    currentFileId = Utilities.random.nextLong();
                    if (!parts.streaming) storeFileUploadInfo();
                }

                if (isEncrypted) {
                    try {
                        java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
                        byte[] arr = new byte[64];
                        System.arraycopy(key, 0, arr, 0, 32);
                        System.arraycopy(iv, 0, arr, 32, 32);
                        byte[] digest = md.digest(arr);
                        for (int a = 0; a < 4; a++) {
                            fingerprint |= ((digest[a] ^ digest[a + 4]) & 0xFF) << (a * 8);
                        }
                    } catch (Exception e) {
                        FileLog.e(e);
                    }
                }
                uploadedBytesCount = acknowledged;
                lastSavedPartNum = (int) (acknowledged / uploadChunkSize);
            }

            part = parts.poll(availableSize, estimatedSize == 0 ? totalFileSize : 0);
            if (part == null) return;
            if (stream.getFilePointer() != part.offset) stream.seek(part.offset);
            currentRequestBytes = part.length;
            stream.readFully(readBuffer, 0, currentRequestBytes);
            isLastPart = part.last;
            int toAdd = 0;
            if (isEncrypted && currentRequestBytes % 16 != 0) {
                toAdd += 16 - currentRequestBytes % 16;
            }
            sendBuffer = new NativeByteBuffer(currentRequestBytes + toAdd);
            sendBuffer.writeBytes(readBuffer, 0, currentRequestBytes);
            if (isEncrypted) {
                for (int a = 0; a < toAdd; a++) {
                    sendBuffer.writeByte(0);
                }
                Utilities.aesIgeEncryption(sendBuffer.buffer, key, ivChange, true, true, 0, currentRequestBytes + toAdd);
                currentRequestIv = freeRequestIvs.remove(freeRequestIvs.size() - 1);
                System.arraycopy(ivChange, 0, currentRequestIv, 0, 32);
            } else {
                currentRequestIv = null;
            }
            if (isBigFile) {
                TLRPC.TL_upload_saveBigFilePart req = new TLRPC.TL_upload_saveBigFilePart();
                req.file_part = currentRequestPartNum = part.index;
                req.file_id = currentFileId;
                if (estimatedSize != 0) {
                    req.file_total_parts = -1;
                } else {
                    req.file_total_parts = totalPartsCount;
                }
                req.bytes = sendBuffer;
                finalRequest = req;
            } else {
                TLRPC.TL_upload_saveFilePart req = new TLRPC.TL_upload_saveFilePart();
                req.file_part = currentRequestPartNum = part.index;
                req.file_id = currentFileId;
                req.bytes = sendBuffer;
                finalRequest = req;
            }
            requestSize = finalRequest.getObjectSize() + 4;
        } catch (Exception e) {
            if (sendBuffer != null) sendBuffer.reuse();
            FileLog.e(e);
            failUpload();
            return;
        }
        inFlight++;
        final int requestNumFinal = requestNum++;
        final long currentRequestBytesOffset = part.offset + currentRequestBytes;
        final int currentOperationGuid = operationGuid;

        int connectionType;
        if (slowNetwork) {
            connectionType = ConnectionsManager.ConnectionTypeUpload;
        } else {
            // Like TDLib's SessionMultiProxy: the connection with the fewest parts in flight, so a slow
            // connection gets fewer parts instead of every Nth one holding up the whole upload.
            int connectionNum = requestNumFinal % uploadConnectionsCount;
            for (int a = 1; a < uploadConnectionsCount; a++) {
                int num = (requestNumFinal + a) % uploadConnectionsCount;
                if (uploadRequestsPerConnection[num] < uploadRequestsPerConnection[connectionNum]) {
                    connectionNum = num;
                }
            }
            connectionType = ConnectionsManager.ConnectionTypeUpload | (connectionNum << 16);
        }
        final int requestConnectionNum = connectionType >> 16;
        uploadRequestsPerConnection[requestConnectionNum]++;
        RequestDelegate completion = (response, error) -> {
            if (state != 1 || currentOperationGuid != operationGuid) return;
            // The stage queue handles each token once, even if the transport repeats a response.
            int index = requestTokens.indexOfKey(requestNumFinal);
            if (index < 0) return;
            int completedToken = requestTokens.valueAt(index);
            requestTokens.removeAt(index);
            AndroidUtilities.runOnUIThread(() -> uiRequestTokens.remove((Integer) completedToken));
            uploadRequestsPerConnection[requestConnectionNum]--;
            if (BuildVars.LOGS_ENABLED) {
                FileLog.d("debug_uploading: response reqId " + completedToken);
            }
            int networkType = response != null ? response.networkType : ApplicationLoader.getCurrentNetworkType();
            if (currentType == ConnectionsManager.FileTypeAudio) {
                StatsController.getInstance(currentAccount).incrementSentBytesCount(networkType, StatsController.TYPE_AUDIOS, requestSize);
            } else if (currentType == ConnectionsManager.FileTypeVideo) {
                StatsController.getInstance(currentAccount).incrementSentBytesCount(networkType, StatsController.TYPE_VIDEOS, requestSize);
            } else if (currentType == ConnectionsManager.FileTypePhoto) {
                StatsController.getInstance(currentAccount).incrementSentBytesCount(networkType, StatsController.TYPE_PHOTOS, requestSize);
            } else if (currentType == ConnectionsManager.FileTypeFile) {
                if (uploadingFilePath != null && (uploadingFilePath.toLowerCase().endsWith("mp3") || uploadingFilePath.toLowerCase().endsWith("m4a"))) {
                    StatsController.getInstance(currentAccount).incrementSentBytesCount(networkType, StatsController.TYPE_MUSIC, requestSize);
                } else {
                    StatsController.getInstance(currentAccount).incrementSentBytesCount(networkType, StatsController.TYPE_FILES, requestSize);
                }
            }
            if (currentRequestIv != null) {
                freeRequestIvs.add(currentRequestIv);
            }
            if (response instanceof TLRPC.TL_boolTrue) {
                if (state != 1) {
                    return;
                }
                uploadedBytesCount += currentRequestBytes;
                long size;
                if (estimatedSize != 0) {
                    size = Math.max(availableSize, estimatedSize);
                } else {
                    size = totalFileSize;
                }
                delegate.didChangedUploadProgress(FileUploadOperation.this, uploadedBytesCount, size);
                inFlight--;
                if (isLastPart && inFlight == 0) {
                    if (!finish(3)) return;
                    cleanup();
                    if (key == null) {
                        TLRPC.InputFile result;
                        if (isBigFile) {
                            result = new TLRPC.TL_inputFileBig();
                        } else {
                            result = new TLRPC.TL_inputFile();
                            result.md5_checksum = "";
                        }
                        result.parts = totalPartsCount;
                        result.id = currentFileId;
                        result.name = uploadingFilePath.substring(uploadingFilePath.lastIndexOf("/") + 1);
                        delegate.didFinishUploadingFile(FileUploadOperation.this, result, null, null, null);
                    } else {
                        TLRPC.InputEncryptedFile result;
                        if (isBigFile) {
                            result = new TLRPC.TL_inputEncryptedFileBigUploaded();
                        } else {
                            result = new TLRPC.TL_inputEncryptedFileUploaded();
                            result.md5_checksum = "";
                        }
                        result.parts = totalPartsCount;
                        result.id = currentFileId;
                        result.key_fingerprint = fingerprint;
                        delegate.didFinishUploadingFile(FileUploadOperation.this, null, result, key, iv);
                    }
                    if (currentType == ConnectionsManager.FileTypeAudio) {
                        StatsController.getInstance(currentAccount).incrementSentItemsCount(ApplicationLoader.getCurrentNetworkType(), StatsController.TYPE_AUDIOS, 1);
                    } else if (currentType == ConnectionsManager.FileTypeVideo) {
                        StatsController.getInstance(currentAccount).incrementSentItemsCount(ApplicationLoader.getCurrentNetworkType(), StatsController.TYPE_VIDEOS, 1);
                    } else if (currentType == ConnectionsManager.FileTypePhoto) {
                        StatsController.getInstance(currentAccount).incrementSentItemsCount(ApplicationLoader.getCurrentNetworkType(), StatsController.TYPE_PHOTOS, 1);
                    } else if (currentType == ConnectionsManager.FileTypeFile) {
                        if (uploadingFilePath != null && (uploadingFilePath.toLowerCase().endsWith("mp3") || uploadingFilePath.toLowerCase().endsWith("m4a"))) {
                            StatsController.getInstance(currentAccount).incrementSentItemsCount(ApplicationLoader.getCurrentNetworkType(), StatsController.TYPE_MUSIC, 1);
                        } else {
                            StatsController.getInstance(currentAccount).incrementSentItemsCount(ApplicationLoader.getCurrentNetworkType(), StatsController.TYPE_FILES, 1);
                        }
                    }
                } else {
                    if (!parts.streaming) {
                        if (currentRequestPartNum == lastSavedPartNum) {
                            lastSavedPartNum++;
                            long offsetToSave = currentRequestBytesOffset;
                            byte[] ivToSave = currentRequestIv;
                            UploadCachedResult result;
                            while ((result = cachedResults.get(lastSavedPartNum)) != null) {
                                offsetToSave = result.bytesOffset;
                                ivToSave = result.iv;
                                cachedResults.remove(lastSavedPartNum);
                                lastSavedPartNum++;
                            }
                            // One response may close a gap of several already acknowledged parts.
                            long interval = isBigFile ? 1024L * 1024 : 4L * uploadChunkSize;
                            long previousOffset = (long) currentRequestPartNum * uploadChunkSize;
                            if (!isBigFile && previousOffset == 0 || offsetToSave / interval > previousOffset / interval) {
                                try {
                                    SharedPreferences.Editor editor = preferences.edit();
                                    editor.putLong(fileKey + "_uploaded", offsetToSave);
                                    if (isEncrypted) {
                                        editor.putString(fileKey + "_ivc", Utilities.bytesToHex(ivToSave));
                                    }
                                    editor.apply();
                                } catch (RuntimeException e) {
                                    FileLog.e(e);
                                }
                            }
                        } else {
                            UploadCachedResult result = new UploadCachedResult();
                            result.bytesOffset = currentRequestBytesOffset;
                            if (currentRequestIv != null) {
                                result.iv = new byte[32];
                                System.arraycopy(currentRequestIv, 0, result.iv, 0, 32);
                            }
                            cachedResults.put(currentRequestPartNum, result);
                        }
                    }
                    startUploadRequests();
                }
            } else {
                failUpload();
            }
        };
        final int token;
        try {
            token = ConnectionsManager.getInstance(currentAccount).sendRequest(finalRequest, completion, null,
                    () -> Utilities.stageQueue.postRunnable(() -> {
                        if (currentOperationGuid == operationGuid) startUploadRequests();
                    }), forceSmallFile ? ConnectionsManager.RequestFlagCanCompress : 0,
                    ConnectionsManager.DEFAULT_DATACENTER_ID, connectionType, true);
        } catch (RuntimeException e) {
            // ConnectionsManager owns the request buffer even if queue submission fails.
            FileLog.e(e);
            failUpload();
            return;
        }
        if (BuildVars.LOGS_ENABLED) {
            FileLog.d("debug_uploading: send reqId " + token + " file_part=" + currentRequestPartNum + " isBig=" + isBigFile);
        }
        requestTokens.put(requestNumFinal, token);
        AndroidUtilities.runOnUIThread(() -> uiRequestTokens.add(token));
    }
}
