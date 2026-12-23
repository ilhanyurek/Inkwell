package com.office.core.drawing

import com.office.core.xml.XmlElement
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** How a part of a shape is filled: with the colour of the shape, with a lighter or a darker one, or not at all. */
enum class Shade { NONE, NORMAL, LIGHT_LESS, LIGHT, DARK_LESS, DARK }

/** Lines and curves. [ops] has a letter for every step: M and L take one point of [points], C takes three and Z none. */
class OutlinePath(val ops: String, val points: FloatArray, val shade: Shade, val stroked: Boolean)

/** A shape at a certain size: what is drawn, and where in it the text goes. All places are measured from its top left corner. */
class Outline(val paths: List<OutlinePath>, val left: Float, val top: Float, val right: Float, val bottom: Float)

/** The form of a shape: one of those that every office program knows, by its [name] with its adjustments, or one the file describes itself. */
class Geometry private constructor(val name: String?, val adjust: Map<String, Double>, private val form: Form) {

    /** The forms of a line have no inside. */
    val isLine: Boolean get() = name != null && (name == "line" || name == "lineInv" || "Connector" in name && name != "flowChartConnector" && name != "flowChartOffpageConnector")

    val isRectangle: Boolean get() = name == "rect"

    /** The shape as it is when it is [width] wide and [height] high. */
    fun outline(width: Double, height: Double): Outline {
        val sums = Sums(width, height)
        val single = form.adjust.singleOrNull()?.first
        for ((n, v) in form.adjust) sums.values[n] = v
        for ((n, v) in adjust) sums.values[if (n !in sums.values && single != null && adjust.size == 1) single else n] = v
        for ((n, formula) in form.guides) sums.values[n] = sums.formula(formula)
        val (l, t, r, b) = form.text.map { sums.value(it).toFloat() }
        return Outline(form.paths.map { it.drawn(sums, width, height) }, min(l, r), min(t, b), max(l, r), max(t, b))
    }

    private class Form(
        val adjust: List<Pair<String, Double>>, val guides: List<Pair<String, List<String>>>, val text: List<String>, val paths: List<Path>,
    )

    private class Path(val width: Double?, val height: Double?, val shade: Shade, val stroked: Boolean, val steps: List<String>) {
        fun drawn(sums: Sums, shapeWidth: Double, shapeHeight: Double): OutlinePath {
            val sx = if (width != null && width > 0) shapeWidth / width else 1.0
            val sy = if (height != null && height > 0) shapeHeight / height else 1.0
            val ops = StringBuilder()
            val points = ArrayList<Float>(steps.size)
            var x = 0.0
            var y = 0.0
            var startX = 0.0
            var startY = 0.0
            fun to(px: Double, py: Double) {
                points += (px * sx).toFloat()
                points += (py * sy).toFloat()
                x = px
                y = py
            }
            var i = 0
            fun next() = sums.value(steps[i++])
            while (i < steps.size) when (steps[i++]) {
                "M" -> { to(next(), next()); startX = x; startY = y; ops.append('M') }
                "L" -> { to(next(), next()); ops.append('L') }
                "C" -> { repeat(3) { to(next(), next()) }; ops.append('C') }
                "Q" -> {
                    val x0 = x
                    val y0 = y
                    val cx = next()
                    val cy = next()
                    val ex = next()
                    val ey = next()
                    to(x0 + (cx - x0) * 2 / 3, y0 + (cy - y0) * 2 / 3)
                    to(ex + (cx - ex) * 2 / 3, ey + (cy - ey) * 2 / 3)
                    to(ex, ey)
                    ops.append('C')
                }
                "A" -> {
                    val w = next()
                    val h = next()
                    val from = next() / DEGREE * PI / 180
                    val sweep = next() / DEGREE * PI / 180
                    // The angles are those one sees, not those of the circle the ellipse was made from.
                    val a = onEllipse(from, w, h)
                    val z = onEllipse(from + sweep, w, h)
                    val mx = x - w * cos(a)
                    val my = y - h * sin(a)
                    val parts = ceil(abs(z - a) / (PI / 2) - 1e-6).toInt().coerceIn(0, 16)
                    val step = if (parts == 0) 0.0 else (z - a) / parts
                    val k = 4.0 / 3 * tan(step / 4)
                    for (p in 0 until parts) {
                        val a0 = a + p * step
                        val a1 = a0 + step
                        to(mx + w * (cos(a0) - k * sin(a0)), my + h * (sin(a0) + k * cos(a0)))
                        to(mx + w * (cos(a1) + k * sin(a1)), my + h * (sin(a1) - k * cos(a1)))
                        to(mx + w * cos(a1), my + h * sin(a1))
                        ops.append('C')
                    }
                }
                "Z" -> { ops.append('Z'); x = startX; y = startY }
            }
            return OutlinePath(ops.toString(), points.toFloatArray(), shade, stroked)
        }

