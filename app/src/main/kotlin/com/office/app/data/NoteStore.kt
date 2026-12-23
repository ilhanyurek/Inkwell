package com.office.app.data

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.Immutable
import com.office.app.export.InkPdf
import com.office.app.tools.PdfOps
import com.office.app.ui.ink.InkPage
import com.office.app.ui.ink.PdfRef
import com.office.core.ink.ImageItem
import com.office.core.ink.InkFile
import com.office.core.ink.InkItem
import com.office.core.ink.Paper
import com.office.core.ink.PaperStyle
import com.office.core.ink.TextItem
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** A handwritten note: its name, where it belongs and its pages. What is written on the pages has files of its own. */
@Immutable
data class Note(
    val id: String,
    /** Empty until the user names it. */
    val title: String,
    val created: Long,
    val modified: Long,
    val pages: List<InkPage>,
    val folder: String? = null,
    val favourite: Boolean = false,
    /** When it was put into the trash; null when it is not in there. */
    val trashed: Long? = null,
    /** The page shown when the note was left. */
    val lastPage: Int = 0,
    /** Typed text by page, to be found by the search. */
    val texts: Map<String, String> = emptyMap(),
) {
    /** The name and what is typed on the pages, for a search. */
    val words: String get() = texts.values.joinToString("\n", prefix = title + "\n")
}

@Immutable
data class NoteFolder(val id: String, val name: String)

/** The PDF has a password, so its pages cannot be shown. */
class LockedPdfException : IOException("The PDF has a password")

/**
 * The handwritten notes, in the app's own storage: a folder for each note with `note.json`, the ink of its pages, its
 * pictures and the PDF files it was made from. Files are replaced in one go, so a crash never leaves half a page.
 */
class NoteStore(private val context: Context) {

    private val root = File(context.filesDir, "notes")

    /** Everything that touches the files takes its turn here. */
    private val io = Dispatchers.IO.limitedParallelism(1)

    private val _notes = MutableStateFlow<List<Note>?>(null)
    /** All notes, those in the trash too; null until they were read. */
    val notes: StateFlow<List<Note>?> = _notes.asStateFlow()

    private val _folders = MutableStateFlow<List<NoteFolder>>(emptyList())
    val folders: StateFlow<List<NoteFolder>> = _folders.asStateFlow()

    fun dir(id: String) = File(root, id)
    fun mediaDir(id: String) = File(dir(id), MEDIA)
    fun cover(id: String) = File(dir(id), "cover.png")
    private fun pageFile(id: String, page: String) = File(dir(id), "$PAGES/$page.ink")

    // Reading

    suspend fun load() = withContext(io) { ready() }

    private fun ready() {
        if (_notes.value != null) return
        _folders.value = runCatching {
            val a = JSONArray(File(root, FOLDERS).readText())
            (0 until a.length()).map { a.getJSONObject(it) }.map { NoteFolder(it.getString("id"), it.getString("name")) }
        }.getOrDefault(emptyList())
        val old = System.currentTimeMillis() - TRASH_DAYS * 24 * 60 * 60 * 1000L
        _notes.value = root.listFiles { f -> f.isDirectory }.orEmpty().mapNotNull { dir ->
            val about = File(dir, NOTE)
            // The app was closed while a PDF was copied: a folder without a note in it.
            if (!about.exists()) { dir.deleteRecursively(); return@mapNotNull null }
            val note = runCatching { parse(dir.name, about.readText()) }.getOrNull()
            if (note?.trashed != null && note.trashed < old) { dir.deleteRecursively(); null } else note
        }
    }

    fun get(id: String): Note? = _notes.value?.firstOrNull { it.id == id }

    /** What is written on a page. A page nobody wrote on has no file. */
    @Throws(IOException::class)
    fun readPage(note: String, page: String): List<InkItem> {
        val f = pageFile(note, page)
        return if (f.exists()) InkFile.read(f.readBytes()) else emptyList()
    }

    // Changing

    suspend fun create(title: String, pages: List<InkPage>, folder: String? = null, contents: Map<String, List<InkItem>> = emptyMap()): Note = withContext(io) {
        ready()
        val now = System.currentTimeMillis()
        add(Note(UUID.randomUUID().toString(), title, now, now, pages, folder, texts = texts(contents)), contents)
    }

    private fun add(note: Note, contents: Map<String, List<InkItem>> = emptyMap()): Note {
        try {
            contents.forEach { (page, items) -> writePage(note.id, page, items) }
            write(File(dir(note.id), NOTE), json(note).toByteArray())
        } catch (e: IOException) {
            dir(note.id).deleteRecursively()
            throw e
        }
        _notes.value = _notes.value.orEmpty() + note
        return note
    }

