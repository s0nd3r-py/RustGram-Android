package me.s0nd3r.rustgram.features;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.function.ToLongFunction;

/** UI-thread order, scoped to the signed-in user. Never changes TL pin flags. */
public final class LocalDialogPins {
    private final ArrayList<Long> order = new ArrayList<>();
    private final HashSet<Long> membership = new HashSet<>();

    public LocalDialogPins(String saved) {
        if (saved.isEmpty()) return;
        for (String token : saved.split(",")) {
            try {
                long id = Long.parseLong(token);
                if (id != 0 && membership.add(id)) order.add(id);
            } catch (NumberFormatException ignored) {
                // A malformed entry should not hide the remaining pins.
            }
        }
    }

    public boolean contains(long id) {
        return !order.isEmpty() && membership.contains(id);
    }

    public boolean set(long id, boolean pin) {
        if (id == 0) return false;
        if (pin) {
            if (!membership.add(id)) return false;
            order.add(0, id);
        } else {
            if (!membership.remove(id)) return false;
            order.remove(Long.valueOf(id));
        }
        return true;
    }

    public void swap(long first, long second) {
        Collections.swap(order, order.indexOf(first), order.indexOf(second));
    }

    public String encode() {
        StringBuilder result = new StringBuilder();
        for (long id : order) {
            if (result.length() > 0) result.append(',');
            result.append(id);
        }
        return result.toString();
    }

    /** Apply after the standard Rust/Java sort, preserving the folder and promo header. */
    public <T> void apply(List<T> rows, int header, ToLongFunction<T> id) {
        if (order.isEmpty() || rows.size() <= header) return;
        HashMap<Long, T> found = new HashMap<>();
        int write = header;
        for (int i = header; i < rows.size(); i++) {
            T row = rows.get(i);
            long did = id.applyAsLong(row);
            if (contains(did)) {
                found.put(did, row);
            } else {
                if (write != i) rows.set(write, row);
                write++;
            }
        }
        if (found.isEmpty()) return;
        rows.subList(write, rows.size()).clear();
        ArrayList<T> pinned = new ArrayList<>(found.size());
        for (long did : order) {
            T row = found.get(did);
            if (row != null) pinned.add(row);
        }
        rows.addAll(header, pinned);
    }

    /** Load all local pins alongside the first ordinary page. Keep subsequent offsets in server order. */
    public String page(int offset, int count) {
        if (order.isEmpty() || offset != 0) return "";
        return "d.folder_id = 0 AND (d.did IN (SELECT did FROM dialogs WHERE folder_id = 0"
                + " ORDER BY pinned DESC, date DESC LIMIT " + count + ") OR d.did IN (" + encode() + "))"
                + " ORDER BY d.pinned DESC, d.date DESC";
    }
}
