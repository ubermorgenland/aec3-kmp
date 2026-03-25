package land.ubermorgen.aec3.audioprocessing.aec3.filter

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/**
 * Computes the per-bin ERL (Echo Return Loss) by summing frequency responses across partitions.
 * Port of `adaptive_fir_filter_erl.rs`.
 */
internal object AdaptiveFirFilterErl {
    fun computeErl(h2: Array<FloatArray>, erl: FloatArray) {
        erl.fill(0f)
        for (partition in h2) {
            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) erl[k] += partition[k]
        }
    }
}
