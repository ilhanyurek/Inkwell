package com.office.app.ui.pdf

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import java.util.Collections
import java.util.IdentityHashMap

/** A page of a rearranged document: page [source] turned by [rotation] more degrees, or an empty page when it is negative. */
data class PagePlace(val source: Int, val rotation: Int = 0) {
    val isBlank get() = source < 0
}

/**
 * Puts the pages of a document in another order, repeats and removes them. Forms, bookmarks, links and page numbers
 * follow their pages, and nothing that belonged to a removed page stays in the file.
 */
internal object PdfArrange {

    private val ATTACHED = COSName.getPDFName("AF")
    private val POPUP = COSName.getPDFName("Popup")
    private val REPLY_TO = COSName.getPDFName("IRT")
    private const val DEEP = 200

    private fun same(): MutableSet<COSDictionary> = Collections.newSetFromMap(IdentityHashMap())

    /** Removes the pages in [indexes]. */
    fun remove(doc: PDDocument, indexes: Collection<Int>) {
        val drop = indexes.toSet()
        arrange(doc, (0 until doc.numberOfPages).filter { it !in drop }.map { PagePlace(it) })
    }

    /** Leaves only the pages in [indexes], as a document of its own: without the files attached to the whole. */
    fun keep(doc: PDDocument, indexes: List<Int>) {
        arrange(doc, indexes.map { PagePlace(it) })
        val catalog = doc.documentCatalog.cosObject
        (catalog.getDictionaryObject(COSName.NAMES) as? COSDictionary)?.removeItem(COSName.EMBEDDED_FILES)
        catalog.removeItem(ATTACHED)
        catalog.removeItem(COSName.COLLECTION)
    }

    fun arrange(doc: PDDocument, places: List<PagePlace>) {
        val pages = doc.pages.toList()
        require(places.any { it.source in pages.indices }) { "A PDF needs at least one page" }
        // Pages can take their size, turn and resources from the branch of the page tree they sit in; write
        // them on each page before it moves to another branch.
        for (p in pages) {
            p.resources = p.resources
            p.mediaBox = p.mediaBox
            p.cropBox = p.cropBox
            p.rotation = p.rotation
        }
        val labels = labels(doc, pages.size)
        val used = HashSet<Int>()
        val result = ArrayList<PDPage>()
        val names = ArrayList<String?>()
        for ((i, place) in places.withIndex()) {
            val page = when {
                place.isBlank -> {
                    // As large as the page before it, or the one after it at the start.
                    val near = result.lastOrNull() ?: places.drop(i).firstOrNull { it.source in pages.indices }?.let { pages[it.source] }
                    val (w, h) = near?.let { PdfMarks.displaySize(it) } ?: (PDRectangle.A4.width to PDRectangle.A4.height)
                    PDPage(PDRectangle(w, h))
                }
                place.source !in pages.indices -> continue
                used.add(place.source) -> pages[place.source]
                else -> twin(doc, pages[place.source])
            }
            result += page
            names += labels?.getOrNull(place.source)
        }
        // Turned only now: a page used twice is copied as it was.
        places.filter { it.isBlank || it.source in pages.indices }.forEachIndexed { i, place ->
            val r = place.rotation % 360
            if (r != 0) result[i].rotation = ((result[i].rotation + r) % 360 + 360) % 360
        }
        val root = doc.documentCatalog.cosObject.getCOSDictionary(COSName.PAGES)
        val kids = COSArray()
        for (p in result) {
            p.cosObject.setItem(COSName.PARENT, root)
            kids.add(p.cosObject)
        }
        root.setItem(COSName.KIDS, kids)
        root.setInt(COSName.COUNT, kids.size())
        if (labels != null) label(doc, names)
        val gone = pages.filterIndexed { i, _ -> i !in used }.map { it.cosObject }
        if (gone.isNotEmpty()) forget(doc, gone, result)
    }

    // --- a page once more -----------------------------------------------------------------------------------

