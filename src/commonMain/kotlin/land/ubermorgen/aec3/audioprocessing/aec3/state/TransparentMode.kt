package land.ubermorgen.aec3.audioprocessing.aec3.state

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.NUM_BLOCKS_PER_SECOND

/**
 * Transparent mode classifier: Disabled, HMM-based, or Legacy.
 * Port of `aec_state/transparent_mode.rs`.
 */
internal sealed class TransparentMode {

    companion object {
        fun create(config: EchoCanceller3Config): TransparentMode {
            if (config.epStrength.boundedErl || !config.transparentMode.enabled) return Disabled
            return if (config.transparentMode.useHmm) Hmm() else Legacy(config)
        }
    }

    abstract fun reset()
    abstract fun active(): Boolean
    abstract fun update(
        filterDelayBlocks: Int,
        anyFilterConsistent: Boolean,
        anyFilterConverged: Boolean,
        anyCoarseFilterConverged: Boolean,
        allFiltersDiverged: Boolean,
        activeRender: Boolean,
        saturatedCapture: Boolean,
    )

    // ── Disabled ──────────────────────────────────────────────────────────────
    object Disabled : TransparentMode() {
        override fun reset() {}
        override fun active() = false
        override fun update(filterDelayBlocks: Int, anyFilterConsistent: Boolean,
            anyFilterConverged: Boolean, anyCoarseFilterConverged: Boolean,
            allFiltersDiverged: Boolean, activeRender: Boolean, saturatedCapture: Boolean) {}
    }

    // ── HMM-based ─────────────────────────────────────────────────────────────
    class Hmm : TransparentMode() {
        private companion object { const val INITIAL_PROB_TRANSPARENT = 0.2f }

        private var transparencyActivated = false
        private var probTransparentState = INITIAL_PROB_TRANSPARENT

        init { reset() }

        override fun reset() {
            transparencyActivated = false
            probTransparentState = INITIAL_PROB_TRANSPARENT
        }

        override fun active() = transparencyActivated

        override fun update(
            filterDelayBlocks: Int, anyFilterConsistent: Boolean,
            anyFilterConverged: Boolean, anyCoarseFilterConverged: Boolean,
            allFiltersDiverged: Boolean, activeRender: Boolean, saturatedCapture: Boolean,
        ) {
            if (!activeRender) return

            val switch = 0.000001f
            val convergedNormal = 0.01f
            val convergedTransparent = 0.001f
            val a0 = switch; val a1 = 1f - switch
            val b00 = 1f - convergedNormal; val b01 = convergedNormal
            val b10 = 1f - convergedTransparent; val b11 = convergedTransparent

            val probTransparent = probTransparentState
            val probNormal = 1f - probTransparent
            val probTransitionTransparent = probNormal * a0 + probTransparent * a1
            val probTransitionNormal = 1f - probTransitionTransparent
            val bNormal = if (anyCoarseFilterConverged) b01 else b00
            val bTransparent = if (anyCoarseFilterConverged) b11 else b10
            val probJointNormal = probTransitionNormal * bNormal
            val probJointTransparent = probTransitionTransparent * bTransparent
            val denom = probJointNormal + probJointTransparent
            probTransparentState = probJointTransparent / denom

            if (probTransparentState > 0.95f) transparencyActivated = true
            else if (probTransparentState < 0.5f) transparencyActivated = false
        }
    }

    // ── Legacy ────────────────────────────────────────────────────────────────
    class Legacy(config: EchoCanceller3Config) : TransparentMode() {
        private companion object {
            const val BLOCKS_SINCE_CONVERGED_FILTER_INIT = 10_000
            const val BLOCKS_SINCE_CONSISTENT_ESTIMATE_INIT = 10_000
        }

        private val linearAndStableEchoPath: Boolean = config.echoRemovalControl.linearAndStableEchoPath
        private var captureBlockCounter = 0
        private var transparencyActivated_ = false
        private var activeBlocksSinceSaneFilter = BLOCKS_SINCE_CONSISTENT_ESTIMATE_INIT
        private var saneFilterObserved = false
        private var finiteErlRecentlyDetected = false
        private var nonConvergedSequenceSize = BLOCKS_SINCE_CONVERGED_FILTER_INIT
        private var divergedSequenceSize = 0
        private var activeNonConvergedSequenceSize = 0
        private var numConvergedBlocks = 0
        private var recentConvergenceDuringActivity = false
        private var strongNotSaturatedRenderBlocks = 0

        override fun reset() {
            nonConvergedSequenceSize = BLOCKS_SINCE_CONVERGED_FILTER_INIT
            divergedSequenceSize = 0
            strongNotSaturatedRenderBlocks = 0
            if (linearAndStableEchoPath) recentConvergenceDuringActivity = false
        }

        override fun active() = transparencyActivated_

        override fun update(
            filterDelayBlocks: Int, anyFilterConsistent: Boolean,
            anyFilterConverged: Boolean, anyCoarseFilterConverged: Boolean,
            allFiltersDiverged: Boolean, activeRender: Boolean, saturatedCapture: Boolean,
        ) {
            captureBlockCounter++
            if (activeRender && !saturatedCapture) strongNotSaturatedRenderBlocks++

            if (anyFilterConsistent && filterDelayBlocks < 5) {
                saneFilterObserved = true
                activeBlocksSinceSaneFilter = 0
            } else if (activeRender) {
                activeBlocksSinceSaneFilter++
            }

            val saneFilterRecentlySeen = if (!saneFilterObserved) {
                captureBlockCounter <= 5 * NUM_BLOCKS_PER_SECOND
            } else {
                activeBlocksSinceSaneFilter <= 30 * NUM_BLOCKS_PER_SECOND
            }

            if (anyFilterConverged) {
                recentConvergenceDuringActivity = true
                activeNonConvergedSequenceSize = 0
                nonConvergedSequenceSize = 0
                numConvergedBlocks++
            } else {
                nonConvergedSequenceSize++
                if (nonConvergedSequenceSize > 20 * NUM_BLOCKS_PER_SECOND) numConvergedBlocks = 0
                if (activeRender) {
                    activeNonConvergedSequenceSize++
                    if (activeNonConvergedSequenceSize > 60 * NUM_BLOCKS_PER_SECOND)
                        recentConvergenceDuringActivity = false
                }
            }

            if (!allFiltersDiverged) {
                divergedSequenceSize = 0
            } else {
                divergedSequenceSize++
                if (divergedSequenceSize >= 60) nonConvergedSequenceSize = BLOCKS_SINCE_CONVERGED_FILTER_INIT
            }

            if (activeNonConvergedSequenceSize > 60 * NUM_BLOCKS_PER_SECOND) finiteErlRecentlyDetected = false
            if (numConvergedBlocks > 50) finiteErlRecentlyDetected = true

            transparencyActivated_ = if (finiteErlRecentlyDetected) {
                false
            } else if (saneFilterRecentlySeen && recentConvergenceDuringActivity) {
                false
            } else {
                strongNotSaturatedRenderBlocks > 6 * NUM_BLOCKS_PER_SECOND
            }
        }
    }
}
