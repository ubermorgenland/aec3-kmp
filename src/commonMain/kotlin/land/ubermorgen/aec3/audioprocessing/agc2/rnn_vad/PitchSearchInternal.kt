package land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad

import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.BUF_SIZE_12_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.BUF_SIZE_24_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.FRAME_SIZE_20_MS_12_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.FRAME_SIZE_20_MS_24_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.INITIAL_NUM_LAGS_24_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.MAX_PITCH_24_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.MIN_PITCH_24_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.MIN_PITCH_48_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.NUM_LAGS_12_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.REFINE_NUM_LAGS_24_KHZ
import kotlin.math.sqrt

/**
 * Internal pitch-search primitives for RNN-VAD.
 * Port of `rnn_vad/pitch_search_internal.rs`.
 */

internal data class CandidatePitchPeriods(val best: Int, val secondBest: Int)
internal data class PitchInfo(val period: Int, val strength: Float)

private const val PITCH_NEIGHBORHOOD_RADIUS = 2

private val SUB_HARMONIC_MULTIPLIERS = intArrayOf(3, 2, 3, 2, 5, 2, 3, 2, 3, 2, 5, 2, 3, 2)
private val INITIAL_PITCH_PERIOD_THRESHOLDS = intArrayOf(
    20, 45, 80, 125, 180, 245, 320, 405, 500, 605, 720, 845, 980, 1125,
)

/** Performs 2x decimation without anti-aliasing filtering. */
internal fun decimate2x(src: FloatArray, dst: FloatArray) {
    require(src.size == BUF_SIZE_24_KHZ && dst.size == BUF_SIZE_12_KHZ)
    for (i in 0 until BUF_SIZE_12_KHZ) dst[i] = src[2 * i]
}

/** Computes sum of squared samples for every sliding 20 ms frame in the pitch buffer.
 *  [yEnergy] indices are inverted lags (0 = max lag). */
internal fun computeSlidingFrameSquareEnergies24khz(
    pitchBuffer: FloatArray,
    yEnergy: FloatArray,
) {
    require(pitchBuffer.size == BUF_SIZE_24_KHZ && yEnergy.size == REFINE_NUM_LAGS_24_KHZ)
    var yy = 0f
    for (i in 0 until FRAME_SIZE_20_MS_24_KHZ) yy += pitchBuffer[i] * pitchBuffer[i]
    yEnergy[0] = yy
    for (invertedLag in 0 until MAX_PITCH_24_KHZ) {
        yy -= pitchBuffer[invertedLag] * pitchBuffer[invertedLag]
        val next = pitchBuffer[invertedLag + FRAME_SIZE_20_MS_24_KHZ]
        yy += next * next
        yy = yy.coerceAtLeast(1f)
        yEnergy[invertedLag + 1] = yy
    }
}

/** Computes top-2 pitch-period candidates at 12 kHz. Returns inverted-lag indexed candidates. */
internal fun computePitchPeriod12khz(
    pitchBuffer: FloatArray,
    autoCorrelation: FloatArray,
): CandidatePitchPeriods {
    require(pitchBuffer.size == BUF_SIZE_12_KHZ && autoCorrelation.size == NUM_LAGS_12_KHZ)

    // Initial denominator: energy of pitch_buffer[0..FRAME_SIZE_20_MS_12_KHZ+1].
    var denominator = 1f
    for (i in 0..FRAME_SIZE_20_MS_12_KHZ) denominator += pitchBuffer[i] * pitchBuffer[i]

    var bestPeriodInvLag = 0
    var bestNum = -1f
    var bestDen = 0f
    var secondBestPeriodInvLag = 1
    var secondBestNum = -1f
    var secondBestDen = 0f

    for (invertedLag in 0 until NUM_LAGS_12_KHZ) {
        if (autoCorrelation[invertedLag] > 0f) {
            val num = autoCorrelation[invertedLag] * autoCorrelation[invertedLag]
            val den = denominator
            if (num * secondBestDen > secondBestNum * den) {
                if (num * bestDen > bestNum * den) {
                    secondBestPeriodInvLag = bestPeriodInvLag; secondBestNum = bestNum; secondBestDen = bestDen
                    bestPeriodInvLag = invertedLag; bestNum = num; bestDen = den
                } else {
                    secondBestPeriodInvLag = invertedLag; secondBestNum = num; secondBestDen = den
                }
            }
        }
        val yOld = pitchBuffer[invertedLag]
        val yNew = pitchBuffer[invertedLag + FRAME_SIZE_20_MS_12_KHZ]
        denominator -= yOld * yOld
        denominator += yNew * yNew
        denominator = denominator.coerceAtLeast(0f)
    }

    return CandidatePitchPeriods(best = bestPeriodInvLag, secondBest = secondBestPeriodInvLag)
}

