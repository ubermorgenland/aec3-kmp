package land.ubermorgen.aec3.api

/**
 * Performance metrics exposed by an echo controller.
 * Port of the `Metrics` struct in `api/control.rs`.
 */
data class Metrics(
    val echoReturnLoss: Double = 0.0,
    val echoReturnLossEnhancement: Double = 0.0,
    val delayMs: Int = 0,
    /** Minimum number of consecutive render calls between capture calls. */
    val renderJitterMin: Int = 0,
    /** Maximum number of consecutive render calls between capture calls. */
    val renderJitterMax: Int = 0,
    /** Minimum number of consecutive capture calls between render calls. */
    val captureJitterMin: Int = 0,
    /** Maximum number of consecutive capture calls between render calls. */
    val captureJitterMax: Int = 0,
)
