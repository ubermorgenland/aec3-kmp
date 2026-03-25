package land.ubermorgen.aec3.audioprocessing.agc2

import kotlin.math.roundToInt

/**
 * Input volume stats reporter mirrored from WebRTC AGC2.
 * Port of `agc2/input_volume_stats_reporter.rs`.
 *
 * Note: The Rust implementation uses global static histograms (Mutex<BTreeMap>).
 * In Kotlin we keep histograms per-instance only, as multiplatform global state is
 * better avoided.
 */
internal enum class InputVolumeType {
    Applied,
    Recommended,
}

internal data class VolumeUpdateStats(
    var numDecreases: Int = 0,
    var numIncreases: Int = 0,
    var sumDecreases: Int = 0,
    var sumIncreases: Int = 0,
)

private class HistogramSamples {
    val samples: MutableMap<Int, Int> = sortedMapOf()

    fun add(value: Int) {
        samples[value] = (samples[value] ?: 0) + 1
    }

    fun asPairs(): List<Pair<Int, Int>> = samples.entries.map { Pair(it.key, it.value) }
}

private class Histograms {
    val onVolumeChange = HistogramSamples()
    val decreaseRate = HistogramSamples()
    val decreaseAverage = HistogramSamples()
    val increaseRate = HistogramSamples()
    val increaseAverage = HistogramSamples()
    val updateRate = HistogramSamples()
    val updateAverage = HistogramSamples()
}

internal class InputVolumeStatsReporter(
    @Suppress("UNUSED_PARAMETER") inputVolumeType: InputVolumeType,
) {
    companion object {
        private const val FRAMES_IN_60_SECONDS = 6000
        private const val MIN_INPUT_VOLUME = 0
        private const val MAX_INPUT_VOLUME = 255
        private const val MAX_UPDATE = MAX_INPUT_VOLUME - MIN_INPUT_VOLUME

        private fun computeAverageUpdate(sumUpdates: Int, numUpdates: Int): Int {
            check(sumUpdates >= 0)
            check(sumUpdates <= MAX_UPDATE * FRAMES_IN_60_SECONDS)
            check(numUpdates >= 0)
            check(numUpdates <= FRAMES_IN_60_SECONDS)
            if (numUpdates == 0) return 0
            return (sumUpdates.toFloat() / numUpdates.toFloat()).roundToInt()
        }
    }

    private var volumeUpdateStats = VolumeUpdateStats()
    private val histograms = Histograms()
    private var cannotLogStats = false
    private var logVolumeUpdateStatsCounter = 0
    private var previousInputVolume: Int? = null

    fun updateStatistics(inputVolume: Int) {
        if (cannotLogStats) return
        check(inputVolume in MIN_INPUT_VOLUME..MAX_INPUT_VOLUME)

        val previous = previousInputVolume
        if (previous != null && inputVolume != previous) {
            histograms.onVolumeChange.add(inputVolume)
            val volumeChange = inputVolume - previous
            if (volumeChange < 0) {
                volumeUpdateStats.numDecreases++
                volumeUpdateStats.sumDecreases -= volumeChange
            } else {
                volumeUpdateStats.numIncreases++
                volumeUpdateStats.sumIncreases += volumeChange
            }
        }

        logVolumeUpdateStatsCounter++
        if (logVolumeUpdateStatsCounter >= FRAMES_IN_60_SECONDS) {
            logVolumeUpdateStats()
            volumeUpdateStats = VolumeUpdateStats()
            logVolumeUpdateStatsCounter = 0
        }

        previousInputVolume = inputVolume
    }

    private fun logVolumeUpdateStats() {
        histograms.decreaseRate.add(volumeUpdateStats.numDecreases)
        if (volumeUpdateStats.numDecreases > 0) {
            histograms.decreaseAverage.add(
                computeAverageUpdate(volumeUpdateStats.sumDecreases, volumeUpdateStats.numDecreases)
            )
        }

        histograms.increaseRate.add(volumeUpdateStats.numIncreases)
        if (volumeUpdateStats.numIncreases > 0) {
            histograms.increaseAverage.add(
                computeAverageUpdate(volumeUpdateStats.sumIncreases, volumeUpdateStats.numIncreases)
            )
        }

        val numUpdates = volumeUpdateStats.numDecreases + volumeUpdateStats.numIncreases
        histograms.updateRate.add(numUpdates)
        if (numUpdates > 0) {
            histograms.updateAverage.add(
                computeAverageUpdate(
                    volumeUpdateStats.sumDecreases + volumeUpdateStats.sumIncreases,
                    numUpdates,
                )
            )
        }
    }

    fun volumeUpdateStats(): VolumeUpdateStats = volumeUpdateStats.copy()
}
