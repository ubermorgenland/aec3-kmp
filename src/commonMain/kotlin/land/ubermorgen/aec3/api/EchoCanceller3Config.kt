package land.ubermorgen.aec3.api

/**
 * Full configuration for the EchoCanceller3 pipeline.
 * Direct port of `api/config.rs` (793 lines).
 *
 * All nested classes use Kotlin data classes; default values mirror the Rust
 * `Default` implementations exactly.
 */
data class EchoCanceller3Config(
    val buffering: Buffering = Buffering(),
    val delay: Delay = Delay(),
    val filter: Filter = Filter(),
    val erle: Erle = Erle(),
    val epStrength: EpStrength = EpStrength(),
    val echoAudibility: EchoAudibility = EchoAudibility(),
    val renderLevels: RenderLevels = RenderLevels(),
    val echoRemovalControl: EchoRemovalControl = EchoRemovalControl(),
    val transparentMode: TransparentModeConfig = TransparentModeConfig(),
    val echoModel: EchoModel = EchoModel(),
    val suppressor: Suppressor = Suppressor(),
) {
    /**
     * Validates and clamps all fields to the same ranges as the C++ reference
     * implementation. Returns true iff no field required adjustment.
     *
     * Port of `EchoCanceller3Config::validate()` in config.rs.
     */
    fun validate(): Pair<EchoCanceller3Config, Boolean> {
        var ok = true
        var c = this

        // --- delay ---
        val dsf = c.delay.downSamplingFactor
        if (dsf != 4 && dsf != 8) {
            c = c.copy(delay = c.delay.copy(downSamplingFactor = 4)); ok = false
        }
        var d = c.delay
        var all = true
        all = limitInt(d.defaultDelay, 0, 5000).let { (v, u) -> d = d.copy(defaultDelay = v); all && u }
        all = limitInt(d.numFilters, 0, 5000).let { (v, u) -> d = d.copy(numFilters = v); all && u }
        all = limitInt(d.delayHeadroomSamples, 0, 5000).let { (v, u) -> d = d.copy(delayHeadroomSamples = v); all && u }
        all = limitInt(d.hysteresisLimitBlocks, 0, 5000).let { (v, u) -> d = d.copy(hysteresisLimitBlocks = v); all && u }
        all = limitInt(d.fixedCaptureDelaySamples, 0, 5000).let { (v, u) -> d = d.copy(fixedCaptureDelaySamples = v); all && u }
        all = limitF32(d.delayEstimateSmoothing, 0f, 1f).let { (v, u) -> d = d.copy(delayEstimateSmoothing = v); all && u }
        all = limitF32(d.delayCandidateDetectionThreshold, 0f, 1f).let { (v, u) -> d = d.copy(delayCandidateDetectionThreshold = v); all && u }
        all = limitI32(d.delaySelectionThresholds.initial, 1, 250).let { (v, u) ->
            d = d.copy(delaySelectionThresholds = d.delaySelectionThresholds.copy(initial = v)); all && u
        }
        all = limitI32(d.delaySelectionThresholds.converged, 1, 250).let { (v, u) ->
            d = d.copy(delaySelectionThresholds = d.delaySelectionThresholds.copy(converged = v)); all && u
        }
        ok = ok && all; c = c.copy(delay = d)

        // --- filter ---
        var f = c.filter; all = true
        var main = f.main
        all = floorLimitInt(main.lengthBlocks, 1).let { (v, u) -> main = main.copy(lengthBlocks = v); all && u }
        all = limitF32(main.leakageConverged, 0f, 1000f).let { (v, u) -> main = main.copy(leakageConverged = v); all && u }
        all = limitF32(main.leakageDiverged, 0f, 1000f).let { (v, u) -> main = main.copy(leakageDiverged = v); all && u }
        all = limitF32(main.errorFloor, 0f, 1000f).let { (v, u) -> main = main.copy(errorFloor = v); all && u }
        all = limitF32(main.errorCeil, 0f, 100_000_000f).let { (v, u) -> main = main.copy(errorCeil = v); all && u }
        all = limitF32(main.noiseGate, 0f, 100_000_000f).let { (v, u) -> main = main.copy(noiseGate = v); all && u }
        f = f.copy(main = main)

        var mainInit = f.mainInitial
        all = floorLimitInt(mainInit.lengthBlocks, 1).let { (v, u) -> mainInit = mainInit.copy(lengthBlocks = v); all && u }
        all = limitF32(mainInit.leakageConverged, 0f, 1000f).let { (v, u) -> mainInit = mainInit.copy(leakageConverged = v); all && u }
        all = limitF32(mainInit.leakageDiverged, 0f, 1000f).let { (v, u) -> mainInit = mainInit.copy(leakageDiverged = v); all && u }
        all = limitF32(mainInit.errorFloor, 0f, 1000f).let { (v, u) -> mainInit = mainInit.copy(errorFloor = v); all && u }
        all = limitF32(mainInit.errorCeil, 0f, 100_000_000f).let { (v, u) -> mainInit = mainInit.copy(errorCeil = v); all && u }
        all = limitF32(mainInit.noiseGate, 0f, 100_000_000f).let { (v, u) -> mainInit = mainInit.copy(noiseGate = v); all && u }
        f = f.copy(mainInitial = mainInit)

        if (f.main.lengthBlocks < f.mainInitial.lengthBlocks) {
            f = f.copy(mainInitial = f.mainInitial.copy(lengthBlocks = f.main.lengthBlocks)); all = false
        }

        var shadow = f.shadow
        all = floorLimitInt(shadow.lengthBlocks, 1).let { (v, u) -> shadow = shadow.copy(lengthBlocks = v); all && u }
        all = limitF32(shadow.rate, 0f, 1f).let { (v, u) -> shadow = shadow.copy(rate = v); all && u }
        all = limitF32(shadow.noiseGate, 0f, 100_000_000f).let { (v, u) -> shadow = shadow.copy(noiseGate = v); all && u }
        f = f.copy(shadow = shadow)

        var shadowInit = f.shadowInitial
        all = floorLimitInt(shadowInit.lengthBlocks, 1).let { (v, u) -> shadowInit = shadowInit.copy(lengthBlocks = v); all && u }
        all = limitF32(shadowInit.rate, 0f, 1f).let { (v, u) -> shadowInit = shadowInit.copy(rate = v); all && u }
        all = limitF32(shadowInit.noiseGate, 0f, 100_000_000f).let { (v, u) -> shadowInit = shadowInit.copy(noiseGate = v); all && u }
        f = f.copy(shadowInitial = shadowInit)

        if (f.shadow.lengthBlocks < f.shadowInitial.lengthBlocks) {
            f = f.copy(shadowInitial = f.shadowInitial.copy(lengthBlocks = f.shadow.lengthBlocks)); all = false
        }

        all = limitInt(f.configChangeDurationBlocks, 0, 100_000).let { (v, u) -> f = f.copy(configChangeDurationBlocks = v); all && u }
        all = limitF32(f.initialStateSeconds, 0f, 100f).let { (v, u) -> f = f.copy(initialStateSeconds = v); all && u }
        all = limitInt(f.shadowResetHangoverBlocks, 0, 250_000).let { (v, u) -> f = f.copy(shadowResetHangoverBlocks = v); all && u }
        ok = ok && all; c = c.copy(filter = f)

        // --- erle ---
        var e = c.erle; all = true
        all = limitF32(e.min, 1f, 100_000f).let { (v, u) -> e = e.copy(min = v); all && u }
        all = limitF32(e.maxL, 1f, 100_000f).let { (v, u) -> e = e.copy(maxL = v); all && u }
        all = limitF32(e.maxH, 1f, 100_000f).let { (v, u) -> e = e.copy(maxH = v); all && u }
        if (e.min > e.maxL || e.min > e.maxH) {
            e = e.copy(min = minOf(e.maxL, e.maxH)); all = false
        }
        all = limitInt(e.numSections, 1, c.filter.main.lengthBlocks).let { (v, u) -> e = e.copy(numSections = v); all && u }
        ok = ok && all; c = c.copy(erle = e)

        // --- ep_strength ---
        var ep = c.epStrength; all = true
        all = limitF32(ep.defaultGain, 0f, 1_000_000f).let { (v, u) -> ep = ep.copy(defaultGain = v); all && u }
        all = limitF32(ep.defaultLen, -1f, 1f).let { (v, u) -> ep = ep.copy(defaultLen = v); all && u }
        ok = ok && all; c = c.copy(epStrength = ep)

        // --- echo_audibility ---
        val maxPower = 32_768f * 32_768f
        var ea = c.echoAudibility; all = true
        all = limitF32(ea.lowRenderLimit, 0f, maxPower).let { (v, u) -> ea = ea.copy(lowRenderLimit = v); all && u }
        all = limitF32(ea.normalRenderLimit, 0f, maxPower).let { (v, u) -> ea = ea.copy(normalRenderLimit = v); all && u }
        all = limitF32(ea.floorPower, 0f, maxPower).let { (v, u) -> ea = ea.copy(floorPower = v); all && u }
        all = limitF32(ea.audibilityThresholdLf, 0f, maxPower).let { (v, u) -> ea = ea.copy(audibilityThresholdLf = v); all && u }
        all = limitF32(ea.audibilityThresholdMf, 0f, maxPower).let { (v, u) -> ea = ea.copy(audibilityThresholdMf = v); all && u }
        all = limitF32(ea.audibilityThresholdHf, 0f, maxPower).let { (v, u) -> ea = ea.copy(audibilityThresholdHf = v); all && u }
        ok = ok && all; c = c.copy(echoAudibility = ea)

        // --- render_levels ---
        var rl = c.renderLevels; all = true
        all = limitF32(rl.activeRenderLimit, 0f, maxPower).let { (v, u) -> rl = rl.copy(activeRenderLimit = v); all && u }
        all = limitF32(rl.poorExcitationRenderLimit, 0f, maxPower).let { (v, u) -> rl = rl.copy(poorExcitationRenderLimit = v); all && u }
        all = limitF32(rl.poorExcitationRenderLimitDs8, 0f, maxPower).let { (v, u) -> rl = rl.copy(poorExcitationRenderLimitDs8 = v); all && u }
        ok = ok && all; c = c.copy(renderLevels = rl)

        // --- echo_model ---
        var em = c.echoModel; all = true
        all = limitInt(em.noiseFloorHold, 0, 1000).let { (v, u) -> em = em.copy(noiseFloorHold = v); all && u }
        all = limitF32(em.minNoiseFloorPower, 0f, 2_000_000f).let { (v, u) -> em = em.copy(minNoiseFloorPower = v); all && u }
        all = limitF32(em.stationaryGateSlope, 0f, 1_000_000f).let { (v, u) -> em = em.copy(stationaryGateSlope = v); all && u }
        all = limitF32(em.noiseGatePower, 0f, 1_000_000f).let { (v, u) -> em = em.copy(noiseGatePower = v); all && u }
        all = limitF32(em.noiseGateSlope, 0f, 1_000_000f).let { (v, u) -> em = em.copy(noiseGateSlope = v); all && u }
        all = limitInt(em.renderPreWindowSize, 0, 100).let { (v, u) -> em = em.copy(renderPreWindowSize = v); all && u }
        all = limitInt(em.renderPostWindowSize, 0, 100).let { (v, u) -> em = em.copy(renderPostWindowSize = v); all && u }
        ok = ok && all; c = c.copy(echoModel = em)

        // --- suppressor ---
        var s = c.suppressor; all = true
        all = limitInt(s.nearendAverageBlocks, 1, 5000).let { (v, u) -> s = s.copy(nearendAverageBlocks = v); all && u }

        // normal_tuning
        var nt = s.normalTuning
        all = limitF32(nt.maskLf.enrTransparent, 0f, 100f).let { (v, u) -> nt = nt.copy(maskLf = nt.maskLf.copy(enrTransparent = v)); all && u }
        all = limitF32(nt.maskLf.enrSuppress, 0f, 100f).let { (v, u) -> nt = nt.copy(maskLf = nt.maskLf.copy(enrSuppress = v)); all && u }
        all = limitF32(nt.maskLf.emrTransparent, 0f, 100f).let { (v, u) -> nt = nt.copy(maskLf = nt.maskLf.copy(emrTransparent = v)); all && u }
        all = limitF32(nt.maskHf.enrTransparent, 0f, 100f).let { (v, u) -> nt = nt.copy(maskHf = nt.maskHf.copy(enrTransparent = v)); all && u }
        all = limitF32(nt.maskHf.enrSuppress, 0f, 100f).let { (v, u) -> nt = nt.copy(maskHf = nt.maskHf.copy(enrSuppress = v)); all && u }
        all = limitF32(nt.maskHf.emrTransparent, 0f, 100f).let { (v, u) -> nt = nt.copy(maskHf = nt.maskHf.copy(emrTransparent = v)); all && u }
        all = limitF32(nt.maxIncFactor, 0f, 100f).let { (v, u) -> nt = nt.copy(maxIncFactor = v); all && u }
        all = limitF32(nt.maxDecFactorLf, 0f, 100f).let { (v, u) -> nt = nt.copy(maxDecFactorLf = v); all && u }
        s = s.copy(normalTuning = nt)

        // nearend_tuning
        var net = s.nearendTuning
        all = limitF32(net.maskLf.enrTransparent, 0f, 100f).let { (v, u) -> net = net.copy(maskLf = net.maskLf.copy(enrTransparent = v)); all && u }
        all = limitF32(net.maskLf.enrSuppress, 0f, 100f).let { (v, u) -> net = net.copy(maskLf = net.maskLf.copy(enrSuppress = v)); all && u }
        all = limitF32(net.maskLf.emrTransparent, 0f, 100f).let { (v, u) -> net = net.copy(maskLf = net.maskLf.copy(emrTransparent = v)); all && u }
        all = limitF32(net.maskHf.enrTransparent, 0f, 100f).let { (v, u) -> net = net.copy(maskHf = net.maskHf.copy(enrTransparent = v)); all && u }
        all = limitF32(net.maskHf.enrSuppress, 0f, 100f).let { (v, u) -> net = net.copy(maskHf = net.maskHf.copy(enrSuppress = v)); all && u }
        all = limitF32(net.maskHf.emrTransparent, 0f, 100f).let { (v, u) -> net = net.copy(maskHf = net.maskHf.copy(emrTransparent = v)); all && u }
        all = limitF32(net.maxIncFactor, 0f, 100f).let { (v, u) -> net = net.copy(maxIncFactor = v); all && u }
        all = limitF32(net.maxDecFactorLf, 0f, 100f).let { (v, u) -> net = net.copy(maxDecFactorLf = v); all && u }
        s = s.copy(nearendTuning = net)

        // dominant_nearend_detection
        var dnd = s.dominantNearendDetection
        all = limitF32(dnd.enrThreshold, 0f, 1_000_000f).let { (v, u) -> dnd = dnd.copy(enrThreshold = v); all && u }
        all = limitF32(dnd.snrThreshold, 0f, 1_000_000f).let { (v, u) -> dnd = dnd.copy(snrThreshold = v); all && u }
        all = limitInt(dnd.holdDuration, 0, 10_000).let { (v, u) -> dnd = dnd.copy(holdDuration = v); all && u }
        all = limitInt(dnd.triggerThreshold, 0, 10_000).let { (v, u) -> dnd = dnd.copy(triggerThreshold = v); all && u }
        s = s.copy(dominantNearendDetection = dnd)

        // subband_nearend_detection
        var snd = s.subbandNearendDetection
        all = limitInt(snd.nearendAverageBlocks, 1, 1024).let { (v, u) -> snd = snd.copy(nearendAverageBlocks = v); all && u }
        all = limitInt(snd.subband1.low, 0, 65).let { (v, u) -> snd = snd.copy(subband1 = snd.subband1.copy(low = v)); all && u }
        all = limitInt(snd.subband1.high, snd.subband1.low, 65).let { (v, u) -> snd = snd.copy(subband1 = snd.subband1.copy(high = v)); all && u }
        all = limitInt(snd.subband2.low, 0, 65).let { (v, u) -> snd = snd.copy(subband2 = snd.subband2.copy(low = v)); all && u }
        all = limitInt(snd.subband2.high, snd.subband2.low, 65).let { (v, u) -> snd = snd.copy(subband2 = snd.subband2.copy(high = v)); all && u }
        all = limitF32(snd.nearendThreshold, 0f, 1e24f).let { (v, u) -> snd = snd.copy(nearendThreshold = v); all && u }
        all = limitF32(snd.snrThreshold, 0f, 1e24f).let { (v, u) -> snd = snd.copy(snrThreshold = v); all && u }
        s = s.copy(subbandNearendDetection = snd)

        // high_bands_suppression
        var hbs = s.highBandsSuppression
        all = limitF32(hbs.enrThreshold, 0f, 1_000_000f).let { (v, u) -> hbs = hbs.copy(enrThreshold = v); all && u }
        all = limitF32(hbs.maxGainDuringEcho, 0f, 1f).let { (v, u) -> hbs = hbs.copy(maxGainDuringEcho = v); all && u }
        all = limitF32(hbs.antiHowlingActivationThreshold, 0f, maxPower).let { (v, u) -> hbs = hbs.copy(antiHowlingActivationThreshold = v); all && u }
        all = limitF32(hbs.antiHowlingGain, 0f, 1f).let { (v, u) -> hbs = hbs.copy(antiHowlingGain = v); all && u }
        s = s.copy(highBandsSuppression = hbs)

        all = limitF32(s.floorFirstIncrease, 0f, 1_000_000f).let { (v, u) -> s = s.copy(floorFirstIncrease = v); all && u }
        ok = ok && all; c = c.copy(suppressor = s)

        return Pair(c, ok)
    }
}

