package land.ubermorgen.aec3.audioprocessing.aec3

internal typealias ClockDriftLevel = ClockDriftDetector.Level

/** Detects monotonic drift in the estimated render/capture delay. Port of `clockdrift_detector.rs`. */
internal class ClockDriftDetector {
    enum class Level { None, Probable, Verified }

    private val delayHistory = IntArray(3)
    private var level_ = Level.None
    private var stabilityCounter = 0

    fun level(): Level = level_

    fun update(delayEstimate: Int) {
        if (delayEstimate == delayHistory[0]) {
            stabilityCounter++
            if (stabilityCounter > 7500) level_ = Level.None
            return
        }
        stabilityCounter = 0
        val d1 = delayHistory[0] - delayEstimate
        val d2 = delayHistory[1] - delayEstimate
        val d3 = delayHistory[2] - delayEstimate

        val probableUp = (d1 == -1 && d2 == -2) || (d1 == -2 && d2 == -1)
        val driftUp = probableUp && d3 == -3
        val probableDown = (d1 == 1 && d2 == 2) || (d1 == 2 && d2 == 1)
        val driftDown = probableDown && d3 == 3

        if (driftUp || driftDown) {
            level_ = Level.Verified
        } else if ((probableUp || probableDown) && level_ == Level.None) {
            level_ = Level.Probable
        }

        delayHistory[2] = delayHistory[1]
        delayHistory[1] = delayHistory[0]
        delayHistory[0] = delayEstimate
    }
}
