package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/**
 * Combined ERLE estimator: wraps FullBandErleEstimator, SubbandErleEstimator, and optionally
 * SignalDependentErleEstimator (when config.erle.numSections > 1).
 * Port of `erle_estimator.rs`.
 */
internal class ErleEstimator(
    private val startupPhaseLengthBlocks: Int,
    config: EchoCanceller3Config,
    numCaptureChannels: Int,
) {
    private val fullbandErleEstimator = FullBandErleEstimator(config.erle, numCaptureChannels)
    private val subbandErleEstimator = SubbandErleEstimator(config, numCaptureChannels)
    private val signalDependentErleEstimator: SignalDependentErleEstimator? =
        if (config.erle.numSections > 1) SignalDependentErleEstimator(config, numCaptureChannels)
        else null
    private var blocksSinceReset: Int = 0

    init { reset(delayChange = true) }

    fun reset(delayChange: Boolean) {
        fullbandErleEstimator.reset()
        subbandErleEstimator.reset()
        signalDependentErleEstimator?.reset()
        if (delayChange) blocksSinceReset = 0
    }

    fun update(
        renderBuffer: RenderBuffer,
        filterFrequencyResponses: Array<Array<FloatArray>>,
        avgRenderSpectrumWithReverb: FloatArray,
        captureSpectra: Array<FloatArray>,
        subtractorSpectra: Array<FloatArray>,
        convergedFilters: BooleanArray,
    ) {
        blocksSinceReset++
        if (blocksSinceReset < startupPhaseLengthBlocks) return

        subbandErleEstimator.update(
            avgRenderSpectrumWithReverb,
            captureSpectra,
            subtractorSpectra,
            convergedFilters,
        )

        signalDependentErleEstimator?.update(
            renderBuffer,
            filterFrequencyResponses,
            avgRenderSpectrumWithReverb,
            captureSpectra,
            subtractorSpectra,
            subbandErleEstimator.erle(),
            convergedFilters,
        )

        fullbandErleEstimator.update(
            avgRenderSpectrumWithReverb,
            captureSpectra,
            subtractorSpectra,
            convergedFilters,
        )
    }

    fun erle(): Array<FloatArray> =
        signalDependentErleEstimator?.erle() ?: subbandErleEstimator.erle()

    fun erleOnsets(): Array<FloatArray> = subbandErleEstimator.erleOnsets()

    fun fullbandErleLog2(): Float = fullbandErleEstimator.fullbandErleLog2()

    fun getInstLinearQualityEstimates(): Array<Float?> =
        fullbandErleEstimator.getLinearQualityEstimates()
}
