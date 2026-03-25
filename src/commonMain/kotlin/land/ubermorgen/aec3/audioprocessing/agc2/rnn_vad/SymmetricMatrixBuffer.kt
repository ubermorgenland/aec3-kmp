package land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad

/**
 * Data structure that buffers pair-wise symmetric comparison values among [size] items.
 * Port of `rnn_vad/symmetric_matrix_buffer.rs`.
 *
 * @param size Number of items (S > 2 required).
 */
internal class SymmetricMatrixBuffer(val size: Int) {

    init { require(size > 2) { "size must be > 2, got $size" } }

    // Upper-right triangular matrix (excluding diagonal), stored in a square
    // (size-1)×(size-1) layout to allow a single contiguous copy on push.
    private val buf = FloatArray((size - 1) * (size - 1))

    /** Resets all buffer values to zero. */
    fun reset() { buf.fill(0f) }

    /**
     * Pushes comparison values between the newest item and older items.
     *
     * [values] must have length [size]−1.
     * - [values][0] = comparison between delay 0 and delay 1.
     * - [values][size−2] = comparison between delay 0 and delay size−1.
     */
    fun push(values: FloatArray) {
        require(values.size == size - 1)
        // Move lower-right (size-2)×(size-2) block one step towards origin.
        val stride = size - 1
        if (buf.size > stride) buf.copyInto(buf, 0, stride, buf.size)
        // Copy new values into the last column in reversed row order.
        for (i in values.indices) {
            val index = (size - 1 - i) * stride - 1
            buf[index] = values[i]
        }
    }

    /**
     * Returns the comparison value between items at delays [delay1] and [delay2].
     * Both must be in [0, size−1] and must differ.
     */
    fun getValue(delay1: Int, delay2: Int): Float {
        require(delay1 in 0 until size && delay2 in 0 until size)
        require(delay1 != delay2) { "diagonal cannot be accessed" }
        var row = size - 1 - delay1
        var col = size - 1 - delay2
        if (row > col) { val t = row; row = col; col = t }
        val index = row * (size - 1) + (col - 1)
        return buf[index]
    }
}
