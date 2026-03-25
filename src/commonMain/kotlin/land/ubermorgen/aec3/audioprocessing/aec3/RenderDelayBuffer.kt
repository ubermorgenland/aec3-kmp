package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.getDownSampledBufferSize
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.getRenderDelayBufferSize
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.numBandsForRate
import land.ubermorgen.aec3.audioprocessing.aec3.fft.Aec3Fft
import kotlin.math.pow

enum class BufferingEvent { None, RenderUnderrun, RenderOverrun, ApiCallSkew }

/**
 * Circular render delay buffer with FFT/spectrum computation for each inserted block.
 * Port of `render_delay_buffer.rs`.
 */
class RenderDelayBuffer(
    config: EchoCanceller3Config,
    sampleRateHz: Int,
    numRenderChannels: Int,
) {
    private var config: EchoCanceller3Config
    private val renderLinearAmplitudeGain: Float
    private val downSamplingFactor: Int
    private val subBlockSize: Int
    val blocks: BlockBuffer
    val spectra: SpectrumBuffer
    val ffts: FftBuffer
    var delay: Int? = null
        private set
    val lowRate: DownsampledRenderBuffer
    private val renderMixer: AlignmentMixer
    private val renderDecimator: Decimator
    private val fft: Aec3Fft = Aec3Fft()
    private val renderDs: FloatArray
    private val bufferHeadroom: Int
    private var lastCallWasRender: Boolean = false
    private var numApiCallsInARow: Int = 1
    private var maxObservedJitter: Int = 1
    private var captureCallCounter: Long = 0
    private var renderCallCounter: Long = 0
    private var renderActivityPending: Boolean = false
    private var renderActivityLatched: Boolean = false
    private var renderActivityCounter: Int = 0
    private var externalAudioBufferDelay: Int? = null
    private var externalAudioBufferDelayVerifiedAfterReset: Boolean = false
    private var minLatencyBlocks: Int = 0
    private var excessRenderDetectionCounter: Int = 0

    init {
        val requestedFactor = config.delay.downSamplingFactor.coerceAtLeast(1)
        this.config = config.copy(delay = config.delay.copy(downSamplingFactor = requestedFactor))
        downSamplingFactor = requestedFactor
        subBlockSize = BLOCK_SIZE / downSamplingFactor
        renderLinearAmplitudeGain = 10f.pow(config.renderLevels.renderPowerGainDb / 20f)
        val bufferSize = getRenderDelayBufferSize(
            downSamplingFactor, config.delay.numFilters, config.filter.main.lengthBlocks
        )
        val numBands = numBandsForRate(sampleRateHz)
        require(numBands > 0) { "Unsupported sample rate $sampleRateHz" }
        blocks = BlockBuffer(bufferSize, numBands, numRenderChannels, BLOCK_SIZE)
        spectra = SpectrumBuffer(bufferSize, numRenderChannels)
        ffts = FftBuffer(bufferSize, numRenderChannels)
        lowRate = DownsampledRenderBuffer(getDownSampledBufferSize(downSamplingFactor, config.delay.numFilters))
        renderMixer = AlignmentMixer(numRenderChannels, config.delay.renderAlignmentMixing)
        renderDecimator = Decimator(downSamplingFactor)
        renderDs = FloatArray(subBlockSize)
        bufferHeadroom = config.filter.main.lengthBlocks
        reset()
    }

    fun reset() {
        lastCallWasRender = false; numApiCallsInARow = 1
        minLatencyBlocks = 0; excessRenderDetectionCounter = 0
        lowRate.read = lowRate.offsetIndex(lowRate.write, subBlockSize)
        if (externalAudioBufferDelay != null) {
            val headroom = 2
            val extDelay = externalAudioBufferDelay!!
            var audioBufferDelay = if (extDelay <= headroom) 1 else (extDelay - headroom)
            audioBufferDelay = audioBufferDelay.coerceAtMost(maxDelay())
            applyTotalDelay(audioBufferDelay.toLong())
            delay = computeDelay().coerceAtLeast(0)
            externalAudioBufferDelayVerifiedAfterReset = false
        } else {
            applyTotalDelay(config.delay.defaultDelay.toLong())
            delay = null
        }
    }

    fun insert(block: Array<Array<FloatArray>>): BufferingEvent {
        renderCallCounter++
        if (delay != null) {
            if (!lastCallWasRender) {
                lastCallWasRender = true; numApiCallsInARow = 1
            } else {
                numApiCallsInARow++; maxObservedJitter = maxOf(maxObservedJitter, numApiCallsInARow)
            }
        }
        val previousWrite = blocks.write
        incrementWriteIndices()
        var event = BufferingEvent.None
        if (renderOverrun()) event = BufferingEvent.RenderOverrun
        if (!renderActivityPending) {
            if (detectActiveRender(block[0])) {
                renderActivityCounter++
                if (renderActivityCounter >= 20) renderActivityPending = true
            }
        }
        insertBlock(block, previousWrite)
        if (event == BufferingEvent.RenderOverrun) reset()
        return event
    }

    fun prepareCaptureProcessing(): BufferingEvent {
        var event = BufferingEvent.None
        captureCallCounter++
        if (delay != null) {
            if (lastCallWasRender) {
                lastCallWasRender = false; numApiCallsInARow = 1
            } else {
                numApiCallsInARow++; maxObservedJitter = maxOf(maxObservedJitter, numApiCallsInARow)
            }
        }
        if (detectExcessRenderBlocks()) {
            reset(); event = BufferingEvent.RenderOverrun
        } else if (renderUnderrun()) {
            incrementReadIndices()
            delay?.let { if (it > 0) delay = it - 1 }
            event = BufferingEvent.RenderUnderrun
        } else {
            incrementLowRateReadIndices(); incrementReadIndices()
        }
        renderActivityLatched = renderActivityPending
        if (renderActivityPending) { renderActivityCounter = 0; renderActivityPending = false }
        return event
    }

    fun alignFromDelay(delayBlocks: Int): Boolean {
        if (!externalAudioBufferDelayVerifiedAfterReset && externalAudioBufferDelay != null && delay != null) {
            externalAudioBufferDelayVerifiedAfterReset = true
        }
        if (delay == delayBlocks) return false
        delay = delayBlocks
        var totalDelay = mapDelayToTotalDelay(delayBlocks)
        totalDelay = totalDelay.coerceIn(0, maxDelay())
        applyTotalDelay(totalDelay.toLong())
        return true
    }

    fun alignFromExternalDelay() {
        externalAudioBufferDelay?.let { external ->
            val d = renderCallCounter - captureCallCounter + external
            applyTotalDelay(d)
        }
    }

    fun delay(): Int = computeDelay().coerceAtLeast(0)
    fun maxDelay(): Int = blocks.size - 1 - bufferHeadroom

    fun renderBuffer(): RenderBuffer = RenderBuffer(blocks, spectra, ffts, renderActivityLatched)
    fun downsampledRenderBuffer(): DownsampledRenderBuffer = lowRate

    fun setAudioBufferDelay(delayMs: Int) {
        if (externalAudioBufferDelay == null) externalAudioBufferDelayVerifiedAfterReset = false
        externalAudioBufferDelay = delayMs / 4
    }

    fun hasReceivedBufferDelay(): Boolean = externalAudioBufferDelay != null

    private fun mapDelayToTotalDelay(externalDelayBlocks: Int): Int =
        bufferLatency() + externalDelayBlocks

    private fun computeDelay(): Int {
        val latencyBlocks = bufferLatency()
        val size = spectra.size
        val internalDelay = if (spectra.read >= spectra.write)
            spectra.read - spectra.write
        else size + spectra.read - spectra.write
        return internalDelay - latencyBlocks
    }

    private fun applyTotalDelay(delay: Long) {
        blocks.read = blocks.offsetIndex(blocks.write, (-delay).toInt())
        spectra.read = spectra.offsetIndex(spectra.write, delay.toInt())
        ffts.read = ffts.offsetIndex(ffts.write, delay.toInt())
    }

    private fun insertBlock(block: Array<Array<FloatArray>>, previousWrite: Int) {
        val numBands = blocks.buffer[blocks.write].size
        val numChannels = blocks.buffer[blocks.write][0].size
        for (band in 0 until numBands) {
            for (ch in 0 until numChannels) {
                block[band][ch].copyInto(blocks.buffer[blocks.write][band][ch])
                if (kotlin.math.abs(renderLinearAmplitudeGain - 1f) > Float.MIN_VALUE) {
                    val arr = blocks.buffer[blocks.write][band][ch]
                    for (i in arr.indices) arr[i] *= renderLinearAmplitudeGain
                }
            }
        }
        // Mix render channels to mono and decimate for the downsampled buffer.
        val downmixed = FloatArray(BLOCK_SIZE)
        renderMixer.produceOutput(blocks.buffer[blocks.write][0], downmixed)
        renderDecimator.decimate(downmixed, renderDs)
        // Write decimated samples in reverse into the downsampled buffer.
        for (i in renderDs.indices) lowRate.buffer[lowRate.write + i] = renderDs[renderDs.size - 1 - i]
        // Compute FFT and spectrum for each render channel.
        for (ch in 0 until numChannels) {
            fft.paddedFft(
                blocks.buffer[blocks.write][0][ch],
                blocks.buffer[previousWrite][0][ch],
                ffts.buffer[ffts.write][ch],
            )
            ffts.buffer[ffts.write][ch].spectrum(spectra.buffer[spectra.write][ch])
        }
    }

    private fun detectActiveRender(x: Array<FloatArray>): Boolean {
        val energy = x[0].fold(0f) { acc, v -> acc + v * v }
        val limit = config.renderLevels.activeRenderLimit
        return energy > limit * limit * FFT_LENGTH_BY_2
    }

    private fun detectExcessRenderBlocks(): Boolean {
        val latencyBlocks = bufferLatency()
        if (latencyBlocks < minLatencyBlocks) minLatencyBlocks = latencyBlocks
        excessRenderDetectionCounter++
        var excessDetected = false
        if (excessRenderDetectionCounter >= config.buffering.excessRenderDetectionIntervalBlocks) {
            excessDetected = minLatencyBlocks > config.buffering.maxAllowedExcessRenderBlocks
            minLatencyBlocks = latencyBlocks
            excessRenderDetectionCounter = 0
        }
        return excessDetected
    }

    private fun bufferLatency(): Int {
        val size = lowRate.buffer.size
        var latencySamples = (size + lowRate.read - lowRate.write) % size
        if (latencySamples < 0) latencySamples += size
        return latencySamples / subBlockSize
    }

    private fun incrementWriteIndices() {
        lowRate.updateWriteIndex(-subBlockSize)
        blocks.incWriteIndex(); spectra.decWriteIndex(); ffts.decWriteIndex()
    }

    private fun incrementLowRateReadIndices() {
        lowRate.updateReadIndex(-subBlockSize)
    }

    private fun incrementReadIndices() {
        if (blocks.read != blocks.write) {
            blocks.incReadIndex(); spectra.decReadIndex(); ffts.decReadIndex()
        }
    }

    private fun renderOverrun(): Boolean = lowRate.read == lowRate.write || blocks.read == blocks.write
    private fun renderUnderrun(): Boolean = lowRate.read == lowRate.write
}
