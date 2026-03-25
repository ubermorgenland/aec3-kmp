package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/** Trait for nearend detectors used by SuppressionGain. Port of `nearend_detector.rs`. */
internal interface NearendDetector {
    fun isNearendState(): Boolean
    fun update(
        nearendSpectrum: Array<FloatArray>,
        residualEchoSpectrum: Array<FloatArray>,
        comfortNoiseSpectrum: Array<FloatArray>,
        initialState: Boolean,
    )
}
