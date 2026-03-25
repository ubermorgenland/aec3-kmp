package land.ubermorgen.aec3.audioprocessing.aec3

enum class DelayEstimateQuality { Coarse, Refined }

data class DelayEstimate(
    val quality: DelayEstimateQuality,
    val delay: Int,
    val blocksSinceLastChange: Int = 0,
    val blocksSinceLastUpdate: Int = 0,
)
