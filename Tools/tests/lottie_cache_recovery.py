#!/usr/bin/env python3
"""Drive production sticker cache I/O and RLottie frame selection with host codecs."""
from pathlib import Path
import subprocess
import tempfile


java = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java/org/telegram'
utils = java / 'messenger/utils'
drawable = (java / 'ui/Components/RLottieDrawable.java').read_text()


def section(start, end):
    first = drawable.index(start)
    return drawable[first:drawable.index(end, first)]


def production_class(name):
    source = (utils / (name + '.java')).read_text()
    return source[source.index('public class '):].replace('public class ', 'class ', 1)


source = r'''
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

class StickerTest {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    public static void main(String[] args) throws Exception {
        FileLoader.root = new File(args[0]);
        BitmapsCache.incrementTaskCounter(); // another sticker already queued, keep shared slots
        RLottieDrawable d = new RLottieDrawable();
        BitmapsCache cache = d.bitmapsCache;
        Bitmap target = new Bitmap();
        // The second render fails before the first compression job starts.
        RLottieNative.failAt = 1;
        d.load(false);
        check(!CountDownLatch.stranded, "compression stranded the shared generator");
        check(d.scheduled == 1 && !d.generatingCache, "single frame stranded after cache failure");
        check(!cache.isCreated() && !cache.cacheExist(), "published a partial cache");
        d.load(true);
        check(d.bitmap.value == 42 && d.scheduled == 1, "no direct frame after failed generation");

        // A failed last compression must also leave an incomplete file and free its slot.
        RLottieNative.failAt = -1;
        for (int mode = 1; mode <= 2; mode++) {
            Bitmap.compressFailure = mode;
            d = new RLottieDrawable();
            d.load(false);
            check(!CountDownLatch.stranded && !d.bitmapsCache.cacheExist(), "failed compression committed");
        }
        // Reuse the same slots and deliver cache completion before the no-frame callback.
        Bitmap.compressFailure = 0;
        d = new RLottieDrawable();
        d.load(false, true);
        check(d.scheduled == 1 && d.bitmapsCache.isCreated(), "cold icon never rescheduled");
        d.load(true);
        check(d.bitmap.value == 42 && d.nativePtr == null, "healthy cache bypassed");
        cache = d.bitmapsCache;
        for (int mode = 1; mode <= 4; mode++) {
            BitmapFactory.mode = mode;
            target.config = mode == 4 ? Bitmap.Config.ALPHA_8 : Bitmap.Config.ARGB_8888;
            check(cache.getFrame(0, target) == BitmapsCache.FRAME_RESULT_NO_FRAME,
                    "stale pixels reported as decoded, mode " + mode);
            check(cache.options.inBitmap == null, "decoder retained target");
        }
        BitmapFactory.mode = 0;
        check(cache.getFrame(0, target) == 0 && target.value == 42, "valid alpha decode");
        try (RandomAccessFile f = new RandomAccessFile(cache.file, "rw")) { f.setLength(5); }
        d.currentFrame = 2;
        d.shouldLimitFps = true;
        d.load(true);
        check(d.bitmap.value == 44 && d.nativePtr != null, "EOF lost original frame index");
        RLottieNative.failAt = 2;
        d.load(false);
        check(d.scheduled == 1 && !d.generatingCache, "failed fallback retried forever");
    }
}

// Run queued compression only when the generator joins it. Four CPUs give two slots.
class ThreadPoolExecutor extends java.util.concurrent.ThreadPoolExecutor {
    static Queue<Runnable> jobs = new ArrayDeque<>();
    ThreadPoolExecutor(int a, int b, long c, TimeUnit u, BlockingQueue<Runnable> q) { super(a,b,c,u,q); }
    public void execute(Runnable r) { jobs.add(r); }
}
class CountDownLatch extends java.util.concurrent.CountDownLatch {
    static boolean stranded;
    CountDownLatch(int n) { super(n); }
    public void await() throws InterruptedException {
        while (!ThreadPoolExecutor.jobs.isEmpty()) ThreadPoolExecutor.jobs.remove().run();
        if (getCount() != 0) {
            stranded = true;
            throw new AssertionError("unfinished compression");
        }
    }
}
class Bitmap {
    enum Config { ALPHA_8, ARGB_8888 }
    enum CompressFormat { PNG, WEBP }
    Config config = Config.ARGB_8888;
    int value;
    static int compressFailure;
    boolean recycled;
    void recycle() { recycled = true; }
    boolean isRecycled() { return recycled; }
    Config getConfig() { return config; }
    int getWidth() { return 4; }
    int getHeight() { return 4; }
    static Bitmap createBitmap(int w, int h, Config c) { return new Bitmap(); }
    boolean compress(CompressFormat f, int q, ImmutableByteArrayOutputStream out) {
        StickerTest.check(!recycled, "recycled shared slot");
        out.write(value);
        if (value == 44 && compressFailure == 1) return false;
        if (value == 44 && compressFailure == 2) throw new IllegalStateException();
        return true;
    }
}
class BitmapFactory {
    static class Options { Bitmap inBitmap; }
    static int mode;
    static Bitmap decodeByteArray(byte[] b, int off, int len, Options o) {
        if (mode == 1) return null;
        if (mode == 2) return new Bitmap();
        if (mode == 3) throw new IllegalArgumentException();
        o.inBitmap.value = b[off];
        return o.inBitmap;
    }
}
class RLottieNative {
    static int failAt;
    static RLottieNative createFromFile(Object... args) { return new RLottieNative(); }
    int getFrameCount() { return 3; }
    int getFrame(int index, Bitmap b, boolean clear) {
        if (index == failAt) return -5;
        b.value = 42 + index;
        return index;
    }
    void recycle() {}
}
class DispatchQueue {
    Queue<Runnable> tasks = new ArrayDeque<>();
    void postRunnable(Runnable r) { tasks.add(r); }
}
class AndroidUtilities {
    static Queue<Runnable> ui = new ArrayDeque<>();
    static void runOnUIThread(Runnable r, long... delay) { ui.add(r); }
    static int dp(int x) { return x; }
}
class Utilities {
    static DispatchQueue globalQueue = new DispatchQueue();
    static int clamp(int v, int max, int min) { return Math.max(min, Math.min(v, max)); }
    static boolean extractAlpha(Bitmap src, Bitmap dst) {
        if (BitmapFactory.mode == 4) return false;
        dst.value = src.value;
        return true;
    }
}
class FileLoader {
    static File root;
    static int MEDIA_DIR_CACHE;
    static File checkDirectory(int kind) { return root; }
}
class FileLog { static void e(Object... args) {} static void d(String s) {} }
class BuildVars { static boolean DEBUG_VERSION; }
class Build { static class VERSION { static int SDK_INT = 33; } }
class DispatchQueuePoolBackground { static String THREAD_PREFIX = "pool"; }
class SharedConfig { static int PERFORMANCE_CLASS_HIGH = 2; static int getDevicePerformanceClass() { return 1; } }
@interface UiThread {}
@interface WorkerThread {}
@interface AnyThread {}
class RLottieDrawable implements BitmapsCache.Cacheable {
    static DispatchQueue lottieCacheGenerateQueue = new DispatchQueue();
    static void createCacheGenQueue() { throw new AssertionError(); }
    Runnable loadFrameTask, cacheGenerateTask;
    boolean precache = true, decodeSingleFrame = true, singleFrameDecoded, isRunning, waitingForNextTask;
    boolean destroyWhenDone, isRecycled, fallbackCache, shouldLimitFps;
    int currentFrame, scheduled;
    Bitmap bitmap = new Bitmap();
    RLottieNative nativePtr, generateCacheNative;
    RLottieDrawable args = this;
    File file = new File("synthetic.tgs");
    String json = "{}";
    int[] colorReplacement;
    int fitzModifier;
    Object layerColors;
    boolean hasParentView() { return true; }
    boolean canLoadFrames() { return true; }
    void checkRunningTasks() {}
    void recycleNativePtr(boolean ui) {}
    void recycleResources() {}
    void stop() {}
    void applyPendingColorsUpdates() {}
    boolean scheduleNextGetFrame() {
        if (loadFrameTask != null || generatingCache || singleFrameDecoded) return false;
        scheduled++;
        return true;
    }
    public void prepareForGenerateCache() { generateCacheNative = new RLottieNative(); generateCacheFramePointer = 0; }
    public void releaseForGenerateCache() { generateCacheNative = null; }
    RLottieDrawable() { bitmapsCache = new BitmapsCache(file, this, new BitmapsCache.CacheOptions(), 4, 4, false); }
    void load(boolean success) { load(success, false); }
    void load(boolean success, boolean cacheFirst) {
        loadFrameTask = () -> {};
        int result = loadFrameRunnableImpl(bitmap, true);
        StickerTest.check(result == (success ? LOAD_FRAME_RESULT_OK : LOAD_FRAME_RESULT_ERROR), "unexpected frame result " + result);
        if (!success && !cacheFirst) AndroidUtilities.runOnUIThread(uiRunnableNoFrame);
        while (!AndroidUtilities.ui.isEmpty()) AndroidUtilities.ui.remove().run();
        if (!lottieCacheGenerateQueue.tasks.isEmpty()) lottieCacheGenerateQueue.tasks.remove().run();
        if (cacheFirst) AndroidUtilities.runOnUIThread(uiRunnableNoFrame);
        while (!AndroidUtilities.ui.isEmpty()) AndroidUtilities.ui.remove().run();
    }
''' + section('private final Runnable uiRunnableNoFrame', 'private final Runnable uiRunnable =') + section(
    'boolean generatingCache;', 'public static void createCacheGenQueue()') + section(
    'protected void decodeFrameFinishedInternal()', 'protected void recycleNativePtr(') + section(
    'private boolean genCacheSend;', 'protected final Runnable loadFrameRunnable') + section(
    'protected static final int LOAD_FRAME_RESULT_OK', 'private int retryDelay;') + section(
    'protected int loadFrameRunnableImpl(Bitmap', '@WorkerThread') + section(
    'public final int getNextFrame(Bitmap', '@Override') + '}\n'
source += production_class('BitmapsCache') + production_class('ImmutableByteArrayOutputStream')

with tempfile.TemporaryDirectory() as directory:
    test = Path(directory) / 'StickerTest.java'
    test.write_text(source)
    subprocess.run(['java', '-XX:ActiveProcessorCount=4', str(test), directory], check=True, timeout=30)