    /** The same page again. What is written on it can be changed on its own; form fields become part of its contents. */
    private fun twin(doc: PDDocument, page: PDPage): PDPage {
        val d = COSDictionary(page.cosObject)
        for (key in listOf(COSName.PARENT, COSName.STRUCT_PARENTS, COSName.B, COSName.ANNOTS, COSName.AA, COSName.METADATA)) d.removeItem(key)
        (d.getDictionaryObject(COSName.CONTENTS) as? COSArray)?.let { list -> d.setItem(COSName.CONTENTS, COSArray().apply { addAll(list) }) }
        val copy = PDPage(d)
        val old = page.annotations.map { it.cosObject }
        if (old.isEmpty()) return copy
        PdfForms.dress(doc)
        val new = IdentityHashMap<COSDictionary, COSDictionary>()
        for (a in old) if (a.getNameAsString(COSName.SUBTYPE) != "Widget") new[a] = COSDictionary(a).apply { removeItem(COSName.STRUCT_PARENT) }
        for (a in new.values) {
            a.setItem(COSName.P, d)
            for (key in listOf(POPUP, COSName.PARENT, REPLY_TO)) {
                val other = a.getDictionaryObject(key) as? COSDictionary ?: continue
                new[other]?.let { a.setItem(key, it) } ?: a.removeItem(key)
            }
        }
        d.setItem(COSName.ANNOTS, COSArray().apply { old.forEach { add(new[it] ?: it) } })
        PdfLook.burn(doc, copy) { it.getNameAsString(COSName.SUBTYPE) == "Widget" }
        return copy
    }

    // --- page numbers --------------------------------------------------------------------------------------

    /** The number or name the document gives each page, or null when it has none of its own. */
    private fun labels(doc: PDDocument, count: Int): List<String?>? {
        if (doc.documentCatalog.cosObject.getDictionaryObject(COSName.PAGE_LABELS) == null) return null
        val names = runCatching { doc.documentCatalog.pageLabels?.labelsByPageIndices?.toList() }.getOrNull()
        return names?.takeIf { it.size == count }
    }

    /** Has each page keep its [names], one range of numbers per page. */
    private fun label(doc: PDDocument, names: List<String?>) {
        val numbers = COSArray()
        names.forEachIndexed { i, name ->
            numbers.add(COSInteger.get(i.toLong()))
            numbers.add(COSDictionary().apply { if (!name.isNullOrEmpty()) setItem(COSName.P, COSString(name)) })
        }
        doc.documentCatalog.cosObject.setItem(COSName.PAGE_LABELS, COSDictionary().apply { setItem(COSName.NUMS, numbers) })
    }

    // --- what is left of removed pages ---------------------------------------------------------------------

    /** Takes everything off [page] that is on it or says what is; the page stays, and so do the ways to it. */
    fun empty(doc: PDDocument, page: PDPage) {
        val catalog = doc.documentCatalog.cosObject
        val d = page.cosObject
        val only = same().apply { add(d) }
        fields(catalog, only)
        structure(catalog, only)
        if (d.containsKey(COSName.B)) {
            catalog.removeItem(COSName.THREADS)
            doc.pages.forEach { it.cosObject.removeItem(COSName.B) }
        }
        val kept = setOf(COSName.TYPE, COSName.PARENT, COSName.MEDIA_BOX, COSName.CROP_BOX, COSName.ROTATE)
        d.keySet().toList().forEach { if (it !in kept) d.removeItem(it) }
    }

    private fun forget(doc: PDDocument, pages: List<COSDictionary>, kept: List<PDPage>) {
        val catalog = doc.documentCatalog.cosObject
        val gone = same().apply { addAll(pages) }
        val leads = Destinations(catalog, gone)
        runCatching { fields(catalog, gone) }
        runCatching { outline(catalog, leads) }
        for (p in kept) runCatching {
            val list = p.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: return@runCatching
            for (i in list.size() - 1 downTo 0) {
                val a = list.getObject(i) as? COSDictionary ?: continue
                if (!leads.gone(a)) continue
                if (a.getNameAsString(COSName.SUBTYPE) == "Link") list.remove(i) else a.removeItem(COSName.A)
            }
        }
        if (leads.lost(catalog.getDictionaryObject(COSName.OPEN_ACTION))) catalog.removeItem(COSName.OPEN_ACTION)
        runCatching { leads.prune() }
        if (pages.any { it.containsKey(COSName.B) }) {
            catalog.removeItem(COSName.THREADS)
            kept.forEach { it.cosObject.removeItem(COSName.B) }
        }
        runCatching { structure(catalog, gone) }
        // Whatever still points at a removed page finds nothing there.
        pages.forEach { it.clear() }
    }