        private fun onEllipse(angle: Double, w: Double, h: Double): Double {
            if (w == h) return angle
            val a = atan2(abs(w) * sin(angle), abs(h) * cos(angle))
            return a + 2 * PI * round((angle - a) / (2 * PI))
        }
    }

    /** Works out the formulas of a shape. */
    private class Sums(private val w: Double, private val h: Double) {
        val values = HashMap<String, Double>()
        private val short = min(w, h)

        fun value(name: String): Double = values[name] ?: name.toDoubleOrNull() ?: constant(name).also { values[name] = it }

        private fun constant(n: String): Double = when (n) {
            "w", "r" -> w
            "h", "b" -> h
            "l", "t" -> 0.0
            "hc" -> w / 2
            "vc" -> h / 2
            "ss" -> short
            "ls" -> max(w, h)
            "cd2" -> 180 * DEGREE
            "cd4" -> 90 * DEGREE
            "cd8" -> 45 * DEGREE
            "3cd4" -> 270 * DEGREE
            "3cd8" -> 135 * DEGREE
            "5cd8" -> 225 * DEGREE
            "7cd8" -> 315 * DEGREE
            else -> {
                val by = n.substringAfterLast('d', "").toDoubleOrNull()?.takeIf { it != 0.0 }
                when {
                    by == null -> 0.0
                    n.startsWith("ssd") -> short / by
                    n.startsWith("wd") -> w / by
                    n.startsWith("hd") -> h / by
                    else -> 0.0
                }
            }
        }

        fun formula(f: List<String>): Double {
            fun v(i: Int) = f.getOrNull(i)?.let(::value) ?: 0.0
            fun angle(i: Int) = v(i) / DEGREE * PI / 180
            val result = when (f.firstOrNull()) {
                "val" -> v(1)
                "*/" -> if (v(3) == 0.0) 0.0 else v(1) * v(2) / v(3)
                "+-" -> v(1) + v(2) - v(3)
                "+/" -> if (v(3) == 0.0) 0.0 else (v(1) + v(2)) / v(3)
                "?:" -> if (v(1) > 0) v(2) else v(3)
                "abs" -> abs(v(1))
                "at2" -> atan2(v(2), v(1)) * 180 / PI * DEGREE
                "cat2" -> v(1) * cos(atan2(v(3), v(2)))
                "sat2" -> v(1) * sin(atan2(v(3), v(2)))
                "cos" -> v(1) * cos(angle(2))
                "sin" -> v(1) * sin(angle(2))
                "tan" -> v(1) * tan(angle(2))
                "max" -> max(v(1), v(2))
                "min" -> min(v(1), v(2))
                "mod" -> sqrt(v(1) * v(1) + v(2) * v(2) + v(3) * v(3))
                "pin" -> if (v(2) < v(1)) v(1) else if (v(2) > v(3)) v(3) else v(2)
                "sqrt" -> sqrt(max(0.0, v(1)))
                else -> 0.0
            }
            return if (result.isFinite()) result else 0.0
        }
    }

