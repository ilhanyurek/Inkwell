package com.office.core.ole

import com.office.core.drawing.Geometry
import com.office.core.drawing.OutlinePath
import com.office.core.drawing.Shade
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/** The forms of shapes in the old formats: a number for each of the known ones, or places and steps between them. */
internal object ArtForms {
    const val PICTURE = 75
    const val TEXT_BOX = 202

    /** A form with the way it has to be mirrored: some stand on their head in the old formats. */
    class Form(val geometry: Geometry, val upsideDown: Boolean = false)

    private val NAMES = arrayOfNulls<String>(203).also { all ->
        fun from(n: Int, names: String) = names.split(' ').forEachIndexed { i, s -> if (s != "-") all[n + i] = s }
        from(1, "rect roundRect ellipse diamond triangle rtTriangle parallelogram trapezoid hexagon octagon plus star5 rightArrow rightArrow homePlate cube wedgeRoundRectCallout star16 - line")
        from(21, "plaque can donut")
        from(32, "straightConnector1 bentConnector2 bentConnector3 bentConnector4 bentConnector5 curvedConnector2 curvedConnector3 curvedConnector4 curvedConnector5")
        from(41, "callout1 callout2 callout3 accentCallout1 accentCallout2 accentCallout3 borderCallout1 borderCallout2 borderCallout3 accentBorderCallout1 accentBorderCallout2 accentBorderCallout3")
        from(53, "ribbon ribbon2 chevron pentagon noSmoking star8 star16 star32 wedgeRectCallout wedgeRoundRectCallout wedgeEllipseCallout wave foldedCorner leftArrow downArrow upArrow leftRightArrow upDownArrow")
        from(71, "irregularSeal1 irregularSeal2 lightningBolt heart rect quadArrow leftArrowCallout rightArrowCallout upArrowCallout downArrowCallout leftRightArrowCallout upDownArrowCallout quadArrowCallout")
        from(84, "bevel leftBracket rightBracket leftBrace rightBrace leftUpArrow bentUpArrow bentArrow star24 stripedRightArrow notchedRightArrow blockArc smileyFace verticalScroll horizontalScroll")
        from(99, "circularArrow circularArrow uturnArrow curvedRightArrow curvedLeftArrow curvedUpArrow curvedDownArrow cloudCallout ellipseRibbon ellipseRibbon2")
        from(109, "flowChartProcess flowChartDecision flowChartInputOutput flowChartPredefinedProcess flowChartInternalStorage flowChartDocument flowChartMultidocument flowChartTerminator flowChartPreparation")
        from(118, "flowChartManualInput flowChartManualOperation flowChartConnector flowChartPunchedCard flowChartPunchedTape flowChartSummingJunction flowChartOr flowChartCollate flowChartSort flowChartExtract")
        from(128, "flowChartMerge flowChartOfflineStorage flowChartOnlineStorage flowChartMagneticTape flowChartMagneticDisk flowChartMagneticDrum flowChartDisplay flowChartDelay")
        from(176, "flowChartAlternateProcess flowChartOffpageConnector callout1 accentCallout1 borderCallout1 accentBorderCallout1 leftRightUpArrow sun moon bracketPair bracePair star4 doubleWave")
        from(189, "actionButtonBlank actionButtonHome actionButtonHelp actionButtonInformation actionButtonForwardNext actionButtonBackPrevious actionButtonEnd actionButtonBeginning actionButtonReturn")
        from(198, "actionButtonDocument actionButtonSound actionButtonMovie rect rect")
    }

