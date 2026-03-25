package land.ubermorgen.aec3.audioprocessing.aec3

enum class DelayAdjustment {
    None, BufferReadjustment, BufferFlush, DelayReset, NewDetectedDelay
}

data class EchoPathVariability(
    val gainChange: Boolean,
    val delayChange: DelayAdjustment,
    val clockDrift: Boolean,
) {
    fun audioPathChanged() = gainChange || delayChange != DelayAdjustment.None

    companion object {
        fun noChange() = EchoPathVariability(false, DelayAdjustment.None, false)
    }
}
