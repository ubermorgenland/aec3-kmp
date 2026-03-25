package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/**
 * Circular buffer of per-channel power spectra.
 * Layout: buffer[position][channel][bin]. Port of `spectrum_buffer.rs`.
 */
class SpectrumBuffer(val size: Int, numChannels: Int) {
    val buffer: Array<Array<FloatArray>> = Array(size) {
        Array(numChannels) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) }
    }
    var write: Int = 0
    var read: Int = 0

    fun incIndex(index: Int): Int = if (index + 1 < size) index + 1 else 0
    fun decIndex(index: Int): Int = if (index > 0) index - 1 else size - 1
    fun offsetIndex(index: Int, offset: Int): Int {
        var v = (index + offset) % size
        if (v < 0) v += size
        return v
    }

    fun incWriteIndex() { write = incIndex(write) }
    fun decWriteIndex() { write = decIndex(write) }
    fun updateWriteIndex(offset: Int) { write = offsetIndex(write, offset) }
    fun incReadIndex() { read = incIndex(read) }
    fun decReadIndex() { read = decIndex(read) }
    fun updateReadIndex(offset: Int) { read = offsetIndex(read, offset) }
}