    /** Makes a note whose pages are the pages of a PDF. The file is copied; notes and forms in it become part of the pages. */
    suspend fun importPdf(title: String, folder: String? = null, open: () -> InputStream?): Note {
        load()
        val id = UUID.randomUUID().toString()
        try {
            val pages = addPdf(id, open)
            return withContext(io) {
                val now = System.currentTimeMillis()
                add(Note(id, title, now, now, pages, folder))
            }
        } catch (e: Throwable) {
            dir(id).deleteRecursively()
            throw e
        }
    }

    /** Copies a PDF into a note and returns its pages, which are not part of the note yet. */
    suspend fun addPdf(id: String, open: () -> InputStream?): List<InkPage> = withContext(Dispatchers.IO) {
        val file = File(dir(id), "$PDF/${newId()}.pdf").apply { parentFile!!.mkdirs() }
        try {
            (open() ?: throw IOException("Cannot read the file")).use { input -> file.outputStream().use { input.copyTo(it) } }
            settle(file)
            val pages = try {
                PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { r ->
                    List(r.pageCount) { i -> r.openPage(i).use { p -> InkPage(newId(), p.width.toFloat(), p.height.toFloat(), Paper(PaperStyle.BLANK), PdfRef(file.name, i)) } }
                }
            } catch (e: SecurityException) {
                throw LockedPdfException()
            }
            if (pages.isEmpty()) throw IOException("The PDF has no pages")
            pages
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    /** Android draws only the page itself, so marks that lie on it are made part of it first. */
    private suspend fun settle(pdf: File) {
        val marked = runCatching {
            PDDocument.load(pdf, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                doc.documentCatalog.acroForm?.fields?.isNotEmpty() == true || doc.pages.any { p -> p.annotations.any { it.subtype != "Link" && it.subtype != "Popup" } }
            }
        }.getOrDefault(false)
        if (!marked) return
        val out = File(pdf.path + ".flat")
        if (runCatching { PdfOps.flatten(pdf, out) }.isSuccess && out.length() > 0) out.renameTo(pdf) else out.delete()
    }

    /** Writes what changed in an open note. */
    suspend fun save(id: String, pages: List<InkPage>, lastPage: Int, contents: Map<String, List<InkItem>>): Unit = withContext(io) {
        contents.forEach { (page, items) -> writePage(id, page, items) }
        val still = pages.mapTo(HashSet()) { it.id }
        update(id) { copy(pages = pages, lastPage = lastPage, modified = System.currentTimeMillis(), texts = (texts + texts(contents)).filter { it.key in still && it.value.isNotBlank() }) }
    }

    suspend fun setLastPage(id: String, page: Int): Unit = withContext(io) { if (get(id)?.let { it.lastPage != page } == true) update(id) { copy(lastPage = page) } }
    suspend fun rename(id: String, title: String): Unit = withContext(io) { update(id) { copy(title = title.trim()) } }
    suspend fun setFavourite(id: String, on: Boolean): Unit = withContext(io) { update(id) { copy(favourite = on) } }
    suspend fun move(id: String, folder: String?): Unit = withContext(io) { update(id) { copy(folder = folder) } }
    suspend fun trash(id: String): Unit = withContext(io) { update(id) { copy(trashed = System.currentTimeMillis()) } }
    suspend fun putBack(id: String): Unit = withContext(io) { update(id) { copy(trashed = null) } }

    private fun update(id: String, change: Note.() -> Note) {
        ready()
        val note = get(id)?.change() ?: return
        write(File(dir(id), NOTE), json(note).toByteArray())
        _notes.value = _notes.value.orEmpty().map { if (it.id == id) note else it }
    }

    suspend fun delete(id: String): Unit = withContext(io) {
        _notes.value = _notes.value?.filter { it.id != id }
        if (id.isNotEmpty()) dir(id).deleteRecursively()
    }

    suspend fun emptyTrash() { notes.value.orEmpty().filter { it.trashed != null }.forEach { delete(it.id) } }

    suspend fun duplicate(id: String, title: String): Note? = withContext(io) {
        ready()
        val note = get(id) ?: return@withContext null
        val now = System.currentTimeMillis()
        val twin = note.copy(id = UUID.randomUUID().toString(), title = title, created = now, modified = now, favourite = false)
        if (!dir(id).copyRecursively(dir(twin.id), overwrite = true)) throw IOException("Could not copy the note")
        add(twin)
    }

    suspend fun addFolder(name: String): NoteFolder = withContext(io) {
        ready()
        NoteFolder(newId(), name.trim()).also { writeFolders(_folders.value + it) }
    }

    suspend fun renameFolder(id: String, name: String): Unit = withContext(io) { writeFolders(_folders.value.map { if (it.id == id) it.copy(name = name.trim()) else it }) }

    /** The notes in the folder stay, without a folder. */
    suspend fun deleteFolder(id: String): Unit = withContext(io) {
        _notes.value.orEmpty().filter { it.folder == id }.forEach { update(it.id) { copy(folder = null) } }
        writeFolders(_folders.value.filter { it.id != id })
    }

    private fun writeFolders(folders: List<NoteFolder>) {
        write(File(root, FOLDERS), JSONArray(folders.map { JSONObject().put("id", it.id).put("name", it.name) }).toString().toByteArray())
        _folders.value = folders
    }

    /** Throws a note away that nobody wrote in: no name, one page, nothing on it. Returns whether it did. */
    suspend fun dropIfEmpty(id: String): Boolean = withContext(io) {
        val n = get(id) ?: return@withContext true
        val page = n.pages.singleOrNull()
        val empty = n.title.isEmpty() && !n.favourite && page != null && page.pdf == null && File(dir(id), PAGES).listFiles().isNullOrEmpty()
        if (empty) { _notes.value = _notes.value?.filter { it.id != id }; dir(id).deleteRecursively() }
        empty
    }

    /** Deletes files of a note that no page needs any more. Only for a note that is not open: undo might want them back. */
    suspend fun tidy(id: String): Unit = withContext(io) {
        val note = get(id) ?: return@withContext
        val pages = note.pages.mapTo(HashSet()) { it.id + ".ink" }
        File(dir(id), PAGES).listFiles()?.filter { it.name !in pages }?.forEach { it.delete() }
        val pdfs = note.pages.mapNotNullTo(HashSet()) { it.pdf?.file }
        File(dir(id), PDF).listFiles()?.filter { it.name !in pdfs }?.forEach { it.delete() }
        val media = mediaDir(id).listFiles().orEmpty()
        if (media.isEmpty()) return@withContext
        // A page that cannot be read may still need its pictures.
        val used = runCatching { note.pages.flatMap { p -> readPage(id, p.id).filterIsInstance<ImageItem>().map { it.media } }.toSet() }.getOrNull() ?: return@withContext
        media.filter { it.name !in used }.forEach { it.delete() }
    }

    /** Writes a note as a PDF. [open] gives the pages of a note that is being written on. */
    suspend fun writePdf(id: String, pages: List<InkPage>, out: File, open: (InkPage) -> List<InkItem>? = { null }) = InkPdf.write(
        pages, contents = { p -> open(p) ?: readPage(id, p.id) },
        pdf = { File(dir(id), "$PDF/$it") }, media = { File(mediaDir(id), it) }, title = get(id)?.title.orEmpty(), out = out,
    )

    // Backup

    /** Writes all notes that are not in the trash, with their folders, into a ZIP file. Returns how many. */
    suspend fun backup(out: OutputStream): Int = withContext(io) {
        ready()
        val kept = _notes.value.orEmpty().filter { it.trashed == null }
        ZipOutputStream(out.buffered()).use { zip ->
            fun put(name: String, file: File) {
                if (!file.exists()) return
                zip.putNextEntry(ZipEntry(name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
            put("notes/$FOLDERS", File(root, FOLDERS))
            for (note in kept) {
                put("notes/${note.id}/$NOTE", File(dir(note.id), NOTE))
                for (part in PARTS) File(dir(note.id), part).listFiles().orEmpty().filter { !it.name.endsWith(TMP) }.sortedBy { it.name }.forEach { put("notes/${note.id}/$part/${it.name}", it) }
            }
        }
        kept.size
    }

    /**
     * Brings notes back from a backup. Notes that are still here unchanged are left alone; changed ones come back as a
     * copy. Returns how many came, or null when the file is no backup.
     */
    suspend fun restore(input: InputStream): Int? = withContext(io) {
        ready()
        val temp = File(context.cacheDir, "notes-restore").apply { deleteRecursively(); mkdirs() }
        try {
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    // Only names this app writes: nothing in a foreign file may land anywhere else.
                    val name = e.name.takeIf { ENTRY.matches(it) } ?: continue
                    val f = File(temp, name).apply { parentFile!!.mkdirs() }
                    f.outputStream().use { zip.copyTo(it) }
                }
            }
            val from = File(temp, "notes")
            if (!from.exists()) return@withContext null
            val folders = runCatching {
                val a = JSONArray(File(from, FOLDERS).readText())
                (0 until a.length()).map { a.getJSONObject(it) }.map { NoteFolder(it.getString("id"), it.getString("name")) }
            }.getOrDefault(emptyList()).filter { new -> _folders.value.none { it.id == new.id } }
            if (folders.isNotEmpty()) writeFolders(_folders.value + folders)
            var count = 0
            for (d in from.listFiles { f -> f.isDirectory }.orEmpty()) {
                val note = runCatching { parse(d.name, File(d, NOTE).readText()) }.getOrNull() ?: continue
                val here = get(note.id)
                if (here != null && here.modified == note.modified) continue
                val id = if (here == null) note.id else UUID.randomUUID().toString()
                // What is left of a note deleted by hand would mix with the old one.
                dir(id).deleteRecursively()
                root.mkdirs()
                if (!d.renameTo(dir(id)) && !d.copyRecursively(dir(id), overwrite = true)) throw IOException("Could not store the note")
                add(note.copy(id = id, folder = note.folder?.takeIf { f -> _folders.value.any { it.id == f } }))
                count++
            }
            count
        } finally {
            temp.deleteRecursively()
        }
    }

    // Files

    private fun writePage(note: String, page: String, items: List<InkItem>) {
        val f = pageFile(note, page)
        if (items.isEmpty()) { if (f.exists() && !f.delete()) throw IOException("Could not empty the page") } else write(f, InkFile.write(items))
    }

    private fun write(file: File, bytes: ByteArray) {
        file.parentFile!!.mkdirs()
        val tmp = File(file.path + TMP)
        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        if (!tmp.renameTo(file)) throw IOException("Could not write ${file.name}")
    }

    private fun texts(contents: Map<String, List<InkItem>>): Map<String, String> =
        contents.mapValues { (_, items) -> items.filterIsInstance<TextItem>().joinToString("\n") { it.text } }

    private fun json(n: Note): String = JSONObject().apply {
        put("version", 1)
        put("title", n.title)
        put("created", n.created)
        put("modified", n.modified)
        n.folder?.let { put("folder", it) }
        if (n.favourite) put("favourite", true)
        n.trashed?.let { put("trashed", it) }
        put("lastPage", n.lastPage)
        put("pages", JSONArray(n.pages.map { p ->
            JSONObject().apply {
                put("id", p.id)
                put("width", p.width.toDouble())
                put("height", p.height.toDouble())
                put("paper", p.paper.style.name.lowercase())
                put("color", p.paper.color)
                put("spacing", p.paper.spacing.toDouble())
                p.pdf?.let { put("pdf", it.file); put("pdfPage", it.page) }
                if (p.bookmarked) put("bookmarked", true)
                n.texts[p.id]?.takeIf { it.isNotBlank() }?.let { put("text", it) }
            }
        }))
    }.toString()

    private fun parse(id: String, json: String): Note {
        val o = JSONObject(json)
        val texts = HashMap<String, String>()
        val a = o.getJSONArray("pages")
        val pages = (0 until a.length()).map { a.getJSONObject(it) }.map { p ->
            val pid = p.getString("id")
            // The name becomes a file name.
            require(NAME.matches(pid)) { "Bad page name" }
            p.optString("text").takeIf { it.isNotEmpty() }?.let { texts[pid] = it }
            InkPage(
                pid, p.getDouble("width").toFloat().coerceIn(20f, 20_000f), p.getDouble("height").toFloat().coerceIn(20f, 20_000f),
                Paper(PaperStyle.entries.firstOrNull { it.name.equals(p.optString("paper"), ignoreCase = true) } ?: PaperStyle.BLANK, p.optInt("color", Paper.WHITE), p.optDouble("spacing", Paper.MEDIUM.toDouble()).toFloat()),
                p.optString("pdf").takeIf { NAME.matches(it) }?.let { PdfRef(it, p.optInt("pdfPage")) },
                p.optBoolean("bookmarked"),
            )
        }
        require(pages.isNotEmpty()) { "No pages" }
        return Note(
            id, o.optString("title"), o.optLong("created"), o.optLong("modified"), pages,
            o.optString("folder").takeIf { it.isNotEmpty() }, o.optBoolean("favourite"),
            if (o.has("trashed")) o.getLong("trashed") else null, o.optInt("lastPage"), texts,
        )
    }

    companion object {
        /** Notes stay in the trash this long. */
        const val TRASH_DAYS = 30

        private const val NOTE = "note.json"
        private const val FOLDERS = "folders.json"
        private const val PAGES = "pages"
        private const val MEDIA = "media"
        private const val PDF = "pdf"
        private const val TMP = ".tmp"
        private val PARTS = listOf(PAGES, MEDIA, PDF)
        private val NAME = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]*")
        private val ENTRY = Regex("notes/(folders\\.json|[A-Za-z0-9-]+/(note\\.json|(pages|media|pdf)/[A-Za-z0-9_-][A-Za-z0-9._-]*))")

        /** A name for a page, short enough to be a file name. */
        fun newId(): String = UUID.randomUUID().toString().take(13)
    }
}
