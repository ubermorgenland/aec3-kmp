package land.ubermorgen.aec3.audioprocessing.ns

import kotlin.math.abs

/**
 * Prior signal model estimator using feature histograms.
 * Port of `ns/prior_signal_model_estimator.rs`.
 */
internal class PriorSignalModelEstimator(lrtInitialValue: Float = LRT_FEATURE_THR) {
    val priorModel = PriorSignalModel().also { it.lrt = lrtInitialValue }

    fun update(histograms: Histograms) {
        var lowLrtFluctuations = false
        updateLrt(histograms.lrt, lowLrtFluctuationsOut = { lowLrtFluctuations = it })

        val (specFlatPeakPos, specFlatPeakWeight) =
            findFirstOfTwoLargestPeaks(BIN_SIZE_SPEC_FLAT, histograms.spectralFlatness)
        val (specDiffPeakPos, specDiffPeakWeight) =
            findFirstOfTwoLargestPeaks(BIN_SIZE_SPEC_DIFF, histograms.spectralDiff)

        val useSpecFlat = if (specFlatPeakWeight < 0.3f * 500f || specFlatPeakPos < 0.6f) 0 else 1
        val useSpecDiff = if (specDiffPeakWeight < 0.3f * 500f || lowLrtFluctuations) 0 else 1

        priorModel.templateDiffThreshold = (1.2f * specDiffPeakPos).coerceIn(0.16f, 1.0f)

        val oneByFeatureSum = 1f / (1f + useSpecFlat + useSpecDiff)
        priorModel.lrtWeighting = oneByFeatureSum

        if (useSpecFlat == 1) {
            priorModel.flatnessThreshold = (0.9f * specFlatPeakPos).coerceIn(0.1f, 0.95f)
            priorModel.flatnessWeighting = oneByFeatureSum
        } else {
            priorModel.flatnessWeighting = 0f
        }

        priorModel.differenceWeighting = if (useSpecDiff == 1) oneByFeatureSum else 0f
    }

    // -------------------------------------------------------------------------

    private fun updateLrt(
        lrtHistogram: IntArray,
        lowLrtFluctuationsOut: (Boolean) -> Unit,
    ) {
        var average = 0f
        var averageCompl = 0f
        var averageSquared = 0f
        var count = 0

        for (i in 0 until minOf(10, lrtHistogram.size)) {
            val binMid = (i + 0.5f) * BIN_SIZE_LRT
            average += lrtHistogram[i] * binMid
            count += lrtHistogram[i]
        }
        if (count > 0) average /= count.toFloat()

        for (i in lrtHistogram.indices) {
            val binMid = (i + 0.5f) * BIN_SIZE_LRT
            averageSquared += lrtHistogram[i] * binMid * binMid
            averageCompl += lrtHistogram[i] * binMid
        }

        val oneByWindow = 1f / FEATURE_UPDATE_WINDOW_SIZE
        averageSquared *= oneByWindow
        averageCompl *= oneByWindow

        val lowFluc = averageSquared - average * averageCompl < 0.05f
        lowLrtFluctuationsOut(lowFluc)

        val maxLrt = 1.0f
        val minLrt = 0.2f
        priorModel.lrt = if (lowFluc) maxLrt else (1.2f * average).coerceIn(minLrt, maxLrt)
    }

    private fun findFirstOfTwoLargestPeaks(
        binSize: Float,
        histogram: IntArray,
    ): Pair<Float, Float> {
        var peakValue = 0
        var secondaryPeakValue = 0
        var peakPosition = 0f
        var secondaryPeakPosition = 0f
        var peakWeight = 0
        var secondaryPeakWeight = 0

        for (i in histogram.indices) {
            val binMid = (i + 0.5f) * binSize
            val value = histogram[i]
            if (value > peakValue) {
                secondaryPeakValue = peakValue
                secondaryPeakWeight = peakWeight
                secondaryPeakPosition = peakPosition
                peakValue = value
                peakWeight = value
                peakPosition = binMid
            } else if (value > secondaryPeakValue) {
                secondaryPeakValue = value
                secondaryPeakWeight = value
                secondaryPeakPosition = binMid
            }
        }

        if (abs(secondaryPeakPosition - peakPosition) < 2f * binSize &&
            secondaryPeakWeight > 0.5f * peakWeight
        ) {
            peakWeight += secondaryPeakWeight
            peakPosition = 0.5f * (peakPosition + secondaryPeakPosition)
        }

        return Pair(peakPosition, peakWeight.toFloat())
    }
}
