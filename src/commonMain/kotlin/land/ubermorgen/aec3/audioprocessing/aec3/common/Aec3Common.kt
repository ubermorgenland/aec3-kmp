package land.ubermorgen.aec3.audioprocessing.aec3.common

/**
 * AEC3 pipeline-wide constants and utility functions.
 * Direct port of `audio_processing/aec3/aec3_common.rs`.
 *
 * SIMD detection is dropped: the Kotlin implementation is always scalar.
 */
object Aec3Common {

    const val NUM_BLOCKS_PER_SECOND: Int = 250
    const val METRICS_REPORTING_INTERVAL_BLOCKS: Int = 10 * NUM_BLOCKS_PER_SECOND
    const val METRICS_COMPUTATION_BLOCKS: Int = 11
    const val METRICS_COLLECTION_BLOCKS: Int =
        METRICS_REPORTING_INTERVAL_BLOCKS - METRICS_COMPUTATION_BLOCKS

    const val FFT_LENGTH_BY_2: Int = 64
    const val FFT_LENGTH_BY_2_PLUS_1: Int = FFT_LENGTH_BY_2 + 1
    const val FFT_LENGTH_BY_2_MINUS_1: Int = FFT_LENGTH_BY_2 - 1
    const val FFT_LENGTH: Int = 2 * FFT_LENGTH_BY_2
    const val FFT_LENGTH_BY_2_LOG2: Int = 6

    const val RENDER_TRANSFER_QUEUE_SIZE_FRAMES: Int = 100
    const val MAX_NUM_BANDS: Int = 3
    const val FRAME_SIZE: Int = 160
    const val SUB_FRAME_LENGTH: Int = FRAME_SIZE / 2
    const val BLOCK_SIZE: Int = FFT_LENGTH_BY_2
    const val BLOCK_SIZE_LOG2: Int = FFT_LENGTH_BY_2_LOG2
    const val EXTENDED_BLOCK_SIZE: Int = 2 * FFT_LENGTH_BY_2

    const val MATCHED_FILTER_WINDOW_SIZE_SUB_BLOCKS: Int = 32
    const val MATCHED_FILTER_ALIGNMENT_SHIFT_SIZE_SUB_BLOCKS: Int =
        MATCHED_FILTER_WINDOW_SIZE_SUB_BLOCKS * 3 / 4

    /** Returns the number of sub-bands for a given sample rate (16 kHz = 1, 32 kHz = 2, 48 kHz = 3). */
    fun numBandsForRate(sampleRateHz: Int): Int =
        if (sampleRateHz <= 0) 0 else sampleRateHz / 16_000

    /** Returns true for the three supported full-band sample rates. */
    fun validFullBandRate(sampleRateHz: Int): Boolean =
        sampleRateHz == 16_000 || sampleRateHz == 32_000 || sampleRateHz == 48_000

    fun getTimeDomainLength(filterLengthBlocks: Int): Int =
        filterLengthBlocks * FFT_LENGTH_BY_2

    fun getDownSampledBufferSize(downSamplingFactor: Int, numMatchedFilters: Int): Int {
        require(downSamplingFactor > 0) { "downSamplingFactor must be > 0" }
        val blocksPerFactor = BLOCK_SIZE / downSamplingFactor
        return blocksPerFactor * (
            MATCHED_FILTER_ALIGNMENT_SHIFT_SIZE_SUB_BLOCKS * numMatchedFilters +
                MATCHED_FILTER_WINDOW_SIZE_SUB_BLOCKS + 1
        )
    }

    fun getRenderDelayBufferSize(
        downSamplingFactor: Int,
        numMatchedFilters: Int,
        filterLengthBlocks: Int,
    ): Int {
        require(downSamplingFactor > 0) { "downSamplingFactor must be > 0" }
        val base = getDownSampledBufferSize(downSamplingFactor, numMatchedFilters)
        val blocksPerFactor = BLOCK_SIZE / downSamplingFactor
        return base / blocksPerFactor + filterLengthBlocks + 1
    }

    /**
     * Fast approximate log2 using the IEEE-754 exponent trick.
     * Port of `fast_approx_log2f` in aec3_common.rs.
     */
    fun fastApproxLog2f(input: Float): Float {
        require(input > 0f) { "input must be positive" }
        val bits = input.toBits()
        return bits.toFloat() * 1.1920929e-7f - 126.942695f
    }

    /** Converts a log2 value to dB: dB = log2 * 10*log10(2) ≈ log2 * 3.0103. */
    fun log2ToDb(inLog2: Float): Float = 3.010299956639812f * inLog2
}
