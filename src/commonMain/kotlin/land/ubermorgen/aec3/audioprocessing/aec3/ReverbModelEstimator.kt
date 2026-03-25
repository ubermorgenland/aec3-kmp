package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/**
 * Per-channel reverb model estimation (decay + frequency response).
 * Port of `reverb_model_estimator.rs`.
 */
internal class ReverbModelEstimator(config: EchoCanceller3Config, numCaptureChannels: Int) {
    private val reverbDecayEstimators = Array(numCaptureChannels) { ReverbDecayEstimator(config) }
    private val reverbFrequencyResponses = Array(numCaptureChannels) { ReverbFrequencyResponse() }

    fun update(
        impulseResponses: List<FloatArray>,
        frequencyResponses: Array<Array<FloatArray>>,
        linearFilterQualities: Array<Float?>,
        filterDelaysBlocks: IntArray,
        usableLinearEstimates: BooleanArray,
        stationaryBlock: Boolean,
    ) {
        for (ch in reverbDecayEstimators.indices) {
            reverbFrequencyResponses[ch].update(
                frequencyResponses[ch],
                filterDelaysBlocks[ch],
                linearFilterQualities[ch],
                stationaryBlock,
            )
            reverbDecayEstimators[ch].update(
                impulseResponses[ch],
                linearFilterQualities[ch],
                filterDelaysBlocks[ch],
                usableLinearEstimates[ch],
                stationaryBlock,
            )
        }
    }

    fun reverbDecay(): Float = reverbDecayEstimators[0].decay()

    fun getReverbFrequencyResponse(): FloatArray = reverbFrequencyResponses[0].frequencyResponse()
}
