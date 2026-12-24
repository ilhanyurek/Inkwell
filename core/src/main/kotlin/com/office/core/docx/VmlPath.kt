package com.office.core.docx

import com.office.core.drawing.Geometry
import com.office.core.drawing.OutlinePath
import com.office.core.drawing.Pencil
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The form of a VML shape that describes itself in letters and numbers. The numbers count in the units of the shape, which is
 * [wide] of them wide and [high] high; some of them stand for results of [formulas] or for the places [adjust] that a user moves.
 */
internal class VmlPath(
    private val left: Double, private val top: Double, private val wide: Double, private val high: Double,
    private val formulas: List<String>, private val adjust: List<Double>, /** The size of the shape in EMU. */ private val width: Double, private val height: Double,
) {
    private val results = arrayOfNulls<Double>(formulas.size)

    /** [text] is the room for text in it, as four places. */
    fun geometry(path: String, text: String?): Geometry? {
        val out = ArrayList<OutlinePath>()
        var pen = pencil()
        var filled = true
        var stroked = true
        fun flush() { pen.take(filled, stroked)?.let(out::add); pen = pencil(); filled = true; stroked = true }
        for ((step, v) in steps(path)) {
            fun n(i: Int) = v.getOrElse(i) { 0.0 }
            when (step) {
                "m" -> pen.move(n(0), n(1))
                "l" -> for (i in v.indices step 2) pen.line(n(i), n(i + 1))
                "c" -> for (i in 0..v.size - 5 step 6) pen.curve(n(i), n(i + 1), n(i + 2), n(i + 3), n(i + 4), n(i + 5))
                "t" -> pen.move(pen.x + n(0), pen.y + n(1))
                "r" -> for (i in v.indices step 2) pen.line(pen.x + n(i), pen.y + n(i + 1))
                "v" -> for (i in 0..v.size - 5 step 6) { val (x, y) = pen.x to pen.y; pen.curve(x + n(i), y + n(i + 1), x + n(i + 2), y + n(i + 3), x + n(i + 4), y + n(i + 5)) }
                "x" -> pen.close()
                "e" -> flush()
                "nf" -> filled = false
                "ns" -> stroked = false
                "ae", "al" -> for (i in 0..v.size - 6 step 6) pen.arc(n(i), n(i + 1), n(i + 2), n(i + 3), -n(i + 4) / 65536 * PI / 180, -n(i + 5) / 65536 * PI / 180, join = step == "ae")
                "at", "ar", "wa", "wr" -> for (i in 0..v.size - 8 step 8)
                    pen.arcBetween(n(i), n(i + 1), n(i + 2), n(i + 3), n(i + 4), n(i + 5), n(i + 6), n(i + 7), clockwise = step[0] == 'w', join = step == "at" || step == "wa")
                "qx", "qy" -> for (i in v.indices step 2) pen.quarter(n(i), n(i + 1), horizontal = (step == "qx") == (i / 2 % 2 == 0))
                "qb" -> for (i in 0..v.size - 2 step 2) {
                    val end = i + 4 > v.size
                    pen.bend(n(i), n(i + 1), if (end) n(i) else (n(i) + n(i + 2)) / 2, if (end) n(i + 1) else (n(i + 1) + n(i + 3)) / 2)
                }
            }
        }
        flush()
        if (out.isEmpty()) return null
        val room = text?.substringBefore(';')?.let(::numbers)?.takeIf { it.size == 4 && it[2] > it[0] && it[3] > it[1] }
            ?.let { (l, t, r, b) -> listOf((l - left) / wide, (t - top) / high, (r - left) / wide, (b - top) / high) }
        return if (room == null) Geometry.of(out) else Geometry.of(out, room)
    }

    private fun pencil() = Pencil({ (it - left) / wide }, { (it - top) / high })

    /** The letters of a path, each with the numbers behind it. A number that is left out is 0. */
    private fun steps(path: String): List<Pair<String, List<Double>>> {
        val out = ArrayList<Pair<String, List<Double>>>()
        var i = 0
        while (i < path.length && out.size < MOST) {
            if (!path[i].isLetter()) { i++; continue }
            val two = path.substring(i, min(i + 2, path.length)).lowercase()
            val step = if (two in LONG) two else path[i].lowercase()
            i += step.length
            val from = i
            while (i < path.length && !path[i].isLetter()) i++
            out += step to numbers(path.substring(from, i))
        }
        return out
    }

    private fun numbers(s: String): List<Double> {
        val out = ArrayList<Double>()
        var i = 0
        var open = false
        while (i < s.length) {
            val c = s[i]
            when {
                // Nothing stands in front of it.
                c == ',' -> { out += 0.0; open = true; i++ }
                c == '@' || c == '#' || c == '-' || c == '.' || c.isDigit() -> {
                    val from = i++
                    while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                    out += number(s.substring(from, i))
                    // The comma behind it belongs to it.
                    while (i < s.length && s[i].isWhitespace()) i++
                    open = i < s.length && s[i] == ','
                    if (open) i++
                }
                else -> i++
            }
        }
        if (open) out += 0.0
        return out
    }

    private fun number(s: String): Double = when {
        s.startsWith("@") -> result(s.drop(1).toIntOrNull() ?: -1)
        s.startsWith("#") -> adjust.getOrElse(s.drop(1).toIntOrNull() ?: -1) { 0.0 }
        else -> s.toDoubleOrNull() ?: when (s) {
            "width" -> wide
            "height" -> high
            "xcenter" -> left + wide / 2
            "ycenter" -> top + high / 2
            "hasfill", "hasstroke", "pixellinewidth", "linedrawn" -> 1.0
            "pixelwidth" -> width / 9525
            "pixelheight" -> height / 9525
            "emuwidth" -> width
            "emuheight" -> height
            "emuwidth2" -> width / 2
            "emuheight2" -> height / 2
            else -> 0.0
        }
    }

    private fun result(i: Int): Double {
        val f = formulas.getOrNull(i) ?: return 0.0
        results[i]?.let { return it }
        // One that asks for itself gets nothing.
        results[i] = 0.0
        val parts = f.trim().lowercase().split(Regex("\\s+"))
        fun p(n: Int) = parts.getOrNull(n)?.let(::number) ?: 0.0
        fun turn(v: Double) = v / 65536 * PI / 180
        val v = when (parts[0]) {
            "sum" -> p(1) + p(2) - p(3)
            "prod" -> if (p(3) == 0.0) 0.0 else p(1) * p(2) / p(3)
            "mid" -> (p(1) + p(2)) / 2
            "abs" -> abs(p(1))
            "min" -> min(p(1), p(2))
            "max" -> max(p(1), p(2))
            "if" -> if (p(1) > 0) p(2) else p(3)
            "mod" -> sqrt(p(1) * p(1) + p(2) * p(2) + p(3) * p(3))
            "atan2" -> atan2(p(2), p(1)) * 180 / PI * 65536
            "sin" -> p(1) * sin(turn(p(2)))
            "cos" -> p(1) * cos(turn(p(2)))
            "cosatan2" -> p(1) * cos(atan2(p(3), p(2)))
            "sinatan2" -> p(1) * sin(atan2(p(3), p(2)))
            "sqrt" -> sqrt(max(0.0, p(1)))
            "sumangle" -> p(1) + p(2) * 65536 - p(3) * 65536
            "ellipse" -> if (p(2) == 0.0) 0.0 else p(3) * sqrt(max(0.0, 1 - (p(1) / p(2)).let { it * it }))
            "tan" -> p(1) * tan(turn(p(2)))
            else -> p(1)
        }
        return v.also { results[i] = it }
    }

    private companion object {
        const val MOST = 100_000
        val LONG = setOf("nf", "ns", "ae", "al", "at", "ar", "wa", "wr", "qx", "qy", "qb", "ha", "hb", "hc", "hd", "he", "hf", "hg", "hh", "hi")
    }
}
