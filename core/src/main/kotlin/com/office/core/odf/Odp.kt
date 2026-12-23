package com.office.core.odf

import com.office.core.docx.BorderLine
import com.office.core.docx.CellPadding
import com.office.core.docx.LayoutCell
import com.office.core.docx.LayoutRow
import com.office.core.docx.TableLayout
import com.office.core.drawing.Fill
import com.office.core.drawing.Geometry
import com.office.core.drawing.OutlinePath
import com.office.core.drawing.Pencil
import com.office.core.drawing.PictureSize
import com.office.core.drawing.Shade
import com.office.core.drawing.ShapeLook
import com.office.core.drawing.TextWarp
import com.office.core.pptx.Frame
import com.office.core.pptx.Presentation
import com.office.core.pptx.Slide
import com.office.core.pptx.SlideParagraph
import com.office.core.pptx.SlideShape
import com.office.core.pptx.TextPlace
import com.office.core.pptx.item
import com.office.core.text.Alignment
import com.office.core.xml.XmlElement
import com.office.core.zip.ZipPackage
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.tan

/** Reads OpenDocument presentations into the same [Presentation] model as PPTX. */
object OdpReader {
    fun read(pkg: ZipPackage): Presentation = OdpFile(OdfBook(pkg)).read()
}

private class OdpFile(private val book: OdfBook) {
    private val looks = OdfLooks(book)
    private val show = book.content.child("body")?.let { b -> b.child("presentation") ?: b.child("drawing") }
    private val pages = show?.children("page").orEmpty()
    private val masters = book.sheet?.child("master-styles")?.children("master-page").orEmpty().associateBy { it.attr("style:name") }

    /** Layers whose shapes are not shown when presenting. */
    private val hidden = (book.sheet?.child("master-styles")?.child("layer-set")?.children("layer").orEmpty() + show?.child("layer-set")?.children("layer").orEmpty())
        .filter { it.attr("draw:display").let { d -> d == "none" || d == "printer" } }.mapNotNull { it.attr("draw:name") }.toSet() - DRAWN

    private val settings = runCatching { book.pkg.xml("settings.xml") }.getOrNull()?.descendants("config-item").orEmpty()
    private val addsSpace = settings.any { it.attr("config:name") == "ParagraphSummation" && it.text() == "true" }

    fun read(): Presentation {
        val first = pages.firstOrNull()?.attr("draw:master-page-name")?.let(masters::get) ?: masters.values.firstOrNull()
        val size = book.find("page-layout", first?.attr("style:page-layout-name"), true)?.child("page-layout-properties")
        val width = Odf.toEmu(size?.attr("fo:page-width"))?.takeIf { it > 0 } ?: 10080000L
        val height = Odf.toEmu(size?.attr("fo:page-height"))?.takeIf { it > 0 } ?: 5670000L
        val behind = HashMap<String?, List<SlideShape>>()
        return Presentation(width, height, pages.mapIndexed { i, page -> slide(page, i, width, height, behind) })
    }

    private fun slide(page: XmlElement, index: Int, width: Long, height: Long, behind: HashMap<String?, List<SlideShape>>): Slide {
        val name = page.attr("draw:master-page-name")
        val master = masters[name] ?: masters.values.firstOrNull()
        val own = book.look("drawing-page", page.attr("draw:style-name"), false)
        fun said(n: String) = own.get(PAGE, n)
        val w = width / 12700.0
        val h = height / 12700.0
        /** The usual colour of areas stands for a picture without a name and for a style that does not say how it fills. */
        fun ground(look: OdfLook, group: String, master: Boolean): Fill? {
            val kind = look.get(group, "draw:fill")
            val lost = kind == "bitmap" && look.get(group, "draw:fill-image-name").isNullOrEmpty() || kind == null && group != PAGE && look.parts.isNotEmpty()
            return if (lost) OdfLooks.color(book.family("graphic").graphic("draw:fill-color"))?.let(Fill::Solid) else looks.fill(look, w, h, master, group)
        }
        val common = master?.let { m ->
            ground(book.look("drawing-page", m.attr("draw:style-name"), true), PAGE, true) ?: ground(book.look("presentation", m.attr("style:name") + "-background", true), "graphic-properties", true)
        }
        val ground = ground(own, PAGE, false) ?: common.takeIf { said("presentation:background-visible") != "false" }
        val fields = Fields(page, index)
        val front = Scene(false, name, looks.dark(ground), fields)
        // The footer and what is like it belong to the master, but only the slides know whether they are seen. What lies
        // behind a slide of its own does not count for them.
        val feet = Scene(true, name, looks.dark(common), fields)
        if (said("presentation:background-objects-visible") != "false") for (el in master?.elements.orEmpty()) {
            val shown = when (el.attr("presentation:class")) {
                "footer" -> "presentation:display-footer"
                "date-time" -> "presentation:display-date-time"
                "page-number" -> "presentation:display-page-number"
                "header" -> "presentation:display-header"
                else -> null
            }
            if (shown != null && said(shown) == "true") feet.add(el)
        }
        for (el in page.elements) front.add(el)
        val backdrop = if (master == null || said("presentation:background-objects-visible") == "false") emptyList() else behind.getOrPut(name) {
            Scene(true, name, looks.dark(common), fields).also { s -> for (el in master.elements) if (el.attr("presentation:class").let { it == null || it == "graphic" || it == "object" }) s.add(el) }.shapes
        }
        val notes = page.child("notes")?.elements?.filter { it.attr("presentation:class") == "notes" }
            ?.joinToString("\n") { f -> OdfParagraphs(book, looks, false, fields::text).paragraphs(f.child("text-box") ?: f, OdfParagraphs.Base(false, INK) { OdfLook.NONE }).joinToString("\n") { it.text } }.orEmpty().trim()
        // Without a text nothing is seen of them.
        return Slide(feet.shapes.filter { it is SlideShape.TextBox } + front.shapes, ground, notes, path = "page${index + 1}", backdrop = backdrop, hidden = said("presentation:visibility") == "hidden")
    }

