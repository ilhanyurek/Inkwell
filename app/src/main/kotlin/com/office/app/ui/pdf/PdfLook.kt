package com.office.app.ui.pdf

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import kotlin.math.abs
import kotlin.math.min

/**
 * What annotations and form fields look like on their page. Android's PDF engine draws neither, so what the viewer
 * does not draw itself is put into the contents of a copy that is only looked at; the file stays as it is.
 */
internal object PdfLook {

    /** Hidden, or not to be shown on a screen. */
    private const val NOT_SHOWN = 2 or 32

    /** Annotations that have no look of their own, or none that belongs on the page. */
    private val LOOKLESS = setOf("Link", "Popup")

    /** What the viewer draws, whoever made it. */
    private val DRAWN = setOf("Ink", "Highlight", "Underline", "StrikeOut", "Squiggly", "Text")

    private val EFFECT = COSName.getPDFName("BE")
    private val DASH = COSName.getPDFName("D")
    private val STYLE = COSName.getPDFName("S")
    private val CAPTION = COSName.getPDFName("Cap")
    private val LINE_ENDS = COSName.getPDFName("LE")
    private val RICH_TEXT = COSName.getPDFName("RC")
    private val PLAIN_ENDS = setOf("None", "OpenArrow", "ClosedArrow")

    /**
     * Whether annotation [d] is shown as part of the page: form fields, and what other apps made that this app could
     * only draw roughly. Everything else lies over the page, where it can be changed at once.
     */
    fun inPage(d: COSDictionary): Boolean {
        val subtype = d.getNameAsString(COSName.SUBTYPE) ?: return false
        if (subtype in LOOKLESS || subtype in DRAWN || d.getInt(COSName.F, 0) and NOT_SHOWN != 0) return false
        if (stream(d) == null) return false
        return when (subtype) {
            "FreeText" -> !own(d) || d.containsKey(RICH_TEXT)
            "Stamp" -> !own(d) || StampSpec.parse(d.getNameAsString(COSName.NAME), d.getString(COSName.CONTENTS).orEmpty()) == null
            "Square", "Circle", "Polygon" -> special(d)
            "Line", "PolyLine" -> special(d) || d.getBoolean(CAPTION, false) || (d.getDictionaryObject(LINE_ENDS) as? COSArray)
                ?.let { e -> (0 until e.size()).any { (e.getObject(it) as? COSName)?.name?.let { n -> n !in PLAIN_ENDS } == true } } == true
            else -> true
        }
    }

    private fun own(d: COSDictionary) = d.getString(COSName.T) == PdfMarks.AUTHOR

    /** Dashed or cloudy lines. */
    private fun special(d: COSDictionary): Boolean =
        (d.getDictionaryObject(EFFECT) as? COSDictionary)?.getNameAsString(STYLE) == "C" ||
            (d.getDictionaryObject(COSName.BS) as? COSDictionary)?.let { it.getNameAsString(STYLE) == "D" || it.containsKey(DASH) } == true

    /** The look of [d] in its present state, for a check box ticked or not. */
    fun stream(d: COSDictionary): COSStream? {
        val normal = (d.getDictionaryObject(COSName.AP) as? COSDictionary)?.getDictionaryObject(COSName.N) ?: return null
        if (normal is COSStream) return normal
        val states = normal as? COSDictionary ?: return null
        val state = d.getDictionaryObject(COSName.AS) as? COSName ?: return null
        return states.getDictionaryObject(state) as? COSStream
    }

