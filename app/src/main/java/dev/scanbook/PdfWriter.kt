package dev.scanbook

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.OutputStream
import java.util.Locale
import java.util.zip.DeflaterOutputStream

/**
 * Minimal image-only PDF writer. JPEGs are copied in as they are, so memory use stays flat and
 * the file is no bigger than its photos. (android.graphics.pdf.PdfDocument re-encodes pages
 * losslessly and holds them all in memory, which fails on a whole book.)
 */
class PdfWriter(private val out: OutputStream) : Closeable {
    private var position = 0L
    private val offsets = sortedMapOf<Int, Long>()
    private val pageIds = mutableListOf<Int>()
    private var nextId = 3 // 1 = catalog, 2 = page tree

    init { text("%PDF-1.4\n%\u00e2\u00e3\u00cf\u00d3\n") }

    fun addJpeg(jpeg: File, width: Int, height: Int) =
        addPage(width, height, "/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter/DCTDecode", jpeg.length()) {
            jpeg.inputStream().use { it.copyTo(out) }
        }

    /** [bits] as made by [PageCleaner.packBits]. Far smaller than a JPEG, and crisper for text. */
    fun addBlackWhite(bits: ByteArray, width: Int, height: Int) {
        val packed = ByteArrayOutputStream().also { DeflaterOutputStream(it).use { z -> z.write(bits) } }
        addPage(width, height, "/ColorSpace/DeviceGray/BitsPerComponent 1/Filter/FlateDecode", packed.size().toLong()) {
            packed.writeTo(out)
            packed.size().toLong()
        }
    }

    private fun addPage(width: Int, height: Int, format: String, length: Long, writeImage: () -> Long) {
        val scale = LONG_SIDE_PT / maxOf(width, height)
        val w = "%.2f".format(Locale.ROOT, width * scale)
        val h = "%.2f".format(Locale.ROOT, height * scale)
        val page = nextId++
        val content = nextId++
        val image = nextId++
        pageIds += page

        obj(page) {
            text("<</Type/Page/Parent 2 0 R/MediaBox[0 0 $w $h]/Contents $content 0 R/Resources<</XObject<</I $image 0 R>>>>>>")
        }
        val draw = "q $w 0 0 $h 0 0 cm /I Do Q"
        obj(content) { text("<</Length ${draw.length}>>\nstream\n$draw\nendstream") }
        obj(image) {
            text("<</Type/XObject/Subtype/Image/Width $width/Height $height$format/Length $length>>\nstream\n")
            position += writeImage()
            text("\nendstream")
        }
    }

    /** Writes the index. The underlying stream is left for the caller to close. */
    override fun close() {
        obj(1) { text("<</Type/Catalog/Pages 2 0 R>>") }
        obj(2) { text("<</Type/Pages/Count ${pageIds.size}/Kids[${pageIds.joinToString(" ") { "$it 0 R" }}]>>") }
        val xref = position
        text("xref\n0 $nextId\n0000000000 65535 f \n")
        offsets.values.forEach { text("%010d 00000 n \n".format(Locale.ROOT, it)) }
        text("trailer\n<</Size $nextId/Root 1 0 R>>\nstartxref\n$xref\n%%EOF\n")
        out.flush()
    }

    private inline fun obj(id: Int, body: () -> Unit) {
        offsets[id] = position
        text("$id 0 obj\n")
        body()
        text("\nendobj\n")
    }

    private fun text(s: String) {
        val bytes = s.toByteArray(Charsets.ISO_8859_1)
        out.write(bytes)
        position += bytes.size
    }

    private companion object { const val LONG_SIDE_PT = 842f } // A4 height
}
