package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import land.ubermorgen.aec3.audioprocessing.aec3.fft.FftData

/**
 * Coherent view over block, spectrum, and FFT circular buffers.
 * Kotlin port of `render_buffer.rs` (lifetime params replaced by plain references).
 */
class RenderBuffer(
    private val blockBuffer: BlockBuffer,
    private val spectrumBuffer: SpectrumBuffer,
    private val fftBuffer: FftBuffer,
    private var renderActivity_: Boolean,
) {
    /** Returns block at [bufferOffsetBlocks] relative to the read position. */
    fun block(bufferOffsetBlocks: Int): Array<Array<FloatArray>> {
        val pos = blockBuffer.offsetIndex(blockBuffer.read, bufferOffsetBlocks)
        return blockBuffer.buffer[pos]
    }

    /** Returns spectrum at [bufferOffsetFfts] relative to the read position. */
    fun spectrum(bufferOffsetFfts: Int): Array<FloatArray> {
        val pos = spectrumBuffer.offsetIndex(spectrumBuffer.read, bufferOffsetFfts)
        return spectrumBuffer.buffer[pos]
    }

    /** Returns the raw FFT circular buffer. */
    fun fftBuffer(): Array<Array<FftData>> = fftBuffer.buffer

    /** Returns the current read position in the FFT buffer. */
    fun position(): Int = fftBuffer.read

    fun renderActivity(): Boolean = renderActivity_
    fun setRenderActivity(activity: Boolean) { renderActivity_ = activity }

    fun spectrumBuffer(): SpectrumBuffer = spectrumBuffer
    fun blockBuffer(): BlockBuffer = blockBuffer

    /** Headroom = number of slots between write and read indices (circular). */
    fun headroom(): Int {
        val w = fftBuffer.write
        val r = fftBuffer.read
        return if (w < r) r - w else fftBuffer.size - w + r
    }

    /**
     * Accumulates [numSpectra] spectra (summing across render channels) starting at read position.
     * Writes result into [x2] (must have size FFT_LENGTH_BY_2_PLUS_1).
     */
    fun spectralSum(numSpectra: Int, x2: FloatArray) {
        x2.fill(0f)
        var pos = spectrumBuffer.read
        repeat(numSpectra) {
            for (channelSpectrum in spectrumBuffer.buffer[pos]) {
                for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) x2[k] += channelSpectrum[k]
            }
            pos = spectrumBuffer.incIndex(pos)
        }
    }

    /**
     * Computes two spectral sums: a shorter one ([numSpectraShorter] frames) and a longer one
     * ([numSpectraLonger] frames). The longer starts from the same position and continues.
     */
    fun spectralSums(
        numSpectraShorter: Int,
        numSpectraLonger: Int,
        x2Shorter: FloatArray,
        x2Longer: FloatArray,
    ) {
        x2Shorter.fill(0f)
        var pos = spectrumBuffer.read
        var processed = 0
        while (processed < numSpectraShorter) {
            for (channelSpectrum in spectrumBuffer.buffer[pos]) {
                for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) x2Shorter[k] += channelSpectrum[k]
            }
            pos = spectrumBuffer.incIndex(pos)
            processed++
        }
        x2Shorter.copyInto(x2Longer)
        while (processed < numSpectraLonger) {
            for (channelSpectrum in spectrumBuffer.buffer[pos]) {
                for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) x2Longer[k] += channelSpectrum[k]
            }
            pos = spectrumBuffer.incIndex(pos)
            processed++
        }
    }
}
