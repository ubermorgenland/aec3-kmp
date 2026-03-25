package land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad

import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.BUF_SIZE_24_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.FEATURE_VECTOR_SIZE
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.FRAME_SIZE_10_MS_24_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.FRAME_SIZE_20_MS_24_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.MAX_PITCH_24_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.NUM_BANDS
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.NUM_LOWER_BANDS

/**
 * Feature extraction pipeline for feeding the RNN-VAD.
 * Port of `rnn_vad/features_extraction.rs`.
 *
 * Note: the high-pass filter is omitted because `use_high_pass_filter` is always
 * `false` in the Rust source.
 *
 * Feature vector layout (42 elements):
 *   [0..5]   average (NUM_LOWER_BANDS)
 *   [6..21]  higherBandsCepstrum (NUM_BANDS - NUM_LOWER_BANDS = 16)
 *   [22..27] firstDerivative (NUM_LOWER_BANDS)
 *   [28..33] secondDerivative (NUM_LOWER_BANDS)
 *   [34..39] bandsCrossCorr (NUM_LOWER_BANDS)
 *   [40]     normalized pitch-period feature
 *   [41]     variability
 */
internal class FeaturesExtractor {

    private val pitchBuf24khz = SequenceBuffer(BUF_SIZE_24_KHZ, FRAME_SIZE_10_MS_24_KHZ, FRAME_SIZE_20_MS_24_KHZ)
    private val lpResidual = FloatArray(BUF_SIZE_24_KHZ)
    private val pitchEstimator = PitchEstimator()
    private val spectralFeaturesExtractor = SpectralFeaturesExtractor()

    // Pre-allocated work buffers.
    private val lpcCoeffs = FloatArray(LpResidual.NUM_LPC_COEFFICIENTS)
    private val referenceFrameBuf = FloatArray(FRAME_SIZE_20_MS_24_KHZ)
    private val laggedFrameBuf = FloatArray(FRAME_SIZE_20_MS_24_KHZ)
    private val averageOut = FloatArray(NUM_LOWER_BANDS)
    private val higherBandsCepstrumOut = FloatArray(NUM_BANDS - NUM_LOWER_BANDS)
    private val firstDerivOut = FloatArray(NUM_LOWER_BANDS)
    private val secondDerivOut = FloatArray(NUM_LOWER_BANDS)
    private val bandsCrossCorrOut = FloatArray(NUM_LOWER_BANDS)
    private val variabilityOut = FloatArray(1)

    init { reset() }

    fun reset() {
        pitchBuf24khz.reset()
        spectralFeaturesExtractor.reset()
    }

    /**
     * Pushes [samples] (10 ms at 24 kHz, length [FRAME_SIZE_10_MS_24_KHZ]) into the
     * pitch buffer, computes features into [featureVector], and returns `true` if silence
     * is detected (feature vector must not be fed to the RNN on silence).
     */
    fun checkSilenceComputeFeatures(
        samples: FloatArray,
        featureVector: FloatArray,
    ): Boolean {
        require(samples.size == FRAME_SIZE_10_MS_24_KHZ)
        require(featureVector.size == FEATURE_VECTOR_SIZE)

        pitchBuf24khz.push(samples)
        val pitchBufView = pitchBuf24khz.getBufferView()  // direct reference, do not modify

        // LP residual.
        LpResidual.computeAndPostProcessLpcCoefficients(pitchBufView, lpcCoeffs)
        LpResidual.computeLpResidual(lpcCoeffs, pitchBufView, lpResidual)

        // Pitch estimate and normalized feature.
        val pitchPeriod48khz = pitchEstimator.estimate(lpResidual)
        featureVector[FEATURE_VECTOR_SIZE - 2] = 0.01f * (pitchPeriod48khz - 300f)

        // Reference frame: most recent FRAME_SIZE_20_MS_24_KHZ samples.
        pitchBufView.copyInto(
            referenceFrameBuf, 0,
            BUF_SIZE_24_KHZ - FRAME_SIZE_20_MS_24_KHZ, BUF_SIZE_24_KHZ,
        )

        // Lagged frame: frame at the estimated pitch lag.
        val laggedStart = MAX_PITCH_24_KHZ - pitchPeriod48khz / 2
        pitchBufView.copyInto(laggedFrameBuf, 0, laggedStart, laggedStart + FRAME_SIZE_20_MS_24_KHZ)

        // Spectral features (silence detection inside).
        val isSilence = spectralFeaturesExtractor.checkSilenceComputeFeatures(
            referenceFrameBuf,
            laggedFrameBuf,
            higherBandsCepstrumOut,
            averageOut,
            firstDerivOut,
            secondDerivOut,
            bandsCrossCorrOut,
            variabilityOut,
        )

        if (!isSilence) {
            averageOut.copyInto(featureVector, 0)
            higherBandsCepstrumOut.copyInto(featureVector, NUM_LOWER_BANDS)
            firstDerivOut.copyInto(featureVector, NUM_BANDS)
            secondDerivOut.copyInto(featureVector, NUM_BANDS + NUM_LOWER_BANDS)
            bandsCrossCorrOut.copyInto(featureVector, NUM_BANDS + 2 * NUM_LOWER_BANDS)
            featureVector[FEATURE_VECTOR_SIZE - 1] = variabilityOut[0]
        }

        return isSilence
    }
}
