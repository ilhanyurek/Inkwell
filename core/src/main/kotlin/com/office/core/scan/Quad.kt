package com.office.core.scan

import kotlin.math.abs
import kotlin.math.hypot

data class Pt(val x: Float, val y: Float)

/** The four corners of a page in a photo, clockwise from the top left, in image pixels. */
data class Quad(val topLeft: Pt, val topRight: Pt, val bottomRight: Pt, val bottomLeft: Pt) {

    val corners: List<Pt> get() = listOf(topLeft, topRight, bottomRight, bottomLeft)

    fun scaled(sx: Float, sy: Float = sx) = Quad(
        Pt(topLeft.x * sx, topLeft.y * sy),
        Pt(topRight.x * sx, topRight.y * sy),
        Pt(bottomRight.x * sx, bottomRight.y * sy),
        Pt(bottomLeft.x * sx, bottomLeft.y * sy),
    )

    fun withCorner(index: Int, p: Pt): Quad = when (index) {
        0 -> copy(topLeft = p)
        1 -> copy(topRight = p)
        2 -> copy(bottomRight = p)
        else -> copy(bottomLeft = p)
    }

    /** The same page after the photo was turned 90° clockwise ([width] and [height] of the photo before turning). */
    fun rotatedClockwise(width: Int, height: Int): Quad {
        fun r(p: Pt) = Pt(height - p.y, p.x)
        // The old bottom-left corner becomes the new top-left one.
        return Quad(r(bottomLeft), r(topLeft), r(topRight), r(bottomRight))
    }

    val area: Float get() = polygonArea(corners)

    /** True when the corners make a convex shape in clockwise order (a page seen in perspective always does). */
    val isConvex: Boolean
        get() {
            val c = corners
            var sign = 0
            for (i in 0 until 4) {
                val a = c[i]; val b = c[(i + 1) % 4]; val d = c[(i + 2) % 4]
                val cross = (b.x - a.x) * (d.y - b.y) - (b.y - a.y) * (d.x - b.x)
                if (abs(cross) < 1e-3f) continue
                val s = if (cross > 0) 1 else -1
                if (sign == 0) sign = s else if (s != sign) return false
            }
            // The other way round, the corners have changed sides and the page would be mirrored.
            return sign > 0
        }

    /** Width and height of the straightened page: the longer of each pair of opposite edges. */
    fun outputSize(): Pair<Int, Int> {
        val w = maxOf(dist(topLeft, topRight), dist(bottomLeft, bottomRight))
        val h = maxOf(dist(topLeft, bottomLeft), dist(topRight, bottomRight))
        return w.toInt().coerceAtLeast(1) to h.toInt().coerceAtLeast(1)
    }

    companion object {
        /** The whole image, [inset] pixels in from each edge. */
        fun full(width: Int, height: Int, inset: Float = 0f) = Quad(
            Pt(inset, inset),
            Pt(width - inset, inset),
            Pt(width - inset, height - inset),
            Pt(inset, height - inset),
        )

        /** Orders four points as top-left, top-right, bottom-right, bottom-left. */
        fun ordered(points: List<Pt>): Quad {
            require(points.size == 4)
            val cx = points.sumOf { it.x.toDouble() } / 4
            val cy = points.sumOf { it.y.toDouble() } / 4
            // Clockwise on screen (y down) is increasing angle.
            val sorted = points.sortedBy { kotlin.math.atan2(it.y - cy, it.x - cx) }
            val start = sorted.indices.minBy { sorted[it].x + sorted[it].y }
            val c = List(4) { sorted[(start + it) % 4] }
            return Quad(c[0], c[1], c[2], c[3])
        }

        internal fun dist(a: Pt, b: Pt) = hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()

        internal fun polygonArea(p: List<Pt>): Float {
            var s = 0.0
            for (i in p.indices) {
                val a = p[i]; val b = p[(i + 1) % p.size]
                s += a.x.toDouble() * b.y - b.x.toDouble() * a.y
            }
            return abs(s / 2).toFloat()
        }
    }
}
