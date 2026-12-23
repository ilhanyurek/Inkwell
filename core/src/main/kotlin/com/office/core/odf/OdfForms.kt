package com.office.core.odf

import com.office.core.drawing.Geometry
import com.office.core.drawing.OutlinePath
import com.office.core.drawing.Pencil
import com.office.core.drawing.Shade
import com.office.core.xml.XmlElement
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** The forms of the shapes in OpenDocument files. */
internal object OdfForms {

    /** Numbers of the forms that bend text, in the order the older formats have them in from 136 on. */
    private val WARPS = (
        "plain-text stop triangle-up triangle-down chevron-up chevron-down 142 143 arch-up-curve arch-down-curve circle-curve open-circle-curve arch-up-pour arch-down-pour circle-pour open-circle-pour " +
            "curve-up curve-down fade-up-and-right fade-up-and-left wave 157 158 159 inflate 161 162 163 164 165 166 167 fade-right fade-left fade-up fade-down slant-up slant-down 174 175"
        ).split(' ')

    /** Which of the parts of a form are lighter or darker, in tenths: the number of parts, then four bits for each. */
    private val SHADES = mapOf(
        "can" to 0x20400000L, "cube" to 0x302E0000L, "quad-bevel" to 0x502AD400L, "paper" to 0x20D00000L, "smiley" to 0x20D00000L, "vertical-scroll" to 0x30EE0000L, "horizontal-scroll" to 0x30EE0000L,
        "mso-spt53" to 0x30EE0000L, "mso-spt54" to 0x30EE0000L, "mso-spt107" to 0x30EE0000L, "mso-spt108" to 0x30EE0000L,
        "mso-spt102" to 0x20D00000L, "mso-spt103" to 0x20D00000L, "mso-spt104" to 0x20D00000L, "mso-spt105" to 0x20D00000L,
        "mso-spt189" to 0x502AD400L, "mso-spt190" to 0x702AD4ADL, "mso-spt192" to 0x702AD4A5L, "mso-spt198" to 0x702AD4DAL,
    ) + listOf(191, 193, 194, 195, 196, 197, 199, 200).map { "mso-spt$it" to 0x602AD4A0L }

    /** The number that a kind of bent text has in the older formats, or null when this is none. */
    fun warp(type: String?): Int? {
        val name = type?.removePrefix("fontwork-")?.removePrefix("mso-spt") ?: return null
        return WARPS.indexOf(name).takeIf { it >= 0 }?.let { it + 136 }
    }

    /** The form of a custom shape that is [w] wide and [h] high, in hundredths of a millimetre. */
    fun custom(g: XmlElement, w: Double, h: Double, filled: Boolean, stroked: Boolean): Geometry {
        val type = g.attr("draw:type").orEmpty()
        val left = g.attr("draw:mirror-horizontal") == "true"
        val up = g.attr("draw:mirror-vertical") == "true"
        val handles = g.attr("draw:modifiers")?.trim()?.split(SPACES)?.map { it.toDoubleOrNull() ?: 0.0 }.orEmpty()
        val known = when {
            type == "rectangle" || type == "mso-spt202" -> Geometry.RECT
            type == "ellipse" -> Geometry.preset("ellipse")
            type.startsWith("ooxml-") && type.drop(6) in Geometry.names -> Geometry.preset(type.drop(6), handles)
            else -> null
        }
        if (known != null) return if (left || up) mirrored(known, w, h, left, up) else known
        return runCatching { Enhanced(g, w, h, handles, filled, stroked, SHADES[type] ?: type.takeIf { it.startsWith("col-") }?.drop(4)?.toLongOrNull(16) ?: 0L).geometry(left, up) }.getOrNull() ?: Geometry.RECT
    }

    private fun mirrored(g: Geometry, w: Double, h: Double, left: Boolean, up: Boolean): Geometry {
        if (w <= 0 || h <= 0) return g
        val o = g.outline(w, h)
        return mirrored(o.paths.map { p -> OutlinePath(p.ops, FloatArray(p.points.size) { (p.points[it] / if (it % 2 == 0) w else h).toFloat() }, p.shade, p.stroked) }, listOf(o.left / w, o.top / h, o.right / w, o.bottom / h), left, up)
    }

