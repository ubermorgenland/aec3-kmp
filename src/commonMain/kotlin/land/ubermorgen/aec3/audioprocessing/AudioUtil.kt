package land.ubermorgen.aec3.audioprocessing

/**
 * Audio sample-format conversion utilities.
 * Port of `audio_processing/audio_util.h` and the local helpers in audio_buffer.rs.
 *
 * "float-S16" means a float value in the range [-32768, +32767] (integer PCM
 * represented as float). Distinct from normalised float in [-1, +1].
 */

// ---------------------------------------------------------------------------
// Scalar conversions
// ---------------------------------------------------------------------------

internal fun s16ToFloatS16(v: Short): Float = v.toFloat()

internal fun floatS16ToS16(v: Float): Short {
    var clamped = v.coerceIn(-32768f, 32767f)
    clamped += if (clamped >= 0f) 0.5f else -0.5f
    return clamped.toInt().toShort()
}

internal fun floatToS16(v: Float): Short = floatS16ToS16(v * 32768f)

internal fun floatToFloatS16(v: Float): Float = v.coerceIn(-1f, 1f) * 32768f

internal fun floatS16ToFloat(v: Float): Float = v.coerceIn(-32768f, 32768f) * (1f / 32768f)

// ---------------------------------------------------------------------------
// Slice conversions
// ---------------------------------------------------------------------------

internal fun s16SliceToFloatS16(src: ShortArray, dest: FloatArray) {
    require(src.size == dest.size)
    for (i in src.indices) dest[i] = src[i].toFloat()
}

internal fun floatS16SliceToS16(src: FloatArray, dest: ShortArray) {
    require(src.size == dest.size)
    for (i in src.indices) dest[i] = floatS16ToS16(src[i])
}

internal fun floatSliceToFloatS16(src: FloatArray, dest: FloatArray) {
    require(src.size == dest.size)
    for (i in src.indices) dest[i] = floatToFloatS16(src[i])
}

internal fun floatSliceToFloatS16InPlace(data: FloatArray) {
    for (i in data.indices) data[i] = floatToFloatS16(data[i])
}

internal fun floatS16SliceToFloat(src: FloatArray, dest: FloatArray) {
    require(src.size == dest.size)
    for (i in src.indices) dest[i] = floatS16ToFloat(src[i])
}

internal fun floatS16SliceToFloatInPlace(data: FloatArray) {
    for (i in data.indices) data[i] = floatS16ToFloat(data[i])
}

// ---------------------------------------------------------------------------
// Interleave / de-interleave
// ---------------------------------------------------------------------------

internal fun deinterleave(
    interleaved: ShortArray,
    samplesPerChannel: Int,
    numChannels: Int,
    deinterleaved: Array<ShortArray>,
) {
    for (ch in 0 until numChannels) {
        val output = deinterleaved[ch]
        var idx = ch
        for (s in 0 until samplesPerChannel) {
            output[s] = interleaved[idx]
            idx += numChannels
        }
    }
}

internal fun interleave(
    deinterleaved: Array<FloatArray>,
    samplesPerChannel: Int,
    numChannels: Int,
    interleaved: ShortArray,
) {
    for (ch in 0 until numChannels) {
        val input = deinterleaved[ch]
        var idx = ch
        for (s in 0 until samplesPerChannel) {
            interleaved[idx] = floatS16ToS16(input[s])
            idx += numChannels
        }
    }
}

internal fun downmixToMonoF32(inputChannels: Array<FloatArray>, numFrames: Int, out: FloatArray) {
    for (i in 0 until numFrames) {
        var value = inputChannels[0][i]
        for (ch in 1 until inputChannels.size) value += inputChannels[ch][i]
        out[i] = value / inputChannels.size
    }
}

// ---------------------------------------------------------------------------
// Used in AudioBuffer.copy_to_frame (interleave_channel helper)
// ---------------------------------------------------------------------------

/** Writes floatS16 samples from [src] into the interleaved [dest] at [channel] stride. */
internal fun interleaveChannel(channel: Int, numChannels: Int, src: FloatArray, dest: ShortArray) {
    var idx = channel
    for (sample in src) {
        dest[idx] = floatS16ToS16(sample)
        idx += numChannels
    }
}
