package land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad

/**
 * Ring buffer holding [numSlots] float arrays each of size [slotSize].
 * Port of `rnn_vad/ring_buffer.rs`.
 *
 * Delay 0 → most recently pushed; delay [numSlots]−1 → least recently pushed.
 */
internal class RingBuffer(val slotSize: Int, val numSlots: Int) {

    private var tail: Int = 0
    private val buffer: Array<FloatArray> = Array(numSlots) { FloatArray(slotSize) }

    /** Resets all buffer entries to zero. */
    fun reset() {
        for (s in buffer) s.fill(0f)
        tail = 0
    }

    /**
     * Replaces the least-recently-pushed entry with [values].
     * [values] must have length [slotSize].
     */
    fun push(values: FloatArray) {
        require(values.size == slotSize)
        values.copyInto(buffer[tail])
        tail++
        if (tail == numSlots) tail = 0
    }

    /**
     * Returns a view on the entry at [delay] positions back.
     * Delay 0 = most recent push; delay [numSlots]−1 = oldest.
     */
    fun getView(delay: Int): FloatArray {
        require(delay in 0 until numSlots)
        val offset = (tail + numSlots - 1 - delay) % numSlots
        return buffer[offset]
    }
}
