import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import me.s0nd3r.rustgram.core.RustEventDispatcher;
import me.s0nd3r.rustgram.core.RustNativeBridge;
import org.telegram.messenger.Utilities;

public final class JniWritableTest {
    // NIST SP 800-38A F.1.5/F.2.5/F.5.5 AES-256 ECB/CBC/CTR vectors.
    private static final byte[] KEY = hex("603deb1015ca71be2b73aef0857d77811f352c073b6108d72d9810a30914dff4");
    private static final byte[] PLAIN = hex("6bc1bee22e409f96e93d7e117393172a"
            + "ae2d8a571e03ac9c9eb76fac45af8e51"
            + "30c81c46a35ce411e5fbc1191a0a52ef"
            + "f69f2445df4f9b17ad2b417be66c3710");
    private static final byte[] CBC_IV = hex("000102030405060708090a0b0c0d0e0f");
    private static final byte[] CTR_IV = hex("f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff");
    private static final byte[] IGE_IV = hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f");
    private static final byte[] CBC_CIPHER = hex("f58c4c04d6e5f1ba779eabfb5f7bfbd6"
            + "9cfc4e967edb808d679f777bc6702c7d"
            + "39f23369a9d9bacfa530e26304231461"
            + "b2eb05e2c39be9fcda6c19078c6a9d1b");
    private static final byte[] CTR_CIPHER = hex("601ec313775789a5b7a7f504bbf3d228"
            + "f443e3ca4d62b59aca84e990cacaf5c5"
            + "2b0930daa23de94ce87017ba2d84988d"
            + "dfc9c58db67aada613c2dd08457941a6");

    private enum Kind { IGE, CBC, CTR }
    private enum Op {
        UTIL_IGE(Kind.IGE, false), UTIL_CBC(Kind.CBC, false), UTIL_CTR(Kind.CTR, false),
        BRIDGE_IGE(Kind.IGE, true), BRIDGE_CBC(Kind.CBC, true), BRIDGE_CTR(Kind.CTR, true);
        final Kind kind;
        final boolean bridge;
        Op(Kind kind, boolean bridge) { this.kind = kind; this.bridge = bridge; }
    }

    private static byte[] hex(String value) { return HexFormat.of().parseHex(value); }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static void equal(byte[] expected, byte[] actual, String message) {
        check(Arrays.equals(expected, actual), message + ": expected "
                + HexFormat.of().formatHex(expected) + ", got " + HexFormat.of().formatHex(actual));
    }
    private static byte[] bytes(ByteBuffer buffer) {
        ByteBuffer all = buffer.duplicate();
        all.clear();
        byte[] result = new byte[all.capacity()];
        all.get(result);
        return result;
    }
    private static void cursor(ByteBuffer buffer, String label) {
        check(buffer.position() == 1 && buffer.limit() == 2, label + ": cursor changed");
        check(buffer.order() == ByteOrder.LITTLE_ENDIAN, label + ": byte order changed");
        buffer.reset(); // Throws if the native operation discarded the mark.
        check(buffer.position() == 1, label + ": mark changed");
    }
    private static ByteBuffer setCursor(ByteBuffer buffer) {
        buffer.order(ByteOrder.LITTLE_ENDIAN);
        buffer.position(1).mark().limit(2);
        return buffer;
    }

    private static final class Region {
        final ByteBuffer owner;
        final ByteBuffer view;
        final int base;
        Region(byte[] input, int offset, int variant, boolean readOnly) {
            this(input, offset, variant, readOnly, 13);
        }
        Region(byte[] input, int offset, int variant, boolean readOnly, int tail) {
            base = variant == 0 ? 0 : 7;
            int capacity = offset + input.length + tail;
            owner = ByteBuffer.allocateDirect(base + capacity + 11);
            for (int i = 0; i < owner.capacity(); i++) owner.put(i, (byte) 0xa5);
            for (int i = 0; i < input.length; i++) owner.put(base + offset + i, input[i]);
            ByteBuffer span = owner.duplicate();
            span.position(base).limit(base + capacity);
            ByteBuffer selected = span.slice();
            if (readOnly) selected = selected.asReadOnlyBuffer();
            if (variant == 1) selected = selected.duplicate();
            if (variant == 2) selected = selected.slice();
            view = setCursor(selected);
            check(view.isDirect() && view.isReadOnly() == readOnly, "invalid direct-view fixture");
        }
    }

