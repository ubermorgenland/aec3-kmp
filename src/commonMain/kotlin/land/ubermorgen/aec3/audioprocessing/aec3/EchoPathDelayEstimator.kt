package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.MATCHED_FILTER_ALIGNMENT_SHIFT_SIZE_SUB_BLOCKS
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.MATCHED_FILTER_WINDOW_SIZE_SUB_BLOCKS
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.NUM_BLOCKS_PER_SECOND
import land.ubermorgen.aec3.audioprocessing.aec3.delay.MatchedFilter
import land.ubermorgen.aec3.audioprocessing.aec3.delay.MatchedFilterLagAggregator

/**
 * Estimates the render/capture delay by correlating the decimated capture signal
 * with the downsampled render buffer.
 * Port of `echo_path_delay_estimator.rs`.
 */
internal class EchoPathDelayEstimator(config: EchoCanceller3Config, numCaptureChannels: Int) {
    private val downSamplingFactor: Int = config.delay.downSamplingFactor
    private val subBlockSize: Int = BLOCK_SIZE / downSamplingFactor
    private val captureMixer: AlignmentMixer =
        AlignmentMixer(numCaptureChannels, config.delay.captureAlignmentMixing)
    private val captureDecimator: Decimator = Decimator(downSamplingFactor)
    private val matchedFilter: MatchedFilter = run {
        val excitationLimit = if (downSamplingFactor == 8)
            config.renderLevels.poorExcitationRenderLimitDs8
        else config.renderLevels.poorExcitationRenderLimit
        MatchedFilter(
            subBlockSize = subBlockSize,
            windowSizeSubBlocks = MATCHED_FILTER_WINDOW_SIZE_SUB_BLOCKS,
            numMatchedFilters = config.delay.numFilters,
            alignmentShiftSubBlocks = MATCHED_FILTER_ALIGNMENT_SHIFT_SIZE_SUB_BLOCKS,
            excitationLimit = excitationLimit,
            smoothing = config.delay.delayEstimateSmoothing,
            matchingFilterThreshold = config.delay.delayCandidateDetectionThreshold,
        )
    }
    private val matchedFilterLagAggregator: MatchedFilterLagAggregator =
        MatchedFilterLagAggregator(matchedFilter.maxFilterLag(), config.delay.delaySelectionThresholds)
    private var oldAggregatedLag: DelayEstimate? = null
    private var consistentEstimateCounter: Int = 0
    private val clockdriftDetector: ClockDriftDetector = ClockDriftDetector()

    fun reset(resetDelayConfidence: Boolean) {
        resetInternal(true, resetDelayConfidence)
    }

    fun estimateDelay(
        renderBuffer: DownsampledRenderBuffer,
        capture: Array<FloatArray>,
    ): DelayEstimate? {
        val downmixedCapture = FloatArray(BLOCK_SIZE)
        captureMixer.produceOutput(capture, downmixedCapture)
        val downsampledCapture = FloatArray(subBlockSize)
        captureDecimator.decimate(downmixedCapture, downsampledCapture)
        matchedFilter.update(renderBuffer, downsampledCapture)

        var aggregated = matchedFilterLagAggregator.aggregate(matchedFilter.lagEstimates())

        if (aggregated?.quality == DelayEstimateQuality.Refined) {
            clockdriftDetector.update(aggregated.delay)
        }

        // Convert lag from sub-block units to samples.
        if (aggregated != null) {
            aggregated = aggregated.copy(delay = aggregated.delay * downSamplingFactor)
        }

        val previous = oldAggregatedLag
        if (previous != null && aggregated != null) {
            if (previous.delay == aggregated.delay) consistentEstimateCounter++
            else consistentEstimateCounter = 0
        } else {
            consistentEstimateCounter = 0
        }

        oldAggregatedLag = aggregated
        if (consistentEstimateCounter > NUM_BLOCKS_PER_SECOND / 2) {
            resetInternal(false, false)
        }
        return aggregated
    }

    fun clockdrift(): ClockDriftLevel = clockdriftDetector.level()

    private fun resetInternal(resetLagAggregator: Boolean, resetDelayConfidence: Boolean) {
        if (resetLagAggregator) matchedFilterLagAggregator.reset(resetDelayConfidence)
        matchedFilter.reset()
        oldAggregatedLag = null; consistentEstimateCounter = 0
    }
}
