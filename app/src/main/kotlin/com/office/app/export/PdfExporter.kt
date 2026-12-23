package com.office.app.export

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import com.office.core.docx.DocxFormatting
import com.office.core.docx.DocxLayout
import com.office.core.docx.DocxWriter
import com.office.core.formula.FormulaEngine
import com.office.core.odf.Odf
import com.office.core.sheet.CellArea
import com.office.core.sheet.CellRef
import com.office.core.sheet.Sheet
import com.office.core.sheet.Workbook
import com.office.core.text.TextDocument
import com.office.core.zip.ZipPackage
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.Locale

/** Writes documents and sheets as PDF files with Android's own PdfDocument. */
object PdfExporter {

    private const val PAGE_W = 595
    private const val PAGE_H = 842
    private const val MARGIN = 56f

    /**
     * Writes a document as it is printed. [pkg] is the file it comes from, for its styles, pictures, headers and
     * paper; with [lines] it is a text file, whose paragraphs are single lines.
     */
    fun document(doc: TextDocument, out: OutputStream, pkg: ZipPackage? = null, lines: Boolean = false) {
        val pdf = PdfDocument()
        try {
            var pages = 0
            documentPages(doc, pkg, lines).draw { width, height, draw ->
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(width, height, ++pages).create())
                draw(page.canvas)
                pdf.finishPage(page)
            }
            pdf.writeTo(out)
        } finally {
            pdf.close()
        }
    }

    internal fun documentPages(doc: TextDocument, pkg: ZipPackage?, lines: Boolean = false, country: String = Locale.getDefault().country): DocumentPages {
        val word = pkg != null && !Odf.isOdf(pkg)
        val formatting = if (word) DocxFormatting(pkg) else DocxFormatting.ofNewDocument()
        return DocumentPages(DocxLayout(pkg, formatting).paper(doc, DocxWriter.paper(country), lines), formatting::spaceBetween, numbered = lines)
    }

    private fun drawFooter(c: Canvas, pageNo: Int, width: Int = PAGE_W, height: Int = PAGE_H) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 8f
            color = Color.rgb(140, 140, 140)
            textAlign = Paint.Align.CENTER
        }
        c.drawText(pageNo.toString(), width / 2f, height - MARGIN / 2, p)
    }

    /** Prints [sheets] one after another. Rows in [hidden] are left out. */
    fun sheets(workbook: Workbook, sheets: List<Sheet>, out: OutputStream, hidden: Set<Int> = emptySet()) {
        val pdf = PdfDocument()
        try {
            var pages = 0
            drawSheets(workbook, sheets, hidden) { width, height, draw ->
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(width, height, ++pages).create())
                draw(page.canvas)
                drawFooter(page.canvas, pages, width, height)
                pdf.finishPage(page)
            }
            if (pages == 0) pdf.finishPage(pdf.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, 1).create()))
            pdf.writeTo(out)
        } finally {
            pdf.close()
        }
    }

    /** Calls [page] for every page with its size in points and what draws it. */
    internal fun drawSheets(workbook: Workbook, sheets: List<Sheet>, hidden: Set<Int>, page: (Int, Int, (Canvas) -> Unit) -> Unit) {
        val engine = FormulaEngine(workbook)
        for (sheet in sheets) drawSheet(workbook, sheet, engine, hidden, page)
    }

    private val PRINT_AREA = Regex("""!(\$?[A-Z]{1,3}\$?\d+(?::\$?[A-Z]{1,3}\$?\d+)?)""")

    /** What is printed of a sheet: the areas chosen for that, or all cells with something in them or a frame around them. */
    private fun printAreas(workbook: Workbook, sheet: Sheet, painter: SheetPainter): List<CellArea> {
        val name = workbook.names.firstOrNull { it.scope == sheet.id && it.name.equals("_xlnm.Print_Area", ignoreCase = true) }
        name?.let { n -> PRINT_AREA.findAll(n.formula).mapNotNull { CellArea.parse(it.groupValues[1]) }.toList() }?.takeIf { it.isNotEmpty() }?.let { return it }
        var bottom = painter.lastRow
        var right = painter.lastCol
        for ((ref, style) in sheet.styles.entries) {
            if (style.borders == null && style.fill == null) continue
            // Files often format far more cells than they use.
            if (ref.row > painter.lastRow + 60 || ref.col > painter.lastCol + 20) continue
            if (ref.row > bottom) bottom = ref.row
            if (ref.col > right) right = ref.col
        }
        for (m in sheet.merged) if (painter.content(CellRef(m.top, m.left)) != null) { bottom = maxOf(bottom, m.bottom); right = maxOf(right, m.right) }
        return if (bottom < 0 || right < 0) emptyList() else listOf(CellArea(0, 0, bottom, right))
    }

    private fun drawSheet(workbook: Workbook, sheet: Sheet, engine: FormulaEngine, hidden: Set<Int>, page: (Int, Int, (Canvas) -> Unit) -> Unit) {
        // Lines between the cells help where the sheet has none of its own.
        val framed = sheet.styles.values.any { it.borders != null }
        val colors = SheetColors.PAPER.let { if (framed) SheetColors(it.background, it.text, null, it.error) else it }
        val painter = SheetPainter(workbook, sheet, engine, SheetScale.PAPER, colors)
        for (area in printAreas(workbook, sheet, painter)) {
            val cols = (area.left..minOf(area.right, maxOf(area.left, painter.lastCol + 20))).filter { painter.width(it) > 0 }
            val rows = (area.top..minOf(area.bottom, maxOf(area.top, painter.lastRow + 60))).filter { it !in hidden && painter.height(it) > 0 }
            if (cols.isEmpty() || rows.isEmpty()) continue
            val total = cols.sumOf { painter.width(it).toDouble() }.toFloat()
            val upright = PAGE_W - 2 * MARGIN
            val lying = PAGE_H - 2 * MARGIN
            val landscape = total > upright * 1.2f || sheet.extraXml.any { it.first == "pageSetup" && "\"landscape\"" in it.second }
            val pageW = if (landscape) PAGE_H else PAGE_W
            val pageH = if (landscape) PAGE_W else PAGE_H
            val usable = if (landscape) lying else upright
            // All columns go on one page as long as that stays readable.
            var scale = minOf(1f, usable / total)
            val bands = ArrayList<IntRange>()
            if (scale >= 0.5f) bands += cols.first()..cols.last() else {
                scale = 0.75f
                var from = cols.first()
                var width = 0f
                for (c in cols) {
                    val w = painter.width(c) * scale
                    if (width > 0 && width + w > usable) { bands += from until c; from = c; width = 0f }
                    width += w
                }
                bands += from..cols.last()
            }
            val room = pageH - 2 * MARGIN
            // Pinned rows are the headings of every page.
            val titles = (0 until sheet.frozenRows.coerceAtMost(20)).filter { it >= area.top && it !in hidden && painter.height(it) > 0 }
                .takeIf { t -> t.sumOf { painter.height(it).toDouble() } * scale < room * 0.3 } ?: emptyList()
            for (band in bands) {
                var i = 0
                while (i < rows.size) {
                    val shown = ArrayList<Int>()
                    if (i > 0) for (r in titles) if (r < rows[i]) shown += r
                    var height = shown.sumOf { painter.height(it).toDouble() }.toFloat()
                    val first = i
                    while (i < rows.size && (i == first || (height + painter.height(rows[i])) * scale <= room)) {
                        shown += rows[i]
                        height += painter.height(rows[i++])
                    }
                    page(pageW, pageH) { canvas ->
                        canvas.save()
                        canvas.translate(MARGIN, MARGIN)
                        canvas.scale(scale, scale)
                        if (colors.grid != null) frame(canvas, painter, band, height, colors.grid)
                        var y = 0f
                        for (r in shown) { painter.drawRow(canvas, r, band, 0f, y, area.left); y += painter.height(r) }
                        canvas.restore()
                    }
                }
            }
        }
    }

    /** The lines above the first row and left of the first column; the others come with the cells. */
    private fun frame(canvas: Canvas, painter: SheetPainter, cols: IntRange, height: Float, color: Int) {
        val paint = Paint().apply { this.color = color; strokeWidth = SheetScale.PAPER.line }
        canvas.drawLine(0f, 0f, cols.sumOf { painter.width(it).toDouble() }.toFloat(), 0f, paint)
        canvas.drawLine(0f, 0f, 0f, height, paint)
    }
}

