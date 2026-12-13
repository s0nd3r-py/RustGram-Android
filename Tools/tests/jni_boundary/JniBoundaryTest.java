import android.graphics.Bitmap;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import org.telegram.messenger.Utilities;

public final class JniBoundaryTest {
    private static final int HSV_BYTES = 64, OUT_BYTES = 16384, CALC_BYTES = 32896;
    private static final byte SENTINEL = 0x5a;

    // Test adapter to the production image_fx routine; this is not a production ABI.
    private static native byte[] downscale(byte[] rgba, int sw, int sh, int dw, int dh);

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static ByteBuffer direct(int length) {
        ByteBuffer result = ByteBuffer.allocateDirect(length).order(ByteOrder.nativeOrder());
        for (int i = 0; i < length; i++) result.put(i, SENTINEL);
        return result;
    }

    private static ByteBuffer region(ByteBuffer owner, int offset, int length) {
        return owner.duplicate().clear().position(offset).limit(offset + length)
            .slice().order(ByteOrder.nativeOrder());
    }

    private static byte[] bytes(ByteBuffer buffer) {
        byte[] result = new byte[buffer.capacity()];
        buffer.duplicate().clear().get(result);
        return result;
    }

    private static void unchangedOutside(byte[] before, ByteBuffer owner,
        int first, int firstLength, int second, int secondLength) {
        for (int i = 0; i < before.length; i++) {
            if ((i >= first && i < first + firstLength)
                || (i >= second && i < second + secondLength)) continue;
            check(owner.get(i) == before[i], "Modified guard/input byte " + i);
        }
    }

    private static void cdtValid() {
        // Byte-only views may be unaligned. Capacities deliberately overlap, but
        // the required input/output/scratch spans are disjoint and scratch aligned.
        int outStart = 1 + HSV_BYTES, calcStart = (outStart + OUT_BYTES + 3) & ~3;
        ByteBuffer owner = direct(calcStart + CALC_BYTES + 16);
        ByteBuffer hsv = region(owner, 1, owner.capacity() - 1);
        ByteBuffer out = region(owner, outStart, owner.capacity() - outStart);
        ByteBuffer calc = region(owner, calcStart, owner.capacity() - calcStart);
        for (int tile = 0; tile < 16; tile++) hsv.put(tile * 4 + 2, (byte) (tile * 17));
        byte[] before = bytes(owner);
        ByteBuffer input = hsv.asReadOnlyBuffer();
        input.position(3).limit(7);
        out.position(8).limit(10);
        calc.position(2).limit(8);
        Utilities.calcCDT(input, 4, 4, out, calc);
        check(input.position() == 3 && input.limit() == 7, "Changed input cursor");
        check(out.position() == 8 && out.limit() == 10, "Changed output cursor");
        check(calc.position() == 2 && calc.limit() == 8, "Changed scratch cursor");
        // Each 1-pixel tile has one occupied histogram bin: its CDF is a step.
        ByteBuffer actual = owner.duplicate().clear();
        for (int tile = 0; tile < 16; tile++) {
            for (int bin = 0; bin < 256; bin++) {
                int offset = outStart + (tile * 256 + bin) * 4;
                check((actual.get(offset) & 255) == (bin < tile * 17 ? 0 : 255), "CDT CDF");
                check((actual.get(offset + 1) & 255) == 255, "CDT minimum");
                check((actual.get(offset + 2) & 255) == 255, "CDT maximum");
                check((actual.get(offset + 3) & 255) == 255, "CDT alpha");
            }
        }
        unchangedOutside(before, owner, outStart, OUT_BYTES, calcStart, CALC_BYTES);
    }

    private static void rejectCdt(String label, ByteBuffer hsv, int width, int height,
        ByteBuffer out, ByteBuffer calc, ByteBuffer... owners) {
        byte[][] before = new byte[owners.length][];
        for (int i = 0; i < owners.length; i++) before[i] = bytes(owners[i]);
        Utilities.calcCDT(hsv, width, height, out, calc);
        for (int i = 0; i < owners.length; i++) {
            check(Arrays.equals(before[i], bytes(owners[i])), label + " modified memory");
        }
    }

