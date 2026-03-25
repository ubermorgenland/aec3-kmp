package land.ubermorgen.aec3.audioprocessing.aec3

import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.BLOCK_SIZE
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.FFT_LENGTH_BY_2_PLUS_1
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.METRICS_COLLECTION_BLOCKS
import kotlin.math.log10

/** Minimal view over AecState required by EchoRemoverMetrics. Port of `EchoRemoverMetricsAecState` trait. */
internal interface EchoRemoverMetricsAecState {
    fun erl(): FloatArray
    fun erlTimeDomain(): Float
    /** Returns first-channel ERLE. */
    fun erleFirstChannel(): FloatArray
    fun fullbandErleLog2(): Float
    fun activeRender(): Boolean
    fun saturatedCapture(): Boolean
    fun usableLinearEstimate(): Boolean
    fun minDirectPathFilterDelay(): Int
}

data class DbMetric(var sumValue: Float = 0f, var floorValue: Float = 0f, var ceilValue: Float = 0f) {
    fun update(value: Float) {
        sumValue += value
        floorValue = minOf(floorValue, value)
        ceilValue = maxOf(ceilValue, value)
    }
    fun updateInstant(value: Float) {
        sumValue = value
        floorValue = minOf(floorValue, value)
        ceilValue = maxOf(ceilValue, value)
    }
}

data class BandMetricReport(val average: Int = 0, val max: Int = 0, val min: Int = 0)
data class TimeDomainMetricReport(val value: Int = 0, val max: Int = 0, val min: Int = 0)

class EchoRemoverMetricsReport {
    val erleBands = Array(NUM_BANDS) { BandMetricReport() }
    val erlBands = Array(NUM_BANDS) { BandMetricReport() }
    val comfortNoiseBands = Array(NUM_BANDS) { BandMetricReport() }
    val suppressorGainBands = Array(NUM_BANDS) { BandMetricReport() }
    var usableLinearEstimate: Boolean? = null
    var activeRender: Boolean? = null
    var filterDelay: Int? = null
    var captureSaturation: Boolean? = null
    var erlTimeDomain = TimeDomainMetricReport()
    var erleTimeDomain = TimeDomainMetricReport()
}

private const val NUM_BANDS = 2
internal const val BAND_WIDTH = FFT_LENGTH_BY_2_PLUS_1 / NUM_BANDS

/** Accumulates and reports AEC3 echo removal metrics. Port of `echo_remover_metrics.rs`. */
internal class EchoRemoverMetrics {
    private companion object {
        val ONE_BY_METRICS_COLLECTION_BLOCKS = 1f / METRICS_COLLECTION_BLOCKS
        val COMFORT_NOISE_SCALING = 1f / (BLOCK_SIZE * BLOCK_SIZE).toFloat()
    }

    private var blockCounter = 0
    private val erl = Array(NUM_BANDS) { DbMetric() }
    private var erlTimeDomainMetric = DbMetric()
    private val erle = Array(NUM_BANDS) { DbMetric() }
    private var erleTimeDomainMetric = DbMetric()
    private val comfortNoise = Array(NUM_BANDS) { DbMetric() }
    private val suppressorGain = Array(NUM_BANDS) { DbMetric() }
    private var activeRenderCount = 0
    private var saturatedCapture_ = false
    private var metricsReported_ = false
    val report = EchoRemoverMetricsReport()

    init { resetMetrics() }

    fun metricsReported(): Boolean = metricsReported_

    fun update(
        aecState: EchoRemoverMetricsAecState,
        comfortNoiseSpectrum: FloatArray,
        suppressorGainSpectrum: FloatArray,
    ) {
        metricsReported_ = false
        blockCounter++

        if (blockCounter <= METRICS_COLLECTION_BLOCKS) {
            updateDbMetric(aecState.erl(), erl)
            erlTimeDomainMetric.updateInstant(aecState.erlTimeDomain())
            updateDbMetric(aecState.erleFirstChannel(), erle)
            erleTimeDomainMetric.updateInstant(aecState.fullbandErleLog2())
            updateDbMetric(comfortNoiseSpectrum, comfortNoise)
            updateDbMetric(suppressorGainSpectrum, suppressorGain)
            if (aecState.activeRender()) activeRenderCount++
            if (aecState.saturatedCapture()) saturatedCapture_ = true
            return
        }

        val mcbBy2 = METRICS_COLLECTION_BLOCKS / 2
        when (blockCounter) {
            METRICS_COLLECTION_BLOCKS + 1  -> report.erleBands[0] = reportErleBand(0)
            METRICS_COLLECTION_BLOCKS + 2  -> report.erleBands[1] = reportErleBand(1)
            METRICS_COLLECTION_BLOCKS + 3  -> report.erlBands[0]  = reportErlBand(0)
            METRICS_COLLECTION_BLOCKS + 4  -> report.erlBands[1]  = reportErlBand(1)
            METRICS_COLLECTION_BLOCKS + 5  -> report.comfortNoiseBands[0] = reportComfortNoiseBand(0, ONE_BY_METRICS_COLLECTION_BLOCKS)
            METRICS_COLLECTION_BLOCKS + 6  -> report.comfortNoiseBands[1] = reportComfortNoiseBand(1, ONE_BY_METRICS_COLLECTION_BLOCKS)
            METRICS_COLLECTION_BLOCKS + 7  -> report.suppressorGainBands[0] = reportSuppressorGainBand(0)
            METRICS_COLLECTION_BLOCKS + 8  -> report.suppressorGainBands[1] = reportSuppressorGainBand(1)
            METRICS_COLLECTION_BLOCKS + 9  -> {
                report.usableLinearEstimate = aecState.usableLinearEstimate()
                report.activeRender = activeRenderCount > mcbBy2
                report.filterDelay = aecState.minDirectPathFilterDelay()
                report.captureSaturation = saturatedCapture_
            }
            METRICS_COLLECTION_BLOCKS + 10 -> report.erlTimeDomain = reportErlTimeDomain()
            METRICS_COLLECTION_BLOCKS + 11 -> {
                report.erleTimeDomain = reportErleTimeDomain()
                metricsReported_ = true
                blockCounter = 0
                resetMetrics()
            }
        }
    }

