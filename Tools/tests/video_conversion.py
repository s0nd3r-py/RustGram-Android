"""Exercise the conversion feeder, muxer, retry gate and queue using deterministic JVM fakes."""
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory

MESSENGER = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java/org/telegram/messenger'
CONVERTER = (MESSENGER / 'video/MediaCodecVideoConvertor.java').read_text(encoding='utf-8')
CONTROLLER = (MESSENGER / 'MediaController.java').read_text(encoding='utf-8')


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


def constant(name):
    start = CONVERTER.index('private static final int ' + name + ' =')
    return CONVERTER[start:CONVERTER.index(';', start) + 1]


assert 'endPresentationTime = muxer.finishMovie(!error, info);' in CONVERTER
assert 'finalizationFailed = error = true;' in CONVERTER
assert 'if (error && canRetryConversion(muxer, finalizationFailed, triesCount, callback))' in CONVERTER
assert 'return convertMessage.isCanceled();' in CONTROLLER

harness = r'''
import java.io.*;
import java.nio.*;
import java.util.*;

public class VideoConversion {
    static class Build { static class VERSION { static int SDK_INT = 34; } }
    static class MediaFormat { }
    static class MediaCodec {
        static final int BUFFER_FLAG_END_OF_STREAM = 4;
        static class BufferInfo {
            int offset, size, flags;
            long presentationTimeUs;
            void set(int offset, int size, long time, int flags) {
                this.offset = offset; this.size = size; this.presentationTimeUs = time; this.flags = flags;
            }
        }
        int slots, eos, frames;
        int dequeueInputBuffer(long timeoutUs) { return ++slots == 2 ? -1 : 0; }
        ByteBuffer getInputBuffer(int slot) { return ByteBuffer.allocateDirect(16); }
        void queueInputBuffer(int slot, int offset, int size, long time, int flags) {
            assert slot == 0 && eos == 0;
            if (flags == BUFFER_FLAG_END_OF_STREAM) { assert size == 0; ++eos; }
            else { assert time == 12 && size == 4; ++frames; }
        }
    }
    static class MediaExtractor {
        int position, eofReads;
        long size = 4;
        int getSampleTrackIndex() { return position == 1 ? 1 : 0; }
        long getSampleTime() { return position == 0 ? 8 : 12; }
        int getSampleFlags() { return position == 0 ? 17 : 33; }
        long getSampleSize() { return size; }
        int readSampleData(ByteBuffer buffer, int offset) {
            if (position == 2) { ++eofReads; return -1; }
            buffer.putInt(0, 7);
            return 4;
        }
        boolean advance() { return ++position < 2; }
    }
    static class MP4Builder {
        Muxer owner;
        int tracks, writes, flags, commits, closes;
        boolean fail;
        long time;
        int addTrack(MediaFormat format, boolean audio) {
            assert Thread.holdsLock(owner);
            return tracks++;
        }
        long writeSampleData(int track, ByteBuffer data, MediaCodec.BufferInfo info, boolean writeLength) {
            assert Thread.holdsLock(owner) && track < tracks;
            flags = info.flags; time = info.presentationTimeUs;
            return 100L * ++writes;
        }
        void finishMovie() throws IOException {
            ++commits;
            if (fail) throw new IOException("test-only trailer failure");
        }
        long getLastFrameTimestamp(int track) { assert track == 1; return 43; }
        void close() { ++closes; }
    }
    static class MediaMuxer {
        int starts, releases;
        int addTrack(MediaFormat format) { return 0; }
        void start() { ++starts; }
        void writeSampleData(int track, ByteBuffer data, MediaCodec.BufferInfo info) { assert starts == 1; }
        void stop() { throw new IllegalStateException("test-only stop failure"); }
        void release() { ++releases; }
    }
    static class Listener implements MediaController.VideoConvertorListener {
        boolean canceled, fail;
        long bytes;
        float progress;
        public boolean checkConversionCanceled() { return canceled; }
        public void didWriteData(long size, float value) {
            assert size > bytes && value >= progress && value <= 1;
            bytes = size; progress = value;
            if (fail) throw new IllegalStateException("test-only listener failure");
        }
    }
    private Listener callback = new Listener();
    CONVERTER_CODE

    void feed(boolean threaded) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = new MediaCodec();
        MP4Builder builder = new MP4Builder();
        Muxer muxer = builder.owner = new Muxer(builder);
        int audio = muxer.addTrack(null, true);
        DecoderFeeder feeder = new DecoderFeeder(extractor, codec, 1, 0, muxer, audio, 0, -1, 16,
                allocateSampleBuffer(0));
        if (threaded) {
            feeder.setDaemon(true);
            feeder.start();
            feeder.join(3000);
            assert !feeder.isAlive();
            feeder.checkError();
        } else {
            assert feeder.feed(0);
            assert feeder.feed(0);
            assert !feeder.feed(0) && !feeder.stopFeeding && codec.eos == 0;
            assert !feeder.feed(0) && feeder.stopFeeding;
        }
        assert !feeder.feed(0) && codec.frames == 1 && codec.eos == 1 && extractor.eofReads == 1;
        assert builder.flags == 17 && builder.time == 8 && builder.writes == 1;
        assert callback.bytes == 100 && callback.progress == .5f;
        assert !canRetryConversion(muxer, false, 0, callback);
        try { muxer.finishMovie(true, null); throw new AssertionError("audio-only video"); }
        catch (IOException expected) { assert builder.closes == 1 && builder.commits == 0; }
    }

    void finish() throws Exception {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        info.set(0, 4, 8, 0);
        MP4Builder builder = new MP4Builder();
        Muxer muxer = builder.owner = new Muxer(builder);
        assert canRetryConversion(muxer, false, 1, callback);
        assert !canRetryConversion(muxer, true, 1, callback);
        assert !canRetryConversion(muxer, false, 3, callback);
        callback.canceled = true;
        assert !canRetryConversion(muxer, false, 1, callback);
        callback.canceled = false;
        int audio = muxer.addTrack(null, true), video = muxer.addTrack(null, false);
        muxer.writeAndNotify(video, null, info, true, callback, 0, 16);
        info.presentationTimeUs = 2;
        muxer.writeAndNotify(audio, null, info, false, callback, 0, 16);
        assert callback.bytes == 200 && callback.progress == .5f;
        assert muxer.finishMovie(true, info) == 43 && builder.commits == 1;

        builder = new MP4Builder();
        muxer = builder.owner = new Muxer(builder);
        callback = new Listener();
        callback.fail = true;
        try {
            muxer.writeAndNotify(muxer.addTrack(null, false), null, info, true, callback, 0, 16);
            throw new AssertionError("listener error lost");
        } catch (IllegalStateException expected) { assert !canRetryConversion(muxer, false, 0, callback); }
        assert muxer.finishMovie(false, info) == 0 && builder.closes == 1 && builder.commits == 0;

        builder = new MP4Builder();
        builder.fail = true;
        muxer = builder.owner = new Muxer(builder);
        muxer.writeSampleData(muxer.addTrack(null, false), null, info, true);
        try { muxer.finishMovie(true, info); throw new AssertionError("trailer error lost"); }
        catch (IOException expected) { assert builder.commits == 1; }

        MediaMuxer platform = new MediaMuxer();
        muxer = new Muxer(platform);
        muxer.writeSampleData(muxer.addTrack(null, false), null, info, true);
        try { muxer.finishMovie(true, info); throw new AssertionError("stop error lost"); }
        catch (IllegalStateException expected) { assert platform.releases == 1; }
    }

    static void samples() throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        assert allocateSampleBuffer(Integer.MAX_VALUE).capacity() <= 1024 * 1024;
        ByteBuffer buffer = ByteBuffer.allocateDirect(24);
        buffer.putInt(1).putShort((short) 5).putInt(1).put((byte) 9).putInt(1);
        replaceNalStartCodes(buffer, 11);
        assert buffer.getInt(0) == 2 && buffer.getInt(6) == 1 && buffer.getInt(11) == 1;
        replaceNalStartCodes(buffer, 11);
        assert buffer.getInt(0) == 2;
        buffer.limit(16);
        assert prepareSampleBuffer(extractor, buffer).remaining() == 24;
        extractor.size = 50;
        assert prepareSampleBuffer(extractor, buffer).capacity() >= 50;
        extractor.size = Long.MAX_VALUE;
        try { prepareSampleBuffer(extractor, buffer); throw new AssertionError("sample too large"); }
        catch (IOException expected) { }
    }

    static class MediaController {
        static class VideoEditedInfo { volatile boolean canceled; }
        static class MessageObject { int currentAccount = 2; MessageObject messageOwner = this; String attachPath; }
        static class MediaCodecVideoConvertor { long getLastFrameTimestamp() { return 99; } }
        static class AndroidUtilities {
            static final ArrayDeque<Runnable> pending = new ArrayDeque<>();
            static void runOnUIThread(Runnable callback) { pending.add(callback); }
            static void flush() { while (!pending.isEmpty()) pending.remove().run(); }
        }
        static class NotificationCenter {
            static final int filePreparingFailed = 1, filePreparingStarted = 2, fileNewChunkAvailable = 3;
            static final NotificationCenter center = new NotificationCenter();
            List<Integer> events = new ArrayList<>();
            long size;
            static NotificationCenter getInstance(int account) { assert account == 2; return center; }
            void postNotificationName(int id, Object... args) {
                events.add(id);
                if (id == fileNewChunkAvailable) size = (Long) args[3];
            }
        }
        static class FileLog { static void e(Throwable error) { } }
        static class VideoEncodingService { static void onConversionFinished(VideoConvertMessage message) { } }
        final ArrayList<VideoConvertMessage> videoConvertQueue = new ArrayList<>();
        final ArrayList<VideoConvertMessage> foregroundConvertingMessages = new ArrayList<>();
        int next;
        boolean fail;
        void checkForegroundConvertMessage(boolean failed) { }
        void startVideoConvertFromQueue() { ++next; }
        boolean convertVideo(VideoConvertMessage message, MediaCodecVideoConvertor converter) throws IOException {
            if (fail) throw new IOException("test-only codec failure");
            return false;
        }
        CONTROLLER_CODE

        VideoConvertMessage enqueue(File output) {
            MessageObject object = new MessageObject();
            object.attachPath = output.toString();
            VideoConvertMessage job = new VideoConvertMessage(object, new VideoEditedInfo(), true, true);
            videoConvertQueue.add(job);
            foregroundConvertingMessages.add(job);
            return job;
        }
        void queue(File output) throws Exception {
            NotificationCenter center = NotificationCenter.center;
            VideoConvertMessage empty = enqueue(output), rejected = enqueue(output);
            runVideoConversion(empty);
            AndroidUtilities.flush();
            assert videoConvertQueue.get(0) == rejected && next == 1 && center.events.equals(Arrays.asList(1));
            try (OutputStream writer = new FileOutputStream(output)) { writer.write(new byte[16]); }
            fail = true;
            runVideoConversion(rejected);
            AndroidUtilities.flush();
            assert next == 2 && center.events.equals(Arrays.asList(1, 1));
            fail = false;
            VideoConvertMessage canceled = enqueue(output);
            didWriteData(canceled, false, 0, 4, false, .25f);
            runVideoConversion(canceled);
            canceled.cancel();
            canceled.videoEditedInfo.canceled = false; // e.g. the same edit info was already reused
            AndroidUtilities.flush();
            assert next == 3 && center.events.equals(Arrays.asList(1, 1, 1));
            VideoConvertMessage success = enqueue(output);
            runVideoConversion(canceled); // stale terminal callback
            didWriteData(success, false, 0, 0, false, .2f); // progress only, unsafe to upload
            AndroidUtilities.flush();
            assert !success.preparingStarted && center.events.equals(Arrays.asList(1, 1, 1, 3));
            didWriteData(success, false, 0, 8, false, .5f);
            runVideoConversion(success);
            try (OutputStream writer = new FileOutputStream(output)) { writer.write(1); }
            AndroidUtilities.flush();
            assert next == 4 && center.events.equals(Arrays.asList(1, 1, 1, 3, 2, 3, 3));
            assert center.size == 16 && videoConvertQueue.isEmpty() && foregroundConvertingMessages.isEmpty();
        }
    }
    public static void main(String[] args) throws Exception {
        new VideoConversion().feed(false);
        new VideoConversion().feed(true);
        new VideoConversion().finish();
        samples();
        new MediaController().queue(new File(args[0], "clip.mp4"));
    }
}
'''

converter_code = '\n'.join([
    constant('MEDIACODEC_TIMEOUT_DEFAULT'), constant('MAX_SAMPLE_SIZE'),
    *[method(CONVERTER, signature) for signature in (
        'private static boolean canRetryConversion(', 'private static ByteBuffer allocateSampleBuffer(',
        'private static ByteBuffer prepareSampleBuffer(', 'private class DecoderFeeder extends Thread',
        'public static class Muxer', 'private static void replaceNalStartCodes(')],
])
controller_code = '\n'.join(method(CONTROLLER, signature) for signature in (
    'public interface VideoConvertorListener', 'public static class VideoConvertMessage',
    'private void didWriteData(VideoConvertMessage', 'private void runVideoConversion('))
with TemporaryDirectory() as tmp:
    source = Path(tmp) / 'VideoConversion.java'
    source.write_text(harness.replace('CONVERTER_CODE', converter_code).replace('CONTROLLER_CODE', controller_code),
                      encoding='utf-8')
    run(['javac', '-encoding', 'UTF-8', '-d', tmp, source], check=True, timeout=60)
    run(['java', '-ea', '-cp', tmp, 'VideoConversion', tmp], check=True, timeout=20)
