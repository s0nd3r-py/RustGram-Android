package uz.unnarsx.cherrygram.profile;

import android.media.AudioFormat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CopyOnWriteArraySet;

public class CGProfileMusicBeat {

    public interface BeatListener {
        void onBeat(float beat);
    }

    public static final long DISPATCH_DELAY_MS = 16L;

    private static final CopyOnWriteArraySet<BeatListener> LISTENERS = new CopyOnWriteArraySet<>();

    private int sampleRateHz = 48000;
    private int channelCount = 2;
    private int encoding = AudioFormat.ENCODING_PCM_16BIT;
    private float emaEnergy;

    public static void addListener(BeatListener listener) {
        if (listener != null) {
            LISTENERS.add(listener);
        }
    }

    public static void removeListener(BeatListener listener) {
        if (listener != null) {
            LISTENERS.remove(listener);
        }
    }

    public static boolean hasListeners() {
        return !LISTENERS.isEmpty();
    }

    public static void dispatch(float beat) {
        for (BeatListener listener : LISTENERS) {
            listener.onBeat(beat);
        }
    }

    public void configure(int sampleRateHz, int channelCount, int encoding) {
        this.sampleRateHz = sampleRateHz > 0 ? sampleRateHz : 48000;
        this.channelCount = channelCount > 0 ? channelCount : 2;
        this.encoding = encoding;
        this.emaEnergy = 0f;
    }

    public float consume(ByteBuffer buffer) {
        if (buffer == null || !buffer.hasRemaining()) {
            return 0f;
        }
        ByteBuffer dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int samples = 0;
        double sumSq = 0.0;
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            while (dup.remaining() >= 4 && samples < 1024) {
                float s = dup.getFloat();
                sumSq += s * s;
                samples++;
            }
        } else {
            while (dup.remaining() >= 2 && samples < 1024) {
                float s = dup.getShort() / 32768f;
                sumSq += s * s;
                samples++;
            }
        }
        if (samples == 0) {
            return 0f;
        }
        float rms = (float) Math.sqrt(sumSq / samples);
        emaEnergy = emaEnergy * 0.85f + rms * 0.15f;
        float delta = Math.max(0f, rms - emaEnergy * 0.8f);
        return Math.min(1f, delta * 3.5f);
    }
}