// ---------------------------------------------------------------------------
// Nested configuration data classes
// ---------------------------------------------------------------------------

data class Buffering(
    val excessRenderDetectionIntervalBlocks: Int = 250,
    val maxAllowedExcessRenderBlocks: Int = 8,
)

data class Delay(
    val defaultDelay: Int = 5,
    val downSamplingFactor: Int = 4,
    val numFilters: Int = 5,
    val delayHeadroomSamples: Int = 32,
    val hysteresisLimitBlocks: Int = 1,
    val fixedCaptureDelaySamples: Int = 0,
    val delayEstimateSmoothing: Float = 0.7f,
    val delayCandidateDetectionThreshold: Float = 0.2f,
    val delaySelectionThresholds: DelaySelectionThresholds = DelaySelectionThresholds(),
    val useExternalDelayEstimator: Boolean = false,
    val logWarningOnDelayChanges: Boolean = false,
    val renderAlignmentMixing: AlignmentMixing = AlignmentMixing(
        downmix = false,
        adaptiveSelection = true,
        activityPowerThreshold = 10_000f,
        preferFirstTwoChannels = true,
    ),
    val captureAlignmentMixing: AlignmentMixing = AlignmentMixing(
        downmix = false,
        adaptiveSelection = true,
        activityPowerThreshold = 10_000f,
        preferFirstTwoChannels = false,
    ),
)

