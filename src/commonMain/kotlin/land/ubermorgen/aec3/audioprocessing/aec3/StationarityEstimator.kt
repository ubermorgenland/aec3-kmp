package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.NUM_BLOCKS_PER_SECOND

/**
 * Estimates render stationarity per frequency bin.
 * Port of `stationarity_estimator.rs`.
 */
internal class StationarityEstimator {
    private companion object {
        const val WINDOW_LENGTH = 13
        const val MIN_NOISE_POWER = 10f
        val HANGOVER_BLOCKS: Int = NUM_BLOCKS_PER_SECOND / 20
        const val BLOCKS_AVERAGE_INIT_PHASE = 20
        const val BLOCKS_INITIAL_PHASE = 2 * NUM_BLOCKS_PER_SECOND
    }

    private val noise = NoiseSpectrum()
    private val hangovers = IntArray(FFT_LENGTH_BY_2_PLUS_1)
    private val stationarityFlags = BooleanArray(FFT_LENGTH_BY_2_PLUS_1)

    init { reset() }

    fun reset() {
        noise.reset(); hangovers.fill(0); stationarityFlags.fill(false)
    }

    fun updateNoiseEstimator(spectrum: Array<FloatArray>) {
        if (spectrum.isEmpty()) return
        noise.update(spectrum)
    }

    fun updateStationarityFlags(
        spectrumBuffer: SpectrumBuffer,
        averageReverb: FloatArray,
        idxCurrent: Int,
        numLookahead: Int,
    ) {
        val indexes = IntArray(WINDOW_LENGTH)
        val numLookaheadBounded = numLookahead.coerceIn(0, WINDOW_LENGTH - 1)
        var idx = idxCurrent
        if (numLookaheadBounded < WINDOW_LENGTH - 1) {
            val numLookback = (WINDOW_LENGTH - 1) - numLookaheadBounded
            idx = spectrumBuffer.offsetIndex(idxCurrent, numLookback)
        }
        indexes[0] = idx
        for (k in 1 until WINDOW_LENGTH) indexes[k] = spectrumBuffer.decIndex(indexes[k - 1])

        for (band in 0 until FFT_LENGTH_BY_2_PLUS_1) {
            stationarityFlags[band] = estimateBandStationarity(spectrumBuffer, averageReverb, indexes, band)
        }
        updateHangover()
        smoothStationaryPerFreq()
    }

    fun isBandStationary(band: Int): Boolean = stationarityFlags[band] && hangovers[band] == 0

    fun isBlockStationary(): Boolean {
        var stationaryBins = 0
        for (band in 0 until FFT_LENGTH_BY_2_PLUS_1) if (isBandStationary(band)) stationaryBins++
        return stationaryBins.toFloat() / FFT_LENGTH_BY_2_PLUS_1 > 0.75f
    }

    private fun estimateBandStationarity(
        spectrumBuffer: SpectrumBuffer,
        averageReverb: FloatArray,
        indexes: IntArray,
        band: Int,
    ): Boolean {
        val numRenderChannels = spectrumBuffer.buffer[0].size
        val invChannels = 1f / numRenderChannels
        var accumulatedPower = 0f
        for (idx in indexes) for (ch in 0 until numRenderChannels) {
            accumulatedPower += spectrumBuffer.buffer[idx][ch][band] * invChannels
        }
        accumulatedPower += averageReverb[band]
        val noisePow = WINDOW_LENGTH * noise.power(band)
        return accumulatedPower < 10f * noisePow
    }

    private fun updateHangover() {
        val allStationary = stationarityFlags.all { it }
        for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
            if (!stationarityFlags[k]) {
                hangovers[k] = HANGOVER_BLOCKS
            } else if (allStationary) {
                hangovers[k] = (hangovers[k] - 1).coerceAtLeast(0)
            }
        }
    }

    private fun smoothStationaryPerFreq() {
        if (FFT_LENGTH_BY_2_PLUS_1 <= 2) return
        val smoothed = BooleanArray(FFT_LENGTH_BY_2_PLUS_1)
        for (k in 1 until FFT_LENGTH_BY_2_PLUS_1 - 1) {
            smoothed[k] = stationarityFlags[k - 1] && stationarityFlags[k] && stationarityFlags[k + 1]
        }
        smoothed[0] = smoothed[1]
        smoothed[FFT_LENGTH_BY_2_PLUS_1 - 1] = smoothed[FFT_LENGTH_BY_2_PLUS_1 - 2]
        smoothed.copyInto(stationarityFlags)
    }

    private inner class NoiseSpectrum {
        val noiseSpectrum = FloatArray(FFT_LENGTH_BY_2_PLUS_1)
        var blockCounter = 0

        fun reset() { blockCounter = 0; noiseSpectrum.fill(MIN_NOISE_POWER) }
        fun power(band: Int): Float = noiseSpectrum[band]

        fun update(spectrum: Array<FloatArray>) {
            val numChannels = spectrum.size
            val avg = if (numChannels == 1) spectrum[0] else FloatArray(FFT_LENGTH_BY_2_PLUS_1).also { a ->
                for (ch in 0 until numChannels) for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) a[k] += spectrum[ch][k]
                val inv = 1f / numChannels; for (k in a.indices) a[k] *= inv
            }
            blockCounter++
            val alpha = getAlpha()
            for (k in 0 until FFT_LENGTH_BY_2_PLUS_1) {
                noiseSpectrum[k] = if (blockCounter <= BLOCKS_AVERAGE_INIT_PHASE)
                    noiseSpectrum[k] + avg[k] / BLOCKS_AVERAGE_INIT_PHASE
                else updateBandBySmoothing(avg[k], noiseSpectrum[k], alpha)
            }
        }

        private fun getAlpha(): Float {
            val alpha = 0.004f; val alphaInit = 0.04f
            val tilt = (alphaInit - alpha) / BLOCKS_INITIAL_PHASE
            return if (blockCounter > BLOCKS_INITIAL_PHASE + BLOCKS_AVERAGE_INIT_PHASE) alpha
            else alphaInit - tilt * (blockCounter - BLOCKS_AVERAGE_INIT_PHASE)
        }

        private fun updateBandBySmoothing(powerBand: Float, noiseBand: Float, alpha: Float): Float {
            var noise = noiseBand
            if (noise < powerBand) {
                if (powerBand > 0f) {
                    var alphaInc = alpha * (noise / powerBand)
                    if (blockCounter > BLOCKS_INITIAL_PHASE && 10f * noise < powerBand) alphaInc *= 0.1f
                    noise += alphaInc * (powerBand - noise)
                }
            } else {
                noise += alpha * (powerBand - noise)
                if (noise < MIN_NOISE_POWER) noise = MIN_NOISE_POWER
            }
            return noise
        }
    }
}
