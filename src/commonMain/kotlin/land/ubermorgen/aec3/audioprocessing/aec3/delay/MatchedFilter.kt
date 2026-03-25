package land.ubermorgen.aec3.audioprocessing.aec3.delay

import land.ubermorgen.aec3.audioprocessing.aec3.DownsampledRenderBuffer
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import kotlin.math.abs

/** Per-filter lag estimate. Port of `LagEstimate` in `matched_filter.rs`. */
data class LagEstimate(
    val accuracy: Float = 0f,
    val reliable: Boolean = false,
    val lag: Int = 0,
    val updated: Boolean = false,
)

/**
 * Time-domain NLMS matched filter for render/capture delay estimation.
 * Port of `matched_filter.rs`.
 */
internal class MatchedFilter(
    private val subBlockSize: Int,
    windowSizeSubBlocks: Int,
    numMatchedFilters: Int,
    alignmentShiftSubBlocks: Int,
    private val excitationLimit: Float,
    private val smoothing: Float,
    private val matchingFilterThreshold: Float,
) {
    private val filterLength: Int = windowSizeSubBlocks * subBlockSize
    private val filterIntraLagShift: Int = alignmentShiftSubBlocks * subBlockSize
    private val filters: Array<FloatArray> = Array(numMatchedFilters) { FloatArray(filterLength) }
    private val lagEstimates_: Array<LagEstimate> = Array(numMatchedFilters) { LagEstimate() }

    init {
        require(subBlockSize > 0 && subBlockSize % 4 == 0 && BLOCK_SIZE % subBlockSize == 0)
        require(windowSizeSubBlocks > 0)
    }

    fun reset() {
        for (f in filters) f.fill(0f)
        for (i in lagEstimates_.indices) lagEstimates_[i] = LagEstimate()
    }

    fun lagEstimates(): Array<LagEstimate> = lagEstimates_

    fun maxFilterLag(): Int =
        if (filters.isEmpty()) 0 else filters.size * filterIntraLagShift + filterLength

    fun update(renderBuffer: DownsampledRenderBuffer, capture: FloatArray) {
        if (filters.isEmpty()) return
        val renderSamples = renderBuffer.buffer
        val x2SumThreshold = filterLength.toFloat() * excitationLimit * excitationLimit
        val errorSumAnchor = capture.fold(0f) { acc, v -> acc + v * v }
        val bufSize = renderSamples.size
        var alignmentShift = 0

        for (index in filters.indices) {
            var start = (renderBuffer.read + alignmentShift + subBlockSize - 1) % bufSize
            val result = matchedFilterCore(start, x2SumThreshold, smoothing, renderSamples, capture, filters[index])

            val peakIdx = detectPeak(filters[index])
            val absoluteLag = peakIdx + alignmentShift
            val reliable = peakIdx > 2
                && peakIdx + 10 < filterLength
                && result.errorSum < matchingFilterThreshold * errorSumAnchor

            lagEstimates_[index] = LagEstimate(
                accuracy = errorSumAnchor - result.errorSum,
                reliable = reliable,
                lag = absoluteLag,
                updated = result.filtersUpdated,
            )
            alignmentShift += filterIntraLagShift
        }
    }

    private fun detectPeak(filter: FloatArray): Int {
        var maxVal = 0f; var maxIdx = 0
        for (i in filter.indices) {
            val v = abs(filter[i])
            if (v > maxVal) { maxVal = v; maxIdx = i }
        }
        return maxIdx
    }

    private class CoreResult(val filtersUpdated: Boolean, val errorSum: Float)

    private fun matchedFilterCore(
        xStartIndex: Int,
        x2SumThreshold: Float,
        smoothing: Float,
        x: FloatArray,
        y: FloatArray,
        h: FloatArray,
    ): CoreResult {
        var filtersUpdated = false
        var errorSum = 0f
        var xStart = xStartIndex
        val xLen = x.size

        for (ySample in y) {
            var x2Sum = 0f; var s = 0f
            var xi = xStart
            for (hk in h) {
                val xk = x[xi]
                x2Sum += xk * xk
                s += hk * xk
                xi = if (xi + 1 < xLen) xi + 1 else 0
            }
            val error = ySample - s
            val saturated = ySample >= 32_000f || ySample <= -32_000f
            errorSum += error * error

            if (x2Sum > x2SumThreshold && !saturated) {
                val alpha = smoothing * error / x2Sum
                xi = xStart
                for (k in h.indices) {
                    h[k] += alpha * x[xi]
                    xi = if (xi + 1 < xLen) xi + 1 else 0
                }
                filtersUpdated = true
            }
            xStart = if (xStart > 0) xStart - 1 else xLen - 1
        }
        return CoreResult(filtersUpdated, errorSum)
    }
}
