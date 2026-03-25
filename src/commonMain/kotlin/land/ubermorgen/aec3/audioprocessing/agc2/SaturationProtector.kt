package land.ubermorgen.aec3.audioprocessing.agc2

import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.FRAME_DURATION_MS
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.MIN_LEVEL_DBFS
import land.ubermorgen.aec3.audioprocessing.agc2.Agc2Common.VAD_CONFIDENCE_THRESHOLD

/**
 * Saturation protector for AGC2.
 * Port of `agc2/saturation_protector.rs`.
 */
internal interface SaturationProtector {
    /** Returns the recommended headroom in dB. */
    fun headroomDb(): Float

    /** Analyzes one frame. */
    fun analyze(speechProbability: Float, peakDbfs: Float, speechLevelDbfs: Float)

    /** Resets internal state. */
    fun reset()
}

private const val PEAK_ENVELOPER_SUPER_FRAME_LENGTH_MS = 400
private const val MIN_MARGIN_DB = 12.0f
private const val MAX_MARGIN_DB = 25.0f
private const val ATTACK = 0.998_849_369_936_505_2f
private const val DECAY = 0.999_769_767_998_156_5f

private class SatPrState(initialHeadroomDb: Float) {
    var headroomDb: Float = initialHeadroomDb
    val peakDelayBuffer: SaturationProtectorBuffer = SaturationProtectorBuffer()
    var maxPeaksDbfs: Float = MIN_LEVEL_DBFS
    var timeSincePushMs: Int = 0

    fun copyFrom(other: SatPrState) {
        headroomDb = other.headroomDb
        SaturationProtectorBuffer.copyState(other.peakDelayBuffer, peakDelayBuffer)
        maxPeaksDbfs = other.maxPeaksDbfs
        timeSincePushMs = other.timeSincePushMs
    }
}

private fun resetState(initialHeadroomDb: Float, state: SatPrState) {
    state.headroomDb = initialHeadroomDb
    state.peakDelayBuffer.reset()
    state.maxPeaksDbfs = MIN_LEVEL_DBFS
    state.timeSincePushMs = 0
}

private fun updateState(peakDbfs: Float, speechLevelDbfs: Float, state: SatPrState) {
    if (peakDbfs > state.maxPeaksDbfs) state.maxPeaksDbfs = peakDbfs
    state.timeSincePushMs += FRAME_DURATION_MS
    if (state.timeSincePushMs > PEAK_ENVELOPER_SUPER_FRAME_LENGTH_MS) {
        state.peakDelayBuffer.pushBack(state.maxPeaksDbfs)
        state.maxPeaksDbfs = MIN_LEVEL_DBFS
        state.timeSincePushMs = 0
    }

    val delayedPeakDbfs = state.peakDelayBuffer.front() ?: state.maxPeaksDbfs
    val differenceDb = delayedPeakDbfs - speechLevelDbfs
    state.headroomDb = if (differenceDb > state.headroomDb) {
        state.headroomDb * ATTACK + differenceDb * (1.0f - ATTACK)
    } else {
        state.headroomDb * DECAY + differenceDb * (1.0f - DECAY)
    }
    state.headroomDb = state.headroomDb.coerceIn(MIN_MARGIN_DB, MAX_MARGIN_DB)
}

internal class SaturationProtectorImpl(
    private val initialHeadroomDb: Float,
    private val adjacentSpeechFramesThreshold: Int,
) : SaturationProtector {

    private var numAdjacentSpeechFrames: Int = 0
    private var _headroomDb: Float = initialHeadroomDb
    private val preliminaryState = SatPrState(initialHeadroomDb)
    private val reliableState = SatPrState(initialHeadroomDb)

    init {
        reset()
    }

    override fun headroomDb(): Float = _headroomDb

    override fun analyze(speechProbability: Float, peakDbfs: Float, speechLevelDbfs: Float) {
        if (speechProbability < VAD_CONFIDENCE_THRESHOLD) {
            if (adjacentSpeechFramesThreshold > 1) {
                if (numAdjacentSpeechFrames >= adjacentSpeechFramesThreshold) {
                    // First non-speech after long enough speech sequence — confirm preliminary.
                    reliableState.copyFrom(preliminaryState)
                } else if (numAdjacentSpeechFrames > 0) {
                    // First non-speech after too-short sequence — revert preliminary.
                    preliminaryState.copyFrom(reliableState)
                }
            }
            numAdjacentSpeechFrames = 0
        } else {
            numAdjacentSpeechFrames++
            updateState(peakDbfs, speechLevelDbfs, preliminaryState)
            if (numAdjacentSpeechFrames >= adjacentSpeechFramesThreshold) {
                _headroomDb = preliminaryState.headroomDb
            }
        }
    }

    override fun reset() {
        numAdjacentSpeechFrames = 0
        _headroomDb = initialHeadroomDb
        resetState(initialHeadroomDb, preliminaryState)
        resetState(initialHeadroomDb, reliableState)
    }
}

internal fun createSaturationProtector(
    initialHeadroomDb: Float,
    adjacentSpeechFramesThreshold: Int,
): SaturationProtector = SaturationProtectorImpl(initialHeadroomDb, adjacentSpeechFramesThreshold)
