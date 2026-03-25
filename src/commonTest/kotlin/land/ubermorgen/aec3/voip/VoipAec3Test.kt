package land.ubermorgen.aec3.voip

import land.ubermorgen.aec3.audioprocessing.agc2.AdaptiveDigitalControllerConfig
import land.ubermorgen.aec3.audioprocessing.agc2.FixedDigitalConfig
import land.ubermorgen.aec3.audioprocessing.agc2.GainController2Config
import land.ubermorgen.aec3.audioprocessing.agc2.InputVolumeControllerConfig
import land.ubermorgen.aec3.audioprocessing.agc2.InputVolumeControllerRuntimeConfig
import land.ubermorgen.aec3.audioprocessing.ns.NsConfig
import land.ubermorgen.aec3.audioprocessing.ns.SuppressionLevel
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of `tests/voip.rs`.
 */
class VoipAec3Test {

    @Test
    fun voipWrapperProcessesFrame() {
        val sampleRateHz = 16_000
        val channels = 1
        val pipeline = VoipAec3.builder(sampleRateHz, channels, channels)
            .initialDelayMs(0)
            .build()
            .getOrThrow()

        val captureFrameSamples = pipeline.captureFrameSamples
        val renderFrameSamples = pipeline.renderFrameSamples
        val captureFrameLen = captureFrameSamples * channels
        val renderFrameLen = renderFrameSamples * channels

        val render = FloatArray(renderFrameLen) { i -> sin(i / 40.0f) * 0.8f }
        val capture = FloatArray(captureFrameLen) { i ->
            cos(i / 20.0f) * 0.2f + render[i] * 0.5f
        }
        val output = FloatArray(captureFrameLen)

        val metrics = pipeline.process(capture, render, false, output).getOrThrow()

        assertTrue(
            !capture.contentEquals(output),
            "AEC output should differ from raw capture"
        )
        assertTrue(metrics.delayMs >= 0)
    }

    @Test
    fun voipWrapperValidatesFrameSizes() {
        val sampleRateHz = 32_000
        val channels = 2
        val pipeline = VoipAec3.builder(sampleRateHz, channels, channels)
            .build()
            .getOrThrow()

        val captureFrameSamples = pipeline.captureFrameSamples
        val renderFrameSamples = pipeline.renderFrameSamples
        val captureFrameLen = captureFrameSamples * channels
        val renderFrameLen = renderFrameSamples * channels

        val capture = FloatArray(captureFrameLen - 1)
        val render = FloatArray(renderFrameLen)
        val output = FloatArray(captureFrameLen)

        val err = pipeline.process(capture, render, false, output).exceptionOrNull()
        assertIs<VoipAec3Error.CaptureFrameSize>(err)
    }

    @Test
    fun voipWrapperSupportsVariousSampleRates() {
        val rates = intArrayOf(16_000, 32_000, 44_100, 48_000)

        for (rate in rates) {
            val channels = 1
            val pipeline = VoipAec3.builder(rate, channels, channels)
                .build()
                .getOrElse { throw AssertionError("failed to build pipeline for rate $rate", it) }

            val captureFrameSamples = pipeline.captureFrameSamples
            val renderFrameSamples = pipeline.renderFrameSamples

            val expectedSamples = rate / 100
            assertEquals(expectedSamples, captureFrameSamples, "incorrect capture frame size for rate $rate")
            assertEquals(expectedSamples, renderFrameSamples, "incorrect render frame size for rate $rate")

            val capture = FloatArray(captureFrameSamples * channels)
            val render = FloatArray(renderFrameSamples * channels)
            val output = FloatArray(captureFrameSamples * channels)

            pipeline.process(capture, render, false, output)
                .getOrElse { throw AssertionError("processing failed for rate $rate", it) }
        }
    }

    @Test
    fun voipWrapperSupportsMixedSampleRates() {
        val captureRate = 48_000
        val renderRate = 16_000
        val channels = 1

        val pipeline = VoipAec3.builder(captureRate, channels, channels)
            .renderSampleRateHz(renderRate)
            .build()
            .getOrThrow()

        assertEquals(480, pipeline.captureFrameSamples)
        assertEquals(160, pipeline.renderFrameSamples)

        val capture = FloatArray(pipeline.captureFrameSamples * channels)
        val render = FloatArray(pipeline.renderFrameSamples * channels)
        val output = FloatArray(pipeline.captureFrameSamples * channels)

        pipeline.process(capture, render, false, output).getOrThrow()
    }