    private static void cdtReject() {
        ByteBuffer hsv = direct(HSV_BYTES), out = direct(OUT_BYTES), calc = direct(CALC_BYTES);
        ByteBuffer owner = direct(OUT_BYTES + CALC_BYTES + 16);
        rejectCdt("input/output overlap", region(owner, 0, HSV_BYTES), 4, 4,
            region(owner, 0, OUT_BYTES), calc, owner, calc);
        rejectCdt("input/scratch overlap", region(owner, 0, HSV_BYTES), 4, 4,
            out, region(owner, 0, CALC_BYTES), owner, out);
        rejectCdt("output/scratch overlap", hsv, 4, 4, region(owner, 0, OUT_BYTES),
            region(owner, OUT_BYTES - 4, CALC_BYTES), hsv, owner);
        rejectCdt("identical output/scratch", hsv, 4, 4, owner, owner, hsv, owner);
        for (int offset = 1; offset <= 3; offset++) {
            rejectCdt("unaligned scratch " + offset, hsv, 4, 4, out,
                region(owner, offset, CALC_BYTES), hsv, out, owner);
        }
        rejectCdt("read-only output", hsv, 4, 4, out.asReadOnlyBuffer(), calc, hsv, out, calc);
        rejectCdt("read-only scratch", hsv, 4, 4, out, calc.asReadOnlyBuffer(), hsv, out, calc);
        rejectCdt("heap input", ByteBuffer.allocate(HSV_BYTES), 4, 4, out, calc, out, calc);
        rejectCdt("heap output", hsv, 4, 4, ByteBuffer.allocate(OUT_BYTES), calc, hsv, calc);
        rejectCdt("heap scratch", hsv, 4, 4, out, ByteBuffer.allocate(CALC_BYTES), hsv, out);
        rejectCdt("short input", region(hsv, 0, HSV_BYTES - 1), 4, 4, out, calc, hsv, out, calc);
        rejectCdt("short output", hsv, 4, 4, region(out, 0, OUT_BYTES - 1), calc, hsv, out, calc);
        rejectCdt("short scratch", hsv, 4, 4, out, region(calc, 0, CALC_BYTES - 1), hsv, out, calc);
        rejectCdt("null input", null, 4, 4, out, calc, out, calc);
        rejectCdt("null output", hsv, 4, 4, null, calc, hsv, calc);
        rejectCdt("null scratch", hsv, 4, 4, out, null, hsv, out);
        rejectCdt("zero width", hsv, 0, 4, out, calc, hsv, out, calc);
        rejectCdt("negative height", hsv, 4, -1, out, calc, hsv, out, calc);
        rejectCdt("target-width dimensions", region(hsv, 0, 1), 65536, 16384,
            out, calc, hsv, out, calc);
        rejectCdt("maximum jint dimensions", hsv, Integer.MAX_VALUE, Integer.MAX_VALUE,
            out, calc, hsv, out, calc);
    }

    private static void locks(Bitmap bitmap, int expected, String label) {
        check(bitmap.lockCalls == expected && bitmap.unlockCalls == expected,
            label + " unbalanced/unexpected locks: " + bitmap.lockCalls + "/" + bitmap.unlockCalls);
    }

    private static void bitmapScaler() {
        Bitmap same = new Bitmap(direct(16), 2, 2, 8);
        byte[] before = bytes(same.pixels);
        check(!Utilities.nLibyuvARGBSaleBitmap(same, same, 0), "Same bitmap accepted");
        locks(same, 0, "Same scaler object");
        check(Arrays.equals(before, bytes(same.pixels)), "Same bitmap modified");

        ByteBuffer owner = direct(64);
        Bitmap src = new Bitmap(region(owner, 0, 16), 2, 2, 8);
        Bitmap overlap = new Bitmap(region(owner, 4, 16), 2, 2, 8);
        before = bytes(owner);
        check(!Utilities.nLibyuvARGBSaleBitmap(src, overlap, 0), "Shared pixels accepted");
        check(Arrays.equals(before, bytes(owner)), "Shared pixels modified");
        locks(src, 1, "Aliased source");
        locks(overlap, 1, "Aliased destination");

        for (int filter = 0; filter < 4; filter++) {
            Bitmap input = new Bitmap(direct(24), 2, 2, 12);
            Bitmap output = new Bitmap(direct(8), 1, 1, 8);
            for (int y = 0; y < 2; y++) {
                for (int x = 0; x < 2; x++) {
                    input.pixels.putInt(y * 12 + x * 4, 0xff563412);
                }
            }
            byte[] original = bytes(input.pixels);
            check(Utilities.nLibyuvARGBSaleBitmap(input, output, filter), "Valid scaler rejected");
            check(output.pixels.getInt(0) == 0xff563412, "Solid-color scaling changed");
            check(Arrays.equals(original, bytes(input.pixels)), "Scaler changed input/padding");
            for (int i = 4; i < 8; i++) check(output.pixels.get(i) == SENTINEL, "Scaler padding");
            locks(input, 1, "Valid source");
            locks(output, 1, "Valid destination");
        }
        Bitmap adjacent = new Bitmap(region(owner, 32, 4), 1, 1, 4);
        int expected = src.pixels.getInt(0);
        check(Utilities.nLibyuvARGBSaleBitmap(src, adjacent, 0), "Disjoint shared-owner slices rejected");
        check(adjacent.pixels.getInt(0) == expected, "Nearest-neighbor pixel changed");
        Bitmap failed = new Bitmap(direct(16), 2, 2, 8);
        failed.failLock = true;
        Bitmap input = new Bitmap(direct(16), 2, 2, 8);
        check(!Utilities.nLibyuvARGBSaleBitmap(input, failed, 0), "Failed lock accepted");
        locks(input, 1, "Source after failed destination lock");
        check(failed.lockCalls == 1 && failed.unlockCalls == 0, "Unlocked failed lock");
    }

