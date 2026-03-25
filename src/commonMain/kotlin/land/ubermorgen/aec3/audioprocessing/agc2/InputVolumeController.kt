package land.ubermorgen.aec3.audioprocessing.agc2

import land.ubermorgen.aec3.audioprocessing.AudioBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Input volume controller mirrored from WebRTC AGC2.
 * Port of `agc2/input_volume_controller.rs`.
 */

private const val VOLUME_QUANTIZATION_SLACK = 25
private const val MAX_INPUT_VOLUME = 255
private const val MAX_ABS_RMS_ERROR_DBFS = 15

data class InputVolumeControllerConfig(
    val minInputVolume: Int = 20,
    val clippedLevelMin: Int = 70,
    val clippedLevelStep: Int = 15,
    val clippedRatioThreshold: Float = 0.1f,
    val clippedWaitFrames: Int = 300,
    val enableClippingPredictor: Boolean = true,
    val targetRangeMaxDbfs: Int = -30,
    val targetRangeExperimentalMaxDbfs: Int = -12,
    val targetRangeMinDbfs: Int = -50,
    val updateInputVolumeWaitFrames: Int = 100,
    val speechProbabilityThreshold: Float = 0.7f,
    val speechRatioThreshold: Float = 0.6f,
)

private val GAIN_MAP: IntArray = intArrayOf(
    -56, -54, -52, -50, -48, -47, -45, -43, -42, -40, -38, -37, -35, -34, -33, -31, -30, -29,
    -27, -26, -25, -24, -23, -22, -20, -19, -18, -17, -16, -15, -14, -14, -13, -12, -11, -10,
    -9, -8, -8, -7, -6, -5, -5, -4, -3, -2, -2, -1, 0, 0, 1, 1, 2, 3, 3, 4, 4, 5, 5, 6, 6,
    7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13, 13, 14, 14, 15, 15, 15, 16, 16, 17, 17,
    17, 18, 18, 18, 19, 19, 19, 20, 20, 21, 21, 21, 22, 22, 22, 23, 23, 23, 24, 24, 24, 24, 25,
    25, 25, 26, 26, 26, 27, 27, 27, 28, 28, 28, 28, 29, 29, 29, 30, 30, 30, 30, 31, 31, 31, 32,
    32, 32, 32, 33, 33, 33, 33, 34, 34, 34, 35, 35, 35, 35, 36, 36, 36, 36, 37, 37, 37, 38, 38,
    38, 38, 39, 39, 39, 39, 40, 40, 40, 40, 41, 41, 41, 41, 42, 42, 42, 42, 43, 43, 43, 44, 44,
    44, 44, 45, 45, 45, 45, 46, 46, 46, 46, 47, 47, 47, 47, 48, 48, 48, 48, 49, 49, 49, 49, 50,
    50, 50, 50, 51, 51, 51, 51, 52, 52, 52, 52, 53, 53, 53, 53, 54, 54, 54, 54, 55, 55, 55, 55,
    56, 56, 56, 56, 57, 57, 57, 57, 58, 58, 58, 58, 59, 59, 59, 59, 60, 60, 60, 60, 61, 61, 61,
    61, 62, 62, 62, 62, 63, 63, 63, 63, 64,
)

private fun computeVolumeUpdate(gainErrorDb: Int, inputVolume: Int, minInputVolume: Int): Int {
    check(inputVolume in 0..MAX_INPUT_VOLUME)
    if (gainErrorDb == 0) return inputVolume
    var newVolume = inputVolume
    if (gainErrorDb > 0) {
        while (GAIN_MAP[newVolume] - GAIN_MAP[inputVolume] < gainErrorDb && newVolume < MAX_INPUT_VOLUME) {
            newVolume++
        }
    } else {
        while (GAIN_MAP[newVolume] - GAIN_MAP[inputVolume] > gainErrorDb && newVolume > minInputVolume) {
            newVolume--
        }
    }
    return newVolume
}

