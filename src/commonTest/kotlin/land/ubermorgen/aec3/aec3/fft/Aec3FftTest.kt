package land.ubermorgen.aec3.aec3.fft

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.audioprocessing.aec3.fft.Aec3Fft
import land.ubermorgen.aec3.audioprocessing.aec3.fft.FftData
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Port of the `tests` module in `audio_processing/aec3/aec3_fft.rs`.
 */
class Aec3FftTest {

    private val fft = Aec3Fft()

    // -------------------------------------------------------------------------
    // fft()
    // -------------------------------------------------------------------------

    @Test
    fun fftMatchesReferenceCasesZeroInput() {
        val fftData = FftData()
        val x = FloatArray(FFT_LENGTH)
        fft.fft(x, fftData)
        assertTrue(fftData.re.all { abs(it) < 1e-6f }, "re should be ~0 for zero input")
        assertTrue(fftData.im.all { abs(it) < 1e-6f }, "im should be ~0 for zero input")
    }

    @Test
    fun fftMatchesReferenceCasesImpulse() {
        val fftData = FftData()
        val x = FloatArray(FFT_LENGTH)
        x[0] = 1f
        fft.fft(x, fftData)
        for (k in 0..FFT_LENGTH_BY_2) {
            assertTrue(abs(fftData.re[k] - 1f) < 1e-4f, "re[$k] should be 1 for impulse; got ${fftData.re[k]}")
            assertTrue(abs(fftData.im[k]) < 1e-4f, "im[$k] should be 0 for impulse; got ${fftData.im[k]}")
        }
    }

    @Test
    fun fftMatchesReferenceCasesAllOnes() {
        val fftData = FftData()
        val x = FloatArray(FFT_LENGTH) { 1f }
        fft.fft(x, fftData)
        assertTrue(abs(fftData.re[0] - 128f) < 1e-3f, "DC bin should be 128 for all-ones; got ${fftData.re[0]}")
        for (k in 1..FFT_LENGTH_BY_2) {
            assertTrue(abs(fftData.re[k]) < 1e-3f, "re[$k] should be 0; got ${fftData.re[k]}")
            assertTrue(abs(fftData.im[k]) < 1e-3f, "im[$k] should be 0; got ${fftData.im[k]}")
        }
    }

    // -------------------------------------------------------------------------
    // ifft()
    // -------------------------------------------------------------------------

    @Test
    fun ifftMatchesReferenceCasesZeroSpectrum() {
        val fftData = FftData()
        val x = FloatArray(FFT_LENGTH)
        fft.ifft(fftData, x)
        assertTrue(x.all { abs(it) < 1e-6f }, "ifft of zero spectrum should be zero")
    }

    @Test
    fun ifftMatchesReferenceCasesAllOnesSpectrum() {
        val fftData = FftData()
        fftData.re.fill(1f)
        fftData.im.fill(0f)
        val x = FloatArray(FFT_LENGTH)
        fft.ifft(fftData, x)
        assertTrue(abs(x[0] - 64f) < 1e-3f, "x[0] should be 64; got ${x[0]}")
        for (i in 1 until FFT_LENGTH) {
            assertTrue(abs(x[i]) < 1e-3f, "x[$i] should be 0; got ${x[i]}")
        }
    }

    @Test
    fun ifftMatchesReferenceCasesDcSpectrum() {
        val fftData = FftData()
        fftData.re[0] = 128f
        val x = FloatArray(FFT_LENGTH)
        fft.ifft(fftData, x)
        for (i in 0 until FFT_LENGTH) {
            assertTrue(abs(x[i] - 64f) < 1e-3f, "x[$i] should be 64; got ${x[i]}")
        }
    }

    // -------------------------------------------------------------------------
    // round-trip
    // -------------------------------------------------------------------------

    @Test
    fun fftAndIfftRoundtripScalesLikeReference() {
        val fftData = FftData()
        val x = FloatArray(FFT_LENGTH)
        val reference = FloatArray(FFT_LENGTH)
        var value = 0f

        repeat(20) {
            for (j in 0 until FFT_LENGTH) {
                x[j] = value
                reference[j] = value * 64f
                value += 1f
            }
            fft.fft(x, fftData)
            fft.ifft(fftData, x)
            for (j in 0 until FFT_LENGTH) {
                assertTrue(abs(x[j] - reference[j]) < 1e-2f,
                    "round-trip index $j: got ${x[j]}, expected ${reference[j]}")
            }
        }
    }

    // -------------------------------------------------------------------------
    // zeroPaddedFft()
    // -------------------------------------------------------------------------

    @Test
    fun zeroPaddedFftMatchesReferenceBehavior() {
        val fftData = FftData()
        val xIn = FloatArray(FFT_LENGTH_BY_2)
        val xOut = FloatArray(FFT_LENGTH)
        val xRef = FloatArray(FFT_LENGTH)
        var v = 0f

        repeat(20) {
            for (j in 0 until FFT_LENGTH_BY_2) {
                xIn[j] = v
                xRef[j + FFT_LENGTH_BY_2] = xIn[j] * 64f
                v += 1f
            }
            fft.zeroPaddedFft(xIn, Aec3Fft.Window.Rectangular, fftData)
            fft.ifft(fftData, xOut)
            for (j in 0 until FFT_LENGTH) {
                assertTrue(abs(xOut[j] - xRef[j]) < 0.1f,
                    "zeroPaddedFft[$j]: got ${xOut[j]}, expected ${xRef[j]}")
            }
            xRef.fill(0f)
        }
    }

    // -------------------------------------------------------------------------
    // paddedFft()
    // -------------------------------------------------------------------------

    @Test
    fun paddedFftMatchesReferenceBehavior() {
        val fftData = FftData()
        val xIn = FloatArray(FFT_LENGTH_BY_2)
        val xOut = FloatArray(FFT_LENGTH)
        val xOld = FloatArray(FFT_LENGTH_BY_2)
        val xOldRef = FloatArray(FFT_LENGTH_BY_2)
        val xRef = FloatArray(FFT_LENGTH)
        var v = 0f

        repeat(20) {
            for (j in 0 until FFT_LENGTH_BY_2) {
                xIn[j] = v; v += 1f
            }
            xOld.copyInto(xRef)
            xIn.copyInto(xRef, destinationOffset = FFT_LENGTH_BY_2)
            for (j in 0 until FFT_LENGTH) xRef[j] *= 64f
            xIn.copyInto(xOldRef)

            fft.paddedFft(xIn, xOld, fftData)
            xIn.copyInto(xOld)
            fft.ifft(fftData, xOut)

            for (j in 0 until FFT_LENGTH) {
                assertTrue(abs(xOut[j] - xRef[j]) < 0.1f,
                    "paddedFft[$j]: got ${xOut[j]}, expected ${xRef[j]}")
            }
            assertTrue(xOld.contentEquals(xOldRef), "xOld not updated correctly")
            xRef.fill(0f)
        }
    }
}