    @Test
    fun voipWrapperSupportsNoiseSuppressionToggleAndConfig() {
        val sampleRateHz = 16_000
        val channels = 1
        val nsConfig = NsConfig(
            targetLevel = SuppressionLevel.K18dB,
            analyzeLinearAecOutputWhenAvailable = false,
        )

        val pipeline = VoipAec3.builder(sampleRateHz, channels, channels)
            .enableNoiseSuppression(true)
            .noiseSuppressionConfig(nsConfig)
            .build()
            .getOrThrow()

        val capture = FloatArray(pipeline.captureFrameSamples * channels)
        val render = FloatArray(pipeline.renderFrameSamples * channels)
        val output = FloatArray(pipeline.captureFrameSamples * channels)

        pipeline.process(capture, render, false, output).getOrThrow()
    }

    @Test
    fun voipWrapperSupportsNsAnalysisOnLinearAecOutputWhenAvailable() {
        val sampleRateHz = 48_000
        val channels = 1
        val nsConfig = NsConfig(
            targetLevel = SuppressionLevel.K12dB,
            analyzeLinearAecOutputWhenAvailable = true,
        )

        val pipeline = VoipAec3.builder(sampleRateHz, channels, channels)
            .enableNoiseSuppression(true)
            .noiseSuppressionConfig(nsConfig)
            .build()
            .getOrThrow()

        val captureFrameSamples = pipeline.captureFrameSamples
        val renderFrameSamples = pipeline.renderFrameSamples
        val capture = FloatArray(captureFrameSamples * channels) { i ->
            sin(i / 50.0f * 1.7f) * 1200.0f
        }
        val render = FloatArray(renderFrameSamples * channels) { i ->
            cos(i / 50.0f * 1.1f) * 700.0f
        }
        val output = FloatArray(captureFrameSamples * channels)

        pipeline.process(capture, render, false, output).getOrThrow()
    }

    @Test
    fun voipWrapperSupportsGainController2ToggleAndConfig() {
        val sampleRateHz = 16_000
        val channels = 1
        val gc2Config = GainController2Config(
            fixedDigital = FixedDigitalConfig(gainDb = 6.0f),
        )

        val pipeline = VoipAec3.builder(sampleRateHz, channels, channels)
            .enableGainController2(true)
            .gainController2Config(gc2Config)
            .inputVolumeControllerConfig(InputVolumeControllerConfig())
            .build()
            .getOrThrow()

        val captureFrameSamples = pipeline.captureFrameSamples
        val renderFrameSamples = pipeline.renderFrameSamples
        val capture = FloatArray(captureFrameSamples * channels) { 1000.0f }
        val render = FloatArray(renderFrameSamples * channels)
        val output = FloatArray(captureFrameSamples * channels)

        pipeline.process(capture, render, false, output).getOrThrow()
    }

    @Test
    fun voipWrapperValidatesAppliedInputVolumeForGainController2() {
        val sampleRateHz = 16_000
        val channels = 1

        val pipeline = VoipAec3.builder(sampleRateHz, channels, channels)
            .enableGainController2(true)
            .build()
            .getOrThrow()

        val err = pipeline.setAppliedInputVolume(300).exceptionOrNull()
        assertIs<VoipAec3Error.InvalidAppliedInputVolume>(err)
        assertEquals(300, (err as VoipAec3Error.InvalidAppliedInputVolume).actual)
    }

