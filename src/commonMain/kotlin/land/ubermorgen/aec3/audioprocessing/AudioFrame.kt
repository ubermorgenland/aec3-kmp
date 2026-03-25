package land.ubermorgen.aec3.audioprocessing

/**
 * Port of `audio_processing/audio_frame.rs`.
 * `Instant`-based profile timestamps are omitted (platform-specific).
 */
enum class VadActivity { Active, Passive, Unknown }
enum class SpeechType { NormalSpeech, Plc, Cng, PlcCng, CodecPlc, Undefined }

class AudioFrame {

    companion object {
        const val MAX_DATA_SIZE_SAMPLES = 7680
    }

    private val rawData = ShortArray(MAX_DATA_SIZE_SAMPLES)
    var muted: Boolean = true
        private set

    var timestamp: Long = 0L
    var elapsedTimeMs: Long = -1L
    var ntpTimeMs: Long = -1L
    var samplesPerChannel: Int = 0
    var sampleRateHz: Int = 0
    var numChannels: Int = 0
    var channelLayout: ChannelLayout = ChannelLayout.None
    var speechType: SpeechType = SpeechType.Undefined
    var vadActivity: VadActivity = VadActivity.Unknown

    fun reset() {
        rawData.fill(0)
        muted = true
        timestamp = 0; elapsedTimeMs = -1; ntpTimeMs = -1
        samplesPerChannel = 0; sampleRateHz = 0; numChannels = 0
        channelLayout = ChannelLayout.None
        speechType = SpeechType.Undefined; vadActivity = VadActivity.Unknown
    }

    fun resetWithoutMuting() {
        val m = muted; reset(); muted = m
    }

    fun updateFrame(
        timestamp: Long,
        data: ShortArray,
        samplesPerChannel: Int,
        sampleRateHz: Int,
        speechType: SpeechType,
        vadActivity: VadActivity,
        numChannels: Int,
    ) {
        val len = samplesPerChannel * numChannels
        require(len <= MAX_DATA_SIZE_SAMPLES)
        this.timestamp = timestamp
        this.samplesPerChannel = samplesPerChannel
        this.sampleRateHz = sampleRateHz
        this.speechType = speechType
        this.vadActivity = vadActivity
        this.numChannels = numChannels
        this.channelLayout = ChannelLayout.guessFromChannelCount(numChannels)
        this.muted = false
        data.copyInto(rawData, 0, 0, len)
    }

    /** Returns a read-only view of the PCM data (zeros if muted). */
    fun data(): ShortArray {
        val len = samplesPerChannel * numChannels
        return if (muted) ShortArray(len) else rawData.copyOf(len)
    }

    /** Ensures data is not muted, fills with zeros if it was, and returns the mutable backing array. */
    fun mutableData(): ShortArray {
        if (muted) {
            val len = samplesPerChannel * numChannels
            rawData.fill(0, 0, len)
            muted = false
        }
        return rawData
    }

    fun mute() { muted = true }

    fun dataLen(): Int = samplesPerChannel * numChannels
}
