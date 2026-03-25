package land.ubermorgen.aec3.audioprocessing.agc2

import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.MAX_ABS_FLOAT_S16_VALUE
import kotlin.math.log10
import kotlin.math.pow

/**
 * Limiter gain curve in dB domain mirrored from WebRTC AGC2.
 * Port of `agc2/limiter_db_gain_curve.rs`.
 */
internal class LimiterDbGainCurve {

    companion object {
        const val LIMITER_MAX_INPUT_LEVEL_DBFS: Double = 1.0
        const val LIMITER_KNEE_SMOOTHNESS_DB: Double = 1.0
        const val LIMITER_COMPRESSION_RATIO: Double = 5.0

        private fun dbfsToFloatS16(dbfs: Double): Double =
            10.0.pow(dbfs / 20.0) * MAX_ABS_FLOAT_S16_VALUE.toDouble()

        private fun floatS16ToDbfs(linear: Double): Double =
            if (linear <= 0.0) Double.NEGATIVE_INFINITY
            else 20.0 * log10(linear / MAX_ABS_FLOAT_S16_VALUE.toDouble())

        private fun computeKneeStart(maxInputLevelDb: Double, kneeSmoothnessDd: Double, compressionRatio: Double): Double {
            check((compressionRatio - 1.0) * kneeSmoothnessDd / (2.0 * compressionRatio) < maxInputLevelDb)
            return -kneeSmoothnessDd / 2.0 - maxInputLevelDb / (compressionRatio - 1.0)
        }

        private fun computeKneeRegionPolynomial(
            kneeStartDbfs: Double,
            kneeSmoothnessDd: Double,
            compressionRatio: Double,
        ): DoubleArray {
            val a = (1.0 - compressionRatio) / (2.0 * kneeSmoothnessDd * compressionRatio)
            val b = 1.0 - 2.0 * a * kneeStartDbfs
            val c = a * kneeStartDbfs * kneeStartDbfs
            return doubleArrayOf(a, b, c)
        }

        private fun computeLimiterD1(maxInputLevelDb: Double, compressionRatio: Double): Double =
            (10.0.pow(-maxInputLevelDb / (20.0 * compressionRatio)) *
                (1.0 - compressionRatio) / compressionRatio) /
                MAX_ABS_FLOAT_S16_VALUE.toDouble()

        private fun computeLimiterD2(compressionRatio: Double): Double =
            (1.0 - 2.0 * compressionRatio) / compressionRatio

        private fun computeLimiterI2(
            maxInputLevelDb: Double,
            compressionRatio: Double,
            gainCurveLimiterI1: Double,
        ): Double {
            check(gainCurveLimiterI1 != 0.0)
            return 10.0.pow(-maxInputLevelDb / (20.0 * compressionRatio)) /
                gainCurveLimiterI1 /
                MAX_ABS_FLOAT_S16_VALUE.toDouble().pow(gainCurveLimiterI1 - 1.0)
        }
    }

    val maxInputLevelDb: Double = LIMITER_MAX_INPUT_LEVEL_DBFS
    val maxInputLevelLinear: Double
    val kneeStartDbfs: Double
    val kneeStartLinear: Double
    val limiterStartDbfs: Double
    val limiterStartLinear: Double
    private val kneeRegionPolynomial: DoubleArray
    private val gainCurveLimiterD1: Double
    private val gainCurveLimiterD2: Double
    private val gainCurveLimiterI1: Double
    private val gainCurveLimiterI2: Double

    init {
        val kneeSmoothnessDd = LIMITER_KNEE_SMOOTHNESS_DB
        val compressionRatio = LIMITER_COMPRESSION_RATIO
        check(kneeSmoothnessDd > 0.0)
        check(compressionRatio > 1.0)
        maxInputLevelLinear = dbfsToFloatS16(maxInputLevelDb)
        kneeStartDbfs = computeKneeStart(maxInputLevelDb, kneeSmoothnessDd, compressionRatio)
        kneeStartLinear = dbfsToFloatS16(kneeStartDbfs)
        limiterStartDbfs = kneeStartDbfs + kneeSmoothnessDd
        limiterStartLinear = dbfsToFloatS16(limiterStartDbfs)
        kneeRegionPolynomial = computeKneeRegionPolynomial(kneeStartDbfs, kneeSmoothnessDd, compressionRatio)
        gainCurveLimiterD1 = computeLimiterD1(maxInputLevelDb, compressionRatio)
        gainCurveLimiterD2 = computeLimiterD2(compressionRatio)
        gainCurveLimiterI1 = 1.0 / compressionRatio
        gainCurveLimiterI2 = computeLimiterI2(maxInputLevelDb, compressionRatio, gainCurveLimiterI1)
        check(maxInputLevelDb >= kneeStartDbfs + kneeSmoothnessDd)
    }

    fun getOutputLevelDbfs(inputLevelDbfs: Double): Double = when {
        inputLevelDbfs < kneeStartDbfs -> inputLevelDbfs
        inputLevelDbfs < limiterStartDbfs -> getKneeRegionOutputLevelDbfs(inputLevelDbfs)
        else -> getCompressorRegionOutputLevelDbfs(inputLevelDbfs)
    }

    fun getGainLinear(inputLevelLinear: Double): Double {
        if (inputLevelLinear < kneeStartLinear) return 1.0
        return dbfsToFloatS16(getOutputLevelDbfs(floatS16ToDbfs(inputLevelLinear))) / inputLevelLinear
    }

    fun getGainFirstDerivativeLinear(x: Double): Double {
        check(x >= limiterStartLinear - 1e-7 * MAX_ABS_FLOAT_S16_VALUE.toDouble())
        return gainCurveLimiterD1 * (x / MAX_ABS_FLOAT_S16_VALUE.toDouble()).pow(gainCurveLimiterD2)
    }

    fun getGainIntegralLinear(x0: Double, x1: Double): Double {
        check(x0 <= x1)
        check(x0 >= limiterStartLinear)
        val limiterIntegral = { x: Double -> gainCurveLimiterI2 * x.pow(gainCurveLimiterI1) }
        return limiterIntegral(x1) - limiterIntegral(x0)
    }

    private fun getKneeRegionOutputLevelDbfs(inputLevelDbfs: Double): Double =
        kneeRegionPolynomial[0] * inputLevelDbfs * inputLevelDbfs +
            kneeRegionPolynomial[1] * inputLevelDbfs +
            kneeRegionPolynomial[2]

    private fun getCompressorRegionOutputLevelDbfs(inputLevelDbfs: Double): Double =
        (inputLevelDbfs - maxInputLevelDb) / LIMITER_COMPRESSION_RATIO
}
