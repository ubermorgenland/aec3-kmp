package land.ubermorgen.aec3.audioprocessing.aec3.fft

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.internal.Fft

/**
 * AEC3 FFT wrapper.
 *
 * Direct port of `audio_processing/aec3/aec3_fft.rs`.
 * Uses the pure-Kotlin [Fft] singleton instead of `rustfft`.
 *
 * Scaling convention (matches WebRTC / rustfft):
 * - Forward: unnormalised (no 1/N)
 * - Inverse:  rustfft returns Σ X·exp(+j) without 1/N; we then multiply by 0.5,
 *   giving an effective gain of N/2 = 64 per round-trip.
 */
class Aec3Fft {

    /**
     * Forward FFT.
     *
     * [x] is the 128-sample real input; on return it contains the packed complex
     * spectrum in WebRTC "packed real" format:
     * `[DC_re, Nyquist_re, bin1_re, bin1_im, …, bin63_re, bin63_im]`
     *
     * [fftData] receives the positive-frequency bins (0 … 64).
     */
    fun fft(x: FloatArray, fftData: FftData) {
        require(x.size == FFT_LENGTH) { "x must have length $FFT_LENGTH" }

        val re = x.copyOf()                      // real input; imaginary = 0
        val im = FloatArray(FFT_LENGTH)
        Fft.forward(re, im)

        // --- copy positive-frequency bins into fftData ---
        fftData.re[0] = re[0]; fftData.im[0] = 0f
        fftData.re[FFT_LENGTH_BY_2] = re[FFT_LENGTH_BY_2]; fftData.im[FFT_LENGTH_BY_2] = 0f
        for (k in 1 until FFT_LENGTH_BY_2) {
            fftData.re[k] = re[k]
            fftData.im[k] = im[k]
        }

        // --- pack complex spectrum back into x (WebRTC packed-real layout) ---
        x[0] = re[0]
        x[1] = re[FFT_LENGTH_BY_2]
        var idx = 2
        for (k in 1 until FFT_LENGTH_BY_2) {
            x[idx++] = re[k]
            x[idx++] = im[k]
        }
    }

    /**
     * Inverse FFT.
     *
     * Expands [fftData] to the full conjugate-symmetric spectrum, applies the
     * unnormalised IDFT, and scales by 0.5 into [x].
     */
    fun ifft(fftData: FftData, x: FloatArray) {
        require(x.size == FFT_LENGTH) { "x must have length $FFT_LENGTH" }

        val re = FloatArray(FFT_LENGTH)
        val im = FloatArray(FFT_LENGTH)

        // Expand half-spectrum to full conjugate-symmetric form
        re[0] = fftData.re[0]; im[0] = 0f
        re[FFT_LENGTH_BY_2] = fftData.re[FFT_LENGTH_BY_2]; im[FFT_LENGTH_BY_2] = 0f
        for (k in 1 until FFT_LENGTH_BY_2) {
            re[k] = fftData.re[k]
            im[k] = fftData.im[k]
            re[FFT_LENGTH - k] = fftData.re[k]
            im[FFT_LENGTH - k] = -fftData.im[k]
        }

        Fft.inverse(re, im)                  // unnormalised IDFT

        for (i in 0 until FFT_LENGTH) {
            x[i] = re[i] * 0.5f             // match WebRTC / rustfft scaling
        }
    }

    /**
     * Zero-padded FFT: input occupies the upper half of the 128-pt frame;
     * lower half is zero-padded.
     *
     * Supported windows: [Window.Rectangular], [Window.Hanning].
     * [Window.SqrtHanning] is not supported (throws [IllegalArgumentException]).
     */
    fun zeroPaddedFft(input: FloatArray, window: Window, fftData: FftData) {
        require(input.size == FFT_LENGTH_BY_2) { "input must have length $FFT_LENGTH_BY_2" }
        val data = FloatArray(FFT_LENGTH)
        when (window) {
            Window.Rectangular -> {
                input.copyInto(data, destinationOffset = FFT_LENGTH_BY_2)
            }
            Window.Hanning -> {
                for (i in 0 until FFT_LENGTH_BY_2) {
                    data[FFT_LENGTH_BY_2 + i] = input[i] * HANNING_64[i]
                }
            }
            Window.SqrtHanning -> error("Window.SqrtHanning is not supported for zero-padded FFTs")
        }
        fft(data, fftData)
    }

    /**
     * Padded FFT: [xOld] goes in the lower half, [x] in the upper half.
     * Equivalent to calling [paddedFftWithWindow] with [Window.Rectangular].
     */
    fun paddedFft(x: FloatArray, xOld: FloatArray, fftData: FftData) {
        paddedFftWithWindow(x, xOld, Window.Rectangular, fftData)
    }

