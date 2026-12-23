package com.office.core.drawing

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A line that text follows or that it reaches up or down to. Goes from its beginning at 0 to its end at 1. */
interface Curve {
    fun x(u: Double): Double
    fun y(u: Double): Double
}

/**
 * Bends text the way WordArt does. [adjust] are the values that move its handles, as newer files give them.
 */
data class TextWarp(
    val name: String,
    val adjust: Map<String, Double> = emptyMap(),
    /** Text that goes along a line takes all of the way there is, as in old versions. */
    val stretched: Boolean = false,
) {
    /**
     * The lines for a box of this size. With [Guides.along] each of them is one that letters stand on, otherwise two belong
     * together and the text fills the room between them.
     */
    class Guides(val along: Boolean, val curves: List<Curve>)

    fun guides(w: Double, h: Double): Guides? {
        fun said(n: String, plain: Double, from: Double, to: Double) = ((adjust[n] ?: plain) / 100000).coerceIn(from, to)
        fun one(plain: Double, from: Double = 0.0, to: Double = 1.0) = said("adj", plain, from, to)
        fun line(vararg p: Double): Curve = Straight(DoubleArray(p.size / 2) { p[it * 2] * w }, DoubleArray(p.size / 2) { p[it * 2 + 1] * h })
        fun bow(vararg y: Double): Curve = Bow(0.0, w, DoubleArray(4) { y[it] * h })

        /** Begins and ends at [edge] and is at [middle] half way. */
        fun hill(edge: Double, middle: Double): Curve { val c = 2 * middle - edge; return bow(edge, edge + (c - edge) * 2 / 3, edge + (c - edge) * 2 / 3, edge) }
        fun between(vararg c: Curve) = Guides(false, c.toList())
        fun angle(n: String, plain: Double) = ((adjust[n] ?: plain) / 60000).mod(360.0)

        /** Over the top from the angle [from] to the one across, or below from the left to the right. */
        fun arch(from: Double, size: Double = 1.0, down: Boolean = false): Curve {
            val begin = if (down) (180 - from).mod(360.0) else from
            val end = if (down) from else (180 - from).mod(360.0)
            val way = (if (down) begin - end else end - begin).mod(360.0).let { if (it == 0.0) 360.0 else it }
            return Arc(w / 2, h / 2, w / 2 * size, h / 2 * size, begin, if (down) -way else way)
        }
        fun round(from: Double, size: Double = 1.0): Curve =
            Arc(w / 2, h / 2, w / 2 * size, h / 2 * size, from, 2 * if (from > 180) 360 - from else if (from < 180) 180 - from else 179.99)

        return when (name) {
            "textPlain" -> {
                val a = one(50000.0, 0.3, 0.7)
                val far = if (a > 0.5) 2 * (1 - a) else 2 * a
                if (a > 0.5) between(line(0.0, 0.0, far, 0.0), line(1 - far, 1.0, 1.0, 1.0)) else between(line(1 - far, 0.0, 1.0, 0.0), line(0.0, 1.0, far, 1.0))
            }
            "textStop" -> one(25000.0, 0.14286, 0.5).let { a -> between(line(0.0, a, 1 / 3.0, 0.0, 2 / 3.0, 0.0, 1.0, a), line(0.0, 1 - a, 1 / 3.0, 1.0, 2 / 3.0, 1.0, 1.0, 1 - a)) }
            "textTriangle" -> one(50000.0).let { a -> between(line(0.0, a, 0.5, 0.0, 1.0, a), line(0.0, 1.0, 1.0, 1.0)) }
            "textTriangleInverted" -> one(50000.0).let { a -> between(line(0.0, 0.0, 1.0, 0.0), line(0.0, a, 0.5, 1.0, 1.0, a)) }
            "textChevron" -> one(25000.0).let { a -> between(line(0.0, a, 0.5, 0.0, 1.0, a), line(0.0, 1.0, 0.5, 1 - a, 1.0, 1.0)) }
            "textChevronInverted" -> one(75000.0).let { a -> between(line(0.0, 0.0, 0.5, 1 - a, 1.0, 0.0), line(0.0, a, 0.5, 1.0, 1.0, a)) }
            "textRingInside", "textRingOutside" -> {
                val r = one(60000.0, 0.5, 0.99) * h / 2
                val way = if (name == "textRingInside") 359.99 else -359.99
                between(Arc(w / 2, r, w / 2, r, 180.0, way), Arc(w / 2, h - r, w / 2, r, 180.0, way))
            }
            "textArchUp" -> Guides(true, listOf(arch(angle("adj", 10800000.0))))
            "textArchDown" -> Guides(true, listOf(arch(angle("adj", 0.0), down = true)))
            "textCircle" -> Guides(true, listOf(round(angle("adj", 10800000.0))))
            "textButton" -> angle("adj", 10800000.0).let { a -> Guides(true, listOf(arch(a), line(0.0, 0.5, 1.0, 0.5), arch((180 - a).mod(360.0), down = true))) }
            "textArchUpPour" -> between(arch(angle("adj1", 10800000.0)), arch(angle("adj1", 10800000.0), said("adj2", 50000.0, 0.0, 0.99)))
            "textArchDownPour" -> between(arch(angle("adj1", 0.0), said("adj2", 50000.0, 0.0, 0.99), true), arch(angle("adj1", 0.0), down = true))
            "textCirclePour" -> between(round(angle("adj1", 10800000.0)), round(angle("adj1", 10800000.0), said("adj2", 50000.0, 0.0, 0.99)))
            "textButtonPour" -> {
                val a = angle("adj1", 10800000.0)
                val inner = said("adj2", 50000.0, 0.4, 0.99)
                val half = inner / 4
                between(
                    arch(a), arch(a, inner), line(0.5 - inner / 2, 0.5 - half, 0.5 + inner / 2, 0.5 - half), line(0.5 - inner / 2, 0.5 + half, 0.5 + inner / 2, 0.5 + half),
                    arch((180 - a).mod(360.0), inner, true), arch((180 - a).mod(360.0), down = true),
                )
            }
            "textCurveUp" -> one(45977.0, 0.0, 0.56338).let { a -> between(bow(a, a * 1.25, a * 0.75, 0.0), bow(1 - a * 0.375, 1 + a / 8, 1 + a / 8, 1 - a * 0.375)) }
            "textCurveDown" -> one(45977.0, 0.0, 0.56338).let { a -> between(bow(0.0, a * 0.75, a * 1.25, a), bow(1 - a * 0.375, 1 + a / 8, 1 + a / 8, 1 - a * 0.375)) }
            "textCascadeUp" -> one(44444.0, 0.28570).let { a -> between(line(0.0, (1 - a) / 4, 1.0, 0.0), line(0.0, 1.0, 1.0, a)) }
            "textCascadeDown" -> one(44444.0, 0.28570).let { a -> between(line(0.0, 0.0, 1.0, (1 - a) / 4), line(0.0, a, 1.0, 1.0)) }
            "textWave1", "textWave2", "textDoubleWave1", "textWave4" -> {
                val twice = name == "textDoubleWave1" || name == "textWave4"
                val a = said("adj1", if (twice) 6250.0 else 12500.0, 0.0, if (twice) 0.125 else 0.2)
                val aside = said("adj2", 0.0, -0.1, 0.1) * 2 * w
                val up = if (name == "textWave1" || name == "textDoubleWave1") -1 else 1
                fun wave(y: Double, from: Double, to: Double): Curve {
                    val swing = up * a * 10 / 3
                    return Bow(from, to, doubleArrayOf(y * h, (y + swing) * h, (y - swing) * h, y * h), if (twice) 2 else 1)
                }
                between(wave(a, maxOf(0.0, -aside), w - maxOf(0.0, aside)), wave(1 - a, maxOf(0.0, aside), w + minOf(0.0, aside)))
            }
            "textInflate" -> one(18750.0, 0.0, 0.2).let { a -> between(bow(a, -a / 3, -a / 3, a), bow(1 - a, 1 + a / 3, 1 + a / 3, 1 - a)) }
            "textDeflate" -> one(18750.0, 0.0, 0.375).let { a -> between(hill(0.0, a), hill(1.0, 1 - a)) }
            "textInflateBottom" -> one(60000.0, 0.6).let { a -> between(line(0.0, 0.0, 1.0, 0.0), hill(a, (a + 1) / 2)) }
            "textDeflateBottom" -> one(50000.0, 0.0625).let { a -> between(line(0.0, 0.0, 1.0, 0.0), hill(1.0, a)) }
            "textInflateTop" -> one(40000.0, 0.0, 0.5).let { a -> between(hill(a, a / 2), line(0.0, 1.0, 1.0, 1.0)) }
            "textDeflateTop" -> one(50000.0, 0.0, 0.9375).let { a -> between(hill(0.0, a), line(0.0, 1.0, 1.0, 1.0)) }
            "textDeflateInflate" -> one(35000.0, 0.05, 0.95).let { a -> between(line(0.0, 0.0, 1.0, 0.0), hill(0.45, a - 0.05), hill(0.55, a + 0.05), line(0.0, 1.0, 1.0, 1.0)) }
            "textDeflateInflateDeflate" -> one(25000.0, 0.03, 0.47).let { a ->
                between(line(0.0, 0.0, 1.0, 0.0), hill(0.3, a - 0.03), hill(0.36, a + 0.03), hill(0.63, 1 - a - 0.03), hill(0.7, 1 - a + 0.03), line(0.0, 1.0, 1.0, 1.0))
            }
            "textFadeRight" -> one(33333.0, 0.0, 0.49999).let { a -> between(line(0.0, 0.0, 1.0, a), line(0.0, 1.0, 1.0, 1 - a)) }
            "textFadeLeft" -> one(33333.0, 0.0, 0.49999).let { a -> between(line(0.0, a, 1.0, 0.0), line(0.0, 1 - a, 1.0, 1.0)) }
            "textFadeUp" -> one(33333.0, 0.0, 0.49999).let { a -> between(line(a, 0.0, 1 - a, 0.0), line(0.0, 1.0, 1.0, 1.0)) }
            "textFadeDown" -> one(33333.0, 0.0, 0.49999).let { a -> between(line(0.0, 0.0, 1.0, 0.0), line(a, 1.0, 1 - a, 1.0)) }
            "textSlantUp" -> one(55556.0).let { a -> between(line(0.0, a, 1.0, 0.0), line(0.0, 1.0, 1.0, 1 - a)) }
            "textSlantDown" -> one(44444.0, 0.28569).let { a -> between(line(0.0, 0.0, 1.0, 1 - a), line(0.0, a, 1.0, 1.0)) }
            "textCanUp" -> one(85714.0, 0.66667).let { a -> between(Lid(w, (1 - a) * h, -(1 - a) * h), Lid(w, h, -(1 - a) * h)) }
            "textCanDown" -> one(14286.0, 0.0, 0.33333).let { a -> between(Lid(w, 0.0, a * h), Lid(w, (1 - a) * h, a * h)) }
            else -> null
        }
    }

    /** From place to place in straight lines; letters stay upright between two of these. */
    private class Straight(private val xs: DoubleArray, private val ys: DoubleArray) : Curve {
        override fun x(u: Double) = xs.first() + (xs.last() - xs.first()) * u
        override fun y(u: Double): Double {
            val at = x(u)
            val i = (1 until xs.size - 1).firstOrNull { at < xs[it] } ?: (xs.size - 1)
            return ys[i - 1] + (ys[i] - ys[i - 1]) * (at - xs[i - 1]) / (xs[i] - xs[i - 1])
        }
    }

    /** A bow whose points are evenly far from each other from left to right, drawn [times] times. */
    private class Bow(private val from: Double, private val to: Double, private val ys: DoubleArray, private val times: Int = 1) : Curve {
        override fun x(u: Double) = from + (to - from) * u
        override fun y(u: Double): Double {
            val t = (u * times).let { if (times == 1 || it < 0 || it >= times) it - if (it >= times) times - 1 else 0 else it - it.toInt() }
            val s = 1 - t
            return s * s * s * ys[0] + 3 * s * s * t * ys[1] + 3 * s * t * t * ys[2] + t * t * t * ys[3]
        }
    }

    /** The front half of the edge of a can. */
    private class Lid(private val w: Double, private val edge: Double, private val rise: Double) : Curve {
        override fun x(u: Double) = w * u
        override fun y(u: Double) = edge + rise * sqrt((1 - (2 * u - 1) * (2 * u - 1)).coerceAtLeast(0.0))
    }

    /** A part of an ellipse, clockwise from the angle [from]. The angles are those that one sees. */
    private class Arc(private val cx: Double, private val cy: Double, private val rx: Double, private val ry: Double, from: Double, way: Double) : Curve {
        private val begin = turn(from)
        private val sweep = (turn(from + way) - begin).let { s ->
            val whole = 2 * PI
            if (abs(way) > 359) whole * way / 360 else if (way > 0) s.mod(whole) else -(-s).mod(whole)
        }

        private fun turn(degrees: Double) = (degrees * PI / 180).let { atan2(sin(it) * rx, cos(it) * ry) }
        override fun x(u: Double) = cx + rx * cos(begin + sweep * u)
        override fun y(u: Double) = cy + ry * sin(begin + sweep * u)
    }

    companion object {
        /** The names of the kinds in the order of their numbers in older files, where the first one is 136. */
        private val OLD = listOf(
            "textPlain", "textStop", "textTriangle", "textTriangleInverted", "textChevron", "textChevronInverted", "textRingInside", "textRingOutside", "textArchUp", "textArchDown",
            "textCircle", "textButton", "textArchUpPour", "textArchDownPour", "textCirclePour", "textButtonPour", "textCurveUp", "textCurveDown", "textCascadeUp", "textCascadeDown",
            "textWave1", "textWave2", "textDoubleWave1", "textWave4", "textInflate", "textDeflate", "textInflateBottom", "textDeflateBottom", "textInflateTop", "textDeflateTop",
            "textDeflateInflate", "textDeflateInflateDeflate", "textFadeRight", "textFadeLeft", "textFadeUp", "textFadeDown", "textSlantUp", "textSlantDown", "textCanUp", "textCanDown",
        )

        /** What the shape with this number in older files does to its text; [first] and [second] are the values of its handles. */
        fun old(number: Int, first: Int?, second: Int?): TextWarp {
            val name = OLD.getOrNull(number - 136) ?: "textPlain"
            val adjust = HashMap<String, Double>()
            fun share(v: Int) = v * 100000.0 / 21600
            fun turn(v: Int) = (v / 65536.0).mod(360.0) * 60000
            when {
                number !in 136..175 -> {}
                number in 144..147 -> first?.let { adjust["adj"] = turn(it) }
                number in 148..151 -> { first?.let { adjust["adj1"] = turn(it) }; second?.let { adjust["adj2"] = share(it) * 2 } }
                // How high a wave is comes first in older files and how far it is moved to the side in newer ones.
                number in 156..159 -> if ((second ?: 10800) in 8640..12960) { first?.let { adjust["adj1"] = share(it) }; second?.let { adjust["adj2"] = share(it - 10800) } }
                else { adjust["adj1"] = share(second!!); first?.let { adjust["adj2"] = share(it) } }
                else -> first?.let { adjust["adj"] = share(it) }
            }
            return TextWarp(name, adjust, stretched = true)
        }
    }
}
