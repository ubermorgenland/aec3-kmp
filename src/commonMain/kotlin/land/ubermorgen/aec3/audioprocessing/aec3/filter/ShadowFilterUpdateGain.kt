package land.ubermorgen.aec3.audioprocessing.aec3.filter

import land.ubermorgen.aec3.api.ShadowConfiguration
import land.ubermorgen.aec3.audioprocessing.aec3.RenderSignalAnalyzer
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import land.ubermorgen.aec3.audioprocessing.aec3.fft.FftData

/**
 * Fixed gain computation for the shadow adaptive filter.
 * Port of `shadow_filter_update_gain.rs`.
 */
internal class ShadowFilterUpdateGain(
    config: ShadowConfiguration,
    configChangeDurationBlocks: Int,
) {
    private val configChangeDurationBlocks: Int = configChangeDurationBlocks
    private val oneByConfigChangeDurationBlocks: Float = 1f / configChangeDurationBlocks
    private var currentConfig: ShadowConfiguration = config.copy()
    private var targetConfig: ShadowConfiguration = config.copy()
    private var oldTargetConfig: ShadowConfiguration = config.copy()
    private var poorSignalExcitationCounter: Int = 0
    private var callCounter: Int = 0
    private var configChangeCounter: Int = 0

    fun handleEchoPathChange() {
        poorSignalExcitationCounter = 0; callCounter = 0
    }

    fun setConfig(config: ShadowConfiguration, immediateEffect: Boolean) {
        if (immediateEffect) {
            currentConfig = config.copy(); targetConfig = config.copy(); oldTargetConfig = config.copy()
            configChangeCounter = 0
        } else {
            oldTargetConfig = currentConfig.copy(); targetConfig = config.copy()
            configChangeCounter = configChangeDurationBlocks
        }
    }

    fun compute(
        renderPower: FloatArray,
        renderSignalAnalyzer: RenderSignalAnalyzer,
        eShadow: FftData,
        sizePartitions: Int,
        saturatedCaptureSignal: Boolean,
        g: FftData,
    ) {
        callCounter++
        updateCurrentConfig()

        if (renderSignalAnalyzer.poorSignalExcitation()) poorSignalExcitationCounter = 0
        poorSignalExcitationCounter++

        if (poorSignalExcitationCounter < sizePartitions || saturatedCaptureSignal || callCounter <= sizePartitions) {
            g.re.fill(0f); g.im.fill(0f); return
        }

        val mu = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
            mu[k] = if (renderPower[k] > currentConfig.noiseGate) currentConfig.rate / renderPower[k] else 0f
        }
        renderSignalAnalyzer.maskRegionsAroundNarrowBands(mu)

        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
            g.re[k] = mu[k] * eShadow.re[k]
            g.im[k] = mu[k] * eShadow.im[k]
        }
    }

    private fun updateCurrentConfig() {
        if (configChangeCounter > 0) {
            configChangeCounter--
            if (configChangeCounter > 0) {
                val f = configChangeCounter.toFloat() * oneByConfigChangeDurationBlocks
                fun avg(from: Float, to: Float) = from * f + to * (1f - f)
                currentConfig = currentConfig.copy(
                    rate = avg(oldTargetConfig.rate, targetConfig.rate),
                    noiseGate = avg(oldTargetConfig.noiseGate, targetConfig.noiseGate),
                )
            } else {
                currentConfig = targetConfig.copy(); oldTargetConfig = targetConfig.copy()
            }
        }
    }
}
