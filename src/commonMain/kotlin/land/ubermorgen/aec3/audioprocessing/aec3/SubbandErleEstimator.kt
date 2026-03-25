package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/**
 * Per-subband ERLE estimator with optional onset detection.
 * Port of `subband_erle_estimator.rs`.
 */
internal class SubbandErleEstimator(config: EchoCanceller3Config, numCaptureChannels: Int) {
    private companion object {
        const val X2_BAND_ENERGY_THRESHOLD = 44_015_068f
        const val BLOCKS_TO_HOLD_ERLE = 100
        const val BLOCKS_FOR_ONSET_DETECTION = BLOCKS_TO_HOLD_ERLE + 150
        const val POINTS_TO_ACCUMULATE = 6
    }

    private val useOnsetDetection: Boolean = config.erle.onsetDetection
    private val minErle: Float = config.erle.min
    private val maxErle: FloatArray = run {
        val arr = FloatArray(FFT_LENGTH_BY_2_PLUS_1) { config.erle.maxH }
        for (k in 0 until FFT_LENGTH_BY_2 / 2) arr[k] = config.erle.maxL
        arr
    }
    private val erle_: Array<FloatArray> = Array(numCaptureChannels) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) }
    private val erleOnsets_: Array<FloatArray> = Array(numCaptureChannels) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) }
    private val comingOnset: Array<BooleanArray> = Array(numCaptureChannels) { BooleanArray(FFT_LENGTH_BY_2_PLUS_1) }
    private val holdCounters: Array<IntArray> = Array(numCaptureChannels) { IntArray(FFT_LENGTH_BY_2_PLUS_1) }
    private val accum = AccumulatedSpectra(numCaptureChannels)

    init { reset() }

    fun reset() {
        for (erle in erle_) erle.fill(minErle)
        for (ch in erleOnsets_.indices) {
            erleOnsets_[ch].fill(minErle)
            comingOnset[ch].fill(true)
            holdCounters[ch].fill(0)
        }
        accum.reset()
    }

    fun erle(): Array<FloatArray> = erle_
    fun erleOnsets(): Array<FloatArray> = erleOnsets_

    fun update(
        x2: FloatArray,
        y2: Array<FloatArray>,
        e2: Array<FloatArray>,
        convergedFilters: BooleanArray,
    ) {
        updateAccumulatedSpectra(x2, y2, e2, convergedFilters)
        updateBands(convergedFilters)
        if (useOnsetDetection) decreaseErlePerBandForLowRenderSignals()
        for (erle in erle_) {
            erle[0] = erle[1]
            erle[FFT_LENGTH_BY_2] = erle[FFT_LENGTH_BY_2 - 1]
        }
    }

    private fun updateAccumulatedSpectra(
        x2: FloatArray,
        y2: Array<FloatArray>,
        e2: Array<FloatArray>,
        convergedFilters: BooleanArray,
    ) {
        for (ch in y2.indices) {
            if (!convergedFilters[ch]) continue
            if (accum.numPoints[ch] == POINTS_TO_ACCUMULATE) {
                accum.numPoints[ch] = 0
                accum.y2[ch].fill(0f)
                accum.e2[ch].fill(0f)
                accum.lowRenderEnergy[ch].fill(false)
            }
            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) accum.y2[ch][k] += y2[ch][k]
            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) accum.e2[ch][k] += e2[ch][k]
            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1)
                accum.lowRenderEnergy[ch][k] = accum.lowRenderEnergy[ch][k] || x2[k] < X2_BAND_ENERGY_THRESHOLD
            accum.numPoints[ch]++
        }
    }

    private fun updateBands(convergedFilters: BooleanArray) {
        for (ch in erle_.indices) {
            if (!convergedFilters[ch]) continue
            if (accum.numPoints[ch] != POINTS_TO_ACCUMULATE) continue

            val newErle = FloatArray(FFT_LENGTH_BY_2)
            val updated = BooleanArray(FFT_LENGTH_BY_2)
            for (k in 1 until FFT_LENGTH_BY_2) {
                if (accum.e2[ch][k] > 0f) {
                    newErle[k] = accum.y2[ch][k] / accum.e2[ch][k]
                    updated[k] = true
                }
            }
            if (useOnsetDetection) {
                for (k in 1 until FFT_LENGTH_BY_2) {
                    if (updated[k] && !accum.lowRenderEnergy[ch][k]) {
                        if (comingOnset[ch][k]) {
                            comingOnset[ch][k] = false
                            // use_min_erle_during_onsets = true → skip erleOnsets update
                        }
                        holdCounters[ch][k] = BLOCKS_FOR_ONSET_DETECTION
                    }
                }
            }
            for (k in 1 until FFT_LENGTH_BY_2) {
                if (updated[k]) {
                    val alpha = if (newErle[k] < erle_[ch][k]) {
                        if (accum.lowRenderEnergy[ch][k]) 0f else 0.1f
                    } else 0.05f
                    erle_[ch][k] = (erle_[ch][k] + alpha * (newErle[k] - erle_[ch][k]))
                        .coerceIn(minErle, maxErle[k])
                }
            }
        }
    }

    private fun decreaseErlePerBandForLowRenderSignals() {
        for (ch in erle_.indices) {
            for (k in 1 until FFT_LENGTH_BY_2) {
                holdCounters[ch][k]--
                if (holdCounters[ch][k] <= (BLOCKS_FOR_ONSET_DETECTION - BLOCKS_TO_HOLD_ERLE)) {
                    if (erle_[ch][k] > erleOnsets_[ch][k]) {
                        erle_[ch][k] = maxOf(erleOnsets_[ch][k], 0.97f * erle_[ch][k])
                            .coerceAtLeast(minErle)
                    }
                    if (holdCounters[ch][k] <= 0) {
                        comingOnset[ch][k] = true
                        holdCounters[ch][k] = 0
                    }
                }
            }
        }
    }

    private class AccumulatedSpectra(numCh: Int) {
        val y2: Array<FloatArray> = Array(numCh) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) }
        val e2: Array<FloatArray> = Array(numCh) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) }
        val lowRenderEnergy: Array<BooleanArray> = Array(numCh) { BooleanArray(FFT_LENGTH_BY_2_PLUS_1) }
        val numPoints: IntArray = IntArray(numCh)

        fun reset() {
            for (buf in y2) buf.fill(0f)
            for (buf in e2) buf.fill(0f)
            for (buf in lowRenderEnergy) buf.fill(false)
            numPoints.fill(0)
        }
    }
}
