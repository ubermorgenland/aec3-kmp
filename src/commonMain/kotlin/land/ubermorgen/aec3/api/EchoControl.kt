package land.ubermorgen.aec3.api

/**
 * Interface representing an acoustic echo cancellation submodule.
 * Port of the `EchoControl` trait in `api/control.rs`.
 *
 * The associated type `Buffer` is replaced by a generic type parameter [B].
 */
interface EchoControl<B> {

    /** Analysis (without modification) of the render signal. */
    fun analyzeRender(render: B)

    /** Analysis (without modification) of the capture signal. */
    fun analyzeCapture(capture: B)

    /** Processes the capture signal to remove the echo. */
    fun processCapture(capture: B, levelChange: Boolean)

    /**
     * Processes the capture signal and also populates [linearOutput] with the
     * output of the linear AEC filter (before non-linear suppression).
     */
    fun processCaptureWithLinearOutput(
        capture: B,
        linearOutput: B,
        levelChange: Boolean,
    )

    /** Returns the current performance metrics. */
    fun metrics(): Metrics

    /** Provides an optional external estimate of the audio buffer delay in ms. */
    fun setAudioBufferDelay(delayMs: Int)

    /** Returns true if the signal is actively being modified (echo present). */
    fun activeProcessing(): Boolean
}

/**
 * Factory interface for creating [EchoControl] instances.
 * Port of the `EchoControlFactory` trait in `api/control.rs`.
 */
interface EchoControlFactory<B, C : EchoControl<B>> {

    fun create(
        sampleRateHz: Int,
        numRenderChannels: Int,
        numCaptureChannels: Int,
    ): C
}