    /** What the fields on a slide show. */
    private inner class Fields(private val page: XmlElement, private val index: Int) {
        private fun said(kind: String): XmlElement? {
            val name = page.attr("presentation:use-$kind-name") ?: return null
            return show?.children("$kind-decl")?.firstOrNull { it.attr("presentation:name") == name }
        }

        fun text(el: XmlElement): String? = when (el.name) {
            "text:page-number" -> (index + 1).toString()
            "text:page-count" -> pages.size.toString()
            "text:page-name" -> page.attr("draw:name").orEmpty()
            "presentation:footer" -> said("footer")?.text().orEmpty()
            "presentation:header" -> said("header")?.text().orEmpty()
            "presentation:date-time" -> said("date-time")?.let { d -> if (d.attr("presentation:source") == "current-date") today(d.attr("style:data-style-name")) else d.text() }.orEmpty()
            else -> null
        }
    }

    /** Today's date in the form that the file has for it under this [name]. */
    private fun today(name: String?): String {
        val style = book.find("date-style", name, false) ?: book.find("date-style", name, true) ?: return DateFormat.getDateInstance(DateFormat.SHORT).format(Date())
        val language = style.attr("number:language")?.let { Locale(it, style.attr("number:country").orEmpty()) } ?: Locale.getDefault()
        val form = style.elements.joinToString("") { e ->
            val long = e.attr("number:style") == "long"
            when (e.localName) {
                "day" -> if (long) "dd" else "d"
                "month" -> (if (e.attr("number:textual") == "true") "MMM" else "M") + if (long) "M" else ""
                "year" -> if (long) "yyyy" else "yy"
                "day-of-week" -> if (long) "EEEE" else "EEE"
                "hours" -> if (style.child("am-pm") != null) "h" else "H"
                "minutes" -> "mm"
                "seconds" -> "ss"
                "am-pm" -> "a"
                "text" -> e.text().let { t -> if (t.isEmpty()) "" else "'" + t.replace("'", "''") + "'" }
                else -> ""
            }
        }
        return SimpleDateFormat(form, language).format(Date())
    }

