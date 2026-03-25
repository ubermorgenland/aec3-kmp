package land.ubermorgen.aec3.audioprocessing.aec3.filter

import land.ubermorgen.aec3.audioprocessing.aec3.RenderBuffer
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.getTimeDomainLength
import land.ubermorgen.aec3.audioprocessing.aec3.fft.Aec3Fft
import land.ubermorgen.aec3.audioprocessing.aec3.fft.FftData
import kotlin.math.abs

/**
 * Frequency-domain adaptive FIR filter (partitioned overlap-save NLMS).
 * Port of `adaptive_fir_filter.rs`.
 */
internal class AdaptiveFirFilter(
    private val maxSizePartitions: Int,
    initialSizePartitions: Int,
    sizeChangeDurationBlocks: Int,
    private val numRenderChannels: Int,
) {
    private val fft = Aec3Fft()
    private val sizeChangeDurationBlocks: Int = sizeChangeDurationBlocks
    private val oneByDuration: Float = 1f / sizeChangeDurationBlocks.toFloat()
    private var currentSize: Int = initialSizePartitions
    private var targetSize: Int = initialSizePartitions
    private var oldTargetSize: Int = initialSizePartitions
    private var sizeChangeCounter: Int = 0
    private var partitionToConstrain: Int = 0

    // h[partition][channel]
    val h: Array<Array<FftData>> = Array(maxSizePartitions) { Array(numRenderChannels) { FftData() } }

    init {
        zeroFilter(0, maxSizePartitions)
        setSizePartitions(initialSizePartitions, immediateEffect = true)
    }

    fun sizePartitions(): Int = currentSize
    fun maxFilterSizePartitions(): Int = maxSizePartitions

    fun handleEchoPathChange() = zeroFilter(currentSize, maxSizePartitions)

    fun setSizePartitions(size: Int, immediateEffect: Boolean) {
        val s = minOf(size, maxSizePartitions)
        targetSize = s
        if (immediateEffect) {
            val old = currentSize
            currentSize = s
            oldTargetSize = s
            zeroFilter(old, currentSize)
            partitionToConstrain = if (currentSize > 0)
                minOf(partitionToConstrain, currentSize - 1) else 0
            sizeChangeCounter = 0
        } else {
            sizeChangeCounter = sizeChangeDurationBlocks
        }
    }

    fun filter(renderBuffer: RenderBuffer, s: FftData) =
        applyFilter(renderBuffer, currentSize, h, s)

    fun adapt(renderBuffer: RenderBuffer, g: FftData) {
        adaptAndUpdateSize(renderBuffer, g)
        constrain()
    }

    fun adaptWithImpulseResponse(
        renderBuffer: RenderBuffer,
        g: FftData,
        impulseResponse: MutableList<Float>,
    ) {
        adaptAndUpdateSize(renderBuffer, g)
        constrainAndUpdateImpulseResponse(impulseResponse)
    }

    fun computeFrequencyResponse(h2: MutableList<FloatArray>) {
        computeFreqResponse(currentSize, h, h2)
    }

    fun scaleFilter(factor: Float) {
        for (partition in h) for (ch in partition) {
            for (k in ch.re.indices) ch.re[k] *= factor
            for (k in ch.im.indices) ch.im[k] *= factor
        }
    }

    fun setFilter(numPartitions: Int, src: Array<Array<FftData>>) {
        val limit = minOf(numPartitions, currentSize)
        for (p in 0 until limit) {
            for (ch in 0 until numRenderChannels) {
                src[p][ch].re.copyInto(h[p][ch].re)
                src[p][ch].im.copyInto(h[p][ch].im)
            }
        }
    }

    fun getFilter(): Array<Array<FftData>> = h

    // ── private helpers ─────────────────────────────────────────────────────

    private fun adaptAndUpdateSize(renderBuffer: RenderBuffer, g: FftData) {
        updateSize()
        adaptPartitions(renderBuffer, g, currentSize, h)
    }

    private fun constrain() {
        if (currentSize == 0) return
        val hTime = FloatArray(FFT_LENGTH)
        val partition = minOf(partitionToConstrain, currentSize - 1)
        for (ch in 0 until numRenderChannels) {
            fft.ifft(h[partition][ch], hTime)
            for (k in 0 until FFT_LENGTH_BY_2) hTime[k] *= 1f / FFT_LENGTH_BY_2
            for (k in FFT_LENGTH_BY_2 until FFT_LENGTH) hTime[k] = 0f
            fft.fft(hTime, h[partition][ch])
        }
        partitionToConstrain = if (partition + 1 < currentSize) partition + 1 else 0
    }

    private fun constrainAndUpdateImpulseResponse(impulseResponse: MutableList<Float>) {
        if (currentSize == 0) { impulseResponse.clear(); return }
        val needed = getTimeDomainLength(currentSize)
        while (impulseResponse.size < needed) impulseResponse.add(0f)
        while (impulseResponse.size > needed) impulseResponse.removeLast()

        val hTime = FloatArray(FFT_LENGTH)
        val partition = minOf(partitionToConstrain, currentSize - 1)
        val base = partition * FFT_LENGTH_BY_2
        for (k in base until base + FFT_LENGTH_BY_2) impulseResponse[k] = 0f

        for (ch in 0 until numRenderChannels) {
            fft.ifft(h[partition][ch], hTime)
            for (k in 0 until FFT_LENGTH_BY_2) hTime[k] *= 1f / FFT_LENGTH_BY_2
            for (k in FFT_LENGTH_BY_2 until FFT_LENGTH) hTime[k] = 0f
            if (ch == 0) {
                for (k in 0 until FFT_LENGTH_BY_2) impulseResponse[base + k] = hTime[k]
            } else {
                for (k in 0 until FFT_LENGTH_BY_2) {
                    if (abs(impulseResponse[base + k]) < abs(hTime[k]))
                        impulseResponse[base + k] = hTime[k]
                }
            }
            fft.fft(hTime, h[partition][ch])
        }
        partitionToConstrain = if (partition + 1 < currentSize) partition + 1 else 0
    }

    private fun updateSize() {
        val oldSize = currentSize
        if (sizeChangeCounter > 0) {
            sizeChangeCounter--
            val changeFactor = sizeChangeCounter.toFloat() * oneByDuration
            val averaged = oldTargetSize.toFloat() * changeFactor + targetSize.toFloat() * (1f - changeFactor)
            currentSize = maxOf(averaged, 1f).toInt()
            partitionToConstrain = if (currentSize > 0)
                minOf(partitionToConstrain, currentSize - 1) else 0
        } else {
            currentSize = targetSize
            oldTargetSize = targetSize
        }
        zeroFilter(oldSize, currentSize)
    }

    private fun zeroFilter(start: Int, end: Int) {
        if (start >= end) return
        for (p in start until end) for (ch in h[p]) ch.clear()
    }
}