    companion object {
        /** Angles are in 60000ths of a degree. */
        private const val DEGREE = 60000.0

        private val presets: Map<String, String> by lazy {
            val text = Geometry::class.java.getResourceAsStream("/shapes/presets.txt")?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            text.lineSequence().filter { it.isNotEmpty() && it[0] != '#' }.associateBy { it.substringBefore('|') }
        }
        private val forms = HashMap<String, Form>()

        val names: Set<String> get() = presets.keys

        val RECT: Geometry by lazy { preset("rect") }

        /** The preset shape [name]; one that nobody knows is a rectangle. */
        fun preset(name: String, adjust: Map<String, Double> = emptyMap()): Geometry {
            val known = if (name in presets) name else "rect"
            val form = synchronized(forms) { forms.getOrPut(known) { presets[known]?.let(::parse) ?: PLAIN } }
            return Geometry(known, if (known == name) adjust else emptyMap(), form)
        }

        /** The same with the adjustments in the order that the shape has them in. */
        fun preset(name: String, adjust: List<Double>): Geometry = preset(name).let { g -> Geometry(g.name, if (g.name == name) g.form.adjust.map { it.first }.zip(adjust).toMap() else emptyMap(), g.form) }

        private val PLAIN = Form(emptyList(), emptyList(), listOf("l", "t", "r", "b"), listOf(Path(null, null, Shade.NORMAL, true, "M l t L r t L r b L l b Z".split(' '))))

        private fun parse(line: String): Form {
            val (_, adjust, guides, text, paths) = line.split('|')
            fun pairs(s: String) = s.split(';').filter { it.isNotEmpty() }.map { it.substringBefore('=') to it.substringAfter('=') }
            return Form(
                pairs(adjust).map { (n, v) -> n to (v.toDoubleOrNull() ?: 0.0) },
                pairs(guides).map { (n, v) -> n to v.split(' ') },
                text.split(' '),
                paths.split(';').map { p ->
                    val head = p.substringBefore(':').split(',')
                    Path(
                        head.firstNotNullOfOrNull { h -> h.takeIf { it.startsWith("w") }?.drop(1)?.toDoubleOrNull() },
                        head.firstNotNullOfOrNull { h -> h.takeIf { it.startsWith("h") }?.drop(1)?.toDoubleOrNull() },
                        head.firstNotNullOfOrNull { SHADES[it] } ?: Shade.NORMAL,
                        "bare" !in head,
                        p.substringAfter(':').split(' '),
                    )
                },
            )
        }

        private val SHADES = mapOf("none" to Shade.NONE, "lighten" to Shade.LIGHT, "lightenLess" to Shade.LIGHT_LESS, "darken" to Shade.DARK, "darkenLess" to Shade.DARK_LESS)

        /** The form that the properties of a shape ask for, or null when they do not say. */
        fun read(properties: XmlElement?): Geometry? {
            properties?.child("prstGeom")?.let { g -> return preset(g.attr("prst") ?: "rect", values(g.child("avLst")).toMap()) }
            return properties?.child("custGeom")?.let(::own)
        }

        internal fun values(list: XmlElement?): List<Pair<String, Double>> = list?.children("gd").orEmpty().mapNotNull { gd ->
            val n = gd.attr("name") ?: return@mapNotNull null
            n to (gd.attr("fmla")?.trim()?.removePrefix("val")?.trim()?.toDoubleOrNull() ?: return@mapNotNull null)
        }

        private fun own(g: XmlElement): Geometry {
            val guides = (g.child("avLst")?.children("gd").orEmpty() + g.child("gdLst")?.children("gd").orEmpty()).mapNotNull { gd ->
                gd.attr("name")?.let { n -> n to gd.attr("fmla").orEmpty().trim().split(SPACES) }
            }
            val rect = g.child("rect")
            val paths = g.child("pathLst")?.children("path").orEmpty().map { p ->
                val steps = ArrayList<String>()
                for (s in p.elements) {
                    steps += STEPS[s.localName] ?: continue
                    if (s.localName == "arcTo") for (a in ARC) steps += s.attr(a) ?: "0"
                    // A curve without all of its points would take those of the next one.
                    val wanted = when (s.localName) { "moveTo", "lnTo" -> 1; "quadBezTo" -> 2; "cubicBezTo" -> 3; else -> 0 }
                    val points = s.children("pt")
                    for (i in 0 until wanted) (points.getOrNull(i) ?: points.lastOrNull()).let { steps += it?.attr("x") ?: "0"; steps += it?.attr("y") ?: "0" }
                }
                Path(
                    p.attr("w")?.toDoubleOrNull(), p.attr("h")?.toDoubleOrNull(),
                    SHADES[p.attr("fill")] ?: Shade.NORMAL, p.attr("stroke").let { it != "0" && it != "false" }, steps,
                )
            }
            return Geometry(null, emptyMap(), Form(emptyList(), guides, listOf("l", "t", "r", "b").map { rect?.attr(it) ?: it }, paths))
        }

        /** A shape of the given [paths], whose places are shares of its width and height; [text] is the room for its text, from the left edge on clockwise. */
        fun of(paths: List<OutlinePath>, text: List<Double> = listOf(0.0, 0.0, 1.0, 1.0)): Geometry = Geometry(
            null, emptyMap(),
            Form(
                emptyList(), listOf("w", "h", "w", "h").mapIndexed { i, side -> "text$i" to listOf("*/", side, text[i].toBigDecimal().toPlainString(), "1") }, List(4) { "text$it" },
                paths.map { p ->
                    val steps = ArrayList<String>()
                    var at = 0
                    for (op in p.ops) {
                        steps += op.toString()
                        repeat(when (op) { 'M', 'L' -> 2; 'C' -> 6; else -> 0 }) { steps += p.points[at++].toString() }
                    }
                    Path(1.0, 1.0, p.shade, p.stroked, steps)
                },
            ),
        )

        private val SPACES = Regex("\\s+")
        private val STEPS = mapOf("moveTo" to "M", "lnTo" to "L", "quadBezTo" to "Q", "cubicBezTo" to "C", "arcTo" to "A", "close" to "Z")
        private val ARC = listOf("wR", "hR", "stAng", "swAng")
    }

