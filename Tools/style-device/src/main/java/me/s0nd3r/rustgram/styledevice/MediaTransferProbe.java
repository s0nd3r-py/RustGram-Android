package me.s0nd3r.rustgram.styledevice;

import android.app.Activity;
import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.os.SystemClock;
import android.util.SparseIntArray;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Offline only. Exercise the installed APK's media pipelines up to the network boundary. */
final class MediaTransferProbe {
    private static final String APP = "org.telegram.messenger.";
    private static final String NET = "org.telegram.tgnet.";
    private static final String TL = NET + "TLRPC$";
    private static final String ROUND = "org.telegram.utils.recorder.round.";
    private static final String UPLOAD = "org.telegram.ui.Components.TelegramRoundVideoUpload";
    private static final int EDGE = 240;
    private static final int AVATAR = 640;
    private static final int ACCOUNT = 0;

    private final Instrumentation instrumentation;
    private final Activity activity;
    private final ClassLoader classes;
    private final Object loader, stageQueue, loaderQueue;
    private final Map<?, ?> uploads, downloads, callbacks;
    private final Method post, stats, complete, cancelNative;
    private final Set<Integer> answered = new HashSet<>();
    private final long socketStarts;

    static String run(Instrumentation instrumentation, Activity activity) throws Exception {
        MediaTransferProbe probe = new MediaTransferProbe(instrumentation, activity);
        String note = probe.recordAndUpload();
        String avatar = probe.resumeAvatar();
        probe.transport(0);
        return note + "-" + avatar + "-offline-rpcs-" + probe.answered.size();
    }

    private MediaTransferProbe(Instrumentation instrumentation, Activity activity) throws Exception {
        this.instrumentation = instrumentation;
        this.activity = activity;
        classes = instrumentation.getTargetContext().getClassLoader();
        Class<?> config = type(APP + "UserConfig");
        require(config.getField("selectedAccount").getInt(null) == ACCOUNT
                && !(boolean) config.getMethod("isClientActivated").invoke(instance(config)), "active account");
        Class<?> net = type(NET + "ConnectionsManager");
        callbacks = (Map<?, ?>) get(instance(net), "requestCallbacks");
        stats = net.getDeclaredMethod("native_getTransportStats", int.class, int.class);
        stats.setAccessible(true);
        complete = net.getMethod("onRequestComplete", int.class, int.class, long.class, int.class,
                String.class, int.class, long.class, long.class, int.class);
        cancelNative = net.getMethod("native_cancelRequest", int.class, int.class, boolean.class);
        long[] initial = (long[]) stats.invoke(null, ACCOUNT, 0);
        require(initial != null && initial.length == 10 && initial[0] == 0, "not offline");
        socketStarts = initial[2];
        loader = instance(type(APP + "FileLoader"));
        uploads = (Map<?, ?>) get(loader, "uploadOperationPaths");
        downloads = (Map<?, ?>) get(loader, "loadOperationPaths");
        loaderQueue = field(loader.getClass(), "fileLoaderQueue").get(null);
        stageQueue = field(type(APP + "Utilities"), "stageQueue").get(null);
        post = type(APP + "DispatchQueue2").getMethod("postRunnable", Runnable.class);
    }

    private Class<?> type(String name) throws Exception { return classes.loadClass(name); }

    private static Object instance(Class<?> type) throws Exception {
        return type.getMethod("getInstance", int.class).invoke(null, ACCOUNT);
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError("Offline media: " + message);
    }

