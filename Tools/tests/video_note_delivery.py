"""Run the production video note upload/cancel and failed thumbnail paths on a JVM."""
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory

TELEGRAM = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java/org/telegram'
CAMERA = (TELEGRAM / 'ui/Components/InstantCameraView.java').read_text(encoding='utf-8')
SENDER = (TELEGRAM / 'messenger/SendMessagesHelper.java').read_text(encoding='utf-8')


def method(source, signature):
    start = source.index(signature)
    depth = 0
    for index in range(source.index('{', start), len(source)):
        if source[index] == '{':
            depth += 1
        elif source[index] == '}':
            depth -= 1
            if not depth:
                return source[start:index + 1]
    raise ValueError(signature)


failure = SENDER.index('} else if (id == NotificationCenter.fileUploadFailed)')
start = SENDER.index('ArrayList<DelayedMessage> arr = delayedMessages.get(location);', failure)
end = SENDER.index('} else if (id == NotificationCenter.filePreparingStarted)', start)
# All call sites need the same encryption mode, including cancellation after
# stopping preview and both trims. Do not silently test a helper detached from UI.
assert CAMERA.count('cancelRecordingUpload(cameraFile);') == 2
assert CAMERA.count('cancelRecordingUpload(videoFile);') == 2
assert CAMERA.count('.cancelFileUpload(') == 1
assert 'String location = videoThumbLocation(message);' in SENDER
preparation_failed = SENDER.index('} else if (id == NotificationCenter.filePreparingFailed)')
http_loaded = SENDER.index('} else if (id == NotificationCenter.httpFileDidLoad)', preparation_failed)
assert 'failVideoPreparation(messageObject, finalPath);' in SENDER[preparation_failed:http_loaded]