data class DelaySelectionThresholds(
    val initial: Int = 5,
    val converged: Int = 20,
)

data class AlignmentMixing(
    val downmix: Boolean,
    val adaptiveSelection: Boolean,
    val activityPowerThreshold: Float,
    val preferFirstTwoChannels: Boolean,
)

data class Filter(
    val main: MainConfiguration = MainConfiguration(
        lengthBlocks = 13,
        leakageConverged = 0.00005f,
        leakageDiverged = 0.05f,
        errorFloor = 0.001f,
        errorCeil = 2f,
        noiseGate = 20_075_344f,
    ),
    val shadow: ShadowConfiguration = ShadowConfiguration(
        lengthBlocks = 13,
        rate = 0.7f,
        noiseGate = 20_075_344f,
    ),
    val mainInitial: MainConfiguration = MainConfiguration(
        lengthBlocks = 12,
        leakageConverged = 0.005f,
        leakageDiverged = 0.5f,
        errorFloor = 0.001f,
        errorCeil = 2f,
        noiseGate = 20_075_344f,
    ),
    val shadowInitial: ShadowConfiguration = ShadowConfiguration(
        lengthBlocks = 12,
        rate = 0.9f,
        noiseGate = 20_075_344f,
    ),
    val configChangeDurationBlocks: Int = 250,
    val initialStateSeconds: Float = 2.5f,
    /** Mirrors `coarse_reset_hangover_blocks` in the WebRTC reference. */
    val shadowResetHangoverBlocks: Int = 0,
    val useShadowResetHangover: Boolean = true,
    val conservativeInitialPhase: Boolean = false,
    val enableShadowFilterOutputUsage: Boolean = true,
    val useLinearFilter: Boolean = true,
    val exportLinearAecOutput: Boolean = false,
)

