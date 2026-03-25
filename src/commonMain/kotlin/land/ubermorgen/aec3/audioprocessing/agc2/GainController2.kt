package land.ubermorgen.aec3.audioprocessing.agc2

import land.ubermorgen.aec3.audioprocessing.AudioBuffer
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.ADJACENT_SPEECH_FRAMES_THRESHOLD
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.MAX_ABS_FLOAT_S16_VALUE
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.MIN_LEVEL_DBFS
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.SATURATION_PROTECTOR_INITIAL_HEADROOM_DB
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * High-level AGC2 orchestrator.
 * Port of `audio_processing/gain_controller2.rs`.
 */

data class FixedDigitalConfig(val gainDb: Float = 0.0f)

data class AdaptiveDigitalControllerConfig(
    val enabled: Boolean = true,
    val headroomDb: Float = AdaptiveDigitalConfig().headroomDb,
    val maxGainDb: Float = AdaptiveDigitalConfig().maxGainDb,
    val initialGainDb: Float = AdaptiveDigitalConfig().initialGainDb,
    val maxGainChangeDbPerSecond: Float = AdaptiveDigitalConfig().maxGainChangeDbPerSecond,
    val maxOutputNoiseLevelDbfs: Float = AdaptiveDigitalConfig().maxOutputNoiseLevelDbfs,
) {
    internal fun asAdaptiveDigitalConfig() = AdaptiveDigitalConfig(
        maxGainDb = maxGainDb,
        headroomDb = headroomDb,
        maxGainChangeDbPerSecond = maxGainChangeDbPerSecond,
        maxOutputNoiseLevelDbfs = maxOutputNoiseLevelDbfs,
        initialGainDb = initialGainDb,
    )
}

data class InputVolumeControllerRuntimeConfig(val enabled: Boolean = true)

data class GainController2Config(
    val fixedDigital: FixedDigitalConfig = FixedDigitalConfig(),
    val adaptiveDigital: AdaptiveDigitalControllerConfig = AdaptiveDigitalControllerConfig(),
    val inputVolumeController: InputVolumeControllerRuntimeConfig = InputVolumeControllerRuntimeConfig(),
)

private data class AudioLevels(val peakDbfs: Float, val rmsDbfs: Float)

private data class SpeechLevelInfo(val isConfident: Boolean, val rmsDbfs: Float)

