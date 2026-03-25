package land.ubermorgen.aec3.audioprocessing

/**
 * QMF-based splitting / synthesis filter.
 *
 * Produces 2 or 3 sub-bands per channel using either a two-band QMF
 * (fixed-point all-pass pair) or the three-band polyphase DCT filter bank.
 *
 * Port of `audio_processing/splitting_filter.rs`.
 */
class SplittingFilter(
    numChannels: Int,
    private val numBands: Int,
    numFrames: Int,
) {
    init {
        require(numBands == 2 || numBands == 3)
    }

    // Two-band path: per-channel QMF states
    private val twoBandStates: Array<TwoBandStates?> =
        if (numBands == 2) Array(numChannels) { TwoBandStates() } else arrayOfNulls(0)

    // Three-band path: per-channel filter banks
    private val threeBandFilterBanks: Array<ThreeBandFilterBank?> =
        if (numBands == 3) Array(numChannels) { ThreeBandFilterBank(numFrames) } else arrayOfNulls(0)

    // -------------------------------------------------------------------------

    fun analysis(data: ChannelBuffer, bands: ChannelBuffer) {
        require(numBands == bands.numBands)
        require(data.numChannels == bands.numChannels)
        require(data.numFrames == bands.numFramesPerBand * bands.numBands)
        if (numBands == 2) twoBandsAnalysis(data, bands) else threeBandsAnalysis(data, bands)
    }

    fun synthesis(bands: ChannelBuffer, data: ChannelBuffer) {
        require(numBands == bands.numBands)
        require(data.numChannels == bands.numChannels)
        require(data.numFrames == bands.numFramesPerBand * bands.numBands)
        if (numBands == 2) twoBandsSynthesis(bands, data) else threeBandsSynthesis(bands, data)
    }

    // -------------------------------------------------------------------------
    // Two-band path (fixed-point QMF, 16 kHz → 2×8 kHz)
    // -------------------------------------------------------------------------

    private fun twoBandsAnalysis(data: ChannelBuffer, bands: ChannelBuffer) {
        require(data.numFrames == TWO_BAND_FILTER_SAMPLES_PER_FRAME)
        for (ch in 0 until data.numChannels) {
            val state = twoBandStates[ch]!!
            val fullBand = ShortArray(TWO_BAND_FILTER_SAMPLES_PER_FRAME)
            floatS16SliceToS16Region(data.data, data.channelOffset(ch), fullBand, 0, TWO_BAND_FILTER_SAMPLES_PER_FRAME)
            val lowBand = ShortArray(SAMPLES_PER_BAND)
            val highBand = ShortArray(SAMPLES_PER_BAND)
            analysisQmf(fullBand, lowBand, highBand, state.analysisState1, state.analysisState2)
            s16SliceToFloatS16Region(lowBand, 0, bands.data, bands.bandOffset(ch, 0), SAMPLES_PER_BAND)
            s16SliceToFloatS16Region(highBand, 0, bands.data, bands.bandOffset(ch, 1), SAMPLES_PER_BAND)
        }
    }

    private fun twoBandsSynthesis(bands: ChannelBuffer, data: ChannelBuffer) {
        require(data.numFrames == TWO_BAND_FILTER_SAMPLES_PER_FRAME)
        for (ch in 0 until data.numChannels) {
            val state = twoBandStates[ch]!!
            val lowBand = ShortArray(SAMPLES_PER_BAND)
            val highBand = ShortArray(SAMPLES_PER_BAND)
            floatS16SliceToS16Region(bands.data, bands.bandOffset(ch, 0), lowBand, 0, SAMPLES_PER_BAND)
            floatS16SliceToS16Region(bands.data, bands.bandOffset(ch, 1), highBand, 0, SAMPLES_PER_BAND)
            val fullBand = ShortArray(TWO_BAND_FILTER_SAMPLES_PER_FRAME)
            synthesisQmf(lowBand, highBand, fullBand, state.synthesisState1, state.synthesisState2)
            s16SliceToFloatS16Region(fullBand, 0, data.data, data.channelOffset(ch), TWO_BAND_FILTER_SAMPLES_PER_FRAME)
        }
    }

    // -------------------------------------------------------------------------
    // Three-band path
    // -------------------------------------------------------------------------

    private fun threeBandsAnalysis(data: ChannelBuffer, bands: ChannelBuffer) {
        for (ch in 0 until data.numChannels) {
            threeBandFilterBanks[ch]!!.analysis(
                data.data, data.channelOffset(ch),
                bands.data, bands.channelOffset(ch),
            )
        }
    }

    private fun threeBandsSynthesis(bands: ChannelBuffer, data: ChannelBuffer) {
        for (ch in 0 until data.numChannels) {
            threeBandFilterBanks[ch]!!.synthesis(
                bands.data, bands.channelOffset(ch),
                data.data, data.channelOffset(ch),
            )
        }
    }

    // -------------------------------------------------------------------------
    // Flat-array slice helpers (avoid allocations in hot path)
    // -------------------------------------------------------------------------

    private fun floatS16SliceToS16Region(
        src: FloatArray, srcOff: Int,
        dst: ShortArray, dstOff: Int,
        len: Int,
    ) {
        for (i in 0 until len) dst[dstOff + i] = floatS16ToS16(src[srcOff + i])
    }

    private fun s16SliceToFloatS16Region(
        src: ShortArray, srcOff: Int,
        dst: FloatArray, dstOff: Int,
        len: Int,
    ) {
        for (i in 0 until len) dst[dstOff + i] = src[srcOff + i].toFloat()
    }

    // -------------------------------------------------------------------------
    // Two-band QMF (fixed-point)
    // -------------------------------------------------------------------------

    private inner class TwoBandStates {
        val analysisState1 = IntArray(STATE_SIZE)
        val analysisState2 = IntArray(STATE_SIZE)
        val synthesisState1 = IntArray(STATE_SIZE)
        val synthesisState2 = IntArray(STATE_SIZE)
    }

    private fun analysisQmf(
        inData: ShortArray,
        lowBand: ShortArray,
        highBand: ShortArray,
        filterState1: IntArray,
        filterState2: IntArray,
    ) {
        val bandLength = inData.size / 2
        val halfIn1 = IntArray(MAX_BAND_FRAME_LENGTH)
        val halfIn2 = IntArray(MAX_BAND_FRAME_LENGTH)
        val filter1 = IntArray(MAX_BAND_FRAME_LENGTH)
        val filter2 = IntArray(MAX_BAND_FRAME_LENGTH)

        for (i in 0 until bandLength) {
            halfIn2[i] = inData[2 * i].toInt() shl 10
            halfIn1[i] = inData[2 * i + 1].toInt() shl 10
        }

        allPassQmf(halfIn1, filter1, ALL_PASS_FILTER1, filterState1, bandLength)
        allPassQmf(halfIn2, filter2, ALL_PASS_FILTER2, filterState2, bandLength)

        for (i in 0 until bandLength) {
            lowBand[i] = satW32ToW16((filter1[i] + filter2[i] + 1024) shr 11)
            highBand[i] = satW32ToW16((filter1[i] - filter2[i] + 1024) shr 11)
        }
    }

    private fun synthesisQmf(
        lowBand: ShortArray,
        highBand: ShortArray,
        outData: ShortArray,
        filterState1: IntArray,
        filterState2: IntArray,
    ) {
        val bandLength = lowBand.size
        val halfIn1 = IntArray(MAX_BAND_FRAME_LENGTH)
        val halfIn2 = IntArray(MAX_BAND_FRAME_LENGTH)
        val filter1 = IntArray(MAX_BAND_FRAME_LENGTH)
        val filter2 = IntArray(MAX_BAND_FRAME_LENGTH)

        for (i in 0 until bandLength) {
            halfIn1[i] = (lowBand[i].toInt() + highBand[i].toInt()) shl 10
            halfIn2[i] = (lowBand[i].toInt() - highBand[i].toInt()) shl 10
        }

        allPassQmf(halfIn1, filter1, ALL_PASS_FILTER2, filterState1, bandLength)
        allPassQmf(halfIn2, filter2, ALL_PASS_FILTER1, filterState2, bandLength)

        var k = 0
        for (i in 0 until bandLength) {
            outData[k++] = satW32ToW16((filter2[i] + 512) shr 10)
            outData[k++] = satW32ToW16((filter1[i] + 512) shr 10)
        }
    }

    private fun allPassQmf(
        inData: IntArray,
        outData: IntArray,
        coeffs: IntArray,   // u16 values stored as Int
        state: IntArray,
        dataLength: Int,
    ) {
        var diff = subSatW32(inData[0], state[1])
        outData[0] = scaledDiff32(coeffs[0], diff, state[0])
        for (k in 1 until dataLength) {
            diff = subSatW32(inData[k], outData[k - 1])
            outData[k] = scaledDiff32(coeffs[0], diff, inData[k - 1])
        }
        state[0] = inData[dataLength - 1]
        state[1] = outData[dataLength - 1]

        diff = subSatW32(outData[0], state[3])
        inData[0] = scaledDiff32(coeffs[1], diff, state[2])
        for (k in 1 until dataLength) {
            diff = subSatW32(outData[k], inData[k - 1])
            inData[k] = scaledDiff32(coeffs[1], diff, outData[k - 1])
        }
        state[2] = outData[dataLength - 1]
        state[3] = inData[dataLength - 1]

        diff = subSatW32(inData[0], state[5])
        outData[0] = scaledDiff32(coeffs[2], diff, state[4])
        for (k in 1 until dataLength) {
            diff = subSatW32(inData[k], outData[k - 1])
            outData[k] = scaledDiff32(coeffs[2], diff, inData[k - 1])
        }
        state[4] = inData[dataLength - 1]
        state[5] = outData[dataLength - 1]
    }

    private fun subSatW32(a: Int, b: Int): Int {
        val diff = a.minus(b)   // wrapping sub
        return if ((a < 0) != (b < 0) && (a < 0) != (diff < 0)) {
            if (diff < 0) Int.MAX_VALUE else Int.MIN_VALUE
        } else {
            diff
        }
    }

    private fun scaledDiff32(coeff: Int, value: Int, accum: Int): Int {
        val high = (value shr 16) * coeff
        val low = ((value.toLong() and 0xFFFFL) * coeff ushr 16).toInt()
        return accum + high + low
    }

    private fun satW32ToW16(value: Int): Short = value.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

    companion object {
        private const val SAMPLES_PER_BAND = 160
        private const val TWO_BAND_FILTER_SAMPLES_PER_FRAME = 320
        private const val STATE_SIZE = 6
        private const val MAX_BAND_FRAME_LENGTH = 320
        // u16 coefficients stored as Int
        private val ALL_PASS_FILTER1 = intArrayOf(6418, 36982, 57261)
        private val ALL_PASS_FILTER2 = intArrayOf(21333, 49062, 63010)
    }
}
