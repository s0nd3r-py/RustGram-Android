package uz.unnarsx.cherrygram.profile

import android.media.AudioFormat
import me.s0nd3r.rustgram.core.RustEventDispatcher
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class CGProfileMusicBeat {

    fun interface BeatListener {
        fun onBeat(beat: Float)
    }

    private var sampleRateHz = 48000
    private var channelCount = 2
    private var encoding = AudioFormat.ENCODING_PCM_16BIT
    private var emaEnergy = 0f

    fun configure(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        this.sampleRateHz = if (sampleRateHz > 0) sampleRateHz else 48000
        this.channelCount = if (channelCount > 0) channelCount else 2
        this.encoding = encoding
        this.emaEnergy = 0f
    }

    fun consume(buffer: ByteBuffer?): Float {
        if (buffer == null || !buffer.hasRemaining()) {
            return 0f
        }
        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val byteLen = min(dup.remaining(), 4096)
        val bytes = ByteArray(byteLen)
        dup.get(bytes)
        val rustBeat = RustEventDispatcher.analyzePcmBeat(
            bytes,
            encoding == AudioFormat.ENCODING_PCM_FLOAT,
            emaEnergy
        )
        if (rustBeat != null) {
            emaEnergy = rustBeat.nextEma
            return rustBeat.beat
        }
        val fallbackDup = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var samples = 0
        var sumSq = 0.0
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            while (fallbackDup.remaining() >= 4 && samples < 1024) {
                val s = fallbackDup.getFloat()
                sumSq += (s * s).toDouble()
                samples++
            }
        } else {
            while (fallbackDup.remaining() >= 2 && samples < 1024) {
                val s = fallbackDup.getShort() / 32768f
                sumSq += (s * s).toDouble()
                samples++
            }
        }
        if (samples == 0) {
            return 0f
        }
        val rms = sqrt(sumSq / samples).toFloat()
        emaEnergy = emaEnergy * 0.85f + rms * 0.15f
        val delta = max(0f, rms - emaEnergy * 0.8f)
        return min(1f, delta * 3.5f)
    }

    companion object {
        const val DISPATCH_DELAY_MS: Long = 16L
        private val LISTENERS = CopyOnWriteArraySet<BeatListener>()

        @JvmStatic
        fun addListener(listener: BeatListener?) {
            if (listener != null) {
                LISTENERS.add(listener)
            }
        }

        @JvmStatic
        fun removeListener(listener: BeatListener?) {
            if (listener != null) {
                LISTENERS.remove(listener)
            }
        }

        @JvmStatic
        fun hasListeners(): Boolean {
            return LISTENERS.isNotEmpty()
        }

        @JvmStatic
        fun dispatch(beat: Float) {
            for (listener in LISTENERS) {
                listener.onBeat(beat)
            }
        }
    }
}
