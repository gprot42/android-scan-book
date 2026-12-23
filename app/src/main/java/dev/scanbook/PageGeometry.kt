package dev.scanbook

import kotlin.math.hypot
import kotlin.math.max

/** A position in the upright camera image, 0..1 on both axes. */
data class Pt(val x: Float, val y: Float)

/**
 * The outline of the open book: three points along the top edge and three along the bottom.
 * Splitting at the spine gives each page its own perspective correction.
 */
data class BookOutline(val points: List<Pt>) {
    init { require(points.size == 6) }

    /** Page corners, each as top-left, top-right, bottom-right, bottom-left. */
    fun quads(split: Boolean): List<List<Pt>> {
        val (tl, tm, tr) = points.subList(0, 3)
        val (bl, bm, br) = points.subList(3, 6)
        return if (split) listOf(listOf(tl, tm, bm, bl), listOf(tm, tr, br, bm))
        else listOf(listOf(tl, tr, br, bl))
    }

    /** Moves one point, never letting it cross its neighbours (which would fold the page over). */
    fun move(index: Int, to: Pt): BookOutline {
        val row = index / 3 * 3
        val left = if (index > row) points[index - 1].x + GAP else 0f
        val right = if (index < row + 2) points[index + 1].x - GAP else 1f
        val y = if (row == 0) to.y.coerceIn(0f, points.drop(3).minOf { it.y } - GAP)
        else to.y.coerceIn(points.take(3).maxOf { it.y } + GAP, 1f)
        val moved = Pt(to.x.coerceIn(left, max(left, right)), y)
        return BookOutline(points.mapIndexed { i, p -> if (i == index) moved else p })
    }

    fun encode() = points.joinToString(";") { "${it.x},${it.y}" }

    companion object {
        const val GAP = 0.05f
        val DEFAULT = BookOutline(
            listOf(Pt(.06f, .12f), Pt(.5f, .12f), Pt(.94f, .12f), Pt(.06f, .88f), Pt(.5f, .88f), Pt(.94f, .88f)),
        )

        fun decode(s: String?): BookOutline = runCatching {
            BookOutline(s!!.split(";").map { p -> p.split(",").map(String::toFloat).let { (x, y) -> Pt(x, y) } })
        }.getOrDefault(DEFAULT)
    }
}

/** Maps an upright position to sensor pixels, where the raw image needs [rotation] degrees clockwise to be upright. */
fun uprightToRaw(p: Pt, rotation: Int, rawWidth: Int, rawHeight: Int): Pt {
    val (x, y) = when (rotation) {
        90 -> p.y to 1 - p.x
        180 -> 1 - p.x to 1 - p.y
        270 -> 1 - p.y to p.x
        else -> p.x to p.y
    }
    return Pt(x * rawWidth, y * rawHeight)
}

/** Output size of a flattened page: the longer of each pair of opposite edges. */
fun pageSize(quad: List<Pt>): Pair<Int, Int> {
    fun d(a: Pt, b: Pt) = hypot(a.x - b.x, a.y - b.y)
    val (tl, tr, br, bl) = quad
    return max(d(tl, tr), d(bl, br)).toInt().coerceAtLeast(1) to max(d(tl, bl), d(tr, br)).toInt().coerceAtLeast(1)
}
