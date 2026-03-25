package land.ubermorgen.aec3.audioprocessing.ns

internal const val FFT_SIZE = 256
internal const val FFT_SIZE_BY_2_PLUS_1 = FFT_SIZE / 2 + 1   // 129
internal const val NS_FRAME_SIZE = 160
internal const val OVERLAP_SIZE = 96
internal const val SHORT_STARTUP_PHASE_BLOCKS = 50
internal const val LONG_STARTUP_PHASE_BLOCKS = 200
internal const val FEATURE_UPDATE_WINDOW_SIZE = 500
internal const val LRT_FEATURE_THR = 0.5f
internal const val BIN_SIZE_LRT = 0.1f
internal const val BIN_SIZE_SPEC_FLAT = 0.05f
internal const val BIN_SIZE_SPEC_DIFF = 0.1f