    /** Takes out the form fields whose boxes were all on removed pages. */
    private fun fields(catalog: COSDictionary, gone: Set<COSDictionary>) {
        val form = catalog.getDictionaryObject(COSName.ACRO_FORM) as? COSDictionary ?: return
        val boxes = same()
        for (p in gone) (p.getDictionaryObject(COSName.ANNOTS) as? COSArray)?.let { list ->
            for (i in 0 until list.size()) (list.getObject(i) as? COSDictionary)?.takeIf { it.getNameAsString(COSName.SUBTYPE) == "Widget" }?.let { boxes += it }
        }
        if (boxes.isEmpty()) return
        val dropped = same()
        fun prune(list: COSArray, depth: Int) {
            for (i in list.size() - 1 downTo 0) {
                val f = list.getObject(i) as? COSDictionary ?: continue
                val kids = f.getDictionaryObject(COSName.KIDS) as? COSArray
                if (kids != null && kids.size() > 0 && depth < DEEP) prune(kids, depth + 1)
                if (f in boxes || kids != null && kids.size() == 0) {
                    list.remove(i)
                    dropped += f
                }
            }
        }
        (form.getDictionaryObject(COSName.FIELDS) as? COSArray)?.let { prune(it, 0) }
        (form.getDictionaryObject(COSName.CO) as? COSArray)?.let { order ->
            for (i in order.size() - 1 downTo 0) if (order.getObject(i).let { it is COSDictionary && it in dropped }) order.remove(i)
        }
        // The XML twin of the form still has the values.
        form.removeItem(COSName.XFA)
        dropped.forEach { it.clear() }
    }

    /** Takes out the bookmarks that led to removed pages; one with others below it leads to the first of them. */
    private fun outline(catalog: COSDictionary, leads: Destinations) {
        val root = catalog.getDictionaryObject(COSName.OUTLINES) as? COSDictionary ?: return
        val seen = same()
        /** The number of entries that show below [node] when it is open. */
        fun prune(node: COSDictionary, depth: Int): Int {
            val kept = ArrayList<COSDictionary>()
            var shown = 0
            var child = node.getDictionaryObject(COSName.FIRST) as? COSDictionary
            while (child != null && seen.add(child)) {
                val item = child
                child = item.getDictionaryObject(COSName.NEXT) as? COSDictionary
                val below = if (depth < DEEP) prune(item, depth + 1) else 0
                if (leads.gone(item)) {
                    val first = item.getDictionaryObject(COSName.FIRST) as? COSDictionary ?: continue
                    for (key in listOf(COSName.DEST, COSName.A)) item.setItem(key, first.getItem(key))
                }
                item.removeItem(COSName.SE)
                kept += item
                shown += 1 + if (item.getInt(COSName.COUNT, 0) > 0) below else 0
            }
            kept.forEachIndexed { i, item ->
                item.setItem(COSName.PARENT, node)
                if (i > 0) item.setItem(COSName.PREV, kept[i - 1]) else item.removeItem(COSName.PREV)
                if (i < kept.lastIndex) item.setItem(COSName.NEXT, kept[i + 1]) else item.removeItem(COSName.NEXT)
            }
            if (kept.isEmpty()) {
                for (key in listOf(COSName.FIRST, COSName.LAST, COSName.COUNT)) node.removeItem(key)
            } else {
                node.setItem(COSName.FIRST, kept.first())
                node.setItem(COSName.LAST, kept.last())
                node.setInt(COSName.COUNT, if (node === root || node.getInt(COSName.COUNT, 0) > 0) shown else -shown)
            }
            return shown
        }
        prune(root, 0)
        if (root.getDictionaryObject(COSName.FIRST) == null) catalog.removeItem(COSName.OUTLINES)
    }

