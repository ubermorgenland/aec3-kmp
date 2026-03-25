package land.ubermorgen.aec3.audioprocessing.agc2

import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.MAX_FLOAT_S16_VALUE
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.MAXIMAL_NUMBER_OF_SAMPLES_PER_CHANNEL
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.MIN_FLOAT_S16_VALUE
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.SUB_FRAMES_IN_FRAME
import kotlin.math.pow

/**
 * Signal limiter mirrored from WebRTC AGC2.
 * Port of `agc2/limiter.rs`.
 */
internal class Limiter(samplesPerChannel: Int) {

    companion object {
        private const val ATTACK_FIRST_SUBFRAME_INTERPOLATION_POWER = 8.0f
    }

    private val interpGainCurve = InterpolatedGainCurve()
    private val levelEstimator = FixedDigitalLevelEstimator(samplesPerChannel)
    private val scalingFactors = FloatArray(SUB_FRAMES_IN_FRAME + 1) { 1.0f }
    private val perSampleScalingFactors = FloatArray(MAXIMAL_NUMBER_OF_SAMPLES_PER_CHANNEL) { 1.0f }
    private var lastScalingFactor = 1.0f

    init {
        require(samplesPerChannel <= MAXIMAL_NUMBER_OF_SAMPLES_PER_CHANNEL)
    }

    fun process(signal: Array<FloatArray>) {
        require(signal.isNotEmpty())
        val samplesPerChannel = signal[0].size
        require(samplesPerChannel <= MAXIMAL_NUMBER_OF_SAMPLES_PER_CHANNEL)
        for (ch in signal) require(ch.size == samplesPerChannel)

        val levelEstimate = levelEstimator.computeLevel(signal)

        scalingFactors[0] = lastScalingFactor
        for (i in levelEstimate.indices) {
            scalingFactors[i + 1] = interpGainCurve.lookUpGainToApply(levelEstimate[i])
        }

        val perSample = perSampleScalingFactors
        computePerSampleSubframeFactors(scalingFactors, perSample, samplesPerChannel)
        scaleSamples(perSample, samplesPerChannel, signal)

        lastScalingFactor = scalingFactors[SUB_FRAMES_IN_FRAME]
    }

    fun getGainCurveStats(): InterpolatedGainCurve.Stats = interpGainCurve.getStats()

    fun setSamplesPerChannel(samplesPerChannel: Int) {
        require(samplesPerChannel <= MAXIMAL_NUMBER_OF_SAMPLES_PER_CHANNEL)
        levelEstimator.setSamplesPerChannel(samplesPerChannel)
    }

    fun reset() {
        levelEstimator.reset()
    }

    fun lastAudioLevel(): Float = levelEstimator.lastAudioLevel()

    private fun interpolateFirstSubframe(lastFactor: Float, currentFactor: Float, subframe: FloatArray) {
        val n = subframe.size.toFloat()
        val p = ATTACK_FIRST_SUBFRAME_INTERPOLATION_POWER
        for (i in subframe.indices) {
            val t = i.toFloat() / n
            subframe[i] = (1.0f - t).pow(p) * (lastFactor - currentFactor) + currentFactor
        }
    }

    private fun computePerSampleSubframeFactors(
        factors: FloatArray,
        perSampleFactors: FloatArray,
        totalSamples: Int,
    ) {
        val numSubframes = factors.size - 1
        check(totalSamples % numSubframes == 0)
        val subframeSize = totalSamples / numSubframes

        val isAttack = factors[0] > factors[1]
        if (isAttack) {
            interpolateFirstSubframe(
                factors[0],
                factors[1],
                perSampleFactors,
                0,
                subframeSize,
            )
        }

        val startIdx = if (isAttack) 1 else 0
        for (i in startIdx until numSubframes) {
            val subframeStart = i * subframeSize
            val scalingStart = factors[i]
            val scalingEnd = factors[i + 1]
            val scalingDiff = (scalingEnd - scalingStart) / subframeSize.toFloat()
            for (j in 0 until subframeSize) {
                perSampleFactors[subframeStart + j] = scalingStart + scalingDiff * j
            }
        }
    }

    private fun interpolateFirstSubframe(
        lastFactor: Float,
        currentFactor: Float,
        dest: FloatArray,
        offset: Int,
        length: Int,
    ) {
        val n = length.toFloat()
        val p = ATTACK_FIRST_SUBFRAME_INTERPOLATION_POWER
        for (i in 0 until length) {
            val t = i.toFloat() / n
            dest[offset + i] = (1.0f - t).pow(p) * (lastFactor - currentFactor) + currentFactor
        }
    }

    private fun scaleSamples(
        perSampleFactors: FloatArray,
        samplesPerChannel: Int,
        signal: Array<FloatArray>,
    ) {
        for (ch in signal) {
            for (i in 0 until samplesPerChannel) {
                ch[i] = (ch[i] * perSampleFactors[i]).coerceIn(MIN_FLOAT_S16_VALUE, MAX_FLOAT_S16_VALUE)
            }
        }
    }
}
