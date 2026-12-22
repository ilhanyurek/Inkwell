package com.office.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.rendering.PDFRenderer
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Local tests run without Android's PDF engine. PDFBox takes its place here: it opens the file the renderer was given
 * and draws its pages, without annotations, as a device does. Use it with
 * `@Config(shadows = [PdfBoxRenderer::class, PdfBoxRenderer.Page::class])`.
 */
@Implements(PdfRenderer::class)
class PdfBoxRenderer {

    @Implements(PdfRenderer.Page::class)
    class Page {
        @RealObject
        private lateinit var page: PdfRenderer.Page

        @Implementation
        fun render(into: Bitmap, @Suppress("UNUSED_PARAMETER") clip: Rect?, transform: Matrix?, @Suppress("UNUSED_PARAMETER") mode: Int) {
            val handle = ReflectionHelpers.getField<Long>(page, "mNativePage")
            val doc = docs.getValue(handle / PAGES)
            val index = (handle % PAGES).toInt() - 1
            val canvas = Canvas(into)
            if (transform != null) canvas.concat(transform) else canvas.scale(into.width / page.width.toFloat(), into.height / page.height.toFloat())
            // PDFBox fills the page with the colour of the paint before it draws on it.
            val paper = Paint().apply { color = Color.WHITE }
            synchronized(doc) { PDFRenderer(doc).apply { setAnnotationsFilter { false } }.renderPageToGraphics(index, paper, canvas, 1f) }
        }
    }

    companion object {
        private const val PAGES = 100_000L
        private val docs = ConcurrentHashMap<Long, PDDocument>()
        private val count = AtomicLong()

        @JvmStatic
        @Implementation
        fun nativeCreate(fd: Int, @Suppress("UNUSED_PARAMETER") size: Long): Long {
            val doc = try {
                PDDocument.load(File("/proc/self/fd/$fd").readBytes())
            } catch (e: InvalidPasswordException) {
                throw SecurityException("password required or incorrect password", e)
            }
            return count.incrementAndGet().also { docs[it] = doc }
        }

        @JvmStatic
        @Implementation
        fun nativeClose(doc: Long) { docs.remove(doc)?.close() }

        @JvmStatic
        @Implementation
        fun nativeGetPageCount(doc: Long): Int = docs.getValue(doc).numberOfPages

        @JvmStatic
        @Implementation
        fun nativeOpenPageAndGetSize(doc: Long, index: Int, size: Point): Long {
            val page = docs.getValue(doc).getPage(index)
            val box = page.cropBox
            if (page.rotation % 180 == 0) size.set(box.width.toInt(), box.height.toInt()) else size.set(box.height.toInt(), box.width.toInt())
            return doc * PAGES + index + 1
        }

        @JvmStatic
        @Implementation
        fun nativeClosePage(@Suppress("UNUSED_PARAMETER") page: Long) = Unit
    }
}
