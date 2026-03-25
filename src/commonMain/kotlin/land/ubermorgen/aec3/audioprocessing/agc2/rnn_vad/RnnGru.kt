package land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad

import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.weights.RnnActivations.sigmoidApproximated
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.weights.RnnVadWeights.WEIGHTS_SCALE

/**
 * Gated recurrent unit (GRU) layer used by RNN-VAD.
 * Port of `rnn_vad/rnn_gru.rs`.
 */

private const val NUM_GRU_GATES = 3  // update, reset, state

/**
 * GRU layer with an owned hidden-state buffer.
 *
 * The raw i8 tensors (bias, weights, recurrentWeights) are transposed and scaled
 * into output-major layout at construction time.
 */
internal class GatedRecurrentLayer(
    private val inputSize: Int,
    private val outputSize: Int,
    bias: ByteArray,
    weights: ByteArray,
    recurrentWeights: ByteArray,
) {
    // Preprocessed tensors: gate-major → output-major within each gate.
    private val bias: FloatArray = preprocessGruTensor(bias, outputSize)
    private val weights: FloatArray = preprocessGruTensor(weights, outputSize)
    private val recurrentWeights: FloatArray = preprocessGruTensor(recurrentWeights, outputSize)

    private val state = FloatArray(outputSize)

    // Reusable buffers to avoid per-call allocation.
    private val updateGate = FloatArray(outputSize)
    private val resetGate = FloatArray(outputSize)
    private val resetXState = FloatArray(outputSize)

    init { reset() }

    /** Clears the GRU hidden state to zero. */
    fun reset() { state.fill(0f) }

    /** Returns the current hidden state (direct reference — do not modify). */
    fun output(): FloatArray = state

    /** Computes one GRU step for the given [input] and updates the hidden state. */
    fun computeOutput(input: FloatArray) {
        require(input.size == inputSize)

        val strideW = inputSize * outputSize
        val strideR = outputSize * outputSize

        // Update gate: g_u = sigmoid(W_u^T·i + R_u^T·s + b_u)
        computeUpdateResetGate(input, state, 0, 0, 0, updateGate)
        // Reset gate: g_r = sigmoid(W_r^T·i + R_r^T·s + b_r)
        computeUpdateResetGate(input, state, outputSize, strideW, strideR, resetGate)
        // State gate: s' = g_u·s + (1−g_u)·ReLU(W_h^T·i + R_h^T·(s⊙g_r) + b_h)
        computeStateGate(input, updateGate, resetGate, 2 * outputSize, 2 * strideW, 2 * strideR)
    }

    // ---- private ----

    private fun computeUpdateResetGate(
        input: FloatArray,
        stateSnap: FloatArray,
        biasOff: Int,
        weightsOff: Int,
        recurrentOff: Int,
        gate: FloatArray,
    ) {
        for (o in 0 until outputSize) {
            var x = bias[biasOff + o]
            val wRow = weightsOff + o * inputSize
            for (i in 0 until inputSize) x += input[i] * weights[wRow + i]
            val rRow = recurrentOff + o * outputSize
            for (i in 0 until outputSize) x += stateSnap[i] * recurrentWeights[rRow + i]
            gate[o] = sigmoidApproximated(x)
        }
    }

    private fun computeStateGate(
        input: FloatArray,
        update: FloatArray,
        reset: FloatArray,
        biasOff: Int,
        weightsOff: Int,
        recurrentOff: Int,
    ) {
        for (o in 0 until outputSize) resetXState[o] = state[o] * reset[o]
        for (o in 0 until outputSize) {
            var x = bias[biasOff + o]
            val wRow = weightsOff + o * inputSize
            for (i in 0 until inputSize) x += input[i] * weights[wRow + i]
            val rRow = recurrentOff + o * outputSize
            for (i in 0 until outputSize) x += resetXState[i] * recurrentWeights[rRow + i]
            state[o] = update[o] * state[o] + (1f - update[o]) * x.coerceAtLeast(0f)
        }
    }
}

// ---------------------------------------------------------------------------

/**
 * Re-arranges a (n × gates × outputSize) tensor from source layout
 * (n, gates·outputSize) to destination layout (gates, outputSize, n),
 * scaling each element by [WEIGHTS_SCALE].
 *
 * Used for bias (n=1), forward weights (n=inputSize), recurrent weights (n=outputSize).
 */
private fun preprocessGruTensor(tensorSrc: ByteArray, outputSize: Int): FloatArray {
    val n = tensorSrc.size / (outputSize * NUM_GRU_GATES)
    val strideSrc = NUM_GRU_GATES * outputSize
    val strideDst = n * outputSize
    val dst = FloatArray(tensorSrc.size)
    for (g in 0 until NUM_GRU_GATES) {
        for (o in 0 until outputSize) {
            for (i in 0 until n) {
                dst[g * strideDst + o * n + i] =
                    tensorSrc[i * strideSrc + g * outputSize + o].toFloat() * WEIGHTS_SCALE
            }
        }
    }
    return dst
}