    /** Collects the shapes of one page; those of a [master] use other styles than those of the slides. */
    private inner class Scene(private val master: Boolean, private val masterName: String?, /** Whether the slide is dark. */ private val paper: Boolean, fields: Fields) {
        val shapes = ArrayList<SlideShape>()
        private val text = OdfParagraphs(book, looks, addsSpace, fields::text)

        fun add(el: XmlElement) {
            if (el.attr("draw:display").let { it == "none" || it == "printer" } || el.attr("draw:layer") in hidden) return
            when (el.name) {
                "draw:g", "draw:a" -> for (c in el.elements) add(c)
                "draw:frame" -> frame(el)
                "draw:custom-shape" -> custom(el)
                "draw:rect" -> drawn(el, box(el), corners(el))
                "draw:ellipse", "draw:circle" -> drawn(el, box(el), OdfForms.ellipse(el.attr("draw:kind"), OdfLooks.angle(degrees(el.attr("draw:start-angle"))), OdfLooks.angle(degrees(el.attr("draw:end-angle")))))
                "draw:line", "draw:measure" -> line(el)
                "draw:connector" -> connector(el)
                "draw:polygon", "draw:polyline" -> drawn(el, box(el), OdfForms.points(el, el.localName == "polygon") ?: return, open = el.localName == "polyline")
                "draw:regular-polygon" -> drawn(el, box(el), regular(el) ?: return)
                "draw:path" -> drawn(el, box(el), OdfForms.path(el) ?: return, open = el.attr("svg:d")?.contains('z', ignoreCase = true) != true)
                "draw:caption" -> caption(el)
            }
        }

        /** Angles of ellipses are whole degrees, unlike all others. */
        private fun degrees(v: String?) = v?.let { if (it.toDoubleOrNull() != null) it + "deg" else it }

        /** The style of a shape and all that it is based on. */
        private fun style(el: XmlElement): OdfLook {
            val shown = el.attr("presentation:style-name")
            val style = if (shown != null) book.look("presentation", shown, master) else book.look("graphic", el.attr("draw:style-name"), master)
            // The places of a layout have the styles of their master when their own are missing.
            val kind = el.attr("presentation:class")?.takeIf { style.parts.isEmpty() && masterName != null }?.let { if (it == "outline") "outline1" else it }
            return (if (kind == null) style else book.look("presentation", "$masterName-$kind", true)) + book.family("graphic")
        }

        private fun box(el: XmlElement): Frame {
            val w = Odf.toEmu(el.attr("svg:width")) ?: 0L
            val h = Odf.toEmu(el.attr("svg:height")) ?: Odf.toEmu(el.child("text-box")?.attr("fo:min-height")) ?: 0L
            return turned(el.attr("draw:transform"), Odf.toEmu(el.attr("svg:x")) ?: 0L, Odf.toEmu(el.attr("svg:y")) ?: 0L, w, h)
        }

        // --- lines and what is made of them ------------------------------------------------------------

        private fun look(el: XmlElement, style: OdfLook, f: Frame, form: Geometry, filled: Boolean = true, plain: String? = "solid"): ShapeLook =
            ShapeLook(form, if (filled) looks.fill(style, f.width / 12700.0, f.height / 12700.0, master, plain = plain) else null, looks.stroke(style, master, plain), looks.shadow(style))

        private fun drawn(el: XmlElement, f: Frame, form: Geometry, open: Boolean = false) {
            val style = style(el)
            val filled = !open && form.outline(1.0, 1.0).paths.any { it.shade != Shade.NONE }
            written(el, style, f, look(el, style, f, form, filled), 1)
        }

        private fun corners(el: XmlElement): Geometry {
            val r = Odf.toPt(el.attr("draw:corner-radius"))?.takeIf { it > 0f } ?: return Geometry.RECT
            val short = min(Odf.toPt(el.attr("svg:width")) ?: 0f, Odf.toPt(el.attr("svg:height")) ?: 0f)
            return if (short <= 0f) Geometry.RECT else Geometry.preset("roundRect", listOf((r / short * 100000.0).coerceIn(0.0, 50000.0)))
        }

        private fun line(el: XmlElement) {
            val (x1, y1, x2, y2) = listOf("svg:x1", "svg:y1", "svg:x2", "svg:y2").map { Odf.toEmu(el.attr(it)) ?: 0L }
            val style = style(el)
            val f = turned(el.attr("draw:transform"), min(x1, x2), min(y1, y2), abs(x2 - x1), abs(y2 - y1)).let { if (x2 < x1 || y2 < y1) it.copy(flipH = x2 < x1, flipV = y2 < y1) else it }
            written(el, style, f, look(el, style, f, Geometry.preset("line"), filled = false), 1)
        }

        private fun connector(el: XmlElement) {
            val d = el.attr("svg:d") ?: return line(el)
            // The path is measured on the page, so its box has to be found first.
            val seen = ArrayList<OutlinePath>()
            val pen = Pencil({ it }, { it })
            OdfForms.follow(d, pen)
            pen.take(filled = false, stroked = true)?.let(seen::add)
            val p = seen.firstOrNull()?.points ?: return line(el)
            val xs = p.filterIndexed { i, _ -> i % 2 == 0 }
            val ys = p.filterIndexed { i, _ -> i % 2 == 1 }
            val (l, r) = xs.min() to xs.max()
            val (t, b) = ys.min() to ys.max()
            val w = r - l
            val h = b - t
            val form = Geometry.of(listOf(OutlinePath(seen[0].ops, FloatArray(p.size) { if (it % 2 == 0) (if (w == 0f) 0f else (p[it] - l) / w) else if (h == 0f) 0f else (p[it] - t) / h }, Shade.NONE, true)))
            // The numbers are hundredths of a millimetre, whatever the units elsewhere are.
            val x = min(Odf.toEmu(el.attr("svg:x1")) ?: 0L, Odf.toEmu(el.attr("svg:x2")) ?: 0L)
            val f = Frame((l * 360).toLong(), (t * 360).toLong(), (w * 360).toLong(), (h * 360).toLong())
            val style = style(el)
            if (x == 0L && l == 0f && w == 0f && h == 0f) return
            written(el, style, f, look(el, style, f, form, filled = false), 1)
        }

        private fun regular(el: XmlElement): Geometry? {
            val n = el.attr("draw:corners")?.toIntOrNull()?.takeIf { it in 3..500 } ?: return null
            val sharp = if (el.attr("draw:concave") == "true") 1 - (OdfLooks.percent(el.attr("draw:sharpness")) ?: 0.0).coerceIn(0.0, 1.0) else null
            val all = if (sharp == null) n else 2 * n
            val p = FloatArray(all * 2) { i ->
                val a = (i / 2) * 2 * PI / all - PI / 2
                val r = if (sharp != null && i / 2 % 2 == 1) sharp / 2 else 0.5
                (0.5 + r * if (i % 2 == 0) cos(a) else sin(a)).toFloat()
            }
            return Geometry.of(listOf(OutlinePath("M" + "L".repeat(all - 1) + "Z", p, Shade.NORMAL, true)))
        }

        private fun caption(el: XmlElement) {
            val f = box(el)
            val x = Odf.toEmu(el.attr("draw:caption-point-x")) ?: 0L
            val y = Odf.toEmu(el.attr("draw:caption-point-y")) ?: 0L
            val px = if (f.width == 0L) 0f else x.toFloat() / f.width
            val py = if (f.height == 0L) 0f else y.toFloat() / f.height
            // The line begins at the side of the box that lies nearest.
            val from = if (px < 0f) 0f to 0.5f else if (px > 1f) 1f to 0.5f else 0.5f to if (py < 0.5f) 0f else 1f
            val form = Geometry.of(listOf(OutlinePath("MLLLZ", floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f), Shade.NORMAL, true), OutlinePath("ML", floatArrayOf(from.first, from.second, px, py), Shade.NONE, true)))
            val style = style(el)
            written(el, style, f, look(el, style, f, form), 0)
        }

