package com.office.core.doc

import com.office.core.drawing.OutlinePath
import com.office.core.drawing.Shade
import com.office.core.ole.ArtForms
import com.office.core.ole.ArtLook
import com.office.core.ole.ArtProps
import com.office.core.ole.ArtShapes
import com.office.core.ole.BlipStore
import com.office.core.ole.Rec
import com.office.core.pptx.Frame
import com.office.core.word.WordPackage
import com.office.core.xml.xmlEscape
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * The shapes of an old Word file: pictures, drawings and text boxes at places of their own. They become VML, which says the
 * same things in words. [words] writes the text of a box: from where to where, into which part, and to which place there.
 */
internal class DocShapes(private val file: DocFile, private val out: WordPackage, private val words: (Int, Int, WordPackage.Part, StringBuilder) -> Unit) {
    /** Where a shape stands: its corners in twips, and what they are counted from. */
    private class Spot(val id: Int, val box: IntArray, val flags: Int) {
        fun bits(from: Int, mask: Int) = flags ushr from and mask
    }

    /** [order] says which shapes lie on top of others. */
    private class Shape(val rec: Rec, val order: Int)

    /** The stories of the text boxes, in the main text or in headers. */
    private class Boxes(val list: Places, val from: Int, val to: Int)

    private val spots = HashMap<Int, Spot>()
    private val shapes = HashMap<Int, Shape>()
    private var ground: Rec? = null
    private var pictures = BlipStore(emptyList(), null, "")
    private val art = ArtLook({ pictures.get(it) }) { null }
    private val main = Boxes(file.list(0x25A, 22), file.boxes, file.headerBoxes)
    private val header = Boxes(file.list(0x26A, 22), file.headerBoxes, file.end)
    /** The forms that each part has described already. */
    private val described = HashSet<Pair<String, Int>>()

    init {
        runCatching { spots(0x1DA, 0) }
        runCatching { spots(0x1E2, file.headers) }
        runCatching { read() }
    }

    private fun spots(at: Int, from: Int) {
        val list = file.list(at, 26)
        for (i in 0 until list.count) {
            val o = list.data(i)
            spots[from + list.cp(i)] = Spot(file.table.i32(o), IntArray(4) { file.table.i32(o + 4 + it * 4) }, file.table.u16(o + 20))
        }
    }

    private fun read() {
        val (at, size) = file.position(0x22A)
        if (size < 8) return
        val end = at + size
        val all = Rec.at(file.table, at, end) ?: return
        pictures = BlipStore(all.child(0xF001)?.children.orEmpty(), file.word.b, "media")
        // Behind what all drawings share stand the drawings: that of the main text and that of the headers, each after one more byte.
        var next = all.end
        while (next < end) {
            val kind = file.table.u8(next)
            val drawing = Rec.at(file.table, next + 1, end) ?: break
            drawing.child(0xF003)?.children.orEmpty().drop(1).forEachIndexed { i, r -> head(r)?.let { shapes[it.i32(0)] = Shape(r, i) } }
            if (kind == 0) ground = drawing.all(0xF004).firstOrNull { (it.child(0xF00A)?.i32(4) ?: 0) and 0x400 != 0 }
            next = drawing.end
        }
    }

    /** What stands first in a shape, or in the first shape of a group: its number, its kind and how it is mirrored. */
    private fun head(r: Rec): Rec? = (if (r.type == GROUP) r.child(SHAPE) else r.takeIf { it.type == SHAPE })?.child(0xF00A)

    /** The shape whose sign stands at [cp] in the text, for [part] of the new file. */
    fun at(cp: Int, part: WordPackage.Part): String? {
        val spot = spots[cp] ?: return null
        val shape = shapes[spot.id] ?: return null
        return Writer(part, if (cp >= file.headers) header else main).write(shape, spot)?.let { "<w:pict>$it</w:pict>" }
    }

