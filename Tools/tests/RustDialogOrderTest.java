import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Random;

import me.s0nd3r.rustgram.core.RustDialogOrder;

/** Run with javac/java; this integration helper has no Android dependency. */
public final class RustDialogOrderTest {
    public static void main(String[] args) {
        Random random = new Random(0x52555354);
        for (int count : new int[]{0, 1, 2, 3, 16, 257, 4096}) {
            ByteBuffer buffer = ByteBuffer.allocateDirect(count * 24).order(ByteOrder.LITTLE_ENDIAN);
            ArrayList<Integer> permutation = new ArrayList<>();
            ArrayList<Object> original = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                permutation.add(i);
                original.add(new Object());
            }
            for (int pass = 0; pass < 30; pass++) {
                Collections.shuffle(permutation, random);
                ArrayList<Object> actual = new ArrayList<>(original);
                for (int i = 0; i < count; i++) {
                    buffer.putInt(i * 4, permutation.get(i));
                }
                if (!RustDialogOrder.apply(actual, buffer)) {
                    throw new AssertionError("Valid native order rejected");
                }
                for (int i = 0; i < count; i++) {
                    if (actual.get(i) != original.get(permutation.get(i))) {
                        throw new AssertionError("Lost or reordered dialog at " + i);
                    }
                }
            }
        }
        for (int[] invalid : new int[][]{{0, 0, 2}, {-1, 1, 2}, {3, 1, 2}}) {
            ByteBuffer buffer = ByteBuffer.allocateDirect(72).order(ByteOrder.LITTLE_ENDIAN);
            ArrayList<Integer> dialogs = new ArrayList<>();
            Collections.addAll(dialogs, 10, 20, 30);
            ArrayList<Integer> snapshot = new ArrayList<>(dialogs);
            for (int i = 0; i < invalid.length; i++) {
                buffer.putInt(i * 4, invalid[i]);
            }
            if (RustDialogOrder.apply(dialogs, buffer) || !dialogs.equals(snapshot)) {
                throw new AssertionError("Invalid native order changed the Java fallback list");
            }
        }
        ArrayList<Integer> dialogs = new ArrayList<>();
        Collections.addAll(dialogs, 1, 2, 3);
        ByteBuffer tooShort = ByteBuffer.allocateDirect(72);
        tooShort.limit(12);
        if (RustDialogOrder.apply(dialogs, tooShort)) {
            throw new AssertionError("Insufficient validation scratch accepted");
        }
        System.out.println("Rust dialog permutation tests passed");
    }
}
