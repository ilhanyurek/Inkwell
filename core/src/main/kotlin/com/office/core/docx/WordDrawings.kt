package com.office.core.docx

import com.office.core.drawing.Palette
import com.office.core.drawing.Theme
import com.office.core.drawing.yes
import com.office.core.pptx.DrawingPart
import com.office.core.pptx.DrawingSource
import com.office.core.pptx.Scene
import com.office.core.pptx.SlideShape
import com.office.core.text.Alignment
import com.office.core.xml.XmlElement
import com.office.core.zip.ZipPackage
import java.util.Collections

/** The drawings of a Word document: pictures, shapes, text boxes, groups, charts and diagrams, in the text or at places of their own. */
internal class WordDrawings(private val pkg: ZipPackage) {
    private val source = DrawingSource(pkg)
    private val parts = Collections.synchronizedMap(HashMap<String, DrawingPart>())

    /** The colours of the document. */
    val palette: Palette by lazy {
        val path = DocxReader.part(pkg, "theme").takeIf { it in pkg } ?: pkg.entries.keys.firstOrNull { it.startsWith("word/theme/") && it.endsWith(".xml") }
        val names = runCatching { pkg.xml(DocxReader.part(pkg, "settings")) }.getOrNull()?.child("clrSchemeMapping")?.attributes.orEmpty()
        fun short(name: String) = SHORT[name] ?: name
        Palette(if (path == null) Theme.read(null) else Theme.read(source.xml(path), source.pictures(path)), names.map { (k, v) -> k.substringAfter(':').let { if (it == "t1" || it == "t2") "tx${it.last()}" else short(it) } to short(v) }.toMap())
    }

    /**
     * Every drawing in [root], a run or something in it, in the order they stand there. [part] is the part of the file it is
     * from, and [words] reads the text of a box. Those that stand in the text have the [alignment] of their paragraph.
     * Null when there is nothing that can be read here, which is something else than drawings that are hidden.
     */
    fun read(root: XmlElement, part: String, alignment: Alignment, words: (XmlElement) -> List<LayoutItem>): List<LayoutItem.Picture>? {
        val home = parts.getOrPut(part) { DrawingPart(part, NOTHING, pkg.relationships(part)) }
        val out = ArrayList<LayoutItem.Picture>()
        var found = false
        fun walk(e: XmlElement) {
            when (e.localName) {
                "drawing" -> for (d in e.elements) if (d.localName == "inline" || d.localName == "anchor") {
                    found = true
                    if (!d.child("docPr")?.attr("hidden").yes() && !d.attr("hidden").yes()) out += drawing(d, home, alignment, words)
                }
                "AlternateContent" -> {
                    // What is written for newer programs, unless it is something that is not known here either.
                    val before = out.size
                    val outside = found
                    found = false
                    e.children("Choice").firstOrNull { c -> c.attr("Requires").orEmpty().split(' ').all { it in KNOWN } }?.let { runCatching { it.elements.forEach(::walk) } }
                    if (out.size == before && !found) e.child("Fallback")?.elements?.forEach(::walk)
                    found = found || outside
                }
                "rPr" -> {}
                else -> e.elements.forEach(::walk)
            }
        }
        walk(root)
        return out.takeIf { found }
    }

    private fun drawing(d: XmlElement, part: DrawingPart, alignment: Alignment, words: (XmlElement) -> List<LayoutItem>): LayoutItem.Picture {
        val size = d.child("extent")
        fun number(e: XmlElement?, n: String) = e?.attr(n)?.toDoubleOrNull()?.toLong() ?: 0L
        val (w, h) = number(size, "cx").coerceAtLeast(0) to number(size, "cy").coerceAtLeast(0)
        val shapes = d.path("graphic", "graphicData")?.elements.orEmpty().flatMap { Scene(source, part, null, null, palette, 1, words = words).alone(it, w, h) }
        val place = if (d.localName == "anchor") place(d) else null
        val plain = plain(shapes)
        if (plain != null) return LayoutItem.Picture(plain.image, w / EMU, h / EMU, place?.xAlign ?: alignment, PictureView(plain.cut.left, plain.cut.top, plain.cut.right, plain.cut.bottom, plain.frame.turned), place)
        // Effects and shapes that are turned take more room in a line than their size says.
        val more = d.child("effectExtent").takeIf { place == null && shapes.isNotEmpty() }
        val (l, t) = number(more, "l").coerceAtLeast(0) to number(more, "t").coerceAtLeast(0)
        return LayoutItem.Picture(
            null, (w + l + number(more, "r").coerceAtLeast(0)) / EMU, (h + t + number(more, "b").coerceAtLeast(0)) / EMU, place?.xAlign ?: alignment, place = place,
            shapes = if (l == 0L && t == 0L) shapes else shapes.map { it.at(it.frame.copy(x = it.frame.x + l, y = it.frame.y + t)) },
        )
    }