    /** A shape in the line that is as large as so many twips. */
    fun inline(r: Rec, wide: Double, high: Double, part: WordPackage.Part): String? {
        val p = ArtProps.of(r.children)
        val head = head(r) ?: return null
        if (head.i32(4) and 0x8 != 0) return null
        val writer = Writer(part, main)
        if (p.on(GROUP_FLAGS, 0x800) == true) return "<w:pict>${writer.rule(p, head)}</w:pict>"
        val frame = Frame(0, 0, (wide * 635).roundToLong(), (high * 635).roundToLong())
        return writer.shape(r, p, head, frame, 12700.0, "pt", StringBuilder(), "", "", 0)?.let { "<w:pict>$it</w:pict>" }
    }

    /** The line around a shape in the words of newer files. */
    fun frame(p: ArtProps): String? = if (p.on(ArtLook.LINE_FLAGS, 0x8) != true) null else line((p[0x01CB] ?: 9525).toLong(), hex(art.color(p[0x01C0] ?: 0, p) ?: 0xFF000000).drop(1))

    fun line(width: Long, color: String) = "<a:ln w=\"$width\"><a:solidFill><a:srgbClr val=\"${color.uppercase()}\"/></a:solidFill></a:ln>"

    /** What is done to the colours of a picture, in the words of newer files. */
    fun changes(p: ArtProps): String {
        val x = StringBuilder()
        if (p.on(0x013F, 0x4) == true) x.append("<a:grayscl/>")
        if (p.on(0x013F, 0x2) == true) x.append("<a:biLevel thresh=\"50000\"/>")
        val bright = ((p[0x0109] ?: 0) / 32768.0 * 100_000).roundToInt().coerceIn(-100_000, 100_000)
        val gain = p.fixed(0x0108) ?: 1f
        val contrast = ((if (gain <= 1f) gain - 1 else 1 - 1 / gain) * 100_000).roundToInt()
        if (bright != 0 || contrast != 0) x.append("<a:lum bright=\"$bright\" contrast=\"$contrast\"/>")
        return x.toString()
    }

    /** The colour or the picture behind all pages, if there is one that is shown. */
    fun background(): String? = runCatching {
        val (at, size) = file.position(0x192)
        val p = ArtProps.of(ground?.children ?: return null)
        if (size < 600 || file.table.u8(at + 598) and 0x80 == 0 || p.on(ArtLook.FILL_FLAGS, 0x10) == false) return null
        val color = art.color(p[0x0181] ?: WHITE, p)
        val kind = p[0x0180] ?: 0
        if (kind == 0 && color.let { it == null || it and 0xFFFFFF == 0xFFFFFFL }) return null
        val writer = Writer(out.document, main)
        val x = writer.fill(p)
        "<w:background w:color=\"${hex(color ?: 0xFFFFFFFF).drop(1).uppercase()}\">" + (if (kind == 0) "" else "<v:background id=\"_x0000_s1025\"${writer.filled(p, true)}>$x</v:background>") + "</w:background>"
    }.getOrNull()

