package com.office.core.docx

import com.office.core.drawing.Palette
import com.office.core.drawing.ShapeLook
import com.office.core.drawing.Theme
import com.office.core.drawing.yes
import com.office.core.pptx.DrawingPart
import com.office.core.pptx.DrawingSource
import com.office.core.pptx.Frame
import com.office.core.pptx.Scene
import com.office.core.pptx.SlideShape
import com.office.core.text.Alignment
import com.office.core.xml.XmlElement
import com.office.core.zip.ZipPackage
import java.util.Collections
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** The drawings of a Word document: pictures, shapes, text boxes, groups, charts and diagrams, in the text or at places of their own. */
internal class WordDrawings(private val pkg: ZipPackage) {
    private val source = DrawingSource(pkg)
    private val old = Vml(source)
    private val parts = Collections.synchronizedMap(HashMap<String, DrawingPart>())

    private val palette by lazy { palette(pkg, source) }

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
                "pict", "object" -> old.read(e, home, words)?.let { all ->
                    found = true
                    for (d in all) out += made(d.shapes, d.width, d.height, turned(d.place, d.shapes, d.width, d.height), alignment, d.across)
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
        val content = d.path("graphic", "graphicData")?.elements.orEmpty()
        // A shape without colours and lines cannot be seen; that is something else than a picture that is missing.
        val shapes = content.flatMap { Scene(source, part, null, null, palette, 1, words = words).alone(it, w, h) }
            .ifEmpty { if (content.any { it.localName in SHAPES }) listOf(SlideShape.Figure(Frame(0, 0, w, h), ShapeLook.NONE)) else emptyList() }
        val place = turned(if (d.localName == "anchor") place(d) else null, shapes, w / EMU, h / EMU)
        if (plain(shapes, w, h) != null) return made(shapes, w / EMU, h / EMU, place, alignment)
        // Effects and shapes that are turned take more room in a line than their size says.
        val more = d.child("effectExtent").takeIf { place == null && shapes.isNotEmpty() }
        val (l, t) = number(more, "l").coerceAtLeast(0) to number(more, "t").coerceAtLeast(0)
        return LayoutItem.Picture(
            null, (w + l + number(more, "r").coerceAtLeast(0)) / EMU, (h + t + number(more, "b").coerceAtLeast(0)) / EMU, place?.xAlign ?: alignment, place = place,
            shapes = if (l == 0L && t == 0L) shapes else shapes.map { it.at(it.frame.copy(x = it.frame.x + l, y = it.frame.y + t)) },
        )
    }

    private fun made(seen: List<SlideShape>, width: Float, height: Float, place: PicturePlace?, alignment: Alignment, across: Float = 0f): LayoutItem.Picture {
        val side = place?.xAlign ?: alignment
        val shapes = seen.ifEmpty { listOf(SlideShape.Figure(Frame(0, 0, (width * EMU).toLong(), (height * EMU).toLong()), ShapeLook.NONE)) }
        val p = plain(shapes, (width * EMU).toLong(), (height * EMU).toLong()) ?: return LayoutItem.Picture(null, width, height, side, place = place, shapes = shapes, across = across)
        return LayoutItem.Picture(p.image, width, height, side, PictureView(p.cut.left, p.cut.top, p.cut.right, p.cut.bottom, p.frame.turned), place)
    }

    /** A picture that is nothing but itself: without a frame, a shadow or another form, and as large as all of the drawing. */
    private fun plain(shapes: List<SlideShape>, width: Long, height: Long): SlideShape.Picture? = (shapes.singleOrNull() as? SlideShape.Picture)?.takeIf { p ->
        val cut = p.cut
        abs(p.frame.x) < NEAR && abs(p.frame.y) < NEAR && abs(p.frame.width - width) < NEAR && abs(p.frame.height - height) < NEAR &&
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
        val edge = (a.child("wrapTight") ?: a.child("wrapThrough"))?.child("wrapPolygon")?.elements?.mapNotNull { p ->
            p.attr("x")?.toFloatOrNull()?.let { x -> p.attr("y")?.toFloatOrNull()?.let { y -> x to y } }
        }?.let(::edge)
        val inCell = a.attr("layoutInCell").let { it == null || it.yes() }
        val side = side(a.elements.firstNotNullOfOrNull { it.attr("wrapText") })
        if (simple != null) return PicturePlace(PicturePlace.From.PAGE, at("x"), null, PicturePlace.From.PAGE, at("y"), null, wrap, behind, order, gap("distL"), gap("distT"), gap("distR"), gap("distB"), wide, high, edge = edge, inCell = inCell, side = side)
        return PicturePlace(from(h), offset(h), align(h), from(v), offset(v), align(v), wrap, behind, order, gap("distL"), gap("distT"), gap("distR"), gap("distB"), wide, high, edge = edge, inCell = inCell, side = side)
    }

