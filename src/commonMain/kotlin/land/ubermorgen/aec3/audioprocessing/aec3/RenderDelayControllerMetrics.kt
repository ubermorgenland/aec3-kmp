package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.METRICS_REPORTING_INTERVAL_BLOCKS
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.NUM_BLOCKS_PER_SECOND

/** Handles metrics reporting for the render delay controller. Port of `render_delay_controller_metrics.rs`. */
internal class RenderDelayControllerMetrics {
    private companion object { const val MAX_SKEW_SHIFT_COUNT = 20 }

    private var delayBlocks = 0
    private var reliableDelayEstimateCounter = 0
    private var delayChangeCounter = 0
    private var callCounter = 0
    private var skewReportTimer = 0
    private var initialCallCounter = 0
    var metricsReported = false
        private set
    private var initialUpdate = true
    private var skewShiftCount = 0

    fun update(
        delaySamples: Int?,
        bufferDelayBlocks: Int,
        skewShiftBlocks: Int?,
        clockdrift: ClockDriftLevel,
    ) {
        callCounter++
        if (!initialUpdate) {
            val db = if (delaySamples != null) {
                reliableDelayEstimateCounter++; delaySamples / BLOCK_SIZE + 2
            } else 0
            if (db != delayBlocks) { delayBlocks = db; delayChangeCounter++ }
            if (skewShiftBlocks != null) skewShiftCount = skewShiftCount.coerceAtMost(MAX_SKEW_SHIFT_COUNT)
        } else {
            initialCallCounter++
            if (initialCallCounter == 5 * NUM_BLOCKS_PER_SECOND) initialUpdate = false
        }
        if (callCounter == METRICS_REPORTING_INTERVAL_BLOCKS) {
            metricsReported = true; callCounter = 0; resetMetrics()
        } else {
            metricsReported = false
        }
        if (!initialUpdate) {
            skewReportTimer++
            if (skewReportTimer == 60 * NUM_BLOCKS_PER_SECOND) { skewShiftCount = 0; skewReportTimer = 0 }
        }
    }

    private fun resetMetrics() { delayChangeCounter = 0; reliableDelayEstimateCounter = 0 }
}
