package land.ubermorgen.aec3.audioprocessing.agc2

import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.FeaturesExtractor
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVad
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.FEATURE_VECTOR_SIZE
import land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad.RnnVadCommon.FRAME_SIZE_10_MS_24_KHZ
import land.ubermorgen.aec3.audioprocessing.resampler.PushSincResampler

/**
 * Wrapper around a mono VAD with first-channel analysis, resampling, and periodic reset.
 * Port of `audio_processing/agc2/vad_wrapper.rs`.
 */

private const val FRAME_DURATION_MS = 10
private const val NUM_FRAMES_PER_SECOND = 100
private const val VAD_RESET_PERIOD_MS = 1500

/** Single-channel VAD interface (internal — matches the Rust `MonoVad` trait). */
internal interface MonoVad {
    /** Input sample rate expected by [analyze]. */
    fun sampleRateHz(): Int
    /** Resets internal state. */
    fun reset()
    /** Analyzes one 10 ms mono frame and returns a speech probability in [0, 1]. */
    fun analyze(frame: FloatArray): Float
}

// Default backend: FeaturesExtractor + RnnVad at 24 kHz.
private class MonoVadImpl : MonoVad {
    private val featuresExtractor = FeaturesExtractor()
    private val rnnVad = RnnVad()
    private val featureVector = FloatArray(FEATURE_VECTOR_SIZE)

    override fun sampleRateHz(): Int = 24_000

    override fun reset() { rnnVad.reset() }

    override fun analyze(frame: FloatArray): Float {
        require(frame.size == FRAME_SIZE_10_MS_24_KHZ)
        val isSilence = featuresExtractor.checkSilenceComputeFeatures(frame, featureVector)
        return rnnVad.computeVadProbability(featureVector, isSilence)
    }
}

/**
 * Wraps a mono VAD to analyze the first channel of deinterleaved 10 ms frames.
 *
 * Handles:
 * - input-to-VAD sample-rate conversion via [PushSincResampler],
 * - periodic VAD reset every [vadResetPeriodMs] ms,
 * - one-time VAD reset on construction.
 *
 * @param sampleRateHz  Input sample rate (must be divisible by 100).
 * @param vadResetPeriodMs  Periodic reset interval in ms (must be a multiple of 10).
 * @param vad  Internal VAD implementation; defaults to the RNN-VAD at 24 kHz.
 */
internal class VoiceActivityDetectorWrapper(
    sampleRateHz: Int,
    vadResetPeriodMs: Int = VAD_RESET_PERIOD_MS,
    private val vad: MonoVad = MonoVadImpl(),
) {
    private val vadResetPeriodFrames: Int
    private val frameSize: Int
    private val resampledBuffer: FloatArray
    private val resampler: PushSincResampler
    private var timeToVadReset: Int

    init {
        require(vadResetPeriodMs % FRAME_DURATION_MS == 0) {
            "vadResetPeriodMs must be a multiple of $FRAME_DURATION_MS"
        }
        vadResetPeriodFrames = vadResetPeriodMs / FRAME_DURATION_MS
        require(vadResetPeriodFrames > 1)

        require(sampleRateHz % NUM_FRAMES_PER_SECOND == 0)
        frameSize = sampleRateHz / NUM_FRAMES_PER_SECOND

        val vadSampleRateHz = vad.sampleRateHz()
        require(vadSampleRateHz % NUM_FRAMES_PER_SECOND == 0)
        val vadFrameSize = vadSampleRateHz / NUM_FRAMES_PER_SECOND

        resampledBuffer = FloatArray(vadFrameSize)
        resampler = PushSincResampler(frameSize, vadFrameSize)
        timeToVadReset = vadResetPeriodFrames

        vad.reset()
    }

    /**
     * Analyzes the first channel of a deinterleaved 10 ms frame and returns a speech probability.
     *
     * [frame] must contain at least one channel; [frame[0]] must have exactly [frameSize] samples.
     */
    fun analyze(frame: Array<FloatArray>): Float {
        require(frame.isNotEmpty()) { "frame must contain at least one channel" }
        val firstChannel = frame[0]
        require(firstChannel.size == frameSize)

        // Periodic VAD reset.
        timeToVadReset--
        if (timeToVadReset == 0) {
            vad.reset()
            timeToVadReset = vadResetPeriodFrames
        }

        resampler.resampleF32(firstChannel, resampledBuffer)
        return vad.analyze(resampledBuffer)
    }
}
