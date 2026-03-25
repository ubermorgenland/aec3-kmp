package land.ubermorgen.aec3.audioprocessing.resampler

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.abs

/**
 * Band-limited sinc resampler.
 * Port of `audio_processing/resampler/sinc_resampler.rs`.
 *
 * Processes audio frame-by-frame using a windowed-sinc kernel interpolated via
 * a two-table lookup (Blackman-Harris window, 32-tap, 32 sub-sample offsets).
 *
 * Input is provided by a callback `provideInput(buffer, offset, length)` that
 * fills `buffer[offset..offset+length]` with the next chunk of source samples.
 */
class SincResampler(ioSampleRateRatio: Double, val requestFrames: Int) {

    companion object {
        const val KERNEL_SIZE = 32
        private const val KERNEL_OFFSET_COUNT = 32
        private const val KERNEL_STORAGE_SIZE = KERNEL_SIZE * (KERNEL_OFFSET_COUNT + 1)
    }

    init {
        require(requestFrames > 0)
    }

    private val inputBufferSize = requestFrames + KERNEL_SIZE
    private val kernelStorage = FloatArray(KERNEL_STORAGE_SIZE)
    private val kernelPreSincStorage = FloatArray(KERNEL_STORAGE_SIZE)
    private val kernelWindowStorage = FloatArray(KERNEL_STORAGE_SIZE)
    val inputBuffer = FloatArray(inputBufferSize)

    private var virtualSourceIdx = 0.0
    private var bufferPrimed = false
    var blockSize = 0; private set

    var ioSampleRateRatio: Double = ioSampleRateRatio
        private set

    // Region pointers (r0..r4)
    private var r0 = 0
    private var r1 = 0
    private var r2 = KERNEL_SIZE / 2
    private var r3 = 0
    private var r4 = 0

    init {
        initializeKernel()
        flush()
        check(blockSize > KERNEL_SIZE) {
            "blockSize ($blockSize) must be > KERNEL_SIZE ($KERNEL_SIZE)"
        }
    }

    // -------------------------------------------------------------------------

    private fun updateRegions(secondLoad: Boolean) {
        r0 = if (secondLoad) KERNEL_SIZE else KERNEL_SIZE / 2
        r3 = r0 + requestFrames - KERNEL_SIZE
        r4 = r0 + requestFrames - KERNEL_SIZE / 2
        blockSize = r4 - r2
        r1 = 0
    }

    private fun sincScaleFactor(ratio: Double): Double =
        (if (ratio > 1.0) 1.0 / ratio else 1.0) * 0.9

    private fun initializeKernel() {
        val alpha = 0.16
        val a0 = 0.5 * (1.0 - alpha)
        val a1 = 0.5
        val a2 = 0.5 * alpha
        val sincFactor = sincScaleFactor(ioSampleRateRatio)
        for (offsetIdx in 0..KERNEL_OFFSET_COUNT) {
            val subsampleOffset = offsetIdx.toDouble() / KERNEL_OFFSET_COUNT
            for (i in 0 until KERNEL_SIZE) {
                val idx = i + offsetIdx * KERNEL_SIZE
                val preSinc = PI * (i.toDouble() - KERNEL_SIZE / 2.0 - subsampleOffset)
                kernelPreSincStorage[idx] = preSinc.toFloat()
                val x = (i.toDouble() - subsampleOffset) / KERNEL_SIZE
                val window = (a0 - a1 * cos(2.0 * PI * x) + a2 * cos(4.0 * PI * x)).toFloat()
                kernelWindowStorage[idx] = window
                val value = if (abs(preSinc) < 1e-10) sincFactor else sin(sincFactor * preSinc) / preSinc
                kernelStorage[idx] = (window * value).toFloat()
            }
        }
    }

    fun setRatio(ratio: Double) {
        if (abs(ioSampleRateRatio - ratio) < Double.MIN_VALUE) return
        ioSampleRateRatio = ratio
        val sincFactor = sincScaleFactor(ratio)
        for (offsetIdx in 0..KERNEL_OFFSET_COUNT) {
            for (i in 0 until KERNEL_SIZE) {
                val idx = i + offsetIdx * KERNEL_SIZE
                val window = kernelWindowStorage[idx].toDouble()
                val preSinc = kernelPreSincStorage[idx].toDouble()
                val value = if (abs(preSinc) < 1e-10) sincFactor else sin(sincFactor * preSinc) / preSinc
                kernelStorage[idx] = (window * value).toFloat()
            }
        }
    }

    /**
     * Produces [frames] resampled samples into [destination].
     *
     * [provideInput] will be called with `(buffer, offset, length)` whenever
     * a new block of source samples is needed; it must fill
     * `buffer[offset..offset+length]`.
     */
    fun resample(frames: Int, destination: FloatArray, provideInput: (FloatArray, Int, Int) -> Unit) {
        if (frames == 0) return
        require(destination.size >= frames)

        if (!bufferPrimed) {
            provideInput(inputBuffer, r0, requestFrames)
            bufferPrimed = true
        }

        val currentRatio = ioSampleRateRatio
        var remaining = frames
        var destIndex = 0

        while (remaining > 0) {
            var iterations = ceil((blockSize - virtualSourceIdx) / currentRatio).toLong()
            if (iterations < 0) iterations = 0

            while (iterations > 0) {
                val sourceIdx = virtualSourceIdx.toInt()
                val subsampleRemainder = virtualSourceIdx - sourceIdx
                val virtualOffsetIdx = subsampleRemainder * KERNEL_OFFSET_COUNT
                val offsetIdx = virtualOffsetIdx.toInt()
                val interp = virtualOffsetIdx - offsetIdx

                val k1Start = offsetIdx * KERNEL_SIZE
                destination[destIndex] = convolve(
                    inputBuffer, r1 + sourceIdx,
                    kernelStorage, k1Start, k1Start + KERNEL_SIZE,
                    interp
                )
                destIndex++
                remaining--
                virtualSourceIdx += currentRatio
                if (remaining == 0) return
                iterations--
            }

            virtualSourceIdx -= blockSize
            // Shift overlap region: copy r3..r3+KERNEL_SIZE to r1
            inputBuffer.copyInto(inputBuffer, r1, r3, r3 + KERNEL_SIZE)
            if (r0 == r2) updateRegions(true)
            provideInput(inputBuffer, r0, requestFrames)
        }
    }

    fun chunkSize(): Int = (blockSize / ioSampleRateRatio).toInt()

    fun flush() {
        virtualSourceIdx = 0.0
        bufferPrimed = false
        inputBuffer.fill(0f)
        updateRegions(false)
    }

    private fun convolve(
        input: FloatArray, inputOff: Int,
        kernels: FloatArray, k1Start: Int, k2Start: Int,
        interp: Double,
    ): Float {
        var sum1 = 0f; var sum2 = 0f
        for (i in 0 until KERNEL_SIZE) {
            sum1 += input[inputOff + i] * kernels[k1Start + i]
            sum2 += input[inputOff + i] * kernels[k2Start + i]
        }
        return ((1.0 - interp) * sum1 + interp * sum2).toFloat()
    }
}
