package land.ubermorgen.aec3.audioprocessing.ns

/**
 * Prior signal model parameters updated by PriorSignalModelEstimator.
 * Port of `ns/prior_signal_model.rs`.
 */
internal class PriorSignalModel {
    var lrt: Float = LRT_FEATURE_THR
    var flatnessThreshold: Float = 0.5f
    var templateDiffThreshold: Float = 0.5f
    var lrtWeighting: Float = 1.0f
    var flatnessWeighting: Float = 0.0f
    var differenceWeighting: Float = 0.0f
}
