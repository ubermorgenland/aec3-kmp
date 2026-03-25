package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_LOG2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.fastApproxLog2f
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.getTimeDomainLength
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Estimates the reverb decay by analysing the adaptive filter's impulse response.
 * Port of `reverb_decay_estimator.rs`.
 */
internal class ReverbDecayEstimator(config: EchoCanceller3Config) {
    private companion object {
        const val EARLY_REVERB_MIN_SIZE_BLOCKS = 3
        const val BLOCKS_PER_SECTION = 6
        val EARLY_REVERB_FIRST_POINT: Float =
            -0.5f * BLOCKS_PER_SECTION.toFloat() * FFT_LENGTH_BY_2.toFloat() + 0.5f
    }

    private val filterLengthBlocks: Int = config.filter.main.lengthBlocks
    private val filterLengthCoefficients: Int = getTimeDomainLength(filterLengthBlocks)
    private val useAdaptiveEchoDecay: Boolean = config.epStrength.defaultLen < 0f
    private val lateReverbDecayEstimator = LateReverbLinearRegressor()
    private val earlyReverbEstimator = EarlyReverbLengthEstimator(filterLengthBlocks - EARLY_REVERB_MIN_SIZE_BLOCKS)
    private var lateReverbStart: Int = EARLY_REVERB_MIN_SIZE_BLOCKS
    private var lateReverbEnd: Int = EARLY_REVERB_MIN_SIZE_BLOCKS
    private var blockToAnalyze: Int = 0
    private var estimationRegionCandidateSize: Int = 0
    private var estimationRegionIdentified: Boolean = false
    private val previousGains: FloatArray = FloatArray(filterLengthBlocks)
    private var decay_: Float = abs(config.epStrength.defaultLen)
    private var tailGain: Float = 0f
    private var smoothingConstant: Float = 0f

    fun decay(): Float = decay_

    fun update(
        filter: FloatArray,
        filterQuality: Float?,
        filterDelayBlocks: Int,
        usableLinearFilter: Boolean,
        stationarySignal: Boolean,
    ) {
        if (stationarySignal) return
        val estimationFeasible = filterDelayBlocks > 0
            && filterDelayBlocks <= filterLengthBlocks - EARLY_REVERB_MIN_SIZE_BLOCKS - 1
            && filter.size == filterLengthCoefficients
            && usableLinearFilter
        if (!estimationFeasible) { resetDecayEstimation(); return }
        if (!useAdaptiveEchoDecay) return

        val newSmoothing = (filterQuality ?: 0f) * 0.2f
        if (newSmoothing > smoothingConstant) smoothingConstant = newSmoothing
        if (smoothingConstant == 0f) return

        if (blockToAnalyze < filterLengthBlocks) {
            analyzeFilter(filter); blockToAnalyze++
        } else {
            estimateDecay(filter, filterDelayBlocks)
        }
    }

    private fun resetDecayEstimation() {
        earlyReverbEstimator.reset()
        lateReverbDecayEstimator.reset(0)
        blockToAnalyze = 0; estimationRegionCandidateSize = 0
        estimationRegionIdentified = false; smoothingConstant = 0f
        lateReverbStart = 0; lateReverbEnd = 0
    }

    private fun estimateDecay(filter: FloatArray, peakBlock: Int) {
        blockToAnalyze = min(peakBlock + EARLY_REVERB_MIN_SIZE_BLOCKS, filterLengthBlocks - 1)
        val firstReverbGain = blockEnergyAverage(filter, blockToAnalyze)
        val hSizeBlocks = filter.size shr FFT_LENGTH_BY_2_LOG2
        tailGain = blockEnergyAverage(filter, hSizeBlocks - 1)
        val peakEnergy = blockEnergyPeak(filter, peakBlock)
        val sufficientReverbDecay = firstReverbGain > 4f * tailGain
        val validFilter = firstReverbGain > 2f * tailGain && peakEnergy < 100f
        val sizeEarlyReverb = earlyReverbEstimator.estimate()
        val sizeLateReverb = max(0, estimationRegionCandidateSize - sizeEarlyReverb)

        if (sizeLateReverb >= 5) {
            if (validFilter && lateReverbDecayEstimator.estimateAvailable()) {
                var d = 2f.pow(lateReverbDecayEstimator.estimate() * FFT_LENGTH_BY_2)
                d = d.coerceAtLeast(0.97f * decay_)
                d = d.coerceAtMost(0.95f)
                d = d.coerceAtLeast(0.02f)
                decay_ += smoothingConstant * (d - decay_)
            }
            lateReverbDecayEstimator.reset(sizeLateReverb * FFT_LENGTH_BY_2)
            lateReverbStart = min(peakBlock + EARLY_REVERB_MIN_SIZE_BLOCKS + sizeEarlyReverb, filterLengthBlocks - 1)
            lateReverbEnd = (if (estimationRegionCandidateSize > 0)
                blockToAnalyze + estimationRegionCandidateSize - 1 else blockToAnalyze)
                .coerceAtMost(filterLengthBlocks - 1)
        } else {
            lateReverbDecayEstimator.reset(0)
            lateReverbStart = 0; lateReverbEnd = 0
        }
        estimationRegionIdentified = !(validFilter && sufficientReverbDecay)
        estimationRegionCandidateSize = 0; smoothingConstant = 0f
        earlyReverbEstimator.reset()
    }

