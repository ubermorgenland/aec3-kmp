package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/**
 * Estimates the residual echo power seen on the capture channels.
 * Port of `residual_echo_estimator.rs`.
 */
internal class ResidualEchoEstimator(
    private val config: EchoCanceller3Config,
    private val numRenderChannels: Int,
) {
    private val x2NoiseFloor = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
    private val x2NoiseFloorCounter = IntArray(FFT_LENGTH_BY_2_PLUS_1)
    private val echoReverb = ReverbModel()

    init { reset() }

    fun estimate(
        aecState: AecState,
        renderBuffer: RenderBuffer,
        s2Linear: Array<FloatArray>,
        y2: Array<FloatArray>,
        r2: Array<FloatArray>,
    ) {
        val numCaptureChannels = r2.size
        updateRenderNoisePower(renderBuffer)

        if (aecState.usableLinearEstimate()) {
            if (aecState.saturatedEcho()) {
                copyPowerSpectra(y2, r2)
            } else {
                val erleUncertainty = aecState.erleUncertainty()
                if (erleUncertainty != null) {
                    linearEstimateWithUncertainty(s2Linear, erleUncertainty, r2)
                } else {
                    linearEstimateWithErle(s2Linear, aecState.erle(), r2)
                }
            }
            addReverb(ReverbType.Linear, aecState, renderBuffer, r2)
        } else {
            val echoPathGain = getEchoPathGain(aecState)
            if (aecState.saturatedEcho()) {
                copyPowerSpectra(y2, r2)
            } else {
                val x2 = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
                echoGeneratingPower(renderBuffer.spectrumBuffer(), aecState.minDirectPathFilterDelay(), x2)
                if (!aecState.useStationarityProperties()) applyNoiseGate(x2)
                for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                    x2[k] -= config.echoModel.stationaryGateSlope * x2NoiseFloor[k]
                    if (x2[k] < 0f) x2[k] = 0f
                }
                nonLinearEstimate(echoPathGain, x2, r2)
            }
            if (!aecState.transparentMode()) addReverb(ReverbType.NonLinear, aecState, renderBuffer, r2)
        }

        if (aecState.useStationarityProperties()) {
            val residualScaling = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
            aecState.getResidualEchoScaling(residualScaling)
            for (ch in 0 until numCaptureChannels) {
                for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) r2[ch][k] *= residualScaling[k]
            }
        }
    }

    private fun reset() {
        echoReverb.reset()
        x2NoiseFloor.fill(config.echoModel.minNoiseFloorPower)
        x2NoiseFloorCounter.fill(config.echoModel.noiseFloorHold)
    }

    private fun updateRenderNoisePower(renderBuffer: RenderBuffer) {
        val spectra = renderBuffer.spectrum(0)
        val renderPower: FloatArray
        if (numRenderChannels > 1) {
            renderPower = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
            for (ch in 0 until numRenderChannels) for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) renderPower[k] += spectra[ch][k]
        } else {
            renderPower = spectra[0]
        }
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
            when {
                renderPower[k] < x2NoiseFloor[k] -> { x2NoiseFloor[k] = renderPower[k]; x2NoiseFloorCounter[k] = 0 }
                x2NoiseFloorCounter[k] >= config.echoModel.noiseFloorHold ->
                    x2NoiseFloor[k] = maxOf(x2NoiseFloor[k] * 1.1f, config.echoModel.minNoiseFloorPower)
                else -> x2NoiseFloorCounter[k]++
            }
        }
    }

    private fun addReverb(reverbType: ReverbType, aecState: AecState, renderBuffer: RenderBuffer, r2: Array<FloatArray>) {
        val numCaptureChannels = r2.size
        val firstReverbPartition = when (reverbType) {
            ReverbType.Linear -> aecState.filterLengthBlocks() + 1
            ReverbType.NonLinear -> aecState.minDirectPathFilterDelay() + 1
        }
        val spectra = renderBuffer.spectrum(firstReverbPartition)
        val renderPower: FloatArray
        if (numRenderChannels > 1) {
            renderPower = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
            for (ch in 0 until numRenderChannels) for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) renderPower[k] += spectra[ch][k]
        } else {
            renderPower = spectra[0]
        }

        if (reverbType == ReverbType.Linear) {
            echoReverb.updateReverb(renderPower, aecState.getReverbFrequencyResponse(), aecState.reverbDecay())
        } else {
            echoReverb.updateReverbNoFreqShaping(renderPower, getEchoPathGain(aecState), aecState.reverbDecay())
        }

        val reverbPower = echoReverb.reverb()
        for (ch in 0 until numCaptureChannels) for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) r2[ch][k] += reverbPower[k]
    }

    private fun getEchoPathGain(aecState: AecState): Float {
        val gainAmplitude = if (aecState.transparentMode()) 0.01f else config.epStrength.defaultGain
        return gainAmplitude * gainAmplitude
    }

    private fun echoGeneratingPower(spectrumBuffer: SpectrumBuffer, filterDelayBlocks: Int, x2: FloatArray) {
        val pre = config.echoModel.renderPreWindowSize
        val post = config.echoModel.renderPostWindowSize
        val windowStart = maxOf(0, filterDelayBlocks - pre)
        val windowEnd = filterDelayBlocks + post
        var idxStart = spectrumBuffer.offsetIndex(spectrumBuffer.read, windowStart)
        val idxStop = spectrumBuffer.offsetIndex(spectrumBuffer.read, windowEnd + 1)
        x2.fill(0f)
        if (numRenderChannels == 1) {
            while (idxStart != idxStop) {
                val channelPower = spectrumBuffer.buffer[idxStart][0]
                for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) if (channelPower[k] > x2[k]) x2[k] = channelPower[k]
                idxStart = spectrumBuffer.incIndex(idxStart)
            }
        } else {
            while (idxStart != idxStop) {
                val renderPower = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
                for (ch in 0 until numRenderChannels) {
                    val chPower = spectrumBuffer.buffer[idxStart][ch]
                    for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) renderPower[k] += chPower[k]
                }
                for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) if (renderPower[k] > x2[k]) x2[k] = renderPower[k]
                idxStart = spectrumBuffer.incIndex(idxStart)
            }
        }
    }

    private fun applyNoiseGate(x2: FloatArray) {
        val em = config.echoModel
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
            if (em.noiseGatePower > x2[k]) {
                val delta = em.noiseGatePower - x2[k]
                x2[k] = maxOf(0f, x2[k] - em.noiseGateSlope * delta)
            }
        }
    }

    private enum class ReverbType { Linear, NonLinear }
}

private fun copyPowerSpectra(src: Array<FloatArray>, dst: Array<FloatArray>) {
    for (ch in dst.indices) src[ch].copyInto(dst[ch])
}

private fun linearEstimateWithErle(s2Linear: Array<FloatArray>, erle: Array<FloatArray>, r2: Array<FloatArray>) {
    for (ch in r2.indices) for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
        r2[ch][k] = if (erle[ch][k] > 0f) s2Linear[ch][k] / erle[ch][k] else 0f
    }
}

private fun linearEstimateWithUncertainty(s2Linear: Array<FloatArray>, erleUncertainty: Float, r2: Array<FloatArray>) {
    for (ch in r2.indices) for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) r2[ch][k] = s2Linear[ch][k] * erleUncertainty
}

private fun nonLinearEstimate(echoPathGain: Float, x2: FloatArray, r2: Array<FloatArray>) {
    for (ch in r2.indices) for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) r2[ch][k] = x2[k] * echoPathGain
}
