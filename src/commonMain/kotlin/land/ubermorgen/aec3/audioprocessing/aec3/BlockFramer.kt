package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.SUB_FRAME_LENGTH

/**
 * Reconstructs 80-sample sub-frames from 64-sample multiband blocks.
 * Port of `block_framer.rs`.
 */
internal class BlockFramer(private val numBands: Int, private val numChannels: Int) {
    // buffer[band][ch] = pending samples from the previous block.
    // Initialized with BLOCK_SIZE zeros so the first call to insertBlockAndExtractSubFrame works.
    private val buffer: Array<Array<FloatArray>> =
        Array(numBands) { Array(numChannels) { FloatArray(BLOCK_SIZE) } }
    private val bufferSizes: Array<IntArray> =
        Array(numBands) { IntArray(numChannels) { BLOCK_SIZE } }

    /**
     * Stores [block] for later extraction. Buffer must be empty (drained by previous calls).
     */
    fun insertBlock(block: Array<Array<FloatArray>>) {
        for (band in 0 until numBands) {
            for (ch in 0 until numChannels) {
                check(bufferSizes[band][ch] == 0) { "Buffer not empty; call insertBlockAndExtractSubFrame first" }
                block[band][ch].copyInto(buffer[band][ch])
                bufferSizes[band][ch] = BLOCK_SIZE
            }
        }
    }

    /**
     * Combines buffered samples with [block] to fill one [subFrame] (SUB_FRAME_LENGTH samples),
     * storing any leftover block samples in the buffer.
     */
    fun insertBlockAndExtractSubFrame(
        block: Array<Array<FloatArray>>,
        subFrame: Array<Array<FloatArray>>,
    ) {
        for (band in 0 until numBands) {
            for (ch in 0 until numChannels) {
                val bufferedLen = bufferSizes[band][ch]
                val samplesToFrame = SUB_FRAME_LENGTH - bufferedLen
                // Copy buffered samples to sub-frame start.
                buffer[band][ch].copyInto(subFrame[band][ch], 0, 0, bufferedLen)
                // Copy remaining from block.
                block[band][ch].copyInto(subFrame[band][ch], bufferedLen, 0, samplesToFrame)
                // Leftover block samples go into buffer.
                val remaining = BLOCK_SIZE - samplesToFrame
                block[band][ch].copyInto(buffer[band][ch], 0, samplesToFrame, BLOCK_SIZE)
                bufferSizes[band][ch] = remaining
            }
        }
    }
}
