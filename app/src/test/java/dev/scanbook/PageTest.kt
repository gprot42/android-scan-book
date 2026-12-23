package dev.scanbook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PageTest {
    private val noise = Random(1)
    private var time = 0L
    private val detector = PageTurnDetector()
    private val pageA = IntArray(1200) { 200 - (it * 7919 % 40) }
    private val pageB = IntArray(1200) { 200 - (it * 104729 % 40) }

    /** Feeds [ms] of camera noise around a picture, at 30 frames a second. */
    private fun show(ms: Int, exposure: Int = 0, picture: (Int) -> IntArray) {
        repeat(ms / 33) { i ->
            time += 33
            detector.onFrame(picture(i).map { it + exposure + noise.nextInt(-3, 4) }.toIntArray(), time)
        }
    }

    private fun hand(page: IntArray) = { i: Int -> page.mapIndexed { c, v -> if (c % 40 in i % 40..i % 40 + 8) 90 else v }.toIntArray() }

    @Test fun `a turned page is ready once it is still`() {
        show(1000) { pageA }
        assertTrue(detector.ready(false))
        detector.onScanned()
        show(3000) { pageA }
        assertFalse(detector.ready(true))
        show(1000, picture = hand(pageA))
        assertTrue(detector.moving)
        assertFalse(detector.ready(true))
        show(400) { pageB }
        assertFalse("not settled yet", detector.ready(true))
        show(1000) { pageB }
        assertTrue(detector.ready(true))
    }

    @Test fun `a hand that comes and goes is not a page turn`() {
        show(1000) { pageA }; detector.onScanned()
        show(1000, picture = hand(pageA))
        show(1500) { pageA }
        assertFalse(detector.ready(true))
        assertTrue(detector.ready(false))
    }

    @Test fun `brightness changes are not movement`() {
        show(1000) { pageA }; detector.onScanned()
        repeat(20) { show(100, exposure = it) { pageA } }
        assertFalse(detector.moving)
        assertFalse(detector.ready(true))
    }

    private val w = 400
    private val h = 300
    private fun grey(v: Int) = (255 shl 24) or (v shl 16) or (v shl 8) or v

    /** Paper that fades from bright to heavy shadow, with thin black strokes. */
    private fun shadowedPage() = IntArray(w * h) { i ->
        val paper = 230 - (i % w) * 110 / w
        grey(if (i / w % 12 < 2 && i % w % 9 < 5) paper / 5 else paper)
    }

    @Test fun `clean evens out shadows and keeps ink dark`() {
        val px = shadowedPage().also { PageCleaner.apply(PageLook.CLEAN, it, w, h) }
        for (x in listOf(8, 197, 386)) { // columns between strokes
            assertTrue("paper at $x", PageCleaner.luma(px[150 * w + x / 9 * 9 + 7]) > 245)
            assertTrue("ink at $x", PageCleaner.luma(px[144 * w + x / 9 * 9 + 2]) < 60)
        }
    }

    @Test fun `clean does not bleach a dark photo`() {
        val px = IntArray(w * h) { grey(if (it % w in 100..299 && it / w in 50..249) 60 else 220) }
        PageCleaner.apply(PageLook.CLEAN, px, w, h)
        assertTrue(PageCleaner.luma(px[150 * w + 200]) < 130)
        assertTrue(PageCleaner.luma(px[20 * w + 20]) > 245)
    }

    @Test fun `black and white packs to one bit per pixel`() {
        val px = shadowedPage().also { PageCleaner.apply(PageLook.BLACK_WHITE, it, w, h) }
        assertTrue(px.all { it == PageCleaner.WHITE || it == PageCleaner.BLACK })
        val row = IntArray(10) { if (it == 1 || it == 9) PageCleaner.BLACK else PageCleaner.WHITE }
        assertEquals(listOf(0b10111111, 0b10000000), PageCleaner.packBits(row, 10, 1).map { it.toInt() and 255 })
    }
}
