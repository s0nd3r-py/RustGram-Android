import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import me.s0nd3r.rustgram.core.RustNativeBridge;

public final class RustBufferDirectTest {
    private static ByteBuffer direct(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }
    private static ByteBuffer region(ByteBuffer owner, int start, int length) {
        return owner.duplicate().position(start).limit(start + length).slice().order(ByteOrder.nativeOrder());
    }
    private static byte[] bytes(ByteBuffer buffer) {
        byte[] result = new byte[buffer.capacity()];
        buffer.duplicate().clear().get(result);
        return result;
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static boolean spoiler(ByteBuffer particles, ByteBuffer points, int[] state, int[] counts) {
        return RustNativeBridge.nativeStepSpoilerParticles(particles, state, 8, 16f,
            new float[]{0, 0, 100, 100, 0, 0, 100, 100, 0, 0, 100, 100},
            100f, new float[]{1, 1, 1}, points, counts, 32);
    }
    private static void rejectSpoiler(ByteBuffer particles, ByteBuffer points, int[] state, int[] counts, String label) {
        byte[] beforeParticles = bytes(particles), beforePoints = bytes(points);
        int[] beforeState = state.clone(), beforeCounts = counts.clone();
        check(!spoiler(particles, points, state, counts), label + " accepted");
        check(Arrays.equals(beforeParticles, bytes(particles)), label + " modified particles");
        check(Arrays.equals(beforePoints, bytes(points)), label + " modified points");
        check(Arrays.equals(beforeState, state) && Arrays.equals(beforeCounts, counts), label + " modified arrays");
    }
    private static int pet(long handle, ByteBuffer rects, ByteBuffer colors, ByteBuffer meta) {
        return RustNativeBridge.nativePetStep(handle, .016f, 0f, null, null, 0,
            1080, 1920, 100, 100, 3, 0, 0xffee7733, rects, colors, meta);
    }
    private static void rejectPet(long handle, ByteBuffer rects, ByteBuffer colors, ByteBuffer meta, String label) {
        byte[] r = bytes(rects), c = bytes(colors), m = bytes(meta);
        check(pet(handle, rects, colors, meta) == 0, label + " accepted");
        check(Arrays.equals(r, bytes(rects)) && Arrays.equals(c, bytes(colors)) && Arrays.equals(m, bytes(meta)), label + " modified outputs");
    }
    public static void main(String[] args) {
        System.load(args[0]);
        ByteBuffer owner = direct(1024), particles = region(owner, 0, 256), points = region(owner, 256, 384);
        int[] state = {0, 123}, counts = {0, 0, 0};
        particles.position(7); points.position(9);
        check(spoiler(particles, points, state, counts), "adjacent spoiler slices rejected");
        check(state[0] == 8 && counts[0] + counts[1] + counts[2] >= 16, "spoiler output missing");
        check(particles.position() == 7 && points.position() == 9, "spoiler changed cursors");
        rejectSpoiler(particles, particles, state, counts, "same buffer");
        rejectSpoiler(particles, region(owner, 128, 384), state, counts, "overlapping slice");
        rejectSpoiler(particles.asReadOnlyBuffer(), points, state, counts, "read-only particle slice");
        rejectSpoiler(particles, points.asReadOnlyBuffer(), state, counts, "read-only points slice");
        rejectSpoiler(ByteBuffer.allocate(256), points, state, counts, "heap particles");
        rejectSpoiler(particles, ByteBuffer.allocate(384), state, counts, "heap points");
        rejectSpoiler(region(owner, 1, 256), points, state, counts, "unaligned particle slice");
        rejectSpoiler(particles, region(owner, 257, 384), state, counts, "unaligned points slice");
        rejectSpoiler(particles, direct(380), state, counts, "short points");
        rejectSpoiler(particles, points, new int[]{0}, counts, "short state");
        rejectSpoiler(particles, points, state, new int[]{0, 0}, "short counts");
        int[] aliasedState = {0, 123, 0};
        rejectSpoiler(particles, points, aliasedState, aliasedState, "aliased state/counts");
        check(!spoiler(null, points, state, counts), "null particles accepted");
        long handle = RustNativeBridge.nativePetCreate(123);
        try {
            ByteBuffer outputs = direct(11000), rects = region(outputs, 0, 8192), colors = region(outputs, 8192, 2048), meta = region(outputs, 10240, 84);
            rects.position(3); colors.position(4); meta.position(5);
            check(pet(handle, rects, colors, meta) > 0, "pet output missing");
            check(Float.isFinite(meta.getFloat(0)), "pet hit box missing");
            check(rects.position() == 3 && colors.position() == 4 && meta.position() == 5, "pet changed cursors");
            rejectPet(handle, rects, region(outputs, 4000, 2048), meta, "overlapping pet colors");
            rejectPet(handle, rects, colors, region(outputs, 8200, 84), "overlapping pet meta");
            rejectPet(handle, rects.asReadOnlyBuffer(), colors, meta, "read-only pet rects");
            rejectPet(handle, rects, colors.asReadOnlyBuffer(), meta, "read-only pet colors");
            rejectPet(handle, rects, colors, meta.asReadOnlyBuffer(), "read-only pet meta");
            rejectPet(handle, ByteBuffer.allocate(8192), colors, meta, "heap pet rects");
            rejectPet(handle, region(outputs, 1, 8192), colors, meta, "unaligned pet rects");
            rejectPet(handle, rects, colors, direct(36), "short pet meta");
            check(pet(handle, null, colors, meta) == 0, "null pet rects accepted");
        } finally { RustNativeBridge.nativePetDestroy(handle); }
        System.out.println("Direct buffer JNI checks passed: real spoiler/pet outputs, cursor preservation, aliasing, read-only/heap/unaligned/short/null buffers and short arrays.");
    }
}
