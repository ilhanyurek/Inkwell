package com.office.app.ui.ink

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.office.core.ink.InkItem
import com.office.core.ink.Paper
import com.office.core.ink.Pen
import com.office.core.ink.Stroke
import com.office.core.ink.TextItem

/** A page of a PDF file that lies under the ink. */
@Immutable
data class PdfRef(val file: String, val page: Int)

/** One page that can be written on. Sizes are in points. */
@Immutable
data class InkPage(
    val id: String,
    val width: Float,
    val height: Float,
    val paper: Paper = Paper(),
    val pdf: PdfRef? = null,
    val bookmarked: Boolean = false,
) {
    /** Ink has to stand out from a dark sheet; PDF pages are light. */
    val dark: Boolean get() = pdf == null && paper.dark

    /** Black ink turns white on a dark sheet, as nobody could see it otherwise. */
    fun visible(rgb: Int): Int = if (dark) Paper.readable(rgb, paper.color) else rgb

    /** The inside of a shape drawn in this colour. */
    fun inside(rgb: Int): Int = if (dark) Paper.blend(paper.color, rgb, 0.28f) else Stroke.tint(rgb)

    fun recolored(item: InkItem, rgb: Int): InkItem = if (item is Stroke) item.copy(color = rgb, fill = item.fill?.let { inside(rgb) }) else item.recolored(rgb)

    /** The same page on other paper, and [items] in colours that can be seen there. */
    fun on(paper: Paper, items: List<InkItem>): Pair<InkPage, List<InkItem>> {
        val page = copy(paper = paper)
        if (pdf != null || (page.paper.dark == this.paper.dark)) return page to items
        // What was turned for the dark sheet turns back on a light one.
        fun ink(rgb: Int): Int = Paper.turned(rgb).takeIf { this.paper.dark && !Paper.shows(it, this.paper.color) } ?: Paper.readable(rgb, paper.color)
        return page to items.map { i ->
            when {
                i is Stroke && i.pen != Pen.HIGHLIGHTER -> page.recolored(i, ink(i.color))
                i is TextItem -> page.recolored(i, ink(i.color))
                else -> i
            }
        }
    }

    companion object {
        const val A4_WIDTH = 595f
        const val A4_HEIGHT = 842f
    }
}

/**
 * Pages with what is written on them, and the way back: every change can be undone. The lists never change; an edit
 * puts a new list in place, so they can be read from any thread. Everything here is called on the main thread.
 */