    /** The paths as the file format wants them, for shapes without a [name]; places are in 100000ths of the size. */
    internal fun custom(): String {
        val all = outline(100000.0, 100000.0)
        val whole = all.left == 0f && all.top == 0f && all.right == 100000f && all.bottom == 100000f
        fun guide(name: String, side: String, at: Float) = "<a:gd name=\"$name\" fmla=\"*/ $side ${at.toInt()} 100000\"/>"
        val out = StringBuilder("<a:custGeom><a:avLst/>")
        out.append(if (whole) "<a:gdLst/>" else "<a:gdLst>${guide("textL", "w", all.left)}${guide("textT", "h", all.top)}${guide("textR", "w", all.right)}${guide("textB", "h", all.bottom)}</a:gdLst>")
        out.append("<a:ahLst/><a:cxnLst/>").append(if (whole) "<a:rect l=\"0\" t=\"0\" r=\"r\" b=\"b\"/>" else "<a:rect l=\"textL\" t=\"textT\" r=\"textR\" b=\"textB\"/>").append("<a:pathLst>")
        for (p in all.paths) {
            out.append("<a:path w=\"100000\" h=\"100000\"${SHADES.entries.firstOrNull { it.value == p.shade }?.let { " fill=\"${it.key}\"" }.orEmpty()}${if (p.stroked) "" else " stroke=\"0\""}>")
            var at = 0
            fun point() = "<a:pt x=\"${p.points[at++].toInt()}\" y=\"${p.points[at++].toInt()}\"/>"
            for (op in p.ops) when (op) {
                'M' -> out.append("<a:moveTo>${point()}</a:moveTo>")
                'L' -> out.append("<a:lnTo>${point()}</a:lnTo>")
                'C' -> out.append("<a:cubicBezTo>${point()}${point()}${point()}</a:cubicBezTo>")
                else -> out.append("<a:close/>")
            }
            out.append("</a:path>")
        }
        return out.append("</a:pathLst></a:custGeom>").toString()
    }
}
