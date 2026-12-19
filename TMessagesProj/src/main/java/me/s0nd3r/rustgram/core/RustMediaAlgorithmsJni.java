package me.s0nd3r.rustgram.core;

/** Small JNI gateway for the stage-6 pure media kernels. */
public final class RustMediaAlgorithmsJni {

    private RustMediaAlgorithmsJni() {
    }

    private static native boolean nativeComposeStickerOutline(
            int[] input, int[] output, int[] alphaScratch, int[] lineScratch);

    /** Returns 0 for in-order, 1 for reordered, or -1 to request the Java fallback. */
    private static native int nativePrepareTrackTiming(
            long[] presentationTimes,
            int[] sampleIndices,
            long[] currentDts,
            long[] outDurations,
            int[] outCompositions,
            int[] outOrderedIndices,
            long[] outUpdatedDts,
            long[] outDuration);

    public static boolean composeStickerOutline(int[] input, int[] output, int[] alphaScratch, int[] lineScratch) {
        try {
            return nativeComposeStickerOutline(input, output, alphaScratch, lineScratch);
        } catch (LinkageError unavailable) {
            return false;
        }
    }

    public static int prepareTrackTiming(
            long[] presentationTimes,
            int[] sampleIndices,
            long[] currentDts,
            long[] outDurations,
            int[] outCompositions,
            int[] outOrderedIndices,
            long[] outUpdatedDts,
            long[] outDuration) {
        try {
            return nativePrepareTrackTiming(presentationTimes, sampleIndices, currentDts,
                    outDurations, outCompositions, outOrderedIndices, outUpdatedDts, outDuration);
        } catch (LinkageError unavailable) {
            return -1;
        }
    }
}
