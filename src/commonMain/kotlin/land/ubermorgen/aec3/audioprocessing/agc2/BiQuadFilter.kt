package land.ubermorgen.aec3.audioprocessing.agc2

/**
 * Transposed direct form I biquad filter.
 * Port of `agc2/biquad_filter.rs`.
 *
 * Note: The project also has `audioprocessing/utility/CascadedBiQuadFilter.kt` which uses
 * Direct Form I topology. This class mirrors the exact Rust AGC2 biquad with transposed
 * Direct Form I, which differs in state variable layout and is needed by the AGC2 limiter chain.
 */
internal class BiQuadFilter(
    private var configB0: Float,
    private var configB1: Float,
    private var configB2: Float,
    private var configA0: Float,
    private var configA1: Float,
) {
    private var stateB0 = 0.0f
    private var stateB1 = 0.0f
    private var stateA0 = 0.0f
    private var stateA1 = 0.0f

    constructor(b: FloatArray, a: FloatArray) : this(b[0], b[1], b[2], a[0], a[1])

    /** Sets filter configuration and resets internal state. */
    fun setConfig(b: FloatArray, a: FloatArray) {
        configB0 = b[0]; configB1 = b[1]; configB2 = b[2]
        configA0 = a[0]; configA1 = a[1]
        reset()
    }

    /** Zeroes filter state. */
    fun reset() {
        stateB0 = 0.0f; stateB1 = 0.0f
        stateA0 = 0.0f; stateA1 = 0.0f
    }

    /**
     * Filters [x] into [y] (same length). In-place processing is supported when x === y.
     */
    fun process(x: FloatArray, y: FloatArray) {
        require(x.size == y.size)
        var sb0 = stateB0; var sb1 = stateB1
        var sa0 = stateA0; var sa1 = stateA1

        for (k in x.indices) {
            val tmp = x[k]
            val yVal = configB0 * tmp + configB1 * sb0 + configB2 * sb1 -
                       configA0 * sa0 - configA1 * sa1
            sb1 = sb0; sb0 = tmp
            sa1 = sa0; sa0 = yVal
            y[k] = yVal
        }

        stateB0 = sb0; stateB1 = sb1
        stateA0 = sa0; stateA1 = sa1
    }
}
