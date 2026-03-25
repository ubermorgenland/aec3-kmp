package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.api.EchoControl
import land.ubermorgen.aec3.api.Metrics
import land.ubermorgen.aec3.audioprocessing.AudioBuffer
import land.ubermorgen.aec3.audioprocessing.HighPassFilter
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.MAX_NUM_BANDS
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.RENDER_TRANSFER_QUEUE_SIZE_FRAMES
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.SUB_FRAME_LENGTH
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.numBandsForRate
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.validFullBandRate

private const val LINEAR_OUTPUT_BANDS = 1

// type aliases for readability
private typealias Tensor3 = Array<Array<FloatArray>>

/**
 * Top-level AEC3 echo canceller. Implements [EchoControl] for [AudioBuffer].
 * Port of `echo_canceller3.rs`.
 */
class EchoCanceller3(
    config: EchoCanceller3Config,
    private val sampleRateHz: Int,
    numRenderChannels: Int,
    numCaptureChannels: Int,
) : EchoControl<AudioBuffer> {

    private val config: EchoCanceller3Config
    private val numBands: Int
    private val numRenderChannels: Int
    private val numCaptureChannels: Int
    private val exportLinearOutput: Boolean

    private val renderWriter: RenderWriter
    private val renderTransferQueue: SwapQueue<Tensor3>
    private val renderBlocker: FrameBlocker
    private val captureBlocker: FrameBlocker
    private val outputFramer: BlockFramer
    private val linearOutputFramer: BlockFramer?
    private val blockProcessor: BlockProcessor

    private val renderQueueOutputFrame: Tensor3
    private var renderBlock: Tensor3
    private var captureBlock: Tensor3
    private val linearOutputBlock: Tensor3?
    private val renderSubFrame: Tensor3
    private val captureSubFrame: Tensor3
    private val linearOutputSubFrame: Tensor3?

    private val blockDelayBuffer: BlockDelayBuffer
    private val apiCallMetrics = ApiCallJitterMetrics()
    private var saturatedMicrophoneSignal = false

    init {
        require(validFullBandRate(sampleRateHz)) { "Unsupported sample rate: $sampleRateHz" }
        this.config = config
        numBands = numBandsForRate(sampleRateHz)
        require(numBands in 1..MAX_NUM_BANDS)
        this.numRenderChannels = numRenderChannels
        this.numCaptureChannels = numCaptureChannels

        exportLinearOutput = config.filter.exportLinearAecOutput
        renderWriter = RenderWriter(numBands, numRenderChannels)
        renderTransferQueue = SwapQueue(RENDER_TRANSFER_QUEUE_SIZE_FRAMES)
        renderBlocker = FrameBlocker(numBands, numRenderChannels)
        captureBlocker = FrameBlocker(numBands, numCaptureChannels)
        outputFramer = BlockFramer(numBands, numCaptureChannels)
        linearOutputFramer = if (exportLinearOutput) BlockFramer(LINEAR_OUTPUT_BANDS, numCaptureChannels) else null
        blockProcessor = BlockProcessor(config, sampleRateHz, numRenderChannels, numCaptureChannels)

        val splitBandSize = AudioBuffer.SPLIT_BAND_SIZE
        renderQueueOutputFrame = allocateTensor(numBands, numRenderChannels, splitBandSize)
        renderBlock = allocateTensor(numBands, numRenderChannels, BLOCK_SIZE)
        captureBlock = allocateTensor(numBands, numCaptureChannels, BLOCK_SIZE)
        captureSubFrame = allocateTensor(numBands, numCaptureChannels, SUB_FRAME_LENGTH)
        renderSubFrame = allocateTensor(numBands, numRenderChannels, SUB_FRAME_LENGTH)
        linearOutputBlock = if (exportLinearOutput) allocateTensor(LINEAR_OUTPUT_BANDS, numCaptureChannels, BLOCK_SIZE) else null
        linearOutputSubFrame = if (exportLinearOutput) allocateTensor(LINEAR_OUTPUT_BANDS, numCaptureChannels, SUB_FRAME_LENGTH) else null

        blockDelayBuffer = BlockDelayBuffer(numBands, splitBandSize, config.delay.fixedCaptureDelaySamples)
    }

    fun updateEchoLeakageStatus(leakageDetected: Boolean) {
        blockProcessor.updateEchoLeakageStatus(leakageDetected)
    }

    override fun analyzeRender(render: AudioBuffer) {
        renderWriter.insert(render, renderTransferQueue)
    }

    override fun analyzeCapture(capture: AudioBuffer) {
        saturatedMicrophoneSignal = false
        for (ch in 0 until capture.numChannels) {
            if (detectSaturation(capture.channel(ch))) { saturatedMicrophoneSignal = true; break }
        }
    }

    override fun processCapture(capture: AudioBuffer, levelChange: Boolean) {
        processCaptureInternal(capture, null, levelChange)
    }

    override fun processCaptureWithLinearOutput(capture: AudioBuffer, linearOutput: AudioBuffer, levelChange: Boolean) {
        if (!exportLinearOutput) error("Linear AEC output requested but not configured")
        processCaptureInternal(capture, linearOutput, levelChange)
    }

    override fun metrics(): Metrics {
        val m = blockProcessor.getMetrics()
        val renderMin = apiCallMetrics.renderJitter().min
        val captureMin = apiCallMetrics.captureJitter().min
        return m.copy(
            renderJitterMin = if (renderMin != Int.MAX_VALUE) renderMin else 0,
            renderJitterMax = apiCallMetrics.renderJitter().max,
            captureJitterMin = if (captureMin != Int.MAX_VALUE) captureMin else 0,
            captureJitterMax = apiCallMetrics.captureJitter().max,
        )
    }

    override fun setAudioBufferDelay(delayMs: Int) { blockProcessor.setAudioBufferDelay(delayMs) }

    override fun activeProcessing(): Boolean = true

    private fun processCaptureInternal(
        capture: AudioBuffer,
        linearOutput: AudioBuffer?,
        levelChange: Boolean,
    ) {
        apiCallMetrics.reportCaptureCall()

        if (config.delay.fixedCaptureDelaySamples > 0) blockDelayBuffer.delaySignal(capture)

        emptyRenderQueue()

        val saturated = saturatedMicrophoneSignal
        val subFramesPerFrame = AudioBuffer.SPLIT_BAND_SIZE / SUB_FRAME_LENGTH
        for (subFrameIdx in 0 until subFramesPerFrame) {
            processCaptureFrameContent(capture, linearOutput, levelChange, saturated, subFrameIdx)
        }
        processRemainingCaptureFrameContent(levelChange, saturated)
    }

    private fun processCaptureFrameContent(
        capture: AudioBuffer,
        linearOutput: AudioBuffer?,
        levelChange: Boolean,
        saturated: Boolean,
        subFrameIdx: Int,
    ) {
        fillAudioBufferSubFrame(capture, subFrameIdx, captureSubFrame)
        captureBlocker.insertSubFrameAndExtractBlock(captureSubFrame, captureBlock)
        blockProcessor.processCapture(levelChange, saturated, linearOutputBlock, captureBlock)
        outputFramer.insertBlockAndExtractSubFrame(captureBlock, captureSubFrame)
        writeAudioBufferSubFrame(capture, subFrameIdx, captureSubFrame)

        if (linearOutput != null && linearOutputBlock != null && linearOutputSubFrame != null && linearOutputFramer != null) {
            linearOutputFramer.insertBlockAndExtractSubFrame(linearOutputBlock, linearOutputSubFrame)
            writeAudioBufferSubFrame(linearOutput, subFrameIdx, linearOutputSubFrame)
        }
    }

    private fun processRemainingCaptureFrameContent(levelChange: Boolean, saturated: Boolean) {
        if (!captureBlocker.isBlockAvailable()) return
        captureBlocker.extractBlock(captureBlock)
        blockProcessor.processCapture(levelChange, saturated, linearOutputBlock, captureBlock)
        outputFramer.insertBlock(captureBlock)
        if (linearOutputBlock != null && linearOutputFramer != null) {
            linearOutputFramer.insertBlock(linearOutputBlock)
        }
    }

    private fun emptyRenderQueue() {
        val subFramesPerFrame = AudioBuffer.SPLIT_BAND_SIZE / SUB_FRAME_LENGTH
        while (true) {
            val frame = renderTransferQueue.remove() ?: break
            apiCallMetrics.reportRenderCall()
            copyTensor(frame, renderQueueOutputFrame)
            for (subFrameIdx in 0 until subFramesPerFrame) {
                fillTensorSubFrame(renderQueueOutputFrame, subFrameIdx, renderSubFrame)
                renderBlocker.insertSubFrameAndExtractBlock(renderSubFrame, renderBlock)
                blockProcessor.bufferRender(renderBlock)
            }
            while (renderBlocker.isBlockAvailable()) {
                renderBlocker.extractBlock(renderBlock)
                blockProcessor.bufferRender(renderBlock)
            }
        }
    }

    companion object {
        fun createDefaultConfig(numRenderChannels: Int, numCaptureChannels: Int): EchoCanceller3Config {
            var cfg = EchoCanceller3Config()
            if (numRenderChannels > 1) {
                cfg = cfg.copy(
                    filter = cfg.filter.copy(
                        shadow = cfg.filter.shadow.copy(lengthBlocks = 11, rate = 0.95f),
                        shadowInitial = cfg.filter.shadowInitial.copy(lengthBlocks = 11, rate = 0.95f),
                    ),
                    suppressor = cfg.suppressor.copy(
                        normalTuning = cfg.suppressor.normalTuning.copy(maxDecFactorLf = 0.35f, maxIncFactor = 1.5f),
                    ),
                )
            }
            @Suppress("UNUSED_PARAMETER") numCaptureChannels
            return cfg
        }
    }
}

