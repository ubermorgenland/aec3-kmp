package land.ubermorgen.aec3.audioprocessing.agc2

import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.SATURATION_PROTECTOR_BUFFER_SIZE

/**
 * A circular buffer with fixed maximum capacity.
 *
 * New values are pushed at the back. When full, the oldest value is dropped.
 * Port of `agc2/saturation_protector_buffer.rs`.
 */
internal class SaturationProtectorBuffer {

    companion object {
        const val K_BUFFER_SIZE: Int = SATURATION_PROTECTOR_BUFFER_SIZE

        /** Copies all state from [src] into [dst] in-place. */
        fun copyState(src: SaturationProtectorBuffer, dst: SaturationProtectorBuffer) {
            src.data.copyInto(dst.data)
            dst.next = src.next
            dst.size = src.size
        }
    }

    private val data = FloatArray(K_BUFFER_SIZE)
    private var next: Int = 0
    private var size: Int = 0

    val capacity: Int get() = K_BUFFER_SIZE

    fun size(): Int = size

    fun reset() {
        next = 0
        size = 0
    }

    /** Returns the oldest element currently stored, or null if empty. */
    fun front(): Float? {
        if (size == 0) return null
        return data[frontIndex()]
    }

    /** Pushes one value, overwriting the oldest when full. */
    fun pushBack(value: Float) {
        data[next] = value
        next++
        if (next == K_BUFFER_SIZE) next = 0
        if (size < K_BUFFER_SIZE) size++
    }

    /** Creates an independent copy of this buffer. */
    fun copy(): SaturationProtectorBuffer {
        val c = SaturationProtectorBuffer()
        this.data.copyInto(c.data)
        c.next = this.next
        c.size = this.size
        return c
    }

    private fun frontIndex(): Int =
        if (size == K_BUFFER_SIZE) next else 0
}
