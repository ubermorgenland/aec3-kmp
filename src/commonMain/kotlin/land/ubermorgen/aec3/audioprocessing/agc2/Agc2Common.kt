package land.ubermorgen.aec3.audioprocessing.agc2

/** Shared AGC2 constants mirrored from WebRTC `agc2_common.h`. */
internal object Agc2Common {
    const val MIN_FLOAT_S16_VALUE: Float = -32768.0f
    const val MAX_FLOAT_S16_VALUE: Float = 32767.0f
    const val MAX_ABS_FLOAT_S16_VALUE: Float = 32768.0f

    /** Minimum audio level in dBFS scale for S16 samples. */
    const val MIN_LEVEL_DBFS: Float = -90.31f

    const val FRAME_DURATION_MS: Int = 10
    const val SUB_FRAMES_IN_FRAME: Int = 20
    const val MAXIMAL_NUMBER_OF_SAMPLES_PER_CHANNEL: Int = 480

    // Adaptive digital gain applier settings.

    /** At what limiter levels should we start decreasing the adaptive digital gain. */
    const val LIMITER_THRESHOLD_FOR_AGC_GAIN_DBFS: Float = -1.0f

    /** Number of milliseconds to wait to periodically reset the VAD. */
    const val VAD_RESET_PERIOD_MS: Int = 1500

    /** Speech probability threshold to detect speech activity. */
    const val VAD_CONFIDENCE_THRESHOLD: Float = 0.95f

    /** Minimum number of adjacent speech frames with high confidence. */
    const val ADJACENT_SPEECH_FRAMES_THRESHOLD: Int = 12

    /** Number of milliseconds of speech frames to observe to make the estimator confident. */
    const val LEVEL_ESTIMATOR_TIME_TO_CONFIDENCE_MS: Float = 400.0f
    val LEVEL_ESTIMATOR_LEAK_FACTOR: Float = 1.0f - 1.0f / LEVEL_ESTIMATOR_TIME_TO_CONFIDENCE_MS

    // Saturation protector settings.
    const val SATURATION_PROTECTOR_INITIAL_HEADROOM_DB: Float = 20.0f
    const val SATURATION_PROTECTOR_BUFFER_SIZE: Int = 4

    // Number of interpolation points for each region of the limiter.
    const val INTERPOLATED_GAIN_CURVE_KNEE_POINTS: Int = 22
    const val INTERPOLATED_GAIN_CURVE_BEYOND_KNEE_POINTS: Int = 10
    const val INTERPOLATED_GAIN_CURVE_TOTAL_POINTS: Int =
        INTERPOLATED_GAIN_CURVE_KNEE_POINTS + INTERPOLATED_GAIN_CURVE_BEYOND_KNEE_POINTS
}
