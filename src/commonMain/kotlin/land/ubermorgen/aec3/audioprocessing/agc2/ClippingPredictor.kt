package land.ubermorgen.aec3.audioprocessing.agc2

import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.MIN_LEVEL_DBFS
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log10

/**
 * Frame-wise clipping prediction and clipped level step estimation for AGC2.
 * Port of `agc2/clipping_predictor.rs`.
 */
internal interface ClippingPredictor {
    fun reset()
    fun analyze(frame: Array<FloatArray>)
    fun estimateClippedLevelStep(
        channel: Int,
        level: Int,
        defaultStep: Int,
        minMicLevel: Int,
        maxMicLevel: Int,
    ): Int?
}

internal enum class ClippingPredictorMode {
    ClippingEventPrediction,
    AdaptiveStepClippingPeakPrediction,
    FixedStepClippingPeakPrediction,
}

internal data class ClippingPredictorConfig(
    val enabled: Boolean = false,
    val mode: ClippingPredictorMode = ClippingPredictorMode.AdaptiveStepClippingPeakPrediction,
    val windowLength: Int = 5,
    val referenceWindowLength: Int = 5,
    val referenceWindowDelay: Int = 5,
    val clippingThreshold: Float = -1.0f,
    val crestFactorMargin: Float = 3.0f,
)

internal fun createClippingPredictor(
    numChannels: Int,
    config: ClippingPredictorConfig,
): ClippingPredictor? {
    if (!config.enabled) return null
    return when (config.mode) {
        ClippingPredictorMode.ClippingEventPrediction ->
            ClippingEventPredictor(
                numChannels,
                config.windowLength,
                config.referenceWindowLength,
                config.referenceWindowDelay,
                config.clippingThreshold,
                config.crestFactorMargin,
            )
        ClippingPredictorMode.AdaptiveStepClippingPeakPrediction ->
            ClippingPeakPredictor(
                numChannels,
                config.windowLength,
                config.referenceWindowLength,
                config.referenceWindowDelay,
                config.clippingThreshold.toInt(),
                adaptiveStepEstimation = true,
            )
        ClippingPredictorMode.FixedStepClippingPeakPrediction ->
            ClippingPeakPredictor(
                numChannels,
                config.windowLength,
                config.referenceWindowLength,
                config.referenceWindowDelay,
                config.clippingThreshold.toInt(),
                adaptiveStepEstimation = false,
            )
    }
}

private const val CLIPPING_PREDICTOR_MAX_GAIN_CHANGE = 15

// Maps input volumes [0,255] to gains in dB.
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

private fun floatS16ToDbfs(v: Float): Float {
    if (v <= 1.0f) return MIN_LEVEL_DBFS
    return 20.0f * log10(v) + MIN_LEVEL_DBFS
}

private fun computeCrestFactor(level: ClippingPredictorLevelBuffer.Level): Float =
    floatS16ToDbfs(level.max) - floatS16ToDbfs(kotlin.math.sqrt(level.average))

private fun computeVolumeUpdate(
    gainErrorDb: Int,
    inputVolume: Int,
    minInputVolume: Int,
    maxInputVolume: Int,
): Int {
    check(inputVolume >= 0)
    check(inputVolume <= maxInputVolume)
    if (gainErrorDb == 0) return inputVolume

    var newVolume = inputVolume
    if (gainErrorDb > 0) {
        while (GAIN_MAP[newVolume] - GAIN_MAP[inputVolume] < gainErrorDb && newVolume < maxInputVolume) {
            newVolume++
        }
    } else {
        while (GAIN_MAP[newVolume] - GAIN_MAP[inputVolume] > gainErrorDb && newVolume > minInputVolume) {
            newVolume--
        }
    }
    return newVolume
}

