package com.office.app.ui.tools

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.text.format.Formatter
import android.util.LruCache
import com.office.app.R
import com.office.app.data.FileRepository
import com.office.app.data.safeFileName
import com.office.app.flavor.Flavor
import com.office.app.scan.OcrPdf
import com.office.app.tools.PdfOps
import com.office.app.ui.pdf.PdfLock
import com.office.app.ui.pdf.PdfLook
import com.office.app.ui.pdf.PdfTools
import com.office.core.FileKind
import com.office.core.doc.EncryptedFileException
import com.office.core.ppt.PptReader
import com.office.core.util.PageRanges
import com.office.core.util.TextDiff
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.IdentityHashMap

/** A file the user picked, with its display name and size. Picked again it is another one: it may have changed since. */
class Picked(val uri: Uri, val name: String, val size: Long?)

/** What a run produced, waiting to be saved. */
internal class Output(val files: List<File>, val note: String? = null) {
    val mime: String get() = files.map { mimeOf(it.name) }.distinct().singleOrNull() ?: "*/*"
}

internal sealed interface RunResult {
    class Files(val output: Output) : RunResult
    class Compare(val lines: List<TextDiff.Line>) : RunResult
    class Text(val text: String, val baseName: String) : RunResult
}

/** A failure with a translated message. */
internal class ToolError(val message0: Int, vararg val args: Any) : Exception()

/** [picked] has a password that is not known yet, or [wrong] when one was tried that does not open it. */
internal class LockedFile(val picked: Picked, val wrong: Boolean) : Exception()

internal const val MIME_PDF = "application/pdf"

internal fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    else -> FileKind.mimeOf(name) ?: "application/octet-stream"
}

/**
 * Copies of the picked files that the tools work with, named like them. PDFs with a password become readable; what is
 * made from them gets the protection of the original again.
 */
internal class WorkingCopies(private val files: FileRepository, private val dir: File) {

    class Copy(val file: File, val lock: PdfLock?, val original: File)

    private val copies = IdentityHashMap<Picked, Copy>()
    private val originals = IdentityHashMap<Picked, File>()
    private val passwords = IdentityHashMap<Picked, String>()
    private val turn = Mutex()
    private var number = 0

    /** To be used for [p] from now on; a wrong one is only noticed when the file is read. */
    fun unlock(p: Picked, password: String) { passwords[p] = password }

    /** Throws [LockedFile] when [p] needs a password. */
    suspend fun of(p: Picked): Copy = turn.withLock { copies[p] ?: withContext(Dispatchers.IO) { open(p) }.also { copies[p] = it } }

    /** The file as it is. */
    suspend fun original(p: Picked): File = turn.withLock { withContext(Dispatchers.IO) { fetch(p) } }

    /** Deletes the copies of all files but [chosen]. */
    suspend fun keep(chosen: List<Picked>) = turn.withLock {
        val gone = originals.keys.filter { p -> chosen.none { it === p } }
        val folders = gone.mapNotNull { copies.remove(it); passwords.remove(it); originals.remove(it)?.parentFile }
        if (folders.isNotEmpty()) withContext(Dispatchers.IO) { folders.forEach { it.deleteRecursively() } }
    }

    private fun fetch(p: Picked): File = originals[p]?.takeIf { it.exists() } ?: run {
        val f = File(File(dir, "in${number++}").apply { mkdirs() }, safeFileName(p.name))
        try {
            files.openInput(p.uri).use { input -> f.outputStream().use { input.copyTo(it) } }
        } catch (e: Exception) {
            f.delete()
            throw if (e is CancellationException) e else ToolError(R.string.error_cannot_open)
        }
        originals[p] = f
        f
    }

    private fun open(p: Picked): Copy {
        val original = fetch(p)
        if (!isPdf(original)) return Copy(original, null, original)
        val password = passwords[p].orEmpty()
        return try {
            PdfTools.load(original, password).use { doc ->
                val lock = PdfLock.of(doc, password) ?: return Copy(original, null, original)
                val readable = File(File(original.parentFile, "readable").apply { mkdirs() }, original.name)
                doc.isAllSecurityToBeRemoved = true
                PdfTools.saveInPlace(doc, readable)
                Copy(readable, lock, original)
            }
        } catch (_: InvalidPasswordException) {
            passwords.remove(p)
            throw LockedFile(p, wrong = password.isNotEmpty())
        } catch (_: IOException) {
            throw ToolError(R.string.tool_file_unreadable, p.name)
        }
    }

