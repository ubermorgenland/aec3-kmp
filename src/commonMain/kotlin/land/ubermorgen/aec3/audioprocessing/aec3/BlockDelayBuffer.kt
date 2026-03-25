package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.AudioBuffer

/**
 * Applies a fixed sample delay to channel 0 of an [AudioBuffer] per frequency band.
 * Port of `block_delay_buffer.rs`.
 */
internal class BlockDelayBuffer(
    private val numBands: Int,
    private val frameLength: Int,
    private val delay: Int,
) {
    // Circular ring buffer of `delay` samples per band (pre-filled with zeros).
    private val bufs: Array<FloatArray> = Array(numBands) { FloatArray(if (delay > 0) delay else 1) }
    private val heads: IntArray = IntArray(numBands)

    /** Delays the samples in-place for channel 0 of [frame]. */
    fun delaySignal(frame: AudioBuffer) {
        if (delay == 0) return
        for (band in 0 until numBands) {
            val data = frame.splitBand(0, band)
            val buf = bufs[band]
            var head = heads[band]
            for (i in 0 until frameLength) {
                val out = buf[head]
                buf[head] = data[i]
                data[i] = out
                if (++head >= delay) head = 0
            }
            heads[band] = head
        }
    }
}
