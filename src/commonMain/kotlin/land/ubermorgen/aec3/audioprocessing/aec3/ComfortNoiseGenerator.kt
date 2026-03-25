package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import land.ubermorgen.aec3.audioprocessing.aec3.fft.FftData

private val K_SQRT2_SIN = floatArrayOf(
    0.0000000f, 0.2758994f, 0.5411961f, 0.7856950f, 1.0000000f, 1.1758756f,
    1.3065630f, 1.3870398f, 1.4142136f, 1.3870398f, 1.3065630f, 1.1758756f,
    1.0000000f, 0.7856950f, 0.5411961f, 0.2758994f, 0.0000000f, -0.2758994f,
    -0.5411961f, -0.7856950f, -1.0000000f, -1.1758756f, -1.3065630f, -1.3870398f,
    -1.4142136f, -1.3870398f, -1.3065630f, -1.1758756f, -1.0000000f, -0.7856950f,
    -0.5411961f, -0.2758994f,
)

private fun generateComfortNoiseImpl(
    n2: FloatArray,
    seed: IntArray,  // single-element array used as mutable int ref
    lowerNoise: FftData,
    upperNoise: FftData,
) {
    val n = FloatArray(FFT_LENGTH_BY_2_PLUS_1) { kotlin.math.sqrt(n2[it]) }

    val kHalf = FFT_LENGTH_BY_2_PLUS_1 / 2
    val kOneByNumBands = 1f / (kHalf + 1).toFloat()
    var highSum = 0f
    for (k in kHalf until FFT_LENGTH_BY_2_PLUS_1) highSum += n[k]
    val highBandNoiseLevel = highSum * kOneByNumBands

    lowerNoise.re[0] = 0f; lowerNoise.re[FFT_LENGTH_BY_2] = 0f
    lowerNoise.im[0] = 0f; lowerNoise.im[FFT_LENGTH_BY_2] = 0f
    upperNoise.re[0] = 0f; upperNoise.re[FFT_LENGTH_BY_2] = 0f
    upperNoise.im[0] = 0f; upperNoise.im[FFT_LENGTH_BY_2] = 0f

    for (k in 1 until FFT_LENGTH_BY_2) {
        var s = seed[0]
        s = (s * 69069 + 1) and (0x80000000.toInt() - 1)
        seed[0] = s
        val i = (s ushr 26) and 31
        val x = K_SQRT2_SIN[i]
        val y = K_SQRT2_SIN[(i + 8) and 31]
        lowerNoise.re[k] = n[k] * x
        lowerNoise.im[k] = n[k] * y
        upperNoise.re[k] = highBandNoiseLevel * x
        upperNoise.im[k] = highBandNoiseLevel * y
    }
}

/** Generates comfort noise to mask residual echo. Port of `comfort_noise_generator.rs`. */
internal class ComfortNoiseGenerator(private val numCaptureChannels: Int) {
    private val seed = intArrayOf(42)  // mutable seed state
    private var n2Initial: Array<FloatArray>? = Array(numCaptureChannels) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) }
    private val y2Smoothed: Array<FloatArray> = Array(numCaptureChannels) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) }
    private val n2: Array<FloatArray> = Array(numCaptureChannels) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) { 1e6f } }
    private var n2Counter = 0

    fun compute(
        saturatedCapture: Boolean,
        captureSpectrum: Array<FloatArray>,
        lowerBandNoise: Array<FftData>,
        upperBandNoise: Array<FftData>,
    ) {
        if (!saturatedCapture) {
            for (ch in 0 until numCaptureChannels) {
                for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                    y2Smoothed[ch][k] += 0.1f * (captureSpectrum[ch][k] - y2Smoothed[ch][k])
                }
            }

            if (n2Counter > 50) {
                for (ch in 0 until numCaptureChannels) {
                    for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                        val a = n2[ch][k]; val b = y2Smoothed[ch][k]
                        n2[ch][k] = (if (b < a) 0.9f * b + 0.1f * a else a) * 1.0002f
                    }
                }
            }

            val initial = n2Initial
            if (initial != null) {
                n2Counter++
                if (n2Counter == 1000) {
                    n2Initial = null
                } else {
                    for (ch in 0 until numCaptureChannels) {
                        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                            val a = n2[ch][k]; val b = initial[ch][k]
                            initial[ch][k] = if (a > b) b + 0.001f * (a - b) else a
                        }
                    }
                }
            }

            val kNoiseFloor = 17.1267f
            for (ch in 0 until numCaptureChannels) {
                for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                    if (n2[ch][k] < kNoiseFloor) n2[ch][k] = kNoiseFloor
                }
                n2Initial?.let { for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) if (it[ch][k] < kNoiseFloor) it[ch][k] = kNoiseFloor }
            }
        }

        val n2Ref = n2Initial ?: n2
        for (ch in 0 until numCaptureChannels) {
            generateComfortNoiseImpl(n2Ref[ch], seed, lowerBandNoise[ch], upperBandNoise[ch])
        }
    }

    fun noiseSpectrum(): Array<FloatArray> = n2Initial ?: n2
}