    private inner class Writer(private val part: WordPackage.Part, private val boxes: Boxes) {

        fun write(shape: Shape, spot: Spot): String? {
            val r = shape.rec
            val head = head(r) ?: return null
            val p = ArtProps.of((if (r.type == GROUP) r.child(SHAPE) else r)!!.children)
            val flags = head.i32(4)
            if (flags and 0x8 != 0) return null
            val frame = own(head.instance, p, ArtShapes.frame(spot.box, flags, p.fixed(0x0004) ?: 0f, 635.0))
            val style = StringBuilder()
            val more = StringBuilder()
            // One that stands in the line like a letter has no place of its own.
            val inline = p[0x053F]?.let { it and 0x10001 == 0x10001 } == true
            if (!inline) {
                place(p, spot, shape.order, frame, style)
                wrap(p, spot, more)
            }
            return shape(r, p, head, frame, 12700.0, "pt", style, attributes(p, spot), more.toString(), 0)
        }

        /** A line from side to side, or as much of the way as it says. */
        fun rule(p: ArtProps, head: Rec): String {
            val share = p[0x0393] ?: 0
            val width = p[0x0396] ?: 0
            val side = listOf("left", "center", "right").getOrElse(p[0x0394] ?: 0) { "left" }
            return "<v:rect id=\"_x0000_i${head.i32(0)}\" style=\"width:${number(width / 20.0)}pt;height:${number((p[0x0395] ?: 30) / 20.0)}pt\"" +
                (if (share > 0 || width > 0) " o:hrpct=\"$share\"" else "") + " o:hralign=\"$side\"" + (if (p.on(GROUP_FLAGS, 0x2000) == true) " o:hrstd=\"t\"" else "") +
                (if (p.on(GROUP_FLAGS, 0x1000) == true) " o:hrnoshade=\"t\"" else "") + " o:hr=\"t\"${filled(p, true)}${stroked(p, true)}>${fill(p)}${stroke(p)}</v:rect>"
        }

        /**
         * Some programs say how much room letters take that go from corner to corner, and not how large they are themselves:
         * then all one knows is what both of their sides are together.
         */
        private fun own(type: Int, p: ArtProps, frame: Frame): Frame {
            val turn = (p.fixed(0x0004) ?: 0f).mod(90f)
            val letters = p.text(0x00C0)?.trim()?.length ?: 0
            if (!ArtForms.isWordArt(type) || letters < 3 || abs(turn - 45f) > 1f || abs(frame.width - frame.height) > frame.width / 50) return frame
            val both = frame.width * sqrt(2.0)
            val high = (both / (1 + letters * 0.5)).roundToLong()
            val wide = both.roundToLong() - high
            return frame.copy(x = frame.x + (frame.width - wide) / 2, y = frame.y + (frame.height - high) / 2, width = wide, height = high)
        }

        private fun place(p: ArtProps, spot: Spot, order: Int, frame: Frame, style: StringBuilder) {
            style.append("position:absolute;margin-left:${number(frame.x / 12700.0)}pt;margin-top:${number(frame.y / 12700.0)}pt;")
            val behind = p.on(GROUP_FLAGS, 0x20) == true
            style.append("z-index:${(if (behind) -251658240L else 251658240L) + order * 1024L};")
            fun gap(id: Int, name: String, plain: Int) = p[id]?.takeIf { it != plain }?.let { style.append("mso-wrap-distance-$name:${number(it / 12700.0)}pt;") }
            gap(0x0384, "left", 114300); gap(0x0385, "top", 0); gap(0x0386, "right", 114300); gap(0x0387, "bottom", 0)
            fun share(id: Int, name: String, of: Int, what: String, names: List<String>) = p[id]?.takeIf { it > 0 }?.let {
                style.append("mso-$name-percent:$it;mso-$what-relative:${names.getOrElse(p[of] ?: 0) { "margin" }};")
            }
            share(0x07C0, "width", 0x07C4, "width", ACROSS_SHARES)
            share(0x07C1, "height", 0x07C5, "height", DOWN_SHARES)
            p[0x07C2]?.takeIf { it > 0 }?.let { style.append("mso-left-percent:$it;") }
            p[0x07C3]?.takeIf { it > 0 }?.let { style.append("mso-top-percent:$it;") }
            ACROSS.getOrNull(p[0x038F] ?: 0)?.let { style.append("mso-position-horizontal:$it;") }
            style.append("mso-position-horizontal-relative:${ACROSS_FROM.getOrElse(p[0x0390] ?: spot.bits(1, 3)) { "text" }};")
            DOWN.getOrNull(p[0x0391] ?: 0)?.let { style.append("mso-position-vertical:$it;") }
            style.append("mso-position-vertical-relative:${DOWN_FROM.getOrElse(p[0x0392] ?: spot.bits(3, 3)) { "text" }};")
        }

        private fun wrap(p: ArtProps, spot: Spot, more: StringBuilder) {
            val kind = when (spot.bits(5, 15)) { 0, 2 -> "square"; 1 -> "topAndBottom"; 4 -> "tight"; 5 -> "through"; else -> "" }
            val side = if (kind == "" || kind == "topAndBottom") null else listOf(null, "left", "right", "largest").getOrNull(spot.bits(9, 15))
            fun from(v: Int) = when (v) { 0 -> "margin"; 1 -> "page"; else -> null }
            val x = from(p[0x0390] ?: spot.bits(1, 3))
            val y = from(p[0x0392] ?: spot.bits(3, 3))
            if (kind == "" && x == null && y == null) return
            more.append("<w10:wrap${attribute("type", kind.ifEmpty { null })}${attribute("side", side)}${attribute("anchorx", x)}${attribute("anchory", y)}/>")
        }

        private fun attributes(p: ArtProps, spot: Spot): String {
            val x = StringBuilder()
            if (spot.bits(5, 15).let { it == 4 || it == 5 }) p.list(0x0383)?.let { (b, n, size) ->
                if (size >= 4 && n > 2) x.append(" wrapcoords=\"").append((0 until n).joinToString(" ") { i ->
                    val at = 6 + i * size
                    if (size >= 8) "${b.i32(at)} ${b.i32(at + 4)}" else "${b.i16(at)} ${b.i16(at + 2)}"
                }).append('"')
            }
            if (p.on(GROUP_FLAGS, 0x8000) == false) x.append(" o:allowincell=\"f\"")
            if (p.on(GROUP_FLAGS, 0x200) == false) x.append(" o:allowoverlap=\"f\"")
            return x.toString()
        }

        /**
         * One shape or a group of them. [place] is how it stands, [more] what comes at its end; lengths are written in [unit],
         * of which [each] make one of those that [frame] counts.
         */
        fun shape(r: Rec, p: ArtProps, head: Rec, frame: Frame, each: Double, unit: String, place: StringBuilder, extra: String, more: String, deep: Int): String? {
            if (deep > 20) return null
            val style = place.append("width:${number(frame.width / each)}$unit;height:${number(frame.height / each)}$unit;")
            p.fixed(0x0004)?.takeIf { it != 0f }?.let { style.append("rotation:${number(it.toDouble())};") }
            val mirrored = head.i32(4).let { (if (it and 0x40 != 0) "x" else "") + if (it and 0x80 != 0) "y" else "" }
            if (mirrored.isNotEmpty()) style.append("flip:${if (mirrored == "xy") "x y" else mirrored};")
            if (p.on(GROUP_FLAGS, 0x2) == true) style.append("visibility:hidden;")
            val id = " id=\"_x0000_s${head.i32(0)}\""
            val alt = attribute("alt", p.text(0x0381))
            if (r.type == GROUP) return group(r, "$id$alt style=\"${style.trimEnd(';')}\"$extra", more, deep)

            val type = head.instance
            val picture = p[0x0104]?.takeIf { it > 0 }?.let(pictures::get)
            if (picture == null && type == ArtForms.PICTURE) return null
            ANCHORS.getOrNull(p[0x0087] ?: 0)?.let { style.append("v-text-anchor:$it;") }
            if (p[0x0085] == 2) style.append("mso-wrap-style:none;")
            val first = StringBuilder()
            val name: String
            val form = StringBuilder(id)
            when (type) {
                1 -> name = "rect"
                2 -> { name = "roundrect"; form.append(" arcsize=\"${((p[0x0147] ?: 3600).coerceIn(0, 10800) * 65536L / 21600)}f\"") }
                3 -> name = "oval"
                else -> {
                    name = "shape"
                    if (type == ArtForms.PICTURE || type == ArtForms.TEXT_BOX || ArtForms.isWordArt(type)) {
                        if (described.add(part.name to type)) first.append(description(type))
                        form.append(" type=\"#_x0000_t$type\"")
                    } else form.append(path(type, p, frame))
                    adjust(p)?.let { form.append(" adj=\"$it\"") }
                }
            }
            val line = ArtForms.isLine(type)
            form.append(alt).append(" style=\"${style.trimEnd(';')}\"").append(extra)
            form.append(filled(p, !line && type != ArtForms.PICTURE, line)).append(stroked(p, type != ArtForms.PICTURE))
            val inside = StringBuilder(fill(p)).append(stroke(p)).append(shadow(p))
            when {
                picture != null -> inside.append(image(picture.first, p))
                p.text(0x00C0) != null && ArtForms.isWordArt(type) -> inside.append(wordArt(p))
                else -> inside.append(textBox(p))
            }
            return "$first<v:$name$form>$inside$more</v:$name>"
        }

        private fun group(r: Rec, attributes: String, more: String, deep: Int): String {
            val own = r.child(SHAPE)?.child(0xF009)
            val (l, t, w, h) = List(4) { own?.i32(it * 4) ?: 0 }
            val x = StringBuilder("<v:group$attributes coordorigin=\"$l,$t\" coordsize=\"${(w - l).takeIf { it != 0 } ?: 1000},${(h - t).takeIf { it != 0 } ?: 1000}\">")
            for (c in r.children.drop(1)) {
                val head = head(c) ?: continue
                val body = if (c.type == GROUP) c.child(SHAPE) ?: continue else c
                val box = body.child(0xF00F) ?: continue
                if (head.i32(4) and 0x8 != 0) continue
                val p = ArtProps.of(body.children)
                val frame = ArtShapes.frame(IntArray(4) { box.i32(it * 4) }, head.i32(4), p.fixed(0x0004) ?: 0f, 1.0)
                runCatching { shape(c, p, head, frame, 1.0, "", StringBuilder("position:absolute;left:${frame.x};top:${frame.y};"), "", "", deep + 1) }.getOrNull()?.let(x::append)
            }
            return x.append(more).append("</v:group>").toString()
        }

        // --- forms ----------------------------------------------------------------------------------------

        private fun adjust(p: ArtProps): String? {
            val v = (0..9).map { p[0x0147 + it] }
            return if (v.all { it == null }) null else v.dropLastWhile { it == null }.joinToString(",") { it?.toString() ?: "" }
        }

        /** The form as lines and curves, so that everybody can draw it, with its number for those who know it. */
        private fun path(type: Int, p: ArtProps, frame: Frame): String {
            val w = frame.width.coerceAtLeast(1).toDouble()
            val h = frame.height.coerceAtLeast(1).toDouble()
            val form = ArtForms.of(type, p, w, h)
            val made = form.geometry.outline(w, h)
            // As many units as the form is wide and high, but at least so many that nothing is lost.
            val scale = SIZE / maxOf(w, h)
            fun across(v: Float) = (v * scale).roundToLong()
            fun down(v: Float) = ((if (form.upsideDown) h - v else v.toDouble()) * scale).roundToLong()
            val x = StringBuilder(if (type == 0) "" else " o:spt=\"$type\"")
            x.append(" coordsize=\"${(w * scale).roundToLong().coerceAtLeast(1)},${(h * scale).roundToLong().coerceAtLeast(1)}\" path=\"")
            for (o in made.paths) steps(o, ::across, ::down, x)
            return x.append('"').toString()
        }

        private fun steps(o: OutlinePath, across: (Float) -> Long, down: (Float) -> Long, x: StringBuilder) {
            var at = 0
            fun point() = "${across(o.points[at])},${down(o.points[at + 1])}".also { at += 2 }
            for (step in o.ops) when (step) {
                'M' -> x.append('m').append(point())
                'L' -> x.append('l').append(point())
                'C' -> x.append('c').append(point()).append(',').append(point()).append(',').append(point())
                'Z' -> x.append('x')
            }
            if (o.shade == Shade.NONE) x.append("nf")
            if (!o.stroked) x.append("ns")
            x.append('e')
        }

        private fun description(type: Int): String {
            val begin = "<v:shapetype id=\"_x0000_t$type\" coordsize=\"21600,21600\" o:spt=\"$type\""
            return when (type) {
                ArtForms.PICTURE -> "$begin o:preferrelative=\"t\" path=\"m@4@5l@4@11@9@11@9@5xe\" filled=\"f\" stroked=\"f\"><v:stroke joinstyle=\"miter\"/><v:formulas>" +
                    listOf(
                        "if lineDrawn pixelLineWidth 0", "sum @0 1 0", "sum 0 0 @1", "prod @2 1 2", "prod @3 21600 pixelWidth", "prod @3 21600 pixelHeight", "sum @0 0 1", "prod @6 1 2", "prod @7 21600 pixelWidth",
                        "sum @8 21600 0", "prod @7 21600 pixelHeight", "sum @10 21600 0",
                    ).joinToString("") { "<v:f eqn=\"$it\"/>" } +
                    "</v:formulas><v:path o:extrusionok=\"f\" gradientshapeok=\"t\" o:connecttype=\"rect\"/><o:lock v:ext=\"edit\" aspectratio=\"t\"/></v:shapetype>"
                ArtForms.TEXT_BOX -> "$begin path=\"m,l,21600r21600,l21600,xe\"><v:stroke joinstyle=\"miter\"/><v:path gradientshapeok=\"t\" o:connecttype=\"rect\"/></v:shapetype>"
                // Letters between two lines.
                else -> "$begin path=\"m,l21600,m,21600l21600,21600e\"><v:path textpathok=\"t\" o:connecttype=\"rect\"/><v:textpath on=\"t\" fitshape=\"t\"/><o:lock v:ext=\"edit\" text=\"t\" shapetype=\"t\"/></v:shapetype>"
            }
        }

        // --- how it is painted ----------------------------------------------------------------------------

        private fun color(p: ArtProps, id: Int): String? = p[id]?.let { art.color(it, p) }?.let(::hex)

        fun filled(p: ArtProps, plainly: Boolean, line: Boolean = false): String =
            (if (line) " filled=\"f\"" else p.on(ArtLook.FILL_FLAGS, 0x10)?.takeIf { it != plainly }?.let { if (it) " filled=\"t\"" else " filled=\"f\"" } ?: "") + attribute("fillcolor", color(p, 0x0181))

        private fun stroked(p: ArtProps, plainly: Boolean): String =
            (p.on(ArtLook.LINE_FLAGS, 0x8)?.takeIf { it != plainly }?.let { if (it) " stroked=\"t\"" else " stroked=\"f\"" } ?: "") + attribute("strokecolor", color(p, 0x01C0)) +
                attribute("strokeweight", p[0x01CB]?.let { "${number(it / 12700.0)}pt" })

        fun fill(p: ArtProps): String {
            if (p.on(ArtLook.FILL_FLAGS, 0x10) == false) return ""
            val kind = p[0x0180] ?: 0
            val x = StringBuilder()
            fun part(id: Int) = p[id]?.takeIf { it in 0..0xFFFF }?.let { "${it}f" }
            x.append(attribute("opacity", part(0x0182)))
            if (kind != 0) {
                x.append(attribute("color2", color(p, 0x0183))).append(attribute("o:opacity2", part(0x0184)))
                if (kind in 1..3) {
                    val picture = p[0x0186]?.takeIf { it > 0 }?.let(pictures::get)
                    if (picture != null) x.append(" r:id=\"${this.part.picture(picture.first)}\"${attribute("o:title", p.text(0x0187)?.substringAfterLast('\\')) }${attribute("type", listOf("pattern", "tile", "frame")[kind - 1])}")
                }
                if (kind in 4..8) {
                    x.append(attribute("angle", p.fixed(0x018B)?.takeIf { it != 0f }?.let { number(it.toDouble()) })).append(attribute("focus", p[0x018C]?.let { "$it%" }))
                    if (kind == 5 || kind == 6) {
                        val (l, t, r, b) = (0x018D..0x0190).map { p[it] ?: 0 }
                        x.append(" focusposition=\"${l}f,${t}f\" focussize=\"${r - l}f,${b - t}f\"")
                    }
                    p.list(0x0197)?.let { (b, n, size) ->
                        if (size >= 8 && n > 1) x.append(" colors=\"").append((0 until n).mapNotNull { i -> art.color(b.i32(6 + i * size), p)?.let { "${b.i32(10 + i * size)}f ${hex(it)}" } }.joinToString(";")).append('"')
                    }
                    x.append(if (kind == 5 || kind == 6) " type=\"gradientRadial\"" else " type=\"gradient\"")
                }
            }
            if (x.isEmpty() && kind != 9) return ""
            val exact = when (kind) { 4 -> "gradientUnscaled"; 5 -> "gradientCenter"; 9 -> "background"; else -> null }
            return "<v:fill$x" + if (exact == null) "/>" else "><o:fill v:ext=\"view\" type=\"$exact\"/></v:fill>"
        }

        private fun stroke(p: ArtProps): String {
            if (p.on(ArtLook.LINE_FLAGS, 0x8) == false) return ""
            val x = StringBuilder(attribute("opacity", p[0x01C1]?.takeIf { it in 0..0xFFFF }?.let { "${it}f" }))
            x.append(attribute("linestyle", p[0x01CD]?.let { listOf(null, "thinThin", "thickThin", "thinThick", "thickBetweenThin").getOrNull(it) }))
            x.append(attribute("dashstyle", p[0x01CE]?.takeIf { it > 0 }?.let(DASHES::getOrNull)))
            x.append(attribute("joinstyle", p[0x01D6]?.let { listOf("bevel", "miter").getOrNull(it) })).append(attribute("endcap", p[0x01D7]?.let { listOf("round", "square").getOrNull(it) }))
            for ((i, end) in listOf("startarrow", "endarrow").withIndex()) {
                val tip = TIPS.getOrNull(p[0x01D0 + i] ?: 0) ?: continue
                x.append(attribute(end, tip)).append(attribute(end + "width", listOf("narrow", null, "wide").getOrNull(p[0x01D2 + i * 2] ?: 1)))
                x.append(attribute(end + "length", listOf("short", null, "long").getOrNull(p[0x01D3 + i * 2] ?: 1)))
            }
            return if (x.isEmpty()) "" else "<v:stroke$x/>"
        }

        private fun shadow(p: ArtProps): String {
            if (p.on(0x023F, 0x2) != true) return ""
            return "<v:shadow on=\"t\"${attribute("color", color(p, 0x0201))}${attribute("opacity", p[0x0204]?.takeIf { it in 0..0xFFFF }?.let { "${it}f" })}" +
                " offset=\"${number((p[0x0205] ?: 25400) / 12700.0)}pt,${number((p[0x0206] ?: 25400) / 12700.0)}pt\"/>"
        }

        // --- what is in it --------------------------------------------------------------------------------

        private fun image(bytes: ByteArray, p: ArtProps): String {
            fun part(name: String, id: Int, plain: Int) = attribute(name, p[id]?.takeIf { it != plain }?.let { "${it}f" })
            fun flag(name: String, bit: Int) = if (p.on(0x013F, bit) == true) " $name=\"t\"" else ""
            return "<v:imagedata r:id=\"${part.picture(bytes)}\"" + part("croptop", 0x0100, 0) + part("cropbottom", 0x0101, 0) + part("cropleft", 0x0102, 0) + part("cropright", 0x0103, 0) +
                attribute("chromakey", color(p, 0x0107)) + part("gain", 0x0108, 65536) + part("blacklevel", 0x0109, 0) + flag("grayscale", 0x4) + flag("bilevel", 0x2) + "/>"
        }

        private fun wordArt(p: ArtProps): String {
            fun flag(bit: Int) = p.on(0x00FF, bit) == true
            val style = StringBuilder()
            p.text(0x00C5)?.let { style.append("font-family:\"$it\";") }
            p.fixed(0x00C3)?.takeIf { it > 0f }?.let { style.append("font-size:${number(it.toDouble())}pt;") }
            if (flag(0x20)) style.append("font-weight:bold;")
            if (flag(0x10)) style.append("font-style:italic;")
            if (flag(0x2)) style.append("font-variant:small-caps;")
            listOfNotNull("underline".takeIf { flag(0x8) }, "line-through".takeIf { flag(0x1) }).takeIf { it.isNotEmpty() }?.let { style.append("text-decoration:${it.joinToString(" ")};") }
            when (p[0x00C2]) { 0, 4, 5 -> "stretch-justify"; 2 -> "left"; 3 -> "right"; else -> null }?.let { style.append("v-text-align:$it;") }
            p[0x00C4]?.takeIf { it != 65536 }?.let { style.append("v-text-spacing:${it}f;") }
            val lines = p.text(0x00C0).orEmpty().trimEnd().replace("\r\n", "\n").replace('\r', '\n').replace('\u000B', '\n')
            return "<v:textpath on=\"t\" style=\"${xmlEscape(style.toString(), attribute = true)}\" string=\"${xmlEscape(lines, attribute = true)}\"/>"
        }

        private fun textBox(p: ArtProps): String {
            // The number of the story, and which of the boxes that share it this one is. All of its text stands in the first.
            val id = p[0x0080] ?: return ""
            val n = (id ushr 16) - 1
            if (id and 0xFFFF != 0 || n !in 0 until boxes.list.count) return ""
            val from = boxes.from + boxes.list.cp(n)
            // Behind each story stands one more end of a paragraph.
            val to = minOf(boxes.from + boxes.list.cp(n + 1) - 1, boxes.to)
            if (from < boxes.from || from > to) return ""
            val style = StringBuilder()
            when (p[0x0088] ?: 0) { 1, 3, 5 -> style.append("layout-flow:vertical;"); 2 -> style.append("layout-flow:vertical;mso-layout-flow-alt:bottom-to-top;"); 4 -> style.append("layout-flow:horizontal-ideographic;") }
            if (p.on(0x00BF, 0x2) == true) style.append("mso-fit-shape-to-text:t;")
            val room = (0x0081..0x0084).map { p[it] }
            val inset = if (room.all { it == null }) null else room.dropLastWhile { it == null }.joinToString(",") { v -> v?.let { "${number(it / 12700.0)}pt" } ?: "" }
            val x = StringBuilder("<v:textbox${attribute("style", style.trimEnd(';').toString().ifEmpty { null })}${attribute("inset", inset)}><w:txbxContent>")
            words(from, to, part, x)
            return x.append("</w:txbxContent></v:textbox>").toString()
        }
    }

