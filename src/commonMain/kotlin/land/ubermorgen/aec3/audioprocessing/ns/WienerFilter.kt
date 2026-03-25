package land.ubermorgen.aec3.audioprocessing.ns

/**
 * Wiener filter estimator for NS frequency-domain suppression.
 * Port of `ns/wiener_filter.rs`.
 */
internal class WienerFilter(private val suppressionParams: SuppressionParams) {
    private val spectrumPrevProcess = FloatArray(FFT_SIZE_BY_2_PLUS_1)
    private val initialSpectralEstimate = FloatArray(FFT_SIZE_BY_2_PLUS_1)
    private val filter_ = FloatArray(FFT_SIZE_BY_2_PLUS_1) { 1f }

    fun update(
        numAnalyzedFrames: Int,
        noiseSpectrum: FloatArray,
        prevNoiseSpectrum: FloatArray,
        parametricNoiseSpectrum: FloatArray,
        signalSpectrum: FloatArray,
    ) {
        for (i in 0 until FFT_SIZE_BY_2_PLUS_1) {
            val prevTsa = spectrumPrevProcess[i] / (prevNoiseSpectrum[i] + 0.0001f) * filter_[i]

            val currentTsa = if (signalSpectrum[i] > noiseSpectrum[i])
                signalSpectrum[i] / (noiseSpectrum[i] + 0.0001f) - 1f
            else 0f

            val snrPrior = 0.98f * prevTsa + (1f - 0.98f) * currentTsa
            val updated = snrPrior / (suppressionParams.overSubtractionFactor + snrPrior)
            filter_[i] = updated.coerceIn(suppressionParams.minimumAttenuatingGain, 1f)
        }

        if (numAnalyzedFrames < SHORT_STARTUP_PHASE_BLOCKS) {
            val oneByShortStartup = 1f / SHORT_STARTUP_PHASE_BLOCKS.toFloat()
            for (i in 0 until FFT_SIZE_BY_2_PLUS_1) {
                initialSpectralEstimate[i] += signalSpectrum[i]
                var filterInitial = initialSpectralEstimate[i] -
                    suppressionParams.overSubtractionFactor * parametricNoiseSpectrum[i]
                filterInitial /= initialSpectralEstimate[i] + 0.0001f
                filterInitial = filterInitial.coerceIn(suppressionParams.minimumAttenuatingGain, 1f)

                filterInitial *= SHORT_STARTUP_PHASE_BLOCKS.toFloat() - numAnalyzedFrames.toFloat()
                filter_[i] *= numAnalyzedFrames.toFloat()
                filter_[i] += filterInitial
                filter_[i] *= oneByShortStartup
            }
        }

        signalSpectrum.copyInto(spectrumPrevProcess)
    }

    fun computeOverallScalingFactor(
        numAnalyzedFrames: Int,
        priorSpeechProbability: Float,
        energyBeforeFiltering: Float,
        energyAfterFiltering: Float,
    ): Float {
        if (!suppressionParams.useAttenuationAdjustment ||
            numAnalyzedFrames <= LONG_STARTUP_PHASE_BLOCKS
        ) return 1f

        var gain = sqrtFastApproximation(energyAfterFiltering / (energyBeforeFiltering + 1f))

        val bLim = 0.5f
        var scaleFactor1 = 1f
        if (gain > bLim) {
            scaleFactor1 = 1f + 1.3f * (gain - bLim)
            if (gain * scaleFactor1 > 1f) scaleFactor1 = 1f / gain
        }

        var scaleFactor2 = 1f
        if (gain < bLim) {
            gain = gain.coerceAtLeast(suppressionParams.minimumAttenuatingGain)
            scaleFactor2 = 1f - 0.3f * (bLim - gain)
        }

        return priorSpeechProbability * scaleFactor1 + (1f - priorSpeechProbability) * scaleFactor2
    }

    fun filter(): FloatArray = filter_
}
