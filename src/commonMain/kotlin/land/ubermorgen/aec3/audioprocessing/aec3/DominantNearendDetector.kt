package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/** Detects dominant near-end speech based on low-frequency ENR/SNR. Port of `dominant_nearend_detector.rs`. */
internal class DominantNearendDetector(
    config: EchoCanceller3Config,
    private val numCaptureChannels: Int,
) : NearendDetector {
    private val enrThreshold = config.suppressor.dominantNearendDetection.enrThreshold
    private val enrExitThreshold = config.suppressor.dominantNearendDetection.enrExitThreshold
    private val snrThreshold = config.suppressor.dominantNearendDetection.snrThreshold
    private val holdDuration = config.suppressor.dominantNearendDetection.holdDuration
    private val triggerThreshold = config.suppressor.dominantNearendDetection.triggerThreshold
    private val useDuringInitialPhase = config.suppressor.dominantNearendDetection.useDuringInitialPhase
    private var nearendState = false
    private val triggerCounters = IntArray(numCaptureChannels)
    private val holdCounters = IntArray(numCaptureChannels)

    private fun lowFrequencyEnergy(spectrum: FloatArray): Float {
        var sum = 0f
        for (k in 1 until 16) sum += spectrum[k]
        return sum
    }

    override fun isNearendState(): Boolean = nearendState

    override fun update(
        nearendSpectrum: Array<FloatArray>,
        residualEchoSpectrum: Array<FloatArray>,
        comfortNoiseSpectrum: Array<FloatArray>,
        initialState: Boolean,
    ) {
        nearendState = false
        for (ch in 0 until numCaptureChannels) {
            val neSum = lowFrequencyEnergy(nearendSpectrum[ch])
            val echoSum = lowFrequencyEnergy(residualEchoSpectrum[ch])
            val noiseSum = lowFrequencyEnergy(comfortNoiseSpectrum[ch])

            if ((!initialState || useDuringInitialPhase) &&
                echoSum < enrThreshold * neSum &&
                neSum > snrThreshold * noiseSum
            ) {
                triggerCounters[ch]++
                if (triggerCounters[ch] >= triggerThreshold) {
                    holdCounters[ch] = holdDuration
                    triggerCounters[ch] = triggerThreshold
                }
            } else {
                triggerCounters[ch] = (triggerCounters[ch] - 1).coerceAtLeast(0)
            }

            if (echoSum > enrExitThreshold * neSum && echoSum > snrThreshold * noiseSum) {
                holdCounters[ch] = 0
            }

            holdCounters[ch] = (holdCounters[ch] - 1).coerceAtLeast(0)
            if (holdCounters[ch] > 0) nearendState = true
        }
    }
}
