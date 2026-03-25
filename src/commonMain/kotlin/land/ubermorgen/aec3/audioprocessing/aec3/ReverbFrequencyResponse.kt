package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1

/** Port of `reverb_frequency_response.rs`. */
internal class ReverbFrequencyResponse {
    private var averageDecay = 0f
    private val tailResponse = FloatArray(FFT_LENGTH_BY_2_PLUS_1)

    fun frequencyResponse(): FloatArray = tailResponse

    fun update(
        frequencyResponse: Array<FloatArray>,
        filterDelayBlocks: Int,
        linearFilterQuality: Float?,
        stationaryBlock: Boolean,
    ) {
        if (stationaryBlock) return
        val quality = linearFilterQuality ?: return
        if (frequencyResponse.isEmpty()) return
        if (filterDelayBlocks < 0) return
        val delay = filterDelayBlocks
        if (delay >= frequencyResponse.size) return
        updateInternal(frequencyResponse, delay, quality)
    }

    private fun updateInternal(
        frequencyResponse: Array<FloatArray>,
        filterDelayBlocks: Int,
        linearFilterQuality: Float,
    ) {
        val freqRespTail = frequencyResponse[frequencyResponse.size - 1]
        val freqRespDirect = frequencyResponse[filterDelayBlocks]
        val decay = averageDecayWithinFilter(freqRespDirect, freqRespTail)
        val smoothing = 0.2f * linearFilterQuality
        averageDecay += smoothing * (decay - averageDecay)
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1)
            tailResponse[k] = freqRespDirect[k] * averageDecay
        if (FFT_LENGTH_BY_2_PLUS_1 > 2) {
            for (k in 1 until FFT_LENGTH_BY_2_PLUS_1 - 1) {
                val avg = 0.5f * (tailResponse[k - 1] + tailResponse[k + 1])
                if (avg > tailResponse[k]) tailResponse[k] = avg
            }
        }
    }

    private fun averageDecayWithinFilter(
        freqRespDirect: FloatArray,
        freqRespTail: FloatArray,
    ): Float {
        val skipBins = 1
        var directEnergy = 0f
        for (k in skipBins until FFT_LENGTH_BY_2_PLUS_1) directEnergy += freqRespDirect[k]
        if (directEnergy == 0f) return 0f
        var tailEnergy = 0f
        for (k in skipBins until FFT_LENGTH_BY_2_PLUS_1) tailEnergy += freqRespTail[k]
        return tailEnergy / directEnergy
    }
}
