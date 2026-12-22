package com.office.app.ui.notes

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.office.app.data.Note
import com.office.app.data.NoteStore
import com.office.app.tools.PdfOps
import com.office.app.ui.ink.InkPage
import com.office.app.ui.ink.InkRender
import com.office.app.ui.ink.PageSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.UUID

/** The PDF pages and pictures of one note, read when they are needed. */
class NoteFiles(private val dir: File) : PageSource, Closeable {

    private val renderers = HashMap<String, PdfRenderer?>()
    private var closed = false

    @Synchronized
    override fun drawPdf(page: InkPage, into: Bitmap, toPixels: Matrix) {
        val ref = page.pdf ?: return
        if (closed) return
        val renderer = renderers.getOrPut(ref.file) {
            runCatching { PdfRenderer(ParcelFileDescriptor.open(File(dir, "pdf/${ref.file}"), ParcelFileDescriptor.MODE_READ_ONLY)) }.getOrNull()
        } ?: return
        if (ref.page !in 0 until renderer.pageCount) return
        renderer.openPage(ref.page).use { it.render(into, null, toPixels, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
    }

    private val pictures = object : LruCache<String, Bitmap>(PICTURE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    override fun image(name: String): Bitmap? = pictures.get(name) ?: runCatching { BitmapFactory.decodeFile(File(dir, "media/$name").path) }.getOrNull()?.also { pictures.put(name, it) }

    @Synchronized
    override fun close() {
        closed = true
        renderers.values.forEach { runCatching { it?.close() } }
        renderers.clear()
    }

    companion object {
        private const val PICTURE_BYTES = 64 * 1024 * 1024

        /** No picture needs more pixels than this on a page. */
        private const val PICTURE_SIDE = 2400

        /** Copies a picture into the note, upright and not larger than useful. Returns its name and size in pixels. */
        suspend fun addPicture(context: Context, mediaDir: File, uri: Uri): Triple<String, Int, Int>? = withContext(Dispatchers.IO) {
            val bitmap = runCatching { PdfOps.decodeImage(context, uri, PICTURE_SIDE) }.getOrNull() ?: return@withContext null
            val name = UUID.randomUUID().toString() + if (bitmap.hasAlpha()) ".png" else ".jpg"
            mediaDir.mkdirs()
            val file = File(mediaDir, name)
            val done = runCatching {
                file.outputStream().use { bitmap.compress(if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, it) }
            }.getOrDefault(false)
            if (done) Triple(name, bitmap.width, bitmap.height) else { file.delete(); null }
        }
    }
}

/** Small pictures of the first pages of notes, kept until a note changes. */
class NoteCovers(private val store: NoteStore) {
    private val memory = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val worker = Dispatchers.IO.limitedParallelism(2)

    fun ready(note: Note): Bitmap? = memory.get(note.id + note.modified)

    suspend fun cover(note: Note): Bitmap? = ready(note) ?: withContext(worker) {
        val file = store.cover(note.id)
        val stamp = File(file.path + ".for")
        val kept = if (runCatching { stamp.readText() }.getOrNull() == note.modified.toString()) runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull() else null
        val bitmap = kept ?: runCatching {
            val page = note.pages.first()
            NoteFiles(store.dir(note.id)).use { files -> InkRender.page(page, store.readPage(note.id, page.id), files, WIDTH) }.also { b ->
                file.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                stamp.writeText(note.modified.toString())
            }
        }.getOrNull()
        bitmap?.also { memory.put(note.id + note.modified, it) }
    }

    private companion object {
        const val WIDTH = 420
    }
}
