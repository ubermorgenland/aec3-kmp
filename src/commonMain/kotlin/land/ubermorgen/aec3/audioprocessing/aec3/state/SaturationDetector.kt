package land.ubermorgen.aec3.audioprocessing.aec3.state

import land.ubermorgen.aec3.audioprocessing.aec3.SubtractorOutput
import kotlin.math.abs

/** Detects echo saturation. Port of `aec_state/saturation_detector.rs`. */
internal class SaturationDetector {
    private var saturatedEcho_ = false

    fun update(
        x: Array<FloatArray>,   // aligned render block [channel][sample]
        saturatedCapture: Boolean,
        usableLinearEstimate: Boolean,
        subtractorOutput: Array<SubtractorOutput>,
        echoPathGain: Float,
    ) {
        saturatedEcho_ = false
        if (!saturatedCapture) return

        if (usableLinearEstimate) {
            for (output in subtractorOutput) {
                if (output.sMainMaxAbs > 20_000f || output.sShadowMaxAbs > 20_000f) {
                    saturatedEcho_ = true
                    break
                }
            }
        } else {
            var maxSample = 0f
            for (channel in x) for (sample in channel) {
                val a = abs(sample)
                if (a > maxSample) maxSample = a
            }
            if (maxSample * echoPathGain * 10f > 32_000f) saturatedEcho_ = true
        }
    }

    fun saturatedEcho(): Boolean = saturatedEcho_
}
