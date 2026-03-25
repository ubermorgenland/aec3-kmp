package land.ubermorgen.aec3.audioprocessing

/**
 * Sparse finite-impulse-response filter.
 * Port of `audio_processing/sparse_fir_filter.rs`.
 *
 * Every [sparsity]-th tap is non-zero, with the first non-zero tap at position
 * [offset] (0-based).  The [nonzeroCoeffs] array lists only those non-zero
 * taps in causal order.
 */
class SparseFirFilter(
    nonzeroCoeffs: FloatArray,
    private val sparsity: Int,
    private val offset: Int,
) {
    init {
        require(nonzeroCoeffs.isNotEmpty())
        require(sparsity >= 1)
    }

    private val coeffs: FloatArray = nonzeroCoeffs.copyOf()

    private val state: FloatArray = run {
        val stateLen = if (coeffs.size > 1) {
            sparsity * (coeffs.size - 1) + offset
        } else {
            offset
        }
        FloatArray(stateLen)
    }

    /**
     * Filters [length] samples from [input] starting at [inputOffset] into
     * [output] starting at [outputOffset].
     */
    fun filter(
        input: FloatArray, inputOffset: Int,
        output: FloatArray, outputOffset: Int,
        length: Int,
    ) {
        for (i in 0 until length) {
            var acc = 0f
            var tap = 0
            while (tap < coeffs.size) {
                val idx = tap * sparsity + offset
                if (i >= idx) {
                    acc += input[inputOffset + i - idx] * coeffs[tap]
                } else {
                    val stateIndex = i + (coeffs.size - tap - 1) * sparsity
                    if (stateIndex < state.size) {
                        acc += state[stateIndex] * coeffs[tap]
                    }
                }
                tap++
            }
            output[outputOffset + i] = acc
        }

        if (state.isEmpty()) return
        val stateLen = state.size
        if (length >= stateLen) {
            input.copyInto(state, 0, inputOffset + length - stateLen, inputOffset + length)
        } else {
            state.copyInto(state, 0, length, stateLen)
            input.copyInto(state, stateLen - length, inputOffset, inputOffset + length)
        }
    }
}
