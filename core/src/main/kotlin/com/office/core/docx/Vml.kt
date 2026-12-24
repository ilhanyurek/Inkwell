package com.office.core.docx

import com.office.core.drawing.Geometry
import com.office.core.drawing.Pencil
import com.office.core.ole.ArtForms
import com.office.core.ole.ArtLook
import com.office.core.ole.ArtProps
import com.office.core.ole.ArtShapes
import com.office.core.pptx.DrawingPart
import com.office.core.pptx.DrawingSource
import com.office.core.pptx.Frame
import com.office.core.pptx.SlideShape
import com.office.core.xml.XmlElement
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Shapes in the words of web pages, VML, as Word wrote them until 2007 and still does for old files. They say the same things
 * as the shapes of the binary files did, so they are turned into the properties of those.
 */
internal class Vml(private val source: DrawingSource) {

    /** One drawing: its shapes in a box of [width] and [height] points, and its place when it does not stand in the text. */
    class Drawing(val shapes: List<SlideShape>, val width: Float, val height: Float, val place: PicturePlace?, /** Its share of the width of the text, for lines from side to side. */ val across: Float)

    /** The drawings in [el]; null when it holds none. Those that are hidden are left out. */
    fun read(el: XmlElement, part: DrawingPart, words: (XmlElement) -> List<LayoutItem>): List<Drawing>? {
        val all = el.elements.filter { it.localName in SHAPES }
        return if (all.isEmpty()) null else all.mapNotNull { Reader(part, words).drawing(it) }
    }

