package com.office.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import com.office.app.export.SheetColors
import com.office.app.export.SheetPainter
import com.office.app.export.SheetScale
import com.office.app.ui.slides.SlideRenderer
import com.office.core.odf.OfficeReaders
import com.office.core.FileKind
import com.office.core.csv.Csv
import com.office.core.formula.FormulaEngine
import com.office.core.text.MarkdownCodec
import com.office.core.text.ParagraphStyle
import com.office.core.text.PlainTextCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest

/** First-page previews for the home screen, cached on disk and in memory. */
class ThumbnailStore(context: Context, private val files: FileRepository) {

    private val dir = File(context.cacheDir, "thumbs").apply { mkdirs() }
    private val memory = LruCache<String, Bitmap>(24)
    private val permits = Semaphore(2)

    /** Files without a picture (damaged, with a password, too big); they are not read again each time they are shown. */
    private val without = java.util.Collections.synchronizedSet(HashSet<String>())

    /** The file left the list: nothing of it stays behind. */
    fun forget(uri: Uri) {
        val name = hash(uri.toString()).take(20) + "-"
        memory.snapshot().keys.filter { it.startsWith(name) }.forEach { memory.remove(it) }
        dir.listFiles { f -> f.name.startsWith(name) }.orEmpty().forEach { it.delete() }
    }

    private fun hash(text: String) = MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    /** What the picture of this version of the file is called: the file first, then what changes with its content. */
    private fun key(file: RecentFile): String {
        val modified = if (file.uri.scheme == "file") file.uri.path?.let { File(it).lastModified() } else null
        return hash(file.uri.toString()).take(20) + "-" + hash("${file.size}|${file.saved}|$modified|${file.kind}").take(10)
    }

    suspend fun get(file: RecentFile): Bitmap? = withContext(Dispatchers.IO) {
        val k = key(file)
        memory.get(k)?.let { return@withContext it }
        if (k in without) return@withContext null
        // A file of an online drive is not fetched for its picture; the drive has one.
        val away = files.isAway(file.uri)
        permits.withPermit {
            val cached = File(dir, "$k.png")
            val bmp = memory.get(k)
                ?: (if (cached.exists()) runCatching { BitmapFactory.decodeFile(cached.path) }.getOrNull() else null)
                ?: runCatching { if (away) files.onlinePicture(file.uri, WIDTH) else render(file) }.getOrNull()?.also { keep(it, cached) }
            if (bmp != null) memory.put(k, bmp) else if (!away) without += k
            bmp
        }
    }

    /** Puts the picture in place when it is complete and lets those of older versions and of long unused files go. */
    private fun keep(bmp: Bitmap, target: File) {
        runCatching {
            val new = File.createTempFile("new", ".tmp", dir)
            try {
                new.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
                new.renameTo(target)
            } finally {
                new.delete()
            }
            val all = dir.listFiles().orEmpty()
            val same = target.name.substringBefore('-') + "-"
            all.filter { it != target && it.name.startsWith(same) || '-' !in it.name }.forEach { it.delete() }
            all.sortedByDescending { it.lastModified() }.drop(MAX_FILES).forEach { it.delete() }
        }
    }

    private fun render(file: RecentFile): Bitmap? {
        if ((file.size ?: 0L) > MAX_BYTES) return null
        return when (file.kind) {
            FileKind.PDF -> pdf(file)
            FileKind.PRESENTATION -> {
                val pres = OfficeReaders.presentation(ByteArrayInputStream(bytes(file)))
                pres.slides.firstOrNull()?.let { SlideRenderer.thumbnail(pres, it, WIDTH) }
            }
            FileKind.SPREADSHEET, FileKind.CSV -> sheet(file)
            FileKind.EBOOK -> {
                // The cover picture, when the book names one.
                val book = com.office.core.epub.Epub.read(bytes(file))
                book.coverPath?.let(book::resource)?.let { data ->
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= WIDTH) sample *= 2
                    BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
                }
            }
            FileKind.ARCHIVE -> null
            else -> document(file)
        }
    }

    private fun bytes(file: RecentFile): ByteArray =
        files.openInput(file.uri).use { it.readBytes() }

    private fun page(): Pair<Bitmap, Canvas> {
        val bmp = Bitmap.createBitmap(WIDTH, (WIDTH * 1.414f).toInt(), Bitmap.Config.ARGB_8888)
        return bmp to Canvas(bmp).apply { drawColor(Color.WHITE) }
    }

    private fun pdf(file: RecentFile): Bitmap? {
        return files.openDescriptor(file.uri).use {
            PdfRenderer(it).use { r ->
                if (r.pageCount == 0) return null
                r.openPage(0).use { p ->
                    val bmp = Bitmap.createBitmap(WIDTH, (WIDTH.toFloat() * p.height / p.width).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }
    }

    private fun document(file: RecentFile): Bitmap {
        val data = bytes(file)
        val doc = when (file.kind) {
            FileKind.DOCUMENT -> OfficeReaders.document(ByteArrayInputStream(data))
            FileKind.MARKDOWN -> MarkdownCodec.read(data)
            else -> PlainTextCodec.read(data)
        }
        val (bmp, canvas) = page()
        val margin = WIDTH * 0.09f
        var y = margin
        val width = (WIDTH - 2 * margin).toInt()
        for (p in doc.paragraphs.take(40)) {
            val text = doc.readableText(p)
            val size = when (p.style) {
                ParagraphStyle.TITLE -> 22f
                ParagraphStyle.HEADING1 -> 17f
                ParagraphStyle.HEADING2 -> 15f
                ParagraphStyle.HEADING3 -> 13f
                else -> 10f
            }
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size
                color = Color.rgb(40, 40, 40)
                if (p.style != ParagraphStyle.NORMAL) typeface = Typeface.DEFAULT_BOLD
            }
            val layout = StaticLayout.Builder.obtain(if (text.isEmpty()) " " else text, 0, maxOf(1, text.length), paint, width).build()
            canvas.save(); canvas.translate(margin, y); layout.draw(canvas); canvas.restore()
            y += layout.height + size * 0.4f
            if (y > bmp.height - margin) break
        }
        return bmp
    }

    private fun sheet(file: RecentFile): Bitmap {
        val data = bytes(file)
        val wb = if (file.kind == FileKind.CSV) Csv.toWorkbook(Csv.parse(data)) else OfficeReaders.workbook(ByteArrayInputStream(data))
        val sheet = wb.sheets.getOrNull(wb.active)?.takeIf { it.state == null } ?: wb.sheets.firstOrNull { it.state == null } ?: wb.sheets.first()
        val painter = SheetPainter(wb, sheet, FormulaEngine(wb), SheetScale.PAPER, SheetColors.PAPER)
        val bmp = Bitmap.createBitmap(WIDTH, (WIDTH * 0.8f).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp).apply { drawColor(Color.WHITE) }
        // As many of the first columns as stay readable.
        var cols = 0
        var width = 0f
        while (cols <= painter.lastCol && width < 400f) width += painter.width(cols++)
        val shown = width.coerceIn(230f, 480f)
        while (width < shown && cols < 100) width += painter.width(cols++)
        val scale = WIDTH / shown
        canvas.scale(scale, scale)
        var y = 0f
        var row = 0
        while (y * scale < bmp.height && row < 500) {
            painter.drawRow(canvas, row, 0 until cols, 0f, y)
            y += painter.height(row++)
        }
        return bmp
    }

    private companion object {
        const val WIDTH = 320
        const val MAX_FILES = 200
        const val MAX_BYTES = 40L * 1024 * 1024
    }
}
