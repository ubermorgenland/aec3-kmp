package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_MINUS_1
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/**
 * Estimates the echo return loss per frequency band.
 * Port of `erl_estimator.rs`.
 */
internal class ErlEstimator(private val startupPhaseLengthBlocks: Int) {
    private companion object {
        const val MIN_ERL = 0.01f
        const val MAX_ERL = 1000f
        const val HOLD_BLOCKS = 1000
        const val X2_BAND_ENERGY_THRESHOLD = 44_015_068f
    }

    private val erl_ = FloatArray(FFT_LENGTH_BY_2_PLUS_1) { MAX_ERL }
    private val holdCounters = IntArray(FFT_LENGTH_BY_2_MINUS_1)
    private var erlTimeDomain_ = MAX_ERL
    private var holdCounterTimeDomain = 0
    private var blocksSinceReset = 0

    fun reset() { blocksSinceReset = 0 }

    fun erl(): FloatArray = erl_
    fun erlTimeDomain(): Float = erlTimeDomain_

    fun update(
        convergedFilters: BooleanArray,
        renderSpectra: Array<FloatArray>,
        captureSpectra: Array<FloatArray>,
    ) {
        val firstConverged = convergedFilters.indexOfFirst { it }
        if (firstConverged < 0) {
            blocksSinceReset = (blocksSinceReset + 1).coerceAtMost(Int.MAX_VALUE)
            return
        }
        blocksSinceReset = (blocksSinceReset + 1).coerceAtMost(Int.MAX_VALUE)
        if (blocksSinceReset < startupPhaseLengthBlocks) return

        // Aggregate capture spectra — max across converged channels.
        val maxCapture = captureSpectra[firstConverged].copyOf()
        for (ch in captureSpectra.indices) {
            if (ch == firstConverged || !convergedFilters[ch]) continue
            val spec = captureSpectra[ch]
            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                if (spec[k] > maxCapture[k]) maxCapture[k] = spec[k]
            }
        }

        // Aggregate render spectra — max across all channels.
        val maxRender = renderSpectra[0].copyOf()
        for (ch in 1 until renderSpectra.size) {
            val spec = renderSpectra[ch]
            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                if (spec[k] > maxRender[k]) maxRender[k] = spec[k]
            }
        }

        // Update per-band ERL.
        for (k in 1 until FFT_LENGTH_BY_2) {
            if (maxRender[k] > X2_BAND_ENERGY_THRESHOLD) {
                val newErl = maxCapture[k] / maxRender[k]
                if (newErl < erl_[k]) {
                    holdCounters[k - 1] = HOLD_BLOCKS
                    erl_[k] += 0.1f * (newErl - erl_[k])
                    if (erl_[k] < MIN_ERL) erl_[k] = MIN_ERL
                }
            }
        }
        for (i in holdCounters.indices) holdCounters[i]--
        for (bin in holdCounters.indices) {
            if (holdCounters[bin] <= 0) {
                val idx = bin + 1
                erl_[idx] = minOf(2f * erl_[idx], MAX_ERL)
            }
        }
        erl_[0] = erl_[1]
        erl_[FFT_LENGTH_BY_2] = erl_[FFT_LENGTH_BY_2 - 1]

        // Update time-domain ERL.
        val x2Sum = maxRender.sum()
        if (x2Sum > X2_BAND_ENERGY_THRESHOLD * FFT_LENGTH_BY_2_PLUS_1) {
            val y2Sum = maxCapture.sum()
            val newErl = y2Sum / x2Sum
            if (newErl < erlTimeDomain_) {
                holdCounterTimeDomain = HOLD_BLOCKS
                erlTimeDomain_ += 0.1f * (newErl - erlTimeDomain_)
                if (erlTimeDomain_ < MIN_ERL) erlTimeDomain_ = MIN_ERL
            }
        }
        holdCounterTimeDomain--
        if (holdCounterTimeDomain <= 0)
            erlTimeDomain_ = minOf(2f * erlTimeDomain_, MAX_ERL)
    }
}