    private static void qr(Bitmap main, Bitmap ring, int count) {
        int[] colors = new int[7];
        Arrays.fill(colors, 0xff123456);
        Utilities.generateQrBackdrop(main, ring, 1f, count, new float[14], colors, new float[15]);
    }

    private static void bitmapQr() {
        Bitmap same = new Bitmap(direct(16), 2, 2, 8);
        byte[] before = bytes(same.pixels);
        qr(same, same, 2);
        check(Arrays.equals(before, bytes(same.pixels)), "Same QR bitmap modified");
        locks(same, 0, "Same QR object");
        ByteBuffer owner = direct(64);
        Bitmap main = new Bitmap(region(owner, 0, 16), 2, 2, 8);
        Bitmap overlap = new Bitmap(region(owner, 4, 16), 2, 2, 8);
        before = bytes(owner);
        qr(main, overlap, 2);
        check(Arrays.equals(before, bytes(owner)), "Aliased QR pixels modified");
        locks(main, 1, "Aliased QR main");
        locks(overlap, 1, "Aliased QR ring");

        Bitmap backdrop = new Bitmap(direct(24), 2, 2, 12);
        Bitmap ring = new Bitmap(direct(32), 2, 2, 16);
        qr(backdrop, ring, 2);
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) {
                int offset = y * backdrop.stride + x * 4;
                check((backdrop.pixels.get(offset) & 255) == 0x12, "QR red");
                check((backdrop.pixels.get(offset + 1) & 255) == 0x34, "QR green");
                check((backdrop.pixels.get(offset + 2) & 255) == 0x56, "QR blue");
                check((backdrop.pixels.get(offset + 3) & 255) == 255, "QR alpha");
                check(ring.pixels.getInt(y * ring.stride + x * 4) == 0, "QR zero-alpha ring");
            }
            for (int i = 8; i < backdrop.stride; i++) {
                check(backdrop.pixels.get(y * backdrop.stride + i) == SENTINEL, "QR main padding");
            }
            for (int i = 8; i < ring.stride; i++) {
                check(ring.pixels.get(y * ring.stride + i) == SENTINEL, "QR ring padding");
            }
        }
        locks(backdrop, 1, "Valid QR main");
        locks(ring, 1, "Valid QR ring");
        Bitmap disjointRing = new Bitmap(region(owner, 32, 16), 2, 2, 8);
        qr(main, disjointRing, 2);
        check((main.pixels.get(0) & 255) == 0x12, "Disjoint QR views rejected");
        Bitmap ignoredRing = new Bitmap(direct(16), 2, 2, 8);
        qr(ignoredRing, ignoredRing, 1);
        locks(ignoredRing, 1, "Unused ring in single-scene QR");
    }

    private static void invalidDownscale(byte[] input, int sw, int sh, int dw, int dh) {
        try {
            downscale(input, sw, sh, dw, dh);
            throw new AssertionError("Invalid downscale accepted");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage() != null, "Missing typed error reason");
        }
    }

    private static void downscaleCases() {
        byte[] pixel = {18, 52, 86, (byte) 255};
        check(Arrays.equals(downscale(pixel, 1, 1, 1, 1), pixel), "Identity downscale");
        byte[] input = {0, 0, 0, -1, 64, 64, 64, -1, -128, -128, -128, -1, 64, 64, 64, -1};
        check(Arrays.equals(downscale(input, 2, 2, 1, 1), new byte[]{64, 64, 64, -1}),
            "Bilinear center sample changed");
        invalidDownscale(pixel, 1, 1, 0, 1);
        invalidDownscale(new byte[3], 1, 1, 1, 1);
        invalidDownscale(pixel, 1, 1, 4097, 4096);
        invalidDownscale(pixel, 1, 1, Integer.MAX_VALUE, Integer.MAX_VALUE);
        invalidDownscale(pixel, 1, 1, -1, -1);
    }

    public static void main(String[] args) {
        System.load(args[0]);
        switch (args[1]) {
            case "cdt-valid": cdtValid(); break;
            case "cdt-reject": cdtReject(); break;
            case "bitmap-scaler": bitmapScaler(); break;
            case "bitmap-qr": bitmapQr(); break;
            case "downscale": downscaleCases(); break;
            default: throw new IllegalArgumentException(args[1]);
        }
        System.out.println("JNI boundary checks passed: " + args[1]);
    }
}
