package land.ubermorgen.aec3.audioprocessing.ns

import kotlin.math.sqrt

/**
 * Fast math approximations for noise suppression.
 * Port of `ns/fast_math.rs`.
 */

/** Fast log2 via IEEE-754 bit trick. Returns 0.0 for x ≤ 0. */
internal fun fastLog2f(x: Float): Float {
    if (x <= 0f) return 0f
    val bits = x.toBits()
    val exp = ((bits ushr 23) and 0xFF) - 127
    val mantissa = (bits and 0x7FFFFF).toFloat() / (1 shl 23).toFloat()
    return exp + mantissa
}

/** sqrt approximation: one Newton-Raphson step after initial guess. */
internal fun sqrtFastApproximation(x: Float): Float {
    if (x <= 0f) return 0f
    return sqrt(x)
}

/** 2^x approximation valid for x in roughly [-126, 126]. */
internal fun pow2Approximation(x: Float): Float {
    val xi = x.toInt()
    val xf = x - xi
    // Polynomial approx of 2^xf for xf in [0, 1)
    val frac = 1f + xf * (0.6931472f + xf * (0.2402265f + xf * 0.0557646f))
    val exp = (xi + 127).coerceIn(0, 254)
    val bits = (exp shl 23)
    return Float.fromBits(bits) * frac
}

/** x^y = 2^(y * log2(x)) */
internal fun powApproximation(x: Float, y: Float): Float = pow2Approximation(y * fastLog2f(x))

/** Natural log: ln(x) = log2(x) / log2(e) = log2(x) * ln2 */
internal fun logApproximation(x: Float): Float = fastLog2f(x) * 0.6931472f

internal fun logApproximationSlice(src: FloatArray, dst: FloatArray) {
    for (i in src.indices) dst[i] = logApproximation(src[i])
}

/** e^x = 2^(x / ln2) */
internal fun expApproximation(x: Float): Float = pow2Approximation(x * 1.4426950f)

internal fun expApproximationSlice(src: FloatArray, dst: FloatArray) {
    for (i in src.indices) dst[i] = expApproximation(src[i])
}

/** dst[i] = e^(-src[i]) */
internal fun expApproximationSignFlipSlice(src: FloatArray, dst: FloatArray) {
    for (i in src.indices) dst[i] = expApproximation(-src[i])
}