        // --- shapes with formulas -------------------------------------------------------------------------

        private fun custom(el: XmlElement) {
            val g = el.child("enhanced-geometry") ?: return drawn(el, box(el), Geometry.RECT)
            var f = box(el)
            val style = style(el)
            val number = if (g.attr("draw:text-path") == "true") OdfForms.warp(g.attr("draw:type")) else null
            if (number != null) return letters(el, style, f, look(el, style, f, Geometry.RECT), g, number)
            val filled = (style.graphic("draw:fill") ?: "solid") != "none"
            val stroked = (style.graphic("draw:stroke") ?: "solid") != "none"
            val form = OdfForms.custom(g, f.width / 360.0, f.height / 360.0, filled, stroked)
            // Mirrored is what has already been turned, so that it is turned the other way.
            if (f.turned != 0f && (g.attr("draw:mirror-horizontal") == "true") != (g.attr("draw:mirror-vertical") == "true")) f = f.copy(turned = 360f - f.turned)
            written(el, style, f, look(el, style, f, form), 0, OdfLooks.angle(degrees(g.attr("draw:text-rotate-angle"))).toFloat())
        }

        /** Text whose letters are painted the way other shapes are. */
        private fun letters(el: XmlElement, style: OdfLook, f: Frame, look: ShapeLook, g: XmlElement, number: Int) {
            val lines = paragraphs(el, el, style, paper).ifEmpty { return }
            val painted = lines.map { p ->
                p.copy(marker = null, look = p.look.copy(indentLeft = 0f, firstLine = 0f), runs = p.runs.map { it.copy(color = look.fill?.main ?: INK, fill = (look.fill ?: Fill.None).takeIf { x -> x !is Fill.Solid }, outline = look.stroke, shadow = look.shadow, underline = false) })
            }
            if (painted.none { it.text.isNotBlank() }) return
            val v = g.attr("draw:modifiers")?.trim()?.split(' ')?.mapNotNull { it.toDoubleOrNull() }.orEmpty()
            // Angles are whole degrees here.
            val turn = if (number in 144..151) 65536.0 else 1.0
            shapes += SlideShape.TextBox(f, painted, place = TextPlace(0f, 0f, 0f, 0f, wrap = false, warp = TextWarp.old(number, v.getOrNull(0)?.let { (it * turn).toInt() }, v.getOrNull(1)?.toInt())))
        }

