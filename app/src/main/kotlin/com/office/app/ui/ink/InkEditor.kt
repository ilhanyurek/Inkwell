package com.office.app.ui.ink

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.office.core.ink.ImageItem
import com.office.core.ink.InkBox
import com.office.core.ink.InkEdit
import com.office.core.ink.InkItem
import com.office.core.ink.Pen
import com.office.core.ink.Similarity
import com.office.core.ink.Stroke
import com.office.core.ink.TextItem
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** What the user copied, for this and other notebooks. Pictures are read from [mediaDir]. */
object InkClipboard {
    var items: List<InkItem> by mutableStateOf(emptyList())
        private set
    var mediaDir: File? = null
        private set

    fun put(items: List<InkItem>, mediaDir: File?) { this.items = items; this.mediaDir = mediaDir }
}

/** Items of one page the user picked. */
class InkSelection(val page: String, val items: List<InkItem>) {
    val bounds: InkBox = InkBox.around(items) ?: InkBox(0f, 0f, 0f, 0f)
    val strokes: List<Stroke> get() = items.filterIsInstance<Stroke>()
    val text: TextItem? get() = items.singleOrNull() as? TextItem
    val image: ImageItem? get() = items.singleOrNull() as? ImageItem
}

/** Text that is being typed, before it becomes part of the page. */
class InkTyping(
    val page: String,
    /** The text that is changed; null for a new one. */
    val item: TextItem?,
    /** Its top left corner on the page, in points. */
    val x: Float,
    val y: Float,
    val angle: Float,
    /** How wide it may get, in points. */
    val room: Float,
    /** Its width stays as it is, because the user set it. */
    val fixed: Boolean,
    internal val before: List<InkItem>,
) {
    var value by mutableStateOf(TextFieldValue(item?.text.orEmpty(), TextRange(item?.text?.length ?: 0)))
}