// ── Free functions (package-internal) ────────────────────────────────────────

internal fun computeFreqResponse(
    numPartitions: Int,
    h: Array<Array<FftData>>,
    h2: MutableList<FloatArray>,
) {
    while (h2.size < numPartitions) h2.add(FloatArray(FFT_LENGTH_BY_2_PLUS_1))
    for (p in 0 until numPartitions) h2[p].fill(0f)
    if (numPartitions == 0) return
    val numRenderChannels = h[0].size
    for (p in 0 until numPartitions) {
        for (ch in 0 until numRenderChannels) {
            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                val re = h[p][ch].re[k]; val im = h[p][ch].im[k]
                val mag = re * re + im * im
                if (mag > h2[p][k]) h2[p][k] = mag
            }
        }
    }
}

internal fun adaptPartitions(
    renderBuffer: RenderBuffer,
    g: FftData,
    numPartitions: Int,
    h: Array<Array<FftData>>,
) {
    if (numPartitions == 0) return
    val renderFft = renderBuffer.fftBuffer()
    var index = renderBuffer.position()
    val len = renderFft.size
    val numRenderChannels = renderFft[index].size
    for (p in 0 until numPartitions) {
        for (ch in 0 until numRenderChannels) {
            val x = renderFft[index][ch]
            val he = h[p][ch]
            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                he.re[k] += x.re[k] * g.re[k] + x.im[k] * g.im[k]
                he.im[k] += x.re[k] * g.im[k] - x.im[k] * g.re[k]
            }
        }
        index = if (index + 1 < len) index + 1 else 0
    }
}

internal fun applyFilter(
    renderBuffer: RenderBuffer,
    numPartitions: Int,
    h: Array<Array<FftData>>,
    s: FftData,
) {
    s.re.fill(0f); s.im.fill(0f)
    if (numPartitions == 0) return
    val renderFft = renderBuffer.fftBuffer()
    var index = renderBuffer.position()
    val len = renderFft.size
    val numRenderChannels = renderFft[index].size
    for (p in 0 until numPartitions) {
        for (ch in 0 until numRenderChannels) {
            val x = renderFft[index][ch]
            val he = h[p][ch]
            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                s.re[k] += x.re[k] * he.re[k] - x.im[k] * he.im[k]
                s.im[k] += x.re[k] * he.im[k] + x.im[k] * he.re[k]
            }
        }
        index = if (index + 1 < len) index + 1 else 0
    }
}