    /** Takes the descriptions of what was on removed pages out of the document's structure. */
    private fun structure(catalog: COSDictionary, gone: Set<COSDictionary>) {
        val root = catalog.getDictionaryObject(COSName.STRUCT_TREE_ROOT) as? COSDictionary ?: return
        val pg = COSName.PG
        val seen = same()
        /** True when nothing is left of [node]. */
        fun prune(node: COSDictionary, from: COSDictionary?, depth: Int): Boolean {
            if (!seen.add(node) || depth > 4 * DEEP) return false
            val page = node.getDictionaryObject(pg) as? COSDictionary ?: from
            fun lost(kid: COSBase?): Boolean = when (kid) {
                is COSInteger -> page != null && page in gone
                is COSDictionary -> when (kid.getNameAsString(COSName.TYPE)) {
                    "MCR", "OBJR" -> (kid.getDictionaryObject(pg) as? COSDictionary ?: page).let { it != null && it in gone }
                    else -> prune(kid, page, depth + 1)
                }
                else -> false
            }
            val empty = when (val k = node.getDictionaryObject(COSName.K)) {
                null -> node !== root && page != null && page in gone
                is COSArray -> {
                    val before = k.size()
                    for (i in before - 1 downTo 0) if (lost(k.getObject(i))) k.remove(i)
                    before > 0 && k.size() == 0
                }
                else -> lost(k)
            }
            if (empty) {
                if (node === root) node.removeItem(COSName.K) else node.clear()
            } else if ((node.getDictionaryObject(pg) as? COSDictionary)?.let { it in gone } == true) {
                node.removeItem(pg)
            }
            return empty
        }
        prune(root, null, 0)
    }

    /** Finds out which links and bookmarks lead to pages that are [gone]. */
    private class Destinations(private val catalog: COSDictionary, private val gone: Set<COSDictionary>) {

        private val named = HashMap<String, COSBase>()
        private val leaves = ArrayList<COSDictionary>()
        private val old = catalog.getDictionaryObject(COSName.DESTS) as? COSDictionary

        init {
            old?.keySet()?.forEach { key -> old.getDictionaryObject(key)?.let { named[key.name] = it } }
            val seen = same()
            fun walk(node: COSDictionary, depth: Int) {
                if (!seen.add(node) || depth > DEEP) return
                (node.getDictionaryObject(COSName.NAMES) as? COSArray)?.let { list ->
                    leaves += node
                    for (i in 0 until list.size() - 1 step 2) {
                        val name = (list.getObject(i) as? COSString)?.string ?: continue
                        list.getObject(i + 1)?.let { named[name] = it }
                    }
                }
                (node.getDictionaryObject(COSName.KIDS) as? COSArray)?.let { kids ->
                    for (i in 0 until kids.size()) (kids.getObject(i) as? COSDictionary)?.let { walk(it, depth + 1) }
                }
            }
            ((catalog.getDictionaryObject(COSName.NAMES) as? COSDictionary)?.getDictionaryObject(COSName.DESTS) as? COSDictionary)?.let { walk(it, 0) }
        }

        /** Whether the bookmark or annotation [d] leads to a removed page. */
        fun gone(d: COSDictionary): Boolean = lost(d.getDictionaryObject(COSName.DEST)) || lost(d.getDictionaryObject(COSName.A))

        /** Whether a destination, or the action that goes there, leads to a removed page. */
        fun lost(target: COSBase?, depth: Int = 0): Boolean = when {
            depth > 8 -> false
            target is COSArray -> target.size() > 0 && target.getObject(0).let { it is COSDictionary && it in gone }
            target is COSName -> lost(named[target.name], depth + 1)
            target is COSString -> lost(named[target.string], depth + 1)
            target is COSDictionary -> (target.getNameAsString(COSName.S) ?: "GoTo") == "GoTo" && lost(target.getDictionaryObject(COSName.D), depth + 1)
            else -> false
        }

        /** Drops the names of places on removed pages. */
        fun prune() {
            old?.keySet()?.toList()?.forEach { key -> if (lost(old.getDictionaryObject(key))) old.removeItem(key) }
            for (leaf in leaves) {
                val list = leaf.getDictionaryObject(COSName.NAMES) as? COSArray ?: continue
                for (i in (list.size() / 2 - 1) downTo 0) {
                    if (!lost(list.getObject(2 * i + 1))) continue
                    list.remove(2 * i + 1)
                    list.remove(2 * i)
                }
            }
        }
    }
}
