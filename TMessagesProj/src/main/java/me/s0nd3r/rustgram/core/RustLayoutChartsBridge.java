package me.s0nd3r.rustgram.core;

import org.telegram.utils.pip.MosaicLayout;

/** Batched optional JNI entry points for layout and chart numeric kernels. */
public final class RustLayoutChartsBridge {
    private static final Object LOAD_LOCK = new Object();
    private static volatile int loadState;

    private RustLayoutChartsBridge() {
    }

    private static boolean ensureLoaded() {
        if (loadState != 0) return loadState > 0;
        synchronized (LOAD_LOCK) {
            if (loadState == 0) {
                try {
                    System.loadLibrary("rustgram_core");
                    loadState = 1;
                } catch (Throwable unavailable) {
                    loadState = -1;
                }
            }
            return loadState > 0;
        }
    }

    private static native boolean nativeMosaicLayout(
            float[] aspects,
            float[] cropWeights,
            float minAspect,
            float maxAspect,
            int[] previousRank,
            float previousAspect,
            float[] outSummary,
            int[] outOrder,
            int[] outCounts,
            float[] outRects
    );

    private static native boolean nativeMeasureChartNumeric(
            long[] x,
            long[] values,
            int lineCount,
            int pointCount,
            float[] outXPercentage,
            long[] outYSum,
            long[] outSimplifiedY,
            int[] outMeta
    );

    public static final class ChartNumericResult {
        public final float[] xPercentage;
        public final long[] ySum;
        public final long[][] simplifiedY;
        public final int simplifiedSize;

        ChartNumericResult(float[] xPercentage, long[] ySum, long[][] simplifiedY, int simplifiedSize) {
            this.xPercentage = xPercentage;
            this.ySum = ySum;
            this.simplifiedY = simplifiedY;
            this.simplifiedSize = simplifiedSize;
        }
    }

    /** Runs one full-array chart measurement; null selects the unchanged Java path. */
    public static ChartNumericResult measureChartNumeric(long[] x, long[][] lines) {
        if (x == null || x.length == 0 || lines == null || x.length > 1_000_000) return null;
        int n = x.length;
        int lineCount = lines.length;
        long cells = (long) n * lineCount;
        if (cells > Integer.MAX_VALUE - 16) return null;
        long[] values = new long[(int) cells];
        for (int line = 0; line < lineCount; line++) {
            if (lines[line] == null || lines[line].length != n) return null;
            System.arraycopy(lines[line], 0, values, line * n, n);
        }
        int step = Math.max(1, Math.round(n / 140f));
        int maxSize = n / step;
        float[] xPercentage = new float[n];
        long[] ySum = new long[n];
        long[] simplified = new long[(int) ((long) lineCount * maxSize)];
        int[] meta = new int[2];
        if (!ensureLoaded()) return null;
        try {
            if (!nativeMeasureChartNumeric(x, values, lineCount, n, xPercentage, ySum, simplified, meta)) {
                return null;
            }
        } catch (Throwable unavailable) {
            return null;
        }
        if (meta[0] < 0 || meta[0] > maxSize || meta[1] != maxSize) return null;
        long[][] simplifiedY = new long[lineCount][maxSize];
        for (int line = 0; line < lineCount; line++) {
            System.arraycopy(simplified, line * maxSize, simplifiedY[line], 0, maxSize);
        }
        return new ChartNumericResult(xPercentage, ySum, simplifiedY, meta[0]);
    }

    /** Returns null when the Rust library/endpoint is unavailable or rejects the request. */
    public static MosaicLayout.Result layoutMosaic(
            float[] aspects,
            float[] cropWeights,
            float minAspect,
            float maxAspect,
            int[] previousRank,
            float previousAspect
    ) {
        if (aspects == null) return null;
        // Bound the quadratic composition search and fall back for extreme float inputs.
        if (aspects.length > 64 || minAspect < 0.001f || maxAspect > 1000f || minAspect > maxAspect) return null;
        if (!isFinite(minAspect) || !isFinite(maxAspect) || !isFinite(previousAspect)) return null;
        for (float aspect : aspects) if (!isFinite(aspect) || (aspect != 0 && (aspect < 0.001f || aspect > 1000f))) return null;
        if (cropWeights != null) {
            if (cropWeights.length != aspects.length) return null;
            for (float weight : cropWeights) if (!isFinite(weight) || weight <= 0f) return null;
        }
        if (previousRank != null && previousRank.length != aspects.length) return null;

        int n = aspects.length;
        float[] summary = new float[4];
        int[] order = new int[n];
        int[] counts = new int[n];
        float[] rects = new float[n * 4];
        if (!ensureLoaded()) return null;
        try {
            if (!nativeMosaicLayout(aspects, cropWeights, minAspect, maxAspect, previousRank,
                    previousAspect, summary, order, counts, rects)) {
                return null;
            }
        } catch (UnsatisfiedLinkError | NoClassDefFoundError unavailable) {
            return null;
        }

        int count = (int) summary[3];
        if (count < (n == 0 ? 0 : 1) || count > n || summary[3] != count
                || !isFinite(summary[0]) || !isFinite(summary[1])) return null;
        boolean[] seen = new boolean[n];
        for (int i = 0; i < n; i++) {
            if (order[i] < 0 || order[i] >= n || seen[order[i]]) return null;
            seen[order[i]] = true;
            if (!isFinite(rects[i * 4]) || !isFinite(rects[i * 4 + 1])
                    || !isFinite(rects[i * 4 + 2]) || !isFinite(rects[i * 4 + 3])) return null;
        }
        int itemCount = 0;
        for (int i = 0; i < count; i++) {
            if (counts[i] <= 0) return null;
            itemCount += counts[i];
        }
        if (itemCount != n) return null;
        MosaicLayout.Result result = new MosaicLayout.Result();
        result.aspect = summary[0];
        result.cost = summary[1];
        result.columns = summary[2] != 0f;
        result.order = order;
        result.counts = new int[count];
        result.rects = rects;
        System.arraycopy(counts, 0, result.counts, 0, count);
        return result;
    }

    private static boolean isFinite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }
}
