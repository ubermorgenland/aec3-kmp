package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/** Detects nearend speech using two subband power comparisons. Port of `subband_nearend_detector.rs`. */
internal class SubbandNearendDetector(
    config: EchoCanceller3Config,
    private val numCaptureChannels: Int,
) : NearendDetector {
    private val cfg = config.suppressor.subbandNearendDetection
    private val nearendSmoothers: Array<MovingAverage> = Array(numCaptureChannels) {
        MovingAverage(FFT_LENGTH_BY_2_PLUS_1, cfg.nearendAverageBlocks)
    }
    private val oneOverSubbandLength1: Float = 1f / (cfg.subband1.high - cfg.subband1.low + 1).toFloat()
    private val oneOverSubbandLength2: Float = 1f / (cfg.subband2.high - cfg.subband2.low + 1).toFloat()
    private var nearendState = false

    override fun isNearendState(): Boolean = nearendState

    override fun update(
        nearendSpectrum: Array<FloatArray>,
        residualEchoSpectrum: Array<FloatArray>,
        comfortNoiseSpectrum: Array<FloatArray>,
        initialState: Boolean,
    ) {
        nearendState = false
        val smoothed = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
        for (ch in 0 until numCaptureChannels) {
            nearendSmoothers[ch].average(nearendSpectrum[ch], smoothed)
            val noise = comfortNoiseSpectrum[ch]

            var noisePower = 0f
            for (k in cfg.subband1.low..cfg.subband1.high) noisePower += noise[k]
            noisePower *= oneOverSubbandLength1

            var nearendPowerSub1 = 0f
            for (k in cfg.subband1.low..cfg.subband1.high) nearendPowerSub1 += smoothed[k]
            nearendPowerSub1 *= oneOverSubbandLength1

            var nearendPowerSub2 = 0f
            for (k in cfg.subband2.low..cfg.subband2.high) nearendPowerSub2 += smoothed[k]
            nearendPowerSub2 *= oneOverSubbandLength2

            if (nearendPowerSub1 < cfg.nearendThreshold * nearendPowerSub2 &&
                nearendPowerSub1 > cfg.snrThreshold * noisePower
            ) {
                nearendState = true
                break
            }
        }
    }
}
