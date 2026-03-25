package land.ubermorgen.aec3.audioprocessing.agc2

import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.SUB_FRAMES_IN_FRAME
import kotlin.math.abs

/**
 * Produces a smooth signal level estimate from an input audio stream.
 * Port of `agc2/fixed_digital_level_estimator.rs`.
 */
internal class FixedDigitalLevelEstimator(samplesPerChannel: Int) {

    companion object {
        private const val INITIAL_FILTER_STATE_LEVEL = 0.0f
        private const val ATTACK_FILTER_CONSTANT = 0.0f
        // Computed as: 10 ** (-1/20 * subframe_duration / kDecayMs)
        private const val DECAY_FILTER_CONSTANT = 0.9971259f
    }

    private var filterStateLevel: Float = INITIAL_FILTER_STATE_LEVEL
    private var samplesInFrame: Int = 0
    private var samplesInSubFrame: Int = 0

    init {
        setSamplesPerChannel(samplesPerChannel)
    }

    /**
     * Input is expected as deinterleaved FloatS16 channels.
     * Returns an array of [SUB_FRAMES_IN_FRAME] level estimates.
     */
    fun computeLevel(floatFrame: Array<FloatArray>): FloatArray {
        require(floatFrame.isNotEmpty())
        for (ch in floatFrame) require(ch.size == samplesInFrame)

        // Compute max envelope without smoothing.
        val envelope = FloatArray(SUB_FRAMES_IN_FRAME)
        for (ch in floatFrame) {
            for (subFrame in 0 until SUB_FRAMES_IN_FRAME) {
                for (sInSub in 0 until samplesInSubFrame) {
                    val idx = subFrame * samplesInSubFrame + sInSub
                    if (abs(ch[idx]) > envelope[subFrame]) envelope[subFrame] = abs(ch[idx])
                }
            }
        }

        // Make sure envelope increases happen one step earlier.
        for (subFrame in 0 until SUB_FRAMES_IN_FRAME - 1) {
            if (envelope[subFrame] < envelope[subFrame + 1]) {
                envelope[subFrame] = envelope[subFrame + 1]
            }
        }

        // Add attack / decay smoothing.
        for (i in 0 until SUB_FRAMES_IN_FRAME) {
            val envVal = envelope[i]
            envelope[i] = if (envVal > filterStateLevel) {
                envVal * (1.0f - ATTACK_FILTER_CONSTANT) + filterStateLevel * ATTACK_FILTER_CONSTANT
            } else {
                envVal * (1.0f - DECAY_FILTER_CONSTANT) + filterStateLevel * DECAY_FILTER_CONSTANT
            }
            filterStateLevel = envelope[i]
        }

        return envelope
    }

    fun setSamplesPerChannel(samplesPerChannel: Int) {
        samplesInFrame = samplesPerChannel
        samplesInSubFrame = samplesInFrame / SUB_FRAMES_IN_FRAME
        checkParameterCombination()
    }

    fun reset() {
        filterStateLevel = INITIAL_FILTER_STATE_LEVEL
    }

    fun lastAudioLevel(): Float = filterStateLevel

    private fun checkParameterCombination() {
        check(samplesInFrame > 0)
        check(SUB_FRAMES_IN_FRAME <= samplesInFrame)
        check(samplesInFrame % SUB_FRAMES_IN_FRAME == 0)
        check(samplesInSubFrame > 1)
    }
}
