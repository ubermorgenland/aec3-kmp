package land.ubermorgen.aec3.audioprocessing.agc2

import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.INTERPOLATED_GAIN_CURVE_KNEE_POINTS
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.INTERPOLATED_GAIN_CURVE_TOTAL_POINTS

/**
 * Interpolated gain curve mirrored from WebRTC AGC2.
 * Port of `agc2/interpolated_gain_curve.rs`.
 */
internal class InterpolatedGainCurve {

    enum class GainCurveRegion {
        Identity, Knee, Limiter, Saturation
    }

    data class Stats(
        var lookUpsIdentityRegion: Int = 0,
        var lookUpsKneeRegion: Int = 0,
        var lookUpsLimiterRegion: Int = 0,
        var lookUpsSaturationRegion: Int = 0,
        var available: Boolean = false,
        var region: GainCurveRegion = GainCurveRegion.Identity,
        var regionDurationFrames: Long = 0L,
    )

    companion object {
        const val INPUT_LEVEL_SCALING_FACTOR: Float = 32768.0f
        const val MAX_INPUT_LEVEL_LINEAR: Float = 36766.300710566735f

        val APPROXIMATION_PARAMS_X: FloatArray = floatArrayOf(
            30057.296875f, 30148.986328125f, 30240.67578125f, 30424.052734375f,
            30607.4296875f, 30790.806640625f, 30974.18359375f, 31157.560546875f,
            31340.939453125f, 31524.31640625f, 31707.693359375f, 31891.0703125f,
            32074.447265625f, 32257.82421875f, 32441.201171875f, 32624.580078125f,
            32807.95703125f, 32991.33203125f, 33174.7109375f, 33358.08984375f,
            33541.46484375f, 33724.84375f, 33819.53515625f, 34009.5390625f,
            34200.05859375f, 34389.81640625f, 34674.48828125f, 35054.375f,
            35434.86328125f, 35814.81640625f, 36195.16796875f, 36575.03125f,
        )

        val APPROXIMATION_PARAMS_M: FloatArray = floatArrayOf(
            -3.515235675877192989e-07f, -1.050251626111275982e-06f, -2.085213736791047268e-06f,
            -3.443004743530764244e-06f, -4.773849468620028347e-06f, -6.077375928725814447e-06f,
            -7.353257842623861507e-06f, -8.601219633419532329e-06f, -9.821013009059242904e-06f,
            -1.101243378798244521e-05f, -1.217532644659513608e-05f, -1.330956911260727793e-05f,
            -1.441507538402220234e-05f, -1.549179251014720649e-05f, -1.653970684856176376e-05f,
            -1.755882840370759368e-05f, -1.854918446042574942e-05f, -1.951086778717581183e-05f,
            -2.044398024736437947e-05f, -2.134862734237685800e-05f, -2.222496914328075945e-05f,
            -2.265374678245279938e-05f, -2.242570917587727308e-05f, -2.220122041762806475e-05f,
            -2.198020956711843610e-05f, -2.176260204578284174e-05f, -2.133731686626560986e-05f,
            -2.092481918225530535e-05f, -2.052459603874012828e-05f, -2.013615448959171772e-05f,
            -1.975903069251216948e-05f, -1.939277899509761482e-05f,
        )

        val APPROXIMATION_PARAMS_Q: FloatArray = floatArrayOf(
            1.010565876960754395f, 1.031631827354431152f, 1.062929749488830566f,
            1.104239225387573242f, 1.144973039627075195f, 1.185109615325927734f,
            1.224629044532775879f, 1.263512492179870605f, 1.301741957664489746f,
            1.339300632476806641f, 1.376173257827758789f, 1.412345528602600098f,
            1.447803974151611328f, 1.482536554336547852f, 1.516532182693481445f,
            1.549780607223510742f, 1.582272171974182129f, 1.613999366760253906f,
            1.644955039024353027f, 1.675132393836975098f, 1.704526185989379883f,
            1.718986630439758301f, 1.711274504661560059f, 1.703639745712280273f,
            1.696081161499023438f, 1.688597679138183594f, 1.673851132392883301f,
            1.659391283988952637f, 1.645209431648254395f, 1.631297469139099121f,
            1.617647409439086914f, 1.604251742362976074f,
        )

        init {
            check(APPROXIMATION_PARAMS_X.size == INTERPOLATED_GAIN_CURVE_TOTAL_POINTS)
            check(APPROXIMATION_PARAMS_M.size == INTERPOLATED_GAIN_CURVE_TOTAL_POINTS)
            check(APPROXIMATION_PARAMS_Q.size == INTERPOLATED_GAIN_CURVE_TOTAL_POINTS)
        }
    }

    private val stats = Stats()

    fun getStats(): Stats = stats.copy()

    fun lookUpGainToApply(inputLevel: Float): Float {
        updateStats(inputLevel)

        if (inputLevel <= APPROXIMATION_PARAMS_X[0]) return 1.0f
        if (inputLevel >= MAX_INPUT_LEVEL_LINEAR) return 32768.0f / inputLevel

        // First index where APPROXIMATION_PARAMS_X[pos] >= inputLevel
        var pos = APPROXIMATION_PARAMS_X.binarySearch(inputLevel)
        if (pos < 0) {
            // binarySearch returns -(insertionPoint) - 1
            pos = -(pos + 1)
        }
        // We want: first element >= inputLevel, then subtract 1 to get the segment start
        // Since binarySearch finds exact or insertion point, pos is now insertionPoint
        val index = (pos - 1).coerceAtLeast(0)

        val gain = APPROXIMATION_PARAMS_M[index] * inputLevel + APPROXIMATION_PARAMS_Q[index]
        return gain.coerceAtLeast(0.0f)
    }

    private fun updateStats(inputLevel: Float) {
        stats.available = true

        val region = when {
            inputLevel < APPROXIMATION_PARAMS_X[0] -> {
                stats.lookUpsIdentityRegion++
                GainCurveRegion.Identity
            }
            inputLevel < APPROXIMATION_PARAMS_X[INTERPOLATED_GAIN_CURVE_KNEE_POINTS - 1] -> {
                stats.lookUpsKneeRegion++
                GainCurveRegion.Knee
            }
            inputLevel < MAX_INPUT_LEVEL_LINEAR -> {
                stats.lookUpsLimiterRegion++
                GainCurveRegion.Limiter
            }
            else -> {
                stats.lookUpsSaturationRegion++
                GainCurveRegion.Saturation
            }
        }

        if (region == stats.region) {
            stats.regionDurationFrames++
        } else {
            stats.regionDurationFrames = 0
            stats.region = region
        }
    }
}