    private static byte[] jce(String mode, byte[] input, byte[] iv, boolean encrypt) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/" + mode + "/NoPadding");
        int direction = encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE;
        if (iv == null) cipher.init(direction, new SecretKeySpec(KEY, "AES"));
        else cipher.init(direction, new SecretKeySpec(KEY, "AES"), new IvParameterSpec(iv));
        return cipher.doFinal(input);
    }
    private static void providerKnownAnswers() throws Exception {
        equal(hex("f3eed1bdb5d2a03c064b5a7e3db181f8"),
                jce("ECB", Arrays.copyOf(PLAIN, 16), null, true), "JCE AES-256 ECB known answer");
        equal(CBC_CIPHER, jce("CBC", PLAIN, CBC_IV, true), "JCE CBC known answer");
        equal(PLAIN, jce("CBC", CBC_CIPHER, CBC_IV, false), "JCE CBC decrypt known answer");
        equal(CTR_CIPHER, jce("CTR", PLAIN, CTR_IV, true), "JCE CTR known answer");
    }
    private static byte[] xor(byte[] a, byte[] b) {
        byte[] out = a.clone();
        for (int i = 0; i < out.length; i++) out[i] ^= b[i];
        return out;
    }
    // Independent IGE oracle: JCE supplies AES; these are the IGE recurrences
    // C_i = AES(P_i xor C_{i-1}) xor P_{i-1}, and its inverse.
    // Neither expected bytes nor expected IVs are obtained from a native call.
    private static byte[] ige(byte[] input, boolean encrypt) throws Exception {
        byte[] previousCipher = Arrays.copyOfRange(IGE_IV, 0, 16);
        byte[] previousPlain = Arrays.copyOfRange(IGE_IV, 16, 32);
        byte[] out = new byte[input.length];
        for (int offset = 0; offset < input.length; offset += 16) {
            byte[] block = Arrays.copyOfRange(input, offset, offset + 16);
            byte[] transformed = jce("ECB", xor(block, encrypt ? previousCipher : previousPlain), null, encrypt);
            byte[] result = xor(transformed, encrypt ? previousPlain : previousCipher);
            System.arraycopy(result, 0, out, offset, 16);
            previousCipher = encrypt ? result : block;
            previousPlain = encrypt ? block : result;
        }
        return out;
    }
    private static byte[] initialIv(Op op) {
        return (op.kind == Kind.IGE ? IGE_IV : op.kind == Kind.CBC ? CBC_IV : CTR_IV).clone();
    }
    private static Boolean call(Op op, ByteBuffer buffer, byte[] key, byte[] iv,
                                boolean encrypt, boolean changeIv, int offset, int length) throws Exception {
        switch (op) {
            case UTIL_IGE:
                Method method = Utilities.class.getDeclaredMethod("aesIgeEncryption", ByteBuffer.class,
                        byte[].class, byte[].class, boolean.class, int.class, int.class);
                method.setAccessible(true);
                return (Boolean) method.invoke(null, buffer, key, iv, encrypt, offset, length);
            case UTIL_CBC:
                Utilities.aesCbcEncryption(buffer, key, iv, offset, length, encrypt ? 1 : 0);
                return null;
            case UTIL_CTR:
                Utilities.aesCtrDecryption(buffer, key, iv, offset, length);
                return null;
            case BRIDGE_IGE:
                return RustNativeBridge.nativeAesIgeDirect(buffer, key, iv, encrypt, changeIv, offset, length);
            case BRIDGE_CBC:
                return RustNativeBridge.nativeAesCbcDirect(buffer, key, iv, offset, length, encrypt);
            case BRIDGE_CTR:
                return RustNativeBridge.nativeAesCtrDirect(buffer, key, iv, offset, length);
            default: throw new AssertionError(op);
        }
    }
    private static void status(Op op, Boolean result, boolean expected, String label) {
        if (op.bridge) check(Boolean.valueOf(expected).equals(result), label + ": wrong boolean result");
        else check(result == null, label + ": Utilities must return void");
    }
    private static byte[] expectedIv(Op op, byte[] cipher, byte[] output, int length, boolean changeIv) {
        byte[] expected = initialIv(op);
        if (op.kind == Kind.IGE) {
            if (op.bridge) {
                if (changeIv) System.arraycopy(output, length - 16, expected, 0, 16);
            } else {
                System.arraycopy(cipher, length - 16, expected, 0, 16);
                System.arraycopy(PLAIN, length - 16, expected, 16, 16);
            }
        } else if (op.kind == Kind.CBC && op.bridge) {
            System.arraycopy(cipher, length - 16, expected, 0, 16);
        }
        return expected;
    }
    private static void cryptoCase(Op op, byte[] cipher, boolean encrypt, boolean changeIv,
                                   int length, int offset, int variant, boolean readOnly) throws Exception {
        byte[] input = Arrays.copyOf(encrypt ? PLAIN : cipher, length);
        byte[] output = Arrays.copyOf(encrypt ? cipher : PLAIN, length);
        Region region = new Region(input, offset, variant, readOnly);
        byte[] expected = bytes(region.owner);
        if (!readOnly) System.arraycopy(output, 0, expected, region.base + offset, length);
        byte[] key = KEY.clone();
        byte[] iv = initialIv(op);
        byte[] ivAfter = readOnly ? iv.clone() : expectedIv(op, cipher, output, length, changeIv);
        String label = op + " " + (encrypt ? "encrypt" : "decrypt") + " length=" + length
                + " offset=" + offset + " variant=" + variant + " readOnly=" + readOnly + " changeIv=" + changeIv;
        status(op, call(op, region.view, key, iv, encrypt, changeIv, offset, length), !readOnly, label);
        equal(expected, bytes(region.owner), label + ": owner bytes/padding");
        equal(ivAfter, iv, label + ": IV");
        equal(KEY, key, label + ": key");
        cursor(region.view, label);
    }
    private static void unchangedCrypto(Op op, ByteBuffer buffer, int offset, int length,
                                        boolean expected, String label) throws Exception {
        byte[] before = buffer == null ? null : bytes(buffer);
        byte[] key = KEY.clone();
        byte[] iv = initialIv(op);
        status(op, call(op, buffer, key, iv, true, true, offset, length), expected, label);
        if (buffer != null) {
            equal(before, bytes(buffer), label + ": view bytes");
            cursor(buffer, label);
        }
        equal(KEY, key, label + ": key");
        equal(initialIv(op), iv, label + ": IV");
    }
    private static void crypto(Op op) throws Exception {
        byte[] cipher = op.kind == Kind.IGE ? ige(PLAIN, true) : op.kind == Kind.CBC ? CBC_CIPHER : CTR_CIPHER;
        if (op.kind == Kind.IGE) equal(PLAIN, ige(cipher, false), "independent IGE inverse");
        int[] lengths = op.kind == Kind.CTR ? new int[] {1, 15, 16, 17, 37, 64} : new int[] {16, 64};
        boolean[] changes = op == Op.BRIDGE_IGE ? new boolean[] {false, true} : new boolean[] {true};
        // Writable controls run before rejection cases; round trips alone are not an oracle.
        for (boolean encrypt : new boolean[] {true, false}) {
            for (boolean changeIv : changes) {
                for (int length : lengths) {
                    for (int offset : new int[] {0, 5}) {
                        cryptoCase(op, cipher, encrypt, changeIv, length, offset, offset == 0 ? 0 : 1, false);
                    }
                }
                for (int variant = 0; variant < 3; variant++) {
                    cryptoCase(op, cipher, encrypt, changeIv, op.kind == Kind.CTR ? 37 : 64, 5, variant, true);
                }
            }
        }
        Region region = new Region(PLAIN, 5, 1, false);
        byte[] ownerBefore = bytes(region.owner);
        for (int[] range : new int[][] {{-1, 16}, {0, -1}, {region.view.capacity() - 1, 16},
                                      {Integer.MAX_VALUE, 16}, {16, 0x7ffffff0}}) {
            unchangedCrypto(op, region.view, range[0], range[1], false, op + " invalid range");
        }
        if (op.kind != Kind.CTR) unchangedCrypto(op, region.view, 5, 15, false, op + " partial block");
        equal(ownerBefore, bytes(region.owner), op + " rejected owner guards");
        unchangedCrypto(op, setCursor(ByteBuffer.wrap(PLAIN.clone())), 0, 64, false, op + " heap");
        unchangedCrypto(op, null, 0, 64, false, op + " null");
        for (boolean readOnly : new boolean[] {false, true}) {
            Region empty = new Region(PLAIN, 5, 2, readOnly);
            byte[] before = bytes(empty.owner);
            unchangedCrypto(op, empty.view, empty.view.capacity(), 0, !readOnly, op + " zero length");
            equal(before, bytes(empty.owner), op + " zero-length owner guards");
        }
    }

    private static final int[] ORDER0 = {3, 4, 5, 2, 6, 1, 0, 7};
    private static final int[] ORDER1 = {3, 2, 4, 5, 6, 1, 0, 7};
    private static byte[] dialogs(int mode, boolean sorted) {
        ByteBuffer packed = ByteBuffer.allocate(8 * 24).order(ByteOrder.LITTLE_ENDIAN);
        int min = Integer.MIN_VALUE;
        // folder, pinned, unread, pinnedNum. All entries request unread sorting.
        int[][] fields = {{0, 0, 0, min}, {0, 0, 1, min}, {0, 1, 0, 3}, {1, 0, 0, min},
                          {0, 1, 0, 9}, {0, 1, 1, 9}, {0, 0, 1, min}, {0, 0, 0, min}};
        long[] dates = {100, 50, 500, 1, 2, 900, 80, 100};
        for (int i = 0; i < fields.length; i++) {
            int at = i * 24;
            packed.putInt(at, i);
            packed.put(at + 4, (byte) fields[i][0]);
            packed.put(at + 5, (byte) fields[i][1]);
            packed.put(at + 6, (byte) fields[i][2]);
            packed.put(at + 7, (byte) 1);
            packed.putInt(at + 8, fields[i][3]);
            packed.putInt(at + 12, 0x5a5a5a5a);
            packed.putLong(at + 16, dates[i]);
        }
        byte[] result = packed.array().clone();
        if (sorted) {
            int[] order = mode == 0 ? ORDER0 : ORDER1;
            for (int i = 0; i < order.length; i++) {
                System.arraycopy(packed.array(), order[i] * 24, result, i * 24, 24);
            }
        }
        return result;
    }
    private static void unchangedSort(ByteBuffer buffer, int count, boolean expected, String label) {
        byte[] before = buffer == null ? null : bytes(buffer);
        check(RustEventDispatcher.nativeSortDialogsBuffer(buffer, count, 0) == expected, label + ": result");
        if (buffer != null) {
            equal(before, bytes(buffer), label + ": bytes");
            cursor(buffer, label);
        }
    }
    private static void sort() {
        for (int mode : new int[] {0, 1}) {
            int[] order = mode == 0 ? ORDER0 : ORDER1;
            for (boolean sorted : new boolean[] {false, true}) {
                for (int variant = 0; variant < 3; variant++) {
                    for (boolean readOnly : new boolean[] {false, true}) {
                        Region region = new Region(dialogs(mode, sorted), 0, variant, readOnly);
                        byte[] expected = bytes(region.owner);
                        if (!readOnly) {
                            ByteBuffer output = ByteBuffer.wrap(expected).order(ByteOrder.LITTLE_ENDIAN);
                            for (int i = 0; i < order.length; i++) output.putInt(region.base + i * 4, order[i]);
                        }
                        String label = "sort mode=" + mode + " sorted=" + sorted + " variant=" + variant + " readOnly=" + readOnly;
                        check(RustEventDispatcher.nativeSortDialogsBuffer(region.view, 8, mode) == !readOnly, label + ": result");
                        equal(expected, bytes(region.owner), label + ": owner bytes/padding");
                        cursor(region.view, label);
                    }
                }
            }
        }
        Region shortBuffer = new Region(Arrays.copyOf(dialogs(0, false), 191), 0, 1, false, 0);
        byte[] shortOwner = bytes(shortBuffer.owner);
        unchangedSort(shortBuffer.view, 8, false, "short sort buffer");
        equal(shortOwner, bytes(shortBuffer.owner), "short sort owner guards");
        unchangedSort(setCursor(ByteBuffer.wrap(dialogs(0, false))), 8, false, "heap sort buffer");
        unchangedSort(null, 8, true, "null sort buffer preserves no-op success");
        for (boolean readOnly : new boolean[] {false, true}) {
            Region region = new Region(dialogs(0, false), 0, 2, readOnly);
            byte[] before = bytes(region.owner);
            unchangedSort(region.view, 0, true, "zero sort count");
            unchangedSort(region.view, -1, true, "negative sort count");
            unchangedSort(region.view, Integer.MAX_VALUE, false, "huge sort count");
            // A single record's original index already occupies the output prefix.
            unchangedSort(region.view, 1, !readOnly, "single sort record");
            equal(before, bytes(region.owner), "sort boundary owner guards");
        }
    }

    public static void main(String[] args) throws Exception {
        check(args.length == 2, "expected library path and case");
        System.load(args[0]);
        System.out.println("Checking JNI writable-buffer group " + args[1]);
        if (args[1].equals("sort")) sort();
        else {
            providerKnownAnswers();
            crypto(Op.valueOf(args[1]));
        }
        System.out.println("PASS " + args[1]);
    }
}