/** Sends an existing PDF file to the system print dialog. */
fun printPdf(context: Context, file: File, jobName: String) {
    val manager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
    val adapter = object : PrintDocumentAdapter() {
        override fun onLayout(
            oldAttributes: PrintAttributes?,
            newAttributes: PrintAttributes?,
            cancellationSignal: CancellationSignal?,
            callback: LayoutResultCallback,
            extras: Bundle?,
        ) {
            if (cancellationSignal?.isCanceled == true) {
                callback.onLayoutCancelled()
                return
            }
            // Also the name of the file when it is printed into a PDF.
            val info = PrintDocumentInfo.Builder(if (jobName.endsWith(".pdf", ignoreCase = true)) jobName else "$jobName.pdf")
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                .build()
            callback.onLayoutFinished(info, true)
        }

        override fun onWrite(
            pages: Array<out PageRange>?,
            destination: ParcelFileDescriptor,
            cancellationSignal: CancellationSignal?,
            callback: WriteResultCallback,
        ) {
            try {
                FileInputStream(file).use { input ->
                    FileOutputStream(destination.fileDescriptor).use { output -> input.copyTo(output) }
                }
                callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) {
                callback.onWriteFailed(e.message)
            }
        }
    }
    manager.print(jobName, adapter, null)
}
