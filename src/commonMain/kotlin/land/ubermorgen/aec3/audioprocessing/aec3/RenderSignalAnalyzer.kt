package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import kotlin.math.min

/**
 * Analyses the render signal to identify narrow-band components.
 * Port of `render_signal_analyzer.rs`.
 */
internal class RenderSignalAnalyzer(config: EchoCanceller3Config) {
    private companion object {
        const val COUNTER_THRESHOLD = 5
    }

    private val strongPeakFreezeDuration: Int = config.filter.main.lengthBlocks
    private val narrowBandCounters = IntArray(FFT_LENGTH_BY_2 - 1)
    private var narrowPeakBand: Int? = null
    private var narrowPeakCounter: Int = 0

    fun update(renderBuffer: RenderBuffer, delayPartitions: Int?) {
        identifySmallNarrowBandRegions(renderBuffer, delayPartitions)
        identifyStrongNarrowBandComponent(renderBuffer)
    }

    fun poorSignalExcitation(): Boolean = narrowBandCounters.any { it > 10 }

    fun narrowPeakBand(): Int? = narrowPeakBand

    fun maskRegionsAroundNarrowBands(v: FloatArray) {
        if (narrowBandCounters[0] > COUNTER_THRESHOLD) {
            v[0] = 0f; v[1] = 0f
        }
        for (k in 2 until FFT_LENGTH_BY_2 - 1) {
            if (narrowBandCounters[k - 1] > COUNTER_THRESHOLD) {
                v[k - 2] = 0f; v[k - 1] = 0f; v[k] = 0f; v[k + 1] = 0f; v[k + 2] = 0f
            }
        }
        if (narrowBandCounters[FFT_LENGTH_BY_2 - 2] > COUNTER_THRESHOLD) {
            v[FFT_LENGTH_BY_2 - 1] = 0f; v[FFT_LENGTH_BY_2] = 0f
        }
    }

    private fun identifySmallNarrowBandRegions(renderBuffer: RenderBuffer, delayPartitions: Int?) {
        if (delayPartitions == null) {
            narrowBandCounters.fill(0); return
        }
        val channelCounters = IntArray(FFT_LENGTH_BY_2 - 1)
        val spectra = renderBuffer.spectrum(-(delayPartitions))
        for (spectrum in spectra) {
            for (k in 1 until FFT_LENGTH_BY_2) {
                if (spectrum[k] > 3f * maxOf(spectrum[k - 1], spectrum[k + 1])) {
                    channelCounters[k - 1]++
                }
            }
        }
        for (k in 1 until FFT_LENGTH_BY_2) {
            narrowBandCounters[k - 1] = if (channelCounters[k - 1] > 0) narrowBandCounters[k - 1] + 1 else 0
        }
    }

    private fun identifyStrongNarrowBandComponent(renderBuffer: RenderBuffer) {
        narrowPeakBand?.let {
            narrowPeakCounter++
            if (narrowPeakCounter > strongPeakFreezeDuration) narrowPeakBand = null
        }

        val xLatest = renderBuffer.block(0)
        var maxPeakLevel = 0f
        val spectra = renderBuffer.spectrum(0)
        for (channel in spectra.indices) {
            val spectrum = spectra[channel]
            var peakBin = 0; var peakValue = spectrum[0]
            for (k in spectrum.indices) {
                if (spectrum[k] > peakValue) { peakValue = spectrum[k]; peakBin = k }
            }

            var nonPeakPower = 0f
            val startLeft = (peakBin - 14).coerceAtLeast(0)
            val endLeft = (peakBin - 4).coerceAtLeast(0)
            for (k in startLeft until endLeft) nonPeakPower = maxOf(nonPeakPower, spectrum[k])
            val startRight = peakBin + 5
            val endRight = min(peakBin + 15, FFT_LENGTH_BY_2_PLUS_1)
            for (k in startRight until endRight) nonPeakPower = maxOf(nonPeakPower, spectrum[k])

            var maxAbs = xLatest[0][channel].fold(0f) { acc, s -> maxOf(acc, kotlin.math.abs(s)) }
            if (xLatest.size > 1) {
                val band = xLatest[1][channel]
                maxAbs = maxOf(maxAbs, band.fold(0f) { acc, s -> maxOf(acc, kotlin.math.abs(s)) })
            }

            val peakLevel = spectrum[peakBin]
            if (peakBin > 0 && maxAbs > 100f && peakLevel > 100f * nonPeakPower) {
                if (peakLevel > maxPeakLevel) {
                    maxPeakLevel = peakLevel
                    narrowPeakBand = peakBin
                    narrowPeakCounter = 0
                }
            }
        }
    }
}
