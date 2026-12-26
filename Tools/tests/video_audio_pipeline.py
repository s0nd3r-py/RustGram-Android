"""Replay codec notifications, PCM trimming and failure cleanup with the production Java audio pipeline."""
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory

VIDEO = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java/org/telegram/messenger/video'


def nested(name):
    source = (VIDEO / (name + '.java')).read_text(encoding='utf-8')
    return source[source.index('public class '):].replace('public class ', 'public static class ', 1)


harness = r'''
import java.io.*;
import java.nio.*;
import java.util.*;

public class VideoAudio {
    static class MediaController { static final String AUDIO_MIME_TYPE = "audio/mp4a-latm"; }
    static class FileLog { static void e(Throwable e) { } }
    static class RustAudioStageBridge {
        static boolean available;
        static short[] previous;
        static int calls;
        static boolean isAvailable() { return available; }
        static int mixBlock(short[] samples, byte[] active, float[] volumes, int tracks, int frames, short[] out) {
            assert available && tracks == 2;
            if (calls == 1 || calls == 2) assert previous == samples && active[1] == 0;
            previous = samples;
            ++calls;
            return -1; // use Java on already consumed samples, without decoding twice
        }
    }
    static class MediaFormat {
        static final String KEY_BIT_RATE = "bitrate", KEY_MIME = "mime", KEY_DURATION = "duration",
                KEY_SAMPLE_RATE = "rate", KEY_CHANNEL_COUNT = "channels";
        static MediaFormat createAudioFormat(String mime, int sampleRate, int channels) { return new MediaFormat(); }
        void setInteger(String name, int value) { }
        String getString(String name) { return "audio/test"; }
        long getLong(String name) { throw new AssertionError("unknown duration"); }
        boolean containsKey(String name) { return !KEY_DURATION.equals(name); }
        int getInteger(String name) { return KEY_SAMPLE_RATE.equals(name) ? 1000 : 2; }
    }
    static class MediaExtractor {
        static final int SEEK_TO_PREVIOUS_SYNC = 0;
        static int releases;
        int position;
        void setDataSource(String source) throws IOException { if (source.equals("bad")) throw new IOException(); }
        MediaFormat getTrackFormat(int track) { return new MediaFormat(); }
        int getTrackCount() { return 1; }
        void selectTrack(int track) { assert track == 0; }
        void seekTo(long time, int mode) { position = 0; }
        long getSampleTime() { return position < 2 ? position * 4000L : -1; }
        int readSampleData(ByteBuffer buffer, int offset) { return 1; }
        boolean advance() { return ++position < 2; }
        void release() { ++releases; }
    }
    static class MediaCodec {
        static final int CONFIGURE_FLAG_ENCODE = 1, BUFFER_FLAG_CODEC_CONFIG = 2, BUFFER_FLAG_END_OF_STREAM = 4;
        static final int INFO_OUTPUT_FORMAT_CHANGED = -2;
        static class BufferInfo { int flags, size, offset; long presentationTimeUs; }
        static MediaCodec current;
        static boolean failConfigure;
        static MediaCodec createEncoderByType(String mime) { return current = new MediaCodec(); }
        static MediaCodec createDecoderByType(String mime) { return current = new MediaCodec(); }
        ByteBuffer input = ByteBuffer.allocate(8);
        List<Long> times = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>(), returned = new ArrayList<>();
        List<Short> samples = new ArrayList<>();
        ArrayDeque<int[]> events = new ArrayDeque<>();
        int releases, starts, stops, eos;
        void configure(MediaFormat format, Object surface, Object crypto, int flags) {
            if (failConfigure) throw new IllegalStateException();
        }
        void start() { ++starts; }
        void stop() { ++stops; }
        void flush() { }
        void release() { ++releases; }
        MediaFormat getOutputFormat() { return new MediaFormat(); }
        int dequeueInputBuffer(long us) { return 0; }
        ByteBuffer getInputBuffer(int slot) { return input; }
        void queueInputBuffer(int slot, int offset, int size, long time, int flags) {
            assert eos == 0;
            times.add(time);
            sizes.add(size);
            if (flags == BUFFER_FLAG_END_OF_STREAM) { assert size == 0; ++eos; }
            for (int i = 0; i + 1 < size; i += 2) samples.add(input.order(ByteOrder.nativeOrder()).getShort(i));
        }
        void event(int slot, int size, int time, int flags) { events.add(new int[]{slot, size, time, flags}); }
        int dequeueOutputBuffer(BufferInfo info, long timeout) {
            int[] next = events.remove();
            info.offset = 2; info.size = next[1]; info.presentationTimeUs = next[2]; info.flags = next[3];
            return next[0];
        }
        ByteBuffer getOutputBuffer(int slot) { assert slot >= 0; return ByteBuffer.allocateDirect(32); }
        void releaseOutputBuffer(int slot, boolean render) { assert slot >= 0; returned.add(slot); }
    }
    static class MediaCodecVideoConvertor {
        static class Muxer {
            int count;
            boolean fail;
            void writeSampleData(int track, ByteBuffer data, MediaCodec.BufferInfo info, boolean length) throws IOException {
                assert track == 1 && info.size == 6;
                if (fail) throw new IOException();
                ++count;
            }
        }
    }
    static class AudioInput {
        int remaining, releases;
        short sample;
        boolean failStart, failRelease;
        public void setLoopingEnabled(boolean enabled) { }
        public long getStartTimeUs() { return 0; }
        public long getEndTimeUs() { return 0; }
        public long getDurationUs() { return 0; }
        public int getBitrate() { return 0; }
        public int getChannelCount() { return 2; }
        public void setStartTimeUs(long time) { }
        public void setEndTimeUs(long time) { }
        AudioInput() { }
        AudioInput(int count, int value) { remaining = count; sample = (short) value; }
        public void start(int rate, int channels) { if (failStart) throw new IllegalStateException(); }
        public int getSampleRate() { return 44100; }
        public boolean hasRemaining() { return remaining > 0; }
        public short getNext() { assert remaining-- > 0; return sample; }
        public float getVolume() { return 1; }
        public void release() { ++releases; if (failRelease) throw new IllegalStateException(); }
    }
    static class AudioBufferConverter {
        ShortBuffer convert(ShortBuffer data, int rate, int channels, int outRate, int outChannels) {
            throw new IllegalArgumentException("test-only conversion error");
        }
    }
    PRODUCTION

    static void encode(boolean bridge) throws Exception {
        RustAudioStageBridge.available = bridge;
        RustAudioStageBridge.calls = 0;
        AudioInput main = new AudioInput(40, 3000), extra = new AudioInput(4, 1000);
        AudioRecoder encoder = new AudioRecoder(new ArrayList<>(Arrays.asList(main, extra)), 140);
        MediaCodec codec = MediaCodec.current;
        codec.event(-3, 0, 0, 0); // output buffers changed
        codec.event(-2, 0, 0, 0); // output format changed
        codec.event(-1, 0, 0, 0); // try again later
        codec.event(1, 6, 0, 0);
        codec.event(2, 6, 0, 6); // config and EOS together
        MediaCodecVideoConvertor.Muxer muxer = new MediaCodecVideoConvertor.Muxer();
        for (int step = 0; step < 4; ++step) assert !encoder.step(muxer, 1);
        assert encoder.step(muxer, 1) && encoder.step(muxer, 1);
        assert codec.times.equals(Arrays.asList(0L, 45L, 90L, 136L, 158L));
        assert codec.sizes.equals(Arrays.asList(8, 8, 8, 4, 0));
        assert codec.samples.size() == 14 && main.remaining == 26 && extra.remaining == 0;
        for (int i = 0; i < 14; i++) assert codec.samples.get(i) == (i < 4 ? 2000 : 1500);
        assert codec.returned.equals(Arrays.asList(1, 2)) && codec.eos == 1 && muxer.count == 1;
        assert RustAudioStageBridge.calls == (bridge ? 4 : 0);
        main.failRelease = true;
        encoder.release(); encoder.release();
        assert codec.releases == 1 && main.releases == 1 && extra.releases == 1;
    }

    static void cleanup() throws Exception {
        for (boolean failConfigure : new boolean[]{true, false}) {
            MediaCodec.failConfigure = failConfigure;
            AudioInput first = new AudioInput(), second = new AudioInput();
            second.failStart = true;
            try {
                new AudioRecoder(new ArrayList<>(Arrays.asList(first, second)), 1000);
                throw new AssertionError("missing start failure");
            } catch (IllegalStateException expected) {
                assert first.releases == 1 && second.releases == 1 && MediaCodec.current.releases == 1;
            }
        }
        AudioRecoder encoder = new AudioRecoder(new ArrayList<>(Arrays.asList(new AudioInput())), 0);
        MediaCodec codec = MediaCodec.current;
        codec.event(7, 6, 0, 4);
        MediaCodecVideoConvertor.Muxer muxer = new MediaCodecVideoConvertor.Muxer();
        muxer.fail = true;
        try { encoder.step(muxer, 1); throw new AssertionError("missing mux failure"); }
        catch (IOException expected) { assert codec.returned.equals(Arrays.asList(7)); }
        encoder.release();

        int before = MediaExtractor.releases;
        try { new AudioDecoder("bad"); throw new AssertionError("missing source error"); }
        catch (IOException expected) { assert MediaExtractor.releases == before + 1; }
        MediaCodec.failConfigure = true;
        try { new AudioDecoder("audio"); throw new AssertionError("missing configuration error"); }
        catch (IllegalStateException expected) {
            assert MediaExtractor.releases == before + 2 && MediaCodec.current.releases == 1;
        }
        MediaCodec.failConfigure = false;
        GeneralAudioInput input = new GeneralAudioInput("audio");
        input.start(44100, 2);
        codec = MediaCodec.current;
        codec.event(13, 16, 0, 4);
        try { input.getNext(); throw new AssertionError("missing conversion error"); }
        catch (IllegalArgumentException expected) { assert codec.returned.equals(Arrays.asList(13)); }
        input.release(); input.release();
        assert MediaExtractor.releases == before + 3 && codec.releases == 1;
    }

    static void decode() throws Exception {
        AudioDecoder decoder = new AudioDecoder("audio");
        assert decoder.getDurationUs() == -1;
        decoder.setStartTimeUs(5100);
        decoder.setEndTimeUs(7600);
        decoder.start();
        MediaCodec codec = MediaCodec.current;
        codec.event(-2, 0, 0, 0);
        codec.event(0, 0, 0, 0);
        codec.event(1, 16, 0, 0); // fully before start
        codec.event(2, 16, 4000, 2); // config
        codec.event(3, 16, 4000, 4); // last audio data, trimmed on a stereo frame boundary
        AudioDecoder.DecodedBufferData frame = decoder.decode();
        assert codec.returned.equals(Arrays.asList(0, 1, 2));
        assert frame.index == 3 && frame.offset == 10 && frame.size == 8 && frame.presentationTimeUs == 6000;
        assert frame.byteBuffer.position() == 10 && frame.byteBuffer.remaining() == 8;
        decoder.releaseOutputBuffer(frame.index);
        assert decoder.decode().index == -1 && codec.eos == 1;
        decoder.stop(); decoder.release(); decoder.release();
        assert codec.stops == 1 && codec.releases == 1;

        decoder = new AudioDecoder("audio");
        decoder.setLoopingEnabled(true);
        decoder.start();
        codec = MediaCodec.current;
        codec.event(4, 0, 0, 4);
        assert decoder.decode().index == -1 && codec.returned.equals(Arrays.asList(4));
        decoder.release();
    }
    public static void main(String[] args) throws Exception {
        encode(false); encode(true); cleanup(); decode();
    }
}
'''

production = '\n'.join(nested(name) for name in (
    'AudioRecoder', 'AudioDecoder', 'AudioConversions', 'audio_input/GeneralAudioInput'))
with TemporaryDirectory() as tmp:
    source = Path(tmp) / 'VideoAudio.java'
    source.write_text(harness.replace('PRODUCTION', production), encoding='utf-8')
    run(['javac', '-encoding', 'UTF-8', '-d', tmp, source], check=True, timeout=60)
    run(['java', '-ea', '-cp', tmp, 'VideoAudio'], check=True, timeout=20)
