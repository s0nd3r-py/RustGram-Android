import me.s0nd3r.rustgram.core.RustAudioStageBridge;
import org.telegram.messenger.video.remix.AudioRemixer;
import org.telegram.messenger.video.remix.DefaultAudioRemixer;
import org.telegram.messenger.video.resample.AudioResampler;
import org.telegram.messenger.video.resample.DefaultAudioResampler;
import org.telegram.messenger.video.AudioBufferConverter;

import java.util.Arrays;
import java.util.Random;
import java.nio.ShortBuffer;

/** Host differential test for the Stage 5 Rust JNI audio kernels. */
public final class AudioStage5DifferentialTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static short[] javaMix(short[] samples, byte[] active, float[] volumes,
                                   int tracks, int frames) {
        short[] output = new short[frames];
        int written = 0;
        for (int frame = 0; frame < frames; frame++) {
            int row = frame * tracks;
            if (active[row] == 0) break;
            boolean put = false;
            short result = 0;
            for (int track = 0; track < tracks; track++) {
                int index = row + track;
                if (active[index] != 0) {
                    short value = (short) (samples[index] * volumes[index]);
                    result += value / tracks;
                    put = true;
                }
            }
            if (put) output[written++] = result;
        }
        return Arrays.copyOf(output, written);
    }

    private static final class JavaConversion {
        final short[] samples;
        final int consumedInputShorts;

        JavaConversion(short[] samples, int consumedInputShorts) {
            this.samples = samples;
            this.consumedInputShorts = consumedInputShorts;
        }
    }

    private static JavaConversion javaConvert(short[] input, int inputRate, int inputChannels,
                                              int outputRate, int outputChannels) {
        AudioRemixer remixer = new DefaultAudioRemixer();
        AudioResampler resampler = new DefaultAudioResampler();
        ShortBuffer inputBuffer = ShortBuffer.wrap(input.clone());
        int remixSize = remixer.getRemixedSize(inputBuffer.remaining(), inputChannels, outputChannels);
        ShortBuffer remixed = ShortBuffer.allocate(remixSize);
        remixer.remix(inputBuffer, inputChannels, remixed, outputChannels);
        remixed.rewind();

        int outputCapacity = (int) Math.ceil((double) remixSize * outputRate / (double) inputRate) + 10;
        ShortBuffer output = ShortBuffer.allocate(outputCapacity);
        resampler.resample(remixed, inputRate, output, outputRate, outputChannels);
        output.limit(output.position());
        output.rewind();
        short[] values = new short[output.remaining()];
        output.get(values);
        return new JavaConversion(values, inputBuffer.position());
    }

    private static void testProductionConverterIntegration() {
        AudioBufferConverter converter = new AudioBufferConverter();
        int[][] rates = {{48000, 44100}, {44100, 16000}, {16000, 44100},
                {44100, 48000}, {44100, 44100}};
        short[] pcm = {Short.MIN_VALUE, Short.MAX_VALUE, -1, 0, 1, 32760, -32760, 19, -20};
        for (int channels : new int[]{1, 2}) {
            for (int outputChannels : new int[]{1, 2}) {
                for (int[] rate : rates) {
                    int useful = channels == 2 ? pcm.length - (pcm.length % 2) : pcm.length;
                    short[] sourceData = new short[useful + 4];
                    Arrays.fill(sourceData, (short) 0x7171);
                    System.arraycopy(pcm, 0, sourceData, 2, useful);
                    ShortBuffer input = ShortBuffer.wrap(sourceData);
                    input.position(2);
                    input.limit(2 + useful);

                    short[] snapshot = Arrays.copyOfRange(sourceData, 2, 2 + useful);
                    JavaConversion expected = javaConvert(snapshot, rate[0], channels, rate[1], outputChannels);
                    ShortBuffer actual = converter.convert(input, rate[0], channels, rate[1], outputChannels);
                    check(input.position() == 2 + expected.consumedInputShorts,
                            "production converter position mismatch");
                    check(input.limit() == 2 + useful, "production converter changed input limit");
                    check(actual.position() == 0, "production converter result not rewound");
                    check(actual.limit() == expected.samples.length,
                            "production converter result limit mismatch");
                    short[] actualSamples = new short[actual.remaining()];
                    actual.get(actualSamples);
                    check(Arrays.equals(expected.samples, actualSamples),
                            "production converter vs Java pipeline mismatch");
                    check(sourceData[0] == (short) 0x7171 && sourceData[2 + useful] == (short) 0x7171,
                            "production converter changed values outside input window");
                }
            }
        }
    }

    private static void testMix() {
        Random random = new Random(0x517A6E5L);
        short[] values = {Short.MIN_VALUE, Short.MAX_VALUE, -1, 0, 1, 12345, -23456};
        float[] gains = {0f, 1f, 0.5f, 0.25f, 1f / 3f, 0.875f};
        for (int tracks : new int[]{1, 2, 3, 7}) {
            for (int frames : new int[]{0, 1, 2, 5, 17, 128}) {
                for (int run = 0; run < 15; run++) {
                    short[] samples = new short[tracks * frames];
                    byte[] active = new byte[samples.length];
                    float[] volumes = new float[samples.length];
                    for (int i = 0; i < samples.length; i++) {
                        samples[i] = run == 0 ? 0 : values[random.nextInt(values.length)];
                        volumes[i] = gains[random.nextInt(gains.length)];
                        active[i] = (byte) (random.nextInt(4) == 0 ? 0 : 1);
                    }
                    // Main-input availability gates the remainder of the block.
                    for (int frame = 0; frame < frames; frame++) active[frame * tracks] = (byte) (frame < frames - run % (frames + 1) ? 1 : 0);

                    short[] expected = javaMix(samples, active, volumes, tracks, frames);
                    short[] output = new short[frames + 3];
                    Arrays.fill(output, (short) 0x5a5a);
                    int actualSize = RustAudioStageBridge.nativeMixBlock(
                            samples, active, volumes, tracks, frames, output);
                    check(actualSize == expected.length, "mix output length tracks=" + tracks + " frames=" + frames);
                    check(Arrays.equals(expected, Arrays.copyOf(output, actualSize)),
                            "mix mismatch tracks=" + tracks + " frames=" + frames + " run=" + run);
                    for (int i = actualSize; i < output.length; i++) check(output[i] == (short) 0x5a5a, "mix output overrun");
                }
            }
        }

        short[] out = {7, 8, 9};
        check(RustAudioStageBridge.nativeMixBlock(new short[2], new byte[1], new float[2], 2, 1, out) == -1,
                "invalid mix lengths accepted");
        check(Arrays.equals(out, new short[]{7, 8, 9}), "invalid mix changed output");
    }

    private static void testConvert() {
        Random random = new Random(0xA0D105L);
        int[][] rates = {{48000, 44100}, {44100, 16000}, {16000, 44100},
                {44100, 48000}, {48000, 16000}, {16000, 48000}, {44100, 44100}};
        short[] edge = {Short.MIN_VALUE, Short.MAX_VALUE, -1, 0, 1, 30000, -30000};
        for (int channels : new int[]{1, 2}) {
            for (int outputChannels : new int[]{1, 2}) {
                for (int[] rate : rates) {
                    for (int shorts : new int[]{0, 1, 2, 3, 5, 7, 12, 31, 64}) {
                        short[] input = new short[shorts];
                        for (int i = 0; i < shorts; i++) input[i] = i % 3 == 0 ? edge[i % edge.length] : (short) random.nextInt();
                        int remix = channels == 2 && outputChannels == 1 ? shorts / 2
                                : channels == 1 && outputChannels == 2 ? shorts * 2 : shorts;
                        int capacity = (int) Math.ceil((double) remix * rate[1] / rate[0]) + 10;
                        short[] output = new short[capacity];
                        Arrays.fill(output, (short) 0x3c3c);
                        JavaConversion expected = javaConvert(input, rate[0], channels, rate[1], outputChannels);
                        int actualSize = RustAudioStageBridge.nativeConvertBlock(
                                input, rate[0], channels, rate[1], outputChannels, output);
                        check(actualSize == expected.samples.length,
                                "convert length in=" + channels + " out=" + outputChannels + " rates=" + rate[0] + "/" + rate[1] + " n=" + shorts);
                        check(Arrays.equals(expected.samples, Arrays.copyOf(output, actualSize)),
                                "convert mismatch in=" + channels + " out=" + outputChannels + " rates=" + rate[0] + "/" + rate[1] + " n=" + shorts);
                        check(expected.consumedInputShorts == (channels == 6 ? shorts / 6 * 6
                                        : channels == 2 && outputChannels == 1 ? shorts / 2 * 2 : shorts),
                                "Java converter input cursor changed unexpectedly");
                        for (int i = actualSize; i < output.length; i++) check(output[i] == (short) 0x3c3c, "convert output overrun");
                    }
                }
            }
        }

        short[] unchanged = {11, 12};
        check(RustAudioStageBridge.nativeConvertBlock(new short[]{1, 2, 3, 4}, 44100, 2, 48000, 2, unchanged) == -1,
                "undersized conversion output accepted");
        check(Arrays.equals(unchanged, new short[]{11, 12}), "invalid conversion changed output");
        check(RustAudioStageBridge.nativeConvertBlock(new short[]{1}, 44100, 3, 48000, 2, unchanged) == -1,
                "unsupported channels accepted");
    }

    public static void main(String[] args) {
        if (args.length != 1) throw new IllegalArgumentException("expected absolute native library path");
        System.load(args[0]);
        testMix();
        testConvert();
        testProductionConverterIntegration();
        System.out.println("Stage 5 Rust-vs-Java host differential checks passed");
    }
}
