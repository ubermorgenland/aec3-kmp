package land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad

import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.BUF_SIZE_12_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.FRAME_SIZE_20_MS_12_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.MAX_PITCH_12_KHZ
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.NUM_LAGS_12_KHZ
import land.ubermorgen.aec3.internal.FlexFft

/**
 * Auto-correlation on the decimated pitch buffer.
 * Port of `rnn_vad/auto_correlation.rs`.
 *
 * Uses a 512-point FFT for overlap-correlation of the pitch buffer.
 */
internal class AutoCorrelationCalculator {

    private val FFT_SIZE = 512  // AUTO_CORRELATION_FFT_ORDER = 9
    private val CONVOLUTION_LENGTH = BUF_SIZE_12_KHZ - MAX_PITCH_12_KHZ  // == FRAME_SIZE_20_MS_12_KHZ

    private val fft = FlexFft(FFT_SIZE)

    // Work buffers (interleaved or separate real/imag for the 512-pt FFT)
    private val hRe = FloatArray(FFT_SIZE)
    private val hIm = FloatArray(FFT_SIZE)
    private val xRe = FloatArray(FFT_SIZE)
    private val xIm = FloatArray(FFT_SIZE)
    private val cRe = FloatArray(FFT_SIZE)
    private val cIm = FloatArray(FFT_SIZE)

    /**
     * Computes auto-correlation coefficients for the target pitch interval.
     * [autoCorrOut] indices are inverted lags.
     */
    fun computeOnPitchBuffer(pitchBuf: FloatArray, autoCorrOut: FloatArray) {
        require(pitchBuf.size == BUF_SIZE_12_KHZ)
        require(autoCorrOut.size == NUM_LAGS_12_KHZ)

        // Reversed reference frame: pitch_buf[-CONVOLUTION_LENGTH:] reversed
        hRe.fill(0f); hIm.fill(0f)
        for (i in 0 until CONVOLUTION_LENGTH) {
            val src = BUF_SIZE_12_KHZ - 1 - i
            hRe[i] = pitchBuf[src]
        }
        fft.forward(hRe, hIm)

        // Sliding-frames chunk: pitch_buf[:CONVOLUTION_LENGTH + NUM_LAGS_12_KHZ]
        xRe.fill(0f); xIm.fill(0f)
        val chunkLen = CONVOLUTION_LENGTH + NUM_LAGS_12_KHZ
        for (i in 0 until chunkLen) xRe[i] = pitchBuf[i]
        fft.forward(xRe, xIm)

        // Frequency-domain convolution
        for (i in 0 until FFT_SIZE) {
            val aRe = xRe[i]; val aIm = xIm[i]
            val bRe = hRe[i]; val bIm = hIm[i]
            cRe[i] = aRe * bRe - aIm * bIm
            cIm[i] = aRe * bIm + aIm * bRe
        }

        fft.inverse(cRe, cIm)

        val scaling = 1f / FFT_SIZE
        for (i in 0 until FFT_SIZE) cRe[i] *= scaling

        // Extract auto-correlation coefficients
        val start = CONVOLUTION_LENGTH - 1
        for (i in 0 until NUM_LAGS_12_KHZ) {
            autoCorrOut[i] = cRe[start + i]
        }
    }
}
