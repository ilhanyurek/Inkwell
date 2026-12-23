package com.office.core.pptx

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
import java.io.InputStream
import java.util.IdentityHashMap

/** Reads PowerPoint presentations: the slides with everything their layouts, masters and themes say about them. */
object PptxReader {

    fun read(input: InputStream): Presentation = read(ZipPackage.read(input))

    fun read(pkg: ZipPackage): Presentation = SlideReader(pkg).presentation()
}

private const val EMU_PER_POINT = LookReader.EMU_PER_POINT

private class SlideReader(private val pkg: ZipPackage) {

    /** A slide, a layout or a master with what belongs to it. */
    private class Part(val path: String, val root: XmlElement, val rels: Map<String, ZipPackage.Relationship>) {
        val holders: List<Holder> by lazy {
            root.path("cSld", "spTree")?.descendants("sp").orEmpty().mapNotNull { sp -> sp.path("nvSpPr", "nvPr", "ph")?.let { Holder(it.attr("type") ?: "obj", it.attr("idx"), sp) } }
        }
        val showsMaster: Boolean get() = root.attr("showMasterSp").let { it == null || it.yes() }
    }

    /** A place on a layout or master that slides fill in. */
    private class Holder(val type: String, val index: String?, val shape: XmlElement)

    private class Backdrop(val shapes: List<SlideShape>, val numbered: Boolean)

    private val presentationPath = pkg.relationships("").values.firstOrNull { it.type.endsWith("/officeDocument") }?.target ?: "ppt/presentation.xml"
    private val pres = pkg.xml(presentationPath) ?: throw IllegalArgumentException("Missing presentation part")
    private val presRels = pkg.relationships(presentationPath)
    private val tableStyles: XmlElement? by lazy { presRels.values.firstOrNull { it.type.endsWith("/tableStyles") }?.target?.let(::xml) }
    private val parts = HashMap<String, Part?>()
    private val themes = HashMap<String?, Theme>()
    private val backdrops = HashMap<Any, Backdrop>()
    private val signs = IdentityHashMap<XmlElement, SlideSign?>()

    private fun xml(path: String): XmlElement? = runCatching { pkg.xml(path) }.getOrNull()

    private fun part(path: String?): Part? = path?.let { parts.getOrPut(it) { xml(it)?.let { root -> Part(it, root, pkg.relationships(it)) } } }

    private fun Map<String, ZipPackage.Relationship>.target(kind: String) = values.firstOrNull { it.type.endsWith("/$kind") && !it.external }?.target
    private fun Part.target(kind: String) = rels.target(kind)

    private fun picture(rels: Map<String, ZipPackage.Relationship>, id: String): Pair<ByteArray, String>? {
        val target = rels[id]?.takeIf { !it.external }?.target ?: return null
        return pkg.bytes(target)?.let { it to target }
    }

    private fun pictures(path: String): (String) -> Pair<ByteArray, String>? {
        val rels = pkg.relationships(path)
        return { id -> picture(rels, id) }
    }

    /** [theme] with what the part whose relationships these are has in place of it. */
    private fun own(theme: Theme, rels: Map<String, ZipPackage.Relationship>): Theme = rels.target("themeOverride")?.let { theme.over(xml(it), pictures(it)) } ?: theme

    fun presentation(): Presentation {
        val size = pres.child("sldSz")
        val ids = pres.child("sldIdLst")?.children("sldId").orEmpty().mapNotNull { id -> (id.attr("r:id") ?: id.attr("id"))?.let { presRels[it]?.target } }
        val first = pres.attr("firstSlideNum")?.toIntOrNull() ?: 1
        val slides = ids.mapIndexedNotNull { i, path -> xml(path)?.let { slide(Part(path, it, pkg.relationships(path)), first + i) } }
        return Presentation(size?.attr("cx")?.toLongOrNull()?.takeIf { it > 0 } ?: 12192000L, size?.attr("cy")?.toLongOrNull()?.takeIf { it > 0 } ?: 6858000L, slides)
    }

