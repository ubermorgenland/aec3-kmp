package land.ubermorgen.aec3.audioprocessing.aec3.fft

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/**
 * Holds the positive-frequency bins (DC through Nyquist, inclusive) for a
 * 128-point real-valued FFT.
 *
 * Direct port of `audio_processing/aec3/fft_data.rs`.
 * The Rust `[f32; FFT_LENGTH_BY_2_PLUS_1]` fixed arrays become `FloatArray(65)`.
 */
class FftData {

    /** Real parts of bins 0 … FFT_LENGTH_BY_2 (65 values). */
    val re: FloatArray = FloatArray(FFT_LENGTH_BY_2_PLUS_1)

    /** Imaginary parts of bins 0 … FFT_LENGTH_BY_2 (65 values). */
    val im: FloatArray = FloatArray(FFT_LENGTH_BY_2_PLUS_1)

    /** Copies [src] into this instance, then forces DC and Nyquist imaginary parts to zero. */
    fun assign(src: FftData) {
        src.re.copyInto(re)
        src.im.copyInto(im)
        im[0] = 0f
        im[FFT_LENGTH_BY_2] = 0f
    }

    /** Zeros all bins. */
    fun clear() {
        re.fill(0f)
        im.fill(0f)
    }

    /**
     * Writes |bin|² into [powerSpectrum] for each of the [FFT_LENGTH_BY_2_PLUS_1] bins.
     * The `optimization` parameter is kept for API parity with the Rust source but is ignored:
     * Kotlin always uses the scalar path.
     */
    fun spectrum(powerSpectrum: FloatArray) {
        require(powerSpectrum.size == FFT_LENGTH_BY_2_PLUS_1) {
            "powerSpectrum must have length $FFT_LENGTH_BY_2_PLUS_1"
        }
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
            val r = re[k]; val i = im[k]
            powerSpectrum[k] = r * r + i * i
        }
    }

    /**
     * Unpacks the WebRTC "packed real" format into this [FftData].
     *
     * Packed layout: [DC_re, Nyquist_re, bin1_re, bin1_im, bin2_re, bin2_im, …]
     */
    fun copyFromPackedArray(packed: FloatArray) {
        require(packed.size == FFT_LENGTH_BY_2 * 2) {
            "packed must have length ${FFT_LENGTH_BY_2 * 2}"
        }
        re[0] = packed[0]
        re[FFT_LENGTH_BY_2] = packed[1]
        im[0] = 0f
        im[FFT_LENGTH_BY_2] = 0f
        var srcIdx = 2
        for (k in 1 until FFT_LENGTH_BY_2) {
            re[k] = packed[srcIdx]
            im[k] = packed[srcIdx + 1]
            srcIdx += 2
        }
    }

    /**
     * Packs this [FftData] into the WebRTC "packed real" format.
     *
     * Packed layout: [DC_re, Nyquist_re, bin1_re, bin1_im, bin2_re, bin2_im, …]
     */
    fun copyToPackedArray(packed: FloatArray) {
        require(packed.size == FFT_LENGTH_BY_2 * 2) {
            "packed must have length ${FFT_LENGTH_BY_2 * 2}"
        }
        packed[0] = re[0]
        packed[1] = re[FFT_LENGTH_BY_2]
        var dstIdx = 2
        for (k in 1 until FFT_LENGTH_BY_2) {
            packed[dstIdx] = re[k]
            packed[dstIdx + 1] = im[k]
            dstIdx += 2
        }
    }
}