    /** The adjustments of a form when the file does not say them. */
    private val PLAIN = mapOf(
        2 to "3600", 5 to "10800", 7 to "5400", 8 to "5400", 9 to "5400", 10 to "6324", 11 to "5400", 13 to "16200 5400", 14 to "16200 5400", 15 to "16200", 16 to "5400", 17 to "1350 25920", 18 to "2700",
        19 to "-5898240 0 0 21600", 21 to "3600", 22 to "5400", 23 to "5400", 34 to "10800", 35 to "10800 10800", 36 to "10800 10800 10800", 38 to "10800", 39 to "10800 10800", 40 to "10800 10800 10800",
        41 to "-8280 24300 -1800 4050", 42 to "-10080 24300 -3600 4050 -1800 4050", 43 to "23400 24400 25200 21600 25200 4050 23400 4050", 53 to "5400 18900", 54 to "5400 2700", 55 to "16200", 57 to "2700",
        58 to "2538", 59 to "2700", 60 to "2700", 61 to "1350 25920", 62 to "1350 25920", 63 to "1350 25920", 64 to "2809 10800", 65 to "18900", 66 to "5400 5400", 67 to "16200 5400", 68 to "5400 5400",
        69 to "4320 5400", 70 to "5400 4320", 76 to "6480 8640 4320", 77 to "7200 5400 3600 8100", 78 to "14400 5400 18000 8100", 79 to "7200 5400 3600 8100", 80 to "14400 5400 18000 8100",
        81 to "5400 5400 2700 8100", 82 to "5400 5400 2700 8100", 83 to "5400 8100 2700 9450", 84 to "2700", 85 to "1800", 86 to "1800", 87 to "1800 10800", 88 to "1800 10800", 89 to "9257 18514 6171",
        90 to "9257 18514 7200", 91 to "15126 2912", 92 to "2700", 93 to "16200 5400", 94 to "16200 5400", 95 to "11796480 5400", 96 to "17520", 97 to "2700", 98 to "2700", 99 to "-11796480 0 5500",
        102 to "12960 19440 14400", 103 to "12960 19440 7200", 104 to "12960 19440 7200", 105 to "12960 19440 14400", 106 to "1350 25920", 107 to "5400 5400 18900", 108 to "5400 16200 2700",
        178 to "-1800 24300 -1800 4050", 182 to "6480 8640 6171", 183 to "5400", 184 to "10800", 185 to "3600", 186 to "1800", 187 to "8100", 188 to "1404 10800",
    ).mapValues { (_, v) -> v.split(' ').map { it.toInt() } }

    private val SAME = mapOf(
        44 to 41, 47 to 41, 50 to 41, 45 to 42, 48 to 42, 51 to 42, 46 to 43, 49 to 43, 52 to 43, 179 to 178, 180 to 178, 181 to 178, 100 to 99,
    )

    fun isLine(type: Int) = type == 20 || type in 32..40

    /** Shapes that are nothing but text in letters of any size and form. */
    fun isWordArt(type: Int) = type in 24..31 || type in 136..175

    /** The form of a shape of this [type] that is [w] wide and [h] high. */
    fun of(type: Int, p: ArtProps, w: Double, h: Double): Form {
        if (type == 0 || type >= NAMES.size) return Form(free(p) ?: Geometry.RECT)
        if (type == 19) return Form(arc(p))
        val name = NAMES[type] ?: return Form(free(p) ?: Geometry.RECT)
        return Form(Geometry.preset(name, adjust(type, p, w, h)), upsideDown = type == 8)
    }

