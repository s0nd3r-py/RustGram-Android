package org.telegram.messenger.video;

import androidx.annotation.NonNull;

import me.s0nd3r.rustgram.core.RustAudioStageBridge;
import org.telegram.messenger.video.remix.AudioRemixer;
import org.telegram.messenger.video.remix.DefaultAudioRemixer;
import org.telegram.messenger.video.resample.AudioResampler;
import org.telegram.messenger.video.resample.DefaultAudioResampler;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

public class AudioBufferConverter {
    // One decoded PCM packet is ordinarily a few thousand shorts. Do not let
    // a corrupt sample-rate ratio request gigabytes from either mixer.
    private static final int MAX_OUTPUT_SHORTS = 8 * 1024 * 1024;
    private static final int BYTES_PER_SHORT = 2;

    private final AudioRemixer mRemixer;
    private final AudioResampler mResampler;

    public AudioBufferConverter() {
        // Create remixer and resampler.
        mRemixer = new DefaultAudioRemixer();
        mResampler = new DefaultAudioResampler();
    }

    public int calculateRequiredOutputSize(int inputSize, int inputSampleRate, int inputChannelCount,
                                           int outputSampleRate, int outputChannelCount){
        checkChannels(inputChannelCount, outputChannelCount);

        int requiredOutputSize = inputSize;

        // Ask remixer how much space it needs for the given input
        requiredOutputSize = mRemixer.getRemixedSize(requiredOutputSize, inputChannelCount, outputChannelCount);

        // After remixing we'll resample.
        // Resampling will change the input size based on the sample rate ratio.
        requiredOutputSize = (int) Math.ceil((double) requiredOutputSize *
                outputSampleRate / (double)inputSampleRate);
        return requiredOutputSize;
    }

    public ShortBuffer convert(@NonNull ShortBuffer inputBuffer, int inputSampleRate, int inputChannelCount,
                        int outputSampleRate, int outputChannelCount) {

        checkChannels(inputChannelCount, outputChannelCount);
        if (inputSampleRate <= 0 || outputSampleRate <= 0) throw new IllegalArgumentException("Invalid sample rate");
        final int inputSize = inputBuffer.remaining();
        if (inputSampleRate == outputSampleRate && inputChannelCount == outputChannelCount) {
            // The codec owns inputBuffer. Keep exactly one independent copy after release.
            ShortBuffer copy = ShortBuffer.allocate(inputSize);
            copy.put(inputBuffer);
            copy.flip();
            return copy;
        }
        final int remixSize = mRemixer.getRemixedSize(inputSize, inputChannelCount, outputChannelCount);
        final int resampleSize = (int) Math.ceil((double) remixSize * outputSampleRate / inputSampleRate);
        if (resampleSize < 0 || resampleSize > MAX_OUTPUT_SHORTS) throw new IllegalArgumentException("Invalid audio packet size");
        final int outputSize = resampleSize + 10;

        // Pass an owned snapshot across JNI and leave the decoder's ShortBuffer
        // untouched until Rust has validated the entire block. On failure the
        // existing Java pipeline remains the fallback.
        if (RustAudioStageBridge.isAvailable()) {
            short[] inputSnapshot = new short[inputSize];
            inputBuffer.duplicate().get(inputSnapshot);
            short[] converted = new short[outputSize];
            int convertedSize = RustAudioStageBridge.convertBlock(
                    inputSnapshot, inputSampleRate, inputChannelCount,
                    outputSampleRate, outputChannelCount, converted);
            if (convertedSize >= 0 && convertedSize <= converted.length) {
                int consumed = getNativeConsumedInputSize(inputSize, inputChannelCount, outputChannelCount);
                inputBuffer.position(inputBuffer.position() + consumed);
                return ShortBuffer.wrap(converted, 0, convertedSize);
            }
        }

        // Do the remixing.
        ShortBuffer remixedBuffer = createBuffer(remixSize);
        mRemixer.remix(inputBuffer, inputChannelCount, remixedBuffer, outputChannelCount);
        remixedBuffer.rewind();

        // Do the resampling.
        // We add some extra values to avoid BufferOverflowException.
        // Problem may occur for calculation.
        // To be safe we add 10 but 1 is enough may be. Not sure.
        ShortBuffer outputBuffer = createBuffer(outputSize);
        mResampler.resample(remixedBuffer, inputSampleRate, outputBuffer, outputSampleRate, outputChannelCount);
        outputBuffer.limit(outputBuffer.position());
        outputBuffer.rewind();

        return outputBuffer;
    }

    private int getNativeConsumedInputSize(int inputSize, int inputChannelCount, int outputChannelCount) {
        if (inputChannelCount == 6) {
            return inputSize / inputChannelCount * inputChannelCount;
        }
        if (inputChannelCount > outputChannelCount) {
            return inputSize / inputChannelCount * inputChannelCount;
        }
        return inputSize;
    }

    private void checkChannels(int inputChannelCount, int outputChannelCount){
        if (inputChannelCount == 6 && (outputChannelCount == 1 || outputChannelCount == 2)) {
            return;
        }
        if (inputChannelCount != 1 && inputChannelCount != 2) {
            throw new UnsupportedOperationException("Input channel count (" + inputChannelCount + ") not supported.");
        }
        if (outputChannelCount != 1 && outputChannelCount != 2) {
            throw new UnsupportedOperationException("Output channel count (" + outputChannelCount + ") not supported.");
        }
    }

    private ShortBuffer createBuffer(int capacity) {
        ShortBuffer buffer = ByteBuffer.allocateDirect(capacity * BYTES_PER_SHORT)
                .order(ByteOrder.nativeOrder())
                .asShortBuffer();
        buffer.clear();
        buffer.limit(capacity);
        return buffer;
    }
}