class GainController2(
    config: GainController2Config,
    inputVolumeControllerConfig: InputVolumeControllerConfig,
    sampleRateHz: Int,
    numChannels: Int,
    useInternalVad: Boolean,
) {
    private val fixedGainApplier: GainApplier = GainApplier(false, dbToRatio(config.fixedDigital.gainDb))
    private val noiseLevelEstimator: NoiseLevelEstimator?
    private val vad: VoiceActivityDetectorWrapper?
    private val speechLevelEstimator: SpeechLevelEstimator?
    private val inputVolumeController: InputVolumeController?
    private val saturationProtector: SaturationProtector?
    private val adaptiveDigitalController: AdaptiveDigitalGainController?
    private val limiter: Limiter = Limiter(sampleRateHz / 100)
    private var recommendedInputVolume: Int? = null

    init {
        require(validate(config))
        val adaptiveConfig = config.adaptiveDigital.asAdaptiveDigitalConfig()

        if (config.inputVolumeController.enabled || config.adaptiveDigital.enabled) {
            speechLevelEstimator = createSpeechLevelEstimator(adaptiveConfig, ADJACENT_SPEECH_FRAMES_THRESHOLD)
            vad = if (useInternalVad) VoiceActivityDetectorWrapper(sampleRateHz) else null
        } else {
            speechLevelEstimator = null
            vad = null
        }

        inputVolumeController = if (config.inputVolumeController.enabled) {
            InputVolumeController(numChannels, inputVolumeControllerConfig).also { it.initialize() }
        } else null

        if (config.adaptiveDigital.enabled) {
            noiseLevelEstimator = createNoiseFloorEstimator()
            saturationProtector = createSaturationProtector(
                SATURATION_PROTECTOR_INITIAL_HEADROOM_DB,
                ADJACENT_SPEECH_FRAMES_THRESHOLD,
            )
            adaptiveDigitalController = AdaptiveDigitalGainController(
                adaptiveConfig,
                ADJACENT_SPEECH_FRAMES_THRESHOLD,
            )
        } else {
            noiseLevelEstimator = null
            saturationProtector = null
            adaptiveDigitalController = null
        }
    }

    fun setCaptureOutputUsed(captureOutputUsed: Boolean) {
        inputVolumeController?.handleCaptureOutputUsedChange(captureOutputUsed)
    }

    fun setFixedGainDb(gainDb: Float) {
        val gainFactor = dbToRatio(gainDb)
        if (fixedGainApplier.getGainFactor() != gainFactor) {
            limiter.reset()
        }
        fixedGainApplier.setGainFactor(gainFactor)
    }

    fun analyze(appliedInputVolume: Int, audioBuffer: AudioBuffer) {
        require(appliedInputVolume in 0..255)
        recommendedInputVolume = null
        inputVolumeController?.analyzeInputAudio(appliedInputVolume, audioBuffer)
    }

    fun process(inputVolumeChanged: Boolean, audio: AudioBuffer) {
        recommendedInputVolume = null

        if (inputVolumeChanged) {
            speechLevelEstimator?.reset()
            saturationProtector?.reset()
        }

        // Build working frame (copies of current audio channels used for analysis and processing).
        val working = Array(audio.numChannels) { ch -> audio.channel(ch) }

        // VAD speech probability.
        var speechProbability = 0.0f
        if (vad != null) {
            speechProbability = vad.analyze(working)
        }

        // Audio levels from first channel.
        val audioLevels = computeAudioLevels(working[0])

        // Noise level.
        val noiseRmsDbfs: Float? = noiseLevelEstimator?.analyze(working)

        // Speech level.
        var speechLevel: SpeechLevelInfo? = null
        speechLevelEstimator?.let { s ->
            s.update(audioLevels.rmsDbfs, speechProbability)
            speechLevel = SpeechLevelInfo(
                isConfident = s.isConfident(),
                rmsDbfs = s.getLevelDbfs(),
            )
        }

        // Recommend input volume.
        inputVolumeController?.let { c ->
            val s = checkNotNull(speechLevel) { "speech level estimator must exist when IVC is enabled" }
            recommendedInputVolume = c.recommendInputVolume(
                speechProbability,
                if (s.isConfident) s.rmsDbfs else null,
            )
        }

        // Adaptive digital gain.
        adaptiveDigitalController?.let { adaptive ->
            val saturation = checkNotNull(saturationProtector)
            val s = checkNotNull(speechLevel)
            saturation.analyze(speechProbability, audioLevels.peakDbfs, s.rmsDbfs)
            val limiterEnvelopeDbfs = floatS16ToDbfs(limiter.lastAudioLevel())
            val noise = checkNotNull(noiseRmsDbfs)

            adaptive.process(
                FrameInfo(
                    speechProbability = speechProbability,
                    speechLevelDbfs = s.rmsDbfs,
                    speechLevelReliable = s.isConfident,
                    noiseRmsDbfs = noise,
                    headroomDb = saturation.headroomDb(),
                    limiterEnvelopeDbfs = limiterEnvelopeDbfs,
                ),
                working,
            )
        }

        // Fixed gain + limiter.
        fixedGainApplier.applyGain(working)
        limiter.setSamplesPerChannel(audio.numFrames)
        limiter.process(working)

        // Write processed channels back.
        for (ch in 0 until audio.numChannels) {
            audio.setChannel(ch, working[ch])
        }
    }

    fun recommendedInputVolume(): Int? = recommendedInputVolume

    companion object {
        fun validate(config: GainController2Config): Boolean =
            config.fixedDigital.gainDb >= 0.0f &&
                config.fixedDigital.gainDb < 50.0f &&
                config.adaptiveDigital.headroomDb >= 0.0f &&
                config.adaptiveDigital.maxGainDb > 0.0f &&
                config.adaptiveDigital.initialGainDb >= 0.0f &&
                config.adaptiveDigital.maxGainChangeDbPerSecond > 0.0f &&
                config.adaptiveDigital.maxOutputNoiseLevelDbfs <= 0.0f
    }
}

// ---------------------------------------------------------------------------

private fun dbToRatio(v: Float): Float = 10.0f.pow(v / 20.0f)

private fun floatS16ToDbfs(v: Float): Float {
    if (v <= 1.0f) return MIN_LEVEL_DBFS
    return 20.0f * log10(v / MAX_ABS_FLOAT_S16_VALUE)
}

private fun computeAudioLevels(firstChannel: FloatArray): AudioLevels {
    var peak = 0.0f
    var rms = 0.0f
    for (x in firstChannel) {
        val ax = abs(x)
        if (ax > peak) peak = ax
        rms += x * x
    }
    rms = sqrt(rms / firstChannel.size)
    return AudioLevels(floatS16ToDbfs(peak), floatS16ToDbfs(rms))
}
