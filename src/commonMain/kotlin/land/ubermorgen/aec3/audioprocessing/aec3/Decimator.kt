package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.utility.BiQuadParam
import land.ubermorgen.aec3.audioprocessing.utility.CascadedBiQuadFilter
import land.ubermorgen.aec3.internal.Complex

/**
 * Decimates (downsamples) a 64-sample block by a factor of 2, 4, or 8.
 * Port of `decimator.rs`.
 */
internal class Decimator(private val downSamplingFactor: Int) {
    private val antiAliasingFilter: CascadedBiQuadFilter
    private val noiseReductionFilter: CascadedBiQuadFilter

    init {
        require(downSamplingFactor == 2 || downSamplingFactor == 4 || downSamplingFactor == 8) {
            "downSamplingFactor must be 2, 4, or 8"
        }
        antiAliasingFilter = CascadedBiQuadFilter.fromParams(
            when (downSamplingFactor) {
                2 -> lowPassFilterDs2()
                4 -> lowPassFilterDs4()
                else -> bandPassFilterDs8()
            }
        )
        noiseReductionFilter = CascadedBiQuadFilter.fromParams(
            if (downSamplingFactor == 8) passThroughFilter() else highPassFilter()
        )
    }

    fun decimate(input: FloatArray, output: FloatArray) {
        val filtered = FloatArray(BLOCK_SIZE)
        antiAliasingFilter.process(input, filtered)
        noiseReductionFilter.processInPlace(filtered)
        for (i in output.indices) output[i] = filtered[i * downSamplingFactor]
    }

    private fun lowPassFilterDs2(): List<BiQuadParam> {
        val p = BiQuadParam(Complex(-1f, 0f), Complex(0.13833231f, 0.40743176f), 0.22711796393486466f)
        return listOf(p, p, p)
    }

    private fun lowPassFilterDs4(): List<BiQuadParam> = listOf(
        BiQuadParam(Complex(-0.08873842f, 0.99605496f), Complex(0.75916227f, 0.23841065f), 0.26250696827f),
        BiQuadParam(Complex(0.62273832f, 0.78243018f), Complex(0.74892112f, 0.5410152f), 0.26250696827f),
        BiQuadParam(Complex(0.71107693f, 0.70311421f), Complex(0.74895534f, 0.63924616f), 0.26250696827f),
    )

    private fun bandPassFilterDs8(): List<BiQuadParam> {
        val p = BiQuadParam(Complex(1f, 0f), Complex(0.7601815f, 0.46423542f), 0.10330478266505948f, mirrorZeroAlongIAxis = true)
        return listOf(p, p, p, p, p)
    }

    private fun highPassFilter(): List<BiQuadParam> = listOf(
        BiQuadParam(Complex(1f, 0f), Complex(0.72712179f, 0.21296904f), 0.7570763753338849f)
    )

    private fun passThroughFilter(): List<BiQuadParam> = emptyList()
}
