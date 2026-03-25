package land.ubermorgen.aec3.audioprocessing.agc2.rnn_vad

/** Shared constants for WebRTC AGC2 RNN-VAD. Port of `rnn_vad/common.rs`. */
internal object RnnVadCommon {
    const val SAMPLE_RATE_24_KHZ: Int = 24_000
    const val FRAME_SIZE_10_MS_24_KHZ: Int = SAMPLE_RATE_24_KHZ / 100      // 240
    const val FRAME_SIZE_20_MS_24_KHZ: Int = FRAME_SIZE_10_MS_24_KHZ * 2   // 480

    // Pitch buffer.
    const val MIN_PITCH_24_KHZ: Int = SAMPLE_RATE_24_KHZ / 800             // 30
    const val MAX_PITCH_24_KHZ: Int = SAMPLE_RATE_24_KHZ / 125 * 2        // 384
    const val BUF_SIZE_24_KHZ: Int = MAX_PITCH_24_KHZ + FRAME_SIZE_20_MS_24_KHZ // 864

    // 24 kHz analysis.
    const val INITIAL_MIN_PITCH_24_KHZ: Int = 3 * MIN_PITCH_24_KHZ        // 90
    const val INITIAL_NUM_LAGS_24_KHZ: Int = MAX_PITCH_24_KHZ - INITIAL_MIN_PITCH_24_KHZ // 294
    const val REFINE_NUM_LAGS_24_KHZ: Int = MAX_PITCH_24_KHZ + 1          // 385

    // 12 kHz analysis.
    const val SAMPLE_RATE_12_KHZ: Int = 12_000
    const val FRAME_SIZE_10_MS_12_KHZ: Int = SAMPLE_RATE_12_KHZ / 100     // 120
    const val FRAME_SIZE_20_MS_12_KHZ: Int = FRAME_SIZE_10_MS_12_KHZ * 2  // 240
    const val BUF_SIZE_12_KHZ: Int = BUF_SIZE_24_KHZ / 2                  // 432
    const val INITIAL_MIN_PITCH_12_KHZ: Int = INITIAL_MIN_PITCH_24_KHZ / 2 // 45
    const val MAX_PITCH_12_KHZ: Int = MAX_PITCH_24_KHZ / 2                 // 192
    const val NUM_LAGS_12_KHZ: Int = MAX_PITCH_12_KHZ - INITIAL_MIN_PITCH_12_KHZ // 147

    // 48 kHz constants.
    const val MIN_PITCH_48_KHZ: Int = MIN_PITCH_24_KHZ * 2                 // 60
    const val MAX_PITCH_48_KHZ: Int = MAX_PITCH_24_KHZ * 2                 // 768

    // Spectral features.
    const val NUM_BANDS: Int = 22
    const val NUM_LOWER_BANDS: Int = 6
    const val CEPSTRAL_COEFFS_HISTORY_SIZE: Int = 8

    const val FEATURE_VECTOR_SIZE: Int = 42
}
