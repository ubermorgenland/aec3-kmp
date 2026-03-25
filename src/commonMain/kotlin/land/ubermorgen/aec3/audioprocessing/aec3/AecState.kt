package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.NUM_BLOCKS_PER_SECOND
import land.ubermorgen.aec3.audioprocessing.aec3.state.FilterDelay
import land.ubermorgen.aec3.audioprocessing.aec3.state.FilteringQualityAnalyzer
import land.ubermorgen.aec3.audioprocessing.aec3.state.InitialState
import land.ubermorgen.aec3.audioprocessing.aec3.state.SaturationDetector
import land.ubermorgen.aec3.audioprocessing.aec3.state.TransparentMode

/**
 * Top-level AEC3 state machine. Owns all estimators and sub-state components.
 * Port of `aec_state.rs`.
 */
internal class AecState(
    private val config: EchoCanceller3Config,
    private val numCaptureChannels: Int,
) : EchoRemoverMetricsAecState {

    private val initialState = InitialState(config)
    private val delayState = FilterDelay(config, numCaptureChannels)
    private val transparentState: TransparentMode = TransparentMode.create(config)
    private val filterQualityState = FilteringQualityAnalyzer(config, numCaptureChannels)
    private val erlEstimator = ErlEstimator(2 * NUM_BLOCKS_PER_SECOND)
    private val erleEstimator = ErleEstimator(2 * NUM_BLOCKS_PER_SECOND, config, numCaptureChannels)
    private val filterAnalyzer = FilterAnalyzer(config, numCaptureChannels)
    private val echoAudibility = EchoAudibility(config.echoAudibility.useStationarityPropertiesAtInit)
    private val reverbModelEstimator = ReverbModelEstimator(config, numCaptureChannels)
    private val avgRenderReverb = ReverbModel()
    private val subtractorOutputAnalyzer = SubtractorOutputAnalyzer(numCaptureChannels)
    private val saturationDetector = SaturationDetector()

    private var strongNotSaturatedRenderBlocks = 0
    private var blocksWithActiveRender = 0
    private var captureSignalSaturation = false

    // ── EchoRemoverMetricsAecState interface ──────────────────────────────────

    override fun erl(): FloatArray = erlEstimator.erl()
    override fun erlTimeDomain(): Float = erlEstimator.erlTimeDomain()
    override fun erleFirstChannel(): FloatArray = erleEstimator.erle()[0]
    override fun fullbandErleLog2(): Float = erleEstimator.fullbandErleLog2()
    override fun activeRender(): Boolean = blocksWithActiveRender > 200
    override fun saturatedCapture(): Boolean = captureSignalSaturation
    override fun usableLinearEstimate(): Boolean =
        filterQualityState.linearFilterUsable() && config.filter.useLinearFilter
    override fun minDirectPathFilterDelay(): Int = delayState.minDirectPathFilterDelay()

    // ── Public API ─────────────────────────────────────────────────────────────

    fun useLinearFilterOutput(): Boolean = usableLinearEstimate()

    fun getResidualEchoScaling(residualScaling: FloatArray) {
        val limitBlocks = if (config.filter.conservativeInitialPhase) {
            1.5f * NUM_BLOCKS_PER_SECOND
        } else {
            0.8f * NUM_BLOCKS_PER_SECOND
        }
        val filterHasHadTimeToConverge = strongNotSaturatedRenderBlocks >= limitBlocks
        echoAudibility.getResidualEchoScaling(filterHasHadTimeToConverge, residualScaling)
    }

    fun useStationarityProperties(): Boolean = config.echoAudibility.useStationarityProperties

    fun erle(): Array<FloatArray> = erleEstimator.erle()

    fun erleUncertainty(): Float? = if (saturatedEcho()) 1f else null

    fun saturatedEcho(): Boolean = saturationDetector.saturatedEcho()

    fun updateCaptureSaturation(captureSaturation: Boolean) {
        captureSignalSaturation = captureSaturation
    }

    fun transparentMode(): Boolean = transparentState.active()

    fun handleEchoPathChange(variability: EchoPathVariability) {
        if (variability.delayChange != DelayAdjustment.None) {
            fullReset()
        } else if (variability.gainChange) {
            erleEstimator.reset(delayChange = false)
        }
        subtractorOutputAnalyzer.handleEchoPathChange()
    }

    fun reverbDecay(): Float = reverbModelEstimator.reverbDecay()

    fun getReverbFrequencyResponse(): FloatArray = reverbModelEstimator.getReverbFrequencyResponse()

    fun transitionTriggered(): Boolean = initialState.transitionTriggered()

    fun filterLengthBlocks(): Int = filterAnalyzer.filterLengthBlocks()

    // ── Main update ───────────────────────────────────────────────────────────

    fun update(
        externalDelay: DelayEstimate?,
        adaptiveFilterFrequencyResponses: List<MutableList<FloatArray>>,
        adaptiveFilterImpulseResponses: List<MutableList<Float>>,
        renderBuffer: RenderBuffer,
        e2Main: Array<FloatArray>,
        y2: Array<FloatArray>,
        subtractorOutput: Array<SubtractorOutput>,
    ) {
        // -- Subtractor output analysis -----------------------------------------
        val anyFilterConverged = BooleanWrapper()
        val anyCoarseFilterConverged = BooleanWrapper()
        val allFiltersDiverged = BooleanWrapper()
        subtractorOutputAnalyzer.update(
            subtractorOutput.toList(),
            anyFilterConverged, anyCoarseFilterConverged, allFiltersDiverged,
        )

        // -- Filter analyzer ---------------------------------------------------
        val irArrays: List<FloatArray> = adaptiveFilterImpulseResponses.map { it.toFloatArray() }
        val anyFilterConsistent = BooleanWrapper()
        val maxEchoPathGain = FloatWrapper()
        filterAnalyzer.update(irArrays, renderBuffer, anyFilterConsistent, maxEchoPathGain)

        // -- Delay state -------------------------------------------------------
        if (config.filter.useLinearFilter) {
            delayState.update(
                filterAnalyzer.filterDelaysBlocks(),
                externalDelay,
                strongNotSaturatedRenderBlocks,
            )
        }

        val minDelay = delayState.minDirectPathFilterDelay()
        val alignedRenderBlock = renderBuffer.block(-minDelay)[0]  // first band, [channel][sample]

        // -- Active render detection -------------------------------------------
        val activeRenderLimit = config.renderLevels.activeRenderLimit
        val energyLimit = activeRenderLimit * activeRenderLimit * FFT_LENGTH_BY_2
        var activeRender = false
        for (channel in alignedRenderBlock) {
            var energy = 0f
            for (sample in channel) energy += sample * sample
            if (energy > energyLimit) { activeRender = true; break }
        }
        if (activeRender) {
            blocksWithActiveRender = (blocksWithActiveRender + 1).coerceAtMost(Int.MAX_VALUE)
        }
        if (activeRender && !saturatedCapture()) {
            strongNotSaturatedRenderBlocks = (strongNotSaturatedRenderBlocks + 1).coerceAtMost(Int.MAX_VALUE)
        }

        // -- Average render reverb ----------------------------------------------
        val avgRenderSpectrumWithReverb = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
        computeAvgRenderReverb(
            renderBuffer.spectrumBuffer(),
            minDelay,
            reverbDecay(),
            avgRenderReverb,
            avgRenderSpectrumWithReverb,
        )

        // -- Echo audibility ---------------------------------------------------
        if (useStationarityProperties()) {
            echoAudibility.update(
                renderBuffer,
                avgRenderReverb.reverb(),
                minDelay,
                delayState.externalDelayReported(),
            )
        }

        // -- ERLE reset on initial state transition ----------------------------
        if (initialState.transitionTriggered()) erleEstimator.reset(delayChange = false)

        // -- ERLE estimator update ---------------------------------------------
        val freqResps: Array<Array<FloatArray>> = Array(adaptiveFilterFrequencyResponses.size) { ch ->
            adaptiveFilterFrequencyResponses[ch].toTypedArray()
        }
        erleEstimator.update(
            renderBuffer,
            freqResps,
            avgRenderSpectrumWithReverb,
            y2,
            e2Main,
            subtractorOutputAnalyzer.convergedFilters(),
        )

        // -- ERL estimator update ----------------------------------------------
        erlEstimator.update(
            subtractorOutputAnalyzer.convergedFilters(),
            renderBuffer.spectrum(minDelay),
            y2,
        )

        // -- Saturation detector -----------------------------------------------
        saturationDetector.update(
            alignedRenderBlock,
            saturatedCapture(),
            usableLinearEstimate(),
            subtractorOutput,
            maxEchoPathGain.value,
        )

        // -- Initial state -----------------------------------------------------
        initialState.update(activeRender, saturatedCapture())

        // -- Transparent mode --------------------------------------------------
        transparentState.update(
            minDelay,
            anyFilterConsistent.value,
            anyFilterConverged.value,
            anyCoarseFilterConverged.value,
            allFiltersDiverged.value,
            activeRender,
            saturatedCapture(),
        )

        // -- Filter quality state ----------------------------------------------
        filterQualityState.update(
            activeRender,
            transparentMode(),
            saturatedCapture(),
            externalDelay,
            anyFilterConverged.value,
        )

        // -- Reverb model estimator --------------------------------------------
        val stationaryBlock = useStationarityProperties() && echoAudibility.isBlockStationary()
        reverbModelEstimator.update(
            filterAnalyzer.adjustedFilters().toList(),
            freqResps,
            erleEstimator.getInstLinearQualityEstimates(),
            delayState.directPathFilterDelays(),
            filterQualityState.usableLinearFilterOutputs(),
            stationaryBlock,
        )
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    private fun fullReset() {
        filterAnalyzer.reset()
        captureSignalSaturation = false
        strongNotSaturatedRenderBlocks = 0
        blocksWithActiveRender = 0
        initialState.reset()
        transparentState.reset()
        erleEstimator.reset(delayChange = true)
        erlEstimator.reset()
        filterQualityState.reset()
    }

    /** Computes avg render spectrum + reverb model at [delayBlocks] offset. Port of `avg_render_reverb.rs`. */
    private fun computeAvgRenderReverb(
        spectrumBuffer: SpectrumBuffer,
        delayBlocks: Int,
        reverbDecay: Float,
        reverbModel: ReverbModel,
        reverbPowerSpectrum: FloatArray,
    ) {
        val numRenderChannels = spectrumBuffer.buffer[0].size
        val idxAtDelay = spectrumBuffer.offsetIndex(spectrumBuffer.read, delayBlocks)
        val idxPast = spectrumBuffer.incIndex(idxAtDelay)
        val norm = 1f / numRenderChannels

        val averagedPower: FloatArray
        if (numRenderChannels > 1) {
            val x2 = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
            // average at idxPast, update reverb model
            x2.fill(0f)
            for (ch in 0 until numRenderChannels) for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) x2[k] += spectrumBuffer.buffer[idxPast][ch][k]
            for (k in x2.indices) x2[k] *= norm
            reverbModel.updateReverbNoFreqShaping(x2, 1f, reverbDecay)
            // average at idxAtDelay
            x2.fill(0f)
            for (ch in 0 until numRenderChannels) for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) x2[k] += spectrumBuffer.buffer[idxAtDelay][ch][k]
            for (k in x2.indices) x2[k] *= norm
            averagedPower = x2
        } else {
            reverbModel.updateReverbNoFreqShaping(spectrumBuffer.buffer[idxPast][0], 1f, reverbDecay)
            averagedPower = spectrumBuffer.buffer[idxAtDelay][0]
        }

        val reverb = reverbModel.reverb()
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) reverbPowerSpectrum[k] = averagedPower[k] + reverb[k]
    }
}
