package land.ubermorgen.aec3.audioprocessing.agc2

import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.ADJACENT_SPEECH_FRAMES_THRESHOLD
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.FRAME_DURATION_MS
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.LIMITER_THRESHOLD_FOR_AGC_GAIN_DBFS
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.VAD_CONFIDENCE_THRESHOLD
import kotlin.math.pow

/**
 * Per-frame information passed into the adaptive digital gain controller.
 */
internal data class FrameInfo(
    val speechProbability: Float,
    val speechLevelDbfs: Float,
    val speechLevelReliable: Boolean,
    val noiseRmsDbfs: Float,
    val headroomDb: Float,
    val limiterEnvelopeDbfs: Float,
)

/**
 * Adaptive digital gain controller mirrored from WebRTC AGC2.
 * Port of `agc2/adaptive_digital_gain_controller.rs`.
 */
internal class AdaptiveDigitalGainController(
    private val config: AdaptiveDigitalConfig,
    private val adjacentSpeechFramesThreshold: Int,
) {
    companion object {
        private fun dbToRatio(v: Float): Float = 10.0f.pow(v / 20.0f)
    }

    private val gainApplier = GainApplier(false, dbToRatio(config.initialGainDb))
    private val maxGainChangeDbPer10ms: Float =
        config.maxGainChangeDbPerSecond * FRAME_DURATION_MS.toFloat() / 1000.0f
    private var callsSinceLastGainLog: Int = 0
    private var framesToGainIncreaseAllowed: Int = adjacentSpeechFramesThreshold
    private var lastGainDb: Float = config.initialGainDb

    init {
        check(maxGainChangeDbPer10ms > 0.0f)
        check(adjacentSpeechFramesThreshold >= 1)
        check(config.maxOutputNoiseLevelDbfs in -90.0f..0.0f)
    }

    fun process(info: FrameInfo, frame: Array<FloatArray>) {
        check(info.speechLevelDbfs >= -150.0f)
        require(frame.isNotEmpty())
        val samplesPerChannel = frame[0].size
        require(samplesPerChannel in setOf(80, 160, 320, 480))
        for (ch in frame) require(ch.size == samplesPerChannel)

        check(info.headroomDb > 0.0f)
        val inputLevelDbfs = info.speechLevelDbfs + info.headroomDb

        val targetGainDb = limitGainByLowConfidence(
            limitGainByNoise(
                computeGainDb(inputLevelDbfs, config),
                info.noiseRmsDbfs,
                config.maxOutputNoiseLevelDbfs,
            ),
            lastGainDb,
            info.limiterEnvelopeDbfs,
            info.speechLevelReliable,
        )

        // Forbid increasing gain until enough adjacent speech frames are observed.
        var firstConfidentSpeechFrame = false
        if (info.speechProbability < VAD_CONFIDENCE_THRESHOLD) {
            framesToGainIncreaseAllowed = adjacentSpeechFramesThreshold
        } else if (framesToGainIncreaseAllowed > 0) {
            framesToGainIncreaseAllowed--
            firstConfidentSpeechFrame = framesToGainIncreaseAllowed == 0
        }

        val gainIncreaseAllowed = framesToGainIncreaseAllowed == 0

        var maxGainIncreaseDb = maxGainChangeDbPer10ms
        if (firstConfidentSpeechFrame) {
            maxGainIncreaseDb *= adjacentSpeechFramesThreshold.toFloat()
        }

        val gainChangeThisFrameDb = computeGainChangeThisFrameDb(
            targetGainDb,
            lastGainDb,
            gainIncreaseAllowed,
            maxGainChangeDbPer10ms,
            maxGainIncreaseDb,
        )

        if (gainChangeThisFrameDb != 0.0f) {
            gainApplier.setGainFactor(dbToRatio(lastGainDb + gainChangeThisFrameDb))
        }
        gainApplier.applyGain(frame)

        lastGainDb += gainChangeThisFrameDb

        callsSinceLastGainLog++
        if (callsSinceLastGainLog == 1000) callsSinceLastGainLog = 0
    }

    private fun computeGainDb(inputLevelDbfs: Float, cfg: AdaptiveDigitalConfig): Float {
        if (inputLevelDbfs < -(cfg.headroomDb + cfg.maxGainDb)) return cfg.maxGainDb
        if (inputLevelDbfs < -cfg.headroomDb) return -cfg.headroomDb - inputLevelDbfs
        return 0.0f
    }

    private fun limitGainByNoise(
        targetGainDb: Float,
        inputNoiseLevelDbfs: Float,
        maxOutputNoiseLevelDbfs: Float,
    ): Float {
        val maxAllowedGainDb = maxOutputNoiseLevelDbfs - inputNoiseLevelDbfs
        return targetGainDb.coerceAtMost(maxAllowedGainDb.coerceAtLeast(0.0f))
    }

    private fun limitGainByLowConfidence(
        targetGainDb: Float,
        lastGainDb: Float,
        limiterAudioLevelDbfs: Float,
        estimateIsConfident: Boolean,
    ): Float {
        if (estimateIsConfident || limiterAudioLevelDbfs <= LIMITER_THRESHOLD_FOR_AGC_GAIN_DBFS) {
            return targetGainDb
        }
        val limiterLevelDbfsBeforeGain = limiterAudioLevelDbfs - lastGainDb
        val newTargetGainDb = (LIMITER_THRESHOLD_FOR_AGC_GAIN_DBFS - limiterLevelDbfsBeforeGain).coerceAtLeast(0.0f)
        return newTargetGainDb.coerceAtMost(targetGainDb)
    }

    private fun computeGainChangeThisFrameDb(
        targetGainDb: Float,
        lastGainDb: Float,
        gainIncreaseAllowed: Boolean,
        maxGainDecreaseDb: Float,
        maxGainIncreaseDb: Float,
    ): Float {
        check(maxGainDecreaseDb > 0.0f)
        check(maxGainIncreaseDb > 0.0f)
        var targetDiff = targetGainDb - lastGainDb
        if (!gainIncreaseAllowed) targetDiff = targetDiff.coerceAtMost(0.0f)
        return targetDiff.coerceIn(-maxGainDecreaseDb, maxGainIncreaseDb)
    }
}
