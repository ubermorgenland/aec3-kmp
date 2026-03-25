package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.SUB_FRAME_LENGTH

/**
 * Converts multiband sub-frames (SUB_FRAME_LENGTH=80 samples) into 64-sample blocks.
 * Port of `frame_blocker.rs`.
 */
internal class FrameBlocker(private val numBands: Int, private val numChannels: Int) {
    // buffer[band][ch] = leftover samples from the previous sub-frame. Starts empty (size 0).
    private val buffer: Array<Array<FloatArray>> =
        Array(numBands) { Array(numChannels) { FloatArray(BLOCK_SIZE) } }
    private val bufferSizes: Array<IntArray> = Array(numBands) { IntArray(numChannels) }

    /** Inserts an 80-sample sub-frame and extracts the corresponding 64-sample block. */
    fun insertSubFrameAndExtractBlock(
        subFrame: Array<Array<FloatArray>>,
        block: Array<Array<FloatArray>>,
    ) {
        for (band in 0 until numBands) {
            for (ch in 0 until numChannels) {
                val bufferedLen = bufferSizes[band][ch]
                val samplesToBlock = BLOCK_SIZE - bufferedLen
                // Copy buffered samples to block start.
                buffer[band][ch].copyInto(block[band][ch], 0, 0, bufferedLen)
                // Copy from sub-frame to fill the rest of the block.
                subFrame[band][ch].copyInto(block[band][ch], bufferedLen, 0, samplesToBlock)
                // Store leftover sub-frame samples in buffer.
                val remaining = SUB_FRAME_LENGTH - samplesToBlock
                subFrame[band][ch].copyInto(buffer[band][ch], 0, samplesToBlock, SUB_FRAME_LENGTH)
                bufferSizes[band][ch] = remaining
            }
        }
    }

    /** Returns true when a full block is available for extraction via [extractBlock]. */
    fun isBlockAvailable(): Boolean = bufferSizes[0][0] == BLOCK_SIZE

    /** Extracts a buffered full block. Only call when [isBlockAvailable] returns true. */
    fun extractBlock(block: Array<Array<FloatArray>>) {
        check(isBlockAvailable()) { "No full block available" }
        for (band in 0 until numBands) {
            for (ch in 0 until numChannels) {
                buffer[band][ch].copyInto(block[band][ch])
                bufferSizes[band][ch] = 0
            }
        }
    }
}
