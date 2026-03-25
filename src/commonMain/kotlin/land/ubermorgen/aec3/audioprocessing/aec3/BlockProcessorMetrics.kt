package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.METRICS_REPORTING_INTERVAL_BLOCKS

enum class RenderUnderrunCategory { None, Few, Several, Many, Constant }
enum class RenderOverrunCategory  { None, Few, Several, Many, Constant }

/** Tracks render buffer underrun/overrun statistics per reporting interval. Port of `block_processor_metrics.rs`. */
internal class BlockProcessorMetrics {
    private var captureBlockCounter = 0
    var metricsReported = false
        private set
    private var renderBufferUnderruns = 0
    private var renderBufferOverruns = 0
    private var bufferRenderCalls = 0
    var lastUnderrunCategory: RenderUnderrunCategory? = null
        private set
    var lastOverrunCategory: RenderOverrunCategory? = null
        private set

    fun updateCapture(underrun: Boolean) {
        captureBlockCounter++
        if (underrun) renderBufferUnderruns++
        if (captureBlockCounter == METRICS_REPORTING_INTERVAL_BLOCKS) {
            metricsReported = true
            lastUnderrunCategory = categorizeUnderruns()
            lastOverrunCategory = categorizeOverruns()
            resetMetrics()
            captureBlockCounter = 0
        } else {
            metricsReported = false
        }
    }

    fun updateRender(overrun: Boolean) {
        bufferRenderCalls++
        if (overrun) renderBufferOverruns++
    }

    private fun resetMetrics() {
        renderBufferUnderruns = 0; renderBufferOverruns = 0; bufferRenderCalls = 0
    }

    private fun categorizeUnderruns(): RenderUnderrunCategory = when {
        renderBufferUnderruns == 0                              -> RenderUnderrunCategory.None
        renderBufferUnderruns > (captureBlockCounter shr 1)    -> RenderUnderrunCategory.Constant
        renderBufferUnderruns > 100                             -> RenderUnderrunCategory.Many
        renderBufferUnderruns > 10                              -> RenderUnderrunCategory.Several
        else                                                    -> RenderUnderrunCategory.Few
    }

    private fun categorizeOverruns(): RenderOverrunCategory = when {
        renderBufferOverruns == 0                               -> RenderOverrunCategory.None
        renderBufferOverruns > (bufferRenderCalls shr 1)       -> RenderOverrunCategory.Constant
        renderBufferOverruns > 100                              -> RenderOverrunCategory.Many
        renderBufferOverruns > 10                               -> RenderOverrunCategory.Several
        else                                                    -> RenderOverrunCategory.Few
    }
}