data class MainConfiguration(
    val lengthBlocks: Int,
    val leakageConverged: Float,
    val leakageDiverged: Float,
    val errorFloor: Float,
    val errorCeil: Float,
    val noiseGate: Float,
)

data class ShadowConfiguration(
    val lengthBlocks: Int,
    val rate: Float,
    val noiseGate: Float,
)

data class Erle(
    val min: Float = 1f,
    val maxL: Float = 4f,
    val maxH: Float = 1.5f,
    val onsetDetection: Boolean = true,
    val numSections: Int = 1,
    val clampQualityEstimateToZero: Boolean = true,
    val clampQualityEstimateToOne: Boolean = true,
)

data class EpStrength(
    val defaultGain: Float = 1f,
    val defaultLen: Float = 0.83f,
    val echoCanSaturate: Boolean = true,
    val boundedErl: Boolean = false,
)

data class EchoAudibility(
    val lowRenderLimit: Float = 4f * 64f,
    val normalRenderLimit: Float = 64f,
    val floorPower: Float = 2f * 64f,
    val audibilityThresholdLf: Float = 10f,
    val audibilityThresholdMf: Float = 10f,
    val audibilityThresholdHf: Float = 10f,
    val useStationarityProperties: Boolean = false,
    val useStationarityPropertiesAtInit: Boolean = false,
)

