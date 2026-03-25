package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.api.Tuning
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_MINUS_1
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import kotlin.math.sqrt

/**
 * Computes echo suppression gain for the lower and upper frequency bands.
 * Port of `suppression_gain.rs`.
 */
internal class SuppressionGain(
    private val config: EchoCanceller3Config,
    private val numCaptureChannels: Int,
) {
    private val stateChangeDurationBlocks = config.filter.configChangeDurationBlocks
    private val lastGain = FloatArray(FFT_LENGTH_BY_2_PLUS_1) { 1f }
    private val lastNearend = Array(numCaptureChannels) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) }
    private val lastEcho = Array(numCaptureChannels) { FloatArray(FFT_LENGTH_BY_2_PLUS_1) }
    private val lowRenderDetector = LowNoiseRenderDetector()
    private var initialState = true
    private var initialStateChangeCounter = 0
    private val nearendSmoothers = Array(numCaptureChannels) {
        MovingAverage(FFT_LENGTH_BY_2_PLUS_1, config.suppressor.nearendAverageBlocks)
    }
    private val nearendParams = GainParameters(config.suppressor.nearendTuning)
    private val normalParams = GainParameters(config.suppressor.normalTuning)
    private val nearendDetector: NearendDetector =
        if (config.suppressor.useSubbandNearendDetection)
            SubbandNearendDetector(config, numCaptureChannels)
        else
            DominantNearendDetector(config, numCaptureChannels)

    fun setInitialState(state: Boolean) {
        initialState = state
        initialStateChangeCounter = if (state) stateChangeDurationBlocks else 0
    }

    fun getGain(
        nearendSpectrum: Array<FloatArray>,
        echoSpectrum: Array<FloatArray>,
        residualEchoSpectrum: Array<FloatArray>,
        comfortNoiseSpectrum: Array<FloatArray>,
        renderSignalAnalyzer: RenderSignalAnalyzer,
        aecState: AecState,
        render: Array<Array<FloatArray>>,
        highBandsGain: FloatArray,    // [0] = output
        lowBandGain: FloatArray,
    ) {
        nearendDetector.update(nearendSpectrum, residualEchoSpectrum, comfortNoiseSpectrum, initialState)
        val lowNoiseRender = lowRenderDetector.detect(render)
        lowerBandGain(lowNoiseRender, aecState, nearendSpectrum, residualEchoSpectrum, comfortNoiseSpectrum, lowBandGain)
        highBandsGain[0] = upperBandsGain(echoSpectrum, comfortNoiseSpectrum, renderSignalAnalyzer.narrowPeakBand(), aecState.saturatedEcho(), render, lowBandGain)
    }

    private fun upperBandsGain(
        echoSpectrum: Array<FloatArray>,
        comfortNoiseSpectrum: Array<FloatArray>,
        narrowPeakBand: Int?,
        saturatedEcho: Boolean,
        render: Array<Array<FloatArray>>,
        lowBandGain: FloatArray,
    ): Float {
        if (render.size == 1) return 1f

        if (narrowPeakBand != null && narrowPeakBand > FFT_LENGTH_BY_2_PLUS_1 - 10) return 0.001f

        val lowBandGainLimit = FFT_LENGTH_BY_2 / 2
        var gainBelow8khz = Float.MAX_VALUE
        for (k in lowBandGainLimit until FFT_LENGTH_BY_2_PLUS_1) {
            if (lowBandGain[k] < gainBelow8khz) gainBelow8khz = lowBandGain[k]
        }
        if (!gainBelow8khz.isFinite()) gainBelow8khz = 1f
        if (gainBelow8khz > 1f) gainBelow8khz = 1f

        if (saturatedEcho) return minOf(gainBelow8khz, 0.001f)

        var lowBandEnergy = 0f
        var highBandEnergy = 0f
        for (bandIdx in render.indices) {
            for (ch in render[bandIdx].indices) {
                var energy = 0f
                for (s in render[bandIdx][ch]) energy += s * s
                if (bandIdx == 0) { if (energy > lowBandEnergy) lowBandEnergy = energy }
                else { if (energy > highBandEnergy) highBandEnergy = energy }
            }
        }

        val activationThreshold = BLOCK_SIZE.toFloat() * config.suppressor.highBandsSuppression.antiHowlingActivationThreshold
        val antiHowlingGain = if (highBandEnergy < maxOf(lowBandEnergy, activationThreshold)) 1f
        else minOf(config.suppressor.highBandsSuppression.antiHowlingGain * sqrt(lowBandEnergy / highBandEnergy), 1f)

        var gainBound = 1f
        if (!nearendDetector.isNearendState()) {
            val cfg = config.suppressor.highBandsSuppression
            for (ch in 0 until numCaptureChannels) {
                var echoSum = 0f; var noiseSum = 0f
                for (k in 1 until 16) { echoSum += echoSpectrum[ch][k]; noiseSum += comfortNoiseSpectrum[ch][k] }
                if (echoSum > cfg.enrThreshold * noiseSum) { gainBound = cfg.maxGainDuringEcho; break }
            }
        }

        return minOf(gainBelow8khz, antiHowlingGain, gainBound).coerceIn(0f, 1f)
    }

    private fun lowerBandGain(
        lowNoiseRender: Boolean,
        aecState: AecState,
        suppInput: Array<FloatArray>,
        residualEcho: Array<FloatArray>,
        comfortNoise: Array<FloatArray>,
        gain: FloatArray,
    ) {
        gain.fill(1f)
        val saturatedEcho = aecState.saturatedEcho()
        val maxGain = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
        getMaxGain(maxGain)

        for (ch in 0 until numCaptureChannels) {
            val nearend = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
            nearendSmoothers[ch].average(suppInput[ch], nearend)

            val weightedResidualEcho = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
            weightEchoForAudibility(residualEcho[ch], weightedResidualEcho)

            val minGain = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
            getMinGain(weightedResidualEcho, lastNearend[ch], lastEcho[ch], lowNoiseRender, saturatedEcho, minGain)

            val channelGain = FloatArray(FFT_LENGTH_BY_2_PLUS_1) { 1f }
            gainToNoAudibleEcho(nearend, weightedResidualEcho, comfortNoise[0], channelGain)

            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                val clamped = channelGain[k].coerceAtMost(maxGain[k]).coerceAtLeast(minGain[k])
                if (clamped < gain[k]) gain[k] = clamped
            }
            nearend.copyInto(lastNearend[ch])
            weightedResidualEcho.copyInto(lastEcho[ch])
        }

        postprocessGains(gain)
        gain.copyInto(lastGain)
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) gain[k] = sqrt(maxOf(0f, gain[k]))
    }

    private fun gainToNoAudibleEcho(
        nearend: FloatArray,
        echo: FloatArray,
        masker: FloatArray,
        gain: FloatArray,
    ) {
        val params = if (nearendDetector.isNearendState()) nearendParams else normalParams
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
            val enr = echo[k] / (nearend[k] + 1f)
            val emr = echo[k] / (masker[k] + 1f)
            var g = 1f
            if (enr > params.enrTransparent[k] && emr > params.emrTransparent[k]) {
                g = (params.enrSuppress[k] - enr) / (params.enrSuppress[k] - params.enrTransparent[k])
                val floor = params.emrTransparent[k] / emr
                if (floor > g) g = floor
            }
            gain[k] = g.coerceIn(0f, 1f)
        }
    }

    private fun getMinGain(
        weightedResidualEcho: FloatArray,
        lastNearend: FloatArray,
        lastEcho: FloatArray,
        lowNoiseRender: Boolean,
        saturatedEcho: Boolean,
        minGain: FloatArray,
    ) {
        if (saturatedEcho) { minGain.fill(0f); return }
        val minEchoPower = if (lowNoiseRender) config.echoAudibility.lowRenderLimit else config.echoAudibility.normalRenderLimit
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
            minGain[k] = if (weightedResidualEcho[k] > 0f) minOf(minEchoPower / weightedResidualEcho[k], 1f) else 1f
        }
        val dec = if (nearendDetector.isNearendState()) nearendParams.maxDecFactorLf else normalParams.maxDecFactorLf
        for (k in 0 until 6) {
            if (lastNearend[k] > lastEcho[k]) {
                val floor = minOf(lastGain[k] * dec, 1f)
                if (floor > minGain[k]) minGain[k] = floor
            }
        }
    }

    private fun getMaxGain(maxGain: FloatArray) {
        val inc = if (nearendDetector.isNearendState()) nearendParams.maxIncFactor else normalParams.maxIncFactor
        val floor = config.suppressor.floorFirstIncrease
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
            maxGain[k] = maxOf(lastGain[k] * inc, floor).coerceAtMost(1f)
        }
    }

    private fun weightEchoForAudibility(echo: FloatArray, weightedEcho: FloatArray) {
        val floorPower = config.echoAudibility.floorPower
        echo.copyInto(weightedEcho)
        fun applyRange(lo: Int, hi: Int, multiplier: Float) {
            val threshold = floorPower * multiplier
            val denom = maxOf(threshold - floorPower, 1e-12f)
            val norm = 1f / denom
            for (k in lo until hi) {
                if (echo[k] < threshold) {
                    val tmp = (threshold - echo[k]) * norm
                    weightedEcho[k] = echo[k] * maxOf(0f, 1f - tmp * tmp)
                }
            }
        }
        applyRange(0, 3, config.echoAudibility.audibilityThresholdLf)
        applyRange(3, 7, config.echoAudibility.audibilityThresholdMf)
        applyRange(7, FFT_LENGTH_BY_2_PLUS_1, config.echoAudibility.audibilityThresholdHf)
    }

    private fun postprocessGains(gain: FloatArray) {
        gain[0] = minOf(gain[1], gain[2])
        gain[1] = gain[0]
        val antiAliasingLimit = (FFT_LENGTH_BY_2 * 2000) / 8000
        val minUpperGain = gain[antiAliasingLimit]
        for (k in antiAliasingLimit until FFT_LENGTH_BY_2) if (gain[k] > minUpperGain) gain[k] = minUpperGain
        gain[FFT_LENGTH_BY_2] = gain[FFT_LENGTH_BY_2_MINUS_1]

        val upperAccurateBandPlus1 = 29
        val oneByBands = 1f / (upperAccurateBandPlus1 - 20).toFloat()
        var sum = 0f; for (k in 20 until upperAccurateBandPlus1) sum += gain[k]
        val hfGainBound = sum * oneByBands
        for (k in upperAccurateBandPlus1 until FFT_LENGTH_BY_2_PLUS_1) if (gain[k] > hfGainBound) gain[k] = hfGainBound
    }
}

