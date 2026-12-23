package dev.scanbook

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import java.io.File
import java.io.IOException

/**
 * Pages of the current book as JPEGs named "scan_side.jpg". They live in app storage, so an
 * interrupted book is still there on the next launch. Not thread safe: use from one worker.
 */
class PageStore(private val dir: File) {
    init { dir.mkdirs() }

    fun pages(): List<File> = dir.listFiles { f -> f.extension == "jpg" }.orEmpty().sortedBy { it.name }

    /** Cuts the pages out of one photo, flattens them and saves them. */
    fun addScan(jpeg: ByteArray, rotation: Int, quads: List<List<Pt>>) {
        val raw = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: throw IOException("Unreadable photo")
        val scan = (pages().lastOrNull()?.let(::scanNumber) ?: 0) + 1
        val written = mutableListOf<Pair<File, File>>()
        try {
            quads.forEachIndexed { side, quad ->
                val page = flatten(raw, quad.map { uprightToRaw(it, rotation, raw.width, raw.height) })
                val name = "%05d_%d".format(java.util.Locale.ROOT, scan, side)
                val tmp = File(dir, "$name.tmp")
                written += tmp to File(dir, "$name.jpg")
                try {
                    tmp.outputStream().use {
                        if (!page.compress(Bitmap.CompressFormat.JPEG, 88, it)) throw IOException("Could not save page")
                    }
                } finally {
                    page.recycle()
                }
            }
            // Renamed only once every page is on disk, so a scan is never half saved.
            written.forEach { (tmp, final) -> if (!tmp.renameTo(final)) throw IOException("Could not save page") }
        } catch (e: Throwable) {
            written.forEach { (tmp, final) -> tmp.delete(); final.delete() }
            throw e
        } finally {
            raw.recycle()
        }
    }

    fun removeLastScan() {
        val last = pages().lastOrNull()?.let(::scanNumber) ?: return
        pages().filter { scanNumber(it) == last }.forEach { it.delete() }
    }

    fun clear() = dir.listFiles().orEmpty().forEach { it.delete() }

    private fun scanNumber(f: File) = f.name.substringBefore('_').toInt()

    private fun flatten(raw: Bitmap, quad: List<Pt>): Bitmap {
        val (w, h) = pageSize(quad)
        val src = quad.flatMap { listOf(it.x, it.y) }.toFloatArray()
        val dst = floatArrayOf(0f, 0f, w.toFloat(), 0f, w.toFloat(), h.toFloat(), 0f, h.toFloat())
        val matrix = Matrix()
        if (!matrix.setPolyToPoly(src, 0, dst, 0, 4)) throw IOException("Page outline is not usable")
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(raw, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return out
    }
}