        // --- text ---------------------------------------------------------------------------------------------

        private fun paragraphs(owner: XmlElement, holder: XmlElement, style: OdfLook, dark: Boolean): List<SlideParagraph> {
            val more = book.look("paragraph", owner.attr("draw:text-style-name"), master)
            // What the styles of a layout say about its places counts more than what the shape says about its text.
            fun both(look: OdfLook) = if (owner.attr("presentation:class").let { it == "title" || it == "subtitle" || it == "outline" }) look + more else more + look
            // Deeper levels of an outline have styles of their own, which only differ in the number at their end.
            val named = style.parts.indexOfFirst { p -> p.attr("style:name").orEmpty().let { it.endsWith("1") && it.dropLast(1).endsWith("-outline") } }
            val levels = HashMap<Int, OdfLook>()
            // Where the file has lost the styles of its layouts, text is as large as it usually is in such a place.
            val kind = (if (holder.localName == "text-box") owner else holder).attr("presentation:class")
            val sizes = when (kind) { "title" -> TITLE; "subtitle" -> SUBTITLE; "outline" -> OUTLINE; "notes" -> NOTES; else -> PLAIN }
            return text.paragraphs(holder, OdfParagraphs.Base(master, OdfParagraphs.ink(dark), { sizes[it.coerceAtMost(sizes.lastIndex)] }, if (kind == "title" || kind == "subtitle") Alignment.CENTER else Alignment.START) { level ->
                levels.getOrPut(level) {
                    if (named < 0 || level == 0) both(style) else both(run {
                        val outline = style.parts[named].attr("style:name")!!.dropLast(1)
                        OdfLook(style.parts.take(named)) + book.look("presentation", outline + (level + 1).coerceAtMost(9), true).takeIf { it.parts.isNotEmpty() }.let { it ?: OdfLook(style.parts.drop(named)) } + book.family("graphic")
                    })
                }
            })
        }

        /** Adds a shape together with its text, which stands in the middle of it unless the styles say more. */
        private fun written(el: XmlElement, style: OdfLook, f: Frame, look: ShapeLook, middle: Int, turn: Float = 0f) {
            val holder = el.child("text-box") ?: el
            var paragraphs = if (holder.elements.none { it.localName == "p" || it.localName == "list" }) emptyList() else paragraphs(el, holder, style, if (look.fill == null) paper else looks.dark(look.fill))
            if (paragraphs.none { p -> p.text.isNotBlank() }) { if (look.visible) shapes += SlideShape.Figure(f, look); return }
            // Where there is nothing but text it is the text that throws the shadow.
            if (look.shadow != null && look.fill == null) paragraphs = paragraphs.map { p -> p.copy(runs = p.runs.map { if (it.shadow == null) it.copy(shadow = look.shadow) else it }) }
            // Text in frames always stays between their sides unless they grow with it, that in shapes only when they say so.
            val wrap = if (holder !== el) style.graphic("draw:auto-grow-width") != "true" else style.graphic("fo:wrap-option") == "wrap"
            shapes += SlideShape.TextBox(f, paragraphs, look, isTitle = el.attr("presentation:class") == "title", place = place(style, middle, turn, wrap))
        }

