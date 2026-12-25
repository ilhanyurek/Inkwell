package com.office.app.ui.pdf

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionNamed
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitRectangleDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.min

/** Places on a page that lead to page [toPage] of the document (at height [toY] of it), or to a web or mail [address]. */
data class PageLink(val page: Int, val boxes: List<PageBox>, val toPage: Int = -1, val toY: Float? = null, val address: String? = null) {
    operator fun contains(p: PagePoint) = boxes.any { p.x in it.left..it.right && p.y in it.top..it.bottom }
}

/** What the viewer has to know about a file besides its pages, read in one go. */
internal class PdfContents(
    val fields: List<FormField>,
    val marks: List<AnnotationInfo>,
    val outline: List<OutlineItem>,
    val links: List<PageLink>,
    /** The protection the file had. It is taken off, so that the pages can be changed. */
    val lock: PdfLock?,
    /** The pages hold more than the file's own contents; what to show is in the other file. */
    val drawn: Boolean,
    /** Someone signed the file digitally. */
    val signed: Boolean,
) {
    companion object {
        /** Reads [file] and writes it to [shown] as it is to be looked at, when that differs. */
        fun read(file: File, shown: File): PdfContents = PdfTools.load(file).use { doc ->
            val lock = PdfLock.of(doc, "")
            if (lock != null) {
                doc.isAllSecurityToBeRemoved = true
                PdfTools.saveInPlace(doc, file)
            }
            val pages = PageIndex(doc)
            val fields = runCatching { PdfForms.fields(doc) }.getOrDefault(emptyList())
            val marks = runCatching { MarkReader.read(doc) }.getOrDefault(emptyList())
            val outline = runCatching { outline(doc, pages) }.getOrDefault(emptyList())
            val links = runCatching { links(doc, pages) }.getOrDefault(emptyList())
            val signed = runCatching { doc.signatureDictionaries.isNotEmpty() }.getOrDefault(false)
            // Last, for it changes the pages.
            val drawn = (fields.isNotEmpty() || marks.any { it.inPage }) && runCatching { PdfLook.forViewing(doc, shown) }.getOrDefault(false)
            PdfContents(fields, marks, outline, links, lock, drawn, signed)
        }

        /** The bookmarks one below the other, with how deep they are nested. */
        fun outline(doc: PDDocument, pages: PageIndex = PageIndex(doc)): List<OutlineItem> {
            val out = ArrayList<OutlineItem>()
            val seen = IdentityHashMap<COSDictionary, Unit>()
            fun walk(node: PDOutlineNode, level: Int) {
                var item: PDOutlineItem? = node.firstChild
                while (item != null && out.size < MAX_ITEMS && seen.put(item.cosObject, Unit) == null) {
                    val to = runCatching { pages.of(item!!.destination ?: (item!!.action as? PDActionGoTo)?.destination) }.getOrNull()
                    out += OutlineItem(item.title.orEmpty().trim(), level, to?.first ?: -1, to?.second)
                    if (level < MAX_DEPTH) walk(item, level + 1)
                    item = item.nextSibling
                }
            }
            doc.documentCatalog.documentOutline?.let { walk(it, 0) }
            return out.filter { it.title.isNotEmpty() }
        }

        private fun links(doc: PDDocument, pages: PageIndex): List<PageLink> {
            val out = ArrayList<PageLink>()
            doc.pages.forEachIndexed { i, page ->
                for (a in runCatching { page.annotations }.getOrDefault(emptyList())) {
                    if (a is PDAnnotationLink && !a.isHidden) runCatching { link(page, i, a, pages, doc.numberOfPages) }.getOrNull()?.let { out += it }
                }
            }
            return out
        }

        private fun link(page: PDPage, index: Int, a: PDAnnotationLink, pages: PageIndex, count: Int): PageLink? {
            val action = a.action
            val boxes = boxes(page, a).ifEmpty { return null }
            if (action is PDActionURI) return address(action.uri)?.let { PageLink(index, boxes, address = it) }
            if (action is PDActionNamed) {
                val to = when (action.n) { "NextPage" -> index + 1; "PrevPage" -> index - 1; "FirstPage" -> 0; "LastPage" -> count - 1; else -> -1 }
                return if (to in 0 until count) PageLink(index, boxes, to) else null
            }
            val (to, y) = pages.of(a.destination ?: (action as? PDActionGoTo)?.destination) ?: return null
            return PageLink(index, boxes, to, y)
        }

        /** Only what a link in a document may well open: web pages, mail and phone numbers. */
        private fun address(uri: String?): String? {
            val s = uri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (s.startsWith("www.", ignoreCase = true)) return "https://$s"
            return s.takeIf { it.substringBefore(':', "").lowercase() in setOf("http", "https", "mailto", "tel") }
        }

        /** A link over several lines of text has a box for each. */
        private fun boxes(page: PDPage, a: PDAnnotationLink): List<PageBox> {
            fun box(xs: List<Float>, ys: List<Float>): PageBox {
                val p = PdfTools.fromUser(page, xs.min(), ys.min())
                val q = PdfTools.fromUser(page, xs.max(), ys.max())
                return PageBox(min(p.x, q.x), min(p.y, q.y), max(p.x, q.x), max(p.y, q.y))
            }
            val quads = (a.cosObject.getDictionaryObject(COSName.QUADPOINTS) as? COSArray)
                ?.let { q -> (0 until q.size()).map { (q.getObject(it) as? COSNumber)?.floatValue() ?: 0f } }?.chunked(8)?.filter { it.size == 8 }.orEmpty()
            if (quads.isNotEmpty()) return quads.map { q -> box(q.filterIndexed { i, _ -> i % 2 == 0 }, q.filterIndexed { i, _ -> i % 2 == 1 }) }
            val r = a.rectangle ?: return emptyList()
            return listOf(box(listOf(r.lowerLeftX, r.upperRightX), listOf(r.lowerLeftY, r.upperRightY)))
        }

        private const val MAX_ITEMS = 5_000
        private const val MAX_DEPTH = 8
    }

    /** Finds the pages that bookmarks and links lead to. */
    class PageIndex(private val doc: PDDocument) {
        private val at = IdentityHashMap<COSDictionary, Int>().apply { doc.pages.forEachIndexed { i, p -> put(p.cosObject, i) } }

        /** The page [d] leads to, and how far down on it. */
        fun of(d: PDDestination?): Pair<Int, Float?>? {
            val to = (if (d is PDNamedDestination) doc.documentCatalog.findNamedDestinationPage(d) else d) as? PDPageDestination ?: return null
            val page = to.page
            val index = if (page != null) at[page.cosObject] ?: return null else to.pageNumber
            if (index !in 0 until at.size) return null
            val top = when (to) {
                is PDPageXYZDestination -> to.top
                is PDPageFitWidthDestination -> to.top
                is PDPageFitRectangleDestination -> to.top
                else -> -1
            }
            val shown = page ?: doc.getPage(index)
            // Turned pages would need the place across the page, too.
            return index to if (top > 0 && shown.rotation % 360 == 0) PdfTools.fromUser(shown, 0f, top.toFloat()).y.coerceIn(0f, 1f).takeIf { it > 0.01f } else null
        }
    }
}

/** Keeps a document open for questions about its text, which mostly come one after another. */
internal class PdfReader(private val file: File, private val scope: CoroutineScope) {
    private val turn = Mutex()
    private var doc: PDDocument? = null
    private var rest: Job? = null
    @Volatile private var closed = false

    suspend fun <T> ask(question: (PDDocument) -> T): T = turn.withLock {
        rest?.cancel()
        withContext(Dispatchers.IO) { question(doc ?: PdfTools.load(file).also { doc = it }) }.also {
            // A document takes a good deal of memory, and other tabs have theirs.
            rest = scope.launch { if (!closed) delay(REST_MS); turn.withLock { shut() } }
        }
    }

    private suspend fun shut() {
        val d = doc ?: return
        doc = null
        withContext(Dispatchers.IO) { runCatching { d.close() } }
    }

    fun close() {
        closed = true
        rest?.cancel()
        scope.launch { turn.withLock { shut() } }
    }

    private companion object {
        const val REST_MS = 20_000L
    }
}
