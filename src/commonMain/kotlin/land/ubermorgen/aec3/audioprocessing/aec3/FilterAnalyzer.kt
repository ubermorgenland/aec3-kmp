package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE_LOG2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.NUM_BLOCKS_PER_SECOND
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.getTimeDomainLength
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Analyses the time-domain linear filter to detect peak position, gain, and consistency.
 * Port of `filter_analyzer.rs`.
 */
internal class FilterAnalyzer(config: EchoCanceller3Config, numCaptureChannels: Int) {
    private val boundedErl: Boolean = config.epStrength.boundedErl
    private val defaultGain: Float = config.epStrength.defaultGain
    private val hHighpass: Array<FloatArray> = Array(numCaptureChannels) {
        FloatArray(getTimeDomainLength(config.filter.main.lengthBlocks))
    }
    private var blocksSinceReset = 0
    private val region = FilterRegion()
    private val states: Array<FilterAnalysisState> = Array(numCaptureChannels) { FilterAnalysisState(config) }
    private val filterDelaysBlocks_: IntArray = IntArray(numCaptureChannels)
    private var minFilterDelayBlocks_: Int = 0

    init { reset() }

    fun reset() {
        blocksSinceReset = 0; region.reset()
        for (state in states) {
            state.peakIndex = 0; state.gain = defaultGain
            state.consistentEstimate = false; state.consistentFilterDetector.reset()
        }
        filterDelaysBlocks_.fill(0); minFilterDelayBlocks_ = 0
    }

    fun filterDelaysBlocks(): IntArray = filterDelaysBlocks_
    fun minFilterDelayBlocks(): Int = minFilterDelayBlocks_
    fun filterLengthBlocks(): Int = states[0].filterLengthBlocks
    fun adjustedFilters(): Array<FloatArray> = hHighpass

    fun update(
        filtersTimeDomain: List<FloatArray>,
        renderBuffer: RenderBuffer,
        anyFilterConsistent: BooleanWrapper,
        maxEchoPathGain: FloatWrapper,
    ) {
        blocksSinceReset++
        setRegionToAnalyze(filtersTimeDomain[0].size)
        analyzeRegion(filtersTimeDomain, renderBuffer)

        var anyConsistent = states[0].consistentEstimate
        var gain = states[0].gain
        var minDelay = filterDelaysBlocks_[0]
        for (ch in 1 until states.size) {
            anyConsistent = anyConsistent || states[ch].consistentEstimate
            gain = maxOf(gain, states[ch].gain)
            minDelay = min(minDelay, filterDelaysBlocks_[ch])
        }
        minFilterDelayBlocks_ = minDelay
        anyFilterConsistent.value = anyConsistent
        maxEchoPathGain.value = gain
    }

    fun setRegionToAnalyze(filterSize: Int) {
        region.advance(filterSize, BLOCK_SIZE * FilterRegion.NUMBER_BLOCKS_TO_UPDATE)
    }

    private fun analyzeRegion(filtersTimeDomain: List<FloatArray>, renderBuffer: RenderBuffer) {
        preprocessFilters(filtersTimeDomain)
        for (ch in states.indices) {
            val state = states[ch]; val hHp = hHighpass[ch]
            state.peakIndex = findPeakIndex(hHp, state.peakIndex, region.startSample, region.endSample)
            filterDelaysBlocks_[ch] = state.peakIndex shr BLOCK_SIZE_LOG2
            updateFilterGain(boundedErl, blocksSinceReset, hHp, state)
            state.filterLengthBlocks = filtersTimeDomain[ch].size / BLOCK_SIZE
            val blockOffset = -(filterDelaysBlocks_[ch])
            val renderBlock = renderBuffer.block(blockOffset)[0]
            state.consistentEstimate = state.consistentFilterDetector.detect(
                hHp, region, renderBlock, state.peakIndex, filterDelaysBlocks_[ch]
            )
        }
    }

    private fun updateFilterGain(boundedErl: Boolean, blocksSinceReset: Int, filter: FloatArray, state: FilterAnalysisState) {
        val sufficientTime = blocksSinceReset > 5 * NUM_BLOCKS_PER_SECOND
        if (sufficientTime && state.consistentEstimate) {
            state.gain = abs(filter[state.peakIndex])
        } else if (state.gain != 0f) {
            state.gain = maxOf(state.gain, abs(filter[state.peakIndex]))
        }
        if (boundedErl && state.gain != 0f) state.gain = maxOf(state.gain, 0.01f)
    }

