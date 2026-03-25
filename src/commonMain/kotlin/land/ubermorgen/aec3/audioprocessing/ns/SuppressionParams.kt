package land.ubermorgen.aec3.audioprocessing.ns

/**
 * Wiener filter suppression parameters derived from SuppressionLevel.
 * Port of `ns/suppression_params.rs`.
 */
internal data class SuppressionParams(
    val overSubtractionFactor: Float,
    val minimumAttenuatingGain: Float,
    val useAttenuationAdjustment: Boolean,
) {
    companion object {
        fun new(level: SuppressionLevel): SuppressionParams = when (level) {
            SuppressionLevel.K6dB  -> SuppressionParams(1.0f,   0.5f,   false)
            SuppressionLevel.K12dB -> SuppressionParams(1.0f,   0.25f,  true)
            SuppressionLevel.K18dB -> SuppressionParams(1.1f,   0.125f, true)
            SuppressionLevel.K21dB -> SuppressionParams(1.25f,  0.09f,  true)
        }
    }
}
