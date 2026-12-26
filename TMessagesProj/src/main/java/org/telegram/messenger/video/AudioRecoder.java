package org.telegram.messenger.video;

import android.media.MediaCodec;
import android.media.MediaFormat;

import org.telegram.messenger.FileLog;
import org.telegram.messenger.MediaController;
import me.s0nd3r.rustgram.core.RustAudioStageBridge;
import org.telegram.messenger.video.audio_input.AudioInput;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.Arrays;

public class AudioRecoder {

    private static final int BYTES_PER_SHORT = 2;
    private static final int TIMEOUT_USEC = 2500;
    private static final long STALL_NANOS = 30_000_000_000L;
    private static final int DEFAULT_SAMPLE_RATE = 44100;
    private static final int DEFAULT_BIT_RATE = 128000;
    private static final int CHANNEL_COUNT = 2;
    private final MediaCodec.BufferInfo encoderOutputBufferInfo = new MediaCodec.BufferInfo();
    private MediaCodec encoder;
    private boolean encoderInputDone;
    private boolean encoderDone;
    private boolean released;
    private long lastProgressNs;
    private int sampleRate = DEFAULT_SAMPLE_RATE;
    public final MediaFormat format;
    private final AudioInput mainInput;
    private final ArrayList<AudioInput> audioInputs;
    private final long frameLimit;
    private long queuedFrames;
    private MixBuffers mixBuffers;

    public AudioRecoder(ArrayList<AudioInput> audioInputs, long totalDurationUs) throws IOException {
        this.audioInputs = audioInputs;
        boolean ready = false;
        try {
            mainInput = audioInputs.get(0);
            for (AudioInput input : audioInputs) {
                sampleRate = Math.max(sampleRate, input.getSampleRate());
            }
            frameLimit = totalDurationUs < 0 ? Long.MAX_VALUE : (long) Math.ceil(totalDurationUs * (double) sampleRate / 1_000_000);
            encoder = MediaCodec.createEncoderByType(MediaController.AUDIO_MIME_TYPE);
            format = MediaFormat.createAudioFormat(MediaController.AUDIO_MIME_TYPE, sampleRate, CHANNEL_COUNT);
            format.setInteger(MediaFormat.KEY_BIT_RATE, DEFAULT_BIT_RATE);
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            encoder.start();
            for (AudioInput input : audioInputs) {
                input.start(sampleRate, CHANNEL_COUNT);
            }
            lastProgressNs = System.nanoTime();
            ready = true;
        } finally {
            if (!ready) release();
        }
    }

    public void release() {
        if (released) return;
        released = true;
        mixBuffers = null;
        if (encoder != null) {
            try {
                encoder.release();
            } catch (Exception e) {
                FileLog.e(e);
            }
        }
        for (AudioInput input : audioInputs) {
            try {
                input.release();
            } catch (Exception e) {
                FileLog.e(e);
            }
        }
    }