        private fun place(style: OdfLook, middle: Int, turn: Float, wrap: Boolean): TextPlace {
            // A style that is based on none has the usual room around its text.
            val alone = style.parts.singleOrNull { it.localName == "style" }?.let { it.attr("style:family") == "graphic" && it.attr("style:parent-style-name") == null } == true
            val usual = if (alone) book.look("graphic", "standard", true) else OdfLook.NONE
            fun room(side: String) = Odf.toPt(style.graphic("fo:padding-$side") ?: style.graphic("fo:padding") ?: usual.graphic("fo:padding-$side") ?: usual.graphic("fo:padding")) ?: 0f
            val way = style.graphic("loext:writing-mode") ?: style.graphic("style:writing-mode") ?: style.get("paragraph-properties", "style:writing-mode")
            val columns = style.child("graphic-properties", "columns")
            val fit = style.graphic("draw:fit-to-size")
            return TextPlace(
                room("left"), room("top"), room("right"), room("bottom"),
                anchor = when (style.graphic("draw:textarea-vertical-align")) { "top" -> 0; "middle" -> 1; "bottom" -> 2; else -> middle },
                centered = style.graphic("draw:textarea-horizontal-align") == "center", wrap = wrap,
                shrinks = fit == "shrink-to-fit" || style.graphic("style:shrink-to-fit") == "true", fitted = style.graphic("draw:auto-grow-height") == "true",
                turned = (-turn + when (way) { "tb-rl", "tb", "tb-rl90" -> 90f; "bt-lr" -> 270f; else -> 0f }).mod(360f),
                columns = columns?.attr("fo:column-count")?.toIntOrNull()?.coerceIn(1, 16) ?: 1, columnGap = Odf.toPt(columns?.attr("fo:column-gap")) ?: 0f,
                warp = if (fit == "true" || fit == "all") TextWarp("textPlain", stretched = true) else null,
            )
        }

        // --- frames ---------------------------------------------------------------------------------------------

        private fun frame(el: XmlElement) {
            val f = box(el)
            val style = style(el)
            val box = el.child("text-box")
            val table = el.child("table")
            when {
                box != null -> {
                    if (el.attr("presentation:placeholder") == "true" && box.text().isBlank()) return
                    val r = Odf.toPt(box.attr("draw:corner-radius"))?.takeIf { it > 0f }
                    val form = if (r == null || f.width == 0L || f.height == 0L) Geometry.RECT else Geometry.preset("roundRect", listOf((r * 12700 / min(f.width, f.height) * 100000.0).coerceIn(0.0, 50000.0)))
                    written(el, style, f, look(el, style, f, form, plain = null), 0)
                }
                table != null -> shapes += SlideShape.Table(f, OdfTables(book, looks, text, master, paper).layout(table) ?: return)
                else -> picture(el, style, f)
            }
        }

        private fun picture(el: XmlElement, style: OdfLook, f: Frame) {
            val (bytes, path) = el.children("image").firstNotNullOfOrNull { i ->
                val b = book.bytes(i.attr("xlink:href")) ?: looks.binary(i)
                b?.takeIf(::canBeDrawn)?.let { it to (i.attr("xlink:href")?.takeIf { h -> h.isNotEmpty() }?.let(book::path) ?: "Pictures/image${it.size}.png") }
            } ?: return
            val mirror = style.graphic("style:mirror").orEmpty()
            val frame = if ("horizontal" in mirror || "vertical" in mirror) f.copy(flipH = "horizontal" in mirror, flipV = "vertical" in mirror) else f
            shapes += SlideShape.Picture(frame, bytes, path, look(el, style, f, Geometry.RECT, plain = null), looks.cut(style, bytes), looks.changes(style))
        }
    }

    companion object {
        private const val PAGE = "drawing-page-properties"
        private const val INK = 0xFF000000

        /** What is drawn while presenting gets a layer that is not hidden, whatever the file says. */
        private const val DRAWN = "DrawnInSlideshow"

        /** How large text is in the places of a layout, for every depth of its lists. */
        private val TITLE = listOf(44f)
        private val SUBTITLE = listOf(32f)
        private val OUTLINE = listOf(32f, 28f, 24f, 20f)
        private val NOTES = listOf(20f)
        private val PLAIN = listOf(18f)

        private fun canBeDrawn(b: ByteArray): Boolean {
            if (b.size < 40) return false
            fun u(i: Int) = b[i].toInt() and 0xFF
            val wmf = u(0) == 0xD7 && u(1) == 0xCD && u(2) == 0xC6 && u(3) == 0x9A || (u(0) == 1 || u(0) == 2) && u(1) == 0 && u(2) == 9 && u(3) == 0
            val emf = u(0) == 1 && u(1) == 0 && u(2) == 0 && u(3) == 0 && u(40.coerceAtMost(b.size - 1)) == 0x20
            val tiff = u(0) == 0x49 && u(1) == 0x49 && u(2) == 42 || u(0) == 0x4D && u(1) == 0x4D && u(3) == 42
            val svm = b.copyOf(6).contentEquals("VCLMTF".toByteArray())
            return wmf || emf || tiff || svm || PictureSize.of(b) != null
        }

        private val STEP = Regex("""(\w+)\s*\(([^)]*)\)""")

        /** The place of something [w] wide and [h] high that is moved, turned and stretched by the [steps] one after the other. */
        fun turned(steps: String?, x: Long, y: Long, w: Long, h: Long): Frame {
            if (steps.isNullOrBlank()) return Frame(x, y, w, h)
            // x' = a x + c y + e, y' = b x + d y + f
            var m = doubleArrayOf(1.0, 0.0, 0.0, 1.0, x.toDouble(), y.toDouble())
            fun then(a: Double, b: Double, c: Double, d: Double, e: Double, f: Double) {
                m = doubleArrayOf(a * m[0] + c * m[1], b * m[0] + d * m[1], a * m[2] + c * m[3], b * m[2] + d * m[3], a * m[4] + c * m[5] + e, b * m[4] + d * m[5] + f)
            }
            for (s in STEP.findAll(steps)) {
                val v = s.groupValues[2].trim().split(Regex("[\\s,]+"))
                fun n(i: Int) = v.getOrNull(i)?.let { it.toDoubleOrNull() ?: Math.toRadians(OdfLooks.angle(it)) } ?: 0.0
                fun far(i: Int) = v.getOrNull(i)?.let { Odf.toEmu(it) }?.toDouble() ?: 0.0
                when (s.groupValues[1]) {
                    "rotate" -> n(0).let { a -> then(cos(a), -sin(a), sin(a), cos(a), 0.0, 0.0) }
                    "translate" -> then(1.0, 0.0, 0.0, 1.0, far(0), far(1))
                    "scale" -> then(n(0), 0.0, 0.0, if (v.size > 1) n(1) else n(0), 0.0, 0.0)
                    "skewX" -> then(1.0, 0.0, tan(-n(0)), 1.0, 0.0, 0.0)
                    "skewY" -> then(1.0, tan(-n(0)), 0.0, 1.0, 0.0, 0.0)
                    "matrix" -> then(n(0), n(1), n(2), n(3), far(4), far(5))
                }
            }
            val mx = m[0] * w / 2 + m[2] * h / 2 + m[4]
            val my = m[1] * w / 2 + m[3] * h / 2 + m[5]
            val wide = w * hypot(m[0], m[1])
            val flat = m[0] * m[3] - m[1] * m[2]
            val high = if (hypot(m[0], m[1]) == 0.0) h.toDouble() else h * abs(flat) / hypot(m[0], m[1])
            return Frame((mx - wide / 2).roundToLong(), (my - high / 2).roundToLong(), wide.roundToLong(), high.roundToLong(), Math.toDegrees(atan2(m[1], m[0])).let { if (abs(it) < 0.01) 0.0 else it.mod(360.0) }.toFloat(), flipV = flat < 0)
        }
    }
}

