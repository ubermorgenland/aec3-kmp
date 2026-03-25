package land.ubermorgen.aec3.internal

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-Kotlin 128-point radix-2 Cooley-Tukey FFT.
 *
 * Replaces the `rustfft` crate dependency. All behaviour must match rustfft's
 * conventions so that [land.ubermorgen.aec3.audioprocessing.aec3.fft.Aec3Fft] produces
 * bit-identical results:
 *
 * - [forward]: standard DFT, no scaling.
 *   X[k] = Σ x[n] · exp(−2πi·k·n/N)
 *
 * - [inverse]: unnormalised IDFT (no 1/N factor), matching rustfft's
 *   `FftDirection::Inverse` output.
 *   x[n] = Σ X[k] · exp(+2πi·k·n/N)
 *
 * Both operate in-place on separate real/imag [FloatArray]s of length 128.
 */
internal object Fft {

    const val N = 128
    private const val LOG2_N = 7

    // Bit-reversal permutation table (7-bit reversal for N=128).
    private val bitRev: IntArray = IntArray(N) { i ->
        var x = i
        var r = 0
        repeat(LOG2_N) {
            r = (r shl 1) or (x and 1)
            x = x ushr 1
        }
        r
    }

    // Twiddle factors for the forward DFT: W_N^k = exp(−2πi·k/N).
    //   twRe[k] =  cos(2πk/N)   (real part)
    //   twIm[k] = −sin(2πk/N)   (imaginary part — note negative sign)
    private val twRe: FloatArray = FloatArray(N / 2) { k -> cos(2.0 * PI * k / N).toFloat() }
    private val twIm: FloatArray = FloatArray(N / 2) { k -> (-sin(2.0 * PI * k / N)).toFloat() }

    /**
     * In-place forward DFT (no scaling).
     * [re] and [im] are the real and imaginary parts; both must have length [N].
     */
    fun forward(re: FloatArray, im: FloatArray) {
        require(re.size == N && im.size == N) { "re/im must each have length $N" }

        // Step 1 — bit-reversal permutation
        for (i in 0 until N) {
            val j = bitRev[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }

        // Step 2 — LOG2_N butterfly stages (DIT Cooley-Tukey)
        var len = 2
        while (len <= N) {
            val halfLen = len ushr 1
            val step = N / len          // twiddle-table stride for this stage
            var i = 0
            while (i < N) {
                for (j in 0 until halfLen) {
                    val twIdx = j * step
                    val tR = twRe[twIdx]
                    val tI = twIm[twIdx]
                    val mIdx = i + j + halfLen
                    val vRe = tR * re[mIdx] - tI * im[mIdx]
                    val vIm = tR * im[mIdx] + tI * re[mIdx]
                    val uRe = re[i + j]
                    val uIm = im[i + j]
                    re[i + j] = uRe + vRe
                    im[i + j] = uIm + vIm
                    re[mIdx] = uRe - vRe
                    im[mIdx] = uIm - vIm
                }
                i += len
            }
            len = len shl 1
        }
    }

    /**
     * In-place unnormalised inverse DFT.
     * Computed as conj(forward(conj(X))), matching rustfft's `Inverse` output.
     * The caller is responsible for any 1/N or 0.5 scaling.
     */
    fun inverse(re: FloatArray, im: FloatArray) {
        require(re.size == N && im.size == N) { "re/im must each have length $N" }
        for (i in 0 until N) im[i] = -im[i]
        forward(re, im)
        for (i in 0 until N) im[i] = -im[i]
    }
}
