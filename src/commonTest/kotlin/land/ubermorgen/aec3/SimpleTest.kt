package land.ubermorgen.aec3

import land.ubermorgen.aec3.api.EchoControl
import land.ubermorgen.aec3.audioprocessing.AudioBuffer
import land.ubermorgen.aec3.audioprocessing.aec3.EchoCanceller3
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Port of `tests/simple.rs`.
 */
class SimpleTest {

    @Test
    fun simpleIntegrationProcessesRenderAndCapture() {
        val sampleRateHz = 16_000
        val config = EchoCanceller3.createDefaultConfig(2, 2)
        val aec3 = EchoCanceller3(config, sampleRateHz, 2, 2)

        val render = AudioBuffer.fromSampleRates(sampleRateHz, 2, sampleRateHz, 2, sampleRateHz)
        val capture = AudioBuffer.fromSampleRates(sampleRateHz, 2, sampleRateHz, 2, sampleRateHz)

        val numFrames = render.numFrames

        // Fill render with two tones; fill capture with a nearend tone + scaled echo.
        val r0 = FloatArray(numFrames) { i -> cos(i / 40.0f) * 0.4f }
        val r1 = FloatArray(numFrames) { i -> cos(i / 40.0f) * 0.2f }
        render.setChannel(0, r0)
        render.setChannel(1, r1)

        val c0 = FloatArray(numFrames) { i -> sin(i / 20.0f) * 0.4f + r0[i] * 0.2f }
        val c1 = FloatArray(numFrames) { i -> sin(i / 20.0f) * 0.2f + r1[i] * 0.2f }
        capture.setChannel(0, c0)
        capture.setChannel(1, c1)

        fun flattenBuffer(b: AudioBuffer): FloatArray {
            val out = FloatArray(b.numChannels * b.numFrames)
            var off = 0
            for (ch in 0 until b.numChannels) {
                b.channel(ch).copyInto(out, off)
                off += b.numFrames
            }
            return out
        }

        val renderBefore = flattenBuffer(render)
        val captureBefore = flattenBuffer(capture)

        // Split into frequency bands before feeding to AEC (matches Rust test).
        if (render.numBands > 1) {
            render.splitIntoFrequencyBands()
            capture.splitIntoFrequencyBands()
        }

        // analyzeRender must not modify the render buffer.
        aec3.analyzeRender(render)
        val renderAfter = flattenBuffer(render)
        assertTrue(
            renderBefore.contentEquals(renderAfter),
            "render buffer must remain unmodified by analyzeRender"
        )

        // processCapture must modify the capture buffer.
        aec3.analyzeCapture(capture)
        aec3.processCapture(capture, false)
        val captureAfter = flattenBuffer(capture)
        assertNotEquals(
            captureBefore.toList(),
            captureAfter.toList(),
            "capture buffer should be modified by AEC"
        )
    }
}