class InkDocument(
    pages: List<InkPage>,
    /** Reads the contents of a page. Called in the background. */
    private val load: (InkPage) -> List<InkItem>,
    private val background: (Runnable) -> Unit = { Thread(it, "ink-load").start() },
    private val main: (Runnable) -> Unit = { android.os.Handler(android.os.Looper.getMainLooper()).post(it) },
) {
    var pages: List<InkPage> by mutableStateOf(pages)
        private set

    /** What is shown. While something is erased or moved this is ahead of [settled]. */
    private val contents = HashMap<String, List<InkItem>>()

    /** What the last finished step left behind: this is what gets saved. */
    private val settled = HashMap<String, List<InkItem>>()
    private val loading = HashSet<String>()

    /** Pages that could not be read from their files; they are shown empty and must not be written over. */
    private var unreadable by mutableStateOf(emptySet<String>())

    private class Step(
        val pagesBefore: List<InkPage>, val pagesAfter: List<InkPage>,
        val before: Map<String, List<InkItem>>, val after: Map<String, List<InkItem>>,
    )

    private val past = ArrayDeque<Step>()
    private val future = ArrayDeque<Step>()

    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    /** Told about pages whose contents changed or arrived, and null when the list of pages changed. */
    private val listeners = ArrayList<(String?) -> Unit>()
    fun listen(l: (String?) -> Unit) { listeners += l }
    fun unlisten(l: (String?) -> Unit) { listeners -= l }
    private fun tell(id: String?) = listeners.toList().forEach { it(id) }

    /** Pages changed since they were last saved; `true` in [structureChanged] when the list of pages did. */
    private val unsaved = HashSet<String>()
    var structureChanged = false
        private set
    val hasUnsaved: Boolean get() = unsaved.isNotEmpty() || structureChanged

    /** Told after every step that there is something to save. */
    var onUnsaved: () -> Unit = {}

    /** What has to be written now. The caller writes it, so it counts as saved. */
    fun takeUnsaved(): Map<String, List<InkItem>> {
        val out = unsaved.mapNotNull { id -> settled[id]?.let { id to it } }.toMap()
        unsaved.clear()
        structureChanged = false
        return out
    }

    /** Saving failed: the pages still have to be written. */
    fun keepUnsaved(ids: Collection<String>) { unsaved += ids; structureChanged = true }

    fun page(id: String): InkPage? = pages.firstOrNull { it.id == id }
    fun indexOf(id: String): Int = pages.indexOfFirst { it.id == id }

    /** The contents of a page, or null while they are being read; the listeners are told when they are there. */
    fun items(id: String): List<InkItem>? {
        contents[id]?.let { return it }
        val page = page(id) ?: return null
        if (loading.add(id)) {
            background {
                val read = runCatching { load(page) }.getOrNull()
                main {
                    loading -= id
                    if (id !in contents) {
                        if (read == null) unreadable += id
                        contents[id] = read ?: emptyList()
                        settled[id] = contents.getValue(id)
                        tell(id)
                    }
                }
            }
        }
        return null
    }

    /** The contents of a page that may be changed: null while they are being read, and for good when they cannot be read. */
    fun editable(id: String): List<InkItem>? = if (id in unreadable) null else items(id)

    /** Whether the page has contents this app cannot read. Drawing on it would lose them. */
    fun isUnreadable(id: String): Boolean = id in unreadable

    /** Takes over contents that were read elsewhere: a step that changes them needs to know what was there. */
    fun adopt(id: String, items: List<InkItem>) {
        if (id in contents) return
        contents[id] = items
        settled[id] = items
        tell(id)
    }

    /** All pages that were read, as they would be saved now. For exports, which run in the background. */
    fun snapshot(): Map<String, List<InkItem>> = HashMap(settled)

    // Changing

    /**
     * Shows new contents without making it a step: while the eraser or a selection is moving. [quiet] when a step
     * follows at once.
     */
    fun show(id: String, items: List<InkItem>, quiet: Boolean = false) {
        contents[id] = items
        if (!quiet) tell(id)
    }

    /** Turns what is shown now into a step that goes back to [before]. */
    fun commit(before: Map<String, List<InkItem>>) {
        val changed = before.filter { (id, items) -> contents[id] !== items }
        if (changed.isEmpty()) return
        push(Step(pages, pages, changed, changed.keys.associateWith { contents.getValue(it) }))
        changed.keys.forEach { settled[it] = contents.getValue(it) }
        unsaved += changed.keys
        onUnsaved()
    }

    fun edit(id: String, items: List<InkItem>) = edit(mapOf(id to items))

    /** One step that changes the contents of some pages and, if given, the pages themselves. */
    fun edit(changes: Map<String, List<InkItem>>, pages: List<InkPage> = this.pages) {
        // The contents of a page nobody has looked at yet stay in their file.
        val before = changes.keys.associateWith { contents[it] ?: emptyList() }
        val step = Step(this.pages, pages, before, changes)
        if (step.pagesBefore == step.pagesAfter && changes.isEmpty()) return
        push(step)
        apply(step.pagesAfter, changes)
    }

    private fun push(step: Step) {
        past.addLast(step)
        while (past.size > LIMIT) past.removeFirst()
        future.clear()
        refresh()
    }

    private fun apply(pages: List<InkPage>, changes: Map<String, List<InkItem>>) {
        contents += changes
        settled += changes
        unsaved += changes.keys
        if (pages != this.pages) {
            this.pages = pages
            structureChanged = true
            tell(null)
        }
        changes.keys.forEach { tell(it) }
        onUnsaved()
    }

    private fun refresh() { canUndo = past.isNotEmpty(); canRedo = future.isNotEmpty() }

    /** Goes back one step. Returns the page to look at. */
    fun undo(): String? {
        val s = past.removeLastOrNull() ?: return null
        future.addLast(s)
        apply(s.pagesBefore, s.before)
        refresh()
        return s.before.keys.firstOrNull() ?: moved(s.pagesAfter, s.pagesBefore)
    }

    fun redo(): String? {
        val s = future.removeLastOrNull() ?: return null
        past.addLast(s)
        apply(s.pagesAfter, s.after)
        refresh()
        return s.after.keys.firstOrNull() ?: moved(s.pagesBefore, s.pagesAfter)
    }

    /** The first page that is new or different in [to]. */
    private fun moved(from: List<InkPage>, to: List<InkPage>): String? = to.indices.firstOrNull { from.getOrNull(it) != to[it] }?.let { to[it].id }

    /** Takes back the last step for good: a palm drew it before the pen came down. */
    fun forgetLast() {
        val s = past.removeLastOrNull() ?: return
        apply(s.pagesBefore, s.before)
        refresh()
    }

    companion object {
        const val LIMIT = 300
    }
}
