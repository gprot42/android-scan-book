package dev.scanbook

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

data class SavedPdf(val uri: Uri, val name: String, val pages: Int)

/** The newest PDF this app has saved. Android only shows an app its own downloads. */
fun lastPdf(context: Context): Pair<Uri, String>? = context.contentResolver.query(
    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
    arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME),
    "${MediaStore.Downloads.MIME_TYPE} = ? AND ${MediaStore.Downloads.OWNER_PACKAGE_NAME} = ?",
    arrayOf("application/pdf", context.packageName),
    "${MediaStore.Downloads._ID} DESC",
)?.use {
    if (!it.moveToFirst()) null
    else ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, it.getLong(0)) to it.getString(1)
}

/** Saves the pages as one PDF in Download/ScanBook. */
fun exportPdf(context: Context, pages: List<File>, look: PageLook, onPage: (Int) -> Unit): SavedPdf {
    val name = "Book ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss"))}.pdf"
    val resolver = context.contentResolver
    val uri = resolver.insert(
        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
        ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/ScanBook")
            put(MediaStore.Downloads.IS_PENDING, 1)
        },
    ) ?: throw IOException("Could not create the PDF")
    try {
        val stream = resolver.openOutputStream(uri) ?: throw IOException("Could not open the PDF")
        stream.buffered(1 shl 16).use { out ->
            PdfWriter(out).use { pdf ->
                pages.forEachIndexed { i, page ->
                    onPage(i + 1)
                    if (look == PageLook.ORIGINAL) pdf.addOriginal(page) else pdf.addCleaned(page, look, context.cacheDir)
                }
            }
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
    } catch (e: Throwable) {
        resolver.delete(uri, null, null)
        throw e
    }
    return SavedPdf(uri, name, pages.size)
}

private fun PdfWriter.addOriginal(page: File) {
    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(page.path, size)
    if (size.outWidth <= 0) throw IOException("Unreadable page ${page.name}")
    addJpeg(page, size.outWidth, size.outHeight)
}

private fun PdfWriter.addCleaned(page: File, look: PageLook, cacheDir: File) {
    val bitmap = loadPage(page, look, sampleSize = 1, keepPixels = look == PageLook.BLACK_WHITE)
        ?: throw IOException("Unreadable page ${page.name}")
    val (image, pixels) = bitmap
    try {
        if (pixels != null) {
            addBlackWhite(PageCleaner.packBits(pixels, image.width, image.height), image.width, image.height)
        } else {
            val tmp = File(cacheDir, "cleaned.jpg")
            try {
                tmp.outputStream().use {
                    if (!image.compress(Bitmap.CompressFormat.JPEG, 85, it)) throw IOException("Could not save page")
                }
                addJpeg(tmp, image.width, image.height)
            } finally {
                tmp.delete()
            }
        }
    } finally {
        image.recycle()
    }
}

/** A stored page with [look] applied, plus the pixels if asked for. Null if the file can't be read. */
fun loadPage(page: File, look: PageLook, sampleSize: Int, keepPixels: Boolean = false): Pair<Bitmap, IntArray?>? {
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize; inMutable = true }
    val bitmap = BitmapFactory.decodeFile(page.path, options) ?: return null
    if (look == PageLook.ORIGINAL) return bitmap to null
    val (w, h) = bitmap.width to bitmap.height
    val px = IntArray(w * h)
    bitmap.getPixels(px, 0, w, 0, 0, w, h)
    PageCleaner.apply(look, px, w, h)
    if (!keepPixels) bitmap.setPixels(px, 0, w, 0, 0, w, h)
    return bitmap to px.takeIf { keepPixels }
}
