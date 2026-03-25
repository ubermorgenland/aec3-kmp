package land.ubermorgen.aec3.audioprocessing.aec3.filter

import land.ubermorgen.aec3.api.MainConfiguration
import land.ubermorgen.aec3.audioprocessing.aec3.EchoPathVariability
import land.ubermorgen.aec3.audioprocessing.aec3.DelayAdjustment
import land.ubermorgen.aec3.audioprocessing.aec3.RenderSignalAnalyzer
import land.ubermorgen.aec3.audioprocessing.aec3.SubtractorOutput
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import land.ubermorgen.aec3.audioprocessing.aec3.fft.FftData

/**
 * Adaptive gain computation for the main filter.
 * Port of `main_filter_update_gain.rs`.
 */
internal class MainFilterUpdateGain(
    config: MainConfiguration,
    configChangeDurationBlocks: Int,
) {
    private companion object {
        const val H_ERROR_INITIAL = 10_000f
        const val POOR_EXCITATION_COUNTER_INITIAL = 1000
    }

    private val configChangeDurationBlocks: Int = configChangeDurationBlocks
    private val oneByConfigChangeDurationBlocks: Float = 1f / configChangeDurationBlocks
    private var currentConfig: MainConfiguration = config.copy()
    private var targetConfig: MainConfiguration = config.copy()
    private var oldTargetConfig: MainConfiguration = config.copy()
    private val hError: FloatArray = FloatArray(FFT_LENGTH_BY_2_PLUS_1) { H_ERROR_INITIAL }
    private var poorSignalExcitationCounter: Int = POOR_EXCITATION_COUNTER_INITIAL
    private var callCounter: Int = 0
    private var configChangeCounter: Int = 0

    fun setConfig(config: MainConfiguration, immediateEffect: Boolean) {
        if (immediateEffect) {
            currentConfig = config.copy(); targetConfig = config.copy(); oldTargetConfig = config.copy()
            configChangeCounter = 0
        } else {
            oldTargetConfig = currentConfig.copy(); targetConfig = config.copy()
            configChangeCounter = configChangeDurationBlocks
        }
    }

    fun handleEchoPathChange(variability: EchoPathVariability) {
        if (variability.delayChange != DelayAdjustment.None) {
            hError.fill(H_ERROR_INITIAL)
        }
        if (!variability.gainChange) {
            poorSignalExcitationCounter = POOR_EXCITATION_COUNTER_INITIAL
            callCounter = 0
        }
    }

    fun compute(
        renderPower: FloatArray,
        renderSignalAnalyzer: RenderSignalAnalyzer,
        subtractorOutput: SubtractorOutput,
        erl: FloatArray,
        sizePartitions: Int,
        saturatedCaptureSignal: Boolean,
        disallowLeakageDiverged: Boolean,
        gainFft: FftData,
    ) {
        val eMainFft = subtractorOutput.eMainFft
        val e2Main = subtractorOutput.e2MainSpectrum
        val e2Shadow = subtractorOutput.e2ShadowSpectrum
        callCounter = (callCounter + 1).coerceAtMost(Int.MAX_VALUE)

        updateCurrentConfig()

        if (renderSignalAnalyzer.poorSignalExcitation()) poorSignalExcitationCounter = 0
        poorSignalExcitationCounter = (poorSignalExcitationCounter + 1).coerceAtMost(Int.MAX_VALUE)

        if (poorSignalExcitationCounter < sizePartitions || saturatedCaptureSignal || callCounter <= sizePartitions) {
            gainFft.re.fill(0f); gainFft.im.fill(0f)
        } else {
            val mu = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
            val sizePartitionsF = sizePartitions.toFloat()
            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                mu[k] = if (renderPower[k] >= currentConfig.noiseGate)
                    hError[k] / (0.5f * hError[k] * renderPower[k] + sizePartitionsF * e2Main[k])
                else 0f
            }
            renderSignalAnalyzer.maskRegionsAroundNarrowBands(mu)

            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                hError[k] -= 0.5f * mu[k] * renderPower[k] * hError[k]
            }
            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                gainFft.re[k] = mu[k] * eMainFft.re[k]
                gainFft.im[k] = mu[k] * eMainFft.im[k]
            }
        }

        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
            if (e2Shadow[k] >= e2Main[k] || disallowLeakageDiverged) {
                hError[k] += currentConfig.leakageConverged * erl[k]
            } else {
                hError[k] += currentConfig.leakageDiverged * erl[k]
            }
            hError[k] = hError[k].coerceAtLeast(currentConfig.errorFloor)
            hError[k] = hError[k].coerceAtMost(currentConfig.errorCeil)
        }
    }

    private fun updateCurrentConfig() {
        if (configChangeCounter > 0) {
            configChangeCounter--
            if (configChangeCounter > 0) {
                val f = configChangeCounter.toFloat() * oneByConfigChangeDurationBlocks
                fun avg(from: Float, to: Float) = from * f + to * (1f - f)
                currentConfig = currentConfig.copy(
                    leakageConverged = avg(oldTargetConfig.leakageConverged, targetConfig.leakageConverged),
                    leakageDiverged = avg(oldTargetConfig.leakageDiverged, targetConfig.leakageDiverged),
                    errorFloor = avg(oldTargetConfig.errorFloor, targetConfig.errorFloor),
                    errorCeil = avg(oldTargetConfig.errorCeil, targetConfig.errorCeil),
                    noiseGate = avg(oldTargetConfig.noiseGate, targetConfig.noiseGate),
                )
            } else {
                currentConfig = targetConfig.copy(); oldTargetConfig = targetConfig.copy()
            }
        }
    }
}
