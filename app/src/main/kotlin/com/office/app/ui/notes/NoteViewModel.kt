package com.office.app.ui.notes

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.office.app.AppContainer
import com.office.app.data.NoteStore
import com.office.app.export.InkPdf
import com.office.app.ui.ink.InkDocument
import com.office.app.ui.ink.InkEditor
import com.office.app.ui.ink.InkPage
import com.office.app.ui.ink.InkRender
import com.office.app.ui.ink.InkSpot
import com.office.core.ink.ImageItem
import com.office.core.ink.InkItem
import com.office.core.ink.Paper
import com.office.core.ink.PaperStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.min

/** An open note: reads it, saves it while it is written, and changes its pages. */
class NoteViewModel(private val container: AppContainer, val id: String) : ViewModel() {

    private val store = container.notes
    val files = NoteFiles(store.dir(id))

    /** Null until the note was read. */
    var editor by mutableStateOf<InkEditor?>(null)
        private set
    var missing by mutableStateOf(false)
        private set

    /** Pages only turn and zoom; the tools are put away. */
    var reading by mutableStateOf(false)
    var startPage = 0
        private set

    /** The last changes could not be written; they are tried again with the next ones. */
    var saveFailed by mutableStateOf(false)

    init {
        viewModelScope.launch {
            runCatching { store.load() }
            val note = store.get(id)
            if (note == null) { missing = true; return@launch }
            val doc = InkDocument(note.pages, load = { p -> store.readPage(id, p.id) })
            doc.onUnsaved = ::saveSoon
            startPage = note.lastPage.coerceIn(note.pages.indices)
            editor = InkEditor(doc, container.ink, store.mediaDir(id)).apply { currentPage = startPage }
        }
    }

    private var waiting: Job? = null
    private var unsavedSince = 0L

    /** Saves when the pen rests, but never leaves more than some seconds of writing unsaved. */
    private fun saveSoon() {
        val now = SystemClock.uptimeMillis()
        if (unsavedSince == 0L) unsavedSince = now
        waiting?.cancel()
        waiting = viewModelScope.launch {
            delay(min(REST_MS, unsavedSince + LONGEST_MS - now).coerceAtLeast(0))
            save()
        }
    }

    /** Writes what changed. It goes on when the screen is left. */
    fun save(): Job? {
        val editor = editor ?: return null
        val doc = editor.doc
        unsavedSince = 0
        val page = editor.currentPage
        if (!doc.hasUnsaved) return container.appScope.launch { runCatching { store.setLastPage(id, page) } }
        val pages = doc.pages
        val changed = doc.takeUnsaved()
        return container.appScope.launch {
            try {
                store.save(id, pages, page, changed)
                saveFailed = false
            } catch (_: IOException) {
                withContext(Dispatchers.Main) { doc.keepUnsaved(changed.keys); saveFailed = true }
            }
        }
    }

    override fun onCleared() {
        editor?.endTyping()
        editor?.doc?.onUnsaved = {}
        val last = save()
        container.appScope.launch {
            last?.join()
            runCatching { if (!store.dropIfEmpty(id)) store.tidy(id) }
            files.close()
        }
    }

    // Pages

    /** What is on a page, read from its file when it was not shown yet. Null when it cannot be read. */
    suspend fun contents(page: String): List<InkItem>? {
        val doc = editor?.doc ?: return null
        if (doc.isUnreadable(page)) return null
        return doc.snapshot()[page] ?: withContext(Dispatchers.IO) { runCatching { store.readPage(id, page) }.getOrNull() }
    }

    /** Puts an empty page like its neighbour at [at]. Returns its index. */
    fun addPage(at: Int): Int {
        val doc = editor?.doc ?: return 0
        val like = doc.pages.getOrNull(at - 1) ?: doc.pages.first()
        val paper = like.takeIf { it.pdf == null }?.paper ?: doc.pages.lastOrNull { it.pdf == null }?.paper ?: Paper(PaperStyle.RULED)
        val page = InkPage(NoteStore.newId(), like.width, like.height, paper)
        val to = at.coerceIn(0, doc.pages.size)
        doc.edit(mapOf(page.id to emptyList()), doc.pages.toMutableList().apply { add(to, page) })
        return to
    }

