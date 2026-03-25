package land.ubermorgen.aec3.audioprocessing.agc2

/**
 * Circular buffer that stores speech probabilities for a segment
 * and estimates whether the segment is active.
 * Port of `agc2/speech_probability_buffer.rs`.
 */
internal class SpeechProbabilityBuffer(private val lowProbabilityThreshold: Float) {

    companion object {
        private const val ACTIVITY_THRESHOLD = 0.9f
        private const val NUM_ANALYSIS_FRAMES = 100
        private const val TRANSIENT_WIDTH_THRESHOLD = 7
    }

    init {
        require(lowProbabilityThreshold in 0.0f..1.0f)
    }

    /** Sum of probabilities stored in [probabilities]. */
    private var sumProbabilities: Float = 0.0f
    /** Circular buffer for probabilities. */
    private val probabilities = FloatArray(NUM_ANALYSIS_FRAMES)
    /** Current circular index where newest data is written. */
    private var bufferIndex: Int = 0
    /** Indicates if buffer is full. */
    private var bufferIsFull: Boolean = false
    private var numHighProbabilityObservations: Int = 0

    /** Adds a probability to the buffer and updates the running sum. */
    fun update(probabilityIn: Float) {
        var probability = probabilityIn

        // Remove oldest entry if circular buffer is full.
        if (bufferIsFull) {
            sumProbabilities -= probabilities[bufferIndex]
        }

        // Check for transients.
        if (probability <= lowProbabilityThreshold) {
            probability = 0.0f
            if (numHighProbabilityObservations <= TRANSIENT_WIDTH_THRESHOLD) {
                removeTransient()
            }
            numHighProbabilityObservations = 0
        } else if (numHighProbabilityObservations <= TRANSIENT_WIDTH_THRESHOLD) {
            numHighProbabilityObservations++
        }

        // Update circular buffer and sum.
        probabilities[bufferIndex] = probability
        sumProbabilities += probability

        // Increment circular index and handle wrap-around.
        bufferIndex++
        if (bufferIndex >= NUM_ANALYSIS_FRAMES) {
            bufferIndex = 0
            bufferIsFull = true
        }
    }

    /** Resets histogram and forgets past. */
    fun reset() {
        sumProbabilities = 0.0f
        bufferIndex = 0
        bufferIsFull = false
        numHighProbabilityObservations = 0
    }

    /** Returns true if segment is active. */
    fun isActiveSegment(): Boolean {
        if (!bufferIsFull) return false
        if (sumProbabilities < ACTIVITY_THRESHOLD * NUM_ANALYSIS_FRAMES.toFloat()) return false
        return true
    }

    private fun removeTransient() {
        check(numHighProbabilityObservations <= TRANSIENT_WIDTH_THRESHOLD)

        var index = if (bufferIndex > 0) bufferIndex - 1 else NUM_ANALYSIS_FRAMES - 1

        var count = numHighProbabilityObservations
        while (count > 0) {
            count--
            sumProbabilities -= probabilities[index]
            probabilities[index] = 0.0f
            index = if (index > 0) index - 1 else NUM_ANALYSIS_FRAMES - 1
        }
        numHighProbabilityObservations = 0
    }
}