/** Refines pitch period to 48 kHz using the 24 kHz pitch buffer and two 24 kHz candidates. */
internal fun computePitchPeriod48khz(
    pitchBuffer: FloatArray,
    yEnergy: FloatArray,
    pitchCandidates: CandidatePitchPeriods,
): Int {
    val autoCorrelation = FloatArray(INITIAL_NUM_LAGS_24_KHZ)
    val invertedLagsIndex = mutableListOf<Int>()

    val best = pitchCandidates.best
    val secondBest = pitchCandidates.secondBest
    val swap = best > secondBest

    val r1 = createInvertedLagRange(if (swap) secondBest else best)
    val r2 = createInvertedLagRange(if (swap) best else secondBest)

    if (r1.last + 1 >= r2.first) {
        computeAutoCorrelationRange(r1.first, r2.last, pitchBuffer, autoCorrelation, invertedLagsIndex)
    } else {
        computeAutoCorrelationRange(r1.first, r1.last, pitchBuffer, autoCorrelation, invertedLagsIndex)
        computeAutoCorrelationRange(r2.first, r2.last, pitchBuffer, autoCorrelation, invertedLagsIndex)
    }

    return computePitchPeriod48kFromCandidates(invertedLagsIndex, autoCorrelation, yEnergy)
}

/** Computes pitch period at 48 kHz searching an extended pitch range; updates last-pitch state. */
internal fun computeExtendedPitchPeriod48khz(
    pitchBuffer: FloatArray,
    yEnergy: FloatArray,
    initialPitchPeriod48khz: Int,
    lastPitch48khz: PitchInfo,
): PitchInfo {
    val xEnergy = yEnergy[MAX_PITCH_24_KHZ]

    fun pitchStrength(xy: Float, yy: Float): Float = xy / sqrt(1f + xEnergy * yy)

    var bestPeriod = (initialPitchPeriod48khz / 2).coerceAtMost(MAX_PITCH_24_KHZ - 1)
    var bestXy = computeAutoCorrelation24k(MAX_PITCH_24_KHZ - bestPeriod, pitchBuffer)
    var bestYEnergy = yEnergy[MAX_PITCH_24_KHZ - bestPeriod]
    var bestStrength = pitchStrength(bestXy, bestYEnergy)

    val initialPitch = PitchInfo(bestPeriod, bestStrength)
    val lastPitch = PitchInfo(lastPitch48khz.period / 2, lastPitch48khz.strength)

    val maxPeriodDivisor = (2 * initialPitch.period) / (2 * MIN_PITCH_24_KHZ - 1)
    for (periodDivisor in 2..maxPeriodDivisor) {
        val altPeriod = getAlternativePitchPeriod(initialPitch.period, 1, periodDivisor)
        var dualAltPeriod = getAlternativePitchPeriod(
            initialPitch.period,
            SUB_HARMONIC_MULTIPLIERS[periodDivisor - 2],
            periodDivisor,
        )
        if (periodDivisor == 2 && dualAltPeriod > MAX_PITCH_24_KHZ) {
            dualAltPeriod = initialPitch.period
        }

        val xyPrimary = computeAutoCorrelation24k(MAX_PITCH_24_KHZ - altPeriod, pitchBuffer)
        val xySecondary = computeAutoCorrelation24k(MAX_PITCH_24_KHZ - dualAltPeriod, pitchBuffer)
        val xy = 0.5f * (xyPrimary + xySecondary)
        val yy = 0.5f * (
            yEnergy[MAX_PITCH_24_KHZ - altPeriod] + yEnergy[MAX_PITCH_24_KHZ - dualAltPeriod]
        )
        val altStrength = pitchStrength(xy, yy)
        val alternativePitch = PitchInfo(altPeriod, altStrength)

        if (isAlternativePitchStrongerThanInitial(lastPitch, initialPitch, alternativePitch, periodDivisor)) {
            bestPeriod = altPeriod; bestXy = xy; bestYEnergy = yy; bestStrength = altStrength
        }
    }

    bestXy = bestXy.coerceAtLeast(0f)
    var finalStrength = if (bestYEnergy <= bestXy) 1f else bestXy / (bestYEnergy + 1f)
    finalStrength = finalStrength.coerceAtMost(bestStrength)

    val finalPeriod48khz = MIN_PITCH_48_KHZ.coerceAtLeast(
        pitchPseudoInterpolationLagPitchBuf(bestPeriod, pitchBuffer)
    )
    return PitchInfo(finalPeriod48khz, finalStrength)
}

// ---- Private helpers ----