/** Reads tables on slides, whose cells take their look from their own style, from the table's template and from the defaults. */
internal class OdfTables(
    private val book: OdfBook, private val looks: OdfLooks, private val text: OdfParagraphs, private val master: Boolean, private val dark: Boolean,
) {
    private class Cell(val el: XmlElement, val row: Int, val col: Int, val span: Int, val rows: Int, val style: OdfLook)

    fun layout(table: XmlElement): TableLayout? {
        val columns = ArrayList<Pair<Float, String?>>()
        fun columns(e: XmlElement) {
            for (c in e.elements) when (c.localName) {
                "table-column" -> {
                    val wide = Odf.toPt(book.look("table-column", c.attr("table:style-name"), master).get("table-column-properties", "style:column-width")) ?: 72f
                    repeat((c.attr("table:number-columns-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 200)) { if (columns.size < 200) columns += wide to c.attr("table:default-cell-style-name") }
                }
                "table-columns", "table-header-columns", "table-column-group" -> columns(c)
            }
        }
        columns(table)
        val rows = ArrayList<XmlElement>()
        fun rows(e: XmlElement) {
            for (r in e.elements) when (r.localName) {
                "table-row" -> repeat((r.attr("table:number-rows-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 200)) { if (rows.size < 1000) rows += r }
                "table-rows", "table-header-rows", "table-row-group" -> rows(r)
            }
        }
        rows(table)
        if (rows.isEmpty() || columns.isEmpty()) return null
        val template = book.find("table-template", table.attr("table:template-name"), master)
        fun uses(what: String) = table.attr("table:use-$what-styles") == "true"
        /** The styles that the template of the table has for a cell at this place, the strongest first. */
        fun parts(row: Int, col: Int): OdfLook {
            if (template == null) return OdfLook.NONE
            val names = ArrayList<String>()
            if (row == 0 && uses("first-row")) names += "first-row"
            if (row == rows.lastIndex && uses("last-row")) names += "last-row"
            if (col == 0 && uses("first-column")) names += "first-column"
            if (col == columns.lastIndex && uses("last-column")) names += "last-column"
            // The first row does not count for the stripes when it has a look of its own.
            if (uses("banding-rows")) names += if ((row - if (uses("first-row")) 1 else 0).mod(2) == 0) "odd-rows" else "even-rows"
            if (uses("banding-columns")) names += if ((col - if (uses("first-column")) 1 else 0).mod(2) == 0) "odd-columns" else "even-columns"
            names += "body"
            return names.map { n -> book.look("table-cell", template.child(n)?.let { it.attr("table:style-name") ?: it.attr("text:style-name") }, master) }.fold(OdfLook.NONE) { a, b -> a + b }
        }
        val out = rows.mapIndexed { r, row ->
            val height = Odf.toPt(book.look("table-row", row.attr("table:style-name"), master).get("table-row-properties", "style:row-height"))
            val cells = ArrayList<LayoutCell>()
            var at = 0
            for (c in row.elements) {
                if (c.localName != "table-cell" && c.localName != "covered-table-cell") continue
                repeat((c.attr("table:number-columns-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 200)) {
                    if (at < columns.size && c.localName == "table-cell") {
                        val name = c.attr("table:style-name") ?: row.attr("table:default-cell-style-name") ?: columns[at].second
                        cells += cell(c, at, columns.size, rows.size - r, book.look("table-cell", name, master) + parts(r, at) + book.family("table-cell"), columns[at].first, height ?: 20f)
                    }
                    at++
                }
            }
            LayoutRow(height, false, cells)
        }
        return TableLayout(columns.map { it.first }, out, Alignment.START, 0f)
    }

    private fun cell(c: XmlElement, col: Int, columns: Int, rows: Int, look: OdfLook, width: Float, height: Float): LayoutCell {
        fun said(n: String) = look.graphic(n) ?: look.get("table-cell-properties", n)
        val group = if (look.graphic("draw:fill") != null) "graphic-properties" else "table-cell-properties"
        val paint = looks.fill(look, width.toDouble(), height.toDouble(), master, group) ?: OdfLooks.color(said("fo:background-color")).takeIf { look.graphic("draw:fill") == null }?.let(Fill::Solid)
        val fill = if (paint is Fill.Image) looks.tone(paint) else paint?.main
        fun border(side: String): BorderLine? {
            val v = look.parts.firstNotNullOfOrNull { p -> GROUPS.firstNotNullOfOrNull { g -> p.child(g)?.let { it.attributes["fo:border-$side"] ?: it.attributes["fo:border"] } } } ?: return null
            val words = v.trim().split(' ')
            if (words.isEmpty() || "none" in words || "hidden" in words) return null
            val wide = words.firstNotNullOfOrNull { Odf.toPt(it.takeIf { w -> w[0].isDigit() || w[0] == '.' }) } ?: 0.75f
 // The thinnest of all lines are written as next to nothing.
            return if (wide <= 0f) null else BorderLine(max(wide, 0.5f), words.firstNotNullOfOrNull(OdfLooks::color) ?: 0xFF000000)
        }
        fun room(side: String, plain: Float) = Odf.toPt(look.parts.firstNotNullOfOrNull { p -> GROUPS.firstNotNullOfOrNull { g -> p.child(g)?.let { it.attributes["fo:padding-$side"] ?: it.attributes["fo:padding"] } } }) ?: plain
        val paragraphs = text.paragraphs(c, OdfParagraphs.Base(master, OdfParagraphs.ink(dark)) { look })
        val way = said("style:writing-mode")
        return LayoutCell(
            col, (c.attr("table:number-columns-spanned")?.toIntOrNull() ?: 1).coerceIn(1, columns - col), (c.attr("table:number-rows-spanned")?.toIntOrNull() ?: 1).coerceIn(1, rows), fill,
            border("top"), border("bottom"), border("left"), border("right"),
            when (said("draw:textarea-vertical-align") ?: said("style:vertical-align")) { "middle" -> 1; "bottom" -> 2; else -> 0 }, paragraphs.map { it.item() },
            CellPadding(room("left", 7.1f), room("top", 3.55f), room("right", 7.1f), room("bottom", 3.55f)), when (way) { "tb-rl", "tb-rl90" -> 90; "bt-lr" -> 270; else -> 0 },
            paint.takeIf { it !is Fill.Solid },
        )
    }

    companion object { private val GROUPS = listOf("paragraph-properties", "table-cell-properties", "graphic-properties") }
}
