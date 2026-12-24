package com.office.core.pptx

import com.office.core.docx.LayoutItem
import com.office.core.drawing.Fill
import com.office.core.drawing.Geometry
import com.office.core.drawing.LookReader
import com.office.core.drawing.Palette
import com.office.core.drawing.ShapeLook
import com.office.core.drawing.TextWarp
import com.office.core.drawing.Theme
import com.office.core.drawing.yes
import com.office.core.xml.XmlElement
import com.office.core.zip.ZipPackage
import java.util.Collections
import java.util.IdentityHashMap

private const val EMU_PER_POINT = LookReader.EMU_PER_POINT

/** A slide, a layout, a master or another part of a file that shows drawings, with what belongs to it. */
internal class DrawingPart(val path: String, val root: XmlElement, val rels: Map<String, ZipPackage.Relationship>) {
    val holders: List<Holder> by lazy {
        root.path("cSld", "spTree")?.descendants("sp").orEmpty().mapNotNull { sp -> sp.path("nvSpPr", "nvPr", "ph")?.let { Holder(it.attr("type") ?: "obj", it.attr("idx"), sp) } }
    }
    val showsMaster: Boolean get() = root.attr("showMasterSp").let { it == null || it.yes() }

    fun target(kind: String) = rels.target(kind)

    /** A place on a layout or master that slides fill in. */
    class Holder(val type: String, val index: String?, val shape: XmlElement)
}

internal fun Map<String, ZipPackage.Relationship>.target(kind: String) = values.firstOrNull { it.type.endsWith("/$kind") && !it.external }?.target

/** Finds what the drawings of a file are made of. [plainText] says how their text looks when nothing else does. */
internal class DrawingSource(val pkg: ZipPackage, val plainText: XmlElement? = null, tableStyles: () -> XmlElement? = { null }) {
    val tableStyles: XmlElement? by lazy(tableStyles)
    private val parts = Collections.synchronizedMap(HashMap<String, DrawingPart?>())
    private val signs = Collections.synchronizedMap(IdentityHashMap<XmlElement, SlideSign?>())

    fun xml(path: String): XmlElement? = runCatching { pkg.xml(path) }.getOrNull()

    fun part(path: String?): DrawingPart? = path?.let { parts.getOrPut(it) { xml(it)?.let { root -> DrawingPart(it, root, pkg.relationships(it)) } } }

    fun picture(rels: Map<String, ZipPackage.Relationship>, id: String): Pair<ByteArray, String>? {
        val target = rels[id]?.takeIf { !it.external }?.target ?: return null
        return pkg.bytes(target)?.let { it to target }
    }

    fun pictures(path: String): (String) -> Pair<ByteArray, String>? {
        val rels = pkg.relationships(path)
        return { id -> picture(rels, id) }
    }

    /** [theme] with what the part whose relationships these are has in place of it. */
    fun own(theme: Theme, rels: Map<String, ZipPackage.Relationship>): Theme = rels.target("themeOverride")?.let { theme.over(xml(it), pictures(it)) } ?: theme

    /** The picture of a bullet, which belongs to the one of these parts where [el] was found. */
    fun sign(el: XmlElement, among: List<DrawingPart>): SlideSign? = signs.getOrPut(el) {
        val id = el.child("blip")?.let { it.attr("r:embed") ?: it.attr("embed") } ?: return@getOrPut null
        val home = among.firstOrNull { p -> p.root.descendants("buBlip").any { it === el } } ?: return@getOrPut null
        picture(home.rels, id)?.let { (bytes, path) -> SlideSign(bytes, path) }
    }
}

/**
 * Reads the shapes of [part]. With [empty] places to be filled in are left out. [words] reads the text that stands in the
 * shapes of a Word document.
 */