    public boolean step(MediaCodecVideoConvertor.Muxer muxer, int audioTrackIndex) throws Exception {
        if (encoderDone) return true;
        if (!encoderInputDone) {
            int slot = encoder.dequeueInputBuffer(0);
            if (slot >= 0) {
                // Derive each timestamp from the absolute frame count. Rounding each
                // buffer's duration separately introduces drift on long recordings.
                long timeUs = queuedFrames * 1_000_000L / sampleRate;
                int frames = 0;
                if (queuedFrames < frameLimit && mainInput.hasRemaining()) {
                    ByteBuffer bytes = encoder.getInputBuffer(slot);
                    if (bytes == null) throw new IOException("Missing audio encoder input");
                    bytes.clear();
                    ShortBuffer pcm = bytes.order(ByteOrder.nativeOrder()).asShortBuffer();
                    int capacity = (int) Math.min(frameLimit - queuedFrames, pcm.remaining() / CHANNEL_COUNT);
                    if (capacity <= 0) throw new IOException("Audio encoder cannot hold a frame");
                    pcm.limit(capacity * CHANNEL_COUNT);
                    mix(pcm);
                    frames = pcm.position() / CHANNEL_COUNT;
                }
                encoderInputDone = frames == 0;
                encoder.queueInputBuffer(slot, 0, frames * CHANNEL_COUNT * BYTES_PER_SHORT, timeUs,
                        encoderInputDone ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                queuedFrames += frames;
                lastProgressNs = System.nanoTime();
            }
        }

        int slot = encoder.dequeueOutputBuffer(encoderOutputBufferInfo, TIMEOUT_USEC);
        if (slot < 0) {
            // Format/buffer changes are notifications, never output indices.
            if (System.nanoTime() - lastProgressNs > STALL_NANOS) throw new IOException("Audio encoder stalled");
            return false;
        }
        try {
            int flags = encoderOutputBufferInfo.flags;
            if (encoderOutputBufferInfo.size > 0 && (flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                ByteBuffer data = encoder.getOutputBuffer(slot);
                if (data == null) throw new IOException("Missing audio encoder output");
                muxer.writeSampleData(audioTrackIndex, data, encoderOutputBufferInfo, false);
            }
            encoderDone = (flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            lastProgressNs = System.nanoTime();
            return encoderDone;
        } finally {
            encoder.releaseOutputBuffer(slot, false);
        }
    }

    private static final class MixBuffers {
        final short[] samples;
        final byte[] active;
        final float[] volumes;
        final short[] output;

        MixBuffers(int size, int tracks) {
            int count = Math.multiplyExact(size, tracks);
            samples = new short[count];
            active = new byte[count];
            volumes = new float[count];
            output = new short[size];
        }
    }

    private void mix(ShortBuffer inputBuffer) {
        final int size = inputBuffer.remaining();
        final int tracks = audioInputs.size();
        if (size == 0 || tracks == 0) {
            return;
        }

        if (!RustAudioStageBridge.isAvailable()) {
            mixJava(inputBuffer);
            return;
        }

        // Reuse the snapshots across encoder buffers. Reset availability, including
        // the tail after a short input, before consuming any more decoder samples.
        try {
            if (mixBuffers == null || mixBuffers.output.length != size) {
                mixBuffers = new MixBuffers(size, tracks);
            } else {
                Arrays.fill(mixBuffers.active, (byte) 0);
            }
        } catch (ArithmeticException | OutOfMemoryError e) {
            mixJava(inputBuffer);
            return;
        }
        final short[] samples = mixBuffers.samples;
        final byte[] active = mixBuffers.active;
        final float[] volumes = mixBuffers.volumes;
        final short[] output = mixBuffers.output;

        for (int i = 0; i < size; i++) {
            if (!mainInput.hasRemaining()) break;
            final int row = i * tracks;
            for (int j = 0; j < tracks; j++) {
                if (!mainInput.hasRemaining()) break;
                AudioInput input = audioInputs.get(j);
                if (input.hasRemaining()) {
                    final int index = row + j;
                    samples[index] = input.getNext();
                    volumes[index] = input.getVolume();
                    active[index] = 1;
                }
            }
        }

        int mixedSize = RustAudioStageBridge.mixBlock(samples, active, volumes, tracks, size, output);
        if (mixedSize < 0 || mixedSize > size) {
            mixedSize = mixSnapshots(samples, active, volumes, tracks, size, output);
        }
        inputBuffer.put(output, 0, mixedSize);
    }

    private int mixSnapshots(short[] samples, byte[] active, float[] volumes,
                             int tracks, int frames, short[] output) {
        int written = 0;
        for (int i = 0; i < frames; i++) {
            int row = i * tracks;
            if (active[row] == 0) break;
            boolean put = false;
            short result = 0;
            for (int j = 0; j < tracks; j++) {
                int index = row + j;
                if (active[index] != 0) {
                    short value = (short) (samples[index] * volumes[index]);
                    result += value / tracks;
                    put = true;
                }
            }
            if (put) output[written++] = result;
        }
        return written;
    }

    private void mixJava(ShortBuffer inputBuffer) {
        final int size = inputBuffer.remaining();
        for (int i = 0; i < size; i++) {
            if (!mainInput.hasRemaining()) break;
            boolean put = false;
            short result = 0;
            for (int j = 0; j < audioInputs.size(); j++) {
                if (!mainInput.hasRemaining()) break;
                AudioInput input = audioInputs.get(j);
                if (input.hasRemaining()) {
                    short value = input.getNext();
                    value = (short) (value * input.getVolume());
                    result += value / audioInputs.size();
                    put = true;
                }
            }
            if (put) inputBuffer.put(result);
        }
    }
}