    private fun adjust(type: Int, p: ArtProps, w: Double, h: Double): Map<String, Double> {
        val plain = PLAIN[SAME[type] ?: type] ?: return emptyMap()
        val v = plain.mapIndexed { i, d -> (p[0x0147 + i] ?: d).toDouble() }
        val all = 21600.0
        val short = min(w, h).coerceAtLeast(1.0)
        val x = w / short
        val y = h / short
        /** Shares of the whole become 100000ths, times how much longer that side is than the short one. */
        fun of(vararg share: Pair<Double, Double>) = share.withIndex().associate { (i, s) -> (if (share.size == 1) "adj" else "adj${i + 1}") to s.first / all * s.second * 100000 }
        return when (type) {
            5, 53 -> if (type == 5) of(v[0] to 1.0) else of(all - v[1] to 1.0, all - 2 * v[0] to 1.0)
            7, 8, 9 -> of(v[0] to x)
            13, 14, 93, 94 -> of(all - 2 * v[1] to 1.0, all - v[0] to x)
            15, 55 -> of(all - v[0] to x)
            17, 61, 62, 63, 106 -> of(v[0] - 10800 to 1.0, v[1] - 10800 to 1.0)
            18, 58, 59, 60, 92, 187 -> of(10800 - v[0] to 1.0)
            34, 38 -> mapOf("adj1" to v[0] / all * 100000)
            35, 36, 39, 40 -> of(*v.map { it to 1.0 }.toTypedArray())
            in 41..52, in 178..181 -> v.reversed().withIndex().associate { (i, n) -> "adj${i + 1}" to n / all * 100000 }
            54 -> of(v[1] to 1.0, all - 2 * v[0] to 1.0)
            64, 188 -> of(v[0] to 1.0, v[1] - 10800 to 1.0)
            65 -> of(all - v[0] to 1.0)
            66, 69 -> of(all - 2 * v[1] to 1.0, v[0] to x)
            67 -> of(all - 2 * v[1] to 1.0, all - v[0] to y)
            68 -> of(all - 2 * v[1] to 1.0, v[0] to y)
            70 -> of(all - 2 * v[0] to 1.0, v[1] to y)
            76, 182 -> of(all - 2 * v[1] to 1.0, 10800 - v[0] to 1.0, v[2] to 1.0)
            77 -> of(all - 2 * v[3] to y, 10800 - v[1] to y, v[2] to x, all - v[0] to 1.0)
            78 -> of(all - 2 * v[3] to y, 10800 - v[1] to y, all - v[2] to x, v[0] to 1.0)
            79 -> of(all - 2 * v[3] to x, 10800 - v[1] to x, v[2] to y, all - v[0] to 1.0)
            80 -> of(all - 2 * v[3] to x, 10800 - v[1] to x, all - v[2] to y, v[0] to 1.0)
            81 -> of(all - 2 * v[3] to y, 10800 - v[1] to y, v[2] to x, all - 2 * v[0] to 1.0)
            82 -> of(all - 2 * v[3] to x, 10800 - v[1] to x, v[2] to y, all - 2 * v[0] to 1.0)
            83 -> of(all - 2 * v[3] to 1.0, 10800 - v[1] to 1.0, v[2] to 1.0, all - 2 * v[0] to 1.0)
            85, 86 -> of(v[0] to y)
            87, 88 -> of(v[0] to y, v[1] to 1.0)
            89, 90 -> of(2 * v[1] - all - v[0] to 1.0, (all - v[0]) / 2 to 1.0, v[2] to 1.0)
            91 -> of(2 * (6079 - v[1]) to 1.0, 6079.0 to 1.0, all - v[0] to 1.0, 12427.0 to 1.0)
            95 -> mapOf("adj1" to turn(v[0]), "adj2" to turn(11796480 - v[0]), "adj3" to (10800 - v[1]) / all * 100000)
            96 -> mapOf("adj" to (v[0] - 16515) / 1005 * 4653)
            99, 100 -> ((10800 - v[2]) / all * 100000).let { thick -> mapOf("adj1" to thick, "adj2" to 1142319.0, "adj3" to turn(v[1] - 1247000), "adj4" to turn(v[0]), "adj5" to thick) }
            102 -> of(2 * v[1] - all - v[0] to y, all - v[0] to y, all - v[2] to x)
            103 -> of(2 * v[1] - all - v[0] to y, all - v[0] to y, v[2] to x)
            104 -> of(2 * v[1] - all - v[0] to x, all - v[0] to x, v[2] to y)
            105 -> of(2 * v[1] - all - v[0] to x, all - v[0] to x, all - v[2] to y)
            107 -> of(v[1] to 1.0, all - 2 * v[0] to 1.0, all - v[2] to 1.0)
            108 -> of(all - v[1] to 1.0, all - 2 * v[0] to 1.0, v[2] to 1.0)
            else -> of(*v.map { it to 1.0 }.toTypedArray())
        }
    }

    /** An angle with 16 bits behind the point in the 60000ths of a degree that newer files count in. */
    private fun turn(angle: Double) = (angle / 65536).mod(360.0) * 60000

    // --- forms that the file describes itself -----------------------------------------------------------

