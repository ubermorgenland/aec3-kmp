package land.ubermorgen.aec3.audioprocessing

/**
 * Flat float buffer organised as [numChannels × numFrames] samples, optionally
 * sub-divided into [numBands] equal-length bands per channel.
 *
 * Port of `ChannelBuffer<f32>` from `audio_processing/channel_buffer.rs`.
 *
 * Memory layout (same as Rust):
 *   data[channel * numFrames + band * numFramesPerBand + frame]
 *
 * Because Kotlin has no mutable slice views, callers that need to write into a
 * band or channel work directly via [data] + the offset helpers
 * [channelOffset] / [bandOffset].  Convenience copy methods
 * [copyFromChannel] / [copyToChannel] etc. are provided for callers that
 * already have a separate FloatArray.
 */
class ChannelBuffer(
    val numFrames: Int,
    numChannels: Int,
    val numBands: Int = 1,
) {
    init {
        require(numFrames > 0)
        require(numChannels > 0)
        require(numBands >= 1)
        require(numFrames % numBands == 0)
    }

    /** Flat backing store; size = numFrames × numAllocatedChannels. */
    val data: FloatArray = FloatArray(numFrames * numChannels)

    val numFramesPerBand: Int = numFrames / numBands
    private val numAllocatedChannels: Int = numChannels

    var numChannels: Int = numChannels
        set(value) {
            require(value <= numAllocatedChannels) {
                "numChannels $value > numAllocatedChannels $numAllocatedChannels"
            }
            field = value
        }

    // -------------------------------------------------------------------------
    // Offset helpers (for code that operates on the raw flat array)
    // -------------------------------------------------------------------------

    fun channelOffset(ch: Int): Int {
        require(ch < numChannels) { "channel $ch >= numChannels $numChannels" }
        return ch * numFrames
    }

    fun bandOffset(ch: Int, band: Int): Int {
        require(ch < numChannels) { "channel $ch >= numChannels $numChannels" }
        require(band < numBands) { "band $band >= numBands $numBands" }
        return ch * numFrames + band * numFramesPerBand
    }

    // -------------------------------------------------------------------------
    // Copy-based read / write access
    // -------------------------------------------------------------------------

    /** Returns a fresh [FloatArray] copy of channel [ch]. */
    fun channel(ch: Int): FloatArray {
        val off = channelOffset(ch)
        return data.copyOfRange(off, off + numFrames)
    }

    /** Copies [src] (length [numFrames]) into channel [ch]. */
    fun setChannel(ch: Int, src: FloatArray) {
        require(src.size >= numFrames)
        src.copyInto(data, channelOffset(ch), 0, numFrames)
    }

    /** Copies [src] starting at [srcOffset] into channel [ch]. */
    fun setChannel(ch: Int, src: FloatArray, srcOffset: Int) {
        src.copyInto(data, channelOffset(ch), srcOffset, srcOffset + numFrames)
    }

    /** Returns a fresh [FloatArray] copy of band [band] of channel [ch]. */
    fun band(ch: Int, band: Int): FloatArray {
        val off = bandOffset(ch, band)
        return data.copyOfRange(off, off + numFramesPerBand)
    }

    /** Copies [src] (length [numFramesPerBand]) into band [band] of channel [ch]. */
    fun setBand(ch: Int, band: Int, src: FloatArray) {
        require(src.size >= numFramesPerBand)
        src.copyInto(data, bandOffset(ch, band), 0, numFramesPerBand)
    }
}

// ---------------------------------------------------------------------------

/**
 * Flat short (i16) buffer with the same layout as [ChannelBuffer].
 * Used only by [IFChannelBuffer].
 */
class ShortChannelBuffer(
    val numFrames: Int,
    numChannels: Int,
    val numBands: Int = 1,
) {
    init {
        require(numFrames > 0 && numChannels > 0 && numBands >= 1)
        require(numFrames % numBands == 0)
    }

    val data: ShortArray = ShortArray(numFrames * numChannels)
    val numFramesPerBand: Int = numFrames / numBands
    private val numAllocatedChannels: Int = numChannels

    var numChannels: Int = numChannels
        set(value) {
            require(value <= numAllocatedChannels)
            field = value
        }

    fun channelOffset(ch: Int): Int = ch * numFrames
    fun bandOffset(ch: Int, band: Int): Int = ch * numFrames + band * numFramesPerBand

    fun channel(ch: Int): ShortArray = data.copyOfRange(channelOffset(ch), channelOffset(ch) + numFrames)
    fun setChannel(ch: Int, src: ShortArray) = src.copyInto(data, channelOffset(ch), 0, numFrames)
    fun band(ch: Int, b: Int): ShortArray = data.copyOfRange(bandOffset(ch, b), bandOffset(ch, b) + numFramesPerBand)
    fun setBand(ch: Int, b: Int, src: ShortArray) = src.copyInto(data, bandOffset(ch, b), 0, numFramesPerBand)
}

// ---------------------------------------------------------------------------

/**
 * Interleaved float/short channel buffer that lazily converts between the two
 * representations.
 *
 * Port of `IFChannelBuffer` in `channel_buffer.rs`.
 */
class IFChannelBuffer(numFrames: Int, numChannels: Int, numBands: Int = 1) {

    private var ivalid = true
    private val ibuf = ShortChannelBuffer(numFrames, numChannels, numBands)
    private var fvalid = true
    private val fbuf = ChannelBuffer(numFrames, numChannels, numBands)

    fun ibuf(): ShortChannelBuffer {
        refreshI()
        fvalid = false
        return ibuf
    }

    fun fbuf(): ChannelBuffer {
        refreshF()
        ivalid = false
        return fbuf
    }

    fun ibufConst(): ShortChannelBuffer { refreshI(); return ibuf }
    fun fbufConst(): ChannelBuffer { refreshF(); return fbuf }

    fun setNumChannels(n: Int) {
        ibuf.numChannels = n
        fbuf.numChannels = n
    }

    private fun refreshF() {
        if (fvalid) return
        check(ivalid)
        for (ch in 0 until ibuf.numChannels) {
            val src = ibuf.data; val dst = fbuf.data
            val srcOff = ibuf.channelOffset(ch); val dstOff = fbuf.channelOffset(ch)
            for (i in 0 until ibuf.numFrames) dst[dstOff + i] = src[srcOff + i].toFloat()
        }
        fbuf.numChannels = ibuf.numChannels
        fvalid = true
    }

    private fun refreshI() {
        if (ivalid) return
        check(fvalid)
        for (ch in 0 until fbuf.numChannels) {
            val src = fbuf.data; val dst = ibuf.data
            val srcOff = fbuf.channelOffset(ch); val dstOff = ibuf.channelOffset(ch)
            for (i in 0 until fbuf.numFrames) dst[dstOff + i] = floatS16ToS16(src[srcOff + i])
        }
        ibuf.numChannels = fbuf.numChannels
        ivalid = true
    }
}