private fun computeAutoCorrelation24k(invertedLag: Int, pitchBuffer: FloatArray): Float {
    val xStart = MAX_PITCH_24_KHZ
    var acc = 0f
    for (i in 0 until FRAME_SIZE_20_MS_24_KHZ) acc += pitchBuffer[xStart + i] * pitchBuffer[invertedLag + i]
    return acc
}

private fun getPitchPseudoInterpolationOffset(prev: Float, curr: Float, next: Float): Int = when {
    (next - prev) > 0.7f * (curr - prev) -> 1
    (prev - next) > 0.7f * (curr - next) -> -1
    else -> 0
}

private fun pitchPseudoInterpolationLagPitchBuf(lag: Int, pitchBuffer: FloatArray): Int {
    var offset = 0
    if (lag > 0 && lag < MAX_PITCH_24_KHZ) {
        val invertedLag = MAX_PITCH_24_KHZ - lag
        offset = getPitchPseudoInterpolationOffset(
            computeAutoCorrelation24k(invertedLag + 1, pitchBuffer),
            computeAutoCorrelation24k(invertedLag, pitchBuffer),
            computeAutoCorrelation24k(invertedLag - 1, pitchBuffer),
        )
    }
    return 2 * lag + offset
}

private fun createInvertedLagRange(invertedLag: Int): IntRange {
    val lo = (invertedLag - PITCH_NEIGHBORHOOD_RADIUS).coerceAtLeast(0)
    val hi = (invertedLag + PITCH_NEIGHBORHOOD_RADIUS).coerceAtMost(INITIAL_NUM_LAGS_24_KHZ - 1)
    return lo..hi
}

private fun computeAutoCorrelationRange(
    minLag: Int,
    maxLag: Int,
    pitchBuffer: FloatArray,
    autoCorrelation: FloatArray,
    index: MutableList<Int>,
) {
    if (minLag > 0) autoCorrelation[minLag - 1] = 0f
    if (maxLag < INITIAL_NUM_LAGS_24_KHZ - 1) autoCorrelation[maxLag + 1] = 0f
    for (invertedLag in minLag..maxLag) {
        autoCorrelation[invertedLag] = computeAutoCorrelation24k(invertedLag, pitchBuffer)
        index.add(invertedLag)
    }
}

private fun computePitchPeriod48kFromCandidates(
    invertedLags: List<Int>,
    autoCorrelation: FloatArray,
    yEnergy: FloatArray,
): Int {
    var bestInvertedLag = 0
    var bestNumerator = -1f
    var bestDenominator = 0f

    for (invertedLag in invertedLags) {
        if (autoCorrelation[invertedLag] > 0f) {
            val numerator = autoCorrelation[invertedLag] * autoCorrelation[invertedLag]
            val denominator = yEnergy[invertedLag]
            if (numerator * bestDenominator > bestNumerator * denominator) {
                bestInvertedLag = invertedLag; bestNumerator = numerator; bestDenominator = denominator
            }
        }
    }

    if (bestInvertedLag == 0 || bestInvertedLag >= INITIAL_NUM_LAGS_24_KHZ - 1) {
        return bestInvertedLag * 2
    }

    val offset = getPitchPseudoInterpolationOffset(
        autoCorrelation[bestInvertedLag + 1],
        autoCorrelation[bestInvertedLag],
        autoCorrelation[bestInvertedLag - 1],
    )
    return 2 * bestInvertedLag + offset
}

private fun getAlternativePitchPeriod(period: Int, multiplier: Int, divisor: Int): Int =
    (2 * multiplier * period + divisor) / (2 * divisor)

private fun isAlternativePitchStrongerThanInitial(
    last: PitchInfo,
    initial: PitchInfo,
    alternative: PitchInfo,
    periodDivisor: Int,
): Boolean {
    val diff = alternative.period - last.period
    var lowerThresholdTerm = when {
        diff in -1..1 -> last.strength
        kotlin.math.abs(diff) == 2 &&
            initial.period > INITIAL_PITCH_PERIOD_THRESHOLDS[periodDivisor - 2] -> 0.5f * last.strength
        else -> 0f
    }

    var threshold = (0.7f * initial.strength - lowerThresholdTerm).coerceAtLeast(0.3f)
    if (alternative.period < 3 * MIN_PITCH_24_KHZ) {
        threshold = (0.85f * initial.strength - lowerThresholdTerm).coerceAtLeast(0.4f)
    } else if (alternative.period < 2 * MIN_PITCH_24_KHZ) {
        threshold = (0.9f * initial.strength - lowerThresholdTerm).coerceAtLeast(0.5f)
    }

    return alternative.strength > threshold
}
