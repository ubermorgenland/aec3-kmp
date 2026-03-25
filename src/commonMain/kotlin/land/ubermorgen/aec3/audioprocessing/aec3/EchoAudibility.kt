package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import kotlin.math.abs

/**
 * Estimates the audibility of the echo based on render stationarity.
 * Port of `echo_audibility.rs`.
 */
internal class EchoAudibility(private val useRenderStationarityAtInit: Boolean = false) {
    private var renderSpectrumWritePrev: Int? = null
    private var renderBlockWritePrev = 0
    private var nonZeroRenderSeen = false
    private val renderStationarity = StationarityEstimator()

    init { reset() }

    fun reset() {
        renderStationarity.reset()
        nonZeroRenderSeen = false
        renderSpectrumWritePrev = null
    }

    fun update(
        renderBuffer: RenderBuffer,
        averageReverb: FloatArray,
        minChannelDelayBlocks: Int,
        externalDelaySeen: Boolean,
    ) {
        updateRenderNoiseEstimator(renderBuffer.spectrumBuffer(), renderBuffer.blockBuffer(), externalDelaySeen)

        if (externalDelaySeen || useRenderStationarityAtInit) {
            updateRenderStationarityFlags(renderBuffer, averageReverb, minChannelDelayBlocks)
        }
    }

    fun getResidualEchoScaling(filterHasHadTimeToConverge: Boolean, residualScaling: FloatArray) {
        for (band in 0 until FFT_LENGTH_BY_2_PLUS_1) {
            residualScaling[band] = if (renderStationarity.isBandStationary(band) &&
                (filterHasHadTimeToConverge || useRenderStationarityAtInit)) 0f else 1f
        }
    }

    fun isBlockStationary(): Boolean = renderStationarity.isBlockStationary()

    private fun updateRenderStationarityFlags(
        renderBuffer: RenderBuffer,
        averageReverb: FloatArray,
        minChannelDelayBlocks: Int,
    ) {
        val spectrumBuffer = renderBuffer.spectrumBuffer()
        val idxAtDelay = spectrumBuffer.offsetIndex(spectrumBuffer.read, minChannelDelayBlocks)
        var lookahead = renderBuffer.headroom() - minChannelDelayBlocks + 1
        if (lookahead < 0) lookahead = 0
        renderStationarity.updateStationarityFlags(spectrumBuffer, averageReverb, idxAtDelay, lookahead)
    }

    private fun updateRenderNoiseEstimator(
        spectrumBuffer: SpectrumBuffer,
        blockBuffer: BlockBuffer,
        externalDelaySeen: Boolean,
    ) {
        val prevWrite = renderSpectrumWritePrev
        if (prevWrite == null) {
            renderSpectrumWritePrev = spectrumBuffer.write
            renderBlockWritePrev = blockBuffer.write
            return
        }

        if (!nonZeroRenderSeen && !externalDelaySeen) {
            nonZeroRenderSeen = !isRenderTooLow(blockBuffer)
        }

        if (nonZeroRenderSeen) {
            var idx = prevWrite!!
            val current = spectrumBuffer.write
            while (idx != current) {
                renderStationarity.updateNoiseEstimator(spectrumBuffer.buffer[idx])
                idx = spectrumBuffer.decIndex(idx)
            }
        }

        renderSpectrumWritePrev = spectrumBuffer.write
    }

    private fun isRenderTooLow(blockBuffer: BlockBuffer): Boolean {
        val numRenderChannels = blockBuffer.buffer[0][0].size
        val current = blockBuffer.write
        var tooLow = false

        if (current == renderBlockWritePrev) {
            tooLow = true
        } else {
            var idx = renderBlockWritePrev
            while (true) {
                var maxAbsOverChannels = 0f
                for (ch in 0 until numRenderChannels) {
                    val block = blockBuffer.buffer[idx][0][ch]
                    var minSample = Float.POSITIVE_INFINITY
                    var maxSample = Float.NEGATIVE_INFINITY
                    for (sample in block) {
                        if (sample < minSample) minSample = sample
                        if (sample > maxSample) maxSample = sample
                    }
                    val maxAbsChannel = maxOf(abs(minSample), abs(maxSample))
                    if (maxAbsChannel > maxAbsOverChannels) maxAbsOverChannels = maxAbsChannel
                }
                if (maxAbsOverChannels < 10f) { tooLow = true; break }
                idx = blockBuffer.incIndex(idx)
                if (idx == current) break
            }
        }

        renderBlockWritePrev = current
        return tooLow
    }
}