    private inner class Reader(private val part: DrawingPart, private val words: (XmlElement) -> List<LayoutItem>) {
        private val pictures = ArrayList<Pair<ByteArray, String>>()
        private val look = ArtLook({ pictures.getOrNull(it - 1) }) { null }
        private val art = ArtShapes(look)

        fun drawing(el: XmlElement): Drawing? {
            val style = DocxImages.css(el.attr("style"))
            if (style["visibility"] == "hidden") return null
            val box = box(el, style, EMU) ?: return null
            val out = ArrayList<SlideShape>()
            shape(el, style, box.copy(x = 0, y = 0), { it }, out, 0)
            val floats = style["position"] == "absolute"
            val across = if (el.attr("o:hr") == "t" && !floats) (el.attr("o:hrpct")?.toFloatOrNull()?.div(1000f) ?: if (box.width == 0L) 1f else 0f) else 0f
            if (across > 0f && box.width == 0L) return Drawing(out.map { it.at(it.frame.copy(width = 100 * 12700L)) }, 100f, box.height / 12700f, null, across)
            return Drawing(out, box.width / 12700f, box.height / 12700f, if (floats) place(el, style, box) else null, across)
        }

        /** The place of a shape around which nothing is turned yet. Lengths without a unit are [plain] EMU, or units of the group. */
        private fun box(el: XmlElement, style: Map<String, String>, plain: Double): Frame? {
            fun length(v: String?) = (DocxImages.length(v, (plain / 12700).toFloat()) ?: 0f) * 12700.0
            fun pair(v: String?) = v.orEmpty().split(',').let { length(it.getOrNull(0)) to length(it.getOrNull(1)) }
            val x = length(style["left"]) + length(style["margin-left"])
            val y = length(style["top"]) + length(style["margin-top"])
            fun around(points: List<Pair<Double, Double>>): Frame {
                val l = points.minOf { it.first }
                val t = points.minOf { it.second }
                return frame(x + l, y + t, points.maxOf { it.first } - l, points.maxOf { it.second } - t)
            }
            return when (el.localName) {
                "line" -> around(listOf(pair(el.attr("from")), pair(el.attr("to") ?: "10,10")))
                "curve" -> around(listOf(pair(el.attr("from")), pair(el.attr("control1") ?: "10,10"), pair(el.attr("control2") ?: "20,0"), pair(el.attr("to") ?: "30,20")))
                "polyline" -> points(el, ::length).takeIf { it.size > 1 }?.let(::around)
                else -> frame(x, y, length(style["width"]), length(style["height"]))
            }
        }

        private fun frame(x: Double, y: Double, w: Double, h: Double) = Frame(x.roundToLong(), y.roundToLong(), w.roundToLong().coerceIn(0, FAR), h.roundToLong().coerceIn(0, FAR))

        private fun points(el: XmlElement, length: (String?) -> Double): List<Pair<Double, Double>> =
            el.attr("points").orEmpty().split(',', ' ').filter { it.isNotBlank() }.chunked(2).filter { it.size == 2 }.map { (a, b) -> length(a) to length(b) }

        /** [box] with the way it is turned and mirrored. */
        private fun turned(el: XmlElement, style: Map<String, String>, box: Frame): Frame {
            var across = false
            var down = false
            for (c in style["flip"].orEmpty()) if (c == 'x') across = !across else if (c == 'y') down = !down
            if (el.localName == "line") {
                fun ends(n: String, i: Int) = DocxImages.length(el.attr(n)?.split(',')?.getOrNull(i), 1f) ?: 0f
                if (ends("from", 0) > ends("to", 0)) across = !across
                if (ends("from", 1) > ends("to", 1)) down = !down
            }
            val turn = angle(style["rotation"])
            return box.copy(turned = (if (across != down) -turn else turn).mod(360f), flipH = across, flipV = down)
        }

        private fun shape(el: XmlElement, style: Map<String, String>, raw: Frame, inside: (Frame) -> Frame, out: MutableList<SlideShape>, deep: Int) {
            if (style["visibility"] == "hidden" || deep > 20) return
            val frame = turned(el, style, raw)
            if (el.localName == "group") {
                fun pair(n: String, plain: Double) = el.attr(n).orEmpty().split(',').let { p -> List(2) { p.getOrNull(it)?.trim()?.toDoubleOrNull() ?: plain } }
                val (x, y) = pair("coordorigin", 0.0)
                val (w, h) = pair("coordsize", 1000.0)
                val space = frame(x * UNIT, y * UNIT, w * UNIT, h * UNIT)
                for (c in el.elements) if (c.localName in SHAPES) runCatching {
                    val own = DocxImages.css(c.attr("style"))
                    box(c, own, UNIT)?.let { b -> shape(c, own, b, { f -> inside(f.inside(frame, space)) }, out, deep + 1) }
                }
                return
            }
            val type = type(el)
            val number = number(el, type)
            // The size it has in the end: some forms depend on it.
            val size = inside(frame)
            val p = properties(el, type, style, number)
            val outside = art.outside(number, p, frame.copy(width = size.width, height = size.height), own(el, type, number, size)) { inside(it.copy(width = frame.width, height = frame.height)) }
            val image = el.child("imagedata")
            val picture = image?.let { picture(it) }
            val content = el.child("textbox")?.child("txbxContent")
            when {
                p.text(0x00C0) != null && (content == null || ArtForms.isWordArt(number)) -> art.wordArt(number, p, outside.frame, outside.look)?.let { out += it }
                picture != null -> out += SlideShape.Picture(outside.frame, picture.first, picture.second, outside.look, look.cut(p), look.changes(p))
                content != null -> {
                    val place = ArtShapes.place(p)
                    // Text stays upright in shapes that are turned.
                    out += SlideShape.Words(outside.frame, outside.look, place.copy(turned = (place.turned - outside.frame.turned).mod(360f)), words(content))
                }
                outside.look.visible -> out += SlideShape.Figure(outside.frame, outside.look)
            }
        }

        /** The shape that [el] is a copy of. */
        private fun type(el: XmlElement): XmlElement? {
            val id = el.attr("type")?.removePrefix("#") ?: return null
            return types(part.path)[id]
        }

        private fun number(el: XmlElement, type: XmlElement?): Int = when (el.localName) {
            "rect" -> 1
            "roundrect" -> 2
            "oval" -> 3
            "line" -> 20
            "image" -> ArtForms.PICTURE
            // The number in the name of a type only counts when nothing better is known about it.
            "shape" -> listOf(el.attr("o:spt"), type?.attr("o:spt")).firstNotNullOfOrNull { it?.toFloatOrNull()?.toInt() }
                ?: if (type?.attr("path") != null) 0 else el.attr("type")?.substringAfterLast('_')?.removePrefix("t")?.toIntOrNull() ?: 0
            else -> 0
        }.let {
            when {
                it != 0 && it != 100 -> it
                // A picture in a shape that says nothing of its form is only that picture.
                el.localName == "shape" && el.child("imagedata") != null && path(el, type) == null -> ArtForms.PICTURE
                else -> 0
            }
        }

        private fun path(el: XmlElement, type: XmlElement?): String? =
            (el.attr("path") ?: el.child("path")?.attr("v") ?: type?.attr("path") ?: type?.child("path")?.attr("v"))?.takeIf { it.isNotBlank() }

        /** The form of a shape that none of the known ones has. */
        private fun own(el: XmlElement, type: XmlElement?, number: Int, size: Frame): Geometry? {
            val pen = Pencil({ it }, { it })
            when (el.localName) {
                "arc" -> {
                    val from = angle(el.attr("startangle") ?: "0") - 90
                    val sweep = (angle(el.attr("endangle") ?: "90") - 90 - from).mod(360f)
                    val slice = Pencil({ it }, { it }).apply { arc(0.5, 0.5, 0.5, 0.5, from * PI / 180, sweep * PI / 180, join = false); line(0.5, 0.5); close() }
                    pen.arc(0.5, 0.5, 0.5, 0.5, from * PI / 180, sweep * PI / 180, join = false)
                    return Geometry.of(listOfNotNull(slice.take(filled = true, stroked = false), pen.take(filled = false, stroked = true)))
                }
                "curve", "polyline" -> {
                    fun length(v: String?) = (DocxImages.length(v, 1f) ?: 0f).toDouble()
                    fun pair(v: String) = v.split(',').let { length(it.getOrNull(0)) to length(it.getOrNull(1)) }
                    val all = if (el.localName == "polyline") points(el, ::length) else listOf(pair(el.attr("from") ?: "0,0"), pair(el.attr("control1") ?: "10,10"), pair(el.attr("control2") ?: "20,0"), pair(el.attr("to") ?: "30,20"))
                    if (all.size < 2) return null
                    val (l, t) = all.minOf { it.first } to all.minOf { it.second }
                    val w = (all.maxOf { it.first } - l).let { if (it == 0.0) 1.0 else it }
                    val h = (all.maxOf { it.second } - t).let { if (it == 0.0) 1.0 else it }
                    val at = all.map { (x, y) -> (x - l) / w to (y - t) / h }
                    pen.move(at[0].first, at[0].second)
                    if (el.localName == "curve") pen.curve(at[1].first, at[1].second, at[2].first, at[2].second, at[3].first, at[3].second)
                    else { for ((x, y) in at.drop(1)) pen.line(x, y); if (all.first() == all.last()) pen.close() }
                    return Geometry.of(listOfNotNull(pen.take(filled = true, stroked = true)))
                }
            }
            if (el.localName != "shape" || number in 1..202) return null
            val path = path(el, type) ?: return null
            fun pair(n: String, plain: Double) = (el.attr(n) ?: type?.attr(n)).orEmpty().split(',').let { p -> List(2) { p.getOrNull(it)?.trim()?.toDoubleOrNull() ?: plain } }
            val (x, y) = pair("coordorigin", 0.0)
            val (w, h) = pair("coordsize", 1000.0).map { if (it == 0.0) 1.0 else it }
            val formulas = (el.child("formulas") ?: type?.child("formulas"))?.children("f").orEmpty().map { it.attr("eqn").orEmpty() }
            return VmlPath(x, y, w, h, formulas, adjust(el, type).map { it ?: 0.0 }, size.width.toDouble(), size.height.toDouble())
                .geometry(path, el.child("path")?.attr("textboxrect") ?: type?.child("path")?.attr("textboxrect"))
        }

        private fun adjust(el: XmlElement, type: XmlElement?): List<Double?> {
            fun list(e: XmlElement?) = e?.attr("adj")?.split(',')?.map { it.trim().toDoubleOrNull() }.orEmpty()
            val (own, plain) = list(el) to list(type)
            return List(max(own.size, plain.size)) { own.getOrNull(it) ?: plain.getOrNull(it) }
        }

        // --- what the attributes say, as numbers --------------------------------------------------------

        private fun properties(el: XmlElement, type: XmlElement?, style: Map<String, String>, number: Int): ArtProps {
            val own = HashMap<Int, Int>()
            val more = HashMap<Int, ByteArray>()
            fun attr(n: String) = el.attr(n) ?: type?.attr(n)
            fun part(name: String, n: String) = el.child(name)?.attributes?.get(n) ?: type?.child(name)?.attributes?.get(n)
            fun put(id: Int, v: Int?) { if (v != null) own[id] = v }
            fun flag(group: Int, bit: Int, on: Boolean?) { if (on != null) own[group] = ((own[group] ?: 0) and bit.inv()) or (bit shl 16) or if (on) bit else 0 }
            fun emu(v: String?) = DocxImages.length(v, 1 / 12700f)?.let { (it * 12700).roundToInt() }
            fun fixed(v: String?): Int? = share(v)?.let { (it * 65536).roundToInt() }
            fun words(id: Int, s: String?) { if (!s.isNullOrEmpty()) { own[id] = 1; more[id] = (s + "\u0000").toByteArray(Charsets.UTF_16LE) } }

            // Pictures and lines have nothing inside unless it is said of themselves.
            val bare = number == ArtForms.PICTURE
            flag(ArtLook.FILL_FLAGS, 0x10, yes(part("fill", "on")) ?: yes(attr("filled")) ?: if (bare || part("path", "fillok") == "f") false else true)
            put(0x0181, color(part("fill", "color") ?: attr("fillcolor")))
            put(0x0182, fixed(part("fill", "opacity") ?: attr("opacity")))
            put(0x0183, color(part("fill", "color2")))
            put(0x0184, fixed(part("fill", "o:opacity2")))
            // The program that wrote it may say more exactly what it meant.
            put(0x0180, when ((el.child("fill") ?: type?.child("fill"))?.child("fill")?.attr("type") ?: part("fill", "type")) {
                "pattern" -> 1; "tile" -> 2; "frame" -> 3; "gradientUnscaled" -> 4; "gradientCenter" -> 5; "gradientRadial" -> 6; "gradient" -> 7; "background" -> 9; else -> null
            })
            (part("fill", "r:id") ?: part("fill", "o:relid"))?.let(::picture)?.let { put(0x0186, it) }
            put(0x018B, part("fill", "angle")?.let { (angle(it) * 65536).roundToInt() })
            put(0x018C, fixed(part("fill", "focus"))?.let { (it * 100L / 65536).toInt() })
            part("fill", "focusposition")?.split(',')?.map { fixed(it) ?: 0 }?.let { at ->
                val wide = part("fill", "focussize")?.split(',')?.map { fixed(it) ?: 0 }.orEmpty()
                val (x, y) = at.getOrElse(0) { 0 } to at.getOrElse(1) { 0 }
                put(0x018D, x); put(0x018E, y); put(0x018F, x + wide.getOrElse(0) { 0 }); put(0x0190, y + wide.getOrElse(1) { 0 })
            }
            part("fill", "colors")?.split(';')?.mapNotNull { s -> s.trim().split(' ', limit = 2).takeIf { it.size == 2 }?.let { (at, c) -> color(c)?.let { (fixed(at) ?: 0) to it } } }?.takeIf { it.size > 1 }?.let { shades ->
                val b = ByteArrayOutputStream()
                fun two(v: Int) { b.write(v); b.write(v ushr 8) }
                fun four(v: Int) { two(v); two(v ushr 16) }
                two(shades.size); two(shades.size); two(8)
                for ((at, c) in shades) { four(c); four(at) }
                own[0x0197] = 1
                more[0x0197] = b.toByteArray()
            }

            flag(ArtLook.LINE_FLAGS, 0x8, yes(part("stroke", "on")) ?: yes(attr("stroked")) ?: if (bare || part("path", "strokeok") == "f") false else true)
            put(0x01C0, color(part("stroke", "color") ?: attr("strokecolor")))
            put(0x01C1, fixed(part("stroke", "opacity")))
            put(0x01CB, emu(part("stroke", "weight") ?: attr("strokeweight")))
            put(0x01CE, part("stroke", "dashstyle")?.trim()?.lowercase()?.let { DASHES[it] ?: if (it.firstOrNull()?.isDigit() == true) dash(it) else null })
            put(0x01D6, when (part("stroke", "joinstyle")) { "miter" -> 1; "bevel" -> 0; else -> 2 })
            put(0x01D7, when (part("stroke", "endcap")) { "round" -> 0; "square" -> 1; else -> 2 })
            for ((i, end) in listOf("startarrow", "endarrow").withIndex()) {
                put(0x01D0 + i, when (part("stroke", end)) { "block" -> 1; "classic" -> 2; "diamond" -> 3; "oval" -> 4; "open" -> 5; else -> null })
                put(0x01D2 + i * 2, when (part("stroke", end + "width")) { "narrow" -> 0; "wide" -> 2; else -> 1 })
                put(0x01D3 + i * 2, when (part("stroke", end + "length")) { "short" -> 0; "long" -> 2; else -> 1 })
            }

            if (yes(part("shadow", "on")) == true) {
                flag(0x023F, 0x2, true)
                put(0x0201, color(part("shadow", "color")))
                put(0x0204, fixed(part("shadow", "opacity")))
                part("shadow", "offset")?.split(',')?.let { put(0x0205, emu(it.getOrNull(0)) ?: 0); put(0x0206, emu(it.getOrNull(1)) ?: 0) }
            }

            adjust(el, type).forEachIndexed { i, v -> put(0x0147 + i, v?.roundToInt()) }
            if (el.localName == "roundrect") put(0x0147, ((fixed(el.attr("arcsize")) ?: 13107) * 21600L / 65536).toInt())

            val box = el.child("textbox")
            val inside = DocxImages.css(box?.attr("style"))
            box?.attr("inset")?.split(',')?.forEachIndexed { i, v -> if (i < 4) put(0x0081 + i, emu(v)) }
            put(0x0087, when (style["v-text-anchor"]) { "middle" -> 1; "bottom" -> 2; "top-center" -> 3; "middle-center" -> 4; "bottom-center" -> 5; else -> null })
            if (style["mso-wrap-style"] == "none") put(0x0085, 2)
            flag(0x00BF, 0x2, inside["mso-fit-shape-to-text"]?.let { it == "t" })
            put(0x0088, when {
                inside["layout-flow"] == null || inside["layout-flow"]!!.startsWith("horizontal") -> null
                inside["mso-layout-flow-alt"] == "bottom-to-top" -> 2
                else -> 1
            })

            if (yes(part("textpath", "on")) == true || ArtForms.isWordArt(number) && el.child("textpath") != null) {
                val text = DocxImages.css(part("textpath", "style"))
                words(0x00C0, part("textpath", "string"))
                words(0x00C5, text["font-family"]?.trim('"', '\'', ' '))
                put(0x00C3, DocxImages.length(text["font-size"], 1f)?.let { (it * 65536).roundToInt() })
                put(0x00C2, when (text["v-text-align"]) { "left" -> 2; "right" -> 3; "justify", "stretch-justify", "letter-justify" -> 4; else -> 1 })
                put(0x00C4, fixed(text["v-text-spacing"]))
                flag(0x00FF, 0x20, text["font-weight"]?.let { it == "bold" || (it.toIntOrNull() ?: 0) >= 600 })
                flag(0x00FF, 0x10, text["font-style"]?.let { it == "italic" || it == "oblique" })
                flag(0x00FF, 0x8, text["text-decoration"]?.let { "underline" in it })
                flag(0x00FF, 0x1, text["text-decoration"]?.let { "line-through" in it })
                flag(0x00FF, 0x2, text["font-variant"]?.let { it == "small-caps" })
            }

            el.child("imagedata")?.let { i ->
                put(0x0100, fixed(i.attr("croptop"))); put(0x0101, fixed(i.attr("cropbottom"))); put(0x0102, fixed(i.attr("cropleft"))); put(0x0103, fixed(i.attr("cropright")))
                put(0x0107, color(i.attr("chromakey")))
                put(0x0108, fixed(i.attr("gain"))); put(0x0109, fixed(i.attr("blacklevel")))
                flag(0x013F, 0x4, yes(i.attr("grayscale"))); flag(0x013F, 0x2, yes(i.attr("bilevel")))
            }
            return ArtProps.of(own, more)
        }

        /** The number of a picture among those of this drawing. */
        private fun picture(id: String): Int? = source.picture(part.rels, id)?.let { pictures += it; pictures.size }

        private fun picture(image: XmlElement): Pair<ByteArray, String>? = listOfNotNull(image.attributes["r:id"], image.attributes["o:relid"], image.attributes["r:pict"]).firstNotNullOfOrNull { source.picture(part.rels, it) }

        private fun place(el: XmlElement, style: Map<String, String>, box: Frame): PicturePlace {
            val around = el.elements.firstOrNull { it.localName == "wrap" }
            fun from(axis: String, anchor: String): PicturePlace.From {
                val v = style["mso-position-$axis-relative"] ?: around?.attr(anchor)
                return from(v)
            }
            val wrap = when (around?.attr("type")) { "square", "tight", "through" -> PicturePlace.Wrap.SIDES; "topAndBottom" -> PicturePlace.Wrap.LINES; else -> PicturePlace.Wrap.NONE }
            val order = style["z-index"]?.toLongOrNull() ?: 0L
            fun gap(side: String, plain: Float) = (DocxImages.length(style["mso-wrap-distance-$side"], 1f) ?: plain).coerceIn(0f, 720f)
            // Shares are counted in tenths of a percent; numbers below zero mean that there is none.
            fun part(name: String) = style["mso-$name-percent"]?.toFloatOrNull()?.takeIf { it > 0f }?.div(1000f)
            fun size(side: String) = part(side)?.let { PicturePlace.Share(style["mso-$side-relative"]?.let(::from)?.takeIf { f -> f != PicturePlace.From.TEXT } ?: PicturePlace.From.PAGE, it) }
            return PicturePlace(
                from("horizontal", "anchorx"), box.x / 12700f, DocxImages.align(style["mso-position-horizontal"]), from("vertical", "anchory"), box.y / 12700f, DocxImages.align(style["mso-position-vertical"]),
                wrap, order < 0 && wrap == PicturePlace.Wrap.NONE, order, gap("left", 9f), gap("top", 0f), gap("right", 9f), gap("bottom", 0f), size("width"), size("height"), part("left"), part("top"),
                el.attr("wrapcoords")?.takeIf { around?.attr("type") != "square" }?.split(' ', ',')?.mapNotNull { it.toFloatOrNull() }?.chunked(2)?.filter { it.size == 2 }?.let { all -> WordDrawings.edge(all.map { (a, b) -> a to b }) },
                yes(el.attr("o:allowincell")) != false, WordDrawings.side(around?.attr("side")),
            )
        }

        private fun from(v: String?) = when (v) {
            "page" -> PicturePlace.From.PAGE
            "margin" -> PicturePlace.From.MARGIN
            "left-margin-area", "inner-margin-area", "top-margin-area" -> PicturePlace.From.BEFORE
            "right-margin-area", "outer-margin-area", "bottom-margin-area" -> PicturePlace.From.AFTER
            else -> PicturePlace.From.TEXT
        }
    }