private fun computeClippedRatio(audioBuffer: AudioBuffer): Float {
    val samplesPerChannel = audioBuffer.numFrames
    check(samplesPerChannel > 0)
    var numClipped = 0
    for (ch in 0 until audioBuffer.numChannels) {
        val channel = audioBuffer.channel(ch)
        var numClippedInCh = 0
        for (sample in channel) {
            if (sample >= 32767.0f || sample <= -32768.0f) numClippedInCh++
        }
        if (numClippedInCh > numClipped) numClipped = numClippedInCh
    }
    return numClipped.toFloat() / samplesPerChannel.toFloat()
}

private fun getSpeechLevelRmsErrorDb(
    speechLevelDbfs: Float,
    targetRangeMinDbfs: Int,
    targetRangeMaxDbfs: Int,
): Int {
    val level = speechLevelDbfs.coerceIn(-90.0f, 30.0f)
    return when {
        level > targetRangeMaxDbfs.toFloat() ->
            (targetRangeMaxDbfs.toFloat() - level).roundToInt()
        level < targetRangeMinDbfs.toFloat() ->
            (targetRangeMinDbfs.toFloat() - level).roundToInt()
        else -> 0
    }
}

internal class MonoInputVolumeController(
    private val minInputVolumeAfterClipping: Int,
    private val minInputVolume: Int,
    updateInputVolumeWaitFrames: Int,
    private val speechProbabilityThreshold: Float,
    private val speechRatioThreshold: Float,
) {
    init {
        check(minInputVolume in 0..255)
        check(minInputVolumeAfterClipping in 0..255)
        check(speechProbabilityThreshold in 0.0f..1.0f)
        check(speechRatioThreshold in 0.0f..1.0f)
    }

    private var maxInputVolume: Int = MAX_INPUT_VOLUME
    private var lastRecommendedInputVolume: Int = 0
    private var captureOutputUsed: Boolean = true
    private var checkVolumeOnNextProcess: Boolean = true
    private var startup: Boolean = true
    private var recommendedInputVolume: Int = 0
    private val updateInputVolumeWaitFrames: Int = max(updateInputVolumeWaitFrames, 1)
    private var framesSinceUpdateInputVolume: Int = 0
    private var speechFramesSinceUpdateInputVolume: Int = 0
    private var isFirstFrame: Boolean = true

    fun initialize() {
        maxInputVolume = MAX_INPUT_VOLUME
        captureOutputUsed = true
        checkVolumeOnNextProcess = true
        framesSinceUpdateInputVolume = 0
        speechFramesSinceUpdateInputVolume = 0
        isFirstFrame = true
    }

    fun handleCaptureOutputUsedChange(captureOutputUsed: Boolean) {
        if (this.captureOutputUsed == captureOutputUsed) return
        this.captureOutputUsed = captureOutputUsed
        if (captureOutputUsed) checkVolumeOnNextProcess = true
    }

    fun setStreamAnalogLevel(inputVolume: Int) {
        recommendedInputVolume = inputVolume
    }

    fun handleClipping(clippedLevelStep: Int) {
        check(clippedLevelStep > 0)
        setMaxLevel(max(minInputVolumeAfterClipping, maxInputVolume - clippedLevelStep))

        if (lastRecommendedInputVolume > minInputVolumeAfterClipping) {
            setInputVolume(max(minInputVolumeAfterClipping, lastRecommendedInputVolume - clippedLevelStep))
            framesSinceUpdateInputVolume = 0
            speechFramesSinceUpdateInputVolume = 0
            isFirstFrame = false
        }
    }

    fun process(rmsErrorDb: Int?, speechProbability: Float) {
        if (checkVolumeOnNextProcess) {
            checkVolumeOnNextProcess = false
            checkVolumeAndReset()
        }

        if (speechProbability >= speechProbabilityThreshold) {
            speechFramesSinceUpdateInputVolume++
        }

        framesSinceUpdateInputVolume++
        if (framesSinceUpdateInputVolume >= updateInputVolumeWaitFrames) {
            val speechRatio = speechFramesSinceUpdateInputVolume.toFloat() /
                updateInputVolumeWaitFrames.toFloat()

            framesSinceUpdateInputVolume = 0
            speechFramesSinceUpdateInputVolume = 0

            if (!isFirstFrame && speechRatio >= speechRatioThreshold) {
                if (rmsErrorDb != null) updateInputVolume(rmsErrorDb)
            }
        }

        isFirstFrame = false
    }

    fun recommendedAnalogLevel(): Int = recommendedInputVolume

    fun minInputVolumeAfterClipping(): Int = minInputVolumeAfterClipping

    private fun setInputVolume(newVolumeIn: Int) {
        var newVolume = newVolumeIn
        val appliedInputVolume = recommendedInputVolume
        if (appliedInputVolume == 0) return
        if (appliedInputVolume !in 0..MAX_INPUT_VOLUME) return

        if (appliedInputVolume > lastRecommendedInputVolume + VOLUME_QUANTIZATION_SLACK ||
            appliedInputVolume < lastRecommendedInputVolume - VOLUME_QUANTIZATION_SLACK
        ) {
            lastRecommendedInputVolume = appliedInputVolume
            if (lastRecommendedInputVolume > maxInputVolume) {
                setMaxLevel(lastRecommendedInputVolume)
            }
            framesSinceUpdateInputVolume = 0
            speechFramesSinceUpdateInputVolume = 0
            isFirstFrame = false
            return
        }

        newVolume = min(newVolume, maxInputVolume)
        if (newVolume == lastRecommendedInputVolume) return

        recommendedInputVolume = newVolume
        lastRecommendedInputVolume = newVolume
    }

    private fun setMaxLevel(level: Int) {
        check(level >= minInputVolumeAfterClipping)
        maxInputVolume = level
    }

    private fun checkVolumeAndReset(): Int {
        var inputVolume = recommendedInputVolume
        if (inputVolume == 0 && !startup) return 0
        if (inputVolume !in 0..MAX_INPUT_VOLUME) return -1

        if (inputVolume < minInputVolume) {
            inputVolume = minInputVolume
            recommendedInputVolume = inputVolume
        }

        lastRecommendedInputVolume = inputVolume
        startup = false
        framesSinceUpdateInputVolume = 0
        speechFramesSinceUpdateInputVolume = 0
        isFirstFrame = true
        return 0
    }

    private fun updateInputVolume(rmsErrorDb: Int) {
        val clamped = rmsErrorDb.coerceIn(-MAX_ABS_RMS_ERROR_DBFS, MAX_ABS_RMS_ERROR_DBFS)
        if (clamped == 0) return
        setInputVolume(computeVolumeUpdate(clamped, lastRecommendedInputVolume, minInputVolume))
    }
}