private class ClippingEventPredictor(
    numChannels: Int,
    private val windowLength: Int,
    private val referenceWindowLength: Int,
    private val referenceWindowDelay: Int,
    private val clippingThreshold: Float,
    private val crestFactorMargin: Float,
) : ClippingPredictor {

    private val chBuffers: List<ClippingPredictorLevelBuffer>

    init {
        check(numChannels > 0)
        check(windowLength > 0)
        check(referenceWindowLength > 0)
        check(referenceWindowDelay >= 0)
        check(referenceWindowLength + referenceWindowDelay > windowLength)
        val bufferLength = referenceWindowDelay + referenceWindowLength
        check(bufferLength > 0)
        chBuffers = List(numChannels) { ClippingPredictorLevelBuffer(bufferLength) }
    }

    override fun reset() {
        for (buf in chBuffers) buf.reset()
    }

    override fun analyze(frame: Array<FloatArray>) {
        val numChannels = frame.size
        check(numChannels == chBuffers.size)
        val samplesPerChannel = frame[0].size
        check(samplesPerChannel > 0)

        for (channel in 0 until numChannels) {
            var sumSquares = 0.0f
            var peak = 0.0f
            for (sample in frame[channel]) {
                sumSquares += sample * sample
                val absSample = abs(sample)
                if (absSample > peak) peak = absSample
            }
            chBuffers[channel].push(
                ClippingPredictorLevelBuffer.Level(
                    average = sumSquares / samplesPerChannel.toFloat(),
                    max = peak,
                )
            )
        }
    }

    override fun estimateClippedLevelStep(
        channel: Int,
        level: Int,
        defaultStep: Int,
        minMicLevel: Int,
        maxMicLevel: Int,
    ): Int? {
        check(channel >= 0)
        check(channel < chBuffers.size)
        check(level in 0..255)
        check(defaultStep in 1..255)
        check(minMicLevel in 0..255)
        check(maxMicLevel in 0..255)
        if (level <= minMicLevel) return null

        if (predictClippingEvent(channel)) {
            val newLevel = (level - defaultStep).coerceIn(minMicLevel, maxMicLevel)
            val step = level - newLevel
            if (step > 0) return step
        }
        return null
    }

    private fun predictClippingEvent(channel: Int): Boolean {
        val metrics = chBuffers[channel].computePartialMetrics(0, windowLength) ?: return false
        if (floatS16ToDbfs(metrics.max) <= clippingThreshold) return false

        val referenceMetrics = chBuffers[channel].computePartialMetrics(
            referenceWindowDelay,
            referenceWindowLength,
        ) ?: return false

        val crestFactor = computeCrestFactor(metrics)
        val referenceCrestFactor = computeCrestFactor(referenceMetrics)
        return crestFactor < referenceCrestFactor - crestFactorMargin
    }
}

private class ClippingPeakPredictor(
    numChannels: Int,
    private val windowLength: Int,
    private val referenceWindowLength: Int,
    private val referenceWindowDelay: Int,
    private val clippingThreshold: Int,
    private val adaptiveStepEstimation: Boolean,
) : ClippingPredictor {

    private val chBuffers: List<ClippingPredictorLevelBuffer>

    init {
        check(numChannels > 0)
        check(windowLength > 0)
        check(referenceWindowLength > 0)
        check(referenceWindowDelay >= 0)
        check(referenceWindowLength + referenceWindowDelay > windowLength)
        val bufferLength = referenceWindowDelay + referenceWindowLength
        check(bufferLength > 0)
        chBuffers = List(numChannels) { ClippingPredictorLevelBuffer(bufferLength) }
    }

    override fun reset() {
        for (buf in chBuffers) buf.reset()
    }

    override fun analyze(frame: Array<FloatArray>) {
        val numChannels = frame.size
        check(numChannels == chBuffers.size)
        val samplesPerChannel = frame[0].size
        check(samplesPerChannel > 0)

        for (channel in 0 until numChannels) {
            var sumSquares = 0.0f
            var peak = 0.0f
            for (sample in frame[channel]) {
                sumSquares += sample * sample
                val absSample = abs(sample)
                if (absSample > peak) peak = absSample
            }
            chBuffers[channel].push(
                ClippingPredictorLevelBuffer.Level(
                    average = sumSquares / samplesPerChannel.toFloat(),
                    max = peak,
                )
            )
        }
    }

    override fun estimateClippedLevelStep(
        channel: Int,
        level: Int,
        defaultStep: Int,
        minMicLevel: Int,
        maxMicLevel: Int,
    ): Int? {
        check(channel >= 0)
        check(channel < chBuffers.size)
        check(level in 0..255)
        check(defaultStep in 1..255)
        check(minMicLevel in 0..255)
        check(maxMicLevel in 0..255)
        if (level <= minMicLevel) return null

        val estimateDb = estimatePeakValue(channel) ?: return null
        if (estimateDb <= clippingThreshold.toFloat()) return null

        val step = if (!adaptiveStepEstimation) {
            defaultStep
        } else {
            val estimatedGainChange = (-ceil(estimateDb).toInt())
                .coerceIn(-CLIPPING_PREDICTOR_MAX_GAIN_CHANGE, 0)
            (level - computeVolumeUpdate(estimatedGainChange, level, minMicLevel, maxMicLevel))
                .coerceAtLeast(defaultStep)
        }

        val newLevel = (level - step).coerceIn(minMicLevel, maxMicLevel)
        if (level > newLevel) return level - newLevel
        return null
    }

    private fun estimatePeakValue(channel: Int): Float? {
        val referenceMetrics = chBuffers[channel].computePartialMetrics(
            referenceWindowDelay,
            referenceWindowLength,
        ) ?: return null

        val metrics = chBuffers[channel].computePartialMetrics(0, windowLength) ?: return null
        if (floatS16ToDbfs(metrics.max) <= clippingThreshold.toFloat()) return null

        val referenceCrestFactor = computeCrestFactor(referenceMetrics)
        return referenceCrestFactor + floatS16ToDbfs(kotlin.math.sqrt(metrics.average))
    }
}
