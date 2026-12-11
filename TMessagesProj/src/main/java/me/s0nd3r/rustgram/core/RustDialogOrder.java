package me.s0nd3r.rustgram.core;

import java.nio.ByteBuffer;
import java.util.ArrayList;

/** Applies the native dialog order without allocating an Object[] snapshot. */
public final class RustDialogOrder {
    private RustDialogOrder() {}

    public static <T> boolean apply(ArrayList<T> dialogs, ByteBuffer order) {
        final int count = dialogs.size();
        // Native sort uses 24 bytes per entry. Its output occupies four bytes;
        // the following bytes are available as validation scratch.
        if (order.isReadOnly() || count > order.limit() / 5) {
            return false;
        }
        boolean unchanged = true;
        for (int i = 0; i < count; i++) {
            if (order.getInt(i * 4) != i) {
                unchanged = false;
                break;
            }
        }
        if (unchanged) {
            return true;
        }
        final int scratch = count * 4;
        for (int i = 0; i < count; i++) {
            order.put(scratch + i, (byte) 0);
        }
        // Validate before changing any references, so the Java fallback always
        // receives the original list if a native result is invalid.
        for (int i = 0; i < count; i++) {
            final int source = order.getInt(i * 4);
            if (source < 0 || source >= count || order.get(scratch + source) != 0) {
                return false;
            }
            order.put(scratch + source, (byte) 1);
        }
        for (int i = 0; i < count; i++) {
            if (order.getInt(i * 4) == i) {
                continue;
            }
            final T original = dialogs.get(i);
            int target = i;
            int source;
            while ((source = order.getInt(target * 4)) != i) {
                dialogs.set(target, dialogs.get(source));
                order.putInt(target * 4, target);
                target = source;
            }
            dialogs.set(target, original);
            order.putInt(target * 4, target);
        }
        return true;
    }
}
