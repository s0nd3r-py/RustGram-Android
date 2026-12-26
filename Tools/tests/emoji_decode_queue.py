#!/usr/bin/env python3
"""Exercise production emoji lookups, delayed transitions and decode scheduling in CI."""
from pathlib import Path
import subprocess
import tempfile

JAVA = Path(__file__).resolve().parents[2] / "TMessagesProj/src/main/java/org/telegram"
components = JAVA / "ui/Components"
drawable = (components / "AnimatedEmojiDrawable.java").read_text(encoding="utf-8")
window = (components / "Reactions/CustomEmojiReactionsWindow.java").read_text(encoding="utf-8")
controller = (JAVA / "messenger/MediaDataController.java").read_text(encoding="utf-8")


def section(start, end, source=drawable):
    first = source.index(start)
    return source[first:source.index(end, first)]


# Exercise the real batching, lookup, retry, and drawable subscription code.
# Drive queues explicitly so a missing or unbounded RPC fails deterministically.
documents = r'''
import java.util.*;
class AnimatedEmojiDrawable {
    static class TLRPC {
        static class Document {
            long id;
            Document(long id) { this.id = id; }
            static Document TLdeserialize(NativeByteBuffer b, int tag, boolean strict) { return b.document; }
        }
        static class TL_documentEmpty extends Document { TL_documentEmpty(long id) { super(id); } }
        static class TL_messages_getCustomEmojiDocuments { ArrayList<Long> document_id; }
    }
    static class Vector {
        ArrayList<Object> objects = new ArrayList<>();
        Vector(Object... rows) { Collections.addAll(objects, rows); }
    }
    static class AndroidUtilities {
        static Queue<Runnable> tasks = new ArrayDeque<>();
        static void runOnUIThread(Runnable r) { tasks.add(r); }
        static void drain() {
            for (int i = 0; !tasks.isEmpty(); ++i) {
                if (i > 20) throw new AssertionError("UI loop");
                tasks.remove().run();
            }
        }
    }
    static class NotificationCenter {
        static NotificationCenter getInstance(int account) { return new NotificationCenter(); }
        void doOnIdle(Runnable r) { r.run(); }
    }
    static class Looper {
        static Looper getMainLooper() { return new Looper(); }
        Thread getThread() { return Thread.currentThread(); }
    }
    static class BuildVars { static boolean DEBUG_VERSION = true; }
    static class FileLog { static void e(Object... args) { throw new AssertionError(Arrays.toString(args)); } }
    static class TextUtils { static String join(String separator, Object ids) { return ids.toString(); } }
    static class SQLiteException extends Exception {}
    static class NativeByteBuffer {
        TLRPC.Document document;
        int readInt32(boolean strict) { return 1; }
        void reuse() { released++; }
    }
    static int released, disposed;
    static class SQLiteCursor {
        boolean next() { return !rows.isEmpty(); }
        NativeByteBuffer byteBufferValue(int i) {
            NativeByteBuffer b = new NativeByteBuffer(); b.document = rows.remove(); return b;
        }
        void dispose() { disposed++; }
    }
    static Queue<TLRPC.Document> rows = new ArrayDeque<>();
    static class SQLiteDatabase {
        SQLiteCursor queryFinalized(String sql) throws SQLiteException {
            if (broken) throw new SQLiteException();
            return new SQLiteCursor();
        }
    }
    static boolean broken, closed;
    static int errors;
    static class MessagesStorage {
        static MessagesStorage getInstance(int account) { return new MessagesStorage(); }
        SQLiteDatabase getDatabase() { return closed ? null : new SQLiteDatabase(); }
        MessagesStorage getStorageQueue() { return this; }
        void postRunnable(Runnable r) { r.run(); }
        void checkSQLException(Throwable e) { errors++; }
    }
    interface Reply { void run(Object result, Object error); }
    static Reply pending;
    static List<Long> ids;
    static class ConnectionsManager {
        static ConnectionsManager getInstance(int account) {
            if (account != 2) throw new AssertionError("foreign request");
            return new ConnectionsManager();
        }
        void sendRequest(TLRPC.TL_messages_getCustomEmojiDocuments req, Reply callback) {
            if (pending != null) throw new AssertionError("duplicate request");
            pending = callback; ids = List.copyOf(req.document_id);
        }
    }
    static void expect(Long... expected) {
        AndroidUtilities.drain();
        if (expected.length == 0 ? pending != null : pending == null || ids.size() != expected.length
                || !ids.containsAll(Arrays.asList(expected))) throw new AssertionError("expected " + Arrays.toString(expected));
    }
    static void reply(Object value, Object error) {
        Reply callback = pending; pending = null; callback.run(value, error); AndroidUtilities.drain();
    }
    static List<Object> stored = new ArrayList<>();
    static void updateLiteModeValues() {}
''' + section('    public interface ReceivedDocument', '        private void putToStorage(') + r'''
        private void putToStorage(ArrayList<Object> objects) { stored.addAll(objects); }
''' + section('        public void processDocuments(', '        public TLRPC.InputStickerSet findStickerSet(') + r'''
    }
    static class View {}
    static class SelectAnimatedEmojiDialog { static class EmojiListView extends View {} }
    int currentAccount, cacheType, paints;
    String absolutePath;
    long documentId;
    TLRPC.Document document;
    boolean preloading;
    ArrayList<View> views;
    void updateSize() {}
    void updateAttachState() {}
    void initDocument(boolean force) { if (document != null) paints++; }
    static class Media {
        int currentAccount = 2, reactionsVersion, reactionsUpdateDate, reactionsUpdateHash;
        boolean reactionsCacheGenerated;
        Object reactionsLoad;
        final java.util.concurrent.atomic.AtomicInteger emojiThemeGeneration = new java.util.concurrent.atomic.AtomicInteger();
        final List<Object> defaultEmojiThemes = new ArrayList<>();
        List<Object> reactionsList = new ArrayList<>(), enabledReactionsList = new ArrayList<>(), reactionsMap = new ArrayList<>();
''' + section('    public void cleanup() {', '        for (int a = 0; a < recentStickers.length; a++)', controller) + r'''
        }
    }
''' + section('    public AnimatedEmojiDrawable(int cacheType, int currentAccount, long documentId)',
              '    public AnimatedEmojiDrawable(int cacheType, int currentAccount, @NonNull') + section(
              '    public void addView(View callback)', '    public void addView(AnimatedEmojiSpan.') + r'''
    public static void main(String[] args) {
        var fetcher = getDocumentFetcher(2);
        var first = new AnimatedEmojiDrawable(3, 2, 11L);
        var second = new AnimatedEmojiDrawable(4, 2, 11L, null);
        first.addView(new View());
        fetcher.fetchDocument(11L, null);
        expect(11L);
        Reply failed = pending;
        reply(null, new Object());
        expect();
        first.views.clear();
        first.addView(new View());
        second.addView(new View());
        expect(11L);
        failed.run(new Vector(new TLRPC.Document(11)), null);
        expect(11L);
        var a = new TLRPC.Document(11);
        reply(new Vector(a), null);
        if (first.document != a || second.document != a || first.paints != 1 || second.paints != 1)
            throw new AssertionError("retry missed a drawable or accepted a stale result");

        var b = new TLRPC.Document(12);
        var c = new TLRPC.Document(13);
        rows.add(b); rows.add(new TLRPC.TL_documentEmpty(13));
        List<TLRPC.Document> got = new ArrayList<>();
        for (long id = 11; id <= 14; id++) fetcher.fetchDocument(id, got::add);
        expect(13L, 14L);
        if (!got.equals(List.of(a, b)) || released != 2 || disposed != 3) throw new AssertionError("cache hits");
        reply(new Vector(c, new TLRPC.TL_documentEmpty(14), new TLRPC.Document(99)), null);
        expect(14L);
        reply(new Vector(), null);
        expect();
        if (!stored.equals(List.of(a, c)) || !got.equals(List.of(a, b, c))) throw new AssertionError("partial vector");
        closed = true;
        fetcher.fetchDocument(14, got::add);
        expect(14L);
        reply(new Object(), null);
        expect();
        closed = false; broken = true;
        fetcher.fetchDocument(14, got::add);
        expect(14L);
        var d = new TLRPC.Document(14);
        reply(new Vector(d), null);
        if (errors != 1 || !got.equals(List.of(a, b, c, d))) throw new AssertionError("SQL fallback or stale subscriber");
        broken = false;
        var other = getDocumentFetcher(1);
        fetcher.fetchDocument(15, got::add);
        expect(15L);
        Reply oldSession = pending;
        pending = null; // Transport cleanup can suppress completion entirely.
        new Media().cleanup();
        getDocumentFetcher(2).fetchDocument(15, got::add);
        expect(15L);
        oldSession.run(new Vector(new TLRPC.Document(15)), null);
        expect(15L);
        var e = new TLRPC.Document(15);
        reply(new Vector(e), null);
        if (getDocumentFetcher(1) != other || !got.equals(List.of(a, b, c, d, e)) || !stored.equals(List.of(a, c, d, e)))
            throw new AssertionError("old account callback crossed cleanup or another account was reset");
    }
}
'''

