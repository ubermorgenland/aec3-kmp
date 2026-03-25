package land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad

import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.CEPSTRAL_COEFFS_HISTORY_SIZE
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.FRAME_SIZE_20_MS_24_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.NUM_BANDS
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.NUM_LOWER_BANDS
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.SpectralFeaturesInternal.OPUS_BANDS_24_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.SpectralFeaturesInternal.computeAutoCorrelation
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.SpectralFeaturesInternal.computeCrossCorrelation
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.SpectralFeaturesInternal.computeDct
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.SpectralFeaturesInternal.computeDctTable
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.SpectralFeaturesInternal.computeSmoothedLogMagnitudeSpectrum
import land.ubermorgen.aec3.internal.FlexFft
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Spectral feature extractor for RNN-VAD.
 * Port of `rnn_vad/spectral_features.rs`.
 */
internal class SpectralFeaturesExtractor {

    private val SILENCE_THRESHOLD = 0.04f
    private val HALF_SIZE = FRAME_SIZE_20_MS_24_KHZ / 2

    // 480-point forward FFT (not a power of 2 — uses Bluestein internally)
    private val fft = FlexFft(FRAME_SIZE_20_MS_24_KHZ)

    // Vorbis window scaled by 1/N
    private val halfWindow: FloatArray = run {
        val w = FloatArray(HALF_SIZE)
        val scale = 1f / FRAME_SIZE_20_MS_24_KHZ
        for (i in 0 until HALF_SIZE) {
            val t = (i + 0.5) / HALF_SIZE
            val s = sin(0.5 * PI * t)
            w[i] = scale * sin(0.5 * PI * s * s).toFloat()
        }
        w
    }

    private val fftBufRe = FloatArray(FRAME_SIZE_20_MS_24_KHZ)
    private val fftBufIm = FloatArray(FRAME_SIZE_20_MS_24_KHZ)

    // Interleaved FFT output (WebRTC half-complex layout)
    private val refFrameFft  = FloatArray(FRAME_SIZE_20_MS_24_KHZ)
    private val lagFrameFft  = FloatArray(FRAME_SIZE_20_MS_24_KHZ)

    private val refBandsEnergy  = FloatArray(OPUS_BANDS_24_KHZ)
    private val lagBandsEnergy  = FloatArray(OPUS_BANDS_24_KHZ)
    private val bandsCrossCorr  = FloatArray(OPUS_BANDS_24_KHZ)

    private val dctTable = computeDctTable()

    private val cepstralRingBuf = RingBuffer(NUM_BANDS, CEPSTRAL_COEFFS_HISTORY_SIZE)
    private val cepstralDiffsBuf = SymmetricMatrixBuffer(CEPSTRAL_COEFFS_HISTORY_SIZE)

    // -------------------------------------------------------------------------

    fun reset() {
        cepstralRingBuf.reset()
        cepstralDiffsBuf.reset()
    }

    /**
     * Checks for silence, computes spectral features, and returns `true` on silence.
     *
     * On silence the output arrays are left unchanged; on non-silence they are fully written.
     *
     * @param referenceFrame  Most recent 20 ms 24 kHz frame (length [FRAME_SIZE_20_MS_24_KHZ]).
     * @param laggedFrame     Pitch-lagged 20 ms 24 kHz frame (same length).
     * @param higherBandsCepstrum Output: upper [NUM_BANDS−NUM_LOWER_BANDS] cepstral coefficients.
     * @param average         Output: 3-frame average of lower cepstrum, length [NUM_LOWER_BANDS].
     * @param firstDerivative Output: first derivative of lower cepstrum, length [NUM_LOWER_BANDS].
     * @param secondDerivative Output: second derivative, length [NUM_LOWER_BANDS].
     * @param bandsCrossCorr  Output: normalized cepstral cross-correlation, length [NUM_LOWER_BANDS].
     * @param variability     Output: variability scalar.
     */
    fun checkSilenceComputeFeatures(
        referenceFrame: FloatArray,
        laggedFrame: FloatArray,
        higherBandsCepstrum: FloatArray,
        average: FloatArray,
        firstDerivative: FloatArray,
        secondDerivative: FloatArray,
        bandsCrossCorr: FloatArray,
        variability: FloatArray,
    ): Boolean {
        windowedForwardFft(referenceFrame, refFrameFft)
        computeAutoCorrelation(refFrameFft, refBandsEnergy)

        val totEnergy = refBandsEnergy.fold(0f) { acc, v -> acc + v }
        if (totEnergy < SILENCE_THRESHOLD) return true

        windowedForwardFft(laggedFrame, lagFrameFft)
        computeAutoCorrelation(lagFrameFft, lagBandsEnergy)

        val logBandsEnergy = FloatArray(NUM_BANDS)
        computeSmoothedLogMagnitudeSpectrum(refBandsEnergy, logBandsEnergy)

        val cepstrum = FloatArray(NUM_BANDS)
        computeDct(logBandsEnergy, dctTable, cepstrum)
        cepstrum[0] -= 12f
        cepstrum[1] -= 4f

        cepstralRingBuf.push(cepstrum)
        updateCepstralDifferenceStats(cepstrum)

        cepstrum.copyInto(higherBandsCepstrum, 0, NUM_LOWER_BANDS, NUM_BANDS)

        computeAvgAndDerivatives(average, firstDerivative, secondDerivative)
        computeNormalizedCepstralCorrelation(bandsCrossCorr)
        variability[0] = computeVariability()

        return false
    }