data class RenderLevels(
    val activeRenderLimit: Float = 100f,
    val poorExcitationRenderLimit: Float = 150f,
    val poorExcitationRenderLimitDs8: Float = 20f,
    val renderPowerGainDb: Float = 0f,
)

data class EchoRemovalControl(
    val hasClockDrift: Boolean = false,
    val linearAndStableEchoPath: Boolean = false,
)

/**
 * Controls the AEC3 "transparent mode" classifier.
 *
 * In the WebRTC C++ reference, transparent mode is controlled by field trials.
 * This library uses explicit configuration fields instead.
 */
data class TransparentModeConfig(
    val enabled: Boolean = true,
    val useHmm: Boolean = false,
)

data class EchoModel(
    val noiseFloorHold: Int = 50,
    val minNoiseFloorPower: Float = 1_638_400f,
    val stationaryGateSlope: Float = 10f,
    val noiseGatePower: Float = 27_509.42f,
    val noiseGateSlope: Float = 0.3f,
    val renderPreWindowSize: Int = 1,
    val renderPostWindowSize: Int = 1,
)

data class Suppressor(
    val nearendAverageBlocks: Int = 4,
    val normalTuning: Tuning = Tuning(
        maskLf = MaskingThresholds(0.3f, 0.4f, 0.3f),
        maskHf = MaskingThresholds(0.07f, 0.1f, 0.3f),
        maxIncFactor = 2f,
        maxDecFactorLf = 0.25f,
    ),
    val nearendTuning: Tuning = Tuning(
        maskLf = MaskingThresholds(1.09f, 1.1f, 0.3f),
        maskHf = MaskingThresholds(0.1f, 0.3f, 0.3f),
        maxIncFactor = 2f,
        maxDecFactorLf = 0.25f,
    ),
    val dominantNearendDetection: DominantNearendDetection = DominantNearendDetection(
        enrThreshold = 0.25f,
        enrExitThreshold = 10f,
        snrThreshold = 30f,
        holdDuration = 50,
        triggerThreshold = 12,
        useDuringInitialPhase = true,
    ),
    val subbandNearendDetection: SubbandNearendDetection = SubbandNearendDetection(
        nearendAverageBlocks = 1,
        subband1 = SubbandRegion(1, 1),
        subband2 = SubbandRegion(1, 1),
        nearendThreshold = 1f,
        snrThreshold = 1f,
    ),
    val useSubbandNearendDetection: Boolean = false,
    val highBandsSuppression: HighBandsSuppression = HighBandsSuppression(
        enrThreshold = 1f,
        maxGainDuringEcho = 1f,
        antiHowlingActivationThreshold = 25f,
        antiHowlingGain = 0.01f,
    ),
    val floorFirstIncrease: Float = 0.00001f,
)

