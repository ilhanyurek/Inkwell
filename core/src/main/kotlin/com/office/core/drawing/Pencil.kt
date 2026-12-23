package com.office.core.drawing

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Collects the steps of a path. [across] and [down] turn places into shares of the width and the height of the shape. */
internal class Pencil(private val across: (Double) -> Double, private val down: (Double) -> Double) {
    private val ops = StringBuilder()
    private val points = ArrayList<Float>()
    var x = 0.0
        private set
    var y = 0.0
        private set
    private var firstX = 0.0
    private var firstY = 0.0

    val empty: Boolean get() = ops.isEmpty()

    private fun put(px: Double, py: Double) {
        points += across(px).toFloat()
        points += down(py).toFloat()
        x = px
        y = py
    }

    fun move(px: Double, py: Double) { put(px, py); ops.append('M'); firstX = px; firstY = py }
    fun line(px: Double, py: Double) { if (empty) move(px, py) else { put(px, py); ops.append('L') } }
    fun curve(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double) { if (empty) move(x, y); put(ax, ay); put(bx, by); put(cx, cy); ops.append('C') }

    /** A curve with one point that pulls it. */
    fun bend(ax: Double, ay: Double, ex: Double, ey: Double) = curve(x + (ax - x) * 2 / 3, y + (ay - y) * 2 / 3, ex + (ax - ex) * 2 / 3, ey + (ay - ey) * 2 / 3, ex, ey)

    fun close() { if (!empty && ops.last() != 'Z') { ops.append('Z'); x = firstX; y = firstY } }

    /** A part of an ellipse around ([mx], [my]), clockwise when [sweep] is positive; angles are those of the circle it was made from. */
    fun arc(mx: Double, my: Double, rx: Double, ry: Double, from: Double, sweep: Double, join: Boolean) {
        val sx = mx + rx * cos(from)
        val sy = my + ry * sin(from)
        if (join) line(sx, sy) else move(sx, sy)
        val parts = ceil(abs(sweep) / (PI / 2) - 1e-6).toInt().coerceIn(0, 8)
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

    /** The part of the ellipse inside of a box that lies between two places, seen from its middle. */
    fun arcBetween(left: Double, top: Double, right: Double, bottom: Double, x1: Double, y1: Double, x2: Double, y2: Double, clockwise: Boolean, join: Boolean) {
        val mx = (left + right) / 2
        val my = (top + bottom) / 2
        val rx = abs(right - left) / 2
        val ry = abs(bottom - top) / 2
        if (rx <= 0 || ry <= 0) return
        val from = atan2((y1 - my) / ry, (x1 - mx) / rx)
        val way = (atan2((y2 - my) / ry, (x2 - mx) / rx) - from).mod(2 * PI)
        arc(mx, my, rx, ry, from, if (clockwise) way.let { if (it == 0.0) 2 * PI else it } else way - 2 * PI, join)
    }

    /** A quarter of an ellipse to ([x1], [y1]) that leaves along the horizontal or the vertical. */
    fun quarter(x1: Double, y1: Double, horizontal: Boolean) {
        val (x0, y0) = x to y
        val c = 0.5522847
        if (horizontal) curve(x0 + (x1 - x0) * c, y0, x1, y1 - (y1 - y0) * c, x1, y1) else curve(x0, y0 + (y1 - y0) * c, x1 - (x1 - x0) * c, y1, x1, y1)
    }

    fun take(filled: Boolean, stroked: Boolean): OutlinePath? = take(if (filled) Shade.NORMAL else Shade.NONE, stroked)

    fun take(shade: Shade, stroked: Boolean): OutlinePath? = if (ops.length < 2) null else OutlinePath(ops.toString(), points.toFloatArray(), shade, stroked)
}
