package org.telegram.messenger.video;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import org.telegram.messenger.FileLog;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class AudioDecoder {
    private static final int TIMEOUT_USEC = 2500;
    private static final long STALL_NANOS = 30_000_000_000L;
    private final MediaExtractor extractor;
    private final MediaCodec.BufferInfo outputInfo = new MediaCodec.BufferInfo();
    private MediaCodec decoder;
    private MediaFormat inputFormat;
    private MediaFormat outputFormat;
    private boolean started;
    private boolean released;
    private boolean emittedAudio;
    private int trackIndex;
    private long durationUs = -1;

    private long startTimeUs;
    private long endTimeUs;
    private boolean loopingEnabled;

    private boolean allInputExtracted;
    private boolean decodingDone;
    private int audioIndex = -1;

    public AudioDecoder(String sourcePath) throws IOException {
        this(sourcePath, -1);
    }

    public AudioDecoder(String sourcePath, int audioIndex) throws IOException {
        extractor = new MediaExtractor();
        boolean ready = false;
        try {
            this.audioIndex = audioIndex;
            extractor.setDataSource(sourcePath);
            selectTrack();
            inputFormat = extractor.getTrackFormat(trackIndex);
            decoder = MediaCodec.createDecoderByType(inputFormat.getString(MediaFormat.KEY_MIME));
            decoder.configure(inputFormat, null, null, 0);
            if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                durationUs = inputFormat.getLong(MediaFormat.KEY_DURATION);
            }
            endTimeUs = durationUs;
            ready = true;
        } finally {
            if (!ready) release();
        }
    }

    private void selectTrack() {
        trackIndex = audioIndex;
        if (trackIndex == -1) {
            int numTracks = extractor.getTrackCount();
            for (int i = 0; i < numTracks; i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    trackIndex = i;
                    break;
                }
            }
        }
        if (trackIndex < 0) {
            throw new RuntimeException("No audio track found in source");
        }
        extractor.selectTrack(trackIndex);
    }

    public MediaFormat getMediaFormat() {
        return outputFormat != null ? outputFormat : inputFormat;
    }

    public MediaFormat getInputMediaFormat() {
        return inputFormat;
    }

    public MediaFormat getOutputMediaFormat() {
        return outputFormat;
    }

    public long getDurationUs() {
        return durationUs;
    }

    private int getFormatValue(String key) {
        if (outputFormat != null && outputFormat.containsKey(key)) return outputFormat.getInteger(key);
        return inputFormat.containsKey(key) ? inputFormat.getInteger(key) : -1;
    }

    public int getSampleRate() {
        return getFormatValue(MediaFormat.KEY_SAMPLE_RATE);
    }

    public int getBitrateRate() {
        return getFormatValue(MediaFormat.KEY_BIT_RATE);
    }

    public int getChannelCount() {
        return getFormatValue(MediaFormat.KEY_CHANNEL_COUNT);
    }

    public long getStartTimeUs() {
        return startTimeUs;
    }

    public long getEndTimeUs() {
        return endTimeUs;
    }

    public boolean isLoopingEnabled() {
        return loopingEnabled;
    }

    public boolean isDecodingDone() {
        return decodingDone;
    }

    private long clampTime(long timeUs) {
        return Math.max(0, durationUs < 0 ? timeUs : Math.min(durationUs, timeUs));
    }

    public void setStartTimeUs(long startTimeUs) {
        this.startTimeUs = clampTime(startTimeUs);
    }

    public void setEndTimeUs(long endTimeUs) {
        this.endTimeUs = clampTime(endTimeUs);
    }

    public void setLoopingEnabled(boolean loopingEnabled) {
        this.loopingEnabled = loopingEnabled;
    }

    public void start() {
        if (endTimeUs >= 0 && startTimeUs > endTimeUs) {
            throw new IllegalArgumentException("Audio start exceeds end");
        }
        extractor.seekTo(startTimeUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        decoder.start();
        started = true;
        allInputExtracted = decodingDone = emittedAudio = false;
        outputFormat = null;
    }

    private void feed() {
        int slot = decoder.dequeueInputBuffer(0);
        if (slot < 0) return;
        long timeUs = extractor.getSampleTime();
        if (timeUs >= 0 && (endTimeUs < 0 || timeUs < endTimeUs)) {
            ByteBuffer input = decoder.getInputBuffer(slot);
            if (input == null) throw new IllegalStateException("Missing audio decoder input");
            input.clear();
            int size = extractor.readSampleData(input, 0);
            if (size >= 0) {
                decoder.queueInputBuffer(slot, 0, size, timeUs, 0);
                extractor.advance();
                return;
            }
        }
        decoder.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        allInputExtracted = true;
    }

    private static int frameOffset(long deltaUs, int rate, int frames) {
        return (int) Math.min(frames, Math.ceil(Math.max(0L, deltaUs) * (double) rate / 1_000_000));
    }

    private boolean trimOutput(int slot, DecodedBufferData data) {
        if (outputInfo.size <= 0 || (outputInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) return false;
        int rate = getSampleRate();
        int channels = getChannelCount();
        if (rate <= 0 || channels <= 0 || channels > 32) throw new IllegalStateException("Invalid decoded audio format");
        int frameSize = channels * 2;
        int frames = outputInfo.size / frameSize;
        long timeUs = outputInfo.presentationTimeUs;
        // Clip whole interleaved PCM frames. Seeking can return several entire
        // preroll packets, all of which must be returned to the codec immediately.
        int first = frameOffset(startTimeUs - timeUs, rate, frames);
        int last = endTimeUs < 0 ? frames : frameOffset(endTimeUs - timeUs, rate, frames);
        if (last <= first) return false;
        ByteBuffer bytes = decoder.getOutputBuffer(slot);
        if (bytes == null) throw new IllegalStateException("Missing audio decoder output");
        int offset = outputInfo.offset + first * frameSize;
        int size = (last - first) * frameSize;
        bytes.limit(offset + size);
        bytes.position(offset);
        data.byteBuffer = bytes.order(ByteOrder.nativeOrder());
        data.index = slot;
        data.offset = offset;
        data.size = size;
        data.presentationTimeUs = timeUs + first * 1_000_000L / rate;
        data.flags = outputInfo.flags;
        return true;
    }

    public DecodedBufferData decode() {
        DecodedBufferData data = new DecodedBufferData();
        long began = System.nanoTime();
        while (started) {
            if (decodingDone) {
                // Drain the last output before looping. Never spin on an empty clip.
                if (!loopingEnabled || !emittedAudio) break;
                decoder.flush();
                extractor.seekTo(startTimeUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                allInputExtracted = decodingDone = emittedAudio = false;
            }
            if (System.nanoTime() - began > STALL_NANOS) throw new IllegalStateException("Audio decoder stalled");
            if (!allInputExtracted) feed();
            int slot = decoder.dequeueOutputBuffer(outputInfo, TIMEOUT_USEC);
            if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) outputFormat = decoder.getOutputFormat();
            if (slot < 0) continue;
            boolean handedOff = false;
            try {
                decodingDone = (outputInfo.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                if (trimOutput(slot, data)) {
                    emittedAudio = handedOff = true;
                    break;
                }
            } finally {
                if (!handedOff) releaseOutputBuffer(slot);
            }
        }
        return data;
    }

    /**
     * @param index last decoded output buffer's index
     *              <p>
     *              This method must be called each time after decoding and and using the ByteBuffer sample
     */
    public void releaseOutputBuffer(int index) {
        decoder.releaseOutputBuffer(index, false);
    }

    public void stop() {
        if (!started) return;
        started = false;
        decodingDone = true;
        decoder.stop();
    }

    public void release() {
        if (released) return;
        released = true;
        started = false;
        decodingDone = true;
        try {
            if (decoder != null) decoder.release();
        } catch (Exception e) {
            FileLog.e(e);
        } finally {
            extractor.release();
        }
    }

    public static class DecodedBufferData {
        public ByteBuffer byteBuffer = null;
        public int index = -1;
        public int size = 0;
        public long presentationTimeUs = 0;
        public int flags = 0;
        public int offset = 0;
    }
}