    companion object {
        /** Whether [file] says it is a PDF; some have a few bytes of something else in front. */
        fun isPdf(file: File): Boolean = file.inputStream().use { s ->
            val head = ByteArray(1024)
            var n = 0
            while (n < head.size) { val r = s.read(head, n, head.size - n); if (r < 0) break; n += r }
            String(head, 0, n, Charsets.ISO_8859_1).contains("%PDF-")
        }
    }
}

/** Small pictures of the pages of a readable PDF, made when they are looked at. */
internal class PageThumbs(private val file: File) {
    private val turn = Mutex()
    private val made = LruCache<Int, Bitmap>(80)
    private val dressed = File(file.parentFile, "dressed_${System.nanoTime()}.pdf")
    private var descriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    @Volatile private var closed = false

    suspend fun of(page: Int): Bitmap? = made[page] ?: withContext(Dispatchers.Main.immediate) {
        turn.withLock {
            val picture = made[page] ?: withContext(Dispatchers.IO) { runCatching { draw(page) }.getOrNull() }
            if (closed) release()
            picture?.also { made.put(page, it) }
        }
    }

    private fun draw(page: Int): Bitmap? {
        if (closed) return null
        val r = renderer ?: run {
            val shown = if (runCatching { PdfLook.forPictures(file, dressed) }.getOrDefault(false)) dressed else file
            val fd = ParcelFileDescriptor.open(shown, ParcelFileDescriptor.MODE_READ_ONLY)
            descriptor = fd
            PdfRenderer(fd).also { renderer = it }
        }
        return r.openPage(page).use { p ->
            val s = SIDE.toFloat() / maxOf(p.width, p.height)
            Bitmap.createBitmap((p.width * s).toInt().coerceAtLeast(1), (p.height * s).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
                it.eraseColor(android.graphics.Color.WHITE)
                p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
    }

    /** Lets the file go once the page that is being drawn is done. */
    fun close() {
        closed = true
        if (turn.tryLock()) try { release() } finally { turn.unlock() }
    }

    private fun release() {
        renderer?.close()
        renderer = null
        descriptor?.close()
        descriptor = null
        dressed.delete()
    }

    private companion object {
        const val SIDE = 360
    }
}

/** Tools whose result is a PDF that anyone may open; the others keep the password of the file they are used on. */
private val OPEN_RESULTS = setOf(ToolId.MERGE, ToolId.UNLOCK, ToolId.PROTECT)

/** Does what [tool] does to [inputs]. */
internal suspend fun runTool(
    context: Context,
    tool: ToolId,
    inputs: List<Picked>,
    o: Options,
    dir: File,
    pageCount: Int,
    copies: WorkingCopies,
    onProgress: (String) -> Unit,
): RunResult {
    val outDir = File(dir, "out-${System.nanoTime()}").apply { mkdirs() }
    val result = try {
        make(context, tool, inputs, o, outDir, pageCount, copies, onProgress)
    } catch (e: Exception) {
        withContext(Dispatchers.IO) { outDir.deleteRecursively() }
        throw e
    }
    if (result is RunResult.Files && tool !in OPEN_RESULTS && inputs.size == 1) {
        val lock = copies.of(inputs[0]).lock
        if (lock != null) withContext(Dispatchers.IO) {
            for (f in result.output.files) if (f.extension == "pdf") {
                val plain = File(outDir, f.name + ".plain")
                check(f.renameTo(plain))
                lock.write(plain, f)
                plain.delete()
            }
        }
    }
    return result
}

private suspend fun make(
    context: Context,
    tool: ToolId,
    inputs: List<Picked>,
    o: Options,
    outDir: File,
    pageCount: Int,
    copies: WorkingCopies,
    onProgress: (String) -> Unit,
): RunResult {
    val first = inputs.first()
    val base = safeFileName(first.name).substringBeforeLast('.')
    fun out(name: String) = File(outDir, safeFileName(name))
    suspend fun file(p: Picked = first) = copies.of(p).file
    fun pages(): List<Int> = PageRanges.parse(o.pages, pageCount) ?: throw ToolError(R.string.tool_pages_invalid, pageCount)
    fun optionalPages(): Set<Int>? = if (o.pages.isBlank()) null else pages().toSet()

    /** A PDF made by [make], named after the file with [suffix]. */
    suspend fun pdf(suffix: String?, note: String? = null, make: suspend (File) -> Unit): RunResult {
        val f = out(if (suffix == null) "$base.pdf" else "$base-$suffix.pdf")
        make(f)
        return RunResult.Files(Output(listOf(f), note))
    }

    /** Files made one after the other by [make], or [none] when there were none. */
    suspend fun several(none: Int, make: suspend ((String, ByteArray) -> Unit) -> Unit): RunResult {
        val made = ArrayList<File>()
        make { name, bytes -> made += out(name).also { it.writeBytes(bytes) } }
        if (made.isEmpty()) throw ToolError(none)
        return RunResult.Files(Output(made))
    }

    /** Reads an office file; [message] says what kind of file could not be read. */
    suspend fun office(message: Int, make: suspend (File, File) -> Unit): RunResult = try {
        val source = file()
        pdf(null) { make(source, it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ToolError) {
        throw e
    } catch (_: EncryptedFileException) {
        throw ToolError(R.string.error_password_legacy)
    } catch (_: PptReader.PasswordProtected) {
        throw ToolError(R.string.error_password_legacy)
    } catch (_: Exception) {
        throw ToolError(message)
    }

    return when (tool) {
        ToolId.MERGE -> {
            val name = context.getString(R.string.pdf_merged_file_name).removeSuffix(".pdf")
            val all = inputs.map { copies.of(it) }
            val f = out("$name.pdf")
            PdfOps.merge(all.map { it.file }, f)
            RunResult.Files(Output(listOf(f), if (all.any { it.lock != null }) context.getString(R.string.tool_merge_no_password) else null))
        }
        ToolId.SPLIT ->
            if (o.splitEvery) RunResult.Files(Output(PdfOps.split(file(), o.everyN.toIntOrNull()?.coerceAtLeast(1) ?: 1, outDir)))
            else pdf("pages") { PdfOps.extractPages(file(), pages(), it) }
        ToolId.ORGANIZE -> pdf("organized") { PdfOps.organize(file(), o.organize.map { p -> p.spec }, it) }
        ToolId.ROTATE -> pdf("rotated") { PdfOps.rotatePages(file(), optionalPages(), o.degrees, it) }
        ToolId.DELETE_PAGES -> pdf("edited") { PdfOps.deletePages(file(), pages().toSet(), it) }
        ToolId.COMPRESS -> {
            val copy = copies.of(first)
            val f = out("$base-compressed.pdf")
            val (side, q) = when (o.compressLevel) { 0 -> 2400 to 0.85f; 2 -> 1100 to 0.5f; else -> 1600 to 0.7f }
            if (!PdfOps.compress(copy.file, side, q, f) || f.length() >= copy.original.length()) throw ToolError(R.string.tool_compress_no_gain)
            fun size(file: File) = Formatter.formatShortFileSize(context, file.length())
            RunResult.Files(Output(listOf(f), context.getString(R.string.tool_compress_result, size(copy.original), size(f))))
        }
        ToolId.REPAIR -> pdf("repaired") { PdfOps.repair(file(), it) }
        ToolId.IMAGES_TO_PDF -> {
            val margin = when (o.margin) { 0 -> 0f; 2 -> 48f; else -> 20f }
            try {
                pdf(null) { PdfOps.imagesToPdf(context, inputs.map { p -> p.uri }, o.pageSize, margin, o.documentFilter, it) }
            } catch (e: PdfOps.UnreadablePicture) {
                throw ToolError(R.string.tool_file_unreadable, inputs[e.index].name)
            }
        }
        ToolId.WORD_TO_PDF -> office(R.string.error_cannot_read_document) { source, target -> PdfOps.wordToPdf(source, target) }
        ToolId.EXCEL_TO_PDF -> office(R.string.error_cannot_read_sheet) { source, target -> PdfOps.sheetToPdf(source, isTable(source), target) }
        ToolId.PPT_TO_PDF -> office(R.string.error_cannot_read_presentation) { source, target -> PdfOps.slidesToPdf(source, target) }
        ToolId.TEXT_TO_PDF -> office(R.string.error_cannot_read_document) { source, target ->
            PdfOps.textToPdf(source, markdown = FileKind.detect(source.name, null) == FileKind.MARKDOWN, target)
        }
        ToolId.PDF_TO_IMAGES -> several(R.string.error_cannot_read_pdf) { put -> PdfOps.pdfToImages(file(), o.dpi, o.imageFormat, put) }
        ToolId.PDF_TO_WORD -> out("$base.docx").let { f ->
            PdfOps.pdfToWord(file(), f, { n -> context.getString(R.string.tool_page_label, n) })
            RunResult.Files(Output(listOf(f)))
        }
        ToolId.PDF_TO_PPT -> out("$base.pptx").let { f -> PdfOps.pdfToPowerPoint(file(), f); RunResult.Files(Output(listOf(f))) }
        ToolId.PDF_TO_TEXT -> out("$base.txt").let { f -> f.writeText(PdfOps.pdfToText(file())); RunResult.Files(Output(listOf(f))) }
        ToolId.WATERMARK -> pdf("watermarked") { PdfOps.watermark(file(), o.text.trim(), o.textSize, o.opacity, o.angle.toFloat(), o.color, it) }
        ToolId.PAGE_NUMBERS -> pdf("numbered") {
            PdfOps.pageNumbers(file(), o.position, o.numberFormat, o.start.toIntOrNull() ?: 1, 11f, context.getString(R.string.tool_number_page_word), it)
        }
        ToolId.PROTECT -> pdf("protected") { PdfOps.protect(file(), o.password, o.allowPrint, o.allowCopy, o.allowEdit, it) }
        ToolId.UNLOCK -> pdf("unlocked") { PdfOps.unlock(copies.original(first), o.password, it) }
        ToolId.CROP -> {
            val points = o.cropMm.map { (millimetres(it) ?: 0f) * 72f / 25.4f }.toFloatArray()
            try {
                pdf("cropped") { PdfOps.crop(file(), optionalPages(), points, it) }
            } catch (_: PdfOps.NothingLeft) {
                throw ToolError(R.string.tool_crop_nothing_left)
            }
        }
        ToolId.FLATTEN -> pdf("flattened") { PdfOps.flatten(file(), it) }
        ToolId.METADATA -> pdf(null) { PdfOps.writeMetadata(file(), o.meta, it) }
        ToolId.EXTRACT_IMAGES -> several(R.string.tool_no_images) { put -> PdfOps.extractImages(file(), sink = put) }
        ToolId.COMPARE -> RunResult.Compare(PdfOps.compare(file(inputs[0]), file(inputs[1])) { n -> context.getString(R.string.tool_page_label, n) })
        ToolId.SEARCHABLE_PDF -> {
            val f = out("$base-searchable.pdf")
            val source = file()
            val recognizer = Flavor.textRecognizer(context)
            val pages = try {
                OcrPdf.makeSearchable(source, f, recognizer) { page, of -> onProgress(context.getString(R.string.ocr_progress, page, of)) }
            } finally {
                runCatching { recognizer.close() }
            }
            if (pages < 0) throw ToolError(R.string.tool_searchable_has_text)
            if (pages == 0) throw ToolError(R.string.tool_ocr_none)
            RunResult.Files(Output(listOf(f), context.resources.getQuantityString(R.plurals.tool_searchable_result, pages, pages)))
        }
        ToolId.OCR -> {
            val parts = ArrayList<String>()
            // Passwords are asked for before the long work begins.
            val sources = inputs.map { file(it) }
            val recognizer = Flavor.textRecognizer(context)
            try {
                for ((i, source) in sources.withIndex()) {
                    if (WorkingCopies.isPdf(source)) {
                        parts += OcrPdf.pdfText(source, recognizer) { page, of -> onProgress(context.getString(R.string.ocr_progress, page, of)) }
                    } else {
                        onProgress(context.getString(R.string.ocr_progress, i + 1, inputs.size))
                        val bmp = withContext(Dispatchers.IO) { PdfOps.decodeImage(context, Uri.fromFile(source), 3000) } ?: throw ToolError(R.string.tool_file_unreadable, inputs[i].name)
                        parts += try { recognizer.recognize(bmp).text } finally { bmp.recycle() }
                    }
                }
            } finally {
                runCatching { recognizer.close() }
            }
            val text = parts.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n\n")
            if (text.isBlank()) throw ToolError(R.string.tool_ocr_none)
            RunResult.Text(text, if (inputs.size == 1) base else context.getString(R.string.tool_ocr_file_name))
        }
        ToolId.SCAN -> error("The scanner has its own screen")
        ToolId.WRITE, ToolId.SIGN, ToolId.REDACT, ToolId.FILL_FORM -> error("Handled by the viewer")
    }
}

/** Whether [file] is a table in a text file and not a workbook, whatever its name says. */
private fun isTable(file: File): Boolean {
    val head = file.inputStream().use { s -> ByteArray(8).also { s.read(it) } }
    val zip = head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
    val compound = head[0] == 0xD0.toByte() && head[1] == 0xCF.toByte()
    return !zip && !compound && FileKind.detect(file.name, null) != FileKind.SPREADSHEET
}

/** A length as it is typed: with a point or a comma, in any digits. Null when it is not one. */
internal fun millimetres(text: String): Float? {
    val plain = text.trim().map { c ->
        when {
            c == ',' || c == '\u066B' -> '.'
            c.isDigit() -> Character.digit(c, 10).digitToChar()
            else -> c
        }
    }.joinToString("")
    if (plain.isEmpty()) return 0f
    return plain.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }
}
