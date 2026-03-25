package land.ubermorgen.aec3.audioprocessing.ns

/**
 * Signal model estimator used for speech probability computation.
 * Port of `ns/signal_model_estimator.rs`.
 */
internal class SignalModelEstimator {
    private var diffNormalization = 0f
    private var signalEnergySum = 0f
    private val histograms = Histograms()
    private var histogramAnalysisCounter = FEATURE_UPDATE_WINDOW_SIZE
    private val priorModelEstimator = PriorSignalModelEstimator(LRT_FEATURE_THR)
    private val features = SignalModel()

    fun adjustNormalization(numAnalyzedFrames: Int, signalEnergy: Float) {
        diffNormalization *= numAnalyzedFrames.toFloat()
        diffNormalization += signalEnergy
        diffNormalization /= numAnalyzedFrames + 1f
    }

    fun update(
        priorSnr: FloatArray,
        postSnr: FloatArray,
        conservativeNoiseSpectrum: FloatArray,
        signalSpectrum: FloatArray,
        signalSpectralSum: Float,
        signalEnergy: Float,
    ) {
        updateSpectralFlatness(signalSpectrum, signalSpectralSum)

        val spectralDiff = computeSpectralDiff(conservativeNoiseSpectrum, signalSpectrum, signalSpectralSum)
        features.spectralDiff += 0.3f * (spectralDiff - features.spectralDiff)

        signalEnergySum += signalEnergy

        histogramAnalysisCounter--
        if (histogramAnalysisCounter > 0) {
            histograms.update(
                Histograms.Features(
                    lrtValue = features.lrt,
                    spectralFlatnessValue = features.spectralFlatness,
                    spectralDiffValue = features.spectralDiff,
                )
            )
        } else {
            priorModelEstimator.update(histograms)
            histograms.clear()
            histogramAnalysisCounter = FEATURE_UPDATE_WINDOW_SIZE
            signalEnergySum /= FEATURE_UPDATE_WINDOW_SIZE
            diffNormalization = 0.5f * (signalEnergySum + diffNormalization)
            signalEnergySum = 0f
        }

        updateSpectralLrt(priorSnr, postSnr)
    }

    fun priorModel(): PriorSignalModel = priorModelEstimator.priorModel
    fun model(): SignalModel = features

    // -------------------------------------------------------------------------

    private fun updateSpectralFlatness(signalSpectrum: FloatArray, signalSpectralSum: Float) {
        val averaging = 0.3f
        if (signalSpectrum.drop(1).any { it == 0f }) {
            features.spectralFlatness -= averaging * features.spectralFlatness
            return
        }
        val oneByN = 1f / FFT_SIZE_BY_2_PLUS_1
        val avgNum = (1 until FFT_SIZE_BY_2_PLUS_1).sumOf { logApproximation(signalSpectrum[it]).toDouble() }
            .toFloat() * oneByN
        val avgDenom = (signalSpectralSum - signalSpectrum[0]) * oneByN
        val spectralTmp = expApproximation(avgNum) / avgDenom
        features.spectralFlatness += averaging * (spectralTmp - features.spectralFlatness)
    }

    private fun computeSpectralDiff(
        conservativeNoiseSpectrum: FloatArray,
        signalSpectrum: FloatArray,
        signalSpectralSum: Float,
    ): Float {
        val oneByN = 1f / FFT_SIZE_BY_2_PLUS_1
        val noiseAverage = conservativeNoiseSpectrum.sum() * oneByN
        val signalAverage = signalSpectralSum * oneByN

        var covariance = 0f
        var noiseVariance = 0f
        var signalVariance = 0f
        for (i in 0 until FFT_SIZE_BY_2_PLUS_1) {
            val sd = signalSpectrum[i] - signalAverage
            val nd = conservativeNoiseSpectrum[i] - noiseAverage
            covariance += sd * nd
            noiseVariance += nd * nd
            signalVariance += sd * sd
        }
        covariance *= oneByN
        noiseVariance *= oneByN
        signalVariance *= oneByN

        val spectralDiff = signalVariance - (covariance * covariance) / (noiseVariance + 0.0001f)
        return spectralDiff / (diffNormalization + 0.0001f)
    }

    private fun updateSpectralLrt(priorSnr: FloatArray, postSnr: FloatArray) {
        val oneByN = 1f / FFT_SIZE_BY_2_PLUS_1
        for (i in 0 until FFT_SIZE_BY_2_PLUS_1) {
            val tmp1 = 1f + 2f * priorSnr[i]
            val tmp2 = 2f * priorSnr[i] / (tmp1 + 0.0001f)
            val besselTmp = (postSnr[i] + 1f) * tmp2
            features.avgLogLrt[i] += 0.5f * (besselTmp - logApproximation(tmp1) - features.avgLogLrt[i])
        }
        features.lrt = features.avgLogLrt.sum() * oneByN
    }
}
