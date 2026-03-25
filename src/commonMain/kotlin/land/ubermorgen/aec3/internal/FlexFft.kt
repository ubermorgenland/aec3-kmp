package land.ubermorgen.aec3.internal

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * General-purpose FFT for any positive N.
 *
 * For power-of-2 N: iterative radix-2 Cooley-Tukey.
 * For other N: Bluestein's chirp-z algorithm with inner power-of-2 FFT.
 *
 * Convention (matches rustfft):
 * - [forward]: unnormalized DFT — X[k] = Σ x[n]·exp(−2πi·k·n/N)
 * - [inverse]: unnormalized IDFT (no 1/N factor) — computed as conj(forward(conj(X)))
 *
 * Both operate in-place on separate real/imag [FloatArray]s of length [n].
 */
internal class FlexFft(val n: Int) {

    private val isPow2: Boolean = n > 0 && (n and (n - 1)) == 0

    /** Size of the inner radix-2 FFT (= n if power-of-2, else nextPow2(2n−1)). */
    private val m: Int = if (isPow2) n else nextPow2(2 * n - 1)

    private val log2M: Int

    // Twiddle factors for radix-2 inner FFT of size m.
    // twRe[k] = cos(2πk/m), twIm[k] = −sin(2πk/m)
    private val twRe: FloatArray
    private val twIm: FloatArray
    private val bitRev: IntArray

    // Bluestein state — only allocated when !isPow2
    private val chirpRe: FloatArray   // Re(exp(+πi·k²/N)), k=0..N-1
    private val chirpIm: FloatArray   // Im(exp(+πi·k²/N)), k=0..N-1
    private val bFftRe: FloatArray    // Re(FFT_m(b_circ)), size m
    private val bFftIm: FloatArray    // Im(FFT_m(b_circ)), size m

    // Reusable work buffers of size m (shared across calls — not thread-safe)
    private val workRe: FloatArray
    private val workIm: FloatArray

    init {
        require(n > 0) { "FFT size must be positive, got $n" }

        // Compute log2(m)
        var tmp = m
        var log2 = 0
        while (tmp > 1) { tmp = tmp ushr 1; log2++ }
        log2M = log2

        // Twiddle factors for the inner radix-2 FFT of size m
        twRe = FloatArray(m / 2) { k -> cos(2.0 * PI * k / m).toFloat() }
        twIm = FloatArray(m / 2) { k -> (-sin(2.0 * PI * k / m)).toFloat() }

        // Bit-reversal permutation table (log2M-bit reversal)
        bitRev = IntArray(m) { i ->
            var x = i; var r = 0
            repeat(log2M) { r = (r shl 1) or (x and 1); x = x ushr 1 }
            r
        }

        workRe = FloatArray(m)
        workIm = FloatArray(m)

        if (!isPow2) {
            // chirp[k] = exp(+πi·k²/N)
            chirpRe = FloatArray(n) { k -> cos(PI * k.toDouble() * k / n).toFloat() }
            chirpIm = FloatArray(n) { k -> sin(PI * k.toDouble() * k / n).toFloat() }

            // Build b_circ of size m:
            //   b_circ[0]   = 1
            //   b_circ[k]   = chirp[k]   for k = 1..N-1
            //   b_circ[m-k] = chirp[k]   for k = 1..N-1  (b is even: b[-k] = b[k])
            //   all other entries = 0
            val bCircRe = FloatArray(m)
            val bCircIm = FloatArray(m)
            bCircRe[0] = 1.0f
            for (k in 1 until n) {
                bCircRe[k]     = chirpRe[k]
                bCircIm[k]     = chirpIm[k]
                bCircRe[m - k] = chirpRe[k]
                bCircIm[m - k] = chirpIm[k]
            }

            // Precompute FFT_m(b_circ) — store into work buffers then save
            bCircRe.copyInto(workRe)
            bCircIm.copyInto(workIm)
            radix2Forward(workRe, workIm)
            bFftRe = workRe.copyOf()
            bFftIm = workIm.copyOf()
        } else {
            chirpRe = FloatArray(0)
            chirpIm = FloatArray(0)
            bFftRe  = FloatArray(0)
            bFftIm  = FloatArray(0)
        }
    }

