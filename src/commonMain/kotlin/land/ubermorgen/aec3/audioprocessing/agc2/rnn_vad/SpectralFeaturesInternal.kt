package land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad

import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.FRAME_SIZE_20_MS_24_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.NUM_BANDS
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Internal spectral-feature primitives for RNN-VAD.
 * Port of `rnn_vad/spectral_features_internal.rs`.
 */
internal object SpectralFeaturesInternal {

    /** At 24 kHz, the last 3 Opus bands are above Nyquist. */
    const val OPUS_BANDS_24_KHZ: Int = 20

    /** Number of FFT frequency bins covered by each Opus band at 24 kHz for 20 ms. */
    val OPUS_SCALE_NUM_BINS: IntArray = intArrayOf(4, 4, 4, 4, 4, 4, 4, 4, 8, 8, 8, 8, 16, 16, 16, 24, 24, 32, 48)

    private val OPUS_BAND_WEIGHTS = floatArrayOf(
        // Band 0..7 (8 bands × 4 bins)
        0f, 0.25f, 0.5f, 0.75f, 0f, 0.25f, 0.5f, 0.75f, 0f, 0.25f, 0.5f, 0.75f, 0f, 0.25f, 0.5f, 0.75f,
        0f, 0.25f, 0.5f, 0.75f, 0f, 0.25f, 0.5f, 0.75f, 0f, 0.25f, 0.5f, 0.75f, 0f, 0.25f, 0.5f, 0.75f,
        // Band 8..11 (4 bands × 8 bins)
        0f, 0.125f, 0.25f, 0.375f, 0.5f, 0.625f, 0.75f, 0.875f,
        0f, 0.125f, 0.25f, 0.375f, 0.5f, 0.625f, 0.75f, 0.875f,
        0f, 0.125f, 0.25f, 0.375f, 0.5f, 0.625f, 0.75f, 0.875f,
        0f, 0.125f, 0.25f, 0.375f, 0.5f, 0.625f, 0.75f, 0.875f,
        // Band 12..14 (3 bands × 16 bins)
        0f, 0.0625f, 0.125f, 0.1875f, 0.25f, 0.3125f, 0.375f, 0.4375f,
        0.5f, 0.5625f, 0.625f, 0.6875f, 0.75f, 0.8125f, 0.875f, 0.9375f,
        0f, 0.0625f, 0.125f, 0.1875f, 0.25f, 0.3125f, 0.375f, 0.4375f,
        0.5f, 0.5625f, 0.625f, 0.6875f, 0.75f, 0.8125f, 0.875f, 0.9375f,
        0f, 0.0625f, 0.125f, 0.1875f, 0.25f, 0.3125f, 0.375f, 0.4375f,
        0.5f, 0.5625f, 0.625f, 0.6875f, 0.75f, 0.8125f, 0.875f, 0.9375f,
        // Band 15..16 (2 bands × 24 bins)
        0f, 0.0416667f, 0.0833333f, 0.125f, 0.166667f, 0.208333f, 0.25f, 0.291667f,
        0.333333f, 0.375f, 0.416667f, 0.458333f, 0.5f, 0.541667f, 0.583333f, 0.625f,
        0.666667f, 0.708333f, 0.75f, 0.791667f, 0.833333f, 0.875f, 0.916667f, 0.958333f,
        0f, 0.0416667f, 0.0833333f, 0.125f, 0.166667f, 0.208333f, 0.25f, 0.291667f,
        0.333333f, 0.375f, 0.416667f, 0.458333f, 0.5f, 0.541667f, 0.583333f, 0.625f,
        0.666667f, 0.708333f, 0.75f, 0.791667f, 0.833333f, 0.875f, 0.916667f, 0.958333f,
        // Band 17 (32 bins)
        0f, 0.03125f, 0.0625f, 0.09375f, 0.125f, 0.15625f, 0.1875f, 0.21875f,
        0.25f, 0.28125f, 0.3125f, 0.34375f, 0.375f, 0.40625f, 0.4375f, 0.46875f,
        0.5f, 0.53125f, 0.5625f, 0.59375f, 0.625f, 0.65625f, 0.6875f, 0.71875f,
        0.75f, 0.78125f, 0.8125f, 0.84375f, 0.875f, 0.90625f, 0.9375f, 0.96875f,
        // Band 18 (48 bins)
        0f, 0.0208333f, 0.0416667f, 0.0625f, 0.0833333f, 0.104167f, 0.125f, 0.145833f,
        0.166667f, 0.1875f, 0.208333f, 0.229167f, 0.25f, 0.270833f, 0.291667f, 0.3125f,
        0.333333f, 0.354167f, 0.375f, 0.395833f, 0.416667f, 0.4375f, 0.458333f, 0.479167f,
        0.5f, 0.520833f, 0.541667f, 0.5625f, 0.583333f, 0.604167f, 0.625f, 0.645833f,
        0.666667f, 0.6875f, 0.708333f, 0.729167f, 0.75f, 0.770833f, 0.791667f, 0.8125f,
        0.833333f, 0.854167f, 0.875f, 0.895833f, 0.916667f, 0.9375f, 0.958333f, 0.979167f,
    )

