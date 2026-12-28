package me.s0nd3r.rustgram.core;

/** Narrow JNI entry point for batched audio-stage PCM work. */
public final class RustAudioStageBridge {
    private static final Object LOAD_LOCK = new Object();
    private static volatile int loadState;

    private RustAudioStageBridge() {
    }

    private static boolean ensureLoaded() {
        if (loadState != 0) {
            return loadState > 0;
        }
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

    public static boolean isAvailable() {
        return ensureLoaded();
    }

    /** Returns output shorts, or -1 to select the Java fallback. */
    public static int mixBlock(short[] samples, byte[] active, float[] volumes,
                               int tracks, int frames, short[] output) {
        if (!ensureLoaded()) {
            return -1;
        }
        try {
            return nativeMixBlock(samples, active, volumes, tracks, frames, output);
        } catch (Throwable unavailable) {
            return -1;
        }
    }

    /** Returns output shorts, or -1 to select the Java fallback. */
    public static int convertBlock(short[] input, int inputSampleRate, int inputChannels,
                                   int outputSampleRate, int outputChannels, short[] output) {
        if (!ensureLoaded()) {
            return -1;
        }
        try {
            return nativeConvertBlock(input, inputSampleRate, inputChannels,
                    outputSampleRate, outputChannels, output);
        } catch (Throwable unavailable) {
            return -1;
        }
    }

    public static native int nativeMixBlock(short[] samples, byte[] active, float[] volumes,
                                            int tracks, int frames, short[] output);

    public static native int nativeConvertBlock(short[] input, int inputSampleRate,
                                                int inputChannels, int outputSampleRate,
                                                int outputChannels, short[] output);
}
