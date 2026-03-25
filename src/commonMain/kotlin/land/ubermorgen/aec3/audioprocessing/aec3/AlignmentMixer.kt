package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.AlignmentMixing
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.NUM_BLOCKS_PER_SECOND

/**
 * Mixes multi-channel render/capture blocks to a single channel for delay estimation.
 * Port of `alignment_mixer.rs`.
 */
internal class AlignmentMixer(numChannels: Int, config: AlignmentMixing) {
    private enum class MixingVariant { Downmix, Adaptive, Fixed }

    private val numChannels: Int = numChannels
    private val oneByNumChannels: Float = 1f / numChannels
    private val excitationEnergyThreshold: Float = BLOCK_SIZE * config.activityPowerThreshold
    private val preferFirstTwoChannels: Boolean = config.preferFirstTwoChannels
    private val selectionVariant: MixingVariant = chooseMixingVariant(numChannels, config)
    private val strongBlockCounters = IntArray(2)
    private val cumulativeEnergies: FloatArray =
        if (selectionVariant == MixingVariant.Adaptive) FloatArray(numChannels) else FloatArray(0)
    private var selectedChannel: Int = 0
    private var blockCounter: Int = 0

    private companion object {
        fun chooseMixingVariant(numChannels: Int, config: AlignmentMixing): MixingVariant {
            if (numChannels == 1) return MixingVariant.Fixed
            if (config.downmix) return MixingVariant.Downmix
            if (config.adaptiveSelection) return MixingVariant.Adaptive
            return MixingVariant.Fixed
        }
    }

    fun produceOutput(x: Array<FloatArray>, y: FloatArray) {
        when (selectionVariant) {
            MixingVariant.Downmix -> downmix(x, y)
            MixingVariant.Adaptive -> { val ch = selectChannel(x); x[ch].copyInto(y) }
            MixingVariant.Fixed -> x[0].copyInto(y)
        }
    }

    private fun downmix(x: Array<FloatArray>, y: FloatArray) {
        y.fill(0f)
        for (channel in x) for (i in y.indices) y[i] += channel[i]
        for (i in y.indices) y[i] *= oneByNumChannels
    }

    private fun selectChannel(x: Array<FloatArray>): Int {
        val blocksToChoose = (0.5f * NUM_BLOCKS_PER_SECOND).toInt()
        val goodSignalInLr = preferFirstTwoChannels &&
            (strongBlockCounters[0] > blocksToChoose || strongBlockCounters[1] > blocksToChoose)
        val numChannelsToAnalyze = if (goodSignalInLr) 2 else numChannels
        val numBlocksBeforeSmoothing = 60 * NUM_BLOCKS_PER_SECOND
        val smoothing = 1f / (10 * NUM_BLOCKS_PER_SECOND)
        blockCounter++

        for (ch in 0 until numChannelsToAnalyze) {
            val x2Sum = x[ch].fold(0f) { acc, s -> acc + s * s }
            if (ch < 2 && x2Sum > excitationEnergyThreshold) strongBlockCounters[ch]++
            if (blockCounter <= numBlocksBeforeSmoothing) {
                cumulativeEnergies[ch] += x2Sum
            } else {
                cumulativeEnergies[ch] += smoothing * (x2Sum - cumulativeEnergies[ch])
            }
        }
        if (blockCounter == numBlocksBeforeSmoothing) {
            val factor = 1f / numBlocksBeforeSmoothing
            for (ch in 0 until numChannelsToAnalyze) cumulativeEnergies[ch] *= factor
        }

        var strongest = 0
        for (ch in 1 until numChannelsToAnalyze) {
            if (cumulativeEnergies[ch] > cumulativeEnergies[strongest]) strongest = ch
        }
        if ((goodSignalInLr && selectedChannel > 1) ||
            cumulativeEnergies[strongest] > 2f * cumulativeEnergies[selectedChannel]) {
            selectedChannel = strongest
        }
        return selectedChannel.coerceAtMost(numChannels - 1)
    }
}