    @Test
    fun voipWrapperFixedGainControlChangesOutputLevel() {
        val sampleRateHz = 16_000
        val channels = 1

        val disabledAdaptive = GainController2Config(
            fixedDigital = FixedDigitalConfig(gainDb = 0.0f),
            adaptiveDigital = AdaptiveDigitalControllerConfig(enabled = false),
            inputVolumeController = InputVolumeControllerRuntimeConfig(enabled = false),
        )

        val pipelineNoGain = VoipAec3.builder(sampleRateHz, channels, channels)
            .enableGainController2(true)
            .gainController2Config(disabledAdaptive)
            .build()
            .getOrThrow()

        val pipelineWithGain = VoipAec3.builder(sampleRateHz, channels, channels)
            .enableGainController2(true)
            .gainController2Config(disabledAdaptive)
            .build()
            .getOrThrow()
        pipelineWithGain.setFixedGainDb(20.0f)

        val captureFrameSamples = pipelineNoGain.captureFrameSamples
        val capture = FloatArray(captureFrameSamples * channels) { 0.01f }
        val outNoGain = FloatArray(captureFrameSamples * channels)
        val outWithGain = FloatArray(captureFrameSamples * channels)

        repeat(5) {
            pipelineNoGain.process(capture, null, false, outNoGain).getOrThrow()
            pipelineWithGain.process(capture, null, false, outWithGain).getOrThrow()
        }

        val noGainAvg = outNoGain.map { abs(it) }.average().toFloat()
        val withGainAvg = outWithGain.map { abs(it) }.average().toFloat()

        assertTrue(withGainAvg > noGainAvg, "expected fixed gain to increase output amplitude")
    }

    @Test
    fun voipWrapperReportsRecommendedInputVolumeWithGainController2() {
        val sampleRateHz = 16_000
        val channels = 1
        val gc2Config = GainController2Config(
            adaptiveDigital = AdaptiveDigitalControllerConfig(enabled = true),
            inputVolumeController = InputVolumeControllerRuntimeConfig(enabled = true),
        )

        val pipeline = VoipAec3.builder(sampleRateHz, channels, channels)
            .enableGainController2(true)
            .gainController2Config(gc2Config)
            .build()
            .getOrThrow()

        val captureFrameSamples = pipeline.captureFrameSamples
        val capture = FloatArray(captureFrameSamples * channels) { 3000.0f }
        val output = FloatArray(captureFrameSamples * channels)

        pipeline.setAppliedInputVolume(128).getOrThrow()

        repeat(10) {
            pipeline.process(capture, null, false, output).getOrThrow()
            if (pipeline.recommendedInputVolume() != null) return@repeat
        }

        assertNotNull(
            pipeline.recommendedInputVolume(),
            "expected gain controller2 to provide a recommended input volume"
        )
    }

    @Test
    fun voipWrapperDoesNotRecommendInputVolumeWithoutAppliedInputVolume() {
        val sampleRateHz = 16_000
        val channels = 1
        val gc2Config = GainController2Config(
            adaptiveDigital = AdaptiveDigitalControllerConfig(enabled = true),
            inputVolumeController = InputVolumeControllerRuntimeConfig(enabled = true),
        )

        val pipeline = VoipAec3.builder(sampleRateHz, channels, channels)
            .enableGainController2(true)
            .gainController2Config(gc2Config)
            .build()
            .getOrThrow()

        val captureFrameSamples = pipeline.captureFrameSamples
        val capture = FloatArray(captureFrameSamples * channels) { 3000.0f }
        val output = FloatArray(captureFrameSamples * channels)

        repeat(10) {
            pipeline.process(capture, null, false, output).getOrThrow()
        }

        assertNull(
            pipeline.recommendedInputVolume(),
            "recommended input volume should remain null when applied input volume was never provided"
        )
    }

    @Test
    fun voipWrapperSupportsNoiseSuppressionWithGainController2() {
        val sampleRateHz = 16_000
        val channels = 1

        val pipeline = VoipAec3.builder(sampleRateHz, channels, channels)
            .enableNoiseSuppression(true)
            .noiseSuppressionConfig(NsConfig())
            .enableGainController2(true)
            .build()
            .getOrThrow()

        val captureFrameSamples = pipeline.captureFrameSamples
        val renderFrameSamples = pipeline.renderFrameSamples
        val capture = FloatArray(captureFrameSamples * channels) { 500.0f }
        val render = FloatArray(renderFrameSamples * channels) { 100.0f }
        val output = FloatArray(captureFrameSamples * channels)

        pipeline.process(capture, render, false, output).getOrThrow()
    }
}
