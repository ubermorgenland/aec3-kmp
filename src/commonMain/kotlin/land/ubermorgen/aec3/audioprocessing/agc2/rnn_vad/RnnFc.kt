package land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad

import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.weights.RnnActivations.sigmoidApproximated
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.weights.RnnActivations.tansigApproximated
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.weights.RnnVadWeights.WEIGHTS_SCALE

/**
 * Fully connected (dense) layer used by RNN-VAD.
 * Port of `rnn_vad/rnn_fc.rs`.
 */

internal enum class ActivationFunction {
    TansigApproximated,
    SigmoidApproximated,
}

/**
 * Fully-connected layer with output-major weight layout and an owned output buffer.
 *
 * Raw i8 bias/weights are scaled by [WEIGHTS_SCALE] and transposed from input-major
 * (column-major, as stored) to output-major (row-major, for dot-product loops).
 */
internal class FullyConnectedLayer(
    private val inputSize: Int,
    private val outputSize: Int,
    bias: ByteArray,
    weights: ByteArray,
    private val activation: ActivationFunction,
) {
    private val bias: FloatArray = FloatArray(bias.size) { bias[it].toFloat() * WEIGHTS_SCALE }
    private val weights: FloatArray = preprocessWeights(weights, outputSize)
    private val output = FloatArray(outputSize)

    /** Returns the current output vector (owned; do not retain across [computeOutput] calls). */
    fun output(): FloatArray = output

    /** Computes the layer output for the given [input] and stores it internally. */
    fun computeOutput(input: FloatArray) {
        require(input.size == inputSize)
        for (o in 0 until outputSize) {
            val rowStart = o * inputSize
            var acc = bias[o]
            for (i in 0 until inputSize) acc += input[i] * weights[rowStart + i]
            output[o] = when (activation) {
                ActivationFunction.TansigApproximated -> tansigApproximated(acc)
                ActivationFunction.SigmoidApproximated -> sigmoidApproximated(acc)
            }
        }
    }
}

// ---------------------------------------------------------------------------

/**
 * Scales and transposes weights from input-major (column-major) to output-major (row-major).
 * For output_size == 1, the layout is kept as-is.
 */
private fun preprocessWeights(weights: ByteArray, outputSize: Int): FloatArray {
    if (outputSize == 1) {
        return FloatArray(weights.size) { weights[it].toFloat() * WEIGHTS_SCALE }
    }
    val inputSize = weights.size / outputSize
    val w = FloatArray(weights.size)
    for (o in 0 until outputSize) {
        for (i in 0 until inputSize) {
            w[o * inputSize + i] = weights[i * outputSize + o].toFloat() * WEIGHTS_SCALE
        }
    }
    return w
}