    /** In-place forward DFT (unnormalized). [re] and [im] must each have length [n]. */
    fun forward(re: FloatArray, im: FloatArray) {
        require(re.size == n && im.size == n) { "re/im must have length $n" }
        if (isPow2) {
            radix2Forward(re, im)           // direct: m == n, operates on re/im
        } else {
            bluesteinForward(re, im)
        }
    }

    /**
     * In-place unnormalized inverse DFT.
     * Computed as conj(forward(conj(X))), matching rustfft's `Inverse` convention.
     * The caller is responsible for any 1/N scaling.
     */
    fun inverse(re: FloatArray, im: FloatArray) {
        require(re.size == n && im.size == n) { "re/im must have length $n" }
        for (i in 0 until n) im[i] = -im[i]
        forward(re, im)
        for (i in 0 until n) im[i] = -im[i]
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    /**
     * In-place iterative radix-2 DIT Cooley-Tukey FFT operating on arrays of
     * length [m] (the inner power-of-2 size).
     */
    private fun radix2Forward(re: FloatArray, im: FloatArray) {
        // Bit-reversal permutation
        for (i in 0 until m) {
            val j = bitRev[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        // log2M butterfly stages
        var len = 2
        while (len <= m) {
            val halfLen = len ushr 1
            val step = m / len         // twiddle-table stride for this stage
            var i = 0
            while (i < m) {
                for (j in 0 until halfLen) {
                    val twIdx = j * step
                    val tR = twRe[twIdx]; val tI = twIm[twIdx]
                    val mIdx = i + j + halfLen
                    val vRe = tR * re[mIdx] - tI * im[mIdx]
                    val vIm = tR * im[mIdx] + tI * re[mIdx]
                    val uRe = re[i + j]; val uIm = im[i + j]
                    re[i + j] = uRe + vRe; im[i + j] = uIm + vIm
                    re[mIdx]  = uRe - vRe; im[mIdx]  = uIm - vIm
                }
                i += len
            }
            len = len shl 1
        }
    }

    /**
     * Bluestein's algorithm for forward DFT when N is not a power of 2.
     *
     *   X[k] = conj(chirp[k]) · IFFT_m(FFT_m(a) · FFT_m(b_circ))[k] / m
     *
     * where a[n] = x[n] · conj(chirp[n]) and chirp[n] = exp(+πi·n²/N).
     */
    private fun bluesteinForward(re: FloatArray, im: FloatArray) {
        // Step 1 — form a[k] = x[k] · conj(chirp[k]) and zero-pad to size m
        for (k in 0 until n) {
            val xRe = re[k]; val xIm = im[k]
            workRe[k] = xRe * chirpRe[k] + xIm * chirpIm[k]   // Re(x · conj(chirp))
            workIm[k] = xIm * chirpRe[k] - xRe * chirpIm[k]   // Im(x · conj(chirp))
        }
        workRe.fill(0f, n, m)
        workIm.fill(0f, n, m)

        // Step 2 — A = FFT_m(a)
        radix2Forward(workRe, workIm)

        // Step 3 — C = A · B_fft  (complex multiply, using precomputed bFft)
        for (k in 0 until m) {
            val aRe = workRe[k]; val aIm = workIm[k]
            val bRe = bFftRe[k]; val bIm = bFftIm[k]
            workRe[k] = aRe * bRe - aIm * bIm
            workIm[k] = aRe * bIm + aIm * bRe
        }

        // Step 4 — c = IFFT_m(C)  ≡  conj(FFT_m(conj(C)))  [unnormalized]
        for (k in 0 until m) workIm[k] = -workIm[k]
        radix2Forward(workRe, workIm)
        for (k in 0 until m) workIm[k] = -workIm[k]

        // Step 5 — scale by 1/m then multiply by conj(chirp[k])
        val scale = 1f / m
        for (k in 0 until n) {
            val cRe = workRe[k] * scale; val cIm = workIm[k] * scale
            re[k] = cRe * chirpRe[k] + cIm * chirpIm[k]   // Re(conj(chirp[k]) · c[k])
            im[k] = cIm * chirpRe[k] - cRe * chirpIm[k]   // Im(conj(chirp[k]) · c[k])
        }
    }

    private companion object {
        fun nextPow2(x: Int): Int {
            var p = 1
            while (p < x) p = p shl 1
            return p
        }
    }
}
