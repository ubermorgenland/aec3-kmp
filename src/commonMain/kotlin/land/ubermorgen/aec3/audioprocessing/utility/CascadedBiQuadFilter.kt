package land.ubermorgen.aec3.audioprocessing.utility

import land.ubermorgen.aec3.internal.Complex

/**
 * Biquad filter parameters (zero, pole, gain).
 * Port of `BiQuadParam` / `BiQuadCoefficients` in `utility/cascaded_biquad_filter.rs`.
 */
data class BiQuadCoefficients(val b: FloatArray, val a: FloatArray) {
    init {
        require(b.size == 3 && a.size == 2)
    }
}

data class BiQuadParam(
    val zero: Complex,
    val pole: Complex,
    val gain: Float,
    val mirrorZeroAlongIAxis: Boolean = false,
) {
    companion object {
        fun withMirroredZero(zeroReal: Float, pole: Complex, gain: Float) =
            BiQuadParam(Complex(zeroReal, 0f), pole, gain, mirrorZeroAlongIAxis = true)
    }
}

// ---------------------------------------------------------------------------

/**
 * Single biquad stage with Direct Form I topology.
 *
 *   y[n] = b0·x[n] + b1·x[n-1] + b2·x[n-2]  −  a0·y[n-1]  −  a1·y[n-2]
 */
private class BiQuad(val coefficients: BiQuadCoefficients) {
    var x = FloatArray(2)
    var y = FloatArray(2)

    fun reset() { x = FloatArray(2); y = FloatArray(2) }

    companion object {
        fun fromParam(param: BiQuadParam): BiQuad {
            val zr = param.zero.re; val zi = param.zero.im
            val pr = param.pole.re; val pi = param.pole.im
            val b = FloatArray(3)
            if (param.mirrorZeroAlongIAxis) {
                b[0] = param.gain; b[1] = 0f; b[2] = param.gain * -(zr * zr)
            } else {
                b[0] = param.gain; b[1] = param.gain * -2f * zr; b[2] = param.gain * (zr * zr + zi * zi)
            }
            val a = floatArrayOf(-2f * pr, pr * pr + pi * pi)
            return BiQuad(BiQuadCoefficients(b, a))
        }
    }
}

// ---------------------------------------------------------------------------

/**
 * Chain of biquad stages applied in sequence.
 * Port of `CascadedBiQuadFilter` in `utility/cascaded_biquad_filter.rs`.
 */
class CascadedBiQuadFilter private constructor(private val biquads: MutableList<BiQuad>) {

    companion object {
        fun withCoefficients(coefficients: BiQuadCoefficients, numBiquads: Int): CascadedBiQuadFilter =
            CascadedBiQuadFilter(MutableList(numBiquads) { BiQuad(coefficients) })

        fun fromParams(params: List<BiQuadParam>): CascadedBiQuadFilter =
            CascadedBiQuadFilter(params.map { BiQuad.fromParam(it) }.toMutableList())
    }

    fun process(input: FloatArray, output: FloatArray) {
        require(input.size == output.size)
        if (biquads.isEmpty()) { input.copyInto(output); return }
        applyStage(input, output, 0)
        for (stage in 1 until biquads.size) applyStageInPlace(output, stage)
    }

    fun processInPlace(data: FloatArray) {
        for (stage in biquads.indices) applyStageInPlace(data, stage)
    }

    fun reset() { biquads.forEach { it.reset() } }

    private fun applyStage(input: FloatArray, output: FloatArray, stage: Int) {
        val bq = biquads[stage]
        val b = bq.coefficients.b; val a = bq.coefficients.a
        val xh = bq.x; val yh = bq.y
        for (n in input.indices) {
            val xn = input[n]
            val yn = b[0] * xn + b[1] * xh[0] + b[2] * xh[1] - a[0] * yh[0] - a[1] * yh[1]
            xh[1] = xh[0]; xh[0] = xn
            yh[1] = yh[0]; yh[0] = yn
            output[n] = yn
        }
    }

    private fun applyStageInPlace(data: FloatArray, stage: Int) {
        val bq = biquads[stage]
        val b = bq.coefficients.b; val a = bq.coefficients.a
        val xh = bq.x; val yh = bq.y
        for (n in data.indices) {
            val xn = data[n]
            val yn = b[0] * xn + b[1] * xh[0] + b[2] * xh[1] - a[0] * yh[0] - a[1] * yh[1]
            xh[1] = xh[0]; xh[0] = xn
            yh[1] = yh[0]; yh[0] = yn
            data[n] = yn
        }
    }
}
