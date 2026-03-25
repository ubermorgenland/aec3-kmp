package land.ubermorgen.aec3.audioprocessing.agc2

import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.FRAME_DURATION_MS
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.LEVEL_ESTIMATOR_LEAK_FACTOR
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.LEVEL_ESTIMATOR_TIME_TO_CONFIDENCE_MS
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.SATURATION_PROTECTOR_INITIAL_HEADROOM_DB
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.VAD_CONFIDENCE_THRESHOLD

/**
 * Speech level estimator interface and implementation.
 * Port of `agc2/speech_level_estimator.rs`.
 */
internal interface SpeechLevelEstimator {
    fun update(rmsDbfs: Float, speechProbability: Float)
    fun getLevelDbfs(): Float
    fun isConfident(): Boolean
    fun reset()
}

private data class Ratio(var numerator: Float, var denominator: Float) {
    fun getRatio(): Float {
        check(denominator != 0.0f)
        return numerator / denominator
    }
}

private data class LevelEstimatorState(
    var timeToConfidenceMs: Int,
    var levelDbfs: Ratio,
)

private fun clampLevelEstimateDbfs(v: Float): Float = v.coerceIn(-90.0f, 30.0f)

private fun getInitialSpeechLevelEstimateDbfs(config: AdaptiveDigitalConfig): Float =
    clampLevelEstimateDbfs(
        -SATURATION_PROTECTOR_INITIAL_HEADROOM_DB - config.initialGainDb - config.headroomDb,
    )

internal class SpeechLevelEstimatorImpl(
    config: AdaptiveDigitalConfig,
    private val adjacentSpeechFramesThreshold: Int,
) : SpeechLevelEstimator {

    private val initialSpeechLevelDbfs: Float = getInitialSpeechLevelEstimateDbfs(config)
    private var preliminaryState = LevelEstimatorState(0, Ratio(0.0f, 1.0f))
    private var reliableState = LevelEstimatorState(0, Ratio(0.0f, 1.0f))
    private var _levelDbfs: Float = initialSpeechLevelDbfs
    private var _isConfident: Boolean = false
    private var numAdjacentSpeechFrames: Int = 0

    init {
        require(adjacentSpeechFramesThreshold >= 1)
        reset()
    }

    private fun updateIsConfident() {
        if (adjacentSpeechFramesThreshold == 1) {
            _isConfident = preliminaryState.timeToConfidenceMs == 0
            return
        }
        check(
            reliableState.timeToConfidenceMs != 0 ||
                preliminaryState.timeToConfidenceMs == 0
        )
        _isConfident = reliableState.timeToConfidenceMs == 0 ||
            (numAdjacentSpeechFrames >= adjacentSpeechFramesThreshold &&
                preliminaryState.timeToConfidenceMs == 0)
    }

    private fun resetLevelEstimatorState(state: LevelEstimatorState) {
        state.timeToConfidenceMs = LEVEL_ESTIMATOR_TIME_TO_CONFIDENCE_MS.toInt()
        state.levelDbfs.numerator = initialSpeechLevelDbfs
        state.levelDbfs.denominator = 1.0f
    }

    override fun update(rmsDbfs: Float, speechProbability: Float) {
        check(rmsDbfs > -150.0f)
        check(rmsDbfs < 50.0f)
        check(speechProbability in 0.0f..1.0f)

        if (speechProbability < VAD_CONFIDENCE_THRESHOLD) {
            // Not a speech frame.
            if (adjacentSpeechFramesThreshold > 1) {
                if (numAdjacentSpeechFrames >= adjacentSpeechFramesThreshold) {
                    // First non-speech frame after long enough speech sequence.
                    reliableState = preliminaryState.copy(
                        levelDbfs = preliminaryState.levelDbfs.copy(),
                    )
                } else if (numAdjacentSpeechFrames > 0) {
                    // First non-speech frame after too short sequence.
                    preliminaryState = reliableState.copy(
                        levelDbfs = reliableState.levelDbfs.copy(),
                    )
                }
            }
            numAdjacentSpeechFrames = 0
        } else {
            // Speech frame observed.
            numAdjacentSpeechFrames++

            check(preliminaryState.timeToConfidenceMs >= 0)
            val bufferIsFull = preliminaryState.timeToConfidenceMs == 0
            if (!bufferIsFull) {
                preliminaryState.timeToConfidenceMs -= FRAME_DURATION_MS
                if (preliminaryState.timeToConfidenceMs < 0) {
                    preliminaryState.timeToConfidenceMs = 0
                }
            }

            check(speechProbability > 0.0f)
            val leakFactor = if (bufferIsFull) LEVEL_ESTIMATOR_LEAK_FACTOR else 1.0f
            preliminaryState.levelDbfs.numerator =
                preliminaryState.levelDbfs.numerator * leakFactor + rmsDbfs * speechProbability
            preliminaryState.levelDbfs.denominator =
                preliminaryState.levelDbfs.denominator * leakFactor + speechProbability

            val levelDbfs = preliminaryState.levelDbfs.getRatio()
            if (numAdjacentSpeechFrames >= adjacentSpeechFramesThreshold) {
                _levelDbfs = clampLevelEstimateDbfs(levelDbfs)
            }
        }
        updateIsConfident()
    }

    override fun getLevelDbfs(): Float = _levelDbfs

    override fun isConfident(): Boolean = _isConfident

    override fun reset() {
        resetLevelEstimatorState(preliminaryState)
        resetLevelEstimatorState(reliableState)
        _levelDbfs = initialSpeechLevelDbfs
        numAdjacentSpeechFrames = 0
    }
}

internal fun createSpeechLevelEstimator(
    config: AdaptiveDigitalConfig,
    adjacentSpeechFramesThreshold: Int,
): SpeechLevelEstimator = SpeechLevelEstimatorImpl(config, adjacentSpeechFramesThreshold)
