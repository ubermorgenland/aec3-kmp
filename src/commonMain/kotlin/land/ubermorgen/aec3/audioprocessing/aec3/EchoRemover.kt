package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.api.Metrics
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.log2ToDb
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.numBandsForRate
import land.ubermorgen.aec3.audioprocessing.aec3.fft.Aec3Fft
import land.ubermorgen.aec3.audioprocessing.aec3.fft.FftData
import kotlin.math.log10

private const val GAIN_CHANGE_HANGOVER_BLOCKS = 3
private const val TRANSITION_SIZE = 30

/**
 * Orchestrates the linear echo canceller and suppression stages.
 * Port of `echo_remover.rs`.
 */
internal class EchoRemover(
    config: EchoCanceller3Config,
    private val sampleRateHz: Int,
    private val numRenderChannels: Int,
    private val numCaptureChannels: Int,
) {
    private val fft = Aec3Fft()
    private val subtractor = Subtractor(config, numRenderChannels, numCaptureChannels)
    private val suppressionGain = SuppressionGain(config, numCaptureChannels)
    private val cng = ComfortNoiseGenerator(numCaptureChannels)
    private val suppressionFilter = SuppressionFilter(sampleRateHz, numCaptureChannels)
    private val renderSignalAnalyzer = RenderSignalAnalyzer(config)
    private val residualEchoEstimator = ResidualEchoEstimator(config, numRenderChannels)
    private val aecState = AecState(config, numCaptureChannels)
    private val metrics = EchoRemoverMetrics()
    private val useShadowFilterOutput = config.filter.enableShadowFilterOutputUsage

    private var echoLeakageDetected = false
    private var gainChangeHangover = 0
    private var mainFilterOutputLastSelected = true

    private val eBlocks = Array(numCaptureChannels) { FloatArray(BLOCK_SIZE) }
    private val eOld = Array(numCaptureChannels) { FloatArray(BLOCK_SIZE) }
    private val yOld = Array(numCaptureChannels) { FloatArray(BLOCK_SIZE) }
    private val yFft = Array(numCaptureChannels) { FftData() }
    private val eFft = Array(numCaptureChannels) { FftData() }
    private val y2 = Array(numCaptureChannels) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) }
    private val e2 = Array(numCaptureChannels) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) }
    private val r2 = Array(numCaptureChannels) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) }
    private val s2Linear = Array(numCaptureChannels) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) }
    private val comfortNoise = Array(numCaptureChannels) { FftData() }
    private val highBandComfortNoise = Array(numCaptureChannels) { FftData() }
    private val subtractorOutput = Array(numCaptureChannels) { SubtractorOutput() }

    fun updateEchoLeakageStatus(leakageDetected: Boolean) { echoLeakageDetected = leakageDetected }

    fun metrics(): Metrics = Metrics(
        echoReturnLoss = -10.0 * log10(aecState.erlTimeDomain().toDouble() + 1e-30),
        echoReturnLossEnhancement = log2ToDb(aecState.fullbandErleLog2()).toDouble(),
        delayMs = 0,
    )

    fun metricsReport(): EchoRemoverMetricsReport? =
        if (metrics.metricsReported()) metrics.report else null

    fun processCapture(
        echoPathVariability: EchoPathVariability,
        captureSignalSaturation: Boolean,
        externalDelay: DelayEstimate?,
        renderBuffer: RenderBuffer,
        linearOutput: Array<Array<FloatArray>>?,
        capture: Array<Array<FloatArray>>,
    ) {
        var variability = echoPathVariability
        val numBands = numBandsForRate(sampleRateHz)
        aecState.updateCaptureSaturation(captureSignalSaturation)

        if (variability.audioPathChanged()) {
            if (variability.gainChange) {
                if (gainChangeHangover == 0) gainChangeHangover = GAIN_CHANGE_HANGOVER_BLOCKS
                else variability = variability.copy(gainChange = false)
            }
            subtractor.handleEchoPathChange(variability)
            aecState.handleEchoPathChange(variability)
            if (variability.delayChange != DelayAdjustment.None) suppressionGain.setInitialState(true)
        }

        if (gainChangeHangover > 0) gainChangeHangover--

        val minDelay = aecState.minDirectPathFilterDelay()
        val delayPartitions = if (minDelay >= 0) minDelay else null
        renderSignalAnalyzer.update(renderBuffer, delayPartitions)

        if (aecState.transitionTriggered()) {
            subtractor.exitInitialState()
            suppressionGain.setInitialState(false)
        }

        subtractor.process(renderBuffer, capture[0], renderSignalAnalyzer, aecState, subtractorOutput)

        val captureB0 = capture[0]
        for (ch in 0 until numCaptureChannels) {
            formLinearFilterOutput(subtractorOutput[ch], eBlocks[ch])
            windowedPaddedFft(captureB0[ch], yOld[ch], yFft[ch])
            windowedPaddedFft(eBlocks[ch], eOld[ch], eFft[ch])
            linearEchoPower(eFft[ch], yFft[ch], s2Linear[ch])
            yFft[ch].spectrum(y2[ch])
            eFft[ch].spectrum(e2[ch])
        }

        linearOutput?.let { lo ->
            for (ch in 0 until numCaptureChannels) eBlocks[ch].copyInto(lo[0][ch])
        }

        aecState.update(
            externalDelay,
            subtractor.filterFrequencyResponses(),
            subtractor.filterImpulseResponses(),
            renderBuffer,
            e2, y2,
            subtractorOutput,
        )

        val yFftRef = if (aecState.useLinearFilterOutput()) eFft else yFft

        residualEchoEstimator.estimate(aecState, renderBuffer, s2Linear, y2, r2)

        cng.compute(aecState.saturatedCapture(), y2, comfortNoise, highBandComfortNoise)

        if (aecState.usableLinearEstimate()) {
            for (ch in 0 until numCaptureChannels) {
                for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) if (e2[ch][k] > y2[ch][k]) e2[ch][k] = y2[ch][k]
            }
        }

        val nearendSpectrum = if (aecState.usableLinearEstimate()) e2 else y2
        val echoSpectrum = if (aecState.usableLinearEstimate()) s2Linear else r2

        val highBandsGainArr = FloatArray(1) { 1f }
        val gain = FloatArray(FFT_LENGTH_BY_2_PLUS_1) { 1f }
        val renderBlock = renderBuffer.block(0)
        suppressionGain.getGain(
            nearendSpectrum, echoSpectrum, r2, cng.noiseSpectrum(),
            renderSignalAnalyzer, aecState, renderBlock, highBandsGainArr, gain,
        )

        suppressionFilter.applyGain(
            comfortNoise, highBandComfortNoise, gain, highBandsGainArr[0], yFftRef, capture,
        )

        metrics.update(aecState, cng.noiseSpectrum()[0], gain)
    }

    private fun windowedPaddedFft(v: FloatArray, vOld: FloatArray, spectrum: FftData) {
        fft.paddedFftWithWindow(v, vOld, Aec3Fft.Window.SqrtHanning, spectrum)
        v.copyInto(vOld)
    }

    private fun linearEchoPower(e: FftData, y: FftData, dst: FloatArray) {
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
            val dr = y.re[k] - e.re[k]; val di = y.im[k] - e.im[k]
            dst[k] = dr * dr + di * di
        }
    }

    private fun formLinearFilterOutput(so: SubtractorOutput, output: FloatArray) {
        var useMain = true
        if (useShadowFilterOutput) {
            val blockSizeSq = BLOCK_SIZE.toFloat() * BLOCK_SIZE
            if (so.e2Shadow < 0.9f * so.e2Main && so.y2 > 30f * 30f * BLOCK_SIZE &&
                (so.s2Main > 60f * 60f * blockSizeSq || so.s2Shadow > 60f * 60f * blockSizeSq))
                useMain = false
            else if (so.e2Shadow < so.e2Main && so.y2 < so.e2Main)
                useMain = false
        }
        val from = if (mainFilterOutputLastSelected) so.eMain else so.eShadow
        val to = if (useMain) so.eMain else so.eShadow
        signalTransition(from, to, output)
        mainFilterOutputLastSelected = useMain
    }

    private fun signalTransition(from: FloatArray, to: FloatArray, out: FloatArray) {
        if (from === to) { to.copyInto(out); return }
        val inv = 1f / (TRANSITION_SIZE + 1).toFloat()
        for (k in 0 until TRANSITION_SIZE) {
            val a = (k + 1).toFloat() * inv
            out[k] = a * to[k] + (1f - a) * from[k]
        }
        to.copyInto(out, TRANSITION_SIZE, TRANSITION_SIZE, to.size)
    }
}

