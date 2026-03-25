package land.ubermorgen.aec3.audioprocessing

import land.ubermorgen.aec3.audioprocessing.resampler.PushSincResampler

/**
 * Multi-channel audio buffer with optional resampling and frequency-band splitting.
 * Port of `audio_processing/audio_buffer.rs`.
 *
 * Data is stored internally as float-S16 (range [-32768, +32767]).
 */
class AudioBuffer(
    private val inputNumFrames: Int,
    private val inputNumChannels: Int,
    private val bufferNumFrames: Int,
    private val bufferNumChannels: Int,
    private val outputNumFrames: Int,
) {
    companion object {
        const val SPLIT_BAND_SIZE = 160
        const val MAX_SAMPLE_RATE = 384_000
        private const val SAMPLES_PER_32KHZ_CHANNEL = 320
        private const val SAMPLES_PER_48KHZ_CHANNEL = 480
        private const val MAX_SAMPLES_PER_CHANNEL = MAX_SAMPLE_RATE / 100

        fun fromSampleRates(
            inputRate: Int, inputChannels: Int,
            bufferRate: Int, bufferChannels: Int,
            outputRate: Int,
        ) = AudioBuffer(
            inputRate / 100, inputChannels,
            bufferRate / 100, bufferChannels,
            outputRate / 100,
        )

        private fun numBandsFromFrames(numFrames: Int) = when (numFrames) {
            SAMPLES_PER_32KHZ_CHANNEL -> 2
            SAMPLES_PER_48KHZ_CHANNEL -> 3
            else -> 1
        }
    }

    init {
        require(inputNumFrames > 0 && bufferNumFrames > 0 && outputNumFrames > 0)
        require(inputNumChannels > 0 && bufferNumChannels > 0)
        require(bufferNumChannels <= inputNumChannels)
    }

    val numBands: Int = numBandsFromFrames(bufferNumFrames)
    val numSplitFrames: Int = bufferNumFrames / numBands
    private val data = ChannelBuffer(bufferNumFrames, bufferNumChannels, 1)
    private val splitData: ChannelBuffer? =
        if (numBands > 1) ChannelBuffer(bufferNumFrames, bufferNumChannels, numBands) else null
    private val splittingFilter: SplittingFilter? =
        if (numBands > 1) SplittingFilter(bufferNumChannels, numBands, bufferNumFrames) else null

    private val inputResamplers: Array<PushSincResampler?> =
        if (inputNumFrames != bufferNumFrames)
            Array(bufferNumChannels) { PushSincResampler(inputNumFrames, bufferNumFrames) }
        else arrayOfNulls(0)

    private val outputResamplers: Array<PushSincResampler?> =
        if (outputNumFrames != bufferNumFrames)
            Array(bufferNumChannels) { PushSincResampler(bufferNumFrames, outputNumFrames) }
        else arrayOfNulls(0)

    private var downmixByAveraging = true
    private var channelForDownmixing = 0

    var numChannels: Int = bufferNumChannels
        private set

    val numFrames: Int get() = bufferNumFrames
    val numFramesPerBand: Int get() = numSplitFrames

    // -------------------------------------------------------------------------
    // Configuration
    // -------------------------------------------------------------------------

    fun setDownmixingToSpecificChannel(channel: Int) {
        downmixByAveraging = false
        channelForDownmixing = channel.coerceAtMost(inputNumChannels - 1)
    }

    fun setDownmixingByAveraging() { downmixByAveraging = true }

    fun setNumChannels(n: Int) {
        require(n <= bufferNumChannels)
        numChannels = n
        data.numChannels = n
        splitData?.numChannels = n
    }

    // -------------------------------------------------------------------------
    // Channel / band access (copies)
    // -------------------------------------------------------------------------

    fun channel(ch: Int): FloatArray = data.channel(ch)
    fun setChannel(ch: Int, src: FloatArray) = data.setChannel(ch, src)

    fun splitBand(ch: Int, band: Int): FloatArray =
        (splitData ?: data).band(ch, band)

    fun setSplitBand(ch: Int, band: Int, src: FloatArray) {
        if (numBands > 1) splitData!!.setBand(ch, band, src)
        else data.setBand(ch, 0, src)
    }

    // -------------------------------------------------------------------------
    // copy_from (float[])
    // -------------------------------------------------------------------------

    /**
     * Copies interleaved float data (normalised [-1,+1]) from [streamConfig] +
     * [channelData] into this buffer, resampling if needed.
     */
    fun copyFrom(channelData: Array<FloatArray>, streamConfig: StreamConfig) {
        require(channelData.size == streamConfig.numChannels)
        require(streamConfig.numFrames == inputNumFrames)
        restoreNumChannels()
        val downmixNeeded = inputNumChannels > 1 && numChannels == 1
        val resamplingRequired = inputNumFrames != bufferNumFrames
        val scratch = FloatArray(MAX_SAMPLES_PER_CHANNEL)

        if (downmixNeeded) {
            val downmixed: FloatArray = if (downmixByAveraging) {
                for (i in 0 until inputNumFrames) {
                    var v = channelData[0][i]
                    for (ch in 1 until inputNumChannels) v += channelData[ch][i]
                    scratch[i] = v / inputNumChannels
                }
                scratch
            } else {
                channelData[channelForDownmixing.coerceAtMost(inputNumChannels - 1)]
            }
            val dest = data.data; val dstOff = data.channelOffset(0)
            if (resamplingRequired) {
                val tmp = FloatArray(bufferNumFrames)
                inputResamplers[0]!!.resampleF32(downmixed.copyOf(inputNumFrames), tmp)
                floatSliceToFloatS16InPlace(tmp)
                tmp.copyInto(dest, dstOff)
            } else {
                for (i in 0 until inputNumFrames) dest[dstOff + i] = floatToFloatS16(downmixed[i])
            }
            return
        }

        for (ch in 0 until numChannels) {
            val dstOff = data.channelOffset(ch)
            if (resamplingRequired) {
                val tmp = FloatArray(bufferNumFrames)
                inputResamplers[ch]!!.resampleF32(channelData[ch], tmp)
                floatSliceToFloatS16InPlace(tmp)
                tmp.copyInto(data.data, dstOff)
            } else {
                for (i in 0 until inputNumFrames) data.data[dstOff + i] = floatToFloatS16(channelData[ch][i])
            }
        }
    }

    // -------------------------------------------------------------------------
    // copy_from_frame (interleaved i16 via AudioFrame)
    // -------------------------------------------------------------------------

    fun copyFromFrame(frame: AudioFrame) {
        require(frame.numChannels == inputNumChannels)
        require(frame.samplesPerChannel == inputNumFrames)
        restoreNumChannels()
        val interleaved = frame.data()
        if (numChannels == 1) copyFromFrameMono(interleaved)
        else copyFromFrameMulti(interleaved)
    }

    private fun copyFromFrameMono(interleaved: ShortArray) {
        val resamplingRequired = inputNumFrames != bufferNumFrames
        val tmp = FloatArray(inputNumFrames)
        val dstOff = data.channelOffset(0)

        fun fillMono() {
            if (inputNumChannels == 1) {
                for (i in 0 until inputNumFrames) tmp[i] = interleaved[i].toFloat()
            } else if (downmixByAveraging) {
                for (f in 0 until inputNumFrames) {
                    var sum = 0
                    for (ch in 0 until inputNumChannels) sum += interleaved[f * inputNumChannels + ch].toInt()
                    tmp[f] = (sum / inputNumChannels).toFloat()
                }
            } else {
                val ch = channelForDownmixing.coerceAtMost(inputNumChannels - 1)
                for (f in 0 until inputNumFrames) tmp[f] = interleaved[f * inputNumChannels + ch].toFloat()
            }
        }
        fillMono()
        if (resamplingRequired) {
            val out = FloatArray(bufferNumFrames)
            inputResamplers[0]!!.resampleF32(tmp, out)
            out.copyInto(data.data, dstOff)
        } else {
            tmp.copyInto(data.data, dstOff)
        }
    }

    private fun copyFromFrameMulti(interleaved: ShortArray) {
        val resamplingRequired = inputNumFrames != bufferNumFrames
        val tmp = FloatArray(inputNumFrames)
        for (ch in 0 until numChannels) {
            val dstOff = data.channelOffset(ch)
            for (f in 0 until inputNumFrames) tmp[f] = interleaved[f * inputNumChannels + ch].toFloat()
            if (resamplingRequired) {
                val out = FloatArray(bufferNumFrames)
                inputResamplers[ch]!!.resampleF32(tmp, out)
                out.copyInto(data.data, dstOff)
            } else {
                tmp.copyInto(data.data, dstOff)
            }
        }
    }

    // -------------------------------------------------------------------------
    // copy_to_frame
    // -------------------------------------------------------------------------

    fun copyToFrame(frame: AudioFrame) {
        val frameChannels = frame.numChannels
        require(frameChannels == numChannels || numChannels == 1)
        require(frameChannels > 0)
        require(frame.samplesPerChannel == outputNumFrames)
        val resamplingRequired = bufferNumFrames != outputNumFrames
        val interleaved = frame.mutableData()
        if (numChannels == 1) copyMonoToFrame(interleaved, frameChannels, resamplingRequired)
        else copyMultiToFrame(interleaved, frameChannels, resamplingRequired)
    }

    private fun copyMonoToFrame(interleaved: ShortArray, frameChannels: Int, resample: Boolean) {
        val source: FloatArray
        val srcOff: Int
        val tmpBuf = FloatArray(outputNumFrames)
        if (resample) {
            outputResamplers[0]!!.resampleF32(data.channel(0), tmpBuf)
            source = tmpBuf; srcOff = 0
        } else {
            source = data.data; srcOff = data.channelOffset(0)
        }
        if (frameChannels == 1) {
            for (i in 0 until outputNumFrames) interleaved[i] = floatS16ToS16(source[srcOff + i])
        } else {
            for (i in 0 until outputNumFrames) {
                val v = floatS16ToS16(source[srcOff + i])
                for (ch in 0 until frameChannels) interleaved[i * frameChannels + ch] = v
            }
        }
    }

    private fun copyMultiToFrame(interleaved: ShortArray, frameChannels: Int, resample: Boolean) {
        val tmp = FloatArray(outputNumFrames)
        for (ch in 0 until numChannels) {
            if (resample) {
                outputResamplers[ch]!!.resampleF32(data.channel(ch), tmp)
                for (i in 0 until outputNumFrames) interleaved[i * frameChannels + ch] = floatS16ToS16(tmp[i])
            } else {
                val srcOff = data.channelOffset(ch)
                for (i in 0 until outputNumFrames)
                    interleaved[i * frameChannels + ch] = floatS16ToS16(data.data[srcOff + i])
            }
        }
        // Duplicate first channel into any extra output channels
        for (ch in numChannels until frameChannels) {
            for (i in 0 until outputNumFrames)
                interleaved[i * frameChannels + ch] = interleaved[i * frameChannels]
        }
    }

    // -------------------------------------------------------------------------
    // copy_to_stream (float output)
    // -------------------------------------------------------------------------

    fun copyToStream(streamConfig: StreamConfig, channelData: Array<FloatArray>) {
        require(streamConfig.numFrames == outputNumFrames)
        require(channelData.size >= streamConfig.numChannels)
        require(streamConfig.numChannels >= numChannels)
        val resamplingRequired = outputNumFrames != bufferNumFrames
        val tmp = FloatArray(outputNumFrames)
        for (ch in 0 until numChannels) {
            if (resamplingRequired) {
                outputResamplers[ch]!!.resampleF32(data.channel(ch), tmp)
                for (i in 0 until outputNumFrames) channelData[ch][i] = floatS16ToFloat(tmp[i])
            } else {
                val srcOff = data.channelOffset(ch)
                for (i in 0 until outputNumFrames)
                    channelData[ch][i] = floatS16ToFloat(data.data[srcOff + i])
            }
        }
        // Duplicate first channel into extra output channels
        val extraNeeded = streamConfig.numChannels - numChannels
        if (extraNeeded > 0) {
            val ref = channelData[0]
            for (ch in numChannels until streamConfig.numChannels)
                ref.copyInto(channelData[ch], 0, 0, outputNumFrames)
        }
    }

    // -------------------------------------------------------------------------
    // copy_to_audio_buffer
    // -------------------------------------------------------------------------

    fun copyToAudioBuffer(other: AudioBuffer) {
        require(other.numFrames == outputNumFrames)
        require(other.numChannels >= numChannels)
        val resamplingRequired = outputNumFrames != bufferNumFrames
        for (ch in 0 until numChannels) {
            val dest = other.data.data; val dstOff = other.data.channelOffset(ch)
            if (resamplingRequired) {
                val tmp = FloatArray(outputNumFrames)
                outputResamplers[ch]!!.resampleF32(data.channel(ch), tmp)
                tmp.copyInto(dest, dstOff)
            } else {
                data.data.copyInto(dest, dstOff, data.channelOffset(ch), data.channelOffset(ch) + bufferNumFrames)
            }
        }
        if (other.numChannels > numChannels) {
            val ref = other.data.channel(0)
            for (ch in numChannels until other.numChannels) other.data.setChannel(ch, ref)
        }
    }

    // -------------------------------------------------------------------------
    // Band splitting / merging
    // -------------------------------------------------------------------------

    fun splitIntoFrequencyBands() {
        if (numBands > 1 && splittingFilter != null && splitData != null) {
            splittingFilter.analysis(data, splitData)
        }
    }

    fun mergeFrequencyBands() {
        if (numBands > 1 && splittingFilter != null && splitData != null) {
            splittingFilter.synthesis(splitData, data)
        }
    }

    // -------------------------------------------------------------------------

    fun exportSplitChannelData(channel: Int, splitBandData: Array<ShortArray>) {
        require(splitBandData.size == numBands)
        for (band in 0 until numBands) {
            val src = splitBand(channel, band)
            for (i in src.indices) splitBandData[band][i] = floatS16ToS16(src[i])
        }
    }

    fun importSplitChannelData(channel: Int, splitBandData: Array<ShortArray>) {
        require(splitBandData.size == numBands)
        for (band in 0 until numBands) {
            val target = (splitData ?: data)
            val off = target.bandOffset(channel, band)
            for (i in 0 until target.numFramesPerBand) target.data[off + i] = splitBandData[band][i].toFloat()
        }
    }

    private fun restoreNumChannels() {
        numChannels = bufferNumChannels
        data.numChannels = bufferNumChannels
        splitData?.numChannels = bufferNumChannels
    }
}
