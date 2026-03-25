package land.ubermorgen.aec3.audioprocessing.aec3.delay

import land.ubermorgen.aec3.api.DelaySelectionThresholds
import land.ubermorgen.aec3.audioprocessing.aec3.DelayEstimate
import land.ubermorgen.aec3.audioprocessing.aec3.DelayEstimateQuality

/**
 * Histogram-based aggregator for MatchedFilter lag estimates.
 * Port of `matched_filter_lag_aggregator.rs`.
 */
internal class MatchedFilterLagAggregator(
    maxFilterLag: Int,
    private val thresholds: DelaySelectionThresholds,
) {
    private companion object {
        const val HISTOGRAM_DATA_SIZE = 250
    }

    private val histogram = IntArray(maxFilterLag + 1)
    private val histogramData = IntArray(HISTOGRAM_DATA_SIZE)
    private var histogramDataIndex = 0
    private var significantCandidateFound = false

    fun reset(hardReset: Boolean) {
        histogram.fill(0)
        histogramData.fill(0)
        histogramDataIndex = 0
        if (hardReset) significantCandidateFound = false
    }

    fun aggregate(lagEstimates: Array<LagEstimate>): DelayEstimate? {
        var bestAccuracy = 0f
        var bestIdx = -1
        for ((i, est) in lagEstimates.withIndex()) {
            if (est.updated && est.reliable && est.accuracy > bestAccuracy) {
                bestAccuracy = est.accuracy
                bestIdx = i
            }
        }
        if (bestIdx < 0) return null

        // Remove oldest histogram contribution.
        val oldLag = histogramData[histogramDataIndex]
        if (oldLag < histogram.size) histogram[oldLag]--

        // Insert new candidate lag.
        var lag = lagEstimates[bestIdx].lag
        if (lag >= histogram.size) lag = histogram.size - 1
        histogramData[histogramDataIndex] = lag
        histogram[lag]++
        histogramDataIndex = (histogramDataIndex + 1) % HISTOGRAM_DATA_SIZE

        var candidate = 0; var count = 0
        for (i in histogram.indices) {
            if (histogram[i] > count) { count = histogram[i]; candidate = i }
        }

        if (count > thresholds.converged) significantCandidateFound = true

        return if (count > thresholds.converged ||
            (count > thresholds.initial && !significantCandidateFound)
        ) {
            val quality = if (significantCandidateFound) DelayEstimateQuality.Refined
            else DelayEstimateQuality.Coarse
            DelayEstimate(quality, candidate)
        } else null
    }
}