    /** Only the form is mirrored; the room for the text moves with it, but not the text. */
    private fun mirrored(paths: List<OutlinePath>, text: List<Double>, left: Boolean, up: Boolean): Geometry {
        if (!left && !up) return Geometry.of(paths, text)
        val (l, t, r, b) = text
        return Geometry.of(
            paths.map { p -> OutlinePath(p.ops, FloatArray(p.points.size) { val v = p.points[it]; if (if (it % 2 == 0) left else up) 1 - v else v }, p.shade, p.stroked) },
            listOf(if (left) 1 - r else l, if (up) 1 - b else t, if (left) 1 - l else r, if (up) 1 - t else b),
        )
    }

    private val SPACES = Regex("[\\s,]+")
    private val TOKENS = Regex("""\?[\w.-]+|\$\d+|[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?|[a-z]{2,}|[A-Za-z]""")

    /** A path that is drawn with numbers worked out from formulas. */
    private class Enhanced(g: XmlElement, private val w: Double, private val h: Double, private val handles: List<Double>, private val filled: Boolean, private val stroked: Boolean, private val shades: Long) {
        private val box = g.attr("svg:viewBox")?.trim()?.split(SPACES)?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 4 } ?: listOf(0.0, 0.0, 21600.0, 21600.0)
        private val formulas = g.children("equation").associate { it.attr("draw:name").orEmpty() to it.attr("draw:formula").orEmpty() }
        private val known = HashMap<String, Double>()
        private val tokens = TOKENS.findAll(g.attr("drawooo:enhanced-path") ?: g.attr("draw:enhanced-path").orEmpty()).map { it.value }.toList()
        private val areas = TOKENS.findAll(g.attr("draw:text-areas").orEmpty()).map { it.value }.toList()
        private val parts = g.attr("drawooo:sub-view-size")?.trim()?.split(SPACES)?.mapNotNull { it.toDoubleOrNull() }.orEmpty().chunked(2)
        private val stretchX = g.attr("draw:path-stretchpoint-x")?.toDoubleOrNull()
        private val stretchY = g.attr("draw:path-stretchpoint-y")?.toDoubleOrNull()
        private var scaleX = 1.0
        private var scaleY = 1.0
        private var moreX = 0.0
        private var moreY = 0.0

        /** Sets how many hundredths of a millimetre one step of the numbers in part [n] of the path is. */
        private fun scale(n: Int) {
            val own = parts.getOrNull(n)?.takeIf { it.size == 2 && it[0] > 0 && it[1] > 0 }
            val wide = own?.get(0) ?: box[2]
            val high = own?.get(1) ?: box[3]
            scaleX = if (wide > 0) w / wide else 1.0
            scaleY = if (high > 0) h / high else 1.0
            moreX = 0.0
            moreY = 0.0
            // Round corners stay round: the room that one side is longer than the other goes in at a single place.
            if (stretchX != null && h > 0 && w > h) { val k = w / h; scaleX /= k; moreX = wide * (k - 1) }
            if (stretchY != null && w > 0 && h > w) { val k = h / w; scaleY /= k; moreY = high * (k - 1) }
        }

        private fun across(x: Double): Double = (x - box[0]).let { v -> if (w == 0.0) 0.0 else (if (moreX > 0 && v > (stretchX ?: 0.0)) v + moreX else v) * scaleX / w }
        private fun down(y: Double): Double = (y - box[1]).let { v -> if (h == 0.0) 0.0 else (if (moreY > 0 && v > (stretchY ?: 0.0)) v + moreY else v) * scaleY / h }