// ── Internal helpers ──────────────────────────────────────────────────────────

private class SwapQueue<T>(private val capacity: Int) {
    private val queue = ArrayDeque<T>()
    fun insert(value: T): Boolean {
        if (queue.size >= capacity) return false
        queue.addLast(value); return true
    }
    fun remove(): T? = if (queue.isEmpty()) null else queue.removeFirst()
}

private class RenderWriter(private val numBands: Int, numChannels: Int) {
    private val highPassFilter = HighPassFilter(16_000, numChannels)
    private val renderQueueInputFrame: Tensor3 =
        allocateTensor(numBands, numChannels, AudioBuffer.SPLIT_BAND_SIZE)

    fun insert(input: AudioBuffer, queue: SwapQueue<Tensor3>) {
        copyBufferIntoFrame(input, renderQueueInputFrame)
        highPassFilter.process(renderQueueInputFrame[0])
        queue.insert(cloneTensor(renderQueueInputFrame))
    }
}

private fun allocateTensor(bands: Int, channels: Int, length: Int): Tensor3 =
    Array(bands) { Array(channels) { FloatArray(length) } }

private fun cloneTensor(t: Tensor3): Tensor3 =
    Array(t.size) { b -> Array(t[b].size) { ch -> t[b][ch].copyOf() } }

