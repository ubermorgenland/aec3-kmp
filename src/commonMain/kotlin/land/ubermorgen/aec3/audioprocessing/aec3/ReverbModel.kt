package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/** Simple exponential reverberation model. Port of `reverb_model.rs`. */
internal class ReverbModel {
    private val reverb_ = FloatArray(FFT_LENGTH_BY_2_PLUS_1)

    fun reset() = reverb_.fill(0f)

    fun reverb(): FloatArray = reverb_

    fun updateReverbNoFreqShaping(
        powerSpectrum: FloatArray,
        powerSpectrumScaling: Float,
        reverbDecay: Float,
    ) {
        if (reverbDecay <= 0f) return
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1)
            reverb_[k] = (reverb_[k] + powerSpectrum[k] * powerSpectrumScaling) * reverbDecay
    }

    fun updateReverb(
        powerSpectrum: FloatArray,
        powerSpectrumScaling: FloatArray,
        reverbDecay: Float,
    ) {
        if (reverbDecay <= 0f) return
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1)
            reverb_[k] = (reverb_[k] + powerSpectrum[k] * powerSpectrumScaling[k]) * reverbDecay
    }
}
