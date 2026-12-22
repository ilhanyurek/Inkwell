package com.office.app.ui.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.office.app.AppContainer
import com.office.app.data.Draft
import com.office.app.data.DraftAutosaver
import com.office.app.data.DraftStore
import com.office.app.data.FileInfo
import com.office.app.ui.common.startLoading
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class SearchHit(val page: Int, val snippet: String)

private const val MAX_HISTORY = 20

/** Strokes are written into the file together once the pen has rested this long. */
private const val INK_PAUSE_MS = 1_200L

/** The same for the pens, whose strokes can be undone without the file, and the longest they wait. */
private const val PEN_PAUSE_MS = 4_000L
private const val PEN_LONGEST_MS = 40_000L

class PdfViewerViewModel(
    private val container: AppContainer,
    val uri: Uri,
    info: FileInfo,
) : ViewModel() {

    sealed interface State {
        data object Loading : State
        data object NeedsPassword : State
        data object Ready : State
        data class Failed(val message: String?) : State
    }

    val fileName = info.name
    var state by mutableStateOf<State>(State.Loading)
        private set
    /** Page sizes in points as displayed (rotation applied by the renderer). */
    var pageSizes by mutableStateOf<List<Pair<Int, Int>>>(emptyList())
        private set
    /** Bumped whenever the working copy changes, so pages re-render. */
    var version by mutableIntStateOf(0)
        private set
    private var stateDirty by mutableStateOf(false)
    /** Changes not yet saved, including strokes still waiting to be written. */
    val dirty: Boolean get() = stateDirty || waiting
    private val waiting: Boolean get() = pendingInk.isNotEmpty() || pen?.unsaved == true
    private var jobs by mutableIntStateOf(0)
    /** True while the pages change, or a save or search runs; changes to annotations are quick and silent. */
    val busy: Boolean get() = jobs > 0
    var wrongPassword by mutableStateOf(false)
        private set
    var searchResults by mutableStateOf<List<SearchHit>?>(null)
        private set
    private var undoDepth by mutableIntStateOf(0)
    private var redoDepth by mutableIntStateOf(0)
    val canUndo: Boolean get() = undoDepth > 0 || waiting
    val canRedo: Boolean get() = redoDepth > 0 && !waiting

    /**
     * Snapshot of the working file plus the id of the state it captured. [content] tells whether the change made
     * from it touched the pages themselves, or only their annotations (which the renderer does not draw). [visit]
     * is set when the pens made it: the rest of what they write in one go belongs to the same step.
     */
    private data class Snapshot(val file: File, val stateId: Int, val content: Boolean, val bookmarks: List<Int>? = null, val visit: Int = 0)

    private val undoStack = ArrayDeque<Snapshot>()
    private val redoStack = ArrayDeque<Snapshot>()
    private var stateId = 0
    private var nextStateId = 1
    private var savedStateId = 0

    private var original: File? = null
    /** The file we render and edit; saved back to [uri] on demand. */
    private var working: File? = null
    private var password: String? = null
    private var renderer: PdfRenderer? = null
    private var descriptor: ParcelFileDescriptor? = null
    private val renderLock = Mutex()
    /** Edits run one after another, in the order they were asked for. */
    private val editLock = Mutex()
    private var pageTexts: List<String>? = null

    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    val autosaver = DraftAutosaver(
        scope = container.appScope,
        store = container.drafts,
        settings = container.settings,
        key = DraftStore.keyFor(uri),
        describe = { Triple(uri, fileName, com.office.core.FileKind.PDF) },
        writeDraft = { f -> withContext(Dispatchers.IO) { working?.copyTo(f, overwrite = true) } },
    )

    var recoverableDraft by mutableStateOf<Draft?>(null)
        private set

    /** The page the reader was on last time, to go back to when the file opens. */
    val startPage: Int = container.reading.get(uri).page

    /** Bookmarked pages, in page order. They move with their pages, and come back with undo. */
    var bookmarks by mutableStateOf(container.reading.get(uri).bookmarks)
        private set

    fun toggleBookmark(page: Int) {
        storeBookmarks(if (page in bookmarks) bookmarks - page else bookmarks + page)
    }

    private fun storeBookmarks(pages: List<Int>) {
        bookmarks = pages.filter { it >= 0 }.distinct().sorted()
        container.reading.setBookmarks(uri, bookmarks)
    }

    fun rememberPage(page: Int) = container.reading.setPage(uri, page)

    init {
        startLoading {
            runCatching {
                val copy = container.files.copyToCache(uri, info.name)
                original = copy
                val work = File(copy.parentFile, "work_" + copy.name)
                copy.copyTo(work, overwrite = true)
                working = work
                openRenderer()
                recoverableDraft = container.drafts.get(autosaver.key)
                loadFormFields()
            }.onFailure { e ->
                state = if (e is SecurityException) State.NeedsPassword else State.Failed(e.message)
            }
        }
    }

    private suspend fun openRenderer() = renderLock.withLock {
        val sizes = withContext(Dispatchers.IO) {
            closeRendererLocked()
            val file = working ?: error("No file")
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val r = try {
                PdfRenderer(pfd)
            } catch (e: Exception) {
                pfd.close()
                throw e
            }
            descriptor = pfd
            renderer = r
            (0 until r.pageCount).map { i -> r.openPage(i).use { it.width to it.height } }
        }
        // Back on the main thread, so the screen sees all of it at once.
        cache.evictAll()
        pageSizes = sizes
        version++
        state = State.Ready
    }

    private fun closeRendererLocked() {
        runCatching { renderer?.close() }
        runCatching { descriptor?.close() }
        renderer = null
        descriptor = null
    }

    fun unlock(pass: String) {
        val src = original ?: return
        viewModelScope.launch {
            jobs++
            val result = runCatching {
                val decrypted = File(src.parentFile, "work_" + src.name)
                PdfTools.decrypt(src, pass, decrypted)
                working = decrypted
                password = pass
                openRenderer()
            }
            jobs--
            wrongPassword = result.isFailure
            if (result.isSuccess) loadFormFields()
        }
    }

    suspend fun render(index: Int, widthPx: Int): Bitmap? {
        val key = "$version:$index:$widthPx"
        cache.get(key)?.let { return it }
        return renderLock.withLock {
            withContext(Dispatchers.IO) {
                val r = renderer ?: return@withContext null
                if (index !in 0 until r.pageCount) return@withContext null
                runCatching {
                    r.openPage(index).use { page ->
                        val height = (widthPx.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(widthPx, height, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }.getOrNull()?.also { cache.put(key, it) }
            }
        }
    }

    // --- search ---------------------------------------------------------------------------------

    fun search(query: String) {
        val q = query.trim()
        if (q.isEmpty()) {
            searchResults = null
            return
        }
        viewModelScope.launch {
            jobs++
            val texts = pageTexts ?: runCatching { PdfTools.pageTexts(working!!) }.getOrDefault(emptyList()).also { pageTexts = it }
            searchResults = texts.flatMapIndexed { page, text ->
                val flat = text.replace(Regex("\\s+"), " ")
                val hits = ArrayList<SearchHit>()
                var i = flat.indexOf(q, ignoreCase = true)
                while (i >= 0 && hits.size < 20) {
                    val from = (i - 30).coerceAtLeast(0)
                    val to = (i + q.length + 40).coerceAtMost(flat.length)
                    hits += SearchHit(page, (if (from > 0) "…" else "") + flat.substring(from, to) + (if (to < flat.length) "…" else ""))
                    i = flat.indexOf(q, i + q.length, ignoreCase = true)
                }
                hits
            }
            jobs--
        }
    }

    fun clearSearch() {
        searchResults = null
    }

    // --- editing ----------------------------------------------------------------------------------

    private fun historyDir(): File = File(working!!.parentFile, "pdf_history").apply { mkdirs() }

    private fun snapshot(content: Boolean, bookmarks: List<Int>? = null): Snapshot {
        val copy = File(historyDir(), "s_${System.nanoTime()}.pdf")
        working!!.copyTo(copy, overwrite = true)
        return Snapshot(copy, stateId, content, bookmarks)
    }

    /**
     * Puts [from] in place of [file] in one step. The renderer keeps reading the file it opened, so pages need not
     * be rendered again when only annotations changed.
     */
    private fun replaceWorking(file: File, from: File) {
        if (from.renameTo(file)) return
        val tmp = File(file.parentFile, file.name + ".tmp")
        from.copyTo(tmp, overwrite = true)
        from.delete()
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    private fun updateHistoryFlags() {
        undoDepth = undoStack.size
        redoDepth = redoStack.size
        stateDirty = stateId != savedStateId
        if (stateDirty) autosaver.changed() else autosaver.discard()
    }

    /** Replaces the working copy with the saved draft (all PDF edits are kept in the file itself). */
    fun restoreDraft() {
        val draft = recoverableDraft ?: return
        recoverableDraft = null
        modify({ file -> withContext(Dispatchers.IO) { draft.file.copyTo(file, overwrite = true) } })
    }

    fun discardDraft() {
        recoverableDraft = null
        pendingInk.clear()
        dropPen()
        autosaver.discard()
    }

    /** Writes waiting strokes, then keeps a draft of the file once every queued edit is done. */
    fun flushDraft() {
        commitInk()
        viewModelScope.launch {
            editLock.withLock { }
            container.appScope.launch { autosaver.flush() }
        }
    }

    /** Runs [action] on the working file once every queued edit (and waiting stroke) is written. */
    fun whenSettled(action: (File) -> Unit) {
        val file = working ?: return
        commitInk()
        viewModelScope.launch {
            editLock.withLock { }
            action(file)
        }
    }

    /** A change to the pages themselves: they are rendered again afterwards. */
    private fun modify(block: suspend (File) -> Unit, onError: (Throwable) -> Unit = {}, pages: ((Int) -> Int?)? = null) =
        enqueue(content = true, onError = onError, pages = pages) { file -> block(file); null }

    /** A change to annotations only: quick, and the rendered pages stay as they are. */
    private fun editMarks(onError: (Throwable) -> Unit = {}, onSettled: () -> Unit = {}, commitFirst: Boolean = true, block: (PDDocument) -> Unit) {
        // Strokes drawn before this change are written first, so undo takes things back in the order they were made.
        if (commitFirst) commitInk()
        enqueue(content = false, onError = onError, onSettled = onSettled) { file -> PdfTools.editMarks(file, block) }
    }

    private fun enqueue(
        content: Boolean,
        onError: (Throwable) -> Unit = {},
        onSettled: () -> Unit = {},
        pages: ((Int) -> Int?)? = null,
        block: suspend (File) -> List<AnnotationInfo>?,
    ) {
        val file = working ?: return onSettled()
        if (content) {
            commitInk()
            jobs++
        }
        viewModelScope.launch {
            try {
                editLock.withLock { runEdit(file, content, block, onError, onSettled, pages) }
            } finally {
                if (content) jobs--
            }
        }
    }

    private suspend fun runEdit(
        file: File,
        content: Boolean,
        block: suspend (File) -> List<AnnotationInfo>?,
        onError: (Throwable) -> Unit,
        onSettled: () -> Unit,
        /** For edits that move or remove pages: where each old page went, null when it is gone. */
        pages: ((Int) -> Int?)? = null,
        visit: Int = 0,
    ) {
        val marked = bookmarks
        val goesOn = visit != 0 && undoStack.lastOrNull()?.visit == visit
        val before = if (goesOn) null else withContext(Dispatchers.IO) { runCatching { snapshot(content, marked.takeIf { pages != null }).copy(visit = visit) }.getOrNull() }
        // Release the renderer's handle while the pages are rewritten.
        if (content) renderLock.withLock { withContext(Dispatchers.IO) { closeRendererLocked() } }
        val result = runCatching { block(file) }
        result.onSuccess { marks ->
            if (before != null) {
                undoStack.addLast(before)
                while (undoStack.size > MAX_HISTORY) undoStack.removeFirst().file.delete()
            }
            redoStack.forEach { it.file.delete() }
            redoStack.clear()
            stateId = nextStateId++
            if (content) { pageTexts = null; dropPen() }
            if (pages != null) storeBookmarks(bookmarks.mapNotNull(pages))
            // Set in the same step as onSettled, so marks never flicker between the old and the new list.
            if (marks != null) annotations = marks
        }.onFailure {
            if (before != null) {
                withContext(Dispatchers.IO) {
                    // Roll back a half-written file; annotation edits replace the file only when they succeed.
                    if (content) replaceWorking(file, before.file) else before.file.delete()
                }
            }
            onError(it)
        }
        if (content) {
            runCatching { openRenderer() }.onFailure { state = State.Failed(it.message) }
            reloadExtras()
        }
        onSettled()
        updateHistoryFlags()
    }

    fun undo() {
        // Strokes not yet written go first, newest first.
        val last = pendingInk.lastOrNull { it.id !in inFlight }
        if (last != null) {
            pendingInk.remove(last)
            return
        }
        travel(back = true)
    }

    fun redo() {
        if (pendingInk.isNotEmpty()) return
        travel(back = false)
    }

    private fun travel(back: Boolean) {
        val file = working ?: return
        viewModelScope.launch {
            editLock.withLock {
                val from = if (back) undoStack else redoStack
                val to = if (back) redoStack else undoStack
                val target = from.removeLastOrNull() ?: return@withLock
                val content = target.content
                if (content) jobs++
                try {
                    if (content) renderLock.withLock { withContext(Dispatchers.IO) { closeRendererLocked() } }
                    runCatching {
                        withContext(Dispatchers.IO) {
                            to.addLast(snapshot(content, bookmarks.takeIf { target.bookmarks != null }))
                            replaceWorking(file, target.file)
                        }
                        stateId = target.stateId
                        target.bookmarks?.let(::storeBookmarks)
                    }
                    if (content) {
                        pageTexts = null
                        dropPen()
                        runCatching { openRenderer() }.onFailure { state = State.Failed(it.message) }
                        reloadExtras()
                    } else {
                        annotations = runCatching { PdfTools.annotations(file) }.getOrDefault(annotations)
                    }
                    updateHistoryFlags()
                } finally {
                    if (content) jobs--
                }
            }
        }
    }

    // --- annotations --------------------------------------------------------------------------------

    /** Strokes drawn but not yet written; they are written together once the pen rests. */
    val pendingInk = mutableStateListOf<PendingStroke>()
    /** Strokes being written right now. */
    private val inFlight = HashSet<Long>()
    private var nextStrokeId = 1L
    private var inkTimer: Job? = null

    fun addStroke(page: Int, points: List<PagePoint>, style: InkStyle) {
        if (points.isEmpty()) return
        pendingInk += PendingStroke(nextStrokeId++, page, points, style)
        inkTimer?.cancel()
        inkTimer = viewModelScope.launch {
            delay(INK_PAUSE_MS)
            commitInk()
        }
    }

    /** Writes the waiting strokes, one ink annotation per page and look, as one step to undo. */
    fun commitInk() {
        savePen()
        inkTimer?.cancel()
        inkTimer = null
        val strokes = pendingInk.filter { it.id !in inFlight }
        if (strokes.isEmpty()) return
        val ids = strokes.map { it.id }.toSet()
        inFlight += ids
        editMarks(
            commitFirst = false,
            onSettled = {
                pendingInk.removeAll { it.id in ids }
                inFlight -= ids
            },
        ) { doc ->
            strokes.groupBy { it.page to it.style }.forEach { (key, list) ->
                PdfMarks.addInk(doc, key.first, list.map { it.points }, key.second)
            }
        }
    }

    // --- writing with the pens ------------------------------------------------------------------------

    /** The pages as they are written on, with the steps back; null until the pens were asked for. */
    var pen by mutableStateOf<PdfPen?>(null)
        private set
    private var visits = 0
    private var penTimer: Job? = null
    private var penSince = 0L
    /** How long the last writing into the file took: a large file is not written every few seconds. */
    private var penWriteMs = 0L

    /** Gets the pages ready for the pens, once everything asked for before is in the file. */
    suspend fun openPen(): PdfPen? {
        commitInk()
        jobs++
        return try { editLock.withLock { penFor(working) } } finally { jobs-- }
    }

    private suspend fun penFor(file: File?): PdfPen? {
        if (file == null) return null
        if (!marksRead) reloadExtras()
        // What was written the last time can still be undone, unless something else changed the file since.
        val now = pen?.takeIf { it.base == stateId || it.unsaved } ?: PdfPen(file, pageSizes, annotations, container.ink).also { p ->
            withContext(Dispatchers.IO) { p.open() }
            dropPen()
            p.base = stateId
            p.onChange = ::savePenSoon
            pen = p
        }
        now.enter(++visits)
        return now
    }

    /** Writes when the pen rests, sooner or later depending on how long that takes with this file. */
    private fun savePenSoon() {
        val now = SystemClock.uptimeMillis()
        if (penSince == 0L) penSince = now
        val rest = (PEN_PAUSE_MS + 10 * penWriteMs).coerceAtMost(PEN_LONGEST_MS)
        penTimer?.cancel()
        penTimer = viewModelScope.launch {
            delay(minOf(rest, penSince + PEN_LONGEST_MS - now).coerceAtLeast(0))
            savePen()
        }
    }

    /** Writes what the pens left on the pages into the file. */
    private fun savePen() {
        penTimer?.cancel()
        penTimer = null
        penSince = 0
        val pen = pen?.takeIf { it.unsaved } ?: return
        pen.lookAhead()
        viewModelScope.launch { editLock.withLock { writePen(pen) } }
    }

    private suspend fun writePen(pen: PdfPen) {
        val file = working ?: return
        val writing = pen.take() ?: return
        val start = SystemClock.uptimeMillis()
        var failed = false
        runEdit(
            file, content = false, visit = pen.visit,
            block = { PdfTools.editMarks(it, writing::into) },
            onError = { failed = true },
            onSettled = { if (!failed) { writing.done(); pen.base = stateId }; pen.failed = failed },
        )
        penWriteMs = SystemClock.uptimeMillis() - start
    }

    private fun dropPen() {
        pen?.close()
        pen = null
    }

    /** Marks the eraser touched, hidden at once and taken out of the file when the finger lifts. */
    val hidden = mutableStateMapOf<String, Hidden>()
    private val erasing = LinkedHashMap<String, EraseCut>()
    private var eraseGeneration = 0

    /** Hides what the eraser touched: whole annotations, strokes of ink drawings, or waiting strokes. */
    fun erase(hits: List<Pair<AnnotationInfo, Set<StrokeKey>?>>, strokes: Collection<Long>) {
        if (strokes.isNotEmpty()) pendingInk.removeAll { it.id in strokes && it.id !in inFlight }
        val generation = eraseGeneration + 1
        for ((a, keys) in hits) {
            val key = a.markKey
            val before = hidden[key]
            if (before != null && before.strokes == null) continue
            val merged = if (keys == null) null else before?.strokes.orEmpty() + keys
            val whole = merged == null || a.paths.all { s -> merged.any { it.matches(s.size, s.first()) } }
            val keep = if (whole) null else merged
            hidden[key] = Hidden(keep, generation)
            erasing[key] = EraseCut(a.page, a.index, a.subtype, a.id, keep)
        }
    }

    fun commitErase() {
        if (erasing.isEmpty()) return
        val cuts = erasing.values.toList()
        erasing.clear()
        val generation = ++eraseGeneration
        editMarks(onSettled = { hidden.keys.filter { hidden[it]?.generation == generation }.forEach { hidden.remove(it) } }) { doc ->
            PdfMarks.erase(doc, cuts)
        }
    }

    /** Undoes what the eraser hid since the finger went down, when the touch turned out to be a pinch. */
    fun cancelErase() {
        val generation = eraseGeneration + 1
        erasing.clear()
        hidden.keys.filter { hidden[it]?.generation == generation }.forEach { hidden.remove(it) }
    }

    private fun cutOf(a: AnnotationInfo) = EraseCut(a.page, a.index, a.subtype, a.id)

    /** Marks just made, drawn until the file has them, so nothing blinks while they are written. */
    val ghosts = mutableStateListOf<AnnotationInfo>()
    private var nextGhost = 1L

    /** Hidden while it is removed or replaced; never matches an eraser generation. */
    private val replacing = -1

    private fun pageSize(page: Int): Pair<Float, Float> = (pageSizes.getOrNull(page) ?: (612 to 792)).let { it.first.toFloat() to it.second.toFloat() }

    private fun editWithGhost(ghost: AnnotationInfo?, gone: AnnotationInfo? = null, onError: (Throwable) -> Unit = {}, block: (PDDocument) -> Unit) {
        val g = ghost?.copy(id = "ghost:${nextGhost++}")
        if (g != null) ghosts += g
        val goneKey = gone?.markKey
        if (goneKey != null) hidden[goneKey] = Hidden(null, replacing)
        editMarks(
            onError = onError,
            onSettled = {
                if (g != null) ghosts.remove(g)
                if (goneKey != null && hidden[goneKey]?.generation == replacing) hidden.remove(goneKey)
            },
            block = block,
        )
    }

    fun addMarkup(page: Int, kind: MarkupKind, boxes: List<PageBox>, rgb: Int, text: String) {
        if (boxes.isEmpty()) return
        editWithGhost(MarkGhosts.markup(page, kind, boxes, rgb, text)) { PdfMarks.addMarkup(it, page, kind, boxes, rgb, text) }
    }

    fun addShape(page: Int, kind: ShapeKind, a: PagePoint, b: PagePoint, rgb: Int, widthPt: Float) {
        val (w, h) = pageSize(page)
        editWithGhost(MarkGhosts.shape(page, kind, a, b, rgb, widthPt, w, h)) { PdfMarks.addShape(it, page, kind, a, b, rgb, widthPt) }
    }

    fun addTextBox(page: Int, at: PagePoint, text: String, sizePt: Float, rgb: Int, boxed: Boolean, onError: (Throwable) -> Unit) {
        val (w, h) = pageSize(page)
        editWithGhost(MarkGhosts.textBox(page, at, text, sizePt, rgb, boxed, w, h), onError = onError) {
            PdfMarks.addTextBox(it, page, at, text, sizePt, rgb, boxed)
        }
    }

    /** Changes the text of a text box, keeping its place and look; blank text removes it. */
    fun replaceTextBox(old: AnnotationInfo, text: String, onError: (Throwable) -> Unit) {
        val boxed = old.fill != null || old.widthPt > 0f
        val at = PagePoint(old.left, old.top)
        val (w, h) = pageSize(old.page)
        val ghost = if (text.isBlank()) null else MarkGhosts.textBox(old.page, at, text, old.fontSizePt, old.color, boxed, w, h)
        editWithGhost(ghost, gone = old, onError = onError) { doc ->
            PdfMarks.erase(doc, listOf(cutOf(old)))
            if (text.isNotBlank()) PdfMarks.addTextBox(doc, old.page, at, text, old.fontSizePt, old.color, boxed)
        }
    }

    fun addStamp(page: Int, center: PagePoint, widthFraction: Float, spec: StampSpec) {
        val (w, h) = pageSize(page)
        editWithGhost(MarkGhosts.stamp(page, center, widthFraction, spec, w, h)) { PdfMarks.addStamp(it, page, center, widthFraction, spec) }
    }

    /** Fillable form fields, loaded after the document opens. */
    var formFields by mutableStateOf<List<FormField>>(emptyList())
        private set

    /** Removable annotations (highlights, notes…) across the document. */
    var annotations by mutableStateOf<List<AnnotationInfo>>(emptyList())
        private set

    private var marksRead = false

    /** Bookmarks of the document, loaded with the form fields. */
    var outline by mutableStateOf<List<OutlineItem>>(emptyList())
        private set

    private val wordCache = HashMap<Pair<Int, Int>, List<PdfWord>>()

    /** Words of a page for text selection; cached per document version. */
    suspend fun words(page: Int): List<PdfWord> {
        val key = version to page
        wordCache[key]?.let { return it }
        val file = working ?: return emptyList()
        return runCatching { PdfTools.words(file, page) }.getOrDefault(emptyList()).also { wordCache[key] = it }
    }

    private val blockCache = HashMap<Pair<Int, Int>, List<PdfTextBlock>>()

    /** Paragraphs of a page for editing text in place; cached per document version. */
    suspend fun textBlocks(page: Int): List<PdfTextBlock> {
        val key = version to page
        blockCache[key]?.let { return it }
        val file = working ?: return emptyList()
        return runCatching { PdfText.blocks(file, page) }.getOrDefault(emptyList()).also { blockCache[key] = it }
    }

    /** Replaces a paragraph's text on the page (the old glyphs are removed, not covered). */
    fun replaceBlock(block: PdfTextBlock, text: String, style: PdfTextStyle, background: Int, onError: (Throwable) -> Unit) =
        modify({ PdfText.replace(it, block, text, style, background) }, onError)

    /** Reads form fields, annotations and bookmarks again, in turn with the edits. */
    fun loadFormFields() {
        viewModelScope.launch { editLock.withLock { reloadExtras() } }
    }

    /** Called with the edit lock held, so a slow read never overwrites a newer list. */
    private suspend fun reloadExtras() {
        val file = working ?: return
        formFields = runCatching { PdfTools.formFields(file) }.getOrDefault(emptyList())
        annotations = runCatching { PdfTools.annotations(file) }.getOrDefault(emptyList())
        marksRead = true
        outline = runCatching { PdfTools.outline(file) }.getOrDefault(emptyList())
    }

    /** Renders the pages at 200 dpi, then replaces them with redacted images. */
    fun redact(regions: Map<Int, List<Pair<PagePoint, PagePoint>>>, mode: RedactMode) {
        if (regions.isEmpty()) return
        viewModelScope.launch {
            jobs++
            val bitmaps = HashMap<Int, android.graphics.Bitmap>()
            for (page in regions.keys) {
                val (w, _) = pageSizes.getOrNull(page) ?: continue
                val px = (w * 200f / 72f).toInt().coerceIn(600, 2400)
                renderUncached(page, px)?.let { bitmaps[page] = it }
            }
            jobs--
            modify({ PdfTools.redact(it, bitmaps, regions, mode) })
        }
    }

    private suspend fun renderUncached(index: Int, widthPx: Int): android.graphics.Bitmap? = renderLock.withLock {
        withContext(Dispatchers.IO) {
            val r = renderer ?: return@withContext null
            runCatching {
                r.openPage(index).use { page ->
                    val bmp = android.graphics.Bitmap.createBitmap(widthPx, (widthPx.toFloat() * page.height / page.width).toInt().coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(android.graphics.Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }.getOrNull()
        }
    }

    fun deleteAnnotation(info: AnnotationInfo) = editWithGhost(null, gone = info) { PdfMarks.erase(it, listOf(cutOf(info))) }

    fun fillForm(values: Map<String, String>, flatten: Boolean) =
        modify({ PdfTools.fillForm(it, values, flatten) })

    fun stampSignature(page: Int, a: PagePoint, b: PagePoint, image: android.graphics.Bitmap) =
        modify({ PdfTools.stampImage(it, page, a, b, image) })

    val signatures = SignatureStore(container.appContext)

    fun rotate(page: Int, degrees: Int) = modify({ PdfTools.rotate(it, page, degrees) })

    fun deletePage(page: Int) {
        if (pageSizes.size <= 1) return
        modify({ PdfTools.deletePage(it, page) }, pages = { p -> if (p == page) null else if (p > page) p - 1 else p })
    }

    /** Puts the pages in [order]: old page indexes, each once, in their new order. */
    fun movePages(order: List<Int>) {
        if (order == order.indices.toList() || order.size != pageSizes.size) return
        val position = IntArray(order.size).also { a -> order.forEachIndexed { at, old -> a[old] = at } }
        modify({ file -> PdfTools.editPages(file) { PdfMarks.reorder(it, order) } }, pages = { p -> position.getOrNull(p) })
    }

    fun extract(from: Int, to: Int, output: Uri, onDone: (Throwable?) -> Unit) {
        val file = working ?: return
        commitInk()
        jobs++
        viewModelScope.launch {
            val r = editLock.withLock { runCatching { PdfTools.extract(container.appContext, file, from, to, output) } }
            jobs--
            onDone(r.exceptionOrNull())
        }
    }

    /** Saves once every queued edit (and waiting stroke) is written. */
    fun save(target: Uri = uri, onDone: (Throwable?) -> Unit) {
        val file = working ?: return
        commitInk()
        jobs++
        viewModelScope.launch {
            val r = editLock.withLock {
                runCatching {
                    // The strokes could not be put into the file, so it must not count as saved.
                    if (pen?.failed == true) throw InkNotWritten()
                    val bytes = withContext(Dispatchers.IO) { file.readBytes() }
                    container.files.writeBytes(target, bytes)
                }.also {
                    if (it.isSuccess && target == uri) {
                        savedStateId = stateId
                        updateHistoryFlags()
                    }
                }
            }
            jobs--
            onDone(r.exceptionOrNull())
        }
    }

    /** The file to print or share as-is. */
    fun workingFile(): File? = working

    override fun onCleared() {
        // Copy the working file synchronously: it is deleted with the cache below otherwise.
        val late = pen?.take()
        if (dirty) kotlinx.coroutines.runBlocking {
            working?.let { f -> if (late != null) runCatching { PdfTools.editMarks(f, late::into) } }
            autosaver.flush()
        }
        dropPen()
        closeRendererLocked()
        (undoStack + redoStack).forEach { it.file.delete() }
        cache.evictAll()
    }
}