    private class Box(p: ArtProps) {
        val left = (p[0x0140] ?: 0).toDouble()
        val top = (p[0x0141] ?: 0).toDouble()
        val wide = ((p[0x0142] ?: 21600) - left).let { if (it == 0.0) 1.0 else it }
        val high = ((p[0x0143] ?: 21600) - top).let { if (it == 0.0) 1.0 else it }
    }

    /** Collects the steps of a path, with places as shares of the size of the shape. */
    private class Pencil(private val box: Box) {
        val ops = StringBuilder()
        val points = ArrayList<Float>()
        var x = 0.0
        var y = 0.0

        private fun put(px: Double, py: Double) {
            points += ((px - box.left) / box.wide).toFloat()
            points += ((py - box.top) / box.high).toFloat()
            x = px
            y = py
        }

        fun move(px: Double, py: Double) { put(px, py); ops.append('M') }
        fun line(px: Double, py: Double) { if (ops.isEmpty()) move(px, py) else { put(px, py); ops.append('L') } }
        fun curve(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double) { if (ops.isEmpty()) move(x, y); put(ax, ay); put(bx, by); put(cx, cy); ops.append('C') }
        fun close() { if (ops.isNotEmpty() && ops.last() != 'Z') ops.append('Z') }

        /** A part of an ellipse around ([mx], [my]), clockwise when [sweep] is positive; angles are those of the circle it was made from. */
        fun arc(mx: Double, my: Double, rx: Double, ry: Double, from: Double, sweep: Double, join: Boolean) {
            val sx = mx + rx * cos(from)
            val sy = my + ry * sin(from)
            if (join) line(sx, sy) else move(sx, sy)
            val parts = ceil(kotlin.math.abs(sweep) / (PI / 2) - 1e-6).toInt().coerceIn(0, 8)
            val step = if (parts == 0) 0.0 else sweep / parts
            val k = 4.0 / 3 * tan(step / 4)
            for (i in 0 until parts) {
                val a = from + i * step
                val z = a + step
                curve(
                    mx + rx * (cos(a) - k * sin(a)), my + ry * (sin(a) + k * cos(a)), mx + rx * (cos(z) + k * sin(z)), my + ry * (sin(z) - k * cos(z)), mx + rx * cos(z), my + ry * sin(z),
                )
            }
        }

        fun take(filled: Boolean, stroked: Boolean): OutlinePath? =
            if (ops.length < 2) null else OutlinePath(ops.toString(), points.toFloatArray(), if (filled) Shade.NORMAL else Shade.NONE, stroked)
    }

    /** A part of a circle: painted as a slice, with a line only along the round side. */
    private fun arc(p: ArtProps): Geometry {
        val box = Box(p)
        val (from, to) = (0..1).map { (p[0x0147 + it] ?: PLAIN.getValue(19)[it]) / 65536.0 * PI / 180 }
        val mx = (p[0x0149] ?: 0).toDouble()
        val my = (p[0x014A] ?: 21600).toDouble()
        val sweep = (to - from).mod(2 * PI)
        val slice = Pencil(box).apply { arc(mx, my, 21600.0, 21600.0, from, sweep, join = false); line(mx, my); close() }
        val round = Pencil(box).apply { arc(mx, my, 21600.0, 21600.0, from, sweep, join = false) }
        return Geometry.of(listOfNotNull(slice.take(filled = true, stroked = false), round.take(filled = false, stroked = true)))
    }

