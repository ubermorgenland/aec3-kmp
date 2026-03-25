package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/**
 * Signal-dependent ERLE estimator (used when config.erle.numSections > 1).
 * Port of `signal_dependent_erle_estimator.rs`.
 * TODO: implement full logic — this is a placeholder that delegates to subband ERLE.
 */
internal class SignalDependentErleEstimator(
    private val config: EchoCanceller3Config,
    numCaptureChannels: Int,
) {
    private val erle_: Array<FloatArray> = Array(numCaptureChannels) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) { config.erle.min } }

    fun reset() {
        for (e in erle_) e.fill(config.erle.min)
    }

    fun erle(): Array<FloatArray> = erle_

    fun update(
        renderBuffer: RenderBuffer,
        filterFrequencyResponses: Array<Array<FloatArray>>,
        avgRenderSpectrumWithReverb: FloatArray,
        captureSpectra: Array<FloatArray>,
        subtractorSpectra: Array<FloatArray>,
        subbandErle: Array<FloatArray>,
        convergedFilters: BooleanArray,
    ) {
        // Copy subband ERLE as an approximation until full port is implemented.
        for (ch in erle_.indices) subbandErle[ch].copyInto(erle_[ch])
    }
}
