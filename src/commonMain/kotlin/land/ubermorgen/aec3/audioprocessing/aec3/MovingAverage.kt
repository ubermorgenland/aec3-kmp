package land.ubermorgen.aec3.audioprocessing.aec3

/** Simple moving average over vectors with fixed length. Port of `moving_average.rs`. */
internal class MovingAverage(private val numElements: Int, windowLength: Int) {
    private val historyLen: Int = (windowLength - 1).coerceAtLeast(0)
    private val memory: FloatArray = FloatArray(numElements * historyLen)
    private val scaling: Float = 1f / windowLength.toFloat()
    private var memIndex: Int = 0

    fun average(input: FloatArray, output: FloatArray) {
        input.copyInto(output)
        if (historyLen > 0) {
            var off = 0
            while (off < memory.size) {
                for (i in 0 until numElements) output[i] += memory[off + i]
                off += numElements
            }
        }
        for (i in output.indices) output[i] *= scaling

        if (historyLen == 0) return
        val start = memIndex * numElements
        input.copyInto(memory, destinationOffset = start, startIndex = 0, endIndex = numElements)
        memIndex = (memIndex + 1) % historyLen
    }
}