harness = r'''
import java.io.File;
import java.util.*;

public class VideoNoteDelivery {
    private static final class ConnectionsManager { static final int FileTypeVideo = 7; }
    private static final class FileLoader {
        static final FileLoader loader = new FileLoader();
        static final int MEDIA_DIR_CACHE = 4;
        static File getDirectory(int dir) { assert dir == MEDIA_DIR_CACHE; return new File("cache"); }
        static FileLoader getInstance(int account) { assert account == 2; return loader; }
        final Set<String> active = new HashSet<>();
        int closedFileUploads;
        void uploadFile(String path, boolean encrypted, boolean small, int type) {
            assert type == ConnectionsManager.FileTypeVideo && !small;
            assert !active.contains(encrypted + path);
            // FileUploadOperation rejects a closed file of length zero immediately.
            closedFileUploads++;
        }
        void uploadFile(String path, boolean encrypted, boolean small, long size, int type, boolean force) {
            assert type == ConnectionsManager.FileTypeVideo && !small && size == 1 && !force;
            assert active.add(encrypted + path);
        }
        void checkUploadNewDataAvailable(String path, boolean encrypted, long available, long length) {
            assert available > 0 || length > 0;
            assert active.contains(encrypted + path);
            if (length > 0) active.remove(encrypted + path);
        }
        int cancels;
        void cancelFileUpload(String path, boolean encrypted) { ++cancels; active.remove(encrypted + path); }
    }
    private static final class TLRPC {
        static class InputMedia { int flags; Object file, thumb; }
        static class TL_inputMediaUploadedDocument extends InputMedia {}
        static class TL_messages_sendMedia { InputMedia media = new TL_inputMediaUploadedDocument(); }
    }
    private static class Edit { boolean isSticker; }
    private FileLoader getFileLoader() { return FileLoader.getInstance(currentAccount); }
    private static class DialogObject {
        static boolean isEncryptedDialog(long dialog) { return dialog == 22; }
    }
    private static class MessageObject {
        boolean messageOwner = true;
        long dialog;
        long getDialogId() { return dialog; }
        static boolean isRoundVideoMessage(boolean round) { return round; }
        Edit videoEditedInfo;
    }
    private static class Location { long volume_id = -200; int local_id = 3; }
    private static class Photo { Location location = new Location(); }
    private class DelayedMessage {
        ArrayList<MessageObject> messageObjects = new ArrayList<>();
        MessageObject obj = new MessageObject();
        Object sendRequest = new TLRPC.TL_messages_sendMedia(), sendEncryptedRequest, parentObject;
        String originalPath = "file.mp4";
        Photo photoSize = new Photo(), coverPhotoSize;
        boolean isLivePhoto, scheduled;
        int type = 1;
        boolean failed;
        void markAsError() { assert !failed; failed = true; }
        TLRPC.InputMedia media() { return ((TLRPC.TL_messages_sendMedia) sendRequest).media; }
    }
    final int currentAccount = 2;
    boolean videoConvertFirstWrite = true, isSecretChat;
    final HashMap<String, ArrayList<DelayedMessage>> delayedMessages = new HashMap<>();
    int sent;
    private void performSendMessageRequest(Object req, MessageObject obj, String path, DelayedMessage ignored,
                                           Object parent, Object params, boolean scheduled) {
        assert req == expected.sendRequest && obj == expected.obj && scheduled == expected.scheduled;
        assert path.equals(expected.originalPath) && parent == expected.parentObject;
        sent++;
    }
    DelayedMessage expected;
    // Production methods and notification branch are inserted by the host.
    PRODUCTION_METHODS

    void cancelCapture(boolean encrypted) {
        isSecretChat = encrypted;
        videoConvertFirstWrite = true;
        File path = new File("video.mp4").getAbsoluteFile();
        Set<String> active = FileLoader.loader.active;
        active.add(!encrypted + path.toString());
        didWriteData(path, 1536, false);
        assert active.size() == 2;
        cancelRecordingUpload(path);
        cancelRecordingUpload(null);
        assert active.size() == 1 && active.remove(!encrypted + path.toString());
    }
    void finalizeCapture(boolean encrypted, boolean streamed, long length) {
        isSecretChat = encrypted;
        videoConvertFirstWrite = true;
        File path = new File("final.mp4") {
            @Override public long length() { return length; }
        };
        FileLoader loader = FileLoader.loader;
        int before = loader.closedFileUploads;
        if (streamed) didWriteData(path, 1536, false);
        didWriteData(path, 0, true);
        assert loader.active.isEmpty();
        assert loader.closedFileUploads == before + (length == 0 && !streamed ? 1 : 0);
    }
    void failConversion(boolean encrypted, boolean album) {
        String path = "growing.mp4";
        FileLoader loader = getFileLoader();
        int before = loader.cancels;
        DelayedMessage failed = new DelayedMessage();
        DelayedMessage other = new DelayedMessage();
        MessageObject owner = new MessageObject();
        owner.dialog = encrypted ? 22 : 1;
        if (album) {
            failed.type = 4;
            failed.messageObjects.add(failed.obj);
            failed.messageObjects.add(owner);
        } else failed.obj = owner;
        putToDelayedMessages(path, other);
        putToDelayedMessages(path, failed);
        loader.active.add(encrypted + path);
        loader.active.add(!encrypted + path);
        failVideoPreparation(new MessageObject(), path);
        failVideoPreparation(owner, "stale.mp4");
        assert loader.cancels == before && loader.active.size() == 2;
        failVideoPreparation(owner, path);
        failVideoPreparation(owner, path);
        assert loader.cancels == before + 1 && failed.failed && !other.failed;
        assert loader.active.size() == 1 && loader.active.remove(!encrypted + path);
        assert delayedMessages.remove(path).equals(Collections.singletonList(other));
    }
    void failThumb() {
        for (int scenario = 0; scenario < 13; scenario++) {
            DelayedMessage msg = expected = new DelayedMessage();
            msg.scheduled = true;
            msg.parentObject = new Object();
            String path = videoThumbLocation(msg);
            assert path.equals("cache/-200_3.jpg");
            Object original = msg.media().file = new Object();
            msg.media().flags = 4 | 32;
            boolean encrypted = false, cancelled = false;
            switch (scenario) {
                case 0: break;  // only this already uploaded video note may proceed
                case 1: msg.media().file = null; break;
                case 2: path = msg.originalPath; break;
                case 3: path = "cache/-200_33.jpg"; break;
                case 4: msg.obj.messageOwner = false; break;
                case 5: msg.type = 4; break;
                case 6: msg.coverPhotoSize = new Photo(); break;
                case 7: msg.isLivePhoto = true; break;
                case 8: msg.media().thumb = new Object(); break;
                case 9: msg.sendEncryptedRequest = new Object(); msg.sendRequest = null; encrypted = true; break;
                case 10: msg.sendRequest = new Object(); break;
                case 11: msg.photoSize.location = null; break;
                case 12: cancelled = true; break;
            }
            putToDelayedMessages(path, msg);
            if (cancelled) delayedMessages.remove(path);  // cancelSendingMessage before the callback
            sent = 0;
            failure(path, encrypted);
            failure(path, encrypted);
            assert delayedMessages.isEmpty();
            assert sent == (scenario == 0 ? 1 : 0) : scenario;
            assert msg.failed == (scenario != 0 && !cancelled) : scenario;
            if (scenario == 0) assert msg.media().file == original && msg.media().flags == 32;
        }
    }
    public static void main(String[] args) {
        VideoNoteDelivery test = new VideoNoteDelivery();
        test.cancelCapture(true);
        test.cancelCapture(false);
        for (boolean encrypted : new boolean[]{true, false}) {
            for (boolean streamed : new boolean[]{true, false}) {
                test.finalizeCapture(encrypted, streamed, 0);
                test.finalizeCapture(encrypted, streamed, 2048);
            }
        }
        test.failThumb();
        for (boolean secret : new boolean[]{false, true}) {
            test.failConversion(secret, false);
            test.failConversion(secret, true);
        }
        System.out.println("Video note cancellation and thumbnail delivery passed");
    }
}
'''
production = '\n'.join([
    method(CAMERA, 'private void didWriteData('),
    method(CAMERA, 'private void cancelRecordingUpload('),
    method(SENDER, 'private void putToDelayedMessages('),
    method(SENDER, 'private void failVideoPreparation('),
    method(SENDER, 'private static String videoThumbLocation('),
    method(SENDER, 'private boolean sendRoundVideoWithoutFailedThumb('),
    'private void failure(String location, boolean enc) {', SENDER[start:end], '}',
])
with TemporaryDirectory() as tmp:
    source = Path(tmp) / 'VideoNoteDelivery.java'
    source.write_text(harness.replace('PRODUCTION_METHODS', production), encoding='utf-8')
    run(['javac', '-encoding', 'UTF-8', '-d', tmp, source], check=True)
    run(['java', '-ea', '-cp', tmp, 'VideoNoteDelivery'], check=True)


