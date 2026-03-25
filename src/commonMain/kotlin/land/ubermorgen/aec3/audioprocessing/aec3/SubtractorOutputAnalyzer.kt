package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE

/** Analyzes subtractor output to determine convergence/divergence. Port of `subtractor_output_analyzer.rs`. */
internal class SubtractorOutputAnalyzer(numCaptureChannels: Int) {
    private val filtersConverged = BooleanArray(numCaptureChannels)

    fun convergedFilters(): BooleanArray = filtersConverged

    fun update(
        subtractorOutput: List<SubtractorOutput>,
        anyFilterConverged: BooleanWrapper,
        anyCoarseFilterConverged: BooleanWrapper,
        allFiltersDiverged: BooleanWrapper,
    ) {
        anyFilterConverged.value = false
        anyCoarseFilterConverged.value = false
        allFiltersDiverged.value = true

        for (ch in subtractorOutput.indices) {
            val out = subtractorOutput[ch]
            val y2 = out.y2
            val e2Main = out.e2Main
            val e2Shadow = out.e2Shadow

            val convergenceThreshold = 50f * 50f * BLOCK_SIZE
            val convergenceThresholdLowLevel = 20f * 20f * BLOCK_SIZE
            val mainConverged = e2Main < 0.5f * y2 && y2 > convergenceThreshold
            val shadowConverged = e2Shadow < 0.05f * y2 && y2 > convergenceThreshold
            val shadowConvergedRelaxed = e2Shadow < 0.3f * y2 && y2 > convergenceThresholdLowLevel
            val minE2 = minOf(e2Main, e2Shadow)
            val diverged = minE2 > 1.5f * y2 && y2 > 30f * 30f * BLOCK_SIZE

            filtersConverged[ch] = mainConverged || shadowConverged
            if (filtersConverged[ch]) anyFilterConverged.value = true
            if (shadowConvergedRelaxed) anyCoarseFilterConverged.value = true
            if (!diverged) allFiltersDiverged.value = false
        }
    }

    fun handleEchoPathChange() = filtersConverged.fill(false)
}

/** Mutable boolean wrapper for out-parameter emulation. */
class BooleanWrapper(var value: Boolean = false)
