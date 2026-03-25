package land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad

/**
 * Linear buffer supporting fixed-size chunk pushes with a configurable view size.
 * Port of `rnn_vad/sequence_buffer.rs`.
 *
 * @param totalSize   Full buffer length (S in Rust generic).
 * @param chunkSize   Number of samples pushed per [push] call (N in Rust generic).
 * @param viewSize    Length of slice returned by [getMostRecentView] (M in Rust generic).
 */
internal class SequenceBuffer(
    val totalSize: Int,
    val chunkSize: Int,
    val viewSize: Int = chunkSize,
) {
    init {
        require(chunkSize <= totalSize)
        require(viewSize <= totalSize)
    }

    private val buffer = FloatArray(totalSize)

    /** Fills every entry with 0. */
    fun reset() { buffer.fill(0f) }

    /** Returns the entire buffer (read-only view via direct reference). */
    fun getBufferView(): FloatArray = buffer

    /**
     * Returns the [viewSize] most recent samples (last [viewSize] elements).
     * This is a slice into the internal array — do not cache across [push] calls.
     */
    fun getMostRecentView(): FloatArray =
        buffer.copyOfRange(totalSize - viewSize, totalSize)

    /**
     * Shifts the buffer left by [chunkSize] and writes [chunk] at the end.
     * [chunk] must have length [chunkSize].
     */
    fun push(chunk: FloatArray) {
        require(chunk.size == chunkSize)
        if (totalSize > chunkSize) buffer.copyInto(buffer, 0, chunkSize, totalSize)
        chunk.copyInto(buffer, totalSize - chunkSize)
    }
}
