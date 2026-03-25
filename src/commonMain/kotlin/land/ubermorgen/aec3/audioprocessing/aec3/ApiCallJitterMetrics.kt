package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.NUM_BLOCKS_PER_SECOND

/** Tracks jitter in render/capture API call interleaving. Port of `api_call_jitter_metrics.rs`. */
internal class ApiCallJitterMetrics {
    inner class Jitter {
        var min: Int = Int.MAX_VALUE
            private set
        var max: Int = 0
            private set

        fun update(n: Int) { if (n < min) min = n; if (n > max) max = n }
        fun reset() { min = Int.MAX_VALUE; max = 0 }
    }

    private val renderJitter_ = Jitter()
    private val captureJitter_ = Jitter()
    private var numApiCallsInARow = 0
    private var framesSinceLastReport = 0
    private var lastCallWasRender = false
    private var properCallObserved = false

    fun renderJitter(): Jitter = renderJitter_
    fun captureJitter(): Jitter = captureJitter_

    fun reportRenderCall() {
        if (!lastCallWasRender) {
            if (properCallObserved) captureJitter_.update(numApiCallsInARow)
            numApiCallsInARow = 0
        }
        numApiCallsInARow++
        lastCallWasRender = true
    }

    fun reportCaptureCall() {
        if (lastCallWasRender) {
            if (properCallObserved) renderJitter_.update(numApiCallsInARow)
            numApiCallsInARow = 0
            properCallObserved = true
        }
        numApiCallsInARow++
        lastCallWasRender = false
        if (properCallObserved) {
            framesSinceLastReport++
            if (timeToReportMetrics(framesSinceLastReport)) {
                framesSinceLastReport = 0
                reset()
            }
        }
    }

    fun willReportMetricsAtNextCapture(): Boolean = timeToReportMetrics(framesSinceLastReport + 1)

    private fun reset() {
        renderJitter_.reset(); captureJitter_.reset()
        numApiCallsInARow = 0; framesSinceLastReport = 0
        lastCallWasRender = false; properCallObserved = false
    }

    private fun timeToReportMetrics(frames: Int): Boolean = frames == 10 * NUM_BLOCKS_PER_SECOND
}