private fun copyTensor(src: Tensor3, dst: Tensor3) {
    for (b in src.indices) for (ch in src[b].indices) src[b][ch].copyInto(dst[b][ch])
}

private fun copyBufferIntoFrame(buffer: AudioBuffer, frame: Tensor3) {
    for (band in 0 until buffer.numBands) {
        for (ch in 0 until buffer.numChannels) buffer.splitBand(ch, band).copyInto(frame[band][ch])
    }
}

private fun fillAudioBufferSubFrame(buffer: AudioBuffer, subFrameIdx: Int, storage: Tensor3) {
    val offset = subFrameIdx * SUB_FRAME_LENGTH
    for (band in storage.indices) {
        for (ch in storage[band].indices) {
            val src = buffer.splitBand(ch, band)
            src.copyInto(storage[band][ch], 0, offset, offset + SUB_FRAME_LENGTH)
        }
    }
}

private fun writeAudioBufferSubFrame(buffer: AudioBuffer, subFrameIdx: Int, storage: Tensor3) {
    val offset = subFrameIdx * SUB_FRAME_LENGTH
    for (band in storage.indices) {
        for (ch in storage[band].indices) {
            // splitBand returns a copy; write back via setSplitBand after modifying.
            val dest = buffer.splitBand(ch, band)
            storage[band][ch].copyInto(dest, offset)
            buffer.setSplitBand(ch, band, dest)
        }
    }
}

private fun fillTensorSubFrame(frame: Tensor3, subFrameIdx: Int, storage: Tensor3) {
    val offset = subFrameIdx * SUB_FRAME_LENGTH
    for (b in frame.indices) for (ch in frame[b].indices) {
        frame[b][ch].copyInto(storage[b][ch], 0, offset, offset + SUB_FRAME_LENGTH)
    }
}

private fun detectSaturation(samples: FloatArray): Boolean =
    samples.any { it >= 32700f || it <= -32700f }