    private fun resetMetrics() {
        erl[0] = DbMetric(0f, 10_000f, 0f);     erl[1] = DbMetric(0f, 10_000f, 0f)
        erlTimeDomainMetric = DbMetric(0f, 10_000f, 0f)
        erle[0] = DbMetric(0f, 0f, 1_000f);     erle[1] = DbMetric(0f, 0f, 1_000f)
        erleTimeDomainMetric = DbMetric(0f, 0f, 1_000f)
        comfortNoise[0] = DbMetric(0f, 100_000_000f, 0f); comfortNoise[1] = DbMetric(0f, 100_000_000f, 0f)
        suppressorGain[0] = DbMetric(0f, 1f, 0f); suppressorGain[1] = DbMetric(0f, 1f, 0f)
        activeRenderCount = 0; saturatedCapture_ = false
    }

    private fun reportErleBand(band: Int) = BandMetricReport(
        average = transformDbMetricForReporting(true,  0f, 19f,  0f, ONE_BY_METRICS_COLLECTION_BLOCKS, erle[band].sumValue),
        max     = transformDbMetricForReporting(true,  0f, 19f,  0f, 1f, erle[band].ceilValue),
        min     = transformDbMetricForReporting(true,  0f, 19f,  0f, 1f, erle[band].floorValue),
    )

    private fun reportErlBand(band: Int) = BandMetricReport(
        average = transformDbMetricForReporting(true,  0f, 59f, 30f, ONE_BY_METRICS_COLLECTION_BLOCKS, erl[band].sumValue),
        max     = transformDbMetricForReporting(true,  0f, 59f, 30f, 1f, erl[band].ceilValue),
        min     = transformDbMetricForReporting(true,  0f, 59f, 30f, 1f, erl[band].floorValue),
    )

    private fun reportComfortNoiseBand(band: Int, avgScaling: Float) = BandMetricReport(
        average = transformDbMetricForReporting(true, 0f, 89f, -90.3f, COMFORT_NOISE_SCALING * avgScaling, comfortNoise[band].sumValue),
        max     = transformDbMetricForReporting(true, 0f, 89f, -90.3f, COMFORT_NOISE_SCALING, comfortNoise[band].ceilValue),
        min     = transformDbMetricForReporting(true, 0f, 89f, -90.3f, COMFORT_NOISE_SCALING, comfortNoise[band].floorValue),
    )

    private fun reportSuppressorGainBand(band: Int) = BandMetricReport(
        average = transformDbMetricForReporting(true, 0f, 59f, 0f, ONE_BY_METRICS_COLLECTION_BLOCKS, suppressorGain[band].sumValue),
        max     = transformDbMetricForReporting(true, 0f, 59f, 0f, 1f, suppressorGain[band].ceilValue),
        min     = transformDbMetricForReporting(true, 0f, 59f, 0f, 1f, suppressorGain[band].floorValue),
    )

    private fun reportErlTimeDomain() = TimeDomainMetricReport(
        value = transformDbMetricForReporting(true, 0f, 59f, 30f, 1f, erlTimeDomainMetric.sumValue),
        max   = transformDbMetricForReporting(true, 0f, 59f, 30f, 1f, erlTimeDomainMetric.ceilValue),
        min   = transformDbMetricForReporting(true, 0f, 59f, 30f, 1f, erlTimeDomainMetric.floorValue),
    )

    private fun reportErleTimeDomain() = TimeDomainMetricReport(
        value = transformDbMetricForReporting(false, 0f, 19f, 0f, 1f, erleTimeDomainMetric.sumValue),
        max   = transformDbMetricForReporting(false, 0f, 19f, 0f, 1f, erleTimeDomainMetric.ceilValue),
        min   = transformDbMetricForReporting(false, 0f, 19f, 0f, 1f, erleTimeDomainMetric.floorValue),
    )
}

internal fun updateDbMetric(value: FloatArray, statistic: Array<DbMetric>) {
    for (band in statistic.indices) {
        val start = BAND_WIDTH * band
        val end = start + BAND_WIDTH
        var sum = 0f
        for (k in start until end) sum += value[k]
        statistic[band].update(sum / BAND_WIDTH)
    }
}

internal fun transformDbMetricForReporting(
    negate: Boolean,
    minValue: Float,
    maxValue: Float,
    offset: Float,
    scaling: Float,
    value: Float,
): Int {
    var newValue = 10f * log10(value * scaling + 1e-10f) + offset
    if (negate) newValue = -newValue
    return newValue.coerceIn(minValue, maxValue).toInt()
}
