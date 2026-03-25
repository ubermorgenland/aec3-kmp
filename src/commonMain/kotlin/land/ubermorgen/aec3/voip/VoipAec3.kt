package land.ubermorgen.aec3.voip

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.api.Metrics
import land.ubermorgen.aec3.audioprocessing.AudioBuffer
import land.ubermorgen.aec3.audioprocessing.HighPassFilter
import land.ubermorgen.aec3.audioprocessing.StreamConfig
import land.ubermorgen.aec3.audioprocessing.aec3.EchoCanceller3
import land.ubermorgen.aec3.audioprocessing.agc2.GainController2
import land.ubermorgen.aec3.audioprocessing.agc2.GainController2Config
import land.ubermorgen.aec3.audioprocessing.agc2.InputVolumeControllerConfig
import land.ubermorgen.aec3.audioprocessing.ns.NsConfig
import land.ubermorgen.aec3.audioprocessing.ns.NoiseSuppressor

/**
 * High-level VoIP pipeline wrapper for AEC3.
 * Port of `voip/mod.rs`.
 */

// ---------------------------------------------------------------------------
// Error type
// ---------------------------------------------------------------------------

sealed class VoipAec3Error(message: String) : Exception(message) {
    class UnsupportedSampleRate(val render: Int, val capture: Int) : VoipAec3Error(
        "unsupported sample rate (render=$render Hz, capture=$capture Hz); expected 16000–48000"
    )
    class InvalidChannelCount(val render: Int, val capture: Int) : VoipAec3Error(
        "channel counts must be > 0 (render=$render, capture=$capture)"
    )
    object InvalidGainController2Config : VoipAec3Error("invalid gain_controller2 configuration")
    class InvalidAppliedInputVolume(val actual: Int) : VoipAec3Error(
        "invalid applied input volume: expected [0, 255], got $actual"
    )
    class CaptureFrameSize(val expected: Int, val actual: Int) : VoipAec3Error(
        "capture frame length mismatch: expected $expected samples, got $actual"
    )
    class RenderFrameSize(val expected: Int, val actual: Int) : VoipAec3Error(
        "render frame length mismatch: expected $expected samples, got $actual"
    )
    class OutputBufferTooSmall(val required: Int, val actual: Int) : VoipAec3Error(
        "output buffer too small: need $required samples, have $actual"
    )
}

// ---------------------------------------------------------------------------
// Builder
// ---------------------------------------------------------------------------

