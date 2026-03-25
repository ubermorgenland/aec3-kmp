package land.ubermorgen.aec3.audioprocessing.agc2

import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.MAX_FLOAT_S16_VALUE
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.MIN_FLOAT_S16_VALUE

/**
 * Applies a (possibly ramped) gain to deinterleaved floating-point frames.
 * Port of `agc2/gain_applier.rs`.
 */
internal class GainApplier(
    private val hardClipSamples: Boolean,
    initialGainFactor: Float,
) {
    private var lastGainFactor: Float = initialGainFactor
    private var currentGainFactor: Float = initialGainFactor
    private var samplesPerChannel: Int = -1
    private var inverseSamplesPerChannel: Float = -1.0f

    fun applyGain(signal: Array<FloatArray>) {
        require(signal.isNotEmpty())
        val n = signal[0].size
        require(n > 0)
        for (ch in signal) require(ch.size == n)

        if (n != samplesPerChannel) {
            samplesPerChannel = n
            inverseSamplesPerChannel = 1.0f / n
        }

        applyGainWithRamping(lastGainFactor, currentGainFactor, inverseSamplesPerChannel, signal)
        lastGainFactor = currentGainFactor

        if (hardClipSamples) clipSignal(signal)
    }

    fun setGainFactor(gainFactor: Float) {
        require(gainFactor > 0.0f)
        currentGainFactor = gainFactor
    }

    fun getGainFactor(): Float = currentGainFactor

    private fun gainCloseToOne(g: Float): Boolean =
        1.0f - 1.0f / MAX_FLOAT_S16_VALUE <= g && g <= 1.0f + 1.0f / MAX_FLOAT_S16_VALUE

    private fun clipSignal(signal: Array<FloatArray>) {
        for (ch in signal) {
            for (i in ch.indices) ch[i] = ch[i].coerceIn(MIN_FLOAT_S16_VALUE, MAX_FLOAT_S16_VALUE)
        }
    }

    private fun applyGainWithRamping(
        lastGainLinear: Float,
        gainAtEndLinear: Float,
        invSamplesPerChannel: Float,
        floatFrame: Array<FloatArray>,
    ) {
        // Do not modify signal.
        if (lastGainLinear == gainAtEndLinear && gainCloseToOne(gainAtEndLinear)) return

        // Gain is constant and different from 1.
        if (lastGainLinear == gainAtEndLinear) {
            for (ch in floatFrame) for (i in ch.indices) ch[i] *= gainAtEndLinear
            return
        }

        // Gain changes: ramp over frame.
        val increment = (gainAtEndLinear - lastGainLinear) * invSamplesPerChannel
        for (ch in floatFrame) {
            var gain = lastGainLinear
            for (i in ch.indices) {
                ch[i] *= gain
                gain += increment
            }
        }
    }
}