# Use an actual file for the MP4 boundary checks. The Android codecs and the ISO metadata
# generator are fakes, while sample normalization, mdat writes and failure handling are real.
builder = (TELEGRAM / 'messenger/video/MP4Builder.java').read_text(encoding='utf-8')
writer = (TELEGRAM / 'utils/recorder/round/RoundVideoMp4Writer.java').read_text(encoding='utf-8')
mp4 = builder[builder.index('public class MP4Builder'):builder.index('protected FileTypeBox createFileTypeBox')]
mp4 += method(builder, 'private static class InterleaveChunkMdat')
mp4 += '''
    private FileTypeBox createFileTypeBox(boolean hevc) { return new FileTypeBox(); }
    private Box createMovieBox(Mp4Movie movie) {
        return output -> {
            if (breakMoov) throw new IOException("metadata failure");
            output.write(ByteBuffer.allocate(8));
        };
    }
}'''
mux = r'''
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;

public class VideoNoteMux {
    @interface NonNull {}
    @interface Nullable {}
    static class Container {}
    static class DataSource {}
    static class BoxParser {}
    static class IsoFile { static byte[] fourCCtoBytes(String text) { return text.getBytes(); } }
    static class IsoTypeWriter {
        static void writeUInt32(ByteBuffer b, long value) { b.putInt((int) value); }
        static void writeUInt64(ByteBuffer b, long value) { b.putLong(value); }
    }
    static boolean breakMoov, shortCopy;
    interface Box {
        void getBox(WritableByteChannel channel) throws IOException;
        default void parse(DataSource d, ByteBuffer b, long size, BoxParser p) {}
    }
    static class FileTypeBox implements Box {
        public void getBox(WritableByteChannel out) throws IOException { out.write(ByteBuffer.allocate(8)); }
    }
    static class AndroidUtilities {
        static boolean copyFile(File src, File dst) throws IOException {
            if (shortCopy) Files.write(dst.toPath(), new byte[] {1});
            else Files.copy(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        }
    }
    static class MediaCodec {
        static class BufferInfo {
            int offset, size, flags; long presentationTimeUs;
            void set(int start, int length, long ts, int bits) {
                offset = start; size = length; presentationTimeUs = ts; flags = bits;
            }
        }
    }
    static class MediaFormat { ByteBuffer getByteBuffer(String key) { return null; } }
    static class Sample { long getSize() { return 0; } }
    static class Track { List<Sample> getSamples() { return Collections.emptyList(); } }
    static class Mp4Movie {
        File file; List<Long> offsets = new ArrayList<>();
        void setCacheFile(File f) { file = f; }
        File getCacheFile() { return file; }
        void setSize(int w, int h) {}
        int addTrack(MediaFormat format, boolean audio) { return audio ? 1 : 0; }
        List<Track> getTracks() { return Collections.emptyList(); }
        long getLastFrameTimestamp(int track) { return 0; }
        void addSample(int track, long offset, MediaCodec.BufferInfo info) { offsets.add(offset); }
    }
    static class RoundVideoDiagnostics { void log(String text) {} void error(String text, Throwable t) {} }
    static MP4_BUILDER
    static ROUND_WRITER
    static class ChunkedChannel implements WritableByteChannel {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        boolean stalled;
        public boolean isOpen() { return true; }
        public void close() {}
        public int write(ByteBuffer b) {
            int count = stalled ? 0 : Math.min(3, b.remaining());
            for (int i = 0; i < count; i++) bytes.write(b.get());
            return count;
        }
    }
    interface Action { void run() throws Exception; }
    static IOException expectFailure(Action action) throws Exception {
        try { action.run(); throw new AssertionError("expected I/O failure"); }
        catch (IOException failure) { return failure; }
    }
    static MediaCodec.BufferInfo info(int offset, int size) {
        MediaCodec.BufferInfo i = new MediaCodec.BufferInfo(); i.set(offset, size, 0, 0); return i;
    }
    static final List<Long> available = new ArrayList<>();
    static RoundVideoMp4Writer open(File out, boolean audio) throws Exception {
        RoundVideoMp4Writer writer = new RoundVideoMp4Writer(out, 320, audio, true,
                new RoundVideoDiagnostics(), bytes -> available.add(bytes));
        writer.setTrackFormat(true, new MediaFormat());
        if (audio) writer.setTrackFormat(false, new MediaFormat());
        return writer;
    }
    static ByteBuffer frame() { return ByteBuffer.wrap(new byte[]{0, 0, 0, 1, 0x65, 7, 8, 9}); }
    public static void main(String[] args) throws Exception {
        ChunkedChannel channel = new ChunkedChannel();
        MP4Builder.writeFully(channel, frame());
        assert Arrays.equals(channel.bytes.toByteArray(), frame().array());
        channel.stalled = true;
        expectFailure(() -> MP4Builder.writeFully(channel, frame()));

        File output = new File(args[0], "out.mp4"), preview = new File(args[0], "preview.mp4");
        Mp4Movie movie = new Mp4Movie(); movie.setCacheFile(output);
        MP4Builder b = new MP4Builder().createMovie(movie, true, false);
        expectFailure(() -> b.writeSampleData(0, frame(), info(0, 3), true));
        expectFailure(() -> b.writeSampleData(0, frame(), info(Integer.MAX_VALUE, 8), false));
        assert b.fc.position() == 8 && movie.offsets.isEmpty();
        int n = 32768;
        ByteBuffer payload = ByteBuffer.allocate(n + 2);
        payload.put(6, (byte)11); payload.put(n + 1, (byte)99); payload.limit(2);
        assert b.writeSampleData(0, payload, info(2, n), true) == 24L + n;
        assert movie.offsets.equals(Arrays.asList(24L));
        byte[] published = Files.readAllBytes(output.toPath());
        ByteBuffer headers = ByteBuffer.wrap(published);
        assert headers.getInt(8) == 16 + n && headers.getInt(24) == n - 4;
        assert published[28] == 11 && published[published.length - 1] == 99;
        assert b.writeSampleData(1, frame(), info(1, 7), false) == 0;
        assert movie.offsets.get(1) == 40L + n;
        shortCopy = true; expectFailure(() -> b.finishMovie(preview)); shortCopy = false;
        b.finishMovie(preview); assert preview.length() == output.length() + 8 && b.fc.isOpen();
        b.finishMovie(); assert !b.fc.isOpen();
        assert Arrays.equals(published, Arrays.copyOf(Files.readAllBytes(output.toPath()), published.length));

        RoundVideoMp4Writer damaged = open(output, false);
        damaged.writeSample(true, frame(), info(0, 8), 0);
        damaged.builder.fc.close();
        IOException failure = expectFailure(() -> damaged.writeSample(true, frame(), info(0, 8), 0));
        assert damaged.builder.currentMp4Movie.offsets.size() == 1;
        assert expectFailure(damaged::finish) == failure;
        assert expectFailure(() -> damaged.createPreview(preview)) == failure;
        RoundVideoMp4Writer brokenMetadata = open(output, false);
        brokenMetadata.writeSample(true, frame(), info(0, 8), 0);
        breakMoov = true; expectFailure(brokenMetadata::finish); breakMoov = false;
        assert !brokenMetadata.builder.fc.isOpen();
        RoundVideoMp4Writer missingAudio = open(output, true);
        missingAudio.writeSample(true, frame(), info(0, 8), 0);
        expectFailure(missingAudio::finish); assert !missingAudio.builder.fc.isOpen();
        RoundVideoMp4Writer waiting = new RoundVideoMp4Writer(output, 320, true, true,
                new RoundVideoDiagnostics(), bytes -> available.add(bytes));
        for (int i = 0; i < RoundVideoMp4Writer.MAX_PENDING_SAMPLES; i++) {
            waiting.writeSample(true, frame(), info(0, 8), 0);
        }
        expectFailure(() -> waiting.writeSample(true, frame(), info(0, 8), 0));
        assert waiting.pendingSamples.isEmpty() && waiting.pendingBytes == 0;
        RoundVideoMp4Writer abandoned = open(output, true);
        abandoned.closeForReplacement(); assert !abandoned.builder.fc.isOpen() && available.isEmpty();
        RoundVideoMp4Writer ok = open(output, true);
        ok.writeSample(true, frame(), info(0, 8), 0);
        ok.writeSample(false, frame(), info(1, 7), 0);
        ok.finish(); ok.finish();
        assert available.equals(Arrays.asList(output.length())) && !ok.builder.fc.isOpen();
    }
}
'''
with TemporaryDirectory() as tmp:
    source = Path(tmp) / 'VideoNoteMux.java'
    source.write_text(mux.replace('MP4_BUILDER', mp4).replace('ROUND_WRITER',
                      method(writer, 'final class RoundVideoMp4Writer')), encoding='utf-8')
    run(['javac', '-encoding', 'UTF-8', '-d', tmp, source], check=True)
    run(['java', '-ea', '-cp', tmp, 'VideoNoteMux', tmp], check=True)
