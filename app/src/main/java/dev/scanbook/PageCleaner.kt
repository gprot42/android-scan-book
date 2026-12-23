package dev.scanbook

import kotlin.math.max
import kotlin.math.min

enum class PageLook { ORIGINAL, CLEAN, BLACK_WHITE }

/** Page clean-up on ARGB pixels, in place. */
object PageCleaner {
    fun apply(look: PageLook, px: IntArray, w: Int, h: Int) {
        if (look == PageLook.ORIGINAL) return
        whitenPaper(px, w, h)
        sharpen(px, w, h)
        if (look == PageLook.BLACK_WHITE) {
            for (i in px.indices) px[i] = if (luma(px[i]) < INK) BLACK else WHITE
        }
    }

    /** One bit per pixel, 1 = white, each row padded to a whole byte: PDF's layout for 1-bit images. */
    fun packBits(px: IntArray, w: Int, h: Int): ByteArray {
        val stride = (w + 7) / 8
        val out = ByteArray(stride * h)
        for (y in 0 until h) for (x in 0 until w) {
            if (px[y * w + x] == WHITE) {
                val i = y * stride + x / 8
                out[i] = (out[i].toInt() or (0x80 shr (x % 8))).toByte()
            }
        }
        return out
    }

    fun luma(c: Int) = ((c shr 16 and 255) * 77 + (c shr 8 and 255) * 150 + (c and 255) * 29) shr 8

    /**
     * Estimates the colour of the bare paper across the page, then divides by it. That removes
     * shadows and colour casts together. The estimate has a floor, so dark photos stay dark.
     */
    private fun whitenPaper(px: IntArray, w: Int, h: Int) {
        val cell = max(4, max(w, h) / 48)
        val cols = (w + cell - 1) / cell
        val rows = (h + cell - 1) / cell
        val histogram = IntArray(256)
        val step = max(1, cell / 16)
        val paper = Array(3) { channel ->
            val shift = 16 - 8 * channel
            var grid = IntArray(cols * rows) { i ->
                histogram.fill(0)
                var n = 0
                for (y in i / cols * cell until min(h, (i / cols + 1) * cell) step step) {
                    for (x in i % cols * cell until min(w, (i % cols + 1) * cell) step step) {
                        histogram[px[y * w + x] shr shift and 255]++; n++
                    }
                }
                percentile(histogram, n, 0.85)
            }
            grid = neighbours(grid, cols, rows) { a, b -> max(a, b) } // bridges solid text and headings
            histogram.fill(0)
            grid.forEach { histogram[it]++ }
            val floor = max(1, percentile(histogram, grid.size, 0.8) * 55 / 100)
            for (i in grid.indices) grid[i] = max(grid[i], floor)
            repeat(2) { grid = smooth(grid, cols, rows) }
            grid
        }
        val level = IntArray(3)
        for (y in 0 until h) {
            val gy = ((y + .5f) / cell - .5f).coerceIn(0f, rows - 1f)
            val y0 = gy.toInt(); val y1 = min(y0 + 1, rows - 1); val fy = ((gy - y0) * 256).toInt()
            for (x in 0 until w) {
                val gx = ((x + .5f) / cell - .5f).coerceIn(0f, cols - 1f)
                val x0 = gx.toInt(); val x1 = min(x0 + 1, cols - 1); val fx = ((gx - x0) * 256).toInt()
                val c = px[y * w + x]
                for (k in 0..2) {
                    val g = paper[k]
                    val top = g[y0 * cols + x0] * (256 - fx) + g[y0 * cols + x1] * fx
                    val bottom = g[y1 * cols + x0] * (256 - fx) + g[y1 * cols + x1] * fx
                    val bg = max(1, (top * (256 - fy) + bottom * fy) shr 16)
                    val v = (c shr (16 - 8 * k) and 255) * 255 / bg
                    // Stretched a little so paper is pure white and ink is properly dark.
                    level[k] = ((v - 25) * 255 / 210).coerceIn(0, 255)
                }
                px[y * w + x] = OPAQUE or (level[0] shl 16) or (level[1] shl 8) or level[2]
            }
        }
    }

    /** Adds back the difference from a 3x3 blur of the brightness, which leaves colours alone. */
    private fun sharpen(px: IntArray, w: Int, h: Int) {
        if (w < 3 || h < 3) return
        // Three rows of original brightness, because the pixels above are already overwritten.
        val rows = Array(3) { r -> IntArray(w) { luma(px[r * w + it]) } }
        for (y in 1 until h - 1) {
            val a = rows[(y - 1) % 3]; val b = rows[y % 3]; val c = rows[(y + 1) % 3]
            if (y > 1) for (x in 0 until w) c[x] = luma(px[(y + 1) * w + x])
            for (x in 1 until w - 1) {
                val sum = a[x - 1] + a[x] + a[x + 1] + b[x - 1] + b[x] + b[x + 1] + c[x - 1] + c[x] + c[x + 1]
                val d = (b[x] * 9 - sum) * 7 / 90
                if (d == 0) continue
                val p = px[y * w + x]
                px[y * w + x] = OPAQUE or
                    (((p shr 16 and 255) + d).coerceIn(0, 255) shl 16) or
                    (((p shr 8 and 255) + d).coerceIn(0, 255) shl 8) or
                    ((p and 255) + d).coerceIn(0, 255)
            }
        }
    }

    private fun percentile(histogram: IntArray, n: Int, p: Double): Int {
        var left = (n * p).toInt()
        for (v in 0..255) { left -= histogram[v]; if (left < 0) return v }
        return 255
    }

    private inline fun neighbours(g: IntArray, cols: Int, rows: Int, combine: (Int, Int) -> Int) =
        IntArray(g.size) { i ->
            var v = g[i]
            for (y in max(0, i / cols - 1)..min(rows - 1, i / cols + 1)) {
                for (x in max(0, i % cols - 1)..min(cols - 1, i % cols + 1)) v = combine(v, g[y * cols + x])
            }
            v
        }

    private fun smooth(g: IntArray, cols: Int, rows: Int) = IntArray(g.size) { i ->
        var sum = 0; var n = 0
        for (y in max(0, i / cols - 1)..min(rows - 1, i / cols + 1)) {
            for (x in max(0, i % cols - 1)..min(cols - 1, i % cols + 1)) { sum += g[y * cols + x]; n++ }
        }
        sum / n
    }

    private const val INK = 150
    private const val OPAQUE = 0xFF shl 24
    const val WHITE = -1
    const val BLACK = OPAQUE
}
