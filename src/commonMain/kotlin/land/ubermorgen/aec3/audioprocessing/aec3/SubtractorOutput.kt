package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import land.ubermorgen.aec3.audioprocessing.aec3.fft.FftData
import kotlin.math.abs

class SubtractorOutput {
    val sMain = FloatArray(BLOCK_SIZE)
    val sShadow = FloatArray(BLOCK_SIZE)
    val eMain = FloatArray(BLOCK_SIZE)
    val eShadow = FloatArray(BLOCK_SIZE)
    val eMainFft = FftData()
    val e2MainSpectrum = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
    val e2ShadowSpectrum = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
    var s2Main = 0f
    var s2Shadow = 0f
    var e2Main = 0f
    var e2Shadow = 0f
    var y2 = 0f
    var sMainMaxAbs = 0f
    var sShadowMaxAbs = 0f

    fun reset() {
        sMain.fill(0f); sShadow.fill(0f)
        eMain.fill(0f); eShadow.fill(0f)
        eMainFft.clear()
        e2MainSpectrum.fill(0f); e2ShadowSpectrum.fill(0f)
        s2Main = 0f; s2Shadow = 0f
        e2Main = 0f; e2Shadow = 0f
        y2 = 0f; sMainMaxAbs = 0f; sShadowMaxAbs = 0f
    }

    fun computeMetrics(y: FloatArray) {
        y2 = y.fold(0f) { acc, v -> acc + v * v }
        e2Main = eMain.fold(0f) { acc, v -> acc + v * v }
        e2Shadow = eShadow.fold(0f) { acc, v -> acc + v * v }
        s2Main = sMain.fold(0f) { acc, v -> acc + v * v }
        s2Shadow = sShadow.fold(0f) { acc, v -> acc + v * v }
        sMainMaxAbs = sMain.fold(0f) { acc, v -> maxOf(acc, abs(v)) }
        sShadowMaxAbs = sShadow.fold(0f) { acc, v -> maxOf(acc, abs(v)) }
    }
}
