import java.util.Random;
import me.s0nd3r.rustgram.core.RustLayoutChartsBridge;
import org.telegram.utils.pip.MosaicLayout;

/** Prints a deterministic Java reference corpus consumed by the Rust differential tests. */
public final class Stage7MosaicGolden {
    private static final class Case {
        final String name;
        final float[] aspects;
        final float[] weights;
        final float min;
        final float max;
        final int[] ranks;
        final float previous;

        Case(String name, float[] aspects, float[] weights, float min, float max, int[] ranks, float previous) {
            this.name = name;
            this.aspects = aspects;
            this.weights = weights;
            this.min = min;
            this.max = max;
            this.ranks = ranks;
            this.previous = previous;
        }
    }

    private static String floats(float[] values) {
        if (values == null) return "-";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i != 0) out.append(',');
            out.append(Float.toString(values[i]));
        }
        return out.toString();
    }

    private static String ints(int[] values) {
        if (values == null) return "-";
        if (values.length == 0) return "-";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i != 0) out.append(',');
            out.append(values[i]);
        }
        return out.toString();
    }

    private static String floatBits(float value) {
        return String.format(java.util.Locale.ROOT, "%08x", Float.floatToRawIntBits(value));
    }

    private static String floatBits(float[] values) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i != 0) out.append(',');
            out.append(floatBits(values[i]));
        }
        return out.length() == 0 ? "-" : out.toString();
    }

    private static boolean direct;

    private static void emit(Case c) {
        MosaicLayout.Result result = direct
                ? RustLayoutChartsBridge.layoutMosaic(c.aspects, c.weights, c.min, c.max, c.ranks, c.previous)
                : MosaicLayout.layout(c.aspects, c.weights, c.min, c.max, c.ranks, c.previous);
        if (result == null) throw new AssertionError("JNI returned null for " + c.name);
        System.out.println(c.name + "\t" + floats(c.aspects) + "\t" + floats(c.weights) + "\t"
                + Float.toString(c.min) + "\t" + Float.toString(c.max) + "\t" + ints(c.ranks) + "\t"
                + Float.toString(c.previous) + "\t" + floatBits(result.aspect) + "\t"
                + (result.columns ? "1" : "0") + "\t" + floatBits(result.cost) + "\t"
                + ints(result.order) + "\t" + ints(result.counts) + "\t" + floatBits(result.rects));
    }

    private static float[] randomAspects(Random random, int n) {
        float[] result = new float[n];
        for (int i = 0; i < n; i++) {
            int kind = random.nextInt(7);
            result[i] = kind == 0 ? 0f : new float[]{0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f, 4f}[kind];
        }
        return result;
    }

    public static void main(String[] args) {
        if (args.length > 0 && (args[0].equals("--direct") || args[0].equals("--loaded"))) {
            System.loadLibrary("rustgram_core");
            direct = args[0].equals("--direct");
        }
        Case[] fixed = {
                new Case("empty", new float[0], null, 0.5f, 2f, null, 1.3f),
                new Case("single", new float[]{1.7777778f}, null, 0.5f, 2f, null, 0f),
                new Case("unknown", new float[]{0f}, new float[]{2f}, 0.8f, 1.3f, new int[]{-1}, 1f),
                new Case("fixed-rows", new float[]{1f, 2f, 0.5f, 0f}, null, 1f, 1f, null, 0f),
                new Case("free-mixed", new float[]{0.5f, 1.8f, 0f, 2.4f, 0.75f},
                        new float[]{1f, 2.5f, 1f, 3f, 0.8f}, 0.62f, 1.85f, new int[]{2, 0, -1, 1, 3}, 1.1f),
                new Case("equal-tie", new float[]{1f, 1f, 1f, 1f, 1f, 1f}, null,
                        0.5f, 2f, null, 0f),
                new Case("rank-ties", new float[]{2f, 0.5f, 1.4f, 0f, 3f}, null,
                        0.7f, 1.4f, new int[]{1, 1, -1, 1, 0}, 0.9f),
                new Case("all-known-wide", new float[]{4f, 3f, 2f, 1.5f, 1f, 0.75f, 0.5f, 0.25f},
                        new float[]{1f, 1.1f, 1.2f, 1.3f, 1.4f, 1.5f, 1.6f, 1.7f},
                        0.5f, 2f, new int[]{7, 6, 5, 4, 3, 2, 1, 0}, 1.25f),
                new Case("balanced-9", new float[]{0f, 0.3f, 1.7f, 2f, 0.4f, 1f, 3f, 0f, 1.2f},
                        null, 0.55f, 1.6f, null, 0f),
                new Case("balanced-12", new float[]{0.3f, 0.5f, 0.7f, 1f, 1.2f, 1.5f, 2f, 2.5f, 0f, 1f, 0.8f, 3f},
                        null, 0.6f, 1.7f, new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11}, 0.95f)
        };
        for (Case c : fixed) emit(c);

        Random random = new Random(0x7a6e_2026L);
        for (int test = 0; test < 768; test++) {
            int n = test % 13;
            float[] aspects = randomAspects(random, n);
            if ((test & 1) == 0) {
                for (int i = 0; i < n; i++) {
                    if (aspects[i] != 0f) aspects[i] = 0.01f + random.nextFloat() * 12f;
                }
            }
            float[] weights = test % 3 == 0 ? null : new float[n];
            if (weights != null) {
                for (int i = 0; i < n; i++) weights[i] = 0.5f + random.nextInt(300) / 100f;
            }
            float min = 0.5f + random.nextInt(40) / 100f;
            float max = min + (test % 4 == 0 ? 0f : 0.2f + random.nextInt(120) / 100f);
            int[] ranks = test % 4 == 0 ? null : new int[n];
            if (ranks != null) {
                for (int i = 0; i < n; i++) ranks[i] = random.nextInt(n + 2) - 2;
            }
            float previous = test % 5 == 0 ? 0f : min + random.nextFloat() * (max - min);
            emit(new Case("random-" + test, aspects, weights, min, max, ranks, previous));
        }
    }
}
