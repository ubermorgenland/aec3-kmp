package land.ubermorgen.aec3.audioprocessing.agc2

/**
 * Configuration for the adaptive digital gain controller.
 * Port of `agc2/adaptive_digital_gain_controller.rs` AdaptiveDigitalConfig.
 */
data class AdaptiveDigitalConfig(
    val maxGainDb: Float = 50.0f,
    val headroomDb: Float = 5.0f,
    val maxGainChangeDbPerSecond: Float = 6.0f,
    val maxOutputNoiseLevelDbfs: Float = -50.0f,
    val initialGainDb: Float = 15.0f,
)