internal class Scene(
    private val source: DrawingSource, private val part: DrawingPart, private val layout: DrawingPart?, private val master: DrawingPart?, private val palette: Palette, private val number: Int,
    private val empty: Boolean = false, private val words: ((XmlElement) -> List<LayoutItem>)? = null,
) {
    private val map get() = palette.map
    private val looks = LookReader(palette) { id -> source.picture(part.rels, id) }
    var numbered = false
        private set

    private fun sign(el: XmlElement): SlideSign? = source.sign(el, listOfNotNull(part, layout, master))

    fun background(): Fill? {
        val bg = part.root.path("cSld", "bg") ?: return null
        bg.child("bgPr")?.let { return looks.fill(it) }
        val ref = bg.child("bgRef") ?: return null
        return looks.themeFill(ref.attr("idx")?.toIntOrNull() ?: 0, palette.inside(ref))
    }

    fun shapes(tree: XmlElement): List<SlideShape> = ArrayList<SlideShape>().also { collect(tree, null, it) }

    /** What [el] shows that stands in a text, in the box that the text has for it. */
    fun alone(el: XmlElement, width: Long, height: Long): List<SlideShape> {
        val box = Frame(0, 0, width, height)
        val out = ArrayList<SlideShape>()
        when (el.localName) {
            "chart" -> chart(el, box, out)
            "relIds" -> diagram(el, box, out)
            // The places in a canvas are those on paper.
            "wpc" -> {
                val ground = looks.fill(el.child("bg")).takeIf { it != Fill.None }
                val line = looks.line(el.path("whole", "ln"))?.stroke()
                if (ground != null || line != null) out += SlideShape.Figure(box, ShapeLook(fill = ground, stroke = line))
                collect(el, null, out)
            }
            "wgp", "grpSp", "lockedCanvas" -> group(el, null, out, box)
            else -> collect(XmlElement("x", emptyMap(), listOf(el)), null, out, box)
        }
        return out
    }

    /** [box] is the place of a shape that does not say where it is. */
    private fun collect(tree: XmlElement, group: Fill?, out: MutableList<SlideShape>, box: Frame? = null) {
        for (el in tree.elements) runCatching {
            when (el.localName) {
                "sp", "cxnSp", "wsp" -> shape(el, group, out, box)
                "pic" -> picture(el, group, box)?.let { out += it }
                "grpSp", "wgp" -> group(el, group, out)
                "graphicFrame" -> graphic(el, out)
                // Buttons and fields of a form: a picture of them.
                "control" -> (el.child("pic")?.let { picture(it, group) } ?: el.attr("spid")?.let(::oldShape))?.let { out += it }
                // What only newer programs know, with something for all others.
                "AlternateContent" -> (el.child("Fallback")?.takeIf { it.elements.isNotEmpty() } ?: el.child("Choice"))?.let { collect(it, group, out) }
            }
        }
    }

    private fun XmlElement.own(): XmlElement? = elements.firstOrNull { it.localName.startsWith("nv") && it.localName.endsWith("Pr") }
    private fun XmlElement.hidden() = (own()?.child("cNvPr") ?: child("cNvPr"))?.attr("hidden").yes()

    /** The shapes on the layout and the master that this one stands for, the nearer first. */
    private fun above(ph: XmlElement?): List<DrawingPart.Holder> {
        if (ph == null) return emptyList()
        val type = ph.attr("type") ?: "obj"
        val index = ph.attr("idx")
        fun kind(t: String) = when (t) { "title", "ctrTitle" -> "title"; "dt", "ftr", "sldNum", "hdr" -> t; else -> "body" }
        val special = kind(type) != "body"
        val near = layout?.holders.orEmpty().let { all ->
            all.firstOrNull { index != null && it.index == index && (!special || kind(it.type) == kind(type)) } ?: all.firstOrNull { it.type == type } ?: all.firstOrNull { special && kind(it.type) == kind(type) }
        }
        val far = master?.holders.orEmpty().filter { it.shape !== near?.shape }.firstOrNull { it.type == kind(near?.type ?: type) }
        return listOfNotNull(near, far)
    }

    private fun shape(el: XmlElement, group: Fill?, out: MutableList<SlideShape>, box: Frame?) {
        val ph = el.own()?.path("nvPr", "ph")
        if (el.hidden() || empty && ph != null) return
        val above = above(ph)
        val chain = listOf(el) + above.map { it.shape }
        val xfrm = chain.firstNotNullOfOrNull { it.path("spPr", "xfrm")?.takeIf { x -> x.child("ext") != null } }
        val frame = (box?.turnedLike(xfrm) ?: xfrm?.let(::frame))?.let { seen(el, it) } ?: return
        val styled = chain.indexOfFirst { it.child("style") != null }
        val body = el.child("txBody")
        val line = el.localName == "cxnSp" || el.child("cNvCnPr") != null

        // --- text
        val bodyPr = chain.mapNotNull { it.path("txBody", "bodyPr") ?: it.child("bodyPr") }
        val fit = bodyPr.firstNotNullOfOrNull { b -> b.elements.firstOrNull { it.localName.endsWith("Autofit") || it.localName == "spAutoFit" } }
        val reader = TextReader(
            palette, number, link = { id -> part.rels[id]?.takeIf { it.external }?.target },
            scale = fit?.takeIf { it.localName == "normAutofit" }?.share("fontScale") ?: 1f, lessSpace = fit?.share("lnSpcReduction") ?: 0f, picture = ::sign, looks = looks,
        )
        val texts = master?.root?.child("txStyles")
        val kind = above.lastOrNull()?.type ?: ph?.attr("type") ?: if (ph != null) "body" else null
        val lists = chain.map { it.path("txBody", "lstStyle") }
        val rest = when (kind) {
            null -> listOf(source.plainText, texts?.child("otherStyle"))
            "title", "ctrTitle" -> listOf(texts?.child("titleStyle"))
            "dt", "ftr", "sldNum", "hdr" -> listOf(texts?.child("otherStyle"), source.plainText)
            else -> listOf(texts?.child("bodyStyle"))
        }
        val styles = TextStyles(lists + rest, palette, styled + 1, chain.getOrNull(styled)?.path("style", "fontRef"))
        var paragraphs = reader.paragraphs(body, styles)
        if (reader.numbered) numbered = true
        val hasText = paragraphs.any { it.text.isNotBlank() }

        // --- the shape itself
        val geometry = chain.firstNotNullOfOrNull { Geometry.read(it.child("spPr")) } ?: if (line) Geometry.preset("line") else Geometry.RECT
        // A place that was left empty is not seen, whatever its layout would do with it.
        val seen = if (ph != null && !hasText) listOf(el) else chain
        // What a shape says itself and what its own style makes of it count before what it takes over.
        var fill = seen.firstNotNullOfOrNull { looks.fill(it.child("spPr"), group) ?: looks.styleFill(it.child("style")) }
        if (el.attr("useBgFill").yes()) fill = Fill.Behind
        if (geometry.isLine || line) fill = null
        var stroke: LookReader.Line? = null
        for (s in seen) for (l in listOf(looks.line(s.path("spPr", "ln")), looks.styleLine(s.child("style")))) if (l != null) stroke = stroke?.over(l) ?: l
        val shadow = seen.firstOrNull { it.path("spPr", "effectLst") != null || it.path("style", "effectRef") != null }
            ?.let { if (it.path("spPr", "effectLst") != null) looks.shadow(it.child("spPr")) else looks.styleShadow(it.child("style")) }
        val look = ShapeLook(geometry, fill.takeIf { it != Fill.None && (it as? Fill.Solid)?.color?.ushr(24) != 0L }, stroke?.stroke(), shadow)
        val written = el.path("txbx", "txbxContent")?.let { words?.invoke(it) }?.takeIf(::seen)
        if (written != null) {
            val place = place(bodyPr, frame)
            val ink = palette.inside(el.path("style", "fontRef"))
            // Letters that are bent into a form are drawn as those of a slide are.
            if (place.warp != null && written.all { it is LayoutItem.Para }) {
                val bent = written.filterIsInstance<LayoutItem.Para>().map { p -> SlideParagraph(p.runs.map { it.slide(ink) }, alignment = p.alignment, look = p.look) }
                out += SlideShape.TextBox(frame, bent, look, place = place)
            } else out += SlideShape.Words(frame, look, place, written, ink)
            return
        }
        // Where there is nothing but text it is the text that throws the shadow.
        if (shadow != null && look.fill == null) paragraphs = paragraphs.map { p -> p.copy(runs = p.runs.map { if (it.shadow == null) it.copy(shadow = shadow) else it }) }

        val type = ph?.attr("type")
        // Empty places are kept, so that something can be written into them.
        if (hasText || ph != null && body != null && kind !in FURNITURE) {
            val place = place(bodyPr, frame)
            val id = if (empty) null else el.own()?.child("cNvPr")?.attr("id")
            val inner = el.child("txXfrm")?.let(::frame)
            if (inner != null) {
                // The text of a diagram has a place of its own.
                if (look.visible) out += SlideShape.Figure(frame, look)
                out += SlideShape.TextBox(inner, paragraphs, place = place)
            } else out += SlideShape.TextBox(frame, paragraphs, look, type == "title" || type == "ctrTitle", place, id)
        } else if (look.visible) out += SlideShape.Figure(frame, look)
    }

    private fun XmlElement.share(n: String): Float? = attr(n)?.let { v -> if (v.endsWith("%")) v.dropLast(1).toFloatOrNull()?.div(100f) else v.toFloatOrNull()?.div(100000f) }

    private fun seen(items: List<LayoutItem>) = items.any { i -> i !is LayoutItem.Para || i.runs.any { it.picture != null || it.text.isNotBlank() } }

    private fun place(all: List<XmlElement>, frame: Frame): TextPlace {
        fun said(n: String) = all.firstNotNullOfOrNull { it.attr(n) }
        fun inset(n: String, default: Float) = said(n)?.toFloatOrNull()?.div(EMU_PER_POINT) ?: default
        val fit = all.firstNotNullOfOrNull { b -> b.elements.firstOrNull { it.localName.endsWith("Autofit") || it.localName == "spAutoFit" } }
        val bent = all.firstNotNullOfOrNull { it.child("prstTxWarp") }?.takeIf { it.attr("prst") != "textNoShape" }
        return TextPlace(
            inset("lIns", 7.2f), inset("tIns", 3.6f), inset("rIns", 7.2f), inset("bIns", 3.6f),
            anchor = when (said("anchor")) { "ctr" -> 1; "b" -> 2; else -> 0 },
            centered = said("anchorCtr").yes(), wrap = said("wrap") != "none", shrinks = fit?.localName == "normAutofit", fitted = fit?.localName == "spAutoFit",
            turned = when (said("vert")) { "vert", "eaVert", "wordArtVert", "mongolianVert" -> 90f; "vert270" -> 270f; else -> 0f } + (said("rot")?.toFloatOrNull() ?: 0f) / 60000f -
                // It stays upright however the shape is turned.
                if (said("upright").yes()) frame.turned else 0f,
            columns = (said("numCol")?.toIntOrNull() ?: 1).coerceIn(1, 16), columnGap = (said("spcCol")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT,
            warp = bent?.let { TextWarp(it.attr("prst").orEmpty(), Geometry.values(it.child("avLst")).toMap(), stretched = said("fromWordArt").yes()) },
        )
    }

    private fun picture(el: XmlElement, group: Fill?, box: Frame? = null): SlideShape? {
        if (el.hidden()) return null
        val above = above(el.own()?.path("nvPr", "ph"))
        val chain = listOf(el) + above.map { it.shape }
        val frame = (box?.turnedLike(el.path("spPr", "xfrm")) ?: chain.firstNotNullOfOrNull { it.path("spPr", "xfrm")?.takeIf { x -> x.child("ext") != null } }?.let(::frame))?.let { seen(el, it) } ?: return null
        val image = el.child("blipFill")?.let(looks::image) ?: return null
        var stroke: LookReader.Line? = looks.line(el.path("spPr", "ln"))
        looks.styleLine(el.child("style"))?.let { stroke = stroke?.over(it) ?: it }
        val look = ShapeLook(
            chain.firstNotNullOfOrNull { Geometry.read(it.child("spPr")) } ?: Geometry.RECT,
            looks.fill(el.child("spPr"), group).takeIf { it != Fill.None }, stroke?.stroke(), looks.shadow(el.child("spPr")),
        )
        return SlideShape.Picture(frame, image.image, image.path, look, image.cut, image.changes)
    }

    /** Shapes can also be turned by the camera that looks at them. */
    private fun seen(el: XmlElement, frame: Frame): Frame {
        val turn = el.path("spPr", "scene3d", "camera", "rot") ?: return frame
        fun degrees(n: String) = (turn.attr(n)?.toFloatOrNull() ?: 0f) / 60000f
        return if (degrees("lat") != 0f || degrees("lon") != 0f || degrees("rev") == 0f) frame else frame.copy(turned = (frame.turned - degrees("rev")).mod(360f))
    }

    private fun group(el: XmlElement, around: Fill?, out: MutableList<SlideShape>, box: Frame? = null) {
        if (el.hidden()) return
        val pr = el.child("grpSpPr")
        val fill = looks.fill(pr, around) ?: around
        val inside = ArrayList<SlideShape>()
        collect(el, fill, inside)
        val xfrm = pr?.child("xfrm")
        val own = xfrm?.let(::frame)
        val frame = box?.turnedLike(xfrm) ?: own
        val space = xfrm?.let { frame(it, "chOff", "chExt") } ?: own?.copy(turned = 0f, flipH = false, flipV = false)
        out += if (frame == null || space == null || space.width == 0L && space.height == 0L) inside else inside.map { it.at(it.frame.inside(frame, space)) }
    }

    private fun graphic(el: XmlElement, out: MutableList<SlideShape>) {
        if (el.hidden()) return
        val frame = (el.child("xfrm") ?: above(el.own()?.path("nvPr", "ph")).firstNotNullOfOrNull { it.shape.path("spPr", "xfrm") })?.let(::frame) ?: return
        val data = el.path("graphic", "graphicData") ?: return
        data.child("tbl")?.let { tbl ->
            val text = TextReader(palette, number, link = { id -> part.rels[id]?.takeIf { it.external }?.target })
            val lists = listOf(source.plainText, master?.root?.path("txStyles", "otherStyle"))
            out += SlideShape.Table(frame, TableReader(looks, text, source.tableStyles, lists).table(tbl))
            return
        }
        data.child("chart")?.let { return chart(it, frame, out) }
        data.child("relIds")?.let { ids -> diagram(ids, frame, out); return }
        // An object of another program: the picture that was made of it.
        val pic = data.descendants("pic").firstOrNull { it.child("blipFill") != null }
        if (pic != null) pic.child("blipFill")?.let(looks::image)?.let { out += SlideShape.Picture(frame, it.image, it.path, cut = it.cut) }
        else data.descendants("oleObj").firstNotNullOfOrNull { it.attr("spid") }?.let(::oldShape)?.let { out += it.copy(frame = frame) }
    }

    private fun chart(c: XmlElement, frame: Frame, out: MutableList<SlideShape>) {
        val path = (c.attr("r:id") ?: c.attr("id"))?.let { part.rels[it] }?.takeIf { !it.external }?.target ?: return
        val root = source.xml(path) ?: return
        val rels = source.pkg.relationships(path)
        val own = Palette(source.own(palette.theme, rels), root.child("clrMapOvr")?.let(Palette::map)?.takeIf { it.isNotEmpty() } ?: map)
        ChartReader(LookReader(own) { id -> source.picture(rels, id) }, paper = words != null).chart(root)?.let { out += SlideShape.Chart(frame, it) }
    }

    /** PowerPoint 2007 keeps the pictures of such objects in a drawing of the kind that was used before. */
    private fun oldShape(id: String): SlideShape.Picture? = part.rels.values.filter { it.type.endsWith("/vmlDrawing") && !it.external }.firstNotNullOfOrNull { rel ->
        val shape = source.xml(rel.target)?.descendants("shape")?.firstOrNull { it.attr("id") == id || it.attr("o:spid") == id } ?: return@firstNotNullOfOrNull null
        val image = shape.descendants("imagedata").firstOrNull()?.let { it.attr("o:relid") ?: it.attr("r:id") }?.let { source.picture(source.pkg.relationships(rel.target), it) } ?: return@firstNotNullOfOrNull null
        val style = shape.attr("style").orEmpty().split(';').associate { it.substringBefore(':').trim() to it.substringAfter(':', "").trim() }
        fun length(name: String): Long {
            val v = style[name] ?: return 0
            val unit = when { v.endsWith("in") -> 914400.0; v.endsWith("mm") -> 36000.0; v.endsWith("cm") -> 360000.0; v.endsWith("px") -> 9525.0; else -> 12700.0 }
            return ((v.trimEnd { it.isLetter() }.toDoubleOrNull() ?: 0.0) * unit).toLong()
        }
        SlideShape.Picture(Frame(length("left"), length("top"), length("width"), length("height")), image.first, image.second)
    }

    /** A diagram as PowerPoint drew it, or at least what it says. */
    private fun diagram(ids: XmlElement, frame: Frame, out: MutableList<SlideShape>) {
        val data = (ids.attr("r:dm") ?: ids.attr("dm"))?.let { part.rels[it]?.target } ?: return
        val model = source.xml(data)
        val drawing = model?.descendants("dataModelExt")?.firstOrNull()?.attr("relId")?.let { part.rels[it]?.target }
            ?: part.rels.values.filter { it.type.endsWith("/diagramDrawing") }.map { it.target }.let { all -> all.singleOrNull() ?: all.firstOrNull { it.filter(Char::isDigit) == data.filter(Char::isDigit) } }
        val drawn = drawing?.let(source::part)
        val tree = drawn?.root?.child("spTree")
        if (tree != null && tree.elements.any { it.localName == "sp" }) {
            val scene = Scene(source, drawn, null, master, palette, number)
            out += scene.shapes(tree).map { s -> s.at(s.frame.copy(x = s.frame.x + frame.x, y = s.frame.y + frame.y)).let { if (it is SlideShape.TextBox) it.copy(shapeId = null) else it } }
            return
        }
        // PowerPoint 2007 leaves the drawing of it to the program that shows it.
        if (model != null) out += DiagramBoxes(palette, TextReader(palette, number), listOf(source.plainText, master?.root?.path("txStyles", "otherStyle"))).boxes(model, frame)
    }

    private fun frame(xfrm: XmlElement): Frame? = frame(xfrm, "off", "ext")?.turnedLike(xfrm)

    private fun Frame.turnedLike(xfrm: XmlElement?) =
        copy(turned = ((xfrm?.attr("rot")?.toFloatOrNull() ?: 0f) / 60000f).mod(360f), flipH = xfrm?.attr("flipH").yes(), flipV = xfrm?.attr("flipV").yes())

    private fun frame(xfrm: XmlElement, from: String, size: String): Frame? {
        val off = xfrm.child(from)
        val ext = xfrm.child(size) ?: return null
        fun number(el: XmlElement?, n: String) = el?.attr(n)?.toDoubleOrNull()?.toLong() ?: 0L
        return Frame(number(off, "x"), number(off, "y"), number(ext, "cx").coerceAtLeast(0), number(ext, "cy").coerceAtLeast(0))
    }

    private companion object {
        /** Date, footer and number: without text there is nothing to write into them. */
        val FURNITURE = setOf("dt", "ftr", "sldNum", "hdr")
    }
}
