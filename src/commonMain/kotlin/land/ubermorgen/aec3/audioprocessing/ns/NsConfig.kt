package land.ubermorgen.aec3.audioprocessing.ns

enum class SuppressionLevel { K6dB, K12dB, K18dB, K21dB }

data class NsConfig(
    val targetLevel: SuppressionLevel = SuppressionLevel.K12dB,
    val analyzeLinearAecOutputWhenAvailable: Boolean = false,
)
