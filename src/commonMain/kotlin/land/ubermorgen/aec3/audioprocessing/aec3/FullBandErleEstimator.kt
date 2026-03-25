package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.Erle as ErleConfig
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.fastApproxLog2f
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/**
 * Full-band (time-domain) ERLE estimator.
 * Port of `fullband_erle_estimator.rs`.
 */
internal class FullBandErleEstimator(config: ErleConfig, numCaptureChannels: Int) {
    private companion object {
        const val EPSILON = 1e-3f
        const val X2_BAND_ENERGY_THRESHOLD = 44_015_068f
        const val BLOCKS_TO_HOLD_ERLE = 100
        const val POINTS_TO_ACCUMULATE = 6
    }

    private val minErleLog2: Float = fastApproxLog2f(config.min + EPSILON)
    private val maxErleLfLog2: Float = fastApproxLog2f(config.maxL + EPSILON)
    private val holdCountersTimeDomain: IntArray = IntArray(numCaptureChannels)
    private val erleTimeDomainLog2: FloatArray = FloatArray(numCaptureChannels) { fastApproxLog2f(config.min + EPSILON) }
    private val instantaneousErle: Array<ErleInstantaneous> = Array(numCaptureChannels) { ErleInstantaneous(config) }
    private val linearFiltersQualities: Array<Float?> = arrayOfNulls(numCaptureChannels)

    init { reset() }

    fun reset() {
        for (inst in instantaneousErle) inst.reset()
        updateQualityEstimates()
        erleTimeDomainLog2.fill(minErleLog2)
        holdCountersTimeDomain.fill(0)
    }

    fun update(
        x2: FloatArray,
        y2: Array<FloatArray>,
        e2: Array<FloatArray>,
        convergedFilters: BooleanArray,
    ) {
        val x2Sum = x2.sum()
        for ((ch, converged) in convergedFilters.withIndex()) {
            if (converged) {
                if (x2Sum > X2_BAND_ENERGY_THRESHOLD * x2.size) {
                    val y2Sum = y2[ch].sum()
                    val e2Sum = e2[ch].sum()
                    if (instantaneousErle[ch].update(y2Sum, e2Sum)) {
                        holdCountersTimeDomain[ch] = BLOCKS_TO_HOLD_ERLE
                        instantaneousErle[ch].instErleLog2()?.let { inst ->
                            erleTimeDomainLog2[ch] += 0.1f * (inst - erleTimeDomainLog2[ch])
                            erleTimeDomainLog2[ch] = erleTimeDomainLog2[ch].coerceIn(minErleLog2, maxErleLfLog2)
                        }
                    }
                }
            }
            holdCountersTimeDomain[ch]--
            if (holdCountersTimeDomain[ch] <= 0) {
                erleTimeDomainLog2[ch] = maxOf(erleTimeDomainLog2[ch] - 0.044f, minErleLog2)
            }
            if (holdCountersTimeDomain[ch] == 0) {
                instantaneousErle[ch].resetAccumulators()
            }
        }
        updateQualityEstimates()
    }

    fun fullbandErleLog2(): Float =
        erleTimeDomainLog2.minOrNull() ?: minErleLog2

    fun getLinearQualityEstimates(): Array<Float?> = linearFiltersQualities

    private fun updateQualityEstimates() {
        for (ch in linearFiltersQualities.indices) {
            linearFiltersQualities[ch] = instantaneousErle[ch].qualityEstimate()
        }
    }

    private class ErleInstantaneous(config: ErleConfig) {
        private val clampQualityToZero: Boolean = config.clampQualityEstimateToZero
        private val clampQualityToOne: Boolean = config.clampQualityEstimateToOne
        private var erleLog2: Float? = null
        private var instQualityEstimate: Float = 0f
        private var maxErleLog2: Float = -10f
        private var minErleLog2: Float = 33f
        private var y2Accum: Float = 0f
        private var e2Accum: Float = 0f
        private var numPoints: Int = 0

        init { reset() }

        fun reset() {
            resetAccumulators()
            maxErleLog2 = -10f
            minErleLog2 = 33f
            instQualityEstimate = 0f
        }

        fun resetAccumulators() {
            erleLog2 = null
            instQualityEstimate = 0f
            numPoints = 0
            e2Accum = 0f
            y2Accum = 0f
        }

        fun update(y2Sum: Float, e2Sum: Float): Boolean {
            e2Accum += e2Sum
            y2Accum += y2Sum
            numPoints++
            var updated = false
            if (numPoints == POINTS_TO_ACCUMULATE) {
                if (e2Accum > 0f) {
                    erleLog2 = fastApproxLog2f(y2Accum / e2Accum + EPSILON)
                    updated = true
                }
                numPoints = 0; e2Accum = 0f; y2Accum = 0f
            }
            if (updated) { updateMaxMin(); updateQualityEstimate() }
            return updated
        }

        fun instErleLog2(): Float? = erleLog2

        fun qualityEstimate(): Float? = erleLog2?.let {
            var v = instQualityEstimate
            if (clampQualityToZero) v = v.coerceAtLeast(0f)
            if (clampQualityToOne) v = v.coerceAtMost(1f)
            v
        }

        private fun updateMaxMin() {
            val v = erleLog2 ?: return
            if (v > maxErleLog2) maxErleLog2 = v else maxErleLog2 -= 0.0004f
            if (v < minErleLog2) minErleLog2 = v else minErleLog2 += 0.0004f
        }

        private fun updateQualityEstimate() {
            val v = erleLog2 ?: return
            val quality = if (maxErleLog2 > minErleLog2)
                (v - minErleLog2) / (maxErleLog2 - minErleLog2) else 0f
            if (quality > instQualityEstimate)
                instQualityEstimate = quality
            else
                instQualityEstimate += 0.07f * (quality - instQualityEstimate)
        }
    }
}