    private fun slide(part: Part, number: Int): Slide {
        val layout = part(part.target("slideLayout"))
        val master = part(layout?.target("slideMaster"))
        val common = themes.getOrPut(master?.path) {
            val path = master?.target("theme") ?: presRels.target("theme")
            if (path == null) Theme.read(null) else Theme.read(xml(path), pictures(path))
        }
        val theme = own(layout?.let { own(common, it.rels) } ?: common, part.rels)
        val own = part.root.path("clrMapOvr", "overrideClrMapping") ?: layout?.root?.path("clrMapOvr", "overrideClrMapping")
        val map = Palette.map(own ?: master?.root?.child("clrMap"))
        val palette = Palette(theme, map)

        val scene = Scene(part, layout, master, palette, number)
        val shapes = part.root.path("cSld", "spTree")?.let(scene::shapes).orEmpty() + part.root.path("cSld", "controls")?.let(scene::shapes).orEmpty()
        val background = listOfNotNull(part, layout, master).firstNotNullOfOrNull { p -> Scene(p, null, null, palette, number).background() }

        val backdrop = if (layout == null || !part.showsMaster) emptyList() else {
            val key = listOf(layout.path, map, theme)
            val known = backdrops[key]
            (known?.takeIf { !it.numbered } ?: backdrop(layout, master, palette, number).also { backdrops[key] = it }).shapes
        }
        val notes = part.target("notesSlide")?.let(::xml)
            ?.descendants("sp")?.filter { sp -> sp.path("nvSpPr", "nvPr", "ph")?.attr("type") == "body" }
            ?.joinToString("\n") { sp -> sp.child("txBody")?.children("p").orEmpty().joinToString("\n", transform = ::plain) }.orEmpty()
        return Slide(shapes, background.takeIf { it != Fill.None }, notes.trim(), part.path, backdrop, part.root.attr("show").let { it != null && !it.yes() })
    }

    private fun plain(p: XmlElement): String = p.elements.joinToString("") { if (it.localName == "br") "\n" else it.child("t")?.text().orEmpty() }

    /** What the master and the layout show themselves; the places they leave for the slide to fill are not part of it. */
    private fun backdrop(layout: Part, master: Part?, palette: Palette, number: Int): Backdrop {
        var numbered = false
        val shapes = listOfNotNull(master.takeIf { layout.showsMaster }, layout).flatMap { p ->
            val scene = Scene(p, null, master, palette, number, empty = true)
            p.root.path("cSld", "spTree")?.let(scene::shapes).orEmpty().also { if (scene.numbered) numbered = true }
        }
        return Backdrop(shapes, numbered)
    }