    private static Field field(Class<?> type, String name) throws Exception {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    private static Object get(Object obj, String name) throws Exception {
        return field(obj.getClass(), name).get(obj);
    }

    private static void set(Object obj, String name, Object value) throws Exception {
        field(obj.getClass(), name).set(obj, value);
    }

    private static long number(Object obj, String name) throws Exception {
        return ((Number) get(obj, name)).longValue();
    }

    private <T> T queued(Object queue, Callable<T> task) throws Exception {
        FutureTask<T> result = new FutureTask<>(task);
        require((boolean) post.invoke(queue, result), "queue shut down");
        return result.get(5, TimeUnit.SECONDS);
    }

    private <T> T stage(Callable<T> task) throws Exception { return queued(stageQueue, task); }

    private static <T> T await(String message, Callable<T> read) throws Exception {
        long until = SystemClock.uptimeMillis() + 6_000;
        do {
            T value = read.call();
            if (value != null) return value;
            SystemClock.sleep(20);
        } while (SystemClock.uptimeMillis() < until);
        throw new AssertionError("Offline media timeout: " + message);
    }

    private long transport(int token) throws Exception {
        long[] sample = (long[]) stats.invoke(null, ACCOUNT, token);
        require(sample != null && sample.length == 10 && sample[0] == 0 && sample[2] == socketStarts,
                "transport changed during fixture");
        return sample[5];
    }

    private void released(int token) throws Exception {
        await("release token " + token, () -> transport(token) == 0 && !callbacks.containsKey(token) ? true : null);
    }

    // Only answer tokens read from our own transfer. Java copies the borrowed TL response
    // before returning. Rust did not receive a packet, so retire its separate transport lease.
    private void reply(int token, byte[] jpeg, int offset, int length, String error) throws Exception {
        require(token != 0 && answered.add(token), "invalid or repeated token");
        await("pending token " + token, () -> {
            long bits = transport(token);
            return (bits == 9 || bits == 3) && callbacks.containsKey(token) ? true : null;
        });
        Class<?> buffer = type(NET + "NativeByteBuffer");
        Object data = null;
        try {
            if (error != null) {
                int code = error.startsWith("FILE_MIGRATE_") ? 303 : 400;
                complete.invoke(null, ACCOUNT, token, 0L, code, error, 0, 0L, 0L, 2);
            } else {
                int size = jpeg == null ? 4 : 12 + ((length + (length < 254 ? 1 : 4) + 3) & ~3);
                data = buffer.getConstructor(int.class).newInstance(size);
                Method write = buffer.getMethod("writeInt32", int.class);
                if (jpeg == null) {
                    write.invoke(data, 0x997275b5); // boolTrue
                } else {
                    write.invoke(data, 0x096a18d5); // upload.file
                    write.invoke(data, 0x007efe0e); // storage.fileJpeg
                    write.invoke(data, 1);
                    buffer.getMethod("writeByteArray", byte[].class, int.class, int.class)
                            .invoke(data, jpeg, offset, length);
                }
                buffer.getMethod("position", int.class).invoke(data, 0);
                complete.invoke(null, ACCOUNT, token, number(data, "address"), 0, null, 0, 0L, 0L, 2);
            }
            await("stage callback " + token, () -> !callbacks.containsKey(token) ? true : null);
        } finally {
            if (data != null) buffer.getMethod("reuse").invoke(data);
            cancelNative.invoke(null, ACCOUNT, token, false);
        }
        released(token);
    }

    private static Method method(Class<?> type, String name, Class<?>... signature) throws Exception {
        Method result = type.getDeclaredMethod(name, signature);
        result.setAccessible(true);
        return result;
    }

    private static Constructor<?> constructor(Class<?> type, Class<?>... signature) throws Exception {
        Constructor<?> result = type.getDeclaredConstructor(signature);
        result.setAccessible(true);
        return result;
    }

    private <T> T ui(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        instrumentation.runOnMainSync(task);
        return task.get();
    }

    private static void release(Object upload, boolean cancel) throws Exception {
        method(upload.getClass(), "release", boolean.class).invoke(upload, cancel);
    }

    private static void started(Object upload, long id, File file) throws Exception {
        method(upload.getClass(), "onOutputStarted", long.class, File.class).invoke(upload, id, file);
    }

    private static void available(Object upload, long id, File file, long from, long to) throws Exception {
        require(to > from && to <= file.length(), "unwritten MP4 range");
        method(upload.getClass(), "onBytesAvailable", long.class, File.class, long.class, long.class)
                .invoke(upload, id, file, from, to - from);
    }

    private static void completed(Object upload, long id, File file, long duration) throws Exception {
        method(upload.getClass(), "onOutputCompleted", long.class, File.class, long.class, long.class, boolean.class)
                .invoke(upload, id, file, file.length(), duration, true);
    }

    private static boolean feed(MediaCodec codec, byte[] bytes, long pts, boolean end) {
        int index = codec.dequeueInputBuffer(2_000);
        if (index < 0) return false;
        ByteBuffer buffer = codec.getInputBuffer(index);
        require(buffer != null && buffer.capacity() >= bytes.length, "encoder input capacity");
        buffer.clear();
        if (!end) buffer.put(bytes);
        codec.queueInputBuffer(index, 0, end ? 0 : bytes.length, pts, end ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
        return true;
    }

    // No camera, microphone or user file. Feed moving luma in a circle and silent PCM to
    // Android's AVC/AAC encoders. The chat recorder drains both tracks and writes the MP4.
    private void encode(Object recording, MediaCodec video, MediaCodec audio) throws Exception {
        String mime = MediaFormat.MIMETYPE_VIDEO_AVC;
        int format = 0;
        for (int c : video.getCodecInfo().getCapabilitiesForType(mime).colorFormats) {
            if (c == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
                    || c == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                    || c == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible) {
                format = c;
                break;
            }
        }
        require(format != 0, "AVC encoder has no YUV420 input");
        MediaFormat v = MediaFormat.createVideoFormat(mime, EDGE, EDGE);
        v.setInteger(MediaFormat.KEY_COLOR_FORMAT, format);
        v.setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000);
        v.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
        v.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        MediaFormat a = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48_000, 1);
        a.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        a.setInteger(MediaFormat.KEY_BIT_RATE, 64_000);
        a.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192);
        video.configure(v, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        audio.configure(a, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        MediaCodec.BufferInfo vi = new MediaCodec.BufferInfo(), ai = new MediaCodec.BufferInfo();
        set(recording, "videoCodec", video);
        set(recording, "audioCodec", audio);
        method(recording.getClass(), "resetStats").invoke(recording);
        Method drainVideo = method(recording.getClass(), "drainVideoOutput", MediaCodec.BufferInfo.class, long.class);
        Method drainAudio = method(recording.getClass(), "drainAudioOutput", MediaCodec.BufferInfo.class, long.class);
        video.start();
        audio.start();
        Random random = new Random(20261223);
        byte[] yuv = new byte[EDGE * EDGE * 3 / 2], pcm = new byte[2048];
        int frame = 0, packet = 0;
        boolean videoDone = false, audioDone = false;
        long deadline = SystemClock.uptimeMillis() + 20_000;
        while (!videoDone || !audioDone) {
            require(SystemClock.uptimeMillis() < deadline, "encoder stalled at " + frame + "/" + packet);
            long videoTime = frame * 1_000_000L / 30;
            long audioTime = packet * 1_024_000_000L / 48_000;
            if (frame <= 90 && videoTime <= audioTime + 25_000) {
                random.nextBytes(yuv);
                Arrays.fill(yuv, EDGE * EDGE, yuv.length, (byte) 128);
                for (int y = 0; y < EDGE; y++) {
                    int dy = y - EDGE / 2;
                    int dx = (int) Math.sqrt(EDGE * EDGE / 4 - dy * dy);
                    Arrays.fill(yuv, y * EDGE, y * EDGE + EDGE / 2 - dx, (byte) 16);
                    Arrays.fill(yuv, y * EDGE + EDGE / 2 + dx, (y + 1) * EDGE, (byte) 16);
                }
                if (feed(video, yuv, videoTime, frame == 90)) frame++;
            }
            if (packet <= 141 && audioTime <= videoTime + 35_000
                    && feed(audio, pcm, audioTime, packet == 141)) packet++;
            if (!videoDone) videoDone = (boolean) drainVideo.invoke(recording, vi, 2_000L);
            if (!audioDone) audioDone = (boolean) drainAudio.invoke(recording, ai, 2_000L);
        }
        require(frame == 91 && packet == 142, "premature EOS");
    }

    private Object startRecording(Object upload, File file) throws Exception {
        started(upload, 2L, file);
        Class<?> diag = type(ROUND + "RoundVideoDiagnostics");
        Object diagnostics = constructor(diag).newInstance();
        Class<?> writerType = type(ROUND + "RoundVideoMp4Writer");
        Class<?> listenerType = type(ROUND + "RoundVideoMp4Writer$Listener");
        long[] written = {0};
        Object listener = Proxy.newProxyInstance(classes, new Class<?>[]{listenerType}, (self, call, args) -> {
            long size = (long) args[0];
            available(upload, 2L, file, written[0], size);
            written[0] = size;
            return null;
        });
        Object writer = constructor(writerType, File.class, int.class, boolean.class, boolean.class, diag, listenerType)
                .newInstance(file, EDGE, true, false, diagnostics, listener);
        Class<?> codec = type(ROUND + "RoundVideoCodecRecorder");
        Class<?> errorType = type(ROUND + "RoundVideoCodecRecorder$ErrorListener");
        Object onError = Proxy.newProxyInstance(classes, new Class<?>[]{errorType}, (self, call, args) -> {
            throw new AssertionError("Round recorder failure", (Throwable) args[0]);
        });
        Object recording = constructor(codec, writerType, long.class, int.class, int.class, int.class,
                diag, errorType, errorType).newInstance(writer, 0L, EDGE, 4_000_000, 30, diagnostics, onError, onError);
        try {
            MediaCodec video = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            try {
                MediaCodec audio = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
                try {
                    encode(recording, video, audio);
                } finally {
                    audio.release();
                }
            } finally {
                video.release();
            }
            Object op = await("growing MP4", () -> uploads.get(file.getAbsolutePath()));
            queued(loaderQueue, () -> null);
            stage(() -> {
                require(number(op, "state") == 1 && number(op, "estimatedSize") > 0, "non-streaming upload");
                return null;
            });
            method(writerType, "finish").invoke(writer);
            long duration = (long) method(writerType, "getDurationMs").invoke(writer);
            require(written[0] == file.length() && duration >= 2800 && duration <= 3300, "bad recording end");
            completed(upload, 2L, file, duration);
            return op;
        } catch (Exception | AssertionError failure) {
            try {
                method(writerType, "closeForReplacement").invoke(writer);
            } catch (Exception close) {
                failure.addSuppressed(close);
            }
            throw failure;
        }
    }

    private static int checkMp4(File file) throws Exception {
        MediaMetadataRetriever meta = new MediaMetadataRetriever();
        try {
            meta.setDataSource(file.getAbsolutePath());
            require("yes".equals(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                    && "yes".equals(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)), "missing track");
            int duration = Integer.parseInt(meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            require(duration >= 2800 && duration <= 3300, "bad duration " + duration);
            Bitmap frame = meta.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            require(frame != null, "undecodable MP4");
            try {
                require(frame.getWidth() == EDGE && frame.getHeight() == EDGE, "non-square video");
            } finally {
                frame.recycle();
            }
            return duration;
        } finally {
            meta.release();
        }
    }

    private static int nextUpload(Object op) throws Exception {
        long state = number(op, "state");
        if (state == 3) return 0;
        require(state == 1, "upload failed, state " + state);
        SparseIntArray tokens = (SparseIntArray) get(op, "requestTokens");
        return tokens.size() == 0 ? -1 : tokens.valueAt(tokens.size() - 1);
    }

    private void abortedRecording(Object upload, Method take, File dir) throws Exception {
        File empty = File.createTempFile("rg-empty-", ".mp4", dir);
        String path = empty.getAbsolutePath();
        try {
            Files.write(empty.toPath(), new byte[64]);
            started(upload, 1L, empty);
            available(upload, 1L, empty, 0L, 64L);
            Object op = await("interrupted MP4 upload", () -> uploads.get(path));
            queued(loaderQueue, () -> null);
            require(stage(() -> number(op, "state")) == 1, "missing streaming upload");
            method(upload.getClass(), "onOutputError", long.class, Exception.class)
                    .invoke(upload, 1L, new IOException("interrupted fixture"));
            completed(upload, 1L, empty, 1L); // Late completion must not resurrect the abandoned file.
            queued(loaderQueue, () -> null);
            await("retired upload", () -> !uploads.containsKey(path) && number(op, "state") == 2 ? true : null);
            stage(() -> null);
            require(get(op, "stream") == null && number(op, "inFlight") == 0
                    && take.invoke(loader, path, 64L) == null, "aborted upload leaked or published");
        } finally {
            if (uploads.containsKey(path)) {
                loader.getClass().getMethod("cancelFileUpload", String.class, boolean.class).invoke(loader, path, false);
                queued(loaderQueue, () -> null);
            }
            Files.deleteIfExists(empty.toPath());
        }
    }

    private String recordAndUpload() throws Exception {
        File dir = activity.getExternalCacheDir();
        require(dir != null, "missing external cache");
        File file = File.createTempFile("rg-note-", ".mp4", dir);
        String path = file.getAbsolutePath();
        Method take = loader.getClass().getMethod("takeRoundVideoUpload", String.class, long.class);
        Object upload = ui(() -> constructor(type(UPLOAD), int.class, boolean.class).newInstance(ACCOUNT, false));
        try {
            abortedRecording(upload, take, dir);
            Object op = startRecording(upload, file);
            Object info = method(upload.getClass(), "getUploadInfo", long.class, File.class).invoke(upload, 2L, file);
            require(file.equals(get(info, "file")) && number(info, "size") == file.length()
                    && get(info, "inputFile") == null, "early video handoff");
            ui(() -> { release(upload, false); return null; });
            int duration = checkMp4(file);
            long size = file.length();
            int count = 0;
            while (true) {
                int token = await("upload request", () -> stage(() -> {
                    int next = nextUpload(op);
                    return next < 0 ? null : next;
                }));
                if (token == 0) break;
                require(++count <= 64, "unbounded upload retries");
                // Reply in reverse order within each batch. Completion must wait for every part.
                reply(token, null, 0, 0, null);
            }
            queued(loaderQueue, () -> null);
            require(!uploads.containsKey(path), "finished upload retained");
            long chunk = number(op, "uploadChunkSize");
            require(number(op, "uploadedBytesCount") == size && number(op, "totalFileSize") == size
                    && count == (size + chunk - 1) / chunk, "wrong number of bytes/parts in upload");
            require(((SparseIntArray) get(op, "requestTokens")).size() == 0
                    && get(op, "stream") == null && number(op, "inFlight") == 0, "upload resources retained");
            Object result = take.invoke(loader, path, size);
            require(result != null && number(result, "parts") == count && number(result, "id") != 0
                    && file.getName().equals(get(result, "name")), "round video handoff failed");
            require(take.invoke(loader, path, size) == null, "duplicate video handoff");
            return "round-" + duration + "ms-" + size + "bytes-" + count + "parts";
        } finally {
            ui(() -> { release(upload, true); return null; });
            queued(loaderQueue, () -> null);
            if (uploads.containsKey(path)) {
                loader.getClass().getMethod("cancelFileUpload", String.class, boolean.class).invoke(loader, path, false);
                queued(loaderQueue, () -> null);
                stage(() -> null);
            }
            Files.deleteIfExists(file.toPath());
        }
    }

    private static byte[] makeAvatar() {
        Bitmap bitmap = Bitmap.createBitmap(AVATAR, AVATAR, Bitmap.Config.ARGB_8888);
        try {
            int[] pixels = new int[AVATAR * AVATAR];
            Random random = new Random(20261223);
            for (int i = 0; i < pixels.length; i++) pixels[i] = 0xff000000 | random.nextInt(1 << 24);
            bitmap.setPixels(pixels, 0, AVATAR, 0, 0, AVATAR, AVATAR);
            ByteArrayOutputStream stream = new ByteArrayOutputStream();
            require(bitmap.compress(Bitmap.CompressFormat.JPEG, 96, stream), "avatar encode failed");
            return stream.toByteArray();
        } finally {
            bitmap.recycle();
        }
    }

    private static final class Part {
        final int token, offset, size, dc;

        Part(Object info) throws Exception {
            token = (int) number(info, "requestToken");
            offset = (int) number(info, "offset");
            size = (int) number(info, "chunkSize");
            dc = (int) number(info, "sentDatacenterId");
        }
    }

    private List<Part> pending(Object op) throws Exception {
        return await("avatar chunks", () -> stage(() -> {
            long state = number(op, "state");
            require(state == 0 || state == 1, "avatar failed, state " + state);
            List<?> requests = (List<?>) get(op, "requestInfos");
            if (requests == null || requests.isEmpty()) return null;
            List<Part> parts = new ArrayList<>();
            for (Object info : requests) parts.add(new Part(info));
            parts.sort((a, b) -> Integer.compare(a.offset, b.offset));
            return parts;
        }));
    }

    private Object load(Object image, String name) throws Exception {
        loader.getClass().getMethod("loadFile", type(APP + "ImageLocation"), Object.class,
                String.class, int.class, int.class).invoke(loader, image, null, "jpg", 3, 1);
        return await("avatar operation", () -> downloads.get(name));
    }

    private void cancel(Object op) throws Exception {
        loader.getClass().getMethod("cancel", type(APP + "FileLoadOperation")).invoke(loader, op);
        queued(loaderQueue, () -> null);
        stage(() -> null);
    }

    private String resumeAvatar() throws Exception {
        byte[] jpeg = makeAvatar();
        long volume = 9_222_000_000L + (System.nanoTime() & 0x0fffffffL);
        String key = volume + "_23", name = key + ".jpg";
        Object image = type(APP + "ImageLocation").getConstructor().newInstance();
        Object location = type(TL + "TL_fileLocationToBeDeprecated").getConstructor().newInstance();
        set(location, "volume_id", volume);
        set(location, "local_id", 23);
        set(image, "location", location);
        set(image, "photoPeer", type(TL + "TL_inputPeerSelf").getConstructor().newInstance());
        set(image, "photoPeerType", 0); // ImageLocation.TYPE_BIG
        set(image, "photoId", volume);
        set(image, "dc_id", 0);
        set(image, "currentSize", (long) jpeg.length);
        File temp = null, file = null;
        try {
            Object initial = load(image, name);
            Part first = pending(initial).get(0);
            require(type(TL + "TL_inputPeerPhotoFileLocation").isInstance(get(initial, "location"))
                    && first.dc == Integer.MAX_VALUE && first.offset == 0 && first.size > 0
                    && first.size < jpeg.length, "bad default DC/avatar request");
            temp = (File) get(initial, "cacheFileTemp");
            file = (File) get(initial, "cacheFileFinal");
            require(temp.getName().equals(key + ".temp") && file.getName().equals(name), "unexpected cache keys");
            reply(first.token, jpeg, 0, first.size, null);
            require(stage(() -> number(initial, "downloadedBytes")) == first.size && temp.length() == first.size,
                    "first chunk not committed");
            List<Part> old = pending(initial);
            cancel(initial);
            await("avatar cancelled", () -> !downloads.containsKey(name) && number(initial, "state") == 4 ? true : null);
            for (Part part : old) released(part.token);
            require(temp.length() == first.size, "partial avatar discarded");

            Object failed = load(image, name);
            List<Part> rejected = pending(failed);
            require(failed != initial && rejected.get(0).offset == first.size, "resume lost committed offset");
            reply(rejected.get(0).token, null, 0, 0, "OFFSET_INVALID");
            await("failed avatar", () -> !downloads.containsKey(name) && number(failed, "state") == 2 ? true : null);
            for (Part part : rejected) released(part.token);
            require(!file.exists() && temp.length() == first.size, "published or discarded incomplete avatar");

            Object resumed = load(image, name);
            List<Part> migrating = pending(resumed);
            Part redirect = migrating.get(0);
            require(resumed != failed && redirect.offset == first.size, "retry lost committed offset");
            reply(redirect.token, null, 0, 0, "FILE_MIGRATE_2");
            for (Part part : migrating) released(part.token);
            int cursor = first.size, count = 1;
            while (cursor < jpeg.length) {
                Part part = pending(resumed).get(0);
                require(part.dc == 2 && part.offset == cursor && part.size > 0, "migration lost cursor or DC");
                int length = Math.min(part.size, jpeg.length - cursor);
                require(++count <= 64, "unbounded avatar retries");
                reply(part.token, jpeg, cursor, length, null);
                cursor += length;
            }
            Method loading = loader.getClass().getMethod("isLoadingFile", String.class);
            await("published avatar", () -> !downloads.containsKey(name) && !(boolean) loading.invoke(loader, name)
                    && number(resumed, "state") == 3 && (boolean) get(resumed, "cacheFileFinalReady") ? true : null);
            require(!temp.exists() && Arrays.equals(jpeg, Files.readAllBytes(file.toPath())), "avatar data mismatch");
            Bitmap decoded = BitmapFactory.decodeFile(file.getAbsolutePath());
            require(decoded != null, "published JPEG failed to decode");
            try {
                require(decoded.getWidth() == AVATAR && decoded.getHeight() == AVATAR, "wrong JPEG dimensions");
            } finally {
                decoded.recycle();
            }
            return "avatar-" + jpeg.length + "bytes-" + count + "parts-resumed-" + first.size + "-migrated-2";
        } finally {
            Object pending = downloads.get(name);
            if (pending != null) cancel(pending);
            if (temp != null && temp.getName().equals(key + ".temp")) Files.deleteIfExists(temp.toPath());
            if (file != null && file.getName().equals(name)) Files.deleteIfExists(file.toPath());
        }
    }
}
