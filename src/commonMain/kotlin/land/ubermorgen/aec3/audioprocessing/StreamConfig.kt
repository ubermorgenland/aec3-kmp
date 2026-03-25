package land.ubermorgen.aec3.audioprocessing

/**
 * Minimal port of WebRTC's `StreamConfig` helper.
 * Describes a single audio stream (sample rate, channel count, keyboard channel).
 */
class StreamConfig(
    sampleRateHz: Int,
    numChannels: Int,
    val hasKeyboard: Boolean = false,
) {
    var sampleRateHz: Int = sampleRateHz
        set(value) { field = value; numFrames = framesFromRate(value) }

    var numChannels: Int = numChannels

    var numFrames: Int = framesFromRate(sampleRateHz)
        private set

    val numSamples: Int get() = numFrames * numChannels

    companion object {
        private const val CHUNK_SIZE_MS = 10

        private fun framesFromRate(rate: Int): Int =
            if (rate == 0) 0 else CHUNK_SIZE_MS * rate / 1000
    }
}