/** Everything that can be done to an [InkDocument] besides drawing: selecting, moving, copying, changing colours. */
class InkEditor(
    val doc: InkDocument,
    val settings: InkSettings,
    /** Where the pictures of this document are; null when it cannot hold pictures. */
    val mediaDir: File? = null,
    /** The pages take nothing but lines: no text and no pictures. */
    private val strokesOnly: Boolean = false,
) {
    /** There is something to paste that this document can hold. */
    val canPaste: Boolean get() = InkClipboard.items.any(::takes)

    private fun takes(item: InkItem) = when (item) {
        is Stroke -> true
        is ImageItem -> !strokesOnly && mediaDir != null
        else -> !strokesOnly
    }

    var selection: InkSelection? by mutableStateOf(null)
        private set

    /** The page shown most of. */
    var currentPage: Int by mutableStateOf(0)

    fun select(page: String, items: List<InkItem>) { selection = if (items.isEmpty()) null else InkSelection(page, items) }
    fun clearSelection() { selection = null }

    fun undo(): String? { endTyping(); clearSelection(); return doc.undo() }
    fun redo(): String? { endTyping(); clearSelection(); return doc.redo() }

    // Typing

    var typing: InkTyping? by mutableStateOf(null)
        private set

    /** Opens a text for typing: the one at that place, or a new one that starts there. */
    fun startTyping(pageId: String, item: TextItem?, x: Float, y: Float) {
        endTyping()
        val page = doc.page(pageId) ?: return
        val items = doc.editable(pageId) ?: return
        clearSelection()
        if (item == null) {
            val size = settings.prefs.textSize
            val left = x.coerceIn(4f, max(4f, page.width - 90f))
            val top = (y - size * 0.6f).coerceIn(0f, max(0f, page.height - size * 1.4f))
            typing = InkTyping(pageId, null, left, top, 0f, page.width - left - 6f, false, items)
        } else {
            // The bar shows and changes the look of this text now.
            settings.update { copy(textSize = item.size, textColor = item.color, textBold = item.bold) }
            val corner = item.corners()
            val wraps = InkPainter.textWidth(item.text, item.size, item.bold) > item.width + 0.5f
            typing = InkTyping(pageId, item, corner[0], corner[1], item.angle, if (wraps) item.width else max(item.width, page.width - corner[0] - 6f), wraps, items)
            doc.show(pageId, items.filter { it !== item })
        }
    }

    /** Puts what was typed on the page. Returns false when nothing was being typed. */
    fun endTyping(): Boolean {
        val t = typing ?: return false
        typing = null
        val page = doc.page(t.page) ?: return true
        val text = t.value.text.trimEnd()
        // The old text comes back first, so that undo knows it.
        if (t.item != null) doc.show(t.page, t.before, quiet = true)
        if (text.isBlank()) { if (t.item != null) replace(t.page, t.item, null); return true }
        val p = settings.prefs
        val color = page.visible(p.textColor)
        if (t.item != null && t.item.text == text && t.item.size == p.textSize && t.item.color == color && t.item.bold == p.textBold) {
            doc.show(t.page, t.before)
            return true
        }
        val width = if (t.fixed) t.room else min(t.room, InkPainter.textWidth(text, p.textSize, p.textBold) + 1f)
        val height = InkPainter.textHeight(text, width, p.textSize, p.textBold)
        // The corner stays where it is, also when the text stands at an angle.
        val turn = Similarity.about(0f, 0f, 1f, t.angle)
        val item = TextItem(text, t.x + turn.x(width / 2, height / 2) - width / 2, t.y + turn.y(width / 2, height / 2) - height / 2, width, height, p.textSize, color, t.angle, p.textBold)
        if (t.item == null) add(t.page, item) else replace(t.page, t.item, item)
        return true
    }

    fun add(page: String, item: InkItem) {
        val items = doc.editable(page) ?: return
        doc.edit(page, items + item)
    }

    /** Puts [after] in the place of [before] on a page; `null` takes it away. */
    fun replace(page: String, before: InkItem, after: InkItem?) {
        val items = doc.editable(page) ?: return
        doc.edit(page, items.mapNotNull { if (it === before) after else it })
    }

    /** Changes the selected items and keeps the new ones selected. */
    private fun change(edit: (List<InkItem>) -> List<InkItem>) {
        val s = selection ?: return
        val items = doc.editable(s.page) ?: return
        val after = edit(s.items)
        val by = java.util.IdentityHashMap<InkItem, InkItem>()
        s.items.forEachIndexed { i, it -> by[it] = after[i] }
        doc.edit(s.page, items.map { by[it] ?: it })
        select(s.page, after)
    }

    fun deleteSelection() {
        val s = selection ?: return
        val items = doc.editable(s.page) ?: return
        val gone = identitySet(s.items)
        clearSelection()
        doc.edit(s.page, items.filter { it !in gone })
    }

    fun recolor(rgb: Int) {
        val page = doc.page(selection?.page ?: return) ?: return
        change { l -> l.map { page.recolored(it, if (it is Stroke && it.pen == Pen.HIGHLIGHTER) rgb else page.visible(rgb)) } }
    }

    /** Makes the selected lines thicker or thinner by the same share. */
    fun thicken(by: Float) = change { l ->
        l.map { item ->
            if (item !is Stroke) item
            else {
                val range = InkPrefs.widths(item.pen)
                val f = (item.width * by).coerceIn(range.start * 0.5f, range.endInclusive * 2f) / item.width
                item.copy(width = item.width * f, points = FloatArray(item.points.size) { i -> if (i % 3 == 2) item.points[i] * f else item.points[i] })
            }
        }
    }

    /** Puts slanted handwriting on level lines. Shapes, text and pictures stay as they are. */
    fun straighten() = change { l ->
        val writing = l.filter { it is Stroke && !it.straight && !it.closed && it.pen != Pen.HIGHLIGHTER }.map { it as Stroke }
        val level = InkEdit.straighten(writing).iterator()
        val moved = identitySet(writing)
        l.map { if (it in moved) level.next() else it }
    }

    fun transformSelection(t: Similarity, toPage: String = selection?.page.orEmpty()) {
        val s = selection ?: return
        if (toPage == s.page || doc.page(toPage) == null) { change { l -> l.map { it.transformed(t) } }; return }
        // Dropped on another page: gone from this one, there on that one, in one step.
        val from = doc.editable(s.page) ?: return
        val to = doc.editable(toPage) ?: return
        val gone = identitySet(s.items)
        val moved = s.items.map { it.transformed(t) }
        doc.edit(mapOf(s.page to from.filter { it !in gone }, toPage to to + moved))
        select(toPage, moved)
    }

    fun copySelection() { selection?.let { InkClipboard.put(it.items, mediaDir) } }

    fun cutSelection() { copySelection(); deleteSelection() }

    fun duplicateSelection() {
        val s = selection ?: return
        val page = doc.page(s.page) ?: return
        val items = doc.editable(s.page) ?: return
        // Beside the original, but still on the page.
        val dx = if (s.bounds.right + 16 < page.width) 14f else -14f
        val dy = if (s.bounds.bottom + 16 < page.height) 14f else -14f
        val twins = s.items.map { it.transformed(Similarity.move(dx, dy)) }
        doc.edit(s.page, items + twins)
        select(s.page, twins)
    }

    /** Puts the copied items on a page, around ([x], [y]) or in its middle. */
    fun paste(pageId: String, x: Float? = null, y: Float? = null) {
        val page = doc.page(pageId) ?: return
        val items = doc.editable(pageId) ?: return
        val taken = InkClipboard.items.filter(::takes)
        val box = InkBox.around(taken) ?: return
        val copied = taken.mapNotNull { item ->
            if (item is ImageItem) {
                // The picture has to be in this notebook too.
                val dir = mediaDir ?: return@mapNotNull null
                val source = InkClipboard.mediaDir?.let { File(it, item.media) } ?: return@mapNotNull null
                val target = File(dir, item.media)
                if (!target.exists() && runCatching { dir.mkdirs(); source.copyTo(target) }.isFailure) return@mapNotNull null
            }
            item
        }
        if (copied.isEmpty()) return
        val fit = min(1f, min(page.width * 0.96f / max(box.width, 1f), page.height * 0.96f / max(box.height, 1f)))
        val cx = (x ?: (page.width / 2)).coerceIn(box.width * fit / 2, max(box.width * fit / 2, page.width - box.width * fit / 2))
        val cy = (y ?: (page.height / 2)).coerceIn(box.height * fit / 2, max(box.height * fit / 2, page.height - box.height * fit / 2))
        val t = Similarity.about(box.centerX, box.centerY, fit, 0f).then(Similarity.move(cx - box.centerX, cy - box.centerY))
        val pasted = copied.map { it.transformed(t) }
        doc.edit(pageId, items + pasted)
        select(pageId, pasted)
    }

    fun selectAll(page: String) { doc.items(page)?.let { select(page, it) } }

    fun clearPage(page: String) {
        clearSelection()
        val items = doc.editable(page) ?: return
        if (items.isNotEmpty()) doc.edit(page, emptyList())
    }

    companion object {
        fun identitySet(items: Collection<InkItem>): Set<InkItem> =
            java.util.Collections.newSetFromMap(java.util.IdentityHashMap<InkItem, Boolean>()).apply { addAll(items) }
    }
}