delayed_open = section('        reactionsContainerLayout.prepareAnimation(true);',
                       '        if (type != TYPE_MESSAGE_EFFECTS)', window)
pending_transition = section('    public boolean transition;', '    private void createTransition(', window)
detach = section('                super.onDetachedFromWindow();', '                Bulletin.removeDelegate(this);', window)
SOURCES = {
    "WindowOpenTest.java": """
package org.telegram;
import android.view.View;
import org.telegram.ui.Components.Reactions.HwEmojis;
class WindowBase { protected void onDetachedFromWindow() {} }
class WindowOpenTest extends WindowBase {
    static class AndroidUtilities {
        static Runnable delayed;
        static void runOnUIThread(Runnable task, long delay) { delayed = task; }
    }
    final WindowOpenTest reactionsContainerLayout = this, windowView = this, containerView = this;
    final WindowOpenTest notificationsLocker = this, selectAnimatedEmojiDialog = this;
    Runnable pendingEnter;
    int unlocks;
    void unlock() { unlocks++; }
    void switchLayerType(boolean enabled) {}
    void setEnterAnimationInProgress(boolean enabled) {}
    protected void onDetachedFromWindow() {
""" + detach + """
    }
""" + pending_transition + """
    boolean dismissed, isShowing, preparing, attached = true;
    boolean isAttachedToWindow() { return attached; }
    void invalidate() {}
    void prepareAnimation(boolean active) { preparing = active; }
    void createTransition(boolean enter) { HwEmojis.enableHw(); }
    void schedule() {
""" + delayed_open + """
    }
    public static void main(String[] args) {
        for (int scenario = 0; scenario < 3; scenario++) {
            var picker = new WindowOpenTest();
            picker.schedule();
            picker.dismissed = scenario == 0;
            picker.attached = scenario != 1;
            AndroidUtilities.delayed.run();
            if (picker.preparing || picker.isShowing != (scenario == 2) || HwEmojis.isHwEnabled() != picker.isShowing)
                throw new AssertionError("late transition changed redraw state after dismissal or detach");
            HwEmojis.disableHw();
        }
        var picker = new WindowOpenTest();
        View first = new View();
        Runnable abandoned = () -> { throw new AssertionError("detached picker started"); };
        HwEmojis.prepare(picker.pendingEnter = abandoned, false);
        HwEmojis.enableHw();
        HwEmojis.grab(first);
        picker.onDetachedFromWindow();
        picker.onDetachedFromWindow();
        HwEmojis.exec();
        if (first.invalidations != 1 || picker.unlocks != 1 || HwEmojis.isHwEnabledOrPreparing())
            throw new AssertionError("detach before first draw blocked invalidations");
        picker.pendingEnter = abandoned;
        int[] starts = {0};
        HwEmojis.prepare(() -> starts[0]++, false);
        HwEmojis.enableHw();
        picker.onDetachedFromWindow();
        HwEmojis.exec();
        if (starts[0] != 1 || !HwEmojis.isHwEnabled()) throw new AssertionError("cancelled another picker");
        HwEmojis.disableHw();
    }
}
""",
    "AnimatedEmojiDrawable.java": documents,
    "View.java": """
package android.view;
public class View {
    public int invalidations;
    public void invalidate() { invalidations++; }
}
""",
    "SharedConfig.java": """
package org.telegram.messenger;
public class SharedConfig {
    public static final int PERFORMANCE_CLASS_HIGH = 2;
    public static int getDevicePerformanceClass() { return 1; }
}
""",
    "FileLog.java": """
package org.telegram.messenger;
public class FileLog {
    public static void e(Throwable error) { throw new AssertionError(error); }
}
""",
    "ImageLoader.java": """
package org.telegram.messenger;
import org.telegram.DispatchQueuePriority;
public class ImageLoader {
    private static final ImageLoader INSTANCE = new ImageLoader();
    private final DispatchQueuePriority queue = new DispatchQueuePriority("cacheOutQueue");
    public static ImageLoader getInstance() { return INSTANCE; }
    public DispatchQueuePriority getCacheOutQueue() { return queue; }
}
""",
    "EmojiDecodeQueueTest.java": """
package org.telegram;
import android.view.View;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.telegram.messenger.ImageLoader;
import org.telegram.ui.Components.Reactions.HwEmojis;

public class EmojiDecodeQueueTest {
    private static final DispatchQueuePriority queue = ImageLoader.getInstance().getCacheOutQueue();

    private static void expectProgress(String phase) throws InterruptedException {
        CountDownLatch done = new CountDownLatch(2);
        queue.postRunnable(done::countDown, 1);
        queue.postRunnable(done::countDown, 0);
        if (!done.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Shared decode queue stalled " + phase);
        }
    }

    public static void main(String[] args) throws InterruptedException {
        try {
            expectProgress("before opening");
            HwEmojis.beforePreparing();
            // A dismissed picker may never draw or start its animator.
            expectProgress("while waiting for the first draw");
            int[] starts = {0};
            HwEmojis.prepare(() -> starts[0]++, true);
            HwEmojis.enableHw();
            expectProgress("during the hardware transition");
            HwEmojis.exec();
            HwEmojis.exec();
            if (starts[0] != 1 || !HwEmojis.isCascade()) throw new AssertionError("animation start");
            View first = new View(), second = new View();
            if (!HwEmojis.grab(first) || !HwEmojis.grabIfWeakDevice(first, second)
                    || first.invalidations != 0 || second.invalidations != 0) {
                throw new AssertionError("expected deferred invalidation");
            }
            HwEmojis.disableHw();
            HwEmojis.disableHw();
            if (first.invalidations != 1 || second.invalidations != 1 || HwEmojis.isHwEnabledOrPreparing()) {
                throw new AssertionError("expected one redraw per captured view");
            }
        } finally {
            queue.resume();
            queue.threadPoolExecutor.shutdown();
        }
    }
}
""",
}

with tempfile.TemporaryDirectory(prefix="rustgram-emoji-queue-") as directory:
    for name, source in SOURCES.items():
        (Path(directory) / name).write_text(source, encoding="utf-8")
    subprocess.run([
        "javac", "-encoding", "UTF-8", "-d", directory, *SOURCES,
        str(JAVA / "DispatchQueuePriority.java"), str(JAVA / "ui/Components/Reactions/HwEmojis.java"),
    ], cwd=directory, check=True, timeout=60)
    subprocess.run(["java", "-cp", directory, "org.telegram.EmojiDecodeQueueTest"],
                   check=True, timeout=30)
    subprocess.run(["java", "-cp", directory, "AnimatedEmojiDrawable"], check=True, timeout=30)
    subprocess.run(["java", "-cp", directory, "org.telegram.WindowOpenTest"], check=True, timeout=30)
