package com.office.app.ui.pdf

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.office.app.ui.ink.InkDocument
import com.office.app.ui.ink.InkEditor
import com.office.app.ui.ink.InkPage
import com.office.app.ui.ink.InkPlace
import com.office.app.ui.ink.InkSettings
import com.office.app.ui.ink.PageSource
import com.office.app.ui.ink.PdfPages
import com.office.app.ui.ink.PdfRef
import com.office.core.ink.InkItem
import com.office.core.ink.Paper
import com.office.core.ink.PaperStyle
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** What was written last could not be put into the file, so there is nothing complete to save. */
class InkNotWritten : IllegalStateException()

/** Ink the pens may change. The rest of what was put on a page only shows through under them. */
internal val AnnotationInfo.writable: Boolean get() = ink != null && !locked

/**
 * Writing on a PDF with the pens of the notes. The handwriting in the file lies on its pages as strokes that can be
 * rubbed out, moved and recoloured; new strokes go into the file as [Writing]s. Called on the main thread, but for
 * the pictures of the pages.
 */
class PdfPen(
    file: File,
    private val sizes: List<Pair<Int, Int>>,
    /** What is on the pages of the file besides their contents. */
    marks: List<AnnotationInfo>,
    settings: InkSettings,
) : PageSource, Closeable {

    private val pdf = PdfPages(file)
    private val marks = marks.groupBy { it.page }

    /** As in the reader, all pages are equally wide on the screen, and a pen writes equally thick on them. */
    private val pages = sizes.map { it.first }.sorted().let { widths -> (widths.getOrNull(widths.size / 2) ?: 595).coerceIn(300, 1000) }.let { usual ->
        sizes.mapIndexed { i, (w, h) ->
            val k = usual / w.coerceAtLeast(1).toFloat()
            InkPage("$i", usual.toFloat(), h.coerceAtLeast(1) * k, Paper(PaperStyle.BLANK), PdfRef("", i))
        }
    }

    /** The ink annotations of the pages that were looked at, with the strokes they hold. */
    private val groups = ConcurrentHashMap<Int, List<InkGroup>>()

    /** What the file has on a page: the very list that was read or last written. */
    private val written = ConcurrentHashMap<String, List<InkItem>>()

    val doc = InkDocument(pages, load = { page -> read(page) })
    val editor = InkEditor(doc, settings, strokesOnly = true)

    /** There is writing the file does not have yet. */
    var unsaved by mutableStateOf(false)
        private set

    /** The last attempt to write into the file did not work. */
    var failed by mutableStateOf(false)
        internal set

    /** Pages the file does not have as they are here, for whoever shows them meanwhile. */
    var ahead: Map<Int, MarkInk> by mutableStateOf(emptyMap())
        private set

    /** Told after every change. */
    var onChange: () -> Unit = {}

    /** Where the user is on the pages while nobody shows them. */
    internal var place = InkPlace()

    /** The state of the file this belongs to. */
    internal var base = 0

    /** Which time the pens are out: all that is written in one go is one step to undo in the reader. */
    internal var visit = 0
        private set

    /** Annotations made in this visit, which take in the strokes that follow. */
    private val open = HashSet<String>()

    init { doc.onUnsaved = { refresh(); onChange() } }

    private fun read(page: InkPage): List<InkItem> {
        val i = page.pdf!!.page
        val found = marks[i].orEmpty().filter { it.writable }.map { InkGroup(it.id, it.index, it.ink!!.on(page.width, page.height)) }
        groups[i] = found
        return found.flatMap { it.strokes }.also { written[page.id] = it }
    }

    /** The pens are taken out again. */
    internal fun enter(visit: Int) {
        this.visit = visit
        open.clear()
    }

    private fun changed(): Map<String, List<InkItem>> = doc.snapshot().filter { (id, items) -> written[id] !== items }

    private fun refresh() {
        unsaved = changed().isNotEmpty()
        if (!unsaved && ahead.isNotEmpty()) ahead = emptyMap()
    }

    /** Has [ahead] show what there is now. */
    internal fun lookAhead() {
        ahead = changed().entries.associate { (id, items) -> id.toInt() to pages[id.toInt()].let { MarkInk(items.strokes(), it.width, it.height, own = true) } }
    }

    /** Strokes on their way into the file. */
    internal inner class Writing(private val contents: Map<InkPage, List<InkItem>>) {
        private val after = HashMap<Int, List<InkGroup>>()

        fun into(doc: PDDocument) {
            for ((page, items) in contents) {
                val i = page.pdf!!.page
                after[i] = PdfInk.write(doc, i, page.width, page.height, groups[i].orEmpty(), items.strokes(), open)
            }
        }

        /** The file has them now. */
        fun done() {
            groups += after
            contents.forEach { (page, items) -> written[page.id] = items }
            refresh()
            if (ahead.isNotEmpty()) lookAhead()
        }
    }

    /** What has to be written now, or null when the file has everything. */
    internal fun take(): Writing? = changed().takeIf { it.isNotEmpty() }?.let { c -> Writing(c.mapKeys { (id, _) -> pages[id.toInt()] }) }

    /** Opens the file, which may be replaced afterwards. */
    fun open() { pdf.open() }

    override fun drawPdf(page: InkPage, into: Bitmap, toPixels: Matrix) {
        val i = page.pdf!!.page
        val k = page.width / sizes[i].first.coerceAtLeast(1)
        pdf.draw(i, into, Matrix(toPixels).apply { preScale(k, k) })
        val under = marks[i].orEmpty().filter { !it.writable && !it.inPage }
        if (under.isEmpty()) return
        val m = FloatArray(9).also(toPixels::getValues)
        val scale = m[Matrix.MSCALE_X]
        val canvas = android.graphics.Canvas(into).apply { translate(m[Matrix.MTRANS_X], m[Matrix.MTRANS_Y]) }
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(canvas), Size(page.width * scale, page.height * scale)) {
            under.forEach { drawMark(it, k * scale) }
        }
    }

    override fun close() = pdf.close()
}