private class GainParameters(tuning: Tuning) {
    val maxIncFactor: Float = tuning.maxIncFactor
    val maxDecFactorLf: Float = tuning.maxDecFactorLf
    val enrTransparent = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
    val enrSuppress = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
    val emrTransparent = FloatArray(FFT_LENGTH_BY_2_PLUS_1)

    init {
        val lastLfBand = 5
        val firstHfBand = 8
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
            val alpha = when {
                k <= lastLfBand -> 0f
                k < firstHfBand -> (k - lastLfBand).toFloat() / (firstHfBand - lastLfBand).toFloat()
                else -> 1f
            }
            enrTransparent[k] = (1f - alpha) * tuning.maskLf.enrTransparent + alpha * tuning.maskHf.enrTransparent
            enrSuppress[k] = (1f - alpha) * tuning.maskLf.enrSuppress + alpha * tuning.maskHf.enrSuppress
            emrTransparent[k] = (1f - alpha) * tuning.maskLf.emrTransparent + alpha * tuning.maskHf.emrTransparent
        }
    }
}

private class LowNoiseRenderDetector {
    private var averagePower = 32768f * 32768f

    fun detect(render: Array<Array<FloatArray>>): Boolean {
        if (render.isEmpty() || render[0].isEmpty()) return false
        var x2Sum = 0f; var x2Max = 0f
        for (ch in render[0].indices) {
            for (s in render[0][ch]) { val x2 = s * s; x2Sum += x2; if (x2 > x2Max) x2Max = x2 }
        }
        x2Sum /= render[0].size.toFloat()
        val threshold = 50f * 50f * 64f
        val lowNoise = averagePower < threshold && x2Max < 3f * averagePower
        averagePower = averagePower * 0.9f + x2Sum * 0.1f
        return lowNoise
    }
}