    /** A picture that is nothing but itself: without a frame, a shadow or another form. */
    private fun plain(shapes: List<SlideShape>): SlideShape.Picture? = (shapes.singleOrNull() as? SlideShape.Picture)?.takeIf { p ->
        val cut = p.cut
        !p.look.visible && p.look.shadow == null && p.look.geometry.isRectangle && p.changes.none && !p.frame.flipH && !p.frame.flipV &&
            minOf(cut.left, cut.top, cut.right, cut.bottom) >= 0f && cut.left + cut.right < 1f && cut.top + cut.bottom < 1f
    }

    private fun place(a: XmlElement): PicturePlace {
        fun from(e: XmlElement?) = when (e?.attr("relativeFrom")) {
            "page" -> PicturePlace.From.PAGE
            "margin" -> PicturePlace.From.MARGIN
            "leftMargin", "insideMargin", "topMargin" -> PicturePlace.From.BEFORE
            "rightMargin", "outsideMargin", "bottomMargin" -> PicturePlace.From.AFTER
            else -> PicturePlace.From.TEXT
        }
        // Newer files may have a share of the page here, with the place that it was last as something for older programs.
        fun position(name: String) = a.child(name) ?: a.children("AlternateContent").flatMap { it.descendants(name) }.let { all -> all.lastOrNull { it.child("posOffset") != null } ?: all.firstOrNull() }
        fun offset(e: XmlElement?) = (e?.descendants("posOffset")?.firstOrNull()?.text()?.trim()?.toFloatOrNull() ?: 0f) / EMU
        fun align(e: XmlElement?) = DocxImages.align(e?.descendants("align")?.firstOrNull()?.text()?.trim())
        fun gap(n: String) = (a.attr(n)?.toFloatOrNull() ?: 0f).coerceIn(0f, 10f * 914400) / EMU
        val h = position("positionH")
        val v = position("positionV")
        val wrap = when {
            a.child("wrapTopAndBottom") != null -> PicturePlace.Wrap.LINES
            a.child("wrapSquare") != null || a.child("wrapTight") != null || a.child("wrapThrough") != null -> PicturePlace.Wrap.SIDES
            else -> PicturePlace.Wrap.NONE
        }
        val simple = a.child("simplePos").takeIf { a.attr("simplePos").yes() }
        fun at(n: String) = (simple?.attr(n)?.toFloatOrNull() ?: 0f) / EMU
        val order = a.attr("relativeHeight")?.toLongOrNull() ?: 0L
        // Text can only stand in front of what it does not go around.
        val behind = a.attr("behindDoc").yes() && wrap == PicturePlace.Wrap.NONE
        fun share(name: String, amount: String): PicturePlace.Share? {
            // What is the inner margin depends on the page; the size that was written down for it does as well.
            val e = a.child(name)?.takeIf { it.attr("relativeFrom").orEmpty().let { from -> !from.startsWith("inside") && !from.startsWith("outside") } } ?: return null
            val part = e.child(amount)?.text()?.trim()?.toFloatOrNull()?.takeIf { it > 0f } ?: return null
            return PicturePlace.Share(from(e), part / 100_000f)
        }
        val wide = share("sizeRelH", "pctWidth")
        val high = share("sizeRelV", "pctHeight")
        if (simple != null) return PicturePlace(PicturePlace.From.PAGE, at("x"), null, PicturePlace.From.PAGE, at("y"), null, wrap, behind, order, gap("distL"), gap("distT"), gap("distR"), gap("distB"), wide, high)
        return PicturePlace(from(h), offset(h), align(h), from(v), offset(v), align(v), wrap, behind, order, gap("distL"), gap("distT"), gap("distR"), gap("distB"), wide, high)
    }

    private companion object {
        const val EMU = 12700f
        val NOTHING = XmlElement("x", emptyMap(), emptyList())

        /** Kinds of content for newer programs that can be read here. */
        val KNOWN = setOf("wps", "wpg", "wpc", "wp14", "w14", "w15", "w16se", "a14", "pic14", "wp15", "c14", "c16r2")

        /** The settings of a document spell the names of its colours out. */
        val SHORT = mapOf("dark1" to "dk1", "light1" to "lt1", "dark2" to "dk2", "light2" to "lt2", "hyperlink" to "hlink", "followedHyperlink" to "folHlink")
    }
}
