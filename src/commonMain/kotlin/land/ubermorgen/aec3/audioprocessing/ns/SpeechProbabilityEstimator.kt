package land.ubermorgen.aec3.audioprocessing.ns

import kotlin.math.tanh

/**
 * Speech probability estimator for NS.
 * Port of `ns/speech_probability_estimator.rs`.
 */
internal class SpeechProbabilityEstimator {
    private val signalModelEstimator = SignalModelEstimator()
    private var priorSpeechProb = 0.5f
    private val speechProbability_ = FloatArray(FFT_SIZE_BY_2_PLUS_1)

    fun update(
        numAnalyzedFrames: Int,
        priorSnr: FloatArray,
        postSnr: FloatArray,
        conservativeNoiseSpectrum: FloatArray,
        signalSpectrum: FloatArray,
        signalSpectralSum: Float,
        signalEnergy: Float,
    ) {
        if (numAnalyzedFrames < LONG_STARTUP_PHASE_BLOCKS) {
            signalModelEstimator.adjustNormalization(numAnalyzedFrames, signalEnergy)
        }
        signalModelEstimator.update(
            priorSnr, postSnr, conservativeNoiseSpectrum,
            signalSpectrum, signalSpectralSum, signalEnergy,
        )

        val model = signalModelEstimator.model()
        val priorModel = signalModelEstimator.priorModel()

        val widthPrior0 = 4.0f
        val widthPrior1 = 2.0f * widthPrior0

        var widthPrior = if (model.lrt < priorModel.lrt) widthPrior1 else widthPrior0
        val indicator0 = 0.5f * (tanh((widthPrior * (model.lrt - priorModel.lrt)).toDouble()).toFloat() + 1f)

        widthPrior = if (model.spectralFlatness > priorModel.flatnessThreshold) widthPrior1 else widthPrior0
        val indicator1 = 0.5f * (tanh(
            (widthPrior * (priorModel.flatnessThreshold - model.spectralFlatness)).toDouble()
        ).toFloat() + 1f)

        widthPrior = if (model.spectralDiff < priorModel.templateDiffThreshold) widthPrior1 else widthPrior0
        val indicator2 = 0.5f * (tanh(
            (widthPrior * (model.spectralDiff - priorModel.templateDiffThreshold)).toDouble()
        ).toFloat() + 1f)

        val indPrior = priorModel.lrtWeighting * indicator0 +
            priorModel.flatnessWeighting * indicator1 +
            priorModel.differenceWeighting * indicator2

        priorSpeechProb += 0.1f * (indPrior - priorSpeechProb)
        priorSpeechProb = priorSpeechProb.coerceIn(0.01f, 1.0f)

        val gainPrior = (1f - priorSpeechProb) / (priorSpeechProb + 0.0001f)
        val invLrt = FloatArray(FFT_SIZE_BY_2_PLUS_1)
        expApproximationSignFlipSlice(model.avgLogLrt, invLrt)

        for (i in 0 until FFT_SIZE_BY_2_PLUS_1) {
            speechProbability_[i] = 1f / (1f + gainPrior * invLrt[i])
        }
    }

    fun priorProbability(): Float = priorSpeechProb
    fun probability(): FloatArray = speechProbability_
}