    private val known = HashMap<String, Map<String, XmlElement>>()

    /** The forms that a part describes once and then uses by their name. */
    private fun types(path: String): Map<String, XmlElement> = synchronized(known) { known.getOrPut(path) { source.xml(path)?.descendants("shapetype").orEmpty().associateBy { it.attr("id").orEmpty() } } }

    companion object {
        private const val EMU = 9525.0

        /** Units of a group become as many of our own, so that nothing is lost to rounding. */
        private const val UNIT = 1000.0
        private const val FAR = 1_000_000_000_000L
        val SHAPES = setOf("shape", "rect", "roundrect", "oval", "line", "polyline", "curve", "arc", "image", "group")
        private val DASHES = mapOf(
            "solid" to 0, "shortdash" to 1, "shortdot" to 2, "shortdashdot" to 3, "shortdashdotdot" to 4, "dot" to 5, "dash" to 6, "longdash" to 7, "dashdot" to 8, "longdashdot" to 9, "longdashdotdot" to 10,
        )

        private fun dash(v: String): Int? = v.split(' ').mapNotNull { it.toFloatOrNull() }.let { n ->
            if (n.size < 2 || n.any { it <= 0f }) null else if (n.size > 2) (if (n.size > 4) 4 else 3) else if (n[0] <= 1.5f) 2 else if (n[0] < 3.5f) 1 else if (n[0] < 6f) 6 else 7
        }

        private fun yes(v: String?): Boolean? = when (v?.lowercase()) { "t", "true", "1", "on" -> true; "f", "false", "0", "off" -> false; else -> null }

        /** A share: ".5", "50%" or "32768f". */
        private fun share(v: String?): Float? {
            val s = v?.trim() ?: return null
            return if (s.endsWith("f")) s.dropLast(1).toFloatOrNull()?.div(65536f) else if (s.endsWith("%")) s.dropLast(1).toFloatOrNull()?.div(100f) else s.toFloatOrNull()
        }

        /** Degrees, or 65536ths of them with "fd" behind. */
        private fun angle(v: String?): Float = v?.trim()?.let { if (it.endsWith("fd")) it.dropLast(2).toFloatOrNull()?.div(65536f) else it.toFloatOrNull() }?.takeIf { abs(it) < 1e7f } ?: 0f

        /** A colour the way the binary files write it down. What stands in brackets behind it is where it comes from. */
        fun color(v: String?): Int? {
            val s = v?.substringBefore('[')?.trim()?.lowercase()?.ifEmpty { null } ?: return null
            fun plain(rgb: Int) = (rgb and 0xFF shl 16) or (rgb and 0xFF00) or (rgb ushr 16 and 0xFF)
            if (s.startsWith("#")) {
                val hex = s.drop(1).let { if (it.length == 3) it.map { c -> "$c$c" }.joinToString("") else it }
                return hex.takeIf { it.length == 6 }?.toIntOrNull(16)?.let(::plain)
            }
            NAMED[s]?.let { return plain(it) }
            // One that is worked out from another one of the shape.
            val words = s.split(' ', '(', ')').filter { it.isNotEmpty() }
            val base = when (words.firstOrNull()) { "fill" -> 0xF0; "line", "lineorfill" -> 0xF2; "shadow" -> 0xF3; "this" -> 0xF0; "fillorline" -> 0xF7; else -> SYSTEM[words.firstOrNull()] ?: return null }
            val change = when (words.getOrNull(1)) { "darken" -> 1; "lighten" -> 2; "add" -> 3; "subtract" -> 4; "reversesubtract" -> 5; "blackwhite" -> 6; else -> 0 }
            val amount = (words.getOrNull(2)?.toIntOrNull() ?: 0).coerceIn(0, 255)
            return 0x10000000 or (amount shl 16) or (change shl 8) or base
        }

        private val NAMED = mapOf(
            "black" to 0, "white" to 0xFFFFFF, "red" to 0xFF0000, "green" to 0x008000, "lime" to 0x00FF00, "blue" to 0x0000FF, "yellow" to 0xFFFF00, "aqua" to 0x00FFFF, "cyan" to 0x00FFFF, "fuchsia" to 0xFF00FF,
            "magenta" to 0xFF00FF, "silver" to 0xC0C0C0, "gray" to 0x808080, "grey" to 0x808080, "maroon" to 0x800000, "olive" to 0x808000, "purple" to 0x800080, "teal" to 0x008080, "navy" to 0x000080, "orange" to 0xFFA500,
        )

        private val SYSTEM = mapOf(
            "window" to 5, "windowtext" to 8, "background" to 1, "activecaption" to 2, "menu" to 4, "menutext" to 7, "captiontext" to 9, "highlight" to 13, "highlighttext" to 14, "buttonface" to 15, "threedface" to 15,
            "buttonshadow" to 16, "threedshadow" to 16, "graytext" to 17, "buttontext" to 18, "buttonhighlight" to 20, "threedhighlight" to 20, "threeddarkshadow" to 21, "threedlightshadow" to 22, "infotext" to 23,
            "infobackground" to 24,
        )
    }
}
