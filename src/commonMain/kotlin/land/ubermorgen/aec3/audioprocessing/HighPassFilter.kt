package land.ubermorgen.aec3.audioprocessing

import land.ubermorgen.aec3.audioprocessing.utility.BiQuadCoefficients
import land.ubermorgen.aec3.audioprocessing.utility.CascadedBiQuadFilter

/**
 * 2nd-order Butterworth high-pass filter wrapper.
 * Port of `audio_processing/high_pass_filter.rs`.
 *
 * One filter per channel; coefficients chosen by sample rate (16, 32, or 48 kHz).
 */
class HighPassFilter(private val sampleRateHz: Int, numChannels: Int) {

    private companion object {
        val K_HIGH_PASS_16K = BiQuadCoefficients(
            b = floatArrayOf(0.97261f, -1.94523f, 0.97261f),
            a = floatArrayOf(-1.94448f, 0.94598f),
        )
        val K_HIGH_PASS_32K = BiQuadCoefficients(
            b = floatArrayOf(0.98621f, -1.97242f, 0.98621f),
            a = floatArrayOf(-1.97223f, 0.97261f),
        )
        val K_HIGH_PASS_48K = BiQuadCoefficients(
            b = floatArrayOf(0.99079f, -1.98157f, 0.99079f),
            a = floatArrayOf(-1.98149f, 0.98166f),
        )

        fun chooseCoefficients(sampleRateHz: Int): BiQuadCoefficients = when (sampleRateHz) {
            16_000 -> K_HIGH_PASS_16K
            32_000 -> K_HIGH_PASS_32K
            48_000 -> K_HIGH_PASS_48K
            else -> error("Unsupported sample rate $sampleRateHz")
        }
    }

    private var filters: MutableList<CascadedBiQuadFilter> = MutableList(numChannels) {
        CascadedBiQuadFilter.withCoefficients(chooseCoefficients(sampleRateHz), 1)
    }

    /**
     * Processes multi-channel audio in-place.
     * [audio] must have exactly [filters.size] channels; each element is a per-channel float buffer.
     */
    fun process(audio: Array<FloatArray>) {
        require(audio.size == filters.size)
        for (ch in filters.indices) filters[ch].processInPlace(audio[ch])
    }

    fun reset() { filters.forEach { it.reset() } }

    fun resetChannels(numChannels: Int) {
        val old = filters.size
        when {
            numChannels < old -> filters = filters.subList(0, numChannels).toMutableList()
            numChannels > old -> {
                val coeffs = chooseCoefficients(sampleRateHz)
                repeat(numChannels - old) {
                    filters.add(CascadedBiQuadFilter.withCoefficients(coeffs, 1))
                }
            }
        }
        filters.forEach { it.reset() }
    }
}