    private companion object {
        const val SHAPE = 0xF004
        const val GROUP = 0xF003
        const val GROUP_FLAGS = 0x03BF
        const val WHITE = 0xFFFFFF
        const val SIZE = 21600.0
        val ACROSS = listOf(null, "left", "center", "right", "inside", "outside")
        val DOWN = listOf(null, "top", "center", "bottom", "inside", "outside")
        val ACROSS_FROM = listOf("margin", "page", "text", "char")
        val DOWN_FROM = listOf("margin", "page", "text", "line")
        val ACROSS_SHARES = listOf("margin", "page", "left-margin-area", "right-margin-area", "inner-margin-area", "outer-margin-area")
        val DOWN_SHARES = listOf("margin", "page", "top-margin-area", "bottom-margin-area", "inner-margin-area", "outer-margin-area")
        val ANCHORS = listOf(null, "middle", "bottom", "top-center", "middle-center", "bottom-center", "top-baseline", "bottom-baseline", "top-center-baseline", "bottom-center-baseline")
        val DASHES = listOf("solid", "shortdash", "shortdot", "shortdashdot", "shortdashdotdot", "dot", "dash", "longdash", "dashdot", "longdashdot", "longdashdotdot")
        val TIPS = listOf(null, "block", "classic", "diamond", "oval", "open")

        fun hex(color: Long) = "#%06x".format(color and 0xFFFFFF)

        fun attribute(name: String, value: String?): String = if (value == null) "" else " $name=\"${xmlEscape(value, attribute = true)}\""

        /** A number with as few digits as it needs. */
        fun number(v: Double): String = if (abs(v - v.roundToInt()) < 0.005) "${v.roundToInt()}" else String.format(Locale.ROOT, "%.2f", v).trimEnd('0')
    }
}
