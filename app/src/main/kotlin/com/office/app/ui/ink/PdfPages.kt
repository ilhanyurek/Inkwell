package com.office.app.ui.ink

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.File

/** Draws the pages of a PDF file, from any thread, one at a time. The file may be replaced meanwhile: it goes on with the one it opened. */
class PdfPages(private val file: File) : Closeable {
    private var renderer: PdfRenderer? = null
    private var tried = false
    private var closed = false

    /** Opens the file now, before it can change. */
    @Synchronized
    fun open(): PdfPages {
        if (tried || closed) return this
        tried = true
        runCatching {
            val input = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try { renderer = PdfRenderer(input) } catch (e: Exception) { input.close(); throw e }
        }
        return this
    }

    /** @param toPixels leads from points of the page to pixels of the picture. */
    @Synchronized
    fun draw(page: Int, into: Bitmap, toPixels: Matrix) {
        open()
        val r = renderer ?: return
        if (page in 0 until r.pageCount) r.openPage(page).use { it.render(into, null, toPixels, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
    }

    @Synchronized
    override fun close() {
        closed = true
        runCatching { renderer?.close() }
        renderer = null
    }
}
