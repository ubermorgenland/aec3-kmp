package land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad

import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.FEATURE_VECTOR_SIZE
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.weights.RnnVadWeights

/**
 * Recurrent network for voice activity detection.
 * Port of `rnn_vad/rnn.rs`.
 *
 * Architecture:
 *   FC input layer  (42 → 24, tansig)
 *   GRU hidden layer (24 → 24)
 *   FC output layer  (24 → 1, sigmoid)
 */
internal class RnnVad {

    private val input = FullyConnectedLayer(
        inputSize = RnnVadWeights.INPUT_LAYER_INPUT_SIZE,
        outputSize = RnnVadWeights.INPUT_LAYER_OUTPUT_SIZE,
        bias = RnnVadWeights.INPUT_DENSE_BIAS,
        weights = RnnVadWeights.INPUT_DENSE_WEIGHTS,
        activation = ActivationFunction.TansigApproximated,
    )

    private val hidden = GatedRecurrentLayer(
        inputSize = RnnVadWeights.INPUT_LAYER_OUTPUT_SIZE,
        outputSize = RnnVadWeights.HIDDEN_LAYER_OUTPUT_SIZE,
        bias = RnnVadWeights.HIDDEN_GRU_BIAS,
        weights = RnnVadWeights.HIDDEN_GRU_WEIGHTS,
        recurrentWeights = RnnVadWeights.HIDDEN_GRU_RECURRENT_WEIGHTS,
    )

    private val output = FullyConnectedLayer(
        inputSize = RnnVadWeights.HIDDEN_LAYER_OUTPUT_SIZE,
        outputSize = RnnVadWeights.OUTPUT_LAYER_OUTPUT_SIZE,
        bias = RnnVadWeights.OUTPUT_DENSE_BIAS,
        weights = RnnVadWeights.OUTPUT_DENSE_WEIGHTS,
        activation = ActivationFunction.SigmoidApproximated,
    )

    /** Resets the GRU hidden state (FC layers are stateless). */
    fun reset() { hidden.reset() }

    /**
     * Observes [featureVector] and [isSilence], updates the RNN, and returns
     * the current voice probability in [0, 1].
     *
     * On silence the GRU state is reset and 0.0 is returned; the feature vector
     * is not consumed.
     */
    fun computeVadProbability(featureVector: FloatArray, isSilence: Boolean): Float {
        require(featureVector.size == FEATURE_VECTOR_SIZE)
        if (isSilence) {
            reset()
            return 0f
        }
        input.computeOutput(featureVector)
        hidden.computeOutput(input.output())
        output.computeOutput(hidden.output())
        return output.output()[0]
    }
}