internal class InputVolumeController(
    private val numCaptureChannels: Int,
    config: InputVolumeControllerConfig,
) {
    private val minInputVolume: Int = config.minInputVolume
    private var recommendedInputVolume: Int = 0
    private var appliedInputVolume: Int? = null
    private var captureOutputUsed: Boolean = true
    private val clippedLevelStep: Int = config.clippedLevelStep
    private val clippedRatioThreshold: Float = config.clippedRatioThreshold
    private val clippedWaitFrames: Int = config.clippedWaitFrames
    private val clippingPredictor: ClippingPredictor? = createClippingPredictor(
        numCaptureChannels,
        ClippingPredictorConfig(
            enabled = config.enableClippingPredictor,
            mode = ClippingPredictorMode.AdaptiveStepClippingPeakPrediction,
            windowLength = 5,
            referenceWindowLength = 5,
            referenceWindowDelay = 5,
            clippingThreshold = -1.0f,
            crestFactorMargin = 3.0f,
        ),
    )
    private val useClippingPredictorStep: Boolean = clippingPredictor != null
    private var framesSinceClipped: Int = config.clippedWaitFrames
    private val targetRangeMaxDbfs: Int = config.targetRangeMaxDbfs
    private val targetRangeMinDbfs: Int = config.targetRangeMinDbfs
    private val channelControllers: List<MonoInputVolumeController> = List(numCaptureChannels) {
        MonoInputVolumeController(
            config.clippedLevelMin,
            config.minInputVolume,
            config.updateInputVolumeWaitFrames,
            config.speechProbabilityThreshold,
            config.speechRatioThreshold,
        )
    }
    private var channelControllingGain: Int = 0

    fun initialize() {
        for (ctrl in channelControllers) ctrl.initialize()
        captureOutputUsed = true
        aggregateChannelLevels()
        appliedInputVolume = null
    }

    fun analyzeInputAudio(appliedInputVolume: Int, audioBuffer: AudioBuffer) {
        check(appliedInputVolume in 0..255)
        setAppliedInputVolume(appliedInputVolume)
        check(audioBuffer.numChannels == channelControllers.size)

        aggregateChannelLevels()
        if (!captureOutputUsed) return

        clippingPredictor?.let { predictor ->
            val frame = Array(audioBuffer.numChannels) { ch -> audioBuffer.channel(ch) }
            predictor.analyze(frame)
        }

        val clippedRatio = computeClippedRatio(audioBuffer)

        if (framesSinceClipped < clippedWaitFrames) {
            framesSinceClipped++
            return
        }

        val clippingDetected = clippedRatio > clippedRatioThreshold
        var clippingPredicted = false
        var predictedStep = 0
        clippingPredictor?.let { predictor ->
            for (channel in 0 until numCaptureChannels) {
                val step = predictor.estimateClippedLevelStep(
                    channel,
                    recommendedInputVolume,
                    clippedLevelStep,
                    channelControllers[channel].minInputVolumeAfterClipping(),
                    MAX_INPUT_VOLUME,
                )
                if (step != null) {
                    if (step > predictedStep) predictedStep = step
                    clippingPredicted = true
                }
            }
        }

        var step = clippedLevelStep
        if (clippingPredicted) {
            if (clippedLevelStep > predictedStep) predictedStep = clippedLevelStep
            if (useClippingPredictorStep) step = predictedStep
        }

        if (clippingDetected || (clippingPredicted && useClippingPredictorStep)) {
            for (ctrl in channelControllers) ctrl.handleClipping(step)
            framesSinceClipped = 0
            clippingPredictor?.reset()
        }

        aggregateChannelLevels()
    }

    fun recommendInputVolume(
        speechProbability: Float,
        speechLevelDbfs: Float?,
    ): Int? {
        if (appliedInputVolume == null) return null

        aggregateChannelLevels()
        val volumeAfterClippingHandling = recommendedInputVolume

        if (!captureOutputUsed) return appliedInputVolume

        val rmsErrorDb = speechLevelDbfs?.let {
            getSpeechLevelRmsErrorDb(it, targetRangeMinDbfs, targetRangeMaxDbfs)
        }

        for (ctrl in channelControllers) ctrl.process(rmsErrorDb, speechProbability)

        aggregateChannelLevels()
        appliedInputVolume = null
        return recommendedInputVolume
    }

    fun handleCaptureOutputUsedChange(captureOutputUsed: Boolean) {
        for (ctrl in channelControllers) ctrl.handleCaptureOutputUsedChange(captureOutputUsed)
        this.captureOutputUsed = captureOutputUsed
    }

    fun recommendedInputVolume(): Int = recommendedInputVolume

    private fun setAppliedInputVolume(inputVolume: Int) {
        appliedInputVolume = inputVolume
        for (ctrl in channelControllers) ctrl.setStreamAnalogLevel(inputVolume)
        aggregateChannelLevels()
    }

    private fun aggregateChannelLevels() {
        var newRecommended = channelControllers[0].recommendedAnalogLevel()
        channelControllingGain = 0
        for (ch in 1 until channelControllers.size) {
            val vol = channelControllers[ch].recommendedAnalogLevel()
            if (vol < newRecommended) {
                newRecommended = vol
                channelControllingGain = ch
            }
        }

        val applied = appliedInputVolume
        if (applied != null && applied > 0) {
            newRecommended = max(newRecommended, minInputVolume)
        }

        recommendedInputVolume = newRecommended
    }
}