class VoipAec3Builder(
    private val sampleRateHz: Int,
    private val renderChannels: Int,
    private val captureChannels: Int,
) {
    private var renderSampleRateHz: Int = sampleRateHz
    private var captureSampleRateHz: Int = sampleRateHz
    private var enableHighPass: Boolean = true
    private var enableNoiseSuppression: Boolean = false
    private var enableGainController2: Boolean = false
    private var noiseSuppressionConfig: NsConfig = NsConfig()
    private var gainController2Config: GainController2Config = GainController2Config()
    private var inputVolumeControllerConfig: InputVolumeControllerConfig = InputVolumeControllerConfig()
    private var config: EchoCanceller3Config? = null
    private var initialDelayMs: Int? = null

    fun withConfig(config: EchoCanceller3Config) = apply { this.config = config }
    fun enableHighPass(enable: Boolean) = apply { enableHighPass = enable }
    fun enableNoiseSuppression(enable: Boolean) = apply { enableNoiseSuppression = enable }
    fun noiseSuppressionConfig(config: NsConfig) = apply { noiseSuppressionConfig = config }
    fun enableGainController2(enable: Boolean) = apply { enableGainController2 = enable }
    fun gainController2Config(config: GainController2Config) = apply { gainController2Config = config }
    fun inputVolumeControllerConfig(config: InputVolumeControllerConfig) = apply { inputVolumeControllerConfig = config }
    fun initialDelayMs(delayMs: Int) = apply { initialDelayMs = delayMs }
    fun captureSampleRateHz(hz: Int) = apply { captureSampleRateHz = hz }
    fun renderSampleRateHz(hz: Int) = apply { renderSampleRateHz = hz }

    fun build(): Result<VoipAec3> {
        if (!validSampleRates(captureSampleRateHz, renderSampleRateHz)) {
            return Result.failure(VoipAec3Error.UnsupportedSampleRate(renderSampleRateHz, captureSampleRateHz))
        }
        if (renderChannels == 0 || captureChannels == 0) {
            return Result.failure(VoipAec3Error.InvalidChannelCount(renderChannels, captureChannels))
        }

        val internalSampleRate = computeInternalRate(captureSampleRateHz, renderSampleRateHz)

        val nsAnalyzeLinearAecOutput = enableNoiseSuppression &&
            noiseSuppressionConfig.analyzeLinearAecOutputWhenAvailable

        var chosenConfig = config ?: EchoCanceller3.createDefaultConfig(renderChannels, captureChannels)
        if (nsAnalyzeLinearAecOutput) {
            chosenConfig = chosenConfig.copy(
                filter = chosenConfig.filter.copy(exportLinearAecOutput = true)
            )
        }

        val aec3 = EchoCanceller3(chosenConfig, internalSampleRate, renderChannels, captureChannels)

        initialDelayMs?.let { aec3.setAudioBufferDelay(it) }

        val captureStreamConfig = StreamConfig(captureSampleRateHz, captureChannels, false)
        val renderStreamConfig = StreamConfig(renderSampleRateHz, renderChannels, false)
        val captureFrameSamples = captureStreamConfig.numFrames
        val renderFrameSamples = renderStreamConfig.numFrames

        val captureBuffer = AudioBuffer.fromSampleRates(
            captureSampleRateHz, captureChannels,
            internalSampleRate, captureChannels,
            captureSampleRateHz,
        )
        val renderBuffer = AudioBuffer.fromSampleRates(
            renderSampleRateHz, renderChannels,
            internalSampleRate, renderChannels,
            renderSampleRateHz,
        )

        val captureScratch = Array(captureChannels) { FloatArray(captureFrameSamples) }
        val renderScratch = Array(renderChannels) { FloatArray(renderFrameSamples) }
        val outputScratch = Array(captureChannels) { FloatArray(captureFrameSamples) }
        val hpFilter = if (enableHighPass) HighPassFilter(internalSampleRate, captureChannels) else null

        val noiseSuppressor = if (enableNoiseSuppression) {
            NoiseSuppressor(noiseSuppressionConfig, internalSampleRate, captureChannels)
        } else null

        val linearOutputBuffer = if (nsAnalyzeLinearAecOutput) {
            AudioBuffer.fromSampleRates(16_000, captureChannels, 16_000, captureChannels, 16_000)
        } else null

        val gainController2 = if (enableGainController2) {
            if (!GainController2.validate(gainController2Config)) {
                return Result.failure(VoipAec3Error.InvalidGainController2Config)
            }
            GainController2(
                gainController2Config,
                inputVolumeControllerConfig,
                internalSampleRate,
                captureChannels,
                true,
            )
        } else null

        return Result.success(
            VoipAec3(
                captureSampleRateHz = captureSampleRateHz,
                captureFrameSamples = captureFrameSamples,
                renderFrameSamples = renderFrameSamples,
                renderChannels = renderChannels,
                captureChannels = captureChannels,
                aec3 = aec3,
                captureBuffer = captureBuffer,
                renderBuffer = renderBuffer,
                captureStreamConfig = captureStreamConfig,
                renderStreamConfig = renderStreamConfig,
                captureScratch = captureScratch,
                renderScratch = renderScratch,
                outputScratch = outputScratch,
                hpFilter = hpFilter,
                noiseSuppressor = noiseSuppressor,
                linearOutputBuffer = linearOutputBuffer,
                nsAnalyzeLinearAecOutput = nsAnalyzeLinearAecOutput,
                gainController2 = gainController2,
            )
        )
    }

    companion object {
        private fun validSampleRates(capture: Int, render: Int): Boolean =
            capture in 16_000..48_000 && render in 16_000..48_000

        private fun computeInternalRate(capture: Int, render: Int): Int {
            if (capture == 44_100 || render == 44_100) return 48_000
            val min = minOf(capture, render)
            return when {
                min <= 16_000 -> 16_000
                min <= 32_000 -> 32_000
                else -> 48_000
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Main pipeline class
// ---------------------------------------------------------------------------

class VoipAec3 internal constructor(
    val captureSampleRateHz: Int,
    val captureFrameSamples: Int,
    val renderFrameSamples: Int,
    private val renderChannels: Int,
    private val captureChannels: Int,
    private val aec3: EchoCanceller3,
    private val captureBuffer: AudioBuffer,
    private val renderBuffer: AudioBuffer,
    private val captureStreamConfig: StreamConfig,
    private val renderStreamConfig: StreamConfig,
    private val captureScratch: Array<FloatArray>,
    private val renderScratch: Array<FloatArray>,
    private val outputScratch: Array<FloatArray>,
    private val hpFilter: HighPassFilter?,
    private val noiseSuppressor: NoiseSuppressor?,
    private val linearOutputBuffer: AudioBuffer?,
    private val nsAnalyzeLinearAecOutput: Boolean,
    private val gainController2: GainController2?,
) {
    private var appliedInputVolume: Int? = null
    private var appliedInputVolumeChanged: Boolean = false

    companion object {
        fun builder(sampleRateHz: Int, renderChannels: Int, captureChannels: Int) =
            VoipAec3Builder(sampleRateHz, renderChannels, captureChannels)
    }

    fun metrics(): Metrics = aec3.metrics()

    fun setAppliedInputVolume(inputVolume: Int): Result<Unit> {
        if (inputVolume !in 0..255) {
            return Result.failure(VoipAec3Error.InvalidAppliedInputVolume(inputVolume))
        }
        appliedInputVolumeChanged = appliedInputVolume != null && appliedInputVolume != inputVolume
        appliedInputVolume = inputVolume
        return Result.success(Unit)
    }

    fun recommendedInputVolume(): Int? = gainController2?.recommendedInputVolume()

    fun setFixedGainDb(gainDb: Float) { gainController2?.setFixedGainDb(gainDb) }

    fun setCaptureOutputUsed(used: Boolean) { gainController2?.setCaptureOutputUsed(used) }

    fun setAudioBufferDelay(delayMs: Int) { aec3.setAudioBufferDelay(delayMs) }

    /**
     * Feeds a render (far-end) 10 ms interleaved frame into the pipeline.
     * [renderFrame] must have exactly [renderFrameSamples] * renderChannels samples.
     */
    fun handleRenderFrame(renderFrame: FloatArray): Result<Unit> {
        val expected = renderFrameSamples * renderChannels
        if (renderFrame.size != expected) {
            return Result.failure(VoipAec3Error.RenderFrameSize(expected, renderFrame.size))
        }
        deinterleave(renderFrame, renderChannels, renderFrameSamples, renderScratch)
        renderBuffer.copyFrom(renderScratch, renderStreamConfig)
        renderBuffer.splitIntoFrequencyBands()
        aec3.analyzeRender(renderBuffer)
        renderBuffer.mergeFrequencyBands()
        return Result.success(Unit)
    }

    /**
     * Processes a capture (microphone) 10 ms interleaved frame and writes the AEC output.
     * [captureFrame] must have exactly [captureFrameSamples] * captureChannels samples.
     * [output] must have at least [captureFrameSamples] * captureChannels samples.
     */
    fun processCaptureFrame(
        captureFrame: FloatArray,
        levelChange: Boolean,
        output: FloatArray,
    ): Result<Metrics> {
        val expectedIn = captureFrameSamples * captureChannels
        if (captureFrame.size != expectedIn) {
            return Result.failure(VoipAec3Error.CaptureFrameSize(expectedIn, captureFrame.size))
        }
        if (output.size < expectedIn) {
            return Result.failure(VoipAec3Error.OutputBufferTooSmall(expectedIn, output.size))
        }

        deinterleave(captureFrame, captureChannels, captureFrameSamples, captureScratch)
        captureBuffer.copyFrom(captureScratch, captureStreamConfig)

        // GC2 analysis (before splitting).
        val appliedVol = appliedInputVolume
        if (gainController2 != null && appliedVol != null) {
            gainController2.analyze(appliedVol, captureBuffer)
        }

        // NS analysis on raw capture (when not using linear AEC output).
        if (noiseSuppressor != null && !nsAnalyzeLinearAecOutput) {
            noiseSuppressor.analyze(captureBuffer)
        }

        aec3.analyzeCapture(captureBuffer)
        captureBuffer.splitIntoFrequencyBands()

        // High-pass filter on band 0.
        if (hpFilter != null) {
            val band0 = Array(captureChannels) { ch -> captureBuffer.splitBand(ch, 0) }
            hpFilter.process(band0)
            for (ch in 0 until captureChannels) captureBuffer.setSplitBand(ch, 0, band0[ch])
        }

        // AEC processing.
        if (linearOutputBuffer != null) {
            aec3.processCaptureWithLinearOutput(captureBuffer, linearOutputBuffer, levelChange)
            if (nsAnalyzeLinearAecOutput && noiseSuppressor != null) {
                noiseSuppressor.analyze(linearOutputBuffer)
            }
        } else {
            aec3.processCapture(captureBuffer, levelChange)
        }

        // NS processing.
        noiseSuppressor?.process(captureBuffer)

        captureBuffer.mergeFrequencyBands()

        // GC2 processing (after merging).
        if (gainController2 != null) {
            gainController2.process(appliedInputVolumeChanged, captureBuffer)
            appliedInputVolumeChanged = false
        }

        captureBuffer.copyToStream(captureStreamConfig, outputScratch)
        interleave(outputScratch, captureChannels, captureFrameSamples, output)

        return Result.success(aec3.metrics())
    }

    /**
     * Convenience helper: optionally feeds a render frame, then processes the capture frame.
     */
    fun process(
        captureFrame: FloatArray,
        renderFrame: FloatArray?,
        levelChange: Boolean,
        output: FloatArray,
    ): Result<Metrics> {
        if (renderFrame != null) {
            handleRenderFrame(renderFrame).onFailure { return Result.failure(it) }
        }
        return processCaptureFrame(captureFrame, levelChange, output)
    }
}

// ---------------------------------------------------------------------------
// Interleave / de-interleave helpers
// ---------------------------------------------------------------------------

private fun deinterleave(
    interleaved: FloatArray,
    channels: Int,
    frames: Int,
    planar: Array<FloatArray>,
) {
    for (ch in 0 until channels) {
        val dst = planar[ch]
        for (f in 0 until frames) dst[f] = interleaved[f * channels + ch]
    }
}

private fun interleave(
    planar: Array<FloatArray>,
    channels: Int,
    frames: Int,
    interleaved: FloatArray,
) {
    for (f in 0 until frames) {
        val base = f * channels
        for (ch in 0 until channels) interleaved[base + ch] = planar[ch][f]
    }
}
