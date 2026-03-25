package land.ubermorgen.aec3.audioprocessing.aec3.state

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.DelayEstimate
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.NUM_BLOCKS_PER_SECOND

/**
 * Maps FilterAnalyzer delay estimates to the total filter delay seen by AecState.
 * Port of `aec_state/filter_delay.rs`.
 */
internal class FilterDelay(config: EchoCanceller3Config, numCaptureChannels: Int) {
    private val delayHeadroomSamples: Int = config.delay.delayHeadroomSamples
    private var externalDelayReported_ = false
    private val filterDelaysBlocks_ = IntArray(numCaptureChannels)
    private var minFilterDelay_ = 0
    private var storedExternalDelay: DelayEstimate? = null

    fun externalDelayReported(): Boolean = externalDelayReported_
    fun directPathFilterDelays(): IntArray = filterDelaysBlocks_
    fun minDirectPathFilterDelay(): Int = minFilterDelay_

    fun update(
        analyzerFilterDelayEstimatesBlocks: IntArray,
        externalDelay: DelayEstimate?,
        blocksWithProperFilterAdaptation: Int,
    ) {
        if (externalDelay != null) {
            val stored = storedExternalDelay
            if (stored == null || stored.delay != externalDelay.delay) {
                storedExternalDelay = externalDelay
                externalDelayReported_ = true
            }
        }

        val mayNotHaveConverged = blocksWithProperFilterAdaptation < 2 * NUM_BLOCKS_PER_SECOND
        if (mayNotHaveConverged && storedExternalDelay != null) {
            filterDelaysBlocks_.fill(delayHeadroomSamples / BLOCK_SIZE)
        } else {
            analyzerFilterDelayEstimatesBlocks.copyInto(filterDelaysBlocks_)
        }

        minFilterDelay_ = filterDelaysBlocks_.minOrNull() ?: 0
    }
}