    init {
        // Validate total bins
        check(OPUS_BAND_WEIGHTS.size == FRAME_SIZE_20_MS_24_KHZ / 2)
    }

    /**
     * Computes band-wise cross-correlation in the Opus perceptual scale.
     * [x] and [y] must both have length [FRAME_SIZE_20_MS_24_KHZ] in interleaved FFT layout.
     * [out] must have length [OPUS_BANDS_24_KHZ].
     */
    fun computeCrossCorrelation(x: FloatArray, y: FloatArray, out: FloatArray) {
        require(x.size == FRAME_SIZE_20_MS_24_KHZ && y.size == FRAME_SIZE_20_MS_24_KHZ)
        require(out.size == OPUS_BANDS_24_KHZ)
        // x[1] == 0 and y[1] == 0 (Nyquist omitted) — consistent with Rust asserts
        var k = 0
        out[0] = 0f
        for (i in 0 until OPUS_BANDS_24_KHZ - 1) {
            out[i + 1] = 0f
            val bins = OPUS_SCALE_NUM_BINS[i]
            repeat(bins) {
                val v = x[2 * k] * y[2 * k] + x[2 * k + 1] * y[2 * k + 1]
                val tmp = OPUS_BAND_WEIGHTS[k] * v
                out[i] += v - tmp
                out[i + 1] += tmp
                k++
            }
        }
        out[0] *= 2f
    }

    fun computeAutoCorrelation(x: FloatArray, out: FloatArray) = computeCrossCorrelation(x, x, out)

    /**
     * Computes smoothed log-magnitude spectrum from band energies.
     * [bandsEnergy] may have fewer than [NUM_BANDS] entries; the remainder are filled with
     * −100 dB (LOG_ONE_BY_HUNDRED).
     */
    fun computeSmoothedLogMagnitudeSpectrum(bandsEnergy: FloatArray, out: FloatArray) {
        require(out.size == NUM_BANDS)
        val oneByHundred = 1e-2f
        val logOneByHundred = -2.0f

        var logMax = logOneByHundred
        var follow = logOneByHundred

        fun smooth(x: Float): Float {
            val v = maxOf(logMax - 7f, maxOf(follow - 1.5f, x))
            logMax = maxOf(logMax, v)
            follow = maxOf(follow - 1.5f, v)
            return v
        }

        for (i in bandsEnergy.indices) {
            out[i] = smooth(log10((oneByHundred + bandsEnergy[i]).toDouble()).toFloat())
        }
        for (i in bandsEnergy.size until NUM_BANDS) {
            out[i] = smooth(logOneByHundred)
        }
    }

    /**
     * Computes the DCT table (NUM_BANDS × NUM_BANDS) for use with [computeDct].
     */
    fun computeDctTable(): FloatArray {
        val table = FloatArray(NUM_BANDS * NUM_BANDS)
        val k = sqrt(0.5)
        for (i in 0 until NUM_BANDS) {
            for (j in 0 until NUM_BANDS) {
                table[i * NUM_BANDS + j] =
                    (cos((i + 0.5) * j * PI / NUM_BANDS)).toFloat()
            }
            table[i * NUM_BANDS] *= k.toFloat()
        }
        return table
    }

    private const val DCT_SCALING: Float = 0.301511335f  // sqrt(2 / NUM_BANDS)

    /**
     * Computes DCT of [input] using precomputed [dctTable] into [out].
     * [out].size ≤ [input].size ≤ [NUM_BANDS].
     */
    fun computeDct(input: FloatArray, dctTable: FloatArray, out: FloatArray) {
        for (i in out.indices) {
            var acc = 0f
            for (j in input.indices) acc += input[j] * dctTable[j * NUM_BANDS + i]
            out[i] = acc * DCT_SCALING
        }
    }
}