    /** Reads the shapes of [part]. With [empty] places to be filled in are left out. */
    private inner class Scene(private val part: Part, private val layout: Part?, private val master: Part?, private val palette: Palette, private val number: Int, private val empty: Boolean = false) {
        private val map get() = palette.map
        private val looks = LookReader(palette) { id -> picture(part.rels, id) }
        var numbered = false
            private set

        /** The picture of a bullet, which belongs to the part where [el] was found. */
        private fun sign(el: XmlElement): SlideSign? = signs.getOrPut(el) {
            val id = el.child("blip")?.let { it.attr("r:embed") ?: it.attr("embed") } ?: return@getOrPut null
            val home = listOfNotNull(part, layout, master).firstOrNull { p -> p.root.descendants("buBlip").any { it === el } } ?: return@getOrPut null
            picture(home.rels, id)?.let { (bytes, path) -> SlideSign(bytes, path) }
        }

        fun background(): Fill? {
            val bg = part.root.path("cSld", "bg") ?: return null
            bg.child("bgPr")?.let { return looks.fill(it) }
            val ref = bg.child("bgRef") ?: return null
            return looks.themeFill(ref.attr("idx")?.toIntOrNull() ?: 0, palette.inside(ref))
        }

        fun shapes(tree: XmlElement): List<SlideShape> = ArrayList<SlideShape>().also { collect(tree, null, it) }

        private fun collect(tree: XmlElement, group: Fill?, out: MutableList<SlideShape>) {
            for (el in tree.elements) runCatching {
                when (el.localName) {
                    "sp", "cxnSp" -> shape(el, group, out)
                    "pic" -> picture(el, group)?.let { out += it }
                    "grpSp" -> group(el, group, out)
                    "graphicFrame" -> graphic(el, out)
                    // Buttons and fields of a form: a picture of them.
                    "control" -> (el.child("pic")?.let { picture(it, group) } ?: el.attr("spid")?.let(::oldShape))?.let { out += it }
                    // What only newer programs know, with something for all others.
                    "AlternateContent" -> (el.child("Fallback")?.takeIf { it.elements.isNotEmpty() } ?: el.child("Choice"))?.let { collect(it, group, out) }
                }
            }
        }

        private fun XmlElement.own(): XmlElement? = elements.firstOrNull { it.localName.startsWith("nv") && it.localName.endsWith("Pr") }
        private fun XmlElement.hidden() = own()?.child("cNvPr")?.attr("hidden").yes()

        /** The shapes on the layout and the master that this one stands for, the nearer first. */
        private fun above(ph: XmlElement?): List<Holder> {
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

        private fun shape(el: XmlElement, group: Fill?, out: MutableList<SlideShape>) {
            val ph = el.own()?.path("nvPr", "ph")
            if (el.hidden() || empty && ph != null) return
            val above = above(ph)
            val chain = listOf(el) + above.map { it.shape }
            val xfrm = chain.firstNotNullOfOrNull { it.path("spPr", "xfrm")?.takeIf { x -> x.child("ext") != null } }
            val frame = xfrm?.let(::frame)?.let { seen(el, it) } ?: return
            val styled = chain.indexOfFirst { it.child("style") != null }
            val body = el.child("txBody")
            val line = el.localName == "cxnSp"

            // --- text
            val bodyPr = chain.mapNotNull { it.path("txBody", "bodyPr") }
            val fit = bodyPr.firstNotNullOfOrNull { b -> b.elements.firstOrNull { it.localName.endsWith("Autofit") || it.localName == "spAutoFit" } }
            val reader = TextReader(
                palette, number, link = { id -> part.rels[id]?.takeIf { it.external }?.target },
                scale = fit?.takeIf { it.localName == "normAutofit" }?.share("fontScale") ?: 1f, lessSpace = fit?.share("lnSpcReduction") ?: 0f, picture = ::sign, looks = looks,
            )
            val texts = master?.root?.child("txStyles")
            val kind = above.lastOrNull()?.type ?: ph?.attr("type") ?: if (ph != null) "body" else null
            val lists = chain.map { it.path("txBody", "lstStyle") }
            val rest = when (kind) {
                null -> listOf(pres.child("defaultTextStyle"), texts?.child("otherStyle"))
                "title", "ctrTitle" -> listOf(texts?.child("titleStyle"))
                "dt", "ftr", "sldNum", "hdr" -> listOf(texts?.child("otherStyle"), pres.child("defaultTextStyle"))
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
            // Where there is nothing but text it is the text that throws the shadow.
            if (shadow != null && look.fill == null) paragraphs = paragraphs.map { p -> p.copy(runs = p.runs.map { if (it.shadow == null) it.copy(shadow = shadow) else it }) }

            val type = ph?.attr("type")
            // Empty places are kept, so that something can be written into them.
            if (hasText || ph != null && body != null && kind !in FURNITURE) {
                val place = place(bodyPr)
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

        private fun place(all: List<XmlElement>): TextPlace {
            fun said(n: String) = all.firstNotNullOfOrNull { it.attr(n) }
            fun inset(n: String, default: Float) = said(n)?.toFloatOrNull()?.div(EMU_PER_POINT) ?: default
            val fit = all.firstNotNullOfOrNull { b -> b.elements.firstOrNull { it.localName.endsWith("Autofit") || it.localName == "spAutoFit" } }
            val bent = all.firstNotNullOfOrNull { it.child("prstTxWarp") }?.takeIf { it.attr("prst") != "textNoShape" }
            return TextPlace(
                inset("lIns", 7.2f), inset("tIns", 3.6f), inset("rIns", 7.2f), inset("bIns", 3.6f),
                anchor = when (said("anchor")) { "ctr" -> 1; "b" -> 2; else -> 0 },
                centered = said("anchorCtr").yes(), wrap = said("wrap") != "none", shrinks = fit?.localName == "normAutofit", fitted = fit?.localName == "spAutoFit",
                turned = when (said("vert")) { "vert", "eaVert", "wordArtVert", "mongolianVert" -> 90f; "vert270" -> 270f; else -> 0f } + (said("rot")?.toFloatOrNull() ?: 0f) / 60000f,
                columns = (said("numCol")?.toIntOrNull() ?: 1).coerceIn(1, 16), columnGap = (said("spcCol")?.toFloatOrNull() ?: 0f) / EMU_PER_POINT,
                warp = bent?.let { TextWarp(it.attr("prst").orEmpty(), Geometry.values(it.child("avLst")).toMap(), stretched = said("fromWordArt").yes()) },
            )
        }

        private fun picture(el: XmlElement, group: Fill?): SlideShape? {
            if (el.hidden()) return null
            val above = above(el.own()?.path("nvPr", "ph"))
            val chain = listOf(el) + above.map { it.shape }
            val frame = chain.firstNotNullOfOrNull { it.path("spPr", "xfrm")?.takeIf { x -> x.child("ext") != null } }?.let(::frame)?.let { seen(el, it) } ?: return null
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

        private fun group(el: XmlElement, around: Fill?, out: MutableList<SlideShape>) {
            if (el.hidden()) return
            val pr = el.child("grpSpPr")
            val fill = looks.fill(pr, around) ?: around
            val inside = ArrayList<SlideShape>()
            collect(el, fill, inside)
            val xfrm = pr?.child("xfrm")
            val frame = xfrm?.let(::frame)
            val space = xfrm?.let { frame(it, "chOff", "chExt") }
            out += if (frame == null || space == null || space.width == 0L && space.height == 0L) inside else inside.map { it.at(it.frame.inside(frame, space)) }
        }

        private fun graphic(el: XmlElement, out: MutableList<SlideShape>) {
            if (el.hidden()) return
            val frame = (el.child("xfrm") ?: above(el.own()?.path("nvPr", "ph")).firstNotNullOfOrNull { it.shape.path("spPr", "xfrm") })?.let(::frame) ?: return
            val data = el.path("graphic", "graphicData") ?: return
            data.child("tbl")?.let { tbl ->
                val text = TextReader(palette, number, link = { id -> part.rels[id]?.takeIf { it.external }?.target })
                val lists = listOf(pres.child("defaultTextStyle"), master?.root?.path("txStyles", "otherStyle"))
                out += SlideShape.Table(frame, TableReader(looks, text, tableStyles, lists).table(tbl))
                return
            }
            data.child("chart")?.let { c ->
                val path = (c.attr("r:id") ?: c.attr("id"))?.let { part.rels[it] }?.takeIf { !it.external }?.target ?: return
                val root = xml(path) ?: return
                val rels = pkg.relationships(path)
                val own = Palette(own(palette.theme, rels), root.child("clrMapOvr")?.let(Palette::map)?.takeIf { it.isNotEmpty() } ?: map)
                ChartReader(LookReader(own) { id -> picture(rels, id) }).chart(root)?.let { out += SlideShape.Chart(frame, it) }
                return
            }
            data.child("relIds")?.let { ids -> diagram(ids, frame, out); return }
            // An object of another program: the picture that was made of it.
            val pic = data.descendants("pic").firstOrNull { it.child("blipFill") != null }
            if (pic != null) pic.child("blipFill")?.let(looks::image)?.let { out += SlideShape.Picture(frame, it.image, it.path, cut = it.cut) }
            else data.descendants("oleObj").firstNotNullOfOrNull { it.attr("spid") }?.let(::oldShape)?.let { out += it.copy(frame = frame) }
        }

        /** PowerPoint 2007 keeps the pictures of such objects in a drawing of the kind that was used before. */
        private fun oldShape(id: String): SlideShape.Picture? = part.rels.values.filter { it.type.endsWith("/vmlDrawing") && !it.external }.firstNotNullOfOrNull { rel ->
            val shape = xml(rel.target)?.descendants("shape")?.firstOrNull { it.attr("id") == id || it.attr("o:spid") == id } ?: return@firstNotNullOfOrNull null
            val image = shape.descendants("imagedata").firstOrNull()?.let { it.attr("o:relid") ?: it.attr("r:id") }?.let { picture(pkg.relationships(rel.target), it) } ?: return@firstNotNullOfOrNull null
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
            val model = xml(data)
            val drawing = model?.descendants("dataModelExt")?.firstOrNull()?.attr("relId")?.let { part.rels[it]?.target }
                ?: part.rels.values.filter { it.type.endsWith("/diagramDrawing") }.map { it.target }.let { all -> all.singleOrNull() ?: all.firstOrNull { it.filter(Char::isDigit) == data.filter(Char::isDigit) } }
            val drawn = drawing?.let(::part)
            val tree = drawn?.root?.child("spTree")
            if (tree != null && tree.elements.any { it.localName == "sp" }) {
                val scene = Scene(drawn, null, master, palette, number, empty = false)
                out += scene.shapes(tree).map { s -> s.at(s.frame.copy(x = s.frame.x + frame.x, y = s.frame.y + frame.y)).let { if (it is SlideShape.TextBox) it.copy(shapeId = null) else it } }
                return
            }
            // PowerPoint 2007 leaves the drawing of it to the program that shows it.
            if (model != null) out += DiagramBoxes(palette, TextReader(palette, number), listOf(pres.child("defaultTextStyle"), master?.root?.path("txStyles", "otherStyle"))).boxes(model, frame)
        }
    }

    private fun frame(xfrm: XmlElement): Frame? = frame(xfrm, "off", "ext")?.copy(
        turned = ((xfrm.attr("rot")?.toFloatOrNull() ?: 0f) / 60000f).mod(360f), flipH = xfrm.attr("flipH").yes(), flipV = xfrm.attr("flipV").yes(),
    )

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