    suspend fun addPdfPages(at: Int, open: () -> java.io.InputStream?): Int {
        val added = store.addPdf(id, open)
        val doc = editor?.doc ?: return 0
        val to = at.coerceIn(0, doc.pages.size)
        doc.edit(emptyMap(), doc.pages.toMutableList().apply { addAll(to, added) })
        return to
    }

    suspend fun duplicatePage(page: String) {
        val doc = editor?.doc ?: return
        val items = contents(page) ?: return
        val i = doc.indexOf(page)
        val twin = doc.pages.getOrNull(i)?.copy(id = NoteStore.newId(), bookmarked = false) ?: return
        doc.edit(mapOf(twin.id to items), doc.pages.toMutableList().apply { add(i + 1, twin) })
    }

    /** A note always has a page: deleting the last one leaves an empty one like it. */
    fun deletePage(page: String) {
        val doc = editor?.doc ?: return
        editor?.clearSelection()
        val left = doc.pages.filter { it.id != page }
        if (left.isNotEmpty()) { doc.edit(emptyMap(), left); return }
        val old = doc.pages.firstOrNull() ?: return
        val fresh = InkPage(NoteStore.newId(), old.width, old.height, if (old.pdf == null) old.paper else Paper(PaperStyle.RULED))
        doc.edit(mapOf(fresh.id to emptyList()), listOf(fresh))
    }

    fun movePages(order: List<String>) {
        val doc = editor?.doc ?: return
        val by = doc.pages.associateBy { it.id }
        val pages = order.mapNotNull { by[it] }
        if (pages.size == doc.pages.size) doc.edit(emptyMap(), pages)
    }

    fun toggleBookmark(page: String) {
        val doc = editor?.doc ?: return
        doc.edit(emptyMap(), doc.pages.map { if (it.id == page) it.copy(bookmarked = !it.bookmarked) else it })
    }

    /** Puts pages on other paper. Ink that would vanish on it changes its colour. */
    suspend fun setPaper(pages: List<String>, paper: Paper) {
        val doc = editor?.doc ?: return
        editor?.clearSelection()
        val changes = HashMap<String, List<InkItem>>()
        val after = HashMap<String, InkPage>()
        for (page in doc.pages) {
            if (page.id !in pages || page.pdf != null || page.paper == paper) continue
            val flips = page.paper.dark != paper.dark
            val items = if (flips) contents(page.id) ?: continue else emptyList()
            val (next, shown) = page.on(paper, items)
            after[page.id] = next
            if (flips && items.isNotEmpty()) changes[page.id] = shown
        }
        if (after.isNotEmpty()) doc.edit(changes, doc.pages.map { after[it.id] ?: it })
    }

    /** Adds a picture around a place on a page and selects it. */
    suspend fun addPicture(context: Context, uri: Uri, spot: InkSpot): Boolean {
        val editor = editor ?: return false
        val (name, w, h) = NoteFiles.addPicture(context, store.mediaDir(id), uri) ?: return false
        val page = editor.doc.page(spot.page) ?: return false
        val fit = min(min(page.width * 0.6f / w, page.height * 0.5f / h), 1.2f)
        val width = w * fit
        val height = h * fit
        val left = (spot.x - width / 2).coerceIn(0f, page.width - width)
        val top = (spot.y - height / 2).coerceIn(0f, page.height - height)
        val item = ImageItem(name, left, top, width, height)
        editor.add(page.id, item)
        editor.select(page.id, listOf(item))
        return true
    }

    // Out of the app

    suspend fun writePdf(out: File) {
        val doc = editor?.doc ?: return
        editor?.endTyping()
        val open = doc.snapshot()
        InkPdf.write(
            doc.pages, contents = { p -> open[p.id] ?: store.readPage(id, p.id) },
            pdf = { File(store.dir(id), "pdf/$it") }, media = { File(store.mediaDir(id), it) }, title = store.get(id)?.title.orEmpty(), out = out,
        )
    }

    suspend fun writePicture(page: InkPage, out: File) {
        editor?.endTyping()
        val items = contents(page.id).orEmpty()
        withContext(Dispatchers.IO) {
            val bitmap = InkRender.page(page, items, files, PICTURE_WIDTH)
            out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private companion object {
        const val REST_MS = 1200L
        const val LONGEST_MS = 10_000L
        const val PICTURE_WIDTH = 1800
    }
}