        fun geometry(left: Boolean, up: Boolean): Geometry {
            val out = ArrayList<OutlinePath>()
            scale(0)
            var pen = pencil()
            var number = 0
            var shade = Shade.NORMAL
            var lines = true
            var i = 0
            fun done() {
                val count = shades ushr 28 and 0xF
                val tenths = if (count == 0L) 0 else (shades shl ((1 + minOf(number.toLong(), count - 1)) * 4).toInt() and 0xFFFFFFFF).toInt() shr 28
                pen.take(if (shade != Shade.NORMAL || tenths == 0) shade else if (tenths > 2) Shade.LIGHT else if (tenths > 0) Shade.LIGHT_LESS else if (tenths < -3) Shade.DARK else Shade.DARK_LESS, lines)?.let(out::add)
                number++
                scale(number)
                pen = pencil()
                shade = Shade.NORMAL
                lines = true
            }
            while (i < tokens.size) {
                val op = tokens[i++]
                val from = i
                while (i < tokens.size && !(tokens[i].length == 1 && tokens[i][0].isLetter())) i++
                val v = DoubleArray(i - from) { value(tokens[from + it]) }
                fun each(n: Int, act: (Int) -> Unit) { var k = 0; while (k + n <= v.size) { act(k); k += n } }
                when (op) {
                    "M" -> each(2) { k -> if (k == 0) pen.move(v[k], v[k + 1]) else pen.line(v[k], v[k + 1]) }
                    "L" -> each(2) { k -> pen.line(v[k], v[k + 1]) }
                    "C" -> each(6) { k -> pen.curve(v[k], v[k + 1], v[k + 2], v[k + 3], v[k + 4], v[k + 5]) }
                    "Q" -> each(4) { k -> pen.bend(v[k], v[k + 1], v[k + 2], v[k + 3]) }
                    "X", "Y" -> each(2) { k -> pen.quarter(v[k], v[k + 1], horizontal = (op == "X") == (k / 2 % 2 == 0)) }
                    "T", "U" -> each(6) { k -> pen.arc(v[k], v[k + 1], v[k + 2], v[k + 3], v[k + 4] * PI / 180, onwards(v[k + 5] - v[k + 4]) * PI / 180, join = op == "T") }
                    "A", "B", "W", "V" -> each(8) { k -> pen.arcBetween(v[k], v[k + 1], v[k + 2], v[k + 3], v[k + 4], v[k + 5], v[k + 6], v[k + 7], clockwise = op == "W" || op == "V", join = op == "A" || op == "W") }
                    "G" -> each(4) { k -> turn(pen, v[k], v[k + 1], v[k + 2] * PI / 180, v[k + 3] * PI / 180) }
                    "Z" -> pen.close()
                    "N" -> done()
                    "F" -> shade = Shade.NONE
                    "S" -> lines = false
                    "H" -> shade = Shade.DARK
                    "I" -> shade = Shade.DARK_LESS
                    "J" -> shade = Shade.LIGHT
                    "K" -> shade = Shade.LIGHT_LESS
                }
            }
            if (!pen.empty) done()
            scale(0)
            val text = if (areas.size < 4) listOf(0.0, 0.0, 1.0, 1.0) else listOf(across(value(areas[0])), down(value(areas[1])), across(value(areas[2])), down(value(areas[3])))
            return mirrored(out, if (text.all { it.isFinite() }) text else listOf(0.0, 0.0, 1.0, 1.0), left, up)
        }

        private fun pencil() = Pencil(::across, ::down)

        /** Goes on along an ellipse; the angles are the ones that one sees on it. */
        private fun turn(pen: Pencil, rx: Double, ry: Double, from: Double, sweep: Double) {
            fun on(a: Double) = if (rx == ry) a else atan2(abs(rx) * sin(a), abs(ry) * cos(a)).let { it + 2 * PI * round((a - it) / (2 * PI)) }
            val a = on(from)
            pen.arc(pen.x - rx * cos(a), pen.y - ry * sin(a), rx, ry, a, on(from + sweep) - a, join = true)
        }