    /** Draws the looks of the annotations [which] picks into the contents of [page] and takes them off its list. */
    fun burn(doc: PDDocument, page: PDPage, which: (COSDictionary) -> Boolean): Int {
        val list = page.annotations
        val chosen = list.filter { which(it.cosObject) }
        if (chosen.isEmpty()) return 0
        val drawn = chosen.filter { it.cosObject.getInt(COSName.F, 0) and NOT_SHOWN == 0 }
            .mapNotNull { a -> stream(a.cosObject)?.let { s -> placement(a, s)?.let { Triple(a, s, it) } } }
        if (drawn.isNotEmpty()) {
            // Other pages may use the same resources; the names added for this page would pile up there.
            page.resources = com.tom_roush.pdfbox.pdmodel.PDResources(COSDictionary(page.resources?.cosObject ?: COSDictionary()).apply { split(COSName.XOBJECT) })
            val fonts = (doc.documentCatalog.cosObject.getDictionaryObject(COSName.ACRO_FORM) as? COSDictionary)?.getDictionaryObject(COSName.DR)
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                for ((a, look, at) in drawn) {
                    if (!look.containsKey(COSName.RESOURCES) && fonts != null && a.subtype == "Widget") look.setItem(COSName.RESOURCES, fonts)
                    // On a layer of the document, it goes with the layer.
                    a.cosObject.getItem(COSName.OC)?.let { if (!look.containsKey(COSName.OC)) look.setItem(COSName.OC, it) }
                    cs.saveGraphicsState()
                    cs.transform(at)
                    cs.drawForm(PDAppearanceStream(look))
                    cs.restoreGraphicsState()
                }
            }
        }
        val gone = chosen.map { it.cosObject }.toSet()
        // A popup belongs to the annotation it shows the text of.
        page.annotations = list.filter { it.cosObject !in gone && !(it.subtype == "Popup" && it.cosObject.getDictionaryObject(COSName.PARENT) in gone) }
        return chosen.size
    }

    private fun COSDictionary.split(key: COSName) {
        (getDictionaryObject(key) as? COSDictionary)?.let { setItem(key, COSDictionary(it)) }
    }

    /** Leads from the look's own coordinates to where the annotation is on the page (ISO 32000-1, 12.5.5). */
    private fun placement(a: PDAnnotation, look: COSStream): Matrix? {
        val rect = numbers(a.cosObject.getDictionaryObject(COSName.RECT)).takeIf { it.size >= 4 } ?: return null
        val box = numbers(look.getDictionaryObject(COSName.BBOX)).takeIf { it.size >= 4 } ?: return null
        val m = numbers(look.getDictionaryObject(COSName.MATRIX)).takeIf { it.size >= 6 } ?: floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
        val xs = FloatArray(4)
        val ys = FloatArray(4)
        for (i in 0..3) {
            val x = box[if (i % 2 == 0) 0 else 2]
            val y = box[if (i < 2) 1 else 3]
            xs[i] = m[0] * x + m[2] * y + m[4]
            ys[i] = m[1] * x + m[3] * y + m[5]
        }
        val w = xs.max() - xs.min()
        val h = ys.max() - ys.min()
        if (w <= 0f || h <= 0f) return null
        val sx = abs(rect[2] - rect[0]) / w
        val sy = abs(rect[3] - rect[1]) / h
        if (sx == 0f || sy == 0f) return null
        return Matrix(sx, 0f, 0f, sy, min(rect[0], rect[2]) - xs.min() * sx, min(rect[1], rect[3]) - ys.min() * sy)
    }

    private fun numbers(a: COSBase?): FloatArray =
        (a as? COSArray)?.let { list -> FloatArray(list.size()) { (list.getObject(it) as? COSNumber)?.floatValue() ?: 0f } } ?: FloatArray(0)

    /**
     * Writes a copy of [file] to [target] in which the pages hold what [inPage] says. False when there is nothing to
     * add and no copy was made.
     */
    fun forViewing(file: File, target: File): Boolean = PdfTools.load(file).use { forViewing(it, target) }

    /** The same for a file that is open already; [doc] is changed by it. */
    fun forViewing(doc: PDDocument, target: File): Boolean {
        if (!bake(doc) { inPage(it) }) return false
        doc.save(target)
        return true
    }

    /**
     * Like [forViewing] for pictures of pages, which show everything that lies on them. Marks without a look of their
     * own get the one they stand for. [pages] are the pages that are needed, all when null.
     */
    fun forPictures(file: File, target: File, pages: List<Int>? = null): Boolean = PdfTools.load(file).use { doc ->
        if (!everything(doc, pages)) return false
        doc.save(target)
        true
    }

    /** Has [use] work with a copy of [file] in which everything that lies on the pages is part of them, if there is anything. */
    inline fun <T> drawnIn(file: File, pages: List<Int>? = null, use: (File) -> T): T {
        val all = File(file.parentFile, "all_${System.nanoTime()}.pdf")
        try {
            return use(if (runCatching { forPictures(file, all, pages) }.getOrDefault(false)) all else file)
        } finally {
            all.delete()
        }
    }

    /** Puts everything that lies on the pages into their contents. Links stay. */
    fun everything(doc: PDDocument, pages: List<Int>? = null): Boolean {
        if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
        val wanted = (pages ?: (0 until doc.numberOfPages).toList()).filter { it in 0 until doc.numberOfPages }
        for (i in wanted) for (a in doc.getPage(i).annotations) {
            if (a.subtype !in LOOKLESS && a.subtype != "Widget" && stream(a.cosObject) == null) runCatching { a.constructAppearances(doc) }
        }
        return bake(doc, wanted) { it.getNameAsString(COSName.SUBTYPE) !in LOOKLESS }
    }

    /** Turns the form and what lies on the pages into plain content, for good. Links and attached files stay. */
    fun flatten(doc: PDDocument) {
        PdfForms.flatten(doc)
        for (page in doc.pages) {
            for (a in page.annotations) if (a.subtype !in LOOKLESS && stream(a.cosObject) == null) runCatching { a.constructAppearances(doc) }
            burn(doc, page) { d ->
                val subtype = d.getNameAsString(COSName.SUBTYPE)
                subtype !in LOOKLESS && subtype != "FileAttachment" && d.getInt(COSName.F, 0) and NOT_SHOWN == 0 && stream(d) != null
            }
        }
    }

    private fun bake(doc: PDDocument, pages: List<Int> = (0 until doc.numberOfPages).toList(), which: (COSDictionary) -> Boolean): Boolean {
        if (doc.isEncrypted) doc.isAllSecurityToBeRemoved = true
        PdfForms.dress(doc)
        var any = 0
        for (i in pages) any += runCatching { burn(doc, doc.getPage(i), which) }.getOrDefault(0)
        return any > 0
    }

    /** What is shown as part of the pages, to find out whether it changed. */
    fun List<AnnotationInfo>.shownInPages(): List<AnnotationInfo> = filter { it.inPage }.map { it.copy(index = 0) }
}
