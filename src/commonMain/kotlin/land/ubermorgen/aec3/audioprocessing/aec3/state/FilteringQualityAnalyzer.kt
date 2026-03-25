package land.ubermorgen.aec3.audioprocessing.aec3.state

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.DelayEstimate
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.NUM_BLOCKS_PER_SECOND

/**
 * Tracks when linear filter estimates are usable for echo removal.
 * Port of `aec_state/filtering_quality_analyzer.rs`.
 */
internal class FilteringQualityAnalyzer(config: EchoCanceller3Config, numCaptureChannels: Int) {
    private val useLinearFilter: Boolean = config.filter.useLinearFilter
    private var overallUsableLinearEstimates = false
    private var filterUpdateBlocksSinceReset = 0
    private var filterUpdateBlocksSinceStart = 0
    private var convergenceSeen = false
    private val usableLinearFilterEstimates = BooleanArray(numCaptureChannels)

    fun reset() {
        usableLinearFilterEstimates.fill(false)
        overallUsableLinearEstimates = false
        filterUpdateBlocksSinceReset = 0
    }

    fun update(
        activeRender: Boolean,
        transparentMode: Boolean,
        saturatedCapture: Boolean,
        externalDelay: DelayEstimate?,
        anyFilterConverged: Boolean,
    ) {
        if (activeRender && !saturatedCapture) {
            filterUpdateBlocksSinceReset++
            filterUpdateBlocksSinceStart++
        }

        if (anyFilterConverged) convergenceSeen = true

        val sufficientAtStartup = filterUpdateBlocksSinceStart > 0.4f * NUM_BLOCKS_PER_SECOND
        val sufficientAtReset = sufficientAtStartup &&
            filterUpdateBlocksSinceReset > 0.2f * NUM_BLOCKS_PER_SECOND

        overallUsableLinearEstimates = sufficientAtStartup && sufficientAtReset
        overallUsableLinearEstimates = overallUsableLinearEstimates && (externalDelay != null || convergenceSeen)
        overallUsableLinearEstimates = overallUsableLinearEstimates && !transparentMode

        if (useLinearFilter) usableLinearFilterEstimates.fill(overallUsableLinearEstimates)
    }

    fun linearFilterUsable(): Boolean = overallUsableLinearEstimates
    fun usableLinearFilterOutputs(): BooleanArray = usableLinearFilterEstimates
}
