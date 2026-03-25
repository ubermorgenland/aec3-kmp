package land.ubermorgen.aec3.internal

/** Minimal complex-number type used by [land.ubermorgen.aec3.audioprocessing.utility.CascadedBiQuadFilter]. */
data class Complex(val re: Float, val im: Float) {
    companion object {
        val ZERO = Complex(0f, 0f)
    }
}