data class MaskingThresholds(
    val enrTransparent: Float,
    val enrSuppress: Float,
    val emrTransparent: Float,
)

data class Tuning(
    val maskLf: MaskingThresholds,
    val maskHf: MaskingThresholds,
    val maxIncFactor: Float,
    val maxDecFactorLf: Float,
)

data class DominantNearendDetection(
    val enrThreshold: Float,
    val enrExitThreshold: Float,
    val snrThreshold: Float,
    val holdDuration: Int,
    val triggerThreshold: Int,
    val useDuringInitialPhase: Boolean,
)

data class SubbandNearendDetection(
    val nearendAverageBlocks: Int,
    val subband1: SubbandRegion,
    val subband2: SubbandRegion,
    val nearendThreshold: Float,
    val snrThreshold: Float,
)

data class SubbandRegion(val low: Int, val high: Int)

data class HighBandsSuppression(
    val enrThreshold: Float,
    val maxGainDuringEcho: Float,
    val antiHowlingActivationThreshold: Float,
    val antiHowlingGain: Float,
)

// ---------------------------------------------------------------------------
// Private validation helpers
// ---------------------------------------------------------------------------

private fun limitF32(value: Float, min: Float, max: Float): Pair<Float, Boolean> {
    val clamped = if (value.isFinite()) value.coerceIn(min, max) else min
    return Pair(clamped, value == clamped)
}

private fun limitInt(value: Int, min: Int, max: Int): Pair<Int, Boolean> {
    val clamped = value.coerceIn(min, max)
    return Pair(clamped, value == clamped)
}

private fun floorLimitInt(value: Int, min: Int): Pair<Int, Boolean> =
    if (value < min) Pair(min, false) else Pair(value, true)

private fun limitI32(value: Int, min: Int, max: Int): Pair<Int, Boolean> =
    limitInt(value, min, max)
