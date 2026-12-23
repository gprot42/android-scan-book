package dev.scanbook

import kotlin.math.abs

/** What [ScanLoop] needs to know about the book. */
interface PageWatcher {
    /** Still long enough to photograph and, if [needTurn], a page has been turned since the last scan. */
    fun ready(needTurn: Boolean): Boolean
    val moving: Boolean
    fun onScanned()
    fun reset()
}

/**
 * Spots page turns by comparing small brightness grids of the book. It sees movement, not hands or
 * pages: a turn is a spell of movement, then stillness, with the book looking different from before.
 * Frames arrive on the camera thread, questions on the main thread.
 */
class PageTurnDetector : PageWatcher {
    private var last: IntArray? = null
    private var reference: IntArray? = null
    private var lastTime = 0L
    private var stillSince = 0L
    private var movedFor = 0L
    private var isMoving = true

    @get:Synchronized
    override val moving get() = isMoving

    @Synchronized
    fun onFrame(grid: IntArray, timeMs: Long) {
        val before = last
        if (before == null || before.size != grid.size) {
            last = grid; lastTime = timeMs; stillSince = timeMs; isMoving = true
            return
        }
        val gap = timeMs - lastTime
        if (gap < FRAME_GAP_MS) return
        isMoving = changed(before, grid) >= MOVING
        if (isMoving) {
            stillSince = timeMs
            movedFor += gap.coerceAtMost(500)
        }
        last = grid
        lastTime = timeMs
    }

    @Synchronized
    override fun ready(needTurn: Boolean): Boolean {
        val now = last ?: return false
        if (isMoving || lastTime - stillSince < SETTLE_MS) return false
        val ref = reference
        if (!needTurn || ref == null || ref.size != now.size) return true
        // A hand that came and went leaves the same picture behind: that was not a page turn.
        return movedFor >= TURN_MS && changed(ref, now) >= DIFFERENT
    }

    @Synchronized
    override fun onScanned() { reference = last; movedFor = 0 }

    @Synchronized
    override fun reset() { last = null; reference = null; movedFor = 0; isMoving = true }

    /** Share of cells that changed, ignoring an overall change in brightness (auto exposure). */
    private fun changed(a: IntArray, b: IntArray): Double {
        val shift = (b.sum() - a.sum()) / a.size
        return a.indices.count { abs(b[it] - a[it] - shift) > CELL_CHANGE }.toDouble() / a.size
    }

    companion object {
        const val COLUMNS = 40
        const val ROWS = 30
        const val FRAME_GAP_MS = 100L
        const val SETTLE_MS = 700L
        const val TURN_MS = 300L
        private const val CELL_CHANGE = 10
        private const val MOVING = 0.015
        private const val DIFFERENT = 0.01
    }
}
