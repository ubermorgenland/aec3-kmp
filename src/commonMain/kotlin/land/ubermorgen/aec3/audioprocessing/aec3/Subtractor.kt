package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.getTimeDomainLength
import land.ubermorgen.aec3.audioprocessing.aec3.fft.Aec3Fft
import land.ubermorgen.aec3.audioprocessing.aec3.fft.FftData
import land.ubermorgen.aec3.audioprocessing.aec3.fft.Aec3Fft.Window
import land.ubermorgen.aec3.audioprocessing.aec3.filter.AdaptiveFirFilter
import land.ubermorgen.aec3.audioprocessing.aec3.filter.AdaptiveFirFilterErl
import land.ubermorgen.aec3.audioprocessing.aec3.filter.MainFilterUpdateGain
import land.ubermorgen.aec3.audioprocessing.aec3.filter.ShadowFilterUpdateGain

/**
 * Provides the linear echo subtraction functionality for the AEC3 pipeline.
 * Port of `subtractor.rs`.
 */
internal class Subtractor(
    private val config: EchoCanceller3Config,
    numRenderChannels: Int,
    private val numCaptureChannels: Int,
) {
    private val fft = Aec3Fft()
    private val mainFilters: Array<AdaptiveFirFilter>
    private val shadowFilters: Array<AdaptiveFirFilter>
    private val mainGains: Array<MainFilterUpdateGain>
    private val shadowGains: Array<ShadowFilterUpdateGain>
    private val filterMisadjustmentEstimators: Array<FilterMisadjustmentEstimator>
    private val poorShadowFilterCounters: IntArray
    private val shadowFilterResetHangover: IntArray
    val mainFrequencyResponses: List<MutableList<FloatArray>>
    val mainImpulseResponses: List<MutableList<Float>>

    init {
        val maxMainPartitions = maxOf(config.filter.mainInitial.lengthBlocks, config.filter.main.lengthBlocks)
        mainFilters = Array(numCaptureChannels) {
            AdaptiveFirFilter(
                maxSizePartitions = config.filter.main.lengthBlocks,
                initialSizePartitions = config.filter.mainInitial.lengthBlocks,
                sizeChangeDurationBlocks = config.filter.configChangeDurationBlocks,
                numRenderChannels = numRenderChannels,
            )
        }
        shadowFilters = Array(numCaptureChannels) {
            AdaptiveFirFilter(
                maxSizePartitions = config.filter.shadow.lengthBlocks,
                initialSizePartitions = config.filter.shadowInitial.lengthBlocks,
                sizeChangeDurationBlocks = config.filter.configChangeDurationBlocks,
                numRenderChannels = numRenderChannels,
            )
        }
        mainGains = Array(numCaptureChannels) {
            MainFilterUpdateGain(config.filter.mainInitial, config.filter.configChangeDurationBlocks)
        }
        shadowGains = Array(numCaptureChannels) {
            ShadowFilterUpdateGain(config.filter.shadowInitial, config.filter.configChangeDurationBlocks)
        }
        filterMisadjustmentEstimators = Array(numCaptureChannels) { FilterMisadjustmentEstimator() }
        poorShadowFilterCounters = IntArray(numCaptureChannels)
        shadowFilterResetHangover = IntArray(numCaptureChannels)

        val impulseLen = getTimeDomainLength(maxMainPartitions)
        mainFrequencyResponses = List(numCaptureChannels) {
            MutableList(maxMainPartitions) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) }
        }
        mainImpulseResponses = List(numCaptureChannels) {
            MutableList(impulseLen) { 0f }
        }
    }

    fun process(
        renderBuffer: RenderBuffer,
        capture: Array<FloatArray>,
        renderSignalAnalyzer: RenderSignalAnalyzer,
        aecState: AecState,
        outputs: Array<SubtractorOutput>,
    ) {
        val sameFilterSizes = mainFilters[0].sizePartitions() == shadowFilters[0].sizePartitions()
        val x2Main = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
        val x2Shadow = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
        if (sameFilterSizes) {
            renderBuffer.spectralSum(mainFilters[0].sizePartitions(), x2Main)
            x2Main.copyInto(x2Shadow)
        } else if (mainFilters[0].sizePartitions() > shadowFilters[0].sizePartitions()) {
            renderBuffer.spectralSums(shadowFilters[0].sizePartitions(), mainFilters[0].sizePartitions(), x2Shadow, x2Main)
        } else {
            renderBuffer.spectralSums(mainFilters[0].sizePartitions(), shadowFilters[0].sizePartitions(), x2Main, x2Shadow)
        }

        for (ch in 0 until numCaptureChannels) {
            val y = capture[ch]
            val output = outputs[ch]
            val sFreq = FftData()

            mainFilters[ch].filter(renderBuffer, sFreq)
            predictionError(fft, sFreq, y, output.eMain, output.sMain)

            shadowFilters[ch].filter(renderBuffer, sFreq)
            predictionError(fft, sFreq, y, output.eShadow, output.sShadow)

            output.computeMetrics(y)

            val misadjustment = filterMisadjustmentEstimators[ch]
            misadjustment.update(output)
            var mainFiltersAdjusted = false
            if (misadjustment.isAdjustmentNeeded()) {
                val scale = misadjustment.misadjustment()
                mainFilters[ch].scaleFilter(scale)
                for (i in mainImpulseResponses[ch].indices) mainImpulseResponses[ch][i] = mainImpulseResponses[ch][i] * scale
                scaleFilterOutput(y, scale, output.eMain, output.sMain)
                misadjustment.reset()
                mainFiltersAdjusted = true
            }

            fft.zeroPaddedFft(output.eMain, Window.Hanning, output.eMainFft)
            val eShadowFft = FftData()
            fft.zeroPaddedFft(output.eShadow, Window.Hanning, eShadowFft)
            output.eMainFft.spectrum(output.e2MainSpectrum)
            eShadowFft.spectrum(output.e2ShadowSpectrum)

            val g = FftData()
            if (!mainFiltersAdjusted) {
                val erl = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
                AdaptiveFirFilterErl.computeErl(mainFrequencyResponses[ch].toTypedArray(), erl)
                val disallowLeakageDiverged = shadowFilterResetHangover[ch] > 0 && config.filter.useShadowResetHangover
                mainGains[ch].compute(x2Main, renderSignalAnalyzer, output, erl, mainFilters[ch].sizePartitions(),
                    aecState.saturatedCapture(), disallowLeakageDiverged, g)
            }
            if (mainFiltersAdjusted) { g.re.fill(0f); g.im.fill(0f) }

            mainFilters[ch].adaptWithImpulseResponse(renderBuffer, g, mainImpulseResponses[ch])
            mainFilters[ch].computeFrequencyResponse(mainFrequencyResponses[ch])

            if (output.e2Main < output.e2Shadow) {
                poorShadowFilterCounters[ch]++
            } else {
                poorShadowFilterCounters[ch] = 0
            }

            if (poorShadowFilterCounters[ch] < 5) {
                shadowGains[ch].compute(x2Shadow, renderSignalAnalyzer, eShadowFft, shadowFilters[ch].sizePartitions(),
                    aecState.saturatedCapture(), g)
                if (shadowFilterResetHangover[ch] > 0) shadowFilterResetHangover[ch]--
            } else {
                poorShadowFilterCounters[ch] = 0
                shadowFilters[ch].setFilter(mainFilters[ch].sizePartitions(), mainFilters[ch].getFilter())
                shadowGains[ch].compute(x2Shadow, renderSignalAnalyzer, output.eMainFft, shadowFilters[ch].sizePartitions(),
                    aecState.saturatedCapture(), g)
                shadowFilterResetHangover[ch] = config.filter.shadowResetHangoverBlocks
            }

            shadowFilters[ch].adapt(renderBuffer, g)

            for (i in output.eMain.indices) output.eMain[i] = output.eMain[i].coerceIn(-32768f, 32767f)
        }
    }

    fun handleEchoPathChange(variability: EchoPathVariability) {
        if (variability.delayChange != DelayAdjustment.None) {
            for (ch in 0 until numCaptureChannels) {
                mainFilters[ch].handleEchoPathChange()
                shadowFilters[ch].handleEchoPathChange()
                mainGains[ch].handleEchoPathChange(variability)
                shadowGains[ch].handleEchoPathChange()
                mainGains[ch].setConfig(config.filter.mainInitial, true)
                shadowGains[ch].setConfig(config.filter.shadowInitial, true)
                mainFilters[ch].setSizePartitions(config.filter.mainInitial.lengthBlocks, true)
                shadowFilters[ch].setSizePartitions(config.filter.shadowInitial.lengthBlocks, true)
            }
        } else if (variability.gainChange) {
            for (gain in mainGains) gain.handleEchoPathChange(variability)
        }
    }

    fun exitInitialState() {
        for (ch in 0 until numCaptureChannels) {
            mainGains[ch].setConfig(config.filter.main, false)
            shadowGains[ch].setConfig(config.filter.shadow, false)
            mainFilters[ch].setSizePartitions(config.filter.main.lengthBlocks, false)
            shadowFilters[ch].setSizePartitions(config.filter.shadow.lengthBlocks, false)
        }
    }

    fun filterFrequencyResponses(): List<MutableList<FloatArray>> = mainFrequencyResponses
    fun filterImpulseResponses(): List<MutableList<Float>> = mainImpulseResponses

    private fun predictionError(
        fft: Aec3Fft,
        spectrum: FftData,
        capture: FloatArray,
        error: FloatArray,
        signal: FloatArray,
    ) {
        val tmp = FloatArray(FFT_LENGTH)
        fft.ifft(spectrum, tmp)
        val scale = 1f / FFT_LENGTH_BY_2
        for (idx in 0 until BLOCK_SIZE) error[idx] = capture[idx] - tmp[idx + FFT_LENGTH_BY_2] * scale
        for (idx in 0 until BLOCK_SIZE) signal[idx] = scale * tmp[idx + FFT_LENGTH_BY_2]
    }

    private fun scaleFilterOutput(capture: FloatArray, factor: Float, error: FloatArray, signal: FloatArray) {
        for (idx in 0 until BLOCK_SIZE) { signal[idx] *= factor; error[idx] = capture[idx] - signal[idx] }
    }

    private class FilterMisadjustmentEstimator {
        private val nBlocks = 4
        private var nBlocksAccum = 0
        private var e2Accum = 0f
        private var y2Accum = 0f
        private var invMisadjustment = 0f
        private var overhang = 0

        fun update(output: SubtractorOutput) {
            e2Accum += output.e2Main; y2Accum += output.y2; nBlocksAccum++
            if (nBlocksAccum == nBlocks) {
                val highEnergyThreshold = nBlocks * 200f * 200f * BLOCK_SIZE
                if (y2Accum > highEnergyThreshold) {
                    val update = e2Accum / y2Accum
                    val satThreshold = nBlocks * 7500f * 7500f * BLOCK_SIZE
                    overhang = if (e2Accum > satThreshold) 4 else (overhang - 1).coerceAtLeast(0)
                    if (update < invMisadjustment || overhang > 0) invMisadjustment += 0.1f * (update - invMisadjustment)
                }
                e2Accum = 0f; y2Accum = 0f; nBlocksAccum = 0
            }
        }

        fun misadjustment(): Float = 2f / kotlin.math.sqrt(invMisadjustment)
        fun isAdjustmentNeeded(): Boolean = invMisadjustment > 10f
        fun reset() { e2Accum = 0f; y2Accum = 0f; nBlocksAccum = 0; invMisadjustment = 0f; overhang = 0 }
    }
}
