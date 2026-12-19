import java.util.ArrayList;
import java.util.List;

/** Host copy of the pre-migration DialogFilter.includesDialog reference. */
public final class DialogRulesJavaReferenceTest {
    private static final int CONTACTS = 0x01;
    private static final int NON_CONTACTS = 0x02;
    private static final int GROUPS = 0x04;
    private static final int CHANNELS = 0x08;
    private static final int BOTS = 0x10;
    private static final int EXCLUDE_MUTED = 0x20;
    private static final int EXCLUDE_READ = 0x40;
    private static final int EXCLUDE_ARCHIVED = 0x80;

    private static final class Dialog {
        final long id;
        final int folder;
        final boolean muted;
        final int mentions;
        final int unread;
        final boolean unreadMark;
        final int kind;
        final boolean collapsed;

        Dialog(long id, int folder, boolean muted, int mentions, int unread, boolean unreadMark, int kind, boolean collapsed) {
            this.id = id;
            this.folder = folder;
            this.muted = muted;
            this.mentions = mentions;
            this.unread = unread;
            this.unreadMark = unreadMark;
            this.kind = kind;
            this.collapsed = collapsed;
        }
    }

    private static boolean includes(Dialog d, int flags, long[] never, long[] always) {
        for (long id : never) if (id == d.id) return false;
        for (long id : always) if (id == d.id) return true;
        if (d.folder != 0 && (flags & EXCLUDE_ARCHIVED) != 0) return false;
        if ((flags & EXCLUDE_MUTED) != 0 && d.muted && d.mentions == 0
                || (flags & EXCLUDE_READ) != 0 && d.unread == 0 && !d.unreadMark && d.mentions == 0) return false;
        switch (d.kind) {
            case 1: return (flags & CONTACTS) != 0;
            case 2: return (flags & NON_CONTACTS) != 0;
            case 3: return (flags & BOTS) != 0;
            case 4: return (flags & (CONTACTS | NON_CONTACTS | GROUPS | CHANNELS | BOTS))
                    == (CONTACTS | NON_CONTACTS | GROUPS | CHANNELS | BOTS);
            case 5: return !d.collapsed && (flags & CHANNELS) != 0;
            case 6: return !d.collapsed && (flags & GROUPS) != 0;
            default: return false;
        }
    }

    public static void main(String[] args) {
        Dialog[] dialogs = {
                new Dialog(1, 0, false, 0, 1, false, 1, false),
                new Dialog(4, 0, true, 1, 0, false, 5, false),
                new Dialog(5, 1, false, 0, 0, true, 6, false),
                new Dialog(6, 0, false, 0, 0, false, 6, true),
                new Dialog(7, 0, false, 0, 0, false, 4, false),
                new Dialog(8, 1, true, 0, 0, false, 1, false),
                new Dialog(9, 0, false, 0, 0, false, 0, false)
        };
        StringBuilder bits = new StringBuilder();
        for (int flags = 0; flags <= 0x7ff; flags++) {
            long[] never = {8, 5};
            long[] always = {8, 9};
            for (Dialog dialog : dialogs) bits.append(includes(dialog, flags, never, always) ? '1' : '0');
        }
        System.out.println("STAGE3_MASK=" + bits);

        // Stable input order is the caller's contract; rule evaluation never sorts rows.
        List<Long> ties = new ArrayList<>();
        for (Dialog dialog : dialogs) if (includes(dialog, 0x1f, new long[0], new long[0])) ties.add(dialog.id);
        if (!ties.equals(java.util.Arrays.asList(1L, 4L, 5L, 7L, 8L))) throw new AssertionError("stable mask order: " + ties);
    }
}
