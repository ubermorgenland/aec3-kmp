package land.ubermorgen.aec3.audioprocessing.agc2

/**
 * A circular buffer to store frame-wise levels for clipping prediction.
 * Port of `agc2/clipping_predictor_level_buffer.rs`.
 */
internal class ClippingPredictorLevelBuffer(capacity: Int) {

    companion object {
        /** Recommended maximum capacity. */
        const val MAX_CAPACITY: Int = 100
    }

    /** Frame-level statistics. */
    data class Level(val average: Float, val max: Float) {
        fun equalsApprox(other: Level, epsilon: Float = 1e-6f): Boolean =
            kotlin.math.abs(average - other.average) < epsilon &&
                kotlin.math.abs(max - other.max) < epsilon
    }

    private val clampedCapacity: Int = capacity.coerceAtLeast(1)
    private val data: Array<Level> = Array(clampedCapacity) { Level(0.0f, 0.0f) }
    private var tail: Int = -1
    private var _size: Int = 0

    fun reset() {
        tail = -1
        _size = 0
    }

    fun size(): Int = _size

    fun capacity(): Int = clampedCapacity

    /** Adds [level]; when full, replaces the least recently pushed item. */
    fun push(level: Level) {
        tail++
        if (tail == clampedCapacity) tail = 0
        if (_size < clampedCapacity) _size++
        data[tail] = level
    }

    /**
     * Returns metrics over [numItems] recent items with [delay].
     *
     * [delay]=0 means latest item.
     */
    fun computePartialMetrics(delay: Int, numItems: Int): Level? {
        check(delay >= 0)
        check(delay < clampedCapacity)
        check(numItems > 0)
        check(numItems <= clampedCapacity)
        check(delay + numItems <= clampedCapacity)

        if (delay + numItems > _size) return null

        var sum = 0.0f
        var maxV = 0.0f
        val upper = numItems.coerceAtMost(_size)
        for (i in 0 until upper) {
            var idx = tail - delay - i
            if (idx < 0) idx += clampedCapacity
            val lvl = data[idx]
            sum += lvl.average
            if (lvl.max > maxV) maxV = lvl.max
        }

        return Level(average = sum / numItems.toFloat(), max = maxV)
    }
}