    /**
     * Padded FFT with an explicit window.
     *
     * Supported windows: [Window.Rectangular], [Window.SqrtHanning].
     * [Window.Hanning] is not supported (throws [IllegalArgumentException]).
     */
    fun paddedFftWithWindow(
        x: FloatArray,
        xOld: FloatArray,
        window: Window,
        fftData: FftData,
    ) {
        require(x.size == FFT_LENGTH_BY_2) { "x must have length $FFT_LENGTH_BY_2" }
        require(xOld.size == FFT_LENGTH_BY_2) { "xOld must have length $FFT_LENGTH_BY_2" }
        val data = FloatArray(FFT_LENGTH)
        when (window) {
            Window.Rectangular -> {
                xOld.copyInto(data)
                x.copyInto(data, destinationOffset = FFT_LENGTH_BY_2)
            }
            Window.Hanning -> error("Window.Hanning is not supported for padded FFTs")
            Window.SqrtHanning -> {
                for (i in 0 until FFT_LENGTH_BY_2) {
                    data[i] = xOld[i] * SQRT_HANNING_128[i]
                    data[FFT_LENGTH_BY_2 + i] = x[i] * SQRT_HANNING_128[FFT_LENGTH_BY_2 + i]
                }
            }
        }
        fft(data, fftData)
    }

    // -------------------------------------------------------------------------
    // Window functions
    // -------------------------------------------------------------------------

    enum class Window { Rectangular, Hanning, SqrtHanning }

    companion object {

        // 64-point Hanning window (for zero-padded FFTs)
        private val HANNING_64 = floatArrayOf(
            0f, 0.00248461f, 0.00991376f, 0.0222136f, 0.03926189f, 0.06088921f,
            0.08688061f, 0.11697778f, 0.15088159f, 0.1882551f, 0.22872687f, 0.27189467f,
            0.31732949f, 0.36457977f, 0.41317591f, 0.46263495f, 0.51246535f, 0.56217185f,
            0.61126047f, 0.65924333f, 0.70564355f, 0.75f, 0.79187184f, 0.83084292f,
            0.86652594f, 0.89856625f, 0.92664544f, 0.95048443f, 0.96984631f, 0.98453864f,
            0.99441541f, 0.99937846f, 0.99937846f, 0.99441541f, 0.98453864f, 0.96984631f,
            0.95048443f, 0.92664544f, 0.89856625f, 0.86652594f, 0.83084292f, 0.79187184f,
            0.75f, 0.70564355f, 0.65924333f, 0.61126047f, 0.56217185f, 0.51246535f,
            0.46263495f, 0.41317591f, 0.36457977f, 0.31732949f, 0.27189467f, 0.22872687f,
            0.1882551f, 0.15088159f, 0.11697778f, 0.08688061f, 0.06088921f, 0.03926189f,
            0.0222136f, 0.00991376f, 0.00248461f, 0f,
        )

        // 128-point sqrt-Hanning window (for padded FFTs)
        private val SQRT_HANNING_128 = floatArrayOf(
            0f, 0.024541229f, 0.049067676f, 0.07356456f, 0.09801714f, 0.12241068f,
            0.14673048f, 0.17096189f, 0.19509032f, 0.21910124f, 0.24298018f, 0.26671276f,
            0.29028466f, 0.31368175f, 0.33688986f, 0.35989505f, 0.38268343f, 0.4052413f,
            0.4275551f, 0.44961134f, 0.47139674f, 0.4928982f, 0.51410276f, 0.53499764f,
            0.55557024f, 0.57580817f, 0.5956993f, 0.6152316f, 0.6343933f, 0.65317285f,
            0.6715589f, 0.68954057f, 0.70710677f, 0.7242471f, 0.7409511f, 0.7572088f,
            0.77301043f, 0.7883464f, 0.8032075f, 0.8175848f, 0.8314696f, 0.8448536f,
            0.8577286f, 0.87008697f, 0.8819213f, 0.8932243f, 0.9039893f, 0.9142098f,
            0.92387956f, 0.9329928f, 0.94154406f, 0.94952816f, 0.95694035f, 0.96377605f,
            0.97003126f, 0.9757021f, 0.98078525f, 0.98527765f, 0.9891765f, 0.99247956f,
            0.9951847f, 0.99729043f, 0.99879545f, 0.9996988f,
            1f, 0.9996988f, 0.99879545f, 0.99729043f, 0.9951847f, 0.99247956f,
            0.9891765f, 0.98527765f, 0.98078525f, 0.9757021f, 0.97003126f, 0.96377605f,
            0.95694035f, 0.94952816f, 0.94154406f, 0.9329928f, 0.92387956f, 0.9142098f,
            0.9039893f, 0.8932243f, 0.8819213f, 0.87008697f, 0.8577286f, 0.8448536f,
            0.8314696f, 0.8175848f, 0.8032075f, 0.7883464f, 0.77301043f, 0.7572088f,
            0.7409511f, 0.7242471f, 0.70710677f, 0.68954057f, 0.6715589f, 0.65317285f,
            0.6343933f, 0.6152316f, 0.5956993f, 0.57580817f, 0.55557024f, 0.53499764f,
            0.51410276f, 0.4928982f, 0.47139674f, 0.44961134f, 0.4275551f, 0.4052413f,
            0.38268343f, 0.35989505f, 0.33688986f, 0.31368175f, 0.29028466f, 0.26671276f,
            0.24298018f, 0.21910124f, 0.19509032f, 0.17096189f, 0.14673048f, 0.12241068f,
            0.09801714f, 0.07356456f, 0.049067676f, 0.024541229f,
        )
    }
}
