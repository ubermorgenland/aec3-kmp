package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE_LOG2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.NUM_BLOCKS_PER_SECOND

/**
 * Aligns the render buffer with the capture signal by maintaining a delay estimate
 * with headroom and hysteresis.
 * Port of `render_delay_controller.rs`.
 */
internal class RenderDelayController(
    config: EchoCanceller3Config,
    numCaptureChannels: Int,
) {
    private val hysteresisLimitBlocks: Int = config.delay.hysteresisLimitBlocks
    private val delayHeadroomSamples: Int = config.delay.delayHeadroomSamples
    private var delay: DelayEstimate? = null
    private val delayEstimator: EchoPathDelayEstimator =
        EchoPathDelayEstimator(config, numCaptureChannels)
    private val metrics: RenderDelayControllerMetrics = RenderDelayControllerMetrics()
    private var delaySamples: DelayEstimate? = null
    private var captureCallCounter: Int = 0
    private var delayChangeCounter: Int = 0
    private var lastDelayEstimateQuality: DelayEstimateQuality = DelayEstimateQuality.Coarse

    fun reset(resetDelayConfidence: Boolean) {
        delay = null; delaySamples = null
        delayEstimator.reset(resetDelayConfidence)
        delayChangeCounter = 0
        if (resetDelayConfidence) lastDelayEstimateQuality = DelayEstimateQuality.Coarse
    }

    fun logRenderCall() {}

    fun getDelay(
        renderBuffer: DownsampledRenderBuffer,
        renderDelayBufferDelay: Int,
        capture: Array<FloatArray>,
    ): DelayEstimate? {
        captureCallCounter++
        val estimate = delayEstimator.estimateDelay(renderBuffer, capture)

        if (estimate != null) {
            val delayChanged = delaySamples?.delay != estimate.delay
            if (delayChanged) delayChangeCounter = 0
            delaySamples = delaySamples?.let { stored ->
                stored.copy(
                    delay = estimate.delay,
                    quality = estimate.quality,
                    blocksSinceLastChange = if (stored.delay == estimate.delay) stored.blocksSinceLastChange + 1 else 0,
                    blocksSinceLastUpdate = 0,
                )
            } ?: estimate
        } else {
            delaySamples = delaySamples?.let { stored ->
                stored.copy(
                    blocksSinceLastChange = stored.blocksSinceLastChange + 1,
                    blocksSinceLastUpdate = stored.blocksSinceLastUpdate + 1,
                )
            }
        }

        if (delayChangeCounter < 2 * NUM_BLOCKS_PER_SECOND) delayChangeCounter++

        delaySamples?.let { ds ->
            val useHysteresis = lastDelayEstimateQuality == DelayEstimateQuality.Refined &&
                ds.quality == DelayEstimateQuality.Refined
            val hysteresis = if (useHysteresis) hysteresisLimitBlocks else 0
            delay = computeBufferDelay(delay, hysteresis, delayHeadroomSamples, ds)
            lastDelayEstimateQuality = ds.quality
        }

        metrics.update(
            delaySamples = delaySamples?.delay,
            bufferDelayBlocks = delay?.delay ?: 0,
            skewShiftBlocks = null,
            clockdrift = delayEstimator.clockdrift(),
        )
        return delay
    }

    fun hasClockdrift(): Boolean = delayEstimator.clockdrift() != ClockDriftLevel.None

    private fun computeBufferDelay(
        currentDelay: DelayEstimate?,
        hysteresisLimitBlocks: Int,
        delayHeadroomSamples: Int,
        estimatedDelay: DelayEstimate,
    ): DelayEstimate {
        val delayWithHeadroom = (estimatedDelay.delay - delayHeadroomSamples).coerceAtLeast(0)
        var newDelayBlocks = delayWithHeadroom ushr BLOCK_SIZE_LOG2
        if (currentDelay != null) {
            if (newDelayBlocks > currentDelay.delay && newDelayBlocks <= currentDelay.delay + hysteresisLimitBlocks) {
                newDelayBlocks = currentDelay.delay
            }
        }
        return estimatedDelay.copy(delay = newDelayBlocks)
    }
}