    private fun free(p: ArtProps): Geometry? {
        val (b, n, size) = p.list(0x0145) ?: return null
        if (n < 2 || size < 4) return null
        val box = Box(p)
        fun x(i: Int) = i.coerceAtMost(n - 1).let { if (size >= 8) b.i32(6 + it * size) else b.i16(6 + it * size) }.toDouble()
        fun y(i: Int) = i.coerceAtMost(n - 1).let { if (size >= 8) b.i32(10 + it * size) else b.i16(8 + it * size) }.toDouble()
        val out = ArrayList<OutlinePath>()
        var pen = Pencil(box)
        var filled = true
        var stroked = true
        fun flush() { pen.take(filled, stroked)?.let(out::add); pen = Pencil(box); filled = true; stroked = true }
        val steps = p.list(0x0146)
        if (steps == null || steps.second == 0) {
            // Without steps all places follow each other, as lines or as curves.
            val kind = p[0x0144] ?: 1
            pen.move(x(0), y(0))
            if (kind == 2 || kind == 3) for (i in 1..n - 3 step 3) pen.curve(x(i), y(i), x(i + 1), y(i + 1), x(i + 2), y(i + 2)) else for (i in 1 until n) pen.line(x(i), y(i))
            if (kind == 1 || kind == 3) pen.close()
            flush()
            return Geometry.of(out)
        }
        val (s, count, each) = steps
        var at = 0
        for (i in 0 until count) {
            if (at > n + 4) break
            val step = s.u16(6 + i * each)
            val many = step and 0x1FFF
            when (step ushr 13) {
                0 -> repeat(many.coerceAtLeast(1).coerceAtMost(n)) { if (at < n) { pen.line(x(at), y(at)); at++ } }
                1 -> repeat(many.coerceAtLeast(1).coerceAtMost(n)) { if (at + 2 < n) pen.curve(x(at), y(at), x(at + 1), y(at + 1), x(at + 2), y(at + 2)); at += 3 }
                2 -> { pen.move(x(at), y(at)); at++ }
                3 -> pen.close()
                4 -> flush()
                5 -> {
                    val points = step and 0xFF
                    when (val what = step ushr 8 and 0x1F) {
                        1, 2 -> for (k in 0 until points / 3) {
                            // The middle, half the width and height, and two angles, counted against the clock.
                            pen.arc(x(at), y(at), x(at + 1), y(at + 1), -x(at + 2) / 65536 * PI / 180, -y(at + 2) / 65536 * PI / 180, join = what == 1)
                            at += 3
                        }
                        in 3..6 -> for (k in 0 until points / 4) {
                            val mx = (x(at) + x(at + 1)) / 2
                            val my = (y(at) + y(at + 1)) / 2
                            val rx = kotlin.math.abs(x(at + 1) - x(at)) / 2
                            val ry = kotlin.math.abs(y(at + 1) - y(at)) / 2
                            if (rx > 0 && ry > 0) {
                                val from = atan2((y(at + 2) - my) / ry, (x(at + 2) - mx) / rx)
                                val way = (atan2((y(at + 3) - my) / ry, (x(at + 3) - mx) / rx) - from).mod(2 * PI)
                                pen.arc(mx, my, rx, ry, from, if (what >= 5) way.let { if (it == 0.0) 2 * PI else it } else way - 2 * PI, join = what == 3 || what == 5)
                            }
                            at += 4
                        }
                        7, 8 -> for (k in 0 until points) {
                            // Quarters of an ellipse, leaving along one side and arriving along the other in turn.
                            val along = (what == 7) == (k % 2 == 0)
                            val (x0, y0) = pen.x to pen.y
                            val (x1, y1) = x(at) to y(at)
                            val c = 0.5522847
                            if (along) pen.curve(x0 + (x1 - x0) * c, y0, x1, y1 - (y1 - y0) * c, x1, y1) else pen.curve(x0, y0 + (y1 - y0) * c, x1 - (x1 - x0) * c, y1, x1, y1)
                            at++
                        }
                        9 -> {
                            for (k in 0 until points) {
                                val (cx, cy) = x(at + k) to y(at + k)
                                val end = k >= points - 1
                                val ex = if (end) cx else (cx + x(at + k + 1)) / 2
                                val ey = if (end) cy else (cy + y(at + k + 1)) / 2
                                pen.curve(pen.x + (cx - pen.x) * 2 / 3, pen.y + (cy - pen.y) * 2 / 3, ex + (cx - ex) * 2 / 3, ey + (cy - ey) * 2 / 3, ex, ey)
                            }
                            at += points
                        }
                        10 -> filled = false
                        11 -> stroked = false
                    }
                }
            }
        }
        flush()
        return if (out.isEmpty()) null else Geometry.of(out)
    }
}
