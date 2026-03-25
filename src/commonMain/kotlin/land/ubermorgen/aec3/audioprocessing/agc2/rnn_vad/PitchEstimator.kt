package land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad

import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.BUF_SIZE_24_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.MAX_PITCH_48_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.NUM_LAGS_12_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.REFINE_NUM_LAGS_24_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.BUF_SIZE_12_KHZ

/**
 * Pitch estimator built on top of pitch-search internals.
 * Port of `rnn_vad/pitch_search.rs`.
 */
internal class PitchEstimator {

    private var lastPitch48khz = PitchInfo(0, 0f)
    private val autoCorrelationCalculator = AutoCorrelationCalculator()
    private val yEnergy24khz = FloatArray(REFINE_NUM_LAGS_24_KHZ)
    private val pitchBuffer12khz = FloatArray(BUF_SIZE_12_KHZ)
    private val autoCorrelation12khz = FloatArray(NUM_LAGS_12_KHZ)

    /**
     * Estimates pitch period at 48 kHz from the 24 kHz LP-residual pitch buffer.
     * Returns the period in inverted-lag-at-48-kHz units.
     */
    fun estimate(pitchBuffer: FloatArray): Int {
        require(pitchBuffer.size == BUF_SIZE_24_KHZ)

        // Initial pitch search at 12 kHz.
        decimate2x(pitchBuffer, pitchBuffer12khz)
        autoCorrelationCalculator.computeOnPitchBuffer(pitchBuffer12khz, autoCorrelation12khz)
        val pitchPeriods12khz = computePitchPeriod12khz(pitchBuffer12khz, autoCorrelation12khz)

        // Scale inverted lags from 12 kHz to 24 kHz.
        val pitchPeriods24khz = CandidatePitchPeriods(
            best = pitchPeriods12khz.best * 2,
            secondBest = pitchPeriods12khz.secondBest * 2,
        )

        // Refine from 12 kHz to 48 kHz.
        computeSlidingFrameSquareEnergies24khz(pitchBuffer, yEnergy24khz)
        val pitchLag48khz = computePitchPeriod48khz(pitchBuffer, yEnergy24khz, pitchPeriods24khz)

        lastPitch48khz = computeExtendedPitchPeriod48khz(
            pitchBuffer,
            yEnergy24khz,
            MAX_PITCH_48_KHZ - pitchLag48khz,
            lastPitch48khz,
        )
        return lastPitch48khz.period
    }
}
