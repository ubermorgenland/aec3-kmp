package land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad

/**
 * LPC coefficients and LP residual computation for pitch estimation.
 * Port of `rnn_vad/lp_residual.rs`.
 */
internal object LpResidual {

    const val NUM_LPC_COEFFICIENTS: Int = 5

    private fun computeAutoCorrelation(x: FloatArray, autoCorrOut: FloatArray) {
        val maxLag = autoCorrOut.size
        for (lag in 0 until maxLag) {
            var acc = 0f
            for (i in 0 until x.size - lag) acc += x[i] * x[i + lag]
            autoCorrOut[lag] = acc
        }
    }

    private fun denoiseAutoCorrelation(ac: FloatArray) {
        // −40 dB white noise floor
        ac[0] *= 1.0001f
        ac[1] -= ac[1] * 0.000064f
        ac[2] -= ac[2] * 0.000256f
        ac[3] -= ac[3] * 0.000576f
        ac[4] -= ac[4] * 0.001024f
    }

    private fun computeInitialInverseFilterCoefficients(
        ac: FloatArray,
        lpcPre: FloatArray,
    ) {
        var error = ac[0]
        for (i in 0 until NUM_LPC_COEFFICIENTS - 1) {
            var reflCoeff = 0f
            for (j in 0 until i) reflCoeff += lpcPre[j] * ac[i - j]
            reflCoeff += ac[i + 1]

            val minErr = 1e-6f
            if (error.let { it in -minErr..minErr }) {
                error = if (error < 0f) -minErr else minErr
            }

            reflCoeff /= -error
            lpcPre[i] = reflCoeff
            val half = (i + 1) ushr 1
            for (j in 0 until half) {
                val t1 = lpcPre[j]
                val t2 = lpcPre[i - 1 - j]
                lpcPre[j] = t1 + reflCoeff * t2
                lpcPre[i - 1 - j] = t2 + reflCoeff * t1
            }

            error -= reflCoeff * reflCoeff * error
            if (error < 0.001f * ac[0]) break
        }
    }

    /**
     * Computes post-processed LPC coefficients for pitch estimation.
     * Output [lpcCoeffs] must have length [NUM_LPC_COEFFICIENTS].
     */
    fun computeAndPostProcessLpcCoefficients(x: FloatArray, lpcCoeffs: FloatArray) {
        require(lpcCoeffs.size == NUM_LPC_COEFFICIENTS)
        val ac = FloatArray(NUM_LPC_COEFFICIENTS)
        computeAutoCorrelation(x, ac)

        if (ac[0] == 0f) { lpcCoeffs.fill(0f); return }

        denoiseAutoCorrelation(ac)

        val pre = FloatArray(NUM_LPC_COEFFICIENTS - 1)
        computeInitialInverseFilterCoefficients(ac, pre)

        // Post-processing
        pre[0] *= 0.9f
        pre[1] *= 0.9f * 0.9f
        pre[2] *= 0.9f * 0.9f * 0.9f
        pre[3] *= 0.9f * 0.9f * 0.9f * 0.9f

        val c = 0.8f
        lpcCoeffs[0] = pre[0] + c
        lpcCoeffs[1] = pre[1] + c * pre[0]
        lpcCoeffs[2] = pre[2] + c * pre[1]
        lpcCoeffs[3] = pre[3] + c * pre[2]
        lpcCoeffs[4] = c * pre[3]
    }

    /**
     * Computes the LP residual. In-place supported (x and y may be the same array).
     * Both must have the same length (> [NUM_LPC_COEFFICIENTS]).
     */
    fun computeLpResidual(lpcCoeffs: FloatArray, x: FloatArray, y: FloatArray) {
        require(x.size > NUM_LPC_COEFFICIENTS)
        require(x.size == y.size)

        y[0] = x[0]

        for (i in 1 until NUM_LPC_COEFFICIENTS) {
            var acc = x[i]
            for (k in 0 until i) acc += x[i - 1 - k] * lpcCoeffs[k]
            y[i] = acc
        }

        for (i in NUM_LPC_COEFFICIENTS until y.size) {
            var acc = x[i]
            for (k in 0 until NUM_LPC_COEFFICIENTS) acc += x[i - 1 - k] * lpcCoeffs[k]
            y[i] = acc
        }
    }
}