        private fun value(token: String): Double = when (token[0]) {
            '?' -> known.getOrPut(token) {
                // A formula that needs itself would never end.
                known[token] = 0.0
                formulas[token.drop(1)]?.let { Sum(it, ::value).result() } ?: 0.0
            }
            '$' -> token.drop(1).toIntOrNull()?.let(handles::getOrNull) ?: 0.0
            else -> token.toDoubleOrNull() ?: when (token) {
                "left" -> box[0]
                "top" -> box[1]
                "right" -> box[0] + box[2]
                "bottom" -> box[1] + box[3]
                "width" -> box[2]
                "height" -> box[3]
                "logwidth" -> w
                "logheight" -> h
                "xstretch" -> stretchX ?: 0.0
                "ystretch" -> stretchY ?: 0.0
                "hasstroke" -> if (stroked) 1.0 else 0.0
                "hasfill" -> if (filled) 1.0 else 0.0
                "pi" -> PI
                else -> 0.0
            }
        }.let { if (it.isFinite()) it else 0.0 }
    }

    /** Works out a formula like "if(?f3 -1, $0 *2, sin(pi/4))". */
    private class Sum(private val s: String, private val value: (String) -> Double) {
        private var i = 0

        fun result(): Double = sum()

        private fun skip() { while (i < s.length && s[i].isWhitespace()) i++ }
        private fun next(c: Char): Boolean { skip(); return if (i < s.length && s[i] == c) { i++; true } else false }

        private fun sum(): Double {
            var a = product()
            while (true) a = if (next('+')) a + product() else if (next('-')) a - product() else return a
        }

        private fun product(): Double {
            var a = single()
            while (true) a = if (next('*')) a * single() else if (next('/')) single().let { if (it == 0.0) 0.0 else a / it } else return a
        }

        private fun single(): Double {
            if (next('-')) return -single()
            if (next('+')) return single()
            if (next('(')) return sum().also { next(')') }
            skip()
            val token = NAME.matchAt(s, i)?.value ?: TOKENS.matchAt(s, i)?.value ?: return 0.0.also { i = s.length }
            i += token.length
            if (!token[0].isLetter() || !next('(')) return value(token)
            val v = ArrayList<Double>()
            if (!next(')')) { do v += sum() while (next(',')); next(')') }
            fun a(n: Int) = v.getOrElse(n) { 0.0 }
            return when (token) {
                "abs" -> abs(a(0))
                "sqrt" -> sqrt(max(0.0, a(0)))
                "sin" -> sin(a(0))
                "cos" -> cos(a(0))
                "tan" -> tan(a(0))
                "atan" -> atan(a(0))
                "atan2" -> atan2(a(0), a(1))
                "min" -> min(a(0), a(1))
                "max" -> max(a(0), a(1))
                "if" -> if (a(0) > 0) a(1) else a(2)
                else -> 0.0
            }
        }
    }

    private val NAME = Regex("[A-Za-z]\\w*")

    /** Places like "0,0 100,200", as shares of the box they are measured in. */
    fun points(el: XmlElement, closed: Boolean): Geometry? {
        val p = el.attr("draw:points")?.trim()?.split(SPACES)?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size >= 4 } ?: return null
        val pen = boxed(el) ?: return null
        pen.move(p[0], p[1])
        for (k in 2 until p.size - 1 step 2) pen.line(p[k], p[k + 1])
        if (closed) pen.close()
        return pen.take(closed, true)?.let { Geometry.of(listOf(it)) }
    }

    fun path(el: XmlElement): Geometry? {
        val pen = boxed(el) ?: return null
        val closed = follow(el.attr("svg:d") ?: return null, pen)
        return pen.take(closed, true)?.let { Geometry.of(listOf(it)) }
    }

    private fun boxed(el: XmlElement): Pencil? {
        val b = el.attr("svg:viewBox")?.trim()?.split(SPACES)?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 4 } ?: return null
        return Pencil({ if (b[2] <= 0) 0.0 else (it - b[0]) / b[2] }, { if (b[3] <= 0) 0.0 else (it - b[1]) / b[3] })
    }

    /** Draws a path the way SVG writes it; true when it is closed somewhere. */
    fun follow(d: String, pen: Pencil): Boolean {
        val tokens = STEPS.findAll(d).map { it.value }.toList()
        var i = 0
        var closed = false
        var op = 'M'
        var pullX = 0.0
        var pullY = 0.0
        var last = ' '
        fun number() = tokens.getOrNull(i)?.toDoubleOrNull()?.also { i++ } ?: 0.0.also { i++ }
        while (i < tokens.size) {
            if (tokens[i][0].isLetter()) op = tokens[i++][0] else if (op == 'Z' || op == 'z') { i++; continue }
            val rel = op.isLowerCase()
            fun x() = number() + if (rel) pen.x else 0.0
            fun y() = number() + if (rel) pen.y else 0.0
            when (op.uppercaseChar()) {
                'M' -> { pen.move(x(), y()); op = if (rel) 'l' else 'L' }
                'L' -> pen.line(x(), y())
                'H' -> pen.line(x(), pen.y)
                'V' -> pen.line(pen.x, y())
                'C' -> { val (ax, ay) = x() to y(); val (bx, by) = x() to y(); val (ex, ey) = x() to y(); pen.curve(ax, ay, bx, by, ex, ey); pullX = bx; pullY = by }
                'S' -> {
                    val (ax, ay) = if (last in "CS") 2 * pen.x - pullX to 2 * pen.y - pullY else pen.x to pen.y
                    val (bx, by) = x() to y(); val (ex, ey) = x() to y()
                    pen.curve(ax, ay, bx, by, ex, ey); pullX = bx; pullY = by
                }
                'Q' -> { val (ax, ay) = x() to y(); val (ex, ey) = x() to y(); pen.bend(ax, ay, ex, ey); pullX = ax; pullY = ay }
                'T' -> { val (ax, ay) = if (last in "QT") 2 * pen.x - pullX to 2 * pen.y - pullY else pen.x to pen.y; val (ex, ey) = x() to y(); pen.bend(ax, ay, ex, ey); pullX = ax; pullY = ay }
                'A' -> { val rx = number(); val ry = number(); val turn = number(); val large = number() != 0.0; val sweep = number() != 0.0; ellipse(pen, rx, ry, turn * PI / 180, large, sweep, x(), y()) }
                'Z' -> { pen.close(); closed = true }
                else -> i++
            }
            last = op.uppercaseChar()
        }
        return closed
    }

    private val STEPS = Regex("""[A-Za-z]|[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?""")

    /** An arc of SVG: a part of a turned ellipse that goes through where the pen is and through ([ex], [ey]). */
    private fun ellipse(pen: Pencil, rx0: Double, ry0: Double, turn: Double, large: Boolean, sweep: Boolean, ex: Double, ey: Double) {
        val (sx, sy) = pen.x to pen.y
        if (rx0 == 0.0 || ry0 == 0.0 || sx == ex && sy == ey) return pen.line(ex, ey)
        val (c, s) = cos(turn) to sin(turn)
        val dx = (sx - ex) / 2
        val dy = (sy - ey) / 2
        val x1 = c * dx + s * dy
        val y1 = -s * dx + c * dy
        val grow = sqrt(max(1.0, x1 * x1 / (rx0 * rx0) + y1 * y1 / (ry0 * ry0)))
        val rx = abs(rx0) * grow
        val ry = abs(ry0) * grow
        val k = sqrt(max(0.0, (rx * rx * ry * ry - rx * rx * y1 * y1 - ry * ry * x1 * x1) / (rx * rx * y1 * y1 + ry * ry * x1 * x1))) * if (large == sweep) -1 else 1
        val mx = k * rx * y1 / ry
        val my = -k * ry * x1 / rx
        val from = atan2((y1 - my) / ry, (x1 - mx) / rx)
        var way = atan2((-y1 - my) / ry, (-x1 - mx) / rx) - from
        if (sweep && way < 0) way += 2 * PI else if (!sweep && way > 0) way -= 2 * PI
        val parts = kotlin.math.ceil(abs(way) / (PI / 2) - 1e-6).toInt().coerceIn(1, 4)
        val step = way / parts
        val t = 4.0 / 3 * tan(step / 4)
        fun place(px: Double, py: Double) = (c * px - s * py + c * mx - s * my + (sx + ex) / 2) to (s * px + c * py + s * mx + c * my + (sy + ey) / 2)
        for (i in 0 until parts) {
            val a = from + i * step
            val z = a + step
            val (ax, ay) = place(rx * (cos(a) - t * sin(a)), ry * (sin(a) + t * cos(a)))
            val (bx, by) = place(rx * (cos(z) + t * sin(z)), ry * (sin(z) - t * cos(z)))
            val (zx, zy) = place(rx * cos(z), ry * sin(z))
            pen.curve(ax, ay, bx, by, zx, zy)
        }
    }

    /** Arcs always run with the clock, so that one of less than nothing goes the long way round. */
    private fun onwards(way: Double) = if (abs(way) >= 360) 360.0 else way.mod(360.0)

    /** An ellipse or the part of it that [kind] says, between two angles that are counted against the clock. */
    fun ellipse(kind: String?, start: Double, end: Double): Geometry {
        if (kind == null || kind == "full") return Geometry.preset("ellipse")
        val from = -start * PI / 180
        val way = -(end - start).mod(360.0).let { if (it == 0.0) 360.0 else it } * PI / 180
        fun pen() = Pencil({ it }, { it }).apply { arc(0.5, 0.5, 0.5, 0.5, from, way, join = false) }
        return Geometry.of(
            listOfNotNull(
                when (kind) {
                    "section" -> pen().apply { line(0.5, 0.5); close() }.take(filled = true, stroked = true)
                    "cut" -> pen().apply { close() }.take(filled = true, stroked = true)
                    else -> pen().take(filled = false, stroked = true)
                },
            ),
        )
    }
}
