package land.ubermorgen.aec3.audioprocessing.agc2

import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.MIN_LEVEL_DBFS
import kotlin.math.log10

/**
 * Noise level estimator interface and noise floor estimator implementation.
 * Port of `agc2/noise_level_estimator.rs`.
 */
internal interface NoiseLevelEstimator {
    /** Analyzes a 10ms deinterleaved frame and returns the noise level in dBFS. */
    fun analyze(frame: Array<FloatArray>): Float
}

internal fun createNoiseFloorEstimator(): NoiseLevelEstimator = NoiseFloorEstimator()

private const val FRAMES_PER_SECOND = 100

private fun frameEnergy(audio: Array<FloatArray>): Float {
    var energy = 0.0f
    for (ch in audio) {
        var channelEnergy = 0.0f
        for (s in ch) channelEnergy += s * s
        if (channelEnergy > energy) energy = channelEnergy
    }
    return energy
}

private fun energyToDbfs(signalEnergy: Float, numSamples: Int): Float {
    check(signalEnergy >= 0.0f)
    val rmsSquare = signalEnergy / numSamples.toFloat()
    if (rmsSquare <= 1.0f) return MIN_LEVEL_DBFS
    return 10.0f * log10(rmsSquare) + MIN_LEVEL_DBFS
}

// Instant decay, slow attack.
private fun smoothNoiseFloorEstimate(currentEstimate: Float, newEstimate: Float): Float {
    val attack = 0.5f
    return if (currentEstimate < newEstimate) {
        attack * newEstimate + (1.0f - attack) * currentEstimate
    } else {
        newEstimate
    }
}

internal class NoiseFloorEstimator : NoiseLevelEstimator {

    companion object {
        // Update noise floor every 5 seconds.
        const val UPDATE_PERIOD_NUM_FRAMES: Int = 500
    }

    private var sampleRateHz: Int = 0
    private var minNoiseEnergy: Float = 0.0f
    private var firstPeriod: Boolean = true
    private var preliminaryNoiseEnergySet: Boolean = false
    private var preliminaryNoiseEnergy: Float = 0.0f
    private var noiseEnergy: Float = 0.0f
    private var counter: Int = UPDATE_PERIOD_NUM_FRAMES

    init {
        // Initially assume 48kHz.
        initialize(48_000)
    }

    private fun initialize(sampleRateHz: Int) {
        this.sampleRateHz = sampleRateHz
        firstPeriod = true
        preliminaryNoiseEnergySet = false
        // Initialize minimum noise energy to -84 dBFS.
        minNoiseEnergy = sampleRateHz.toFloat() * 2.0f * 2.0f / FRAMES_PER_SECOND.toFloat()
        preliminaryNoiseEnergy = minNoiseEnergy
        noiseEnergy = minNoiseEnergy
        counter = UPDATE_PERIOD_NUM_FRAMES
    }

    override fun analyze(frame: Array<FloatArray>): Float {
        require(frame.isNotEmpty())
        val samplesPerChannel = frame[0].size
        require(samplesPerChannel > 0)
        for (ch in frame) require(ch.size == samplesPerChannel)

        // Detect sample-rate changes.
        val detectedRate = samplesPerChannel * FRAMES_PER_SECOND
        if (detectedRate != sampleRateHz) initialize(detectedRate)

        val energy = frameEnergy(frame)
        if (energy <= minNoiseEnergy) {
            return energyToDbfs(noiseEnergy, samplesPerChannel)
        }

        if (preliminaryNoiseEnergySet) {
            if (energy < preliminaryNoiseEnergy) preliminaryNoiseEnergy = energy
        } else {
            preliminaryNoiseEnergy = energy
            preliminaryNoiseEnergySet = true
        }

        if (counter == 0) {
            firstPeriod = false
            noiseEnergy = smoothNoiseFloorEstimate(noiseEnergy, preliminaryNoiseEnergy)
            counter = UPDATE_PERIOD_NUM_FRAMES
            preliminaryNoiseEnergySet = false
        } else if (firstPeriod) {
            noiseEnergy = preliminaryNoiseEnergy
            counter--
        } else {
            if (preliminaryNoiseEnergy < noiseEnergy) noiseEnergy = preliminaryNoiseEnergy
            counter--
        }

        return energyToDbfs(noiseEnergy, samplesPerChannel)
    }
}