    companion object {
        /** The colours of a document. */
        fun palette(pkg: ZipPackage?, source: DrawingSource? = pkg?.let { DrawingSource(it) }): Palette {
            if (pkg == null || source == null) return Palette(Theme.read(null), emptyMap())
            val path = DocxReader.part(pkg, "theme").takeIf { it in pkg } ?: pkg.entries.keys.firstOrNull { it.startsWith("word/theme/") && it.endsWith(".xml") }
            val names = runCatching { pkg.xml(DocxReader.part(pkg, "settings")) }.getOrNull()?.child("clrSchemeMapping")?.attributes.orEmpty()
            fun short(name: String) = SHORT[name] ?: name
            return Palette(if (path == null) Theme.read(null) else Theme.read(source.xml(path), source.pictures(path)), names.map { (k, v) -> k.substringAfter(':').let { if (it == "t1" || it == "t2") "tx${it.last()}" else short(it) } to short(v) }.toMap())
        }

        /** The place of something that stands there turned: the text keeps away from where it is seen. */
        fun turned(place: PicturePlace?, shapes: List<SlideShape>, width: Float, height: Float): PicturePlace? {
            val turn = shapes.singleOrNull()?.frame?.turned ?: 0f
            if (place == null || place.wrap == PicturePlace.Wrap.NONE || turn % 180f == 0f || width < 1f || height < 1f) return place
            val (sin, cos) = (turn * PI / 180).let { sin(it).toFloat() to cos(it).toFloat() }
            val all = (place.edge ?: listOf(0f to 0f, 1f to 0f, 1f to 1f, 0f to 1f)).map { (px, py) ->
                val (x, y) = (px - 0.5f) * width to (py - 0.5f) * height
                (x * cos - y * sin) / width + 0.5f to (x * sin + y * cos) / height + 0.5f
            }
            if (place.edge != null) return place.copy(edge = all)
            val (l, r) = all.minOf { it.first } to all.maxOf { it.first }
            val (t, b) = all.minOf { it.second } to all.maxOf { it.second }
            return place.copy(edge = listOf(l to t, r to t, r to b, l to b))
        }

        fun side(name: String?) = when (name) { "left" -> PicturePlace.Side.LEFT; "right" -> PicturePlace.Side.RIGHT; "largest" -> PicturePlace.Side.LARGEST; else -> PicturePlace.Side.BOTH }

        /** An edge whose points are given in 21600ths; null for one that is just the box. */
        fun edge(points: List<Pair<Float, Float>>): List<Pair<Float, Float>>? {
            val all = points.map { (x, y) -> x / 21600 to y / 21600 }
            if (all.size < 3 || all.size > 5000) return null
            // Every point of a box is in one of its corners.
            val (l, r) = all.minOf { it.first } to all.maxOf { it.first }
            val (t, b) = all.minOf { it.second } to all.maxOf { it.second }
            if (r - l < 0.02f || b - t < 0.02f) return null
            fun near(v: Float, a: Float, z: Float) = abs(v - a) < 0.03f || abs(v - z) < 0.03f
            return all.takeUnless { p -> p.all { near(it.first, l, r) && near(it.second, t, b) } }
        }

        private const val EMU = 12700f

        /** A point is not worth a difference. */
        private const val NEAR = 12700L
        private val NOTHING = XmlElement("x", emptyMap(), emptyList())

        /** Kinds of content for newer programs that can be read here. */
        private val KNOWN = setOf("wps", "wpg", "wpc", "wp14", "w14", "w15", "w16se", "a14", "pic14", "wp15", "c14", "c16r2")
        private val SHAPES = setOf("wsp", "wgp", "wpc")

        /** The settings of a document spell the names of its colours out. */
        private val SHORT = mapOf("dark1" to "dk1", "light1" to "lt1", "dark2" to "dk2", "light2" to "lt2", "hyperlink" to "hlink", "followedHyperlink" to "folHlink")
    }
}
