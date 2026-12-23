package dev.scanbook

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

sealed interface ScanState {
    data object Idle : ScanState
    /** Automatic mode only: watching for a page turn, or just for the book to be still. */
    data class Waiting(val forTurn: Boolean) : ScanState
    data class Countdown(val seconds: Int) : ScanState
    data object Capturing : ScanState
    data object Paused : ScanState
}

/**
 * Countdown -> capture -> countdown -> ... until paused. The countdown starts only once the
 * capture has returned, so the user always gets the full interval to turn the page.
 * With a [watcher], each countdown first waits for a turned page, and movement starts the wait again.
 * All calls must come from [scope]'s (single) thread.
 */
class ScanLoop(
    private val scope: CoroutineScope,
    private val intervalSeconds: () -> Int,
    /** Null means plain timing. Asked again for every scan. */
    private val watcher: () -> PageWatcher?,
    private val onTick: (secondsLeft: Int) -> Unit,
    /** Returns false if the capture failed, which pauses the loop. */
    private val capture: suspend () -> Boolean,
) {
    private val _state = MutableStateFlow<ScanState>(ScanState.Idle)
    val state: StateFlow<ScanState> = _state
    private var job: Job? = null
    private var pauseRequested = false
    private var scanNow = false

    val running get() = state.value != ScanState.Idle && state.value != ScanState.Paused

    /** While waiting for a page turn, this skips the wait. Returns whether it changed anything; so does [pause]. */
    fun start(): Boolean {
        if (state.value is ScanState.Waiting) { scanNow = true; return true }
        if (running) return pauseRequested.also { pauseRequested = false }
        pauseRequested = false
        launchLoop()
        return true
    }

    private fun launchLoop() {
        // Set synchronously so a second start() in the same frame is a no-op.
        val first = watcher()
        first?.reset()
        _state.value = if (first != null) ScanState.Waiting(false) else ScanState.Countdown(intervalSeconds())
        scanNow = false
        job = scope.launch {
            var needTurn = false
            while (true) {
                do {
                    awaitPage(needTurn)
                    needTurn = false // seen; if the countdown is disturbed, only stillness is missing
                } while (!countDown())
                needTurn = true
                _state.value = ScanState.Capturing
                watcher()?.onScanned()
                val ok = capture()
                if (!ok || pauseRequested) {
                    pauseRequested = false
                    _state.value = ScanState.Paused
                    return@launch
                }
            }
        }
    }

    private suspend fun awaitPage(needTurn: Boolean) {
        while (!scanNow) {
            val w = watcher() ?: return
            if (w.ready(needTurn)) return
            _state.value = ScanState.Waiting(needTurn)
            delay(POLL_MS)
        }
    }

    /** False if the book moved. A scan asked for by hand goes ahead regardless. */
    private suspend fun countDown(): Boolean {
        val forced = scanNow
        scanNow = false
        for (s in intervalSeconds() downTo 1) {
            _state.value = ScanState.Countdown(s)
            onTick(s)
            repeat((1000 / POLL_MS).toInt()) {
                delay(POLL_MS)
                if (!forced && watcher()?.moving == true) return false
            }
        }
        return true
    }

    /** A capture already in progress is kept; the loop then stops before the next countdown. */
    fun pause(): Boolean = when (state.value) {
        is ScanState.Countdown, is ScanState.Waiting -> { job?.cancel(); _state.value = ScanState.Paused; true }
        ScanState.Capturing -> !pauseRequested.also { pauseRequested = true }
        else -> false
    }

    suspend fun pauseAndJoin() {
        pause()
        job?.join()
    }

    fun restartCountdown() {
        if (state.value == ScanState.Capturing) return
        job?.cancel()
        pauseRequested = false
        launchLoop()
    }

    suspend fun reset() {
        pauseAndJoin()
        _state.value = ScanState.Idle
    }

    private companion object { const val POLL_MS = 100L }
}
