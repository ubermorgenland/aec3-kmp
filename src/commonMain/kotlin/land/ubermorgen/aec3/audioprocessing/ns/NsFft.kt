package land.ubermorgen.aec3.audioprocessing.ns

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 256-point FFT wrapper for the noise suppressor.
 * Port of `ns/ns_fft.rs`.
 *
 * Provides the same half-complex real/imag split interface used by NoiseSuppressor.
 * Uses a pure-Kotlin Cooley-Tukey radix-2 DIT FFT.
 */
internal class NsFft {
    companion object {
        // Precomputed bit-reversal table for N=256 (8 bits)
        private val BIT_REV = IntArray(FFT_SIZE) { i ->
            var x = i; var r = 0
            repeat(8) { r = (r shl 1) or (x and 1); x = x ushr 1 }
            r
        }
        // Twiddle factors: twRe[k] = cos(-2π k/N), twIm[k] = sin(-2π k/N)
        private val TW_RE = FloatArray(FFT_SIZE / 2) { k -> cos(2.0 * PI * k / FFT_SIZE).toFloat() }
        private val TW_IM = FloatArray(FFT_SIZE / 2) { k -> (-sin(2.0 * PI * k / FFT_SIZE)).toFloat() }
    }

    /**
     * Forward FFT: fills real[0..N] and imag[0..N] from timeData[0..N].
     * DC/Nyquist imaginary parts are set to 0 (half-complex convention).
     */
    fun fft(timeData: FloatArray, real: FloatArray, imag: FloatArray) {
        val re = FloatArray(FFT_SIZE)
        val im = FloatArray(FFT_SIZE)
        for (i in 0 until FFT_SIZE) re[i] = timeData[i]

        forward(re, im)

        real[0] = re[0]; imag[0] = 0f
        real[FFT_SIZE_BY_2_PLUS_1 - 1] = re[FFT_SIZE / 2]; imag[FFT_SIZE_BY_2_PLUS_1 - 1] = 0f
        for (i in 1 until FFT_SIZE_BY_2_PLUS_1 - 1) {
            real[i] = re[i]; imag[i] = im[i]
        }
    }

    /**
     * Inverse FFT: reconstructs timeData from half-complex real/imag.
     * Scaled by 2/N to match the C++ Ooura inverse path.
     */
    fun ifft(real: FloatArray, imag: FloatArray, timeData: FloatArray) {
        val re = FloatArray(FFT_SIZE)
        val im = FloatArray(FFT_SIZE)

        re[0] = real[0]; im[0] = 0f
        re[FFT_SIZE / 2] = real[FFT_SIZE_BY_2_PLUS_1 - 1]; im[FFT_SIZE / 2] = 0f

        for (i in 1 until FFT_SIZE_BY_2_PLUS_1 - 1) {
            re[i] = real[i]; im[i] = imag[i]
            re[FFT_SIZE - i] = real[i]; im[FFT_SIZE - i] = -imag[i]
        }

        // Inverse = conj(FFT(conj(x))) / N, then scale by 2/N total → just forward + conj + 2/N
        // Negate imaginary parts, run forward FFT, then output re * (2/N)
        for (i in 0 until FFT_SIZE) im[i] = -im[i]
        forward(re, im)

        val scaling = 2f / FFT_SIZE
        for (i in 0 until FFT_SIZE) timeData[i] = re[i] * scaling
    }

    // -------------------------------------------------------------------------
    // Radix-2 DIT in-place FFT (N=256)
    // -------------------------------------------------------------------------

    private fun forward(re: FloatArray, im: FloatArray) {
        // Bit-reversal permutation
        for (i in 0 until FFT_SIZE) {
            val j = BIT_REV[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        // Butterfly stages
        var len = 1
        while (len < FFT_SIZE) {
            val step = FFT_SIZE / (2 * len)
            for (i in 0 until FFT_SIZE step 2 * len) {
                for (j in 0 until len) {
                    val k = j * step
                    val wr = TW_RE[k]; val wi = TW_IM[k]
                    val u = i + j; val v = u + len
                    val tr = wr * re[v] - wi * im[v]
                    val ti = wr * im[v] + wi * re[v]
                    re[v] = re[u] - tr; im[v] = im[u] - ti
                    re[u] += tr;         im[u] += ti
                }
            }
            len *= 2
        }
    }
}
