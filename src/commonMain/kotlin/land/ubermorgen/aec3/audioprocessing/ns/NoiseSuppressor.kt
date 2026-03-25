package land.ubermorgen.aec3.audioprocessing.ns

import land.ubermorgen.aec3.audioprocessing.AudioBuffer
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.tanh

/**
 * Standalone noise suppressor module.
 * Port of `ns/noise_suppressor.rs`.
 */
class NoiseSuppressor(
    config: NsConfig,
    sampleRateHz: Int,
    private val numChannels: Int,
) {
    private val numBands = sampleRateHz / 16_000
    private val suppressionParams = SuppressionParams.new(config.targetLevel)
    private var numAnalyzedFrames = -1
    private val fft = NsFft()
    private var captureOutputUsed = true
    private val channels = Array(numChannels) { ChannelState(suppressionParams, numBands) }

    fun setCaptureOutputUsage(used: Boolean) { captureOutputUsed = used }

    // -------------------------------------------------------------------------
    // Analyze
    // -------------------------------------------------------------------------

    fun analyze(capture: AudioBuffer) {
        for (ch in 0 until numChannels) channels[ch].noiseEstimator.prepareAnalysis()

        var zeroFrame = true
        for (ch in 0 until numChannels) {
            val src = capture.splitBand(ch, 0)
            val energy = computeEnergyOfExtendedFrameComponents(src, channels[ch].analyzeAnalysisMemory)
            if (energy > 0f) { zeroFrame = false; break }
        }
        if (zeroFrame) return

        numAnalyzedFrames = (numAnalyzedFrames + 1).coerceAtLeast(0)

        for (ch in 0 until numChannels) {
            val chs = channels[ch]
            val src = capture.splitBand(ch, 0)

            val frame = src.copyOf(NS_FRAME_SIZE)
            val extendedFrame = FloatArray(FFT_SIZE)
            formExtendedFrame(frame, chs.analyzeAnalysisMemory, extendedFrame)
            applyFilterBankWindow(extendedFrame)

            val real = FloatArray(FFT_SIZE)
            val imag = FloatArray(FFT_SIZE)
            fft.fft(extendedFrame, real, imag)

            val signalSpectrum = FloatArray(FFT_SIZE_BY_2_PLUS_1)
            computeMagnitudeSpectrum(real, imag, signalSpectrum)

            val signalEnergy = (0 until FFT_SIZE_BY_2_PLUS_1)
                .sumOf { (real[it] * real[it] + imag[it] * imag[it]).toDouble() }
                .toFloat() / FFT_SIZE_BY_2_PLUS_1

            val signalSpectralSum = signalSpectrum.sum()

            chs.noiseEstimator.preUpdate(numAnalyzedFrames, signalSpectrum, signalSpectralSum)

            val priorSnr = FloatArray(FFT_SIZE_BY_2_PLUS_1)
            val postSnr = FloatArray(FFT_SIZE_BY_2_PLUS_1)
            computeSnr(
                chs.wienerFilter.filter(),
                chs.prevAnalysisSignalSpectrum,
                signalSpectrum,
                chs.noiseEstimator.prevNoiseSpectrum(),
                chs.noiseEstimator.noiseSpectrum(),
                priorSnr, postSnr,
            )

            chs.speechProbabilityEstimator.update(
                numAnalyzedFrames, priorSnr, postSnr,
                chs.noiseEstimator.conservativeNoiseSpectrum(),
                signalSpectrum, signalSpectralSum, signalEnergy,
            )

            chs.noiseEstimator.postUpdate(
                chs.speechProbabilityEstimator.probability(),
                signalSpectrum,
            )

            signalSpectrum.copyInto(chs.prevAnalysisSignalSpectrum)
        }
    }

    // -------------------------------------------------------------------------
    // Process
    // -------------------------------------------------------------------------

    fun process(capture: AudioBuffer) {
        val reals = Array(numChannels) { FloatArray(FFT_SIZE) }
        val imags = Array(numChannels) { FloatArray(FFT_SIZE) }
        val extendedFrames = Array(numChannels) { FloatArray(FFT_SIZE) }
        val upperBandGains = FloatArray(numChannels)
        val energiesBeforeFiltering = FloatArray(numChannels)
        val gainAdjustments = FloatArray(numChannels)

        for (ch in 0 until numChannels) {
            val chs = channels[ch]

            val src = capture.splitBand(ch, 0)
            val frame = src.copyOf(NS_FRAME_SIZE)

            formExtendedFrame(frame, chs.processAnalysisMemory, extendedFrames[ch])
            applyFilterBankWindow(extendedFrames[ch])

            energiesBeforeFiltering[ch] = computeEnergyOfExtendedFrame(extendedFrames[ch])

            fft.fft(extendedFrames[ch], reals[ch], imags[ch])

            val signalSpectrum = FloatArray(FFT_SIZE_BY_2_PLUS_1)
            computeMagnitudeSpectrum(reals[ch], imags[ch], signalSpectrum)

            chs.wienerFilter.update(
                numAnalyzedFrames,
                chs.noiseEstimator.noiseSpectrum(),
                chs.noiseEstimator.prevNoiseSpectrum(),
                chs.noiseEstimator.parametricNoiseSpectrum(),
                signalSpectrum,
            )

            if (numBands > 1) {
                upperBandGains[ch] = computeUpperBandsGain(
                    suppressionParams.minimumAttenuatingGain,
                    chs.wienerFilter.filter(),
                    chs.speechProbabilityEstimator.probability(),
                    chs.prevAnalysisSignalSpectrum,
                    signalSpectrum,
                )
            }
        }

        if (!captureOutputUsed) return

        val filter = FloatArray(FFT_SIZE_BY_2_PLUS_1)
        if (numChannels == 1) {
            channels[0].wienerFilter.filter().copyInto(filter)
        } else {
            aggregateWienerFilters(filter)
        }

        for (ch in 0 until numChannels) {
            for (i in 0 until FFT_SIZE_BY_2_PLUS_1) {
                reals[ch][i] *= filter[i]
                imags[ch][i] *= filter[i]
            }
            fft.ifft(reals[ch], imags[ch], extendedFrames[ch])
        }

        for (ch in 0 until numChannels) {
            val energyAfterFiltering = computeEnergyOfExtendedFrame(extendedFrames[ch])
            applyFilterBankWindow(extendedFrames[ch])
            gainAdjustments[ch] = channels[ch].wienerFilter.computeOverallScalingFactor(
                numAnalyzedFrames,
                channels[ch].speechProbabilityEstimator.priorProbability(),
                energiesBeforeFiltering[ch],
                energyAfterFiltering,
            )
        }

        val gainAdjustment = gainAdjustments.min()
        for (frame in extendedFrames) {
            for (i in frame.indices) frame[i] *= gainAdjustment
        }

        for (ch in 0 until numChannels) {
            val out = FloatArray(NS_FRAME_SIZE)
            overlapAndAdd(extendedFrames[ch], channels[ch].processSynthesisMemory, out)

            capture.setSplitBand(ch, 0, out)
        }

        if (numBands > 1) {
            val upperBandGain = upperBandGains.min()
            for (ch in 0 until numChannels) {
                for (b in 1 until numBands) {
                    val src = capture.splitBand(ch, b)
                    val frame = src.copyOf(NS_FRAME_SIZE)
                    val delayed = FloatArray(NS_FRAME_SIZE)
                    delaySignal(frame, channels[ch].processDelayMemory[b - 1], delayed)
                    val out = FloatArray(NS_FRAME_SIZE) { upperBandGain * delayed[it] }
                    capture.setSplitBand(ch, b, out)
                }
            }
        }

        // Clamp
        for (ch in 0 until numChannels) {
            for (b in 0 until numBands) {
                val band = capture.splitBand(ch, b)
                val clamped = FloatArray(NS_FRAME_SIZE) { band[it].coerceIn(-32768f, 32767f) }
                // Only write if changed (but setSplitBand always copies, so just do it)
                capture.setSplitBand(ch, b, clamped)
            }
        }
    }

    // -------------------------------------------------------------------------

    private fun aggregateWienerFilters(filter: FloatArray) {
        channels[0].wienerFilter.filter().copyInto(filter)
        for (ch in 1 until numChannels) {
            val fch = channels[ch].wienerFilter.filter()
            for (k in 0 until FFT_SIZE_BY_2_PLUS_1) filter[k] = min(filter[k], fch[k])
        }
    }

    // -------------------------------------------------------------------------
    // Channel state
    // -------------------------------------------------------------------------

    private class ChannelState(suppressionParams: SuppressionParams, numBands: Int) {
        val speechProbabilityEstimator = SpeechProbabilityEstimator()
        val wienerFilter = WienerFilter(suppressionParams)
        val noiseEstimator = NoiseEstimator(suppressionParams)
        val prevAnalysisSignalSpectrum = FloatArray(FFT_SIZE_BY_2_PLUS_1) { 1f }
        val analyzeAnalysisMemory = FloatArray(OVERLAP_SIZE)
        val processAnalysisMemory = FloatArray(OVERLAP_SIZE)
        val processSynthesisMemory = FloatArray(OVERLAP_SIZE)
        val processDelayMemory = Array((numBands - 1).coerceAtLeast(0)) { FloatArray(OVERLAP_SIZE) }
    }

    // -------------------------------------------------------------------------
    // Static helpers
    // -------------------------------------------------------------------------

    companion object {
        private val BLOCKS_160W_256_FIRST_HALF = floatArrayOf(
            0.00000000f, 0.01636173f, 0.03271908f, 0.04906767f, 0.06540313f, 0.08172107f,
            0.09801714f, 0.11428696f, 0.13052619f, 0.14673047f, 0.16289547f, 0.17901686f,
            0.19509032f, 0.21111155f, 0.22707626f, 0.24298018f, 0.25881905f, 0.27458862f,
            0.29028468f, 0.30590302f, 0.32143947f, 0.33688985f, 0.35225005f, 0.36751594f,
            0.38268343f, 0.39774847f, 0.41270703f, 0.42755509f, 0.44228869f, 0.45690388f,
            0.47139674f, 0.48576339f, 0.50000000f, 0.51410274f, 0.52806785f, 0.54189158f,
            0.55557023f, 0.56910015f, 0.58247770f, 0.59569930f, 0.60876143f, 0.62166057f,
            0.63439328f, 0.64695615f, 0.65934582f, 0.67155895f, 0.68359230f, 0.69544264f,
            0.70710678f, 0.71858162f, 0.72986407f, 0.74095113f, 0.75183981f, 0.76252720f,
            0.77301045f, 0.78328675f, 0.79335334f, 0.80320753f, 0.81284668f, 0.82226822f,
            0.83146961f, 0.84044840f, 0.84920218f, 0.85772861f, 0.86602540f, 0.87409034f,
            0.88192126f, 0.88951608f, 0.89687274f, 0.90398929f, 0.91086382f, 0.91749450f,
            0.92387953f, 0.93001722f, 0.93590593f, 0.94154407f, 0.94693013f, 0.95206268f,
            0.95694034f, 0.96156180f, 0.96592583f, 0.97003125f, 0.97387698f, 0.97746197f,
            0.98078528f, 0.98384601f, 0.98664333f, 0.98917651f, 0.99144486f, 0.99344778f,
            0.99518473f, 0.99665524f, 0.99785892f, 0.99879546f, 0.99946459f, 0.99986614f,
        )

        private fun applyFilterBankWindow(x: FloatArray) {
            for (i in BLOCKS_160W_256_FIRST_HALF.indices) x[i] *= BLOCKS_160W_256_FIRST_HALF[i]
            var k = 95
            for (i in 161 until FFT_SIZE) { x[i] *= BLOCKS_160W_256_FIRST_HALF[k]; k-- }
        }

        private fun formExtendedFrame(
            frame: FloatArray,
            oldData: FloatArray,
            extendedFrame: FloatArray,
        ) {
            oldData.copyInto(extendedFrame, 0, 0, OVERLAP_SIZE)
            frame.copyInto(extendedFrame, OVERLAP_SIZE, 0, NS_FRAME_SIZE)
            extendedFrame.copyInto(oldData, 0, FFT_SIZE - OVERLAP_SIZE, FFT_SIZE)
        }

        private fun overlapAndAdd(
            extendedFrame: FloatArray,
            overlapMemory: FloatArray,
            outputFrame: FloatArray,
        ) {
            for (i in 0 until OVERLAP_SIZE) outputFrame[i] = overlapMemory[i] + extendedFrame[i]
            extendedFrame.copyInto(outputFrame, OVERLAP_SIZE, OVERLAP_SIZE, NS_FRAME_SIZE)
            extendedFrame.copyInto(overlapMemory, 0, NS_FRAME_SIZE, FFT_SIZE)
        }

        private fun delaySignal(
            frame: FloatArray,
            delayBuffer: FloatArray,
            delayedFrame: FloatArray,
        ) {
            val samplesFromFrame = NS_FRAME_SIZE - OVERLAP_SIZE
            delayBuffer.copyInto(delayedFrame, 0, 0, OVERLAP_SIZE)
            frame.copyInto(delayedFrame, OVERLAP_SIZE, 0, samplesFromFrame)
            frame.copyInto(delayBuffer, 0, samplesFromFrame, NS_FRAME_SIZE)
        }

        private fun computeEnergyOfExtendedFrame(x: FloatArray): Float =
            x.fold(0f) { acc, v -> acc + v * v }

        private fun computeEnergyOfExtendedFrameComponents(
            frame: FloatArray,
            oldData: FloatArray,
        ): Float {
            var s = 0f
            for (v in oldData) s += v * v
            for (i in 0 until NS_FRAME_SIZE) s += frame[i] * frame[i]
            return s
        }

        private fun computeMagnitudeSpectrum(
            real: FloatArray,
            imag: FloatArray,
            signalSpectrum: FloatArray,
        ) {
            signalSpectrum[0] = abs(real[0]) + 1f
            signalSpectrum[FFT_SIZE_BY_2_PLUS_1 - 1] = abs(real[FFT_SIZE_BY_2_PLUS_1 - 1]) + 1f
            for (i in 1 until FFT_SIZE_BY_2_PLUS_1 - 1) {
                signalSpectrum[i] = sqrtFastApproximation(real[i] * real[i] + imag[i] * imag[i]) + 1f
            }
        }

        private fun computeSnr(
            filter: FloatArray,
            prevSignalSpectrum: FloatArray,
            signalSpectrum: FloatArray,
            prevNoiseSpectrum: FloatArray,
            noiseSpectrum: FloatArray,
            priorSnr: FloatArray,
            postSnr: FloatArray,
        ) {
            for (i in 0 until FFT_SIZE_BY_2_PLUS_1) {
                val prevEstimate = prevSignalSpectrum[i] / (prevNoiseSpectrum[i] + 0.0001f) * filter[i]
                postSnr[i] = if (signalSpectrum[i] > noiseSpectrum[i])
                    signalSpectrum[i] / (noiseSpectrum[i] + 0.0001f) - 1f
                else 0f
                priorSnr[i] = 0.98f * prevEstimate + 0.02f * postSnr[i]
            }
        }

        private fun computeUpperBandsGain(
            minimumAttenuatingGain: Float,
            filter: FloatArray,
            speechProbability: FloatArray,
            prevAnalysisSignalSpectrum: FloatArray,
            signalSpectrum: FloatArray,
        ): Float {
            val numAvgBins = 32
            val oneByNumAvgBins = 1f / numAvgBins

            var avgProbSpeech = 0f
            var avgFilterGain = 0f
            val start = FFT_SIZE_BY_2_PLUS_1 - numAvgBins - 1
            for (i in start until FFT_SIZE_BY_2_PLUS_1 - 1) {
                avgProbSpeech += speechProbability[i]
                avgFilterGain += filter[i]
            }
            avgProbSpeech *= oneByNumAvgBins
            avgFilterGain *= oneByNumAvgBins

            val sumAnalysisSpectrum = prevAnalysisSignalSpectrum.sum()
            val sumProcessingSpectrum = signalSpectrum.sum()
            if (sumAnalysisSpectrum > 0f) {
                avgProbSpeech *= sumProcessingSpectrum / sumAnalysisSpectrum
            }

            var gain = 0.5f * (1f + tanh(2.0 * avgProbSpeech - 1.0).toFloat())
            gain = if (avgProbSpeech >= 0.5f)
                0.25f * gain + 0.75f * avgFilterGain
            else
                0.5f * gain + 0.5f * avgFilterGain

            return gain.coerceIn(minimumAttenuatingGain, 1f)
        }
    }
}