    private fun preprocessFilters(filtersTimeDomain: List<FloatArray>) {
        val h = floatArrayOf(0.7929742f, -0.36072128f, -0.47047766f)
        for (ch in hHighpass.indices) {
            val hHp = hHighpass[ch]; val filter = filtersTimeDomain[ch]
            val start = region.startSample; val end = region.endSample
            if (hHp.size < filter.size) hHighpass[ch] = FloatArray(filter.size).also { filter.copyInto(it, 0, 0, hHighpass[ch].size) }
            for (k in start..end) hHp[k] = 0f
            val begin = max(h.size - 1, start)
            for (k in begin..end) {
                var acc = 0f
                for (j in h.indices) acc += filter[k - j] * h[j]
                hHighpass[ch][k] = acc
            }
        }
    }

    private fun findPeakIndex(filter: FloatArray, peakIndex: Int, start: Int, end: Int): Int {
        var maxVal = filter[peakIndex] * filter[peakIndex]
        var peak = peakIndex
        for (k in start..end) {
            val v = filter[k] * filter[k]
            if (v > maxVal) { maxVal = v; peak = k }
        }
        return peak
    }

    // ── Inner classes ───────────────────────────────────────────────────────

    private class FilterRegion {
        companion object { const val NUMBER_BLOCKS_TO_UPDATE = 1 }
        var startSample = 0; var endSample = 0

        fun reset() { startSample = 0; endSample = 0 }
        fun advance(filterSize: Int, span: Int) {
            if (filterSize == 0) { reset(); return }
            startSample = if (endSample >= filterSize - 1) 0 else endSample + 1
            endSample = min(startSample + span - 1, filterSize - 1)
        }
    }

    private class FilterAnalysisState(config: EchoCanceller3Config) {
        var gain: Float = 0f
        var peakIndex: Int = 0
        var filterLengthBlocks: Int = config.filter.mainInitial.lengthBlocks
        var consistentEstimate: Boolean = false
        val consistentFilterDetector: ConsistentFilterDetector = ConsistentFilterDetector(config)
    }

    private class ConsistentFilterDetector(config: EchoCanceller3Config) {
        private val activeRenderThreshold: Float =
            config.renderLevels.activeRenderLimit * config.renderLevels.activeRenderLimit * FFT_LENGTH_BY_2
        private var significantPeak = false
        private var filterFloorAccum = 0f
        private var filterSecondaryPeak = 0f
        private var filterFloorLowLimit = 0; private var filterFloorHighLimit = 0
        private var consistentEstimateCounter = 0; private var consistentDelayReference = -10

        fun reset() {
            significantPeak = false; filterFloorAccum = 0f; filterSecondaryPeak = 0f
            filterFloorLowLimit = 0; filterFloorHighLimit = 0
            consistentEstimateCounter = 0; consistentDelayReference = -10
        }

        fun detect(filter: FloatArray, region: FilterRegion, xBlock: Array<FloatArray>, peakIndex: Int, delayBlocks: Int): Boolean {
            if (region.startSample == 0) {
                filterFloorAccum = 0f; filterSecondaryPeak = 0f
                filterFloorLowLimit = if (peakIndex < 64) 0 else peakIndex - 64
                val highCap = (filter.size - 129).coerceAtLeast(0)
                filterFloorHighLimit = if (peakIndex > highCap) 0 else peakIndex + 128
            }
            val lowStop = min(region.endSample + 1, filterFloorLowLimit)
            if (region.startSample < lowStop) {
                for (k in region.startSample until lowStop) {
                    val v = abs(filter[k]); filterFloorAccum += v; if (v > filterSecondaryPeak) filterSecondaryPeak = v
                }
            }
            val highStart = max(filterFloorHighLimit, region.startSample)
            if (highStart <= region.endSample) {
                for (k in highStart..region.endSample) {
                    val v = abs(filter[k]); filterFloorAccum += v; if (v > filterSecondaryPeak) filterSecondaryPeak = v
                }
            }
            if (region.endSample == filter.size - 1) {
                val denom = (filterFloorLowLimit + filter.size - filterFloorHighLimit).toFloat()
                val filterFloor = if (denom > 0f) filterFloorAccum / denom else 0f
                val absPeak = abs(filter[peakIndex])
                significantPeak = absPeak > 10f * filterFloor && absPeak > 2f * filterSecondaryPeak
            }
            if (significantPeak) {
                val activeRender = xBlock.any { ch -> ch.fold(0f) { acc, x -> acc + x * x } > activeRenderThreshold }
                if (consistentDelayReference == delayBlocks) {
                    if (activeRender) consistentEstimateCounter++
                } else { consistentEstimateCounter = 0; consistentDelayReference = delayBlocks }
            }
            return consistentEstimateCounter.toFloat() > 1.5f * NUM_BLOCKS_PER_SECOND
        }
    }
}

/** Mutable Float wrapper for out-parameter emulation. */
class FloatWrapper(var value: Float = 0f)
