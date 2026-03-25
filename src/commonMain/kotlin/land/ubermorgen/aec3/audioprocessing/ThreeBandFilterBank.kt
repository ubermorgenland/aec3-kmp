package land.ubermorgen.aec3.audioprocessing

import kotlin.math.PI
import kotlin.math.cos

/**
 * Three-band polyphase analysis/synthesis filter bank.
 * Port of `audio_processing/three_band_filter_bank.rs`.
 *
 * Splits one full-band stream into three equal sub-bands (or reconstructs it)
 * using a DCT-modulated sparse-FIR bank.
 */
class ThreeBandFilterBank(length: Int) {

    private companion object {
        const val NUM_BANDS = 3
        const val SPARSITY = 4
        const val NUM_COEFFS = 4

        val LOWPASS_COEFFS = arrayOf(
            floatArrayOf(-0.00047749f, -0.00496888f, 0.16547118f, 0.00425496f),
            floatArrayOf(-0.00173287f, -0.01585778f, 0.14989004f, 0.00994113f),
            floatArrayOf(-0.00304815f, -0.02536082f, 0.12154542f, 0.01157993f),
            floatArrayOf(-0.00383509f, -0.02982767f, 0.08543175f, 0.00983212f),
            floatArrayOf(-0.00346946f, -0.02587886f, 0.04760441f, 0.00607594f),
            floatArrayOf(-0.00154717f, -0.01136076f, 0.01387458f, 0.00186353f),
            floatArrayOf(0.00186353f, 0.01387458f, -0.01136076f, -0.00154717f),
            floatArrayOf(0.00607594f, 0.04760441f, -0.02587886f, -0.00346946f),
            floatArrayOf(0.00983212f, 0.08543175f, -0.02982767f, -0.00383509f),
            floatArrayOf(0.01157993f, 0.12154542f, -0.02536082f, -0.00304815f),
            floatArrayOf(0.00994113f, 0.14989004f, -0.01585778f, -0.00173287f),
            floatArrayOf(0.00425496f, 0.16547118f, -0.00496888f, -0.00047749f),
        )
    }

    init {
        require(length % NUM_BANDS == 0)
    }

    private val splitLength: Int = length / NUM_BANDS
    private val inBuffer = FloatArray(splitLength)
    private val outBuffer = FloatArray(splitLength)

    private val analysisFilters: Array<SparseFirFilter>
    private val synthesisFilters: Array<SparseFirFilter>

    /** dctModulation[idx][band] = 2·cos(2π·idx·(2·band+1) / (NUM_BANDS·SPARSITY)) */
    private val dctModulation: Array<FloatArray>

    init {
        val totalFilters = NUM_BANDS * SPARSITY
        analysisFilters = Array(totalFilters) { idx ->
            SparseFirFilter(LOWPASS_COEFFS[idx], SPARSITY, idx / NUM_BANDS)
        }
        synthesisFilters = Array(totalFilters) { idx ->
            SparseFirFilter(LOWPASS_COEFFS[idx], SPARSITY, idx / NUM_BANDS)
        }
        dctModulation = Array(totalFilters) { idx ->
            FloatArray(NUM_BANDS) { band ->
                (2.0 * cos(2.0 * PI * idx * (2.0 * band + 1.0) / (NUM_BANDS * SPARSITY))).toFloat()
            }
        }
    }

    /**
     * Analysis: splits [input] (length = splitLength × NUM_BANDS) into three
     * sub-bands written into [outData] at offset [outOff] as three consecutive
     * blocks of [splitLength] samples (band0, band1, band2).
     */
    fun analysis(
        input: FloatArray, inputOff: Int,
        outData: FloatArray, outOff: Int,
    ) {
        // Zero output bands
        outData.fill(0f, outOff, outOff + NUM_BANDS * splitLength)

        for (i in 0 until NUM_BANDS) {
            downsample(input, inputOff, NUM_BANDS - i - 1, inBuffer)
            for (j in 0 until SPARSITY) {
                val filterIdx = i + j * NUM_BANDS
                analysisFilters[filterIdx].filter(inBuffer, 0, outBuffer, 0, splitLength)
                downModulate(outBuffer, filterIdx, outData, outOff)
            }
        }
    }

    /**
     * Synthesis: reconstructs the full-band [out] (length = splitLength × NUM_BANDS)
     * from three sub-bands stored in [inData] at offset [inOff] as three
     * consecutive blocks of [splitLength] (band0, band1, band2).
     */
    fun synthesis(
        inData: FloatArray, inOff: Int,
        out: FloatArray, outOff: Int,
    ) {
        out.fill(0f, outOff, outOff + NUM_BANDS * splitLength)
        for (i in 0 until NUM_BANDS) {
            for (j in 0 until SPARSITY) {
                val filterIdx = i + j * NUM_BANDS
                upModulate(inData, inOff, filterIdx, inBuffer)
                synthesisFilters[filterIdx].filter(inBuffer, 0, outBuffer, 0, splitLength)
                upsample(outBuffer, i, out, outOff)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    /** Downsamples [input] (multi-band) keeping every NUM_BANDS-th sample starting at [offset]. */
    private fun downsample(input: FloatArray, inputOff: Int, offset: Int, out: FloatArray) {
        for (i in 0 until splitLength) {
            out[i] = input[inputOff + NUM_BANDS * i + offset]
        }
    }

    /** Accumulates NUM_BANDS × [input] into [out] at the strided position [offset]. */
    private fun upsample(input: FloatArray, offset: Int, out: FloatArray, outOff: Int) {
        for (i in 0 until splitLength) {
            out[outOff + NUM_BANDS * i + offset] += NUM_BANDS * input[i]
        }
    }

    /** Adds DCT-modulated [input] into each of the three bands in [out]. */
    private fun downModulate(
        input: FloatArray,
        modulationIndex: Int,
        out: FloatArray,
        outOff: Int,
    ) {
        val mod = dctModulation[modulationIndex]
        for (band in 0 until NUM_BANDS) {
            val bandOff = outOff + band * splitLength
            for (j in 0 until splitLength) {
                out[bandOff + j] += mod[band] * input[j]
            }
        }
    }

    /** Combines three bands from [inData] using DCT modulation into [out]. */
    private fun upModulate(
        inData: FloatArray,
        inOff: Int,
        modulationIndex: Int,
        out: FloatArray,
    ) {
        out.fill(0f)
        val mod = dctModulation[modulationIndex]
        for (band in 0 until NUM_BANDS) {
            val bandOff = inOff + band * splitLength
            for (i in 0 until splitLength) {
                out[i] += mod[band] * inData[bandOff + i]
            }
        }
    }
}
