import me.s0nd3r.rustgram.core.RustNativeBridge;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** Runs against the actual PCM JNI export and DSP source in pcm_direct_jni.ps1. */
public final class RustPcmDirectTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static ByteBuffer direct(int size) {
        return ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static float[] state() { return new float[]{0.5f, 0.5f, 0f, 0f}; }

    private static void rejected(ByteBuffer in, ByteBuffer out, int frames, float rate, int profile, float[] state) {
        byte[] before = null;
        if (out != null) {
            before = new byte[out.capacity()];
            out.duplicate().clear().get(before);
        }
        int result = RustNativeBridge.nativeMixStereoPcm16Direct(in, out, frames, rate, profile, state);
        check(result == -1, "invalid request accepted: " + result);
        if (out != null) {
            byte[] after = new byte[out.capacity()];
            out.duplicate().clear().get(after);
            check(Arrays.equals(before, after), "invalid request mutated output");
        }
    }

    public static void main(String[] args) {
        System.load(args[0]);
        short[] samples = {Short.MIN_VALUE, Short.MIN_VALUE, Short.MAX_VALUE, Short.MAX_VALUE,
                -1, 0, 0, 1, Short.MIN_VALUE, Short.MAX_VALUE};
        ByteBuffer input = direct(samples.length * 2);
        for (short s : samples) input.putShort(s);
        ByteBuffer output = direct(16);
        for (int i = 0; i < output.capacity(); i++) output.put(i, (byte) 0x5A);
        input.position(3).limit(4);
        output.position(7).limit(8);
        float[] offState = state();
        check(RustNativeBridge.nativeMixStereoPcm16Direct(input, output, 5, 48000f, 0, offState) == 10,
                "valid mix failed");
        check(input.position() == 3 && input.limit() == 4 && output.position() == 7 && output.limit() == 8,
                "JNI changed buffer cursors");
        ByteBuffer all = output.duplicate().clear().order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 5; i++) {
            check(all.getShort(i * 2) == (short) ((samples[i * 2] + samples[i * 2 + 1]) >> 1),
                    "Kotlin average mismatch at " + i);
        }
        for (int i = 10; i < 16; i++) check(all.get(i) == 0x5A, "output overrun");
        check(Arrays.equals(offState, state()), "off mode changed DSP state");

        input.clear(); output.clear();
        rejected(ByteBuffer.allocate(20), output, 5, 48000f, 1, state());
        rejected(input, ByteBuffer.allocate(16), 5, 48000f, 1, state());
        rejected(input, output.asReadOnlyBuffer(), 5, 48000f, 1, state());
        rejected(null, output, 5, 48000f, 1, state());
        rejected(input, null, 5, 48000f, 1, state());
        rejected(input, output, 5, 48000f, 1, null);
        rejected(input, output, 5, 48000f, 1, new float[3]);
        rejected(input, output, 0, 48000f, 1, state());
        rejected(input, output, -1, 48000f, 1, state());
        rejected(input, output, Integer.MAX_VALUE, 48000f, 1, state());
        rejected(input, output, 6, 48000f, 1, state());
        rejected(input, direct(9), 5, 48000f, 1, state());
        rejected(input, output, 5, Float.NaN, 1, state());
        rejected(input, output, 5, 48000f, -1, state());
        rejected(input, output, 5, 48000f, 256, state());
        rejected(input, output, 5, 48000f, 1, new float[]{Float.NaN, 0.5f, 0f, 0f});
        rejected(input, input, 5, 48000f, 1, state());
        ByteBuffer root = direct(32);
        root.position(3);
        ByteBuffer slicedInput = root.slice(); // Deliberately unaligned.
        slicedInput.order(ByteOrder.LITTLE_ENDIAN).putShort(0, (short) -100).putShort(2, (short) 100);
        root.position(5);
        rejected(slicedInput, root.slice(), 1, 48000f, 1, state());
        root.position(16);
        ByteBuffer disjointOutput = root.slice();
        check(RustNativeBridge.nativeMixStereoPcm16Direct(slicedInput.asReadOnlyBuffer(), disjointOutput,
                1, 48000f, 0, state()) == 2, "disjoint unaligned slices rejected");
        check(disjointOutput.order(ByteOrder.LITTLE_ENDIAN).getShort(0) == 0, "slice average mismatch");
        float[] enhancedState = state();
        check(RustNativeBridge.nativeMixStereoPcm16Direct(input, output, 5, 48000f, 1, enhancedState) == 10,
                "enhanced mix failed");
        check(enhancedState[2] > 0f && enhancedState[3] > 0f, "energy state not updated");
        System.out.println("Rust PCM JNI checks passed: PCM values, cursors, bounds, read-only/heap buffers, slices, aliasing, state");
    }
}
