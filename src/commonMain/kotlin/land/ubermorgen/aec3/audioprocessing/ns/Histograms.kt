package land.ubermorgen.aec3.audioprocessing.ns

/**
 * Feature histograms used by PriorSignalModelEstimator.
 * Port of `ns/histograms.rs`.
 */
internal class Histograms {
    companion object {
        const val HISTOGRAM_SIZE = 1000
    }

    val lrt = IntArray(HISTOGRAM_SIZE)
    val spectralFlatness = IntArray(HISTOGRAM_SIZE)
    val spectralDiff = IntArray(HISTOGRAM_SIZE)

    fun clear() {
        lrt.fill(0)
        spectralFlatness.fill(0)
        spectralDiff.fill(0)
    }

    data class Features(
        val lrtValue: Float,
        val spectralFlatnessValue: Float,
        val spectralDiffValue: Float,
    )

    fun update(features: Features) {
        val lrtBin = (features.lrtValue / BIN_SIZE_LRT).toInt().coerceIn(0, HISTOGRAM_SIZE - 1)
        lrt[lrtBin]++

        val flatBin = (features.spectralFlatnessValue / BIN_SIZE_SPEC_FLAT).toInt()
            .coerceIn(0, HISTOGRAM_SIZE - 1)
        spectralFlatness[flatBin]++

        val diffBin = (features.spectralDiffValue / BIN_SIZE_SPEC_DIFF).toInt()
            .coerceIn(0, HISTOGRAM_SIZE - 1)
        spectralDiff[diffBin]++
    }
}