    // -------------------------------------------------------------------------

    private fun windowedForwardFft(frame: FloatArray, interleavedOut: FloatArray) {
        for (i in 0 until HALF_SIZE) {
            val j = FRAME_SIZE_20_MS_24_KHZ - 1 - i
            fftBufRe[i] = frame[i] * halfWindow[i]
            fftBufIm[i] = 0f
            fftBufRe[j] = frame[j] * halfWindow[i]
            fftBufIm[j] = 0f
        }
        fft.forward(fftBufRe, fftBufIm)
        // Pack to WebRTC-style interleaved layout (index 1 = Nyquist, zeroed)
        interleavedOut[0] = fftBufRe[0]
        interleavedOut[1] = 0f
        for (k in 1 until HALF_SIZE) {
            interleavedOut[2 * k]     = fftBufRe[k]
            interleavedOut[2 * k + 1] = fftBufIm[k]
        }
    }

    private fun updateCepstralDifferenceStats(newCepstrum: FloatArray) {
        val distances = FloatArray(CEPSTRAL_COEFFS_HISTORY_SIZE - 1)
        for (i in 0 until CEPSTRAL_COEFFS_HISTORY_SIZE - 1) {
            val old = cepstralRingBuf.getView(i + 1)
            var d = 0f
            for (k in 0 until NUM_BANDS) {
                val c = newCepstrum[k] - old[k]; d += c * c
            }
            distances[i] = d
        }
        cepstralDiffsBuf.push(distances)
    }

    private fun computeAvgAndDerivatives(
        average: FloatArray,
        firstDeriv: FloatArray,
        secondDeriv: FloatArray,
    ) {
        val curr  = cepstralRingBuf.getView(0)
        val prev1 = cepstralRingBuf.getView(1)
        val prev2 = cepstralRingBuf.getView(2)
        for (i in 0 until NUM_LOWER_BANDS) {
            average[i]     = curr[i] + prev1[i] + prev2[i]
            firstDeriv[i]  = curr[i] - prev2[i]
            secondDeriv[i] = curr[i] - 2f * prev1[i] + prev2[i]
        }
    }

    private fun computeNormalizedCepstralCorrelation(out: FloatArray) {
        computeCrossCorrelation(refFrameFft, lagFrameFft, bandsCrossCorr)
        for (i in bandsCrossCorr.indices) {
            bandsCrossCorr[i] /=
                sqrt(0.001f + refBandsEnergy[i] * lagBandsEnergy[i])
        }
        val tmp = FloatArray(NUM_LOWER_BANDS)
        computeDct(bandsCrossCorr, dctTable, tmp)
        tmp.copyInto(out)
        out[0] -= 1.3f
        out[1] -= 0.9f
    }

    private fun computeVariability(): Float {
        var variability = 0f
        for (d1 in 0 until CEPSTRAL_COEFFS_HISTORY_SIZE) {
            var minDist = Float.MAX_VALUE
            for (d2 in 0 until CEPSTRAL_COEFFS_HISTORY_SIZE) {
                if (d1 == d2) continue
                val v = cepstralDiffsBuf.getValue(d1, d2)
                if (v < minDist) minDist = v
            }
            variability += minDist
        }
        return variability / CEPSTRAL_COEFFS_HISTORY_SIZE - 2.1f
    }
}
