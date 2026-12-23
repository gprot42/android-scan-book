package dev.scanbook

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScanLoopTest {
    private val shots = mutableListOf<Long>()
    private var succeed = true
    private var watcher: FakeWatcher? = null

    private class FakeWatcher : PageWatcher {
        var still = true
        var turned = false
        override fun ready(needTurn: Boolean) = still && (!needTurn || turned)
        override val moving get() = !still
        override fun onScanned() { turned = false }
        override fun reset() { turned = false }
    }

    @Test fun `automatic mode scans once per page turn`() = runTest {
        val book = FakeWatcher().also { watcher = it }
        val loop = loop()
        loop.start(); advance(3000)
        assertEquals("the first page needs no turn", 1, shots.size)
        advance(60_000)
        assertEquals(1, shots.size)
        assertEquals(ScanState.Waiting(true), loop.state.value)
        book.turned = true; advance(3200)
        assertEquals(2, shots.size)
    }

    @Test fun `movement during the countdown starts it again`() = runTest {
        val book = FakeWatcher().also { watcher = it }
        val loop = loop()
        loop.start(); advance(2500)
        book.still = false; advance(5000)
        assertEquals(0, shots.size)
        assertEquals(ScanState.Waiting(false), loop.state.value)
        book.still = true; advance(2900)
        assertEquals(0, shots.size)
        advance(300)
        assertEquals(1, shots.size)
    }

    @Test fun `start while waiting scans without a page turn`() = runTest {
        watcher = FakeWatcher()
        val loop = loop()
        loop.start(); advance(10_000)
        assertEquals(1, shots.size)
        loop.start(); advance(3200)
        assertEquals(2, shots.size)
    }

    @Test fun `pause works while waiting for a turn`() = runTest {
        val book = FakeWatcher().also { watcher = it }
        val loop = loop()
        loop.start(); advance(10_000)
        loop.pause(); book.turned = true; advance(10_000)
        assertEquals(ScanState.Paused, loop.state.value)
        assertEquals(1, shots.size)
    }

    private fun TestScope.loop() = ScanLoop(backgroundScope, { 3 }, { watcher }, {}) {
        shots += currentTime
        delay(500)
        succeed
    }

    private fun TestScope.advance(ms: Long) { advanceTimeBy(ms); runCurrent() }

    @Test fun `waits three full seconds after each capture`() = runTest {
        loop().start()
        advance(10_000)
        assertEquals(listOf(3000L, 6500L, 10_000L), shots)
    }

    @Test fun `pause stops scanning and resume gives a full countdown`() = runTest {
        val loop = loop()
        loop.start(); advance(2000)
        loop.pause(); advance(60_000)
        assertEquals(ScanState.Paused, loop.state.value)
        assertEquals(emptyList<Long>(), shots)
        loop.start(); advance(3000)
        assertEquals(listOf(65_000L), shots)
    }

    @Test fun `pause during a capture keeps the photo`() = runTest {
        val loop = loop()
        loop.start(); advance(3100)
        assertEquals(true, loop.pause())
        assertEquals("a repeat changes nothing", false, loop.pause())
        assertEquals(ScanState.Capturing, loop.state.value)
        advance(10_000)
        assertEquals(ScanState.Paused, loop.state.value)
        assertEquals(1, shots.size)
    }

    @Test fun `resume cancels a pause requested during a capture`() = runTest {
        val loop = loop()
        loop.start(); advance(3100)
        loop.pause(); loop.start()
        advance(3400)
        assertEquals(2, shots.size)
    }

    @Test fun `starting twice does not double the captures`() = runTest {
        val loop = loop()
        loop.start(); loop.start(); advance(3000)
        assertEquals(1, shots.size)
    }

    @Test fun `failed capture pauses`() = runTest {
        succeed = false
        val loop = loop()
        loop.start(); advance(20_000)
        assertEquals(ScanState.Paused, loop.state.value)
        assertEquals(1, shots.size)
    }

    @Test fun `scan again restarts the countdown`() = runTest {
        val loop = loop()
        loop.start(); advance(2000)
        loop.restartCountdown(); advance(2900)
        assertEquals(0, shots.size)
        advance(100)
        assertEquals(1, shots.size)
    }
}
