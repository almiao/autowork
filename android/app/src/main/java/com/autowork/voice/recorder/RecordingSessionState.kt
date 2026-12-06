package com.autowork.voice.recorder

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LivePhase {
    IDLE,
    RECORDING,
    PAUSED,
    PAUSED_BY_CALL,
    MERGING,
}

data class RecordingLiveState(
    val phase: LivePhase = LivePhase.IDLE,
    val recordingId: String? = null,
    val elapsedSec: Long = 0L,
    val segmentIndex: Int = 1,
    val segmentDurationMinutes: Int = 10,
    val currentSegmentElapsedSec: Long = 0L,
) {
    val isActive: Boolean
        get() = phase == LivePhase.RECORDING ||
            phase == LivePhase.PAUSED ||
            phase == LivePhase.PAUSED_BY_CALL
}

object RecordingStateHolder {
    private val _state = MutableStateFlow(RecordingLiveState())
    val state: StateFlow<RecordingLiveState> = _state.asStateFlow()

    fun update(newState: RecordingLiveState) {
        _state.value = newState
    }

    fun reset() {
        _state.value = RecordingLiveState()
    }
}
