package land.ubermorgen.aec3.audioprocessing.ns

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Noise spectrum estimator.
 * Port of `ns/noise_estimator.rs`.
 */
internal class NoiseEstimator(private val suppressionParams: SuppressionParams) {
    private var whiteNoiseLevel = 0f
    private var pinkNoiseNumerator = 0f
    private var pinkNoiseExp = 0f
    private val prevNoiseSpectrum_ = FloatArray(FFT_SIZE_BY_2_PLUS_1)
    private val conservativeNoiseSpectrum_ = FloatArray(FFT_SIZE_BY_2_PLUS_1)
    private val parametricNoiseSpectrum_ = FloatArray(FFT_SIZE_BY_2_PLUS_1)
    private val noiseSpectrum_ = FloatArray(FFT_SIZE_BY_2_PLUS_1)
    private val quantileEstimator = QuantileNoiseEstimator()

    fun prepareAnalysis() {
        noiseSpectrum_.copyInto(prevNoiseSpectrum_)
    }

    fun preUpdate(numAnalyzedFrames: Int, signalSpectrum: FloatArray, signalSpectralSum: Float) {
        quantileEstimator.estimate(signalSpectrum, noiseSpectrum_)

        if (numAnalyzedFrames < SHORT_STARTUP_PHASE_BLOCKS) {
            val startBand = 5
            var sumLogILogMagn = 0f
            var sumLogI = 0f
            var sumLogISquare = 0f
            var sumLogMagn = 0f

            for (i in startBand until FFT_SIZE_BY_2_PLUS_1) {
                val logI = ln(i.toFloat())
                sumLogI += logI
                sumLogISquare += logI * logI
                val logSignal = logApproximation(signalSpectrum[i])
                sumLogMagn += logSignal
                sumLogILogMagn += logI * logSignal
            }

            val oneByFft = 1f / FFT_SIZE_BY_2_PLUS_1.toFloat()
            whiteNoiseLevel += signalSpectralSum * oneByFft * suppressionParams.overSubtractionFactor

            val bins = (FFT_SIZE_BY_2_PLUS_1 - startBand).toFloat()
            val denom = sumLogISquare * bins - sumLogI * sumLogI
            var pinkAdj = (sumLogISquare * sumLogMagn - sumLogI * sumLogILogMagn) / denom
            pinkAdj = max(0f, pinkAdj)
            pinkNoiseNumerator += pinkAdj

            pinkAdj = (sumLogI * sumLogMagn - bins * sumLogILogMagn) / denom
            pinkAdj = pinkAdj.coerceIn(0f, 1f)
            pinkNoiseExp += pinkAdj

            val oneByNumAnalyzedPlus1 = 1f / (numAnalyzedFrames + 1f)
            var parametricExp = 0f
            var parametricNum = 0f
            if (pinkNoiseExp > 0f) {
                parametricNum = expApproximation(pinkNoiseNumerator * oneByNumAnalyzedPlus1)
                parametricNum *= numAnalyzedFrames + 1f
                parametricExp = pinkNoiseExp * oneByNumAnalyzedPlus1
            }

            for (i in 0 until FFT_SIZE_BY_2_PLUS_1) {
                parametricNoiseSpectrum_[i] = if (pinkNoiseExp == 0f) {
                    whiteNoiseLevel
                } else {
                    val useBand = max(i, startBand).toFloat()
                    val parametricDenom = powApproximation(useBand, parametricExp)
                    parametricNum / parametricDenom
                }
            }

            val oneByShortStartup = 1f / SHORT_STARTUP_PHASE_BLOCKS.toFloat()
            for (i in 0 until FFT_SIZE_BY_2_PLUS_1) {
                noiseSpectrum_[i] *= numAnalyzedFrames.toFloat()
                val tmp = parametricNoiseSpectrum_[i] * (SHORT_STARTUP_PHASE_BLOCKS - numAnalyzedFrames).toFloat()
                noiseSpectrum_[i] += tmp * oneByNumAnalyzedPlus1
                noiseSpectrum_[i] *= oneByShortStartup
            }
        }
    }

    fun postUpdate(speechProbability: FloatArray, signalSpectrum: FloatArray) {
        val noiseUpdate = 0.9f
        var gamma = noiseUpdate

        for (i in 0 until FFT_SIZE_BY_2_PLUS_1) {
            val probSpeech = speechProbability[i]
            val probNonSpeech = 1f - probSpeech

            val noiseUpdateTmp = gamma * prevNoiseSpectrum_[i] +
                (1f - gamma) * (probNonSpeech * signalSpectrum[i] + probSpeech * prevNoiseSpectrum_[i])

            val gammaOld = gamma
            val probRange = 0.2f
            gamma = if (probSpeech > probRange) 0.99f else noiseUpdate

            if (probSpeech < probRange) {
                conservativeNoiseSpectrum_[i] += 0.05f * (signalSpectrum[i] - conservativeNoiseSpectrum_[i])
            }

            if (gamma == gammaOld) {
                noiseSpectrum_[i] = noiseUpdateTmp
            } else {
                noiseSpectrum_[i] = gamma * prevNoiseSpectrum_[i] +
                    (1f - gamma) * (probNonSpeech * signalSpectrum[i] + probSpeech * prevNoiseSpectrum_[i])
                noiseSpectrum_[i] = min(noiseSpectrum_[i], noiseUpdateTmp)
            }
        }
    }

    fun noiseSpectrum(): FloatArray = noiseSpectrum_
    fun prevNoiseSpectrum(): FloatArray = prevNoiseSpectrum_
    fun parametricNoiseSpectrum(): FloatArray = parametricNoiseSpectrum_
    fun conservativeNoiseSpectrum(): FloatArray = conservativeNoiseSpectrum_
}
