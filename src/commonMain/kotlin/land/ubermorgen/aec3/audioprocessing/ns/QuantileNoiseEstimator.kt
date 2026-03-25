package land.ubermorgen.aec3.audioprocessing.ns

import kotlin.math.abs

/**
 * Quantile-based noise floor estimator.
 * Port of `ns/quantile_noise_estimator.rs`.
 */
internal class QuantileNoiseEstimator {
    companion object {
        const val SIMULT = 3
    }

    private val density = FloatArray(SIMULT * FFT_SIZE_BY_2_PLUS_1) { 0.3f }
    private val logQuantile = FloatArray(SIMULT * FFT_SIZE_BY_2_PLUS_1) { 8.0f }
    private val quantile = FloatArray(FFT_SIZE_BY_2_PLUS_1)
    private val counter: IntArray
    private var numUpdates = 1

    init {
        counter = IntArray(SIMULT) { i ->
            (LONG_STARTUP_PHASE_BLOCKS.toFloat() * (i + 1).toFloat() / SIMULT.toFloat()).toInt()
        }
    }

    fun estimate(signalSpectrum: FloatArray, noiseSpectrum: FloatArray) {
        val logSpectrum = FloatArray(FFT_SIZE_BY_2_PLUS_1)
        logApproximationSlice(signalSpectrum, logSpectrum)

        var quantileIndexToReturn = -1

        for (s in 0 until SIMULT) {
            val k = s * FFT_SIZE_BY_2_PLUS_1
            val oneByCounterPlus1 = 1f / (counter[s] + 1f)

            for (i in 0 until FFT_SIZE_BY_2_PLUS_1) {
                val j = k + i
                val delta = if (density[j] > 1f) 40f / density[j] else 40f
                val multiplier = delta * oneByCounterPlus1

                if (logSpectrum[i] > logQuantile[j]) {
                    logQuantile[j] += 0.25f * multiplier
                } else {
                    logQuantile[j] -= 0.75f * multiplier
                }

                val width = 0.01f
                val oneByWidthPlus2 = 1f / (2f * width)
                if (abs(logSpectrum[i] - logQuantile[j]) < width) {
                    density[j] = (counter[s] * density[j] + oneByWidthPlus2) * oneByCounterPlus1
                }
            }

            if (counter[s] >= LONG_STARTUP_PHASE_BLOCKS) {
                counter[s] = 0
                if (numUpdates >= LONG_STARTUP_PHASE_BLOCKS) {
                    quantileIndexToReturn = k
                }
            }
            counter[s]++
        }

        if (numUpdates < LONG_STARTUP_PHASE_BLOCKS) {
            quantileIndexToReturn = FFT_SIZE_BY_2_PLUS_1 * (SIMULT - 1)
            numUpdates++
        }

        if (quantileIndexToReturn >= 0) {
            expApproximationSlice(
                logQuantile.copyOfRange(quantileIndexToReturn, quantileIndexToReturn + FFT_SIZE_BY_2_PLUS_1),
                quantile,
            )
        }

        quantile.copyInto(noiseSpectrum)
    }
}
