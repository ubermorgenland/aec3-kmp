package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.api.Metrics
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.numBandsForRate
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.validFullBandRate

/**
 * High-level coordinator for the AEC3 pipeline that processes blocks of capture/render audio.
 * Port of `block_processor.rs`.
 */
internal class BlockProcessor(
    private val config: EchoCanceller3Config,
    private val sampleRateHz: Int,
    numRenderChannels: Int,
    numCaptureChannels: Int,
) {
    init { require(validFullBandRate(sampleRateHz)) }

    private val renderBuffer = RenderDelayBuffer(config, sampleRateHz, numRenderChannels)
    private val delayController: RenderDelayController? =
        if (!config.delay.useExternalDelayEstimator)
            RenderDelayController(config, numCaptureChannels)
        else null
    private val echoRemover = EchoRemover(config, sampleRateHz, numRenderChannels, numCaptureChannels)
    private val metrics = BlockProcessorMetrics()

    private var captureProperlyStarted = false
    private var renderProperlyStarted = false
    private var renderEvent = BufferingEvent.None
    private var captureCallCounter = 0
    private var estimatedDelay: DelayEstimate? = null

    fun processCapture(
        echoPathGainChange: Boolean,
        captureSignalSaturation: Boolean,
        linearOutput: Array<Array<FloatArray>>?,
        captureBlock: Array<Array<FloatArray>>,
    ) {
        captureCallCounter++
        if (!renderProperlyStarted) return
        if (!captureProperlyStarted) {
            captureProperlyStarted = true
            renderBuffer.reset()
            delayController?.reset(true)
        }

        var echoPathVariability = EchoPathVariability(echoPathGainChange, DelayAdjustment.None, false)

        if (renderEvent == BufferingEvent.RenderOverrun) {
            echoPathVariability = echoPathVariability.copy(delayChange = DelayAdjustment.BufferFlush)
            delayController?.reset(true)
        }
        renderEvent = BufferingEvent.None

        val bufferEvent = renderBuffer.prepareCaptureProcessing()
        if (bufferEvent == BufferingEvent.RenderUnderrun) delayController?.reset(false)

        val hasDelayEstimator = !config.delay.useExternalDelayEstimator
        if (hasDelayEstimator) {
            delayController?.let { ctrl ->
                estimatedDelay = ctrl.getDelay(
                    renderBuffer.downsampledRenderBuffer(),
                    renderBuffer.delay(),
                    captureBlock[0],
                )
                estimatedDelay?.let { delay ->
                    val delayChanged = renderBuffer.alignFromDelay(delay.delay)
                    if (delayChanged) echoPathVariability = echoPathVariability.copy(delayChange = DelayAdjustment.NewDetectedDelay)
                }
                echoPathVariability = echoPathVariability.copy(clockDrift = ctrl.hasClockdrift())
            }
        } else {
            renderBuffer.alignFromExternalDelay()
            estimatedDelay = null
        }

        if (hasDelayEstimator || renderBuffer.hasReceivedBufferDelay()) {
            val renderView = renderBuffer.renderBuffer()
            echoRemover.processCapture(
                echoPathVariability, captureSignalSaturation, estimatedDelay,
                renderView, linearOutput, captureBlock,
            )
        }

        metrics.updateCapture(false)
    }

    fun bufferRender(renderBlock: Array<Array<FloatArray>>) {
        renderEvent = renderBuffer.insert(renderBlock)
        metrics.updateRender(renderEvent != BufferingEvent.None)
        renderProperlyStarted = true
        delayController?.logRenderCall()
    }

    fun updateEchoLeakageStatus(leakageDetected: Boolean) {
        echoRemover.updateEchoLeakageStatus(leakageDetected)
    }

    fun setAudioBufferDelay(delayMs: Int) { renderBuffer.setAudioBufferDelay(delayMs) }

    fun getMetrics(): Metrics {
        var m = echoRemover.metrics()
        val delayMs = if (captureProperlyStarted) renderBuffer.delay() * 4 else 0
        m = m.copy(delayMs = delayMs)
        return m
    }
}
