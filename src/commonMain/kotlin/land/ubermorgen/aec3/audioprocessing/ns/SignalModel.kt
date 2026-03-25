package land.ubermorgen.aec3.audioprocessing.ns

/**
 * Current signal model state updated per analysis frame.
 * Port of `ns/signal_model.rs`.
 */
internal class SignalModel {
    var lrt: Float = LRT_FEATURE_THR
    var spectralDiff: Float = 0.5f
    var spectralFlatness: Float = 0.5f
    val avgLogLrt: FloatArray = FloatArray(FFT_SIZE_BY_2_PLUS_1)
}
