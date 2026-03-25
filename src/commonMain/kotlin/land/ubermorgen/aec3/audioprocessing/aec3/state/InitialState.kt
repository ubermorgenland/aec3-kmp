package land.ubermorgen.aec3.audioprocessing.aec3.state

import land.ubermorgen.aec3.api.EchoCanceller3Config
import land.ubermorgen.aec3.audioprocessing.aec3.common.Aec3Common.NUM_BLOCKS_PER_SECOND

/** Tracks the initial AEC3 phase before filter convergence. Port of `aec_state/initial_state.rs`. */
internal class InitialState(config: EchoCanceller3Config) {
    private val conservativeInitialPhase: Boolean = config.filter.conservativeInitialPhase
    private val initialStateSeconds: Float = config.filter.initialStateSeconds
    private var transitionTriggered_ = false
    private var initialStateActive_ = true
    private var strongNotSaturatedRenderBlocks = 0

    init { reset() }

    fun reset() {
        transitionTriggered_ = false
        initialStateActive_ = true
        strongNotSaturatedRenderBlocks = 0
    }

    fun update(activeRender: Boolean, saturatedCapture: Boolean) {
        if (activeRender && !saturatedCapture) strongNotSaturatedRenderBlocks++

        val prevInitialState = initialStateActive_
        val limit = if (conservativeInitialPhase) {
            5f * NUM_BLOCKS_PER_SECOND
        } else {
            initialStateSeconds * NUM_BLOCKS_PER_SECOND
        }
        initialStateActive_ = strongNotSaturatedRenderBlocks < limit
        transitionTriggered_ = !initialStateActive_ && prevInitialState
    }

    fun initialStateActive(): Boolean = initialStateActive_
    fun transitionTriggered(): Boolean = transitionTriggered_
}
