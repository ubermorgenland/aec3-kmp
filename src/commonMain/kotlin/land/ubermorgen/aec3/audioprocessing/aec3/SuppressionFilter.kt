package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.numBandsForRate
import land.ubermorgen.aec3.audioprocessing.aec3.fft.Aec3Fft
import land.ubermorgen.aec3.audioprocessing.aec3.fft.FftData
import kotlin.math.sqrt

private val K_SQRT_HANNING = floatArrayOf(
    0f, 0.024541229f, 0.049067676f, 0.07356456f, 0.09801714f, 0.12241068f,
    0.14673048f, 0.17096189f, 0.19509032f, 0.21910124f, 0.24298018f, 0.26671276f,
    0.29028466f, 0.31368175f, 0.33688986f, 0.35989505f, 0.38268343f, 0.4052413f,
    0.4275551f, 0.44961134f, 0.47139674f, 0.4928982f, 0.51410276f, 0.53499764f,
    0.55557024f, 0.57580817f, 0.5956993f, 0.6152316f, 0.6343933f, 0.65317285f,
    0.6715589f, 0.68954057f, 0.70710677f, 0.7242471f, 0.7409511f, 0.7572088f,
    0.77301043f, 0.7883464f, 0.8032075f, 0.8175848f, 0.8314696f, 0.8448536f,
    0.8577286f, 0.87008697f, 0.8819213f, 0.8932243f, 0.9039893f, 0.9142098f,
    0.92387956f, 0.9329928f, 0.94154406f, 0.94952816f, 0.95694035f, 0.96377605f,
    0.97003126f, 0.9757021f, 0.98078525f, 0.98527765f, 0.9891765f, 0.99247956f,
    0.9951847f, 0.99729043f, 0.99879545f, 0.9996988f, 1.0f,
    0.9996988f, 0.99879545f, 0.99729043f, 0.9951847f, 0.99247956f, 0.9891765f,
    0.98527765f, 0.98078525f, 0.9757021f, 0.97003126f, 0.96377605f, 0.95694035f,
    0.94952816f, 0.94154406f, 0.9329928f, 0.92387956f, 0.9142098f, 0.9039893f,
    0.8932243f, 0.8819213f, 0.87008697f, 0.8577286f, 0.8448536f, 0.8314696f,
    0.8175848f, 0.8032075f, 0.7883464f, 0.77301043f, 0.7572088f, 0.7409511f,
    0.7242471f, 0.70710677f, 0.68954057f, 0.6715589f, 0.65317285f, 0.6343933f,
    0.6152316f, 0.5956993f, 0.57580817f, 0.55557024f, 0.53499764f, 0.51410276f,
    0.4928982f, 0.47139674f, 0.44961134f, 0.4275551f, 0.4052413f, 0.38268343f,
    0.35989505f, 0.33688986f, 0.31368175f, 0.29028466f, 0.26671276f, 0.24298018f,
    0.21910124f, 0.19509032f, 0.17096189f, 0.14673048f, 0.12241068f, 0.09801714f,
    0.07356456f, 0.049067676f, 0.024541229f,
)

/**
 * Applies echo suppression gain in the frequency domain and converts back to time domain,
 * blending with comfort noise. Port of `suppression_filter.rs`.
 */
internal class SuppressionFilter(
    sampleRateHz: Int,
    private val numCaptureChannels: Int,
) {
    private val numBands = numBandsForRate(sampleRateHz)
    private val fft = Aec3Fft()
    // eOutputOld[band][ch] = previous block's second half for overlap-add
    private val eOutputOld: Array<Array<FloatArray>> =
        Array(numBands) { Array(numCaptureChannels) { FloatArray(FFT_LENGTH_BY_2) } }

    fun applyGain(
        comfortNoise: Array<FftData>,
        comfortNoiseHighBands: Array<FftData>,
        suppressionGain: FloatArray,
        highBandsGain: Float,
        eLowestBand: Array<FftData>,
        e: Array<Array<FloatArray>>,   // [band][ch][sample], modified in place
    ) {
        val noiseGain = FloatArray(FFT_LENGTH_BY_2_PLUS_1) { k ->
            sqrt(maxOf(0f, 1f - suppressionGain[k] * suppressionGain[k]))
        }
        val highBandsNoiseScaling = 0.4f * sqrt(maxOf(0f, 1f - highBandsGain * highBandsGain))
        val ifftNorm = 2f / FFT_LENGTH.toFloat()

        for (ch in 0 until numCaptureChannels) {
            val spectrum = FftData()
            spectrum.assign(eLowestBand[ch])
            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                spectrum.re[k] = spectrum.re[k] * suppressionGain[k] + noiseGain[k] * comfortNoise[ch].re[k]
                spectrum.im[k] = spectrum.im[k] * suppressionGain[k] + noiseGain[k] * comfortNoise[ch].im[k]
            }

            val eExtended = FloatArray(FFT_LENGTH)
            fft.ifft(spectrum, eExtended)

            val e0 = e[0][ch]
            val e0Old = eOutputOld[0][ch]
            for (i in 0 until FFT_LENGTH_BY_2) {
                e0[i] = (e0Old[i] * K_SQRT_HANNING[FFT_LENGTH_BY_2 + i] + eExtended[i] * K_SQRT_HANNING[i]) * ifftNorm
            }
            eExtended.copyInto(e0Old, 0, FFT_LENGTH_BY_2, FFT_LENGTH)

            for (band in 1 until numBands) {
                val eBand = e[band][ch]
                for (i in eBand.indices) eBand[i] *= highBandsGain
            }

            if (numBands > 1) {
                val noiseFft = FftData()
                noiseFft.assign(comfortNoiseHighBands[ch])
                val noiseTd = FloatArray(FFT_LENGTH)
                fft.ifft(noiseFft, noiseTd)
                val e1 = e[1][ch]
                val gain = highBandsNoiseScaling * ifftNorm
                for (i in 0 until FFT_LENGTH_BY_2) e1[i] += noiseTd[i] * gain
            }

            for (band in 1 until numBands) {
                val cur = e[band][ch]
                val prev = eOutputOld[band][ch]
                for (i in 0 until FFT_LENGTH_BY_2) {
                    val tmp = cur[i]; cur[i] = prev[i]; prev[i] = tmp
                }
            }

            for (band in 0 until numBands) {
                val eBand = e[band][ch]
                for (i in eBand.indices) eBand[i] = eBand[i].coerceIn(-32768f, 32767f)
            }
        }
    }
}