    private fun analyzeFilter(filter: FloatArray) {
        if (blockToAnalyze >= filterLengthBlocks) return
        val start = blockToAnalyze * FFT_LENGTH_BY_2
        if (start + FFT_LENGTH_BY_2 > filter.size) return
        val h2 = FloatArray(FFT_LENGTH_BY_2) { val v = filter[start + it]; v * v }
        val (adapting, aboveNoise) = analyzeBlockGain(h2, tailGain, blockToAnalyze)
        if (adapting || !aboveNoise) {
            estimationRegionIdentified = true
        } else if (!estimationRegionIdentified) {
            estimationRegionCandidateSize++
        }

        if (blockToAnalyze <= lateReverbEnd) {
            for (h2k in h2) {
                val h2Log2 = fastApproxLog2f(h2k + 1e-10f)
                if (blockToAnalyze >= lateReverbStart) lateReverbDecayEstimator.accumulate(h2Log2)
                earlyReverbEstimator.accumulate(h2Log2, smoothingConstant)
            }
        }
    }

    private fun analyzeBlockGain(block: FloatArray, floorGain: Float, blockIdx: Int): Pair<Boolean, Boolean> {
        val gain = (block.sum() / FFT_LENGTH_BY_2).coerceAtLeast(1e-32f)
        val adapting = previousGains[blockIdx] > 1.1f * gain || previousGains[blockIdx] < 0.9f * gain
        val decaying = gain > floorGain
        previousGains[blockIdx] = gain
        return Pair(adapting, decaying)
    }

    private fun blockEnergyPeak(filter: FloatArray, blockIdx: Int): Float {
        val start = blockIdx * FFT_LENGTH_BY_2
        var max = 0f
        for (k in start until start + FFT_LENGTH_BY_2) { val v = filter[k] * filter[k]; if (v > max) max = v }
        return max
    }

    private fun blockEnergyAverage(filter: FloatArray, blockIdx: Int): Float {
        val start = blockIdx * FFT_LENGTH_BY_2
        var sum = 0f
        for (k in start until start + FFT_LENGTH_BY_2) sum += filter[k] * filter[k]
        return sum / FFT_LENGTH_BY_2
    }

    // ── Inner classes ───────────────────────────────────────────────────────

    private class LateReverbLinearRegressor {
        private var nz = 0f; private var nn = 0f; private var count = 0f
        private var totalPoints = 0; private var accumulatedPoints = 0

        fun reset(numDataPoints: Int) {
            totalPoints = numDataPoints; accumulatedPoints = 0; nz = 0f
            if (numDataPoints == 0) { nn = 0f; count = 0f } else {
                nn = symmetricArithmeticSum(numDataPoints)
                count = -numDataPoints.toFloat() * 0.5f + 0.5f
            }
        }

        fun accumulate(z: Float) { nz += count * z; count += 1f; accumulatedPoints++ }
        fun estimateAvailable() = totalPoints != 0 && accumulatedPoints == totalPoints
        fun estimate() = if (nn == 0f) 0f else nz / nn

        private fun symmetricArithmeticSum(n: Int): Float {
            val nf = n.toFloat(); return nf * (nf * nf - 1f) / 12f
        }
    }

    private class EarlyReverbLengthEstimator(maxBlocks: Int) {
        private val size = (maxBlocks - BLOCKS_PER_SECTION).coerceAtLeast(0)
        private val numeratorsSmooth = FloatArray(size)
        private val numerators = FloatArray(size)
        private var coefficientsCounter = 0; private var blockCounter = 0; private var nSections = 0

        fun reset() { coefficientsCounter = 0; blockCounter = 0; nSections = 0; numerators.fill(0f) }

        fun accumulate(value: Float, smoothing: Float) {
            if (numerators.isEmpty()) { advanceCounters(); return }
            val firstSection = (blockCounter - BLOCKS_PER_SECTION + 1).coerceAtLeast(0)
            val lastSection = blockCounter.coerceAtMost(size - 1)
            val xValue = coefficientsCounter.toFloat() + EARLY_REVERB_FIRST_POINT
            val valueToInc = FFT_LENGTH_BY_2 * value
            var valueToAdd = xValue * value + (blockCounter - lastSection).toFloat() * valueToInc
            for (section in lastSection downTo firstSection) {
                numerators[section] += valueToAdd
                valueToAdd += valueToInc
            }
            if (coefficientsCounter + 1 == FFT_LENGTH_BY_2) {
                if (blockCounter + 1 >= BLOCKS_PER_SECTION) {
                    val section = blockCounter + 1 - BLOCKS_PER_SECTION
                    if (section < size) {
                        numeratorsSmooth[section] += smoothing * (numerators[section] - numeratorsSmooth[section])
                        nSections = section + 1
                    }
                }
                blockCounter++; coefficientsCounter = 0
            } else coefficientsCounter++
        }

        fun estimate(): Int {
            val numSectionsToAnalyze = 9
            if (nSections < numSectionsToAnalyze || size < numSectionsToAnalyze) return 0
            val n = BLOCKS_PER_SECTION * FFT_LENGTH_BY_2
            val nn = n.toFloat().let { it * (it * it - 1f) / 12f }
            val numerator11 = 0.13750352374993502f * nn / FFT_LENGTH_BY_2
            val numerator08 = -0.32192809488736229f * nn / FFT_LENGTH_BY_2
            val minTail = if (nSections > numSectionsToAnalyze)
                numeratorsSmooth.slice(numSectionsToAnalyze until nSections).minOrNull() ?: Float.POSITIVE_INFINITY
            else Float.POSITIVE_INFINITY
            var result = 0
            for (k in 0 until numSectionsToAnalyze) {
                val v = numeratorsSmooth[k]
                if (v > numerator11 || (v < numerator08 && v < 0.9f * minTail)) result = k
            }
            return if (result == 0) 0 else result + 1
        }

        private fun advanceCounters() {
            if (coefficientsCounter + 1 == FFT_LENGTH_BY_2) { blockCounter++; coefficientsCounter = 0 }
            else coefficientsCounter++
        }
    }
}
