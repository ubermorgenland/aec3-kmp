package land.ubermorgen.aec3.audioprocessing.resampler

import land.ubermorgen.aec3.audioprocessing.floatS16SliceToS16
import land.ubermorgen.aec3.audioprocessing.floatS16ToS16
import land.ubermorgen.aec3.audioprocessing.s16SliceToFloatS16

/**
 * Push-based wrapper around [SincResampler].
 * Port of `audio_processing/resampler/push_sinc_resampler.rs`.
 *
 * Accepts a full block of source samples on each call and produces exactly
 * [destinationFrames] output samples.
 */
class PushSincResampler(sourceFrames: Int, val destinationFrames: Int) {

    init {
        require(sourceFrames > 0)
        require(destinationFrames > 0)
    }

    private val ioRatio = sourceFrames.toDouble() / destinationFrames
    val resampler = SincResampler(ioRatio, sourceFrames)

    private var needsPrime = true
    private var scratch = FloatArray(0)

    // -------------------------------------------------------------------------

    /**
     * Resamples [source] (length = sourceFrames) into [destination]
     * (must have length ≥ [destinationFrames]).
     * Returns the number of frames written ([destinationFrames]).
     */
    fun resampleF32(source: FloatArray, destination: FloatArray): Int {
        require(source.size == resampler.requestFrames)
        require(destination.size >= destinationFrames)
        ensurePrime()
        var consumed = 0
        resampler.resample(destinationFrames, destination) { buf, off, len ->
            require(consumed + len <= source.size)
            source.copyInto(buf, off, consumed, consumed + len)
            consumed += len
        }
        require(consumed == source.size)
        return destinationFrames
    }

    /**
     * Resamples [source] (i16) into [destination] (i16).
     * Returns [destinationFrames].
     */
    fun resampleI16(source: ShortArray, destination: ShortArray): Int {
        require(source.size == resampler.requestFrames)
        require(destination.size >= destinationFrames)
        val required = maxOf(destinationFrames, resampler.chunkSize())
        ensurePrime()
        if (scratch.size < required) scratch = FloatArray(required)
        val outputSlice = scratch
        var consumed = 0
        resampler.resample(destinationFrames, outputSlice) { buf, off, len ->
            require(consumed + len <= source.size)
            for (i in 0 until len) buf[off + i] = source[consumed + i].toFloat()
            consumed += len
        }
        require(consumed == source.size)
        for (i in 0 until destinationFrames) destination[i] = floatS16ToS16(outputSlice[i])
        return destinationFrames
    }

    private fun ensurePrime() {
        if (!needsPrime) return
        val chunk = resampler.chunkSize()
        if (chunk > 0) {
            if (scratch.size < chunk) scratch = FloatArray(chunk)
            resampler.resample(chunk, scratch) { buf, off, len -> buf.fill(0f, off, off + len) }
        }
        needsPrime = false
    }

    companion object {
        fun algorithmicDelaySeconds(sourceRateHz: Int): Float =
            (1f / sourceRateHz) * (SincResampler.KERNEL_SIZE / 2f)
    }
}
