package com.v2ray.ang.ui.main

import com.v2ray.ang.dto.ConnectionTestResult

sealed class MainServiceEvent {
    data object StateRunning : MainServiceEvent()
    data object StateNotRunning : MainServiceEvent()
    data object StateStartSuccess : MainServiceEvent()

    /**
     * The daemon could not start the core.
     *
     * @param reason Message produced by the failing layer (missing profile, invalid config, native error, ...),
     * surfaced to the user so every failure does not look identical.
     */
    data class StateStartFailure(val reason: String) : MainServiceEvent()
    data object StateStopSuccess : MainServiceEvent()
    data class MeasureDelayResult(val result: ConnectionTestResult) : MainServiceEvent()

    /**
     * A single server finished its latency test. Patching one row from this event avoids reloading the whole
     * group for every result (O(n²) before).
     */
    data class MeasureConfigSuccess(val guid: String, val delayMillis: Long) : MainServiceEvent()
    data class MeasureConfigNotify(val progress: String) : MainServiceEvent()
    data class MeasureConfigFinish(val finishedCount: String?) : MainServiceEvent()
}
