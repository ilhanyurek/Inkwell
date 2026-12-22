package com.office.core.ink

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Receives a drawn path: the screen's or a PDF's. */
interface PathSink {
    fun moveTo(x: Float, y: Float)
    fun lineTo(x: Float, y: Float)
    fun quadTo(cx: Float, cy: Float, x: Float, y: Float)
    fun cubicTo(ax: Float, ay: Float, bx: Float, by: Float, x: Float, y: Float)
    fun close()
}

/**
 * One part of the area a stroke covers, as x, y pairs. A [ring] is round all over; otherwise the points go along one
 * edge of the line and back along the other, with square ends.
 */
class InkArea(val xy: FloatArray, val ring: Boolean)

/**
 * Turns strokes into what is drawn. A smooth curve goes through the points of a stroke and breaks only at sharp
 * corners. Lines of one thickness are drawn as such; all others as the area they cover.
 */
object InkPaths {

    /** The line turns more than about 70 degrees at a point: a corner, not a bend. */
    private const val CORNER = 0.34f

    /** How x, y and thickness change per point of length when the curve comes to each point ([into]) and leaves it. */
    private class Slopes(val into: FloatArray, val out: FloatArray)

    private fun slopes(p: FloatArray, n: Int, closed: Boolean): Slopes {
        val into = FloatArray(3 * n)
        val out = FloatArray(3 * n)
        val a = FloatArray(3)
        val b = FloatArray(3)
        fun side(from: Int, to: Int, d: FloatArray): Float {
            val x = p[3 * to] - p[3 * from]
            val y = p[3 * to + 1] - p[3 * from + 1]
            val l = hypot(x, y)
            if (l < 1e-4f) { d.fill(0f); return 0f }
            d[0] = x / l; d[1] = y / l; d[2] = (p[3 * to + 2] - p[3 * from + 2]) / l
            return l
        }
        for (i in 0 until n) {
            val before = if (i > 0) i - 1 else if (closed) n - 1 else -1
            val after = if (i < n - 1) i + 1 else if (closed) 0 else -1
            val la = if (before >= 0) side(before, i, a) else 0f
            val lb = if (after >= 0) side(i, after, b) else 0f
            val joined = la > 0f && lb > 0f && a[0] * b[0] + a[1] * b[1] > CORNER
            for (k in 0..2) {
                if (joined) {
                    // The slope of the parabola through the point and its neighbours.
                    val m = (lb * a[k] + la * b[k]) / (la + lb)
                    into[3 * i + k] = m
                    out[3 * i + k] = m
                } else {
                    into[3 * i + k] = a[k]
                    out[3 * i + k] = b[k]
                }
            }
        }
        if (!closed && n > 2) {
            // The ends bend on as the line does beside them.
            if (side(0, 1, a) > 0f) for (k in 0..1) out[k] = 2 * a[k] - into[3 + k]
            if (side(n - 2, n - 1, a) > 0f) for (k in 0..1) into[3 * n - 3 + k] = 2 * a[k] - out[3 * n - 6 + k]
        }
        return Slopes(into, out)
    }

    /** The middle line of a stroke. */
    fun centre(p: FloatArray, count: Int, straight: Boolean, closed: Boolean, sink: PathSink) {
        if (count == 0) return
        sink.moveTo(p[0], p[1])
        if (count == 1) {
            // A dot: a line of no length with round ends.
            sink.lineTo(p[0] + 0.01f, p[1])
            return
        }
        if (straight || count == 2) {
            for (i in 1 until count) sink.lineTo(p[3 * i], p[3 * i + 1])
        } else {
            val m = slopes(p, count, closed)
            for (i in 0 until if (closed) count else count - 1) {
                val k = (i + 1) % count
                val x0 = p[3 * i]
                val y0 = p[3 * i + 1]
                val x1 = p[3 * k]
                val y1 = p[3 * k + 1]
                val h = hypot(x1 - x0, y1 - y0) / 3
                sink.cubicTo(
                    x0 + m.out[3 * i] * h, y0 + m.out[3 * i + 1] * h,
                    x1 - m.into[3 * k] * h, y1 - m.into[3 * k + 1] * h, x1, y1,
                )
            }
        }
        if (closed) sink.close()
    }

    fun centre(s: Stroke, sink: PathSink) = centre(s.points, s.size, s.straight, s.closed, sink)

    /** The middle line as many short pieces (x, y, radius), none further than [tolerance] from the curve. */
    fun flatten(p: FloatArray, count: Int, straight: Boolean, tolerance: Float, out: Floats) {
        if (count == 0) return
        out.add(p[0], p[1], p[2] / 2)
        if (straight || count < 3) {
            for (i in 1 until count) out.add(p[3 * i], p[3 * i + 1], p[3 * i + 2] / 2)
            return
        }
        val m = slopes(p, count, false)
        for (i in 0 until count - 1) {
            val a = 3 * i
            val b = a + 3
            val dx = p[b] - p[a]
            val dy = p[b + 1] - p[a + 1]
            val h = hypot(dx, dy)
            if (h < 1e-4f) { out.add(p[b], p[b + 1], p[b + 2] / 2); continue }
            val turn = angle(m.out[a], m.out[a + 1], dx, dy) + angle(dx, dy, m.into[b], m.into[b + 1])
            // The edge of a thick line needs more pieces in a bend than its middle.
            val r = max(p[a + 2], p[b + 2]) / 2
            val step = if (r <= 2 * tolerance) 0.8f else (2.8f * sqrt(tolerance / r)).coerceIn(0.12f, 0.8f)
            val swell = abs(m.out[a + 2] - m.into[b + 2]) * h
            val n = ceil(max(turn / step, sqrt((h * turn + swell) / (8 * tolerance)))).toInt().coerceIn(1, 32)
            for (k in 1..n) {
                if (k == n) { out.add(p[b], p[b + 1], p[b + 2] / 2); continue }
                val t = k / n.toFloat()
                val t2 = t * t
                val t3 = t2 * t
                val f0 = 2 * t3 - 3 * t2 + 1
                val f1 = (t3 - 2 * t2 + t) * h
                val f2 = 3 * t2 - 2 * t3
                val f3 = (t3 - t2) * h
                val lo = min(p[a + 2], p[b + 2])
                val hi = max(p[a + 2], p[b + 2])
                val w = f0 * p[a + 2] + f1 * m.out[a + 2] + f2 * p[b + 2] + f3 * m.into[b + 2]
                out.add(
                    f0 * p[a] + f1 * m.out[a] + f2 * p[b] + f3 * m.into[b],
                    f0 * p[a + 1] + f1 * m.out[a + 1] + f2 * p[b + 1] + f3 * m.into[b + 1],
                    w.coerceIn(lo * 0.9f, hi * 1.1f) / 2,
                )
            }
        }
    }

    private fun angle(ax: Float, ay: Float, bx: Float, by: Float): Float = abs(atan2(ax * by - ay * bx, ax * bx + ay * by))

    fun outline(s: Stroke, tolerance: Float): List<InkArea> = outline(s.points, s.size, s.straight, tolerance)

    /**
     * The area a stroke of changing thickness covers, in parts that all turn the same way: filled
     * together with the non-zero rule they give one clean shape without holes, however the line crosses itself.
     */
    fun outline(p: FloatArray, count: Int, straight: Boolean, tolerance: Float): List<InkArea> {
        val line = Floats(count * 9 + 9)
        flatten(p, count, straight, tolerance, line)
        val raw = line.data
        // Points on top of each other have no direction.
        var n = 0
        for (i in 0 until line.size / 3) {
            val x = raw[3 * i]
            val y = raw[3 * i + 1]
            val r = raw[3 * i + 2]
            if (n > 0 && hypot(x - raw[3 * n - 3], y - raw[3 * n - 2]) < 2e-3f) {
                raw[3 * n - 1] = max(raw[3 * n - 1], r)
                continue
            }
            raw[3 * n] = x; raw[3 * n + 1] = y; raw[3 * n + 2] = r
            n++
        }
        val out = ArrayList<InkArea>(4)
        if (n == 0) return out
        if (n == 1) { out += circle(raw[0], raw[1], raw[2], tolerance); return out }

        val dx = FloatArray(n - 1)
        val dy = FloatArray(n - 1)
        for (i in 0 until n - 1) {
            val ex = raw[3 * i + 3] - raw[3 * i]
            val ey = raw[3 * i + 4] - raw[3 * i + 1]
            val l = hypot(ex, ey)
            dx[i] = ex / l
            dy[i] = ey / l
        }
        // The line is cut into runs at corners; a disc covers each cut.
        val cut = BooleanArray(n)
        cut[0] = true
        cut[n - 1] = true
        for (i in 1 until n - 1) if (dx[i - 1] * dx[i] + dy[i - 1] * dy[i] < 0.94f) cut[i] = true

        // The direction across the line at point i, seen from segment s.
        fun nx(i: Int, s: Int): Float {
            if (cut[i]) return -dy[s]
            val sy = dy[i - 1] + dy[i]
            val sx = dx[i - 1] + dx[i]
            return -sy / hypot(sx, sy)
        }
        fun ny(i: Int, s: Int): Float {
            if (cut[i]) return dx[s]
            val sy = dy[i - 1] + dy[i]
            val sx = dx[i - 1] + dx[i]
            return sx / hypot(sx, sy)
        }
        // Where the line bends tighter than it is thick, its inner edge would fold back: cut there too.
        var again = true
        while (again) {
            again = false
            for (i in 0 until n - 1) {
                if (cut[i] && cut[i + 1]) continue
                val r0 = raw[3 * i + 2]
                val r1 = raw[3 * i + 5]
                val along = (raw[3 * i + 3] - raw[3 * i]) * dx[i] + (raw[3 * i + 4] - raw[3 * i + 1]) * dy[i]
                val side = (nx(i + 1, i) * r1 - nx(i, i) * r0) * dx[i] + (ny(i + 1, i) * r1 - ny(i, i) * r0) * dy[i]
                if (along + side <= 0f || along - side <= 0f) {
                    cut[i] = true
                    cut[i + 1] = true
                    again = true
                }
            }
        }
        var start = 0
        while (start < n - 1) {
            var end = start + 1
            while (!cut[end]) end++
            val m = end - start + 1
            val poly = FloatArray(m * 4)
            for (k in 0 until m) {
                val i = start + k
                val s = if (k < m - 1) i else i - 1
                val r = raw[3 * i + 2]
                val ox = nx(i, s) * r
                val oy = ny(i, s) * r
                poly[2 * k] = raw[3 * i] + ox
                poly[2 * k + 1] = raw[3 * i + 1] + oy
                val back = 2 * m - 1 - k
                poly[2 * back] = raw[3 * i] - ox
                poly[2 * back + 1] = raw[3 * i + 1] - oy
            }
            out += InkArea(poly, false)
            start = end
        }
        for (i in 0 until n) if (cut[i] && raw[3 * i + 2] > tolerance / 2) out += circle(raw[3 * i], raw[3 * i + 1], raw[3 * i + 2], tolerance)
        return out
    }

    /** A disc: the corners of a polygon around it, turning the same way as the runs of [outline]. */
    private fun circle(x: Float, y: Float, r: Float, tolerance: Float): InkArea {
        val n = if (r < 4 * tolerance) 6 else if (r < 40 * tolerance) 8 else 12
        val far = r / cos(PI / n)
        val out = FloatArray(2 * n)
        for (i in 0 until n) {
            val a = -2 * PI * i / n
            out[2 * i] = x + (far * cos(a)).toFloat()
            out[2 * i + 1] = y + (far * sin(a)).toFloat()
        }
        return InkArea(out, true)
    }

    /** Draws the areas with soft edges: the curve touches the middle of every side. */
    fun areas(list: List<InkArea>, sink: PathSink) {
        for (area in list) {
            val p = area.xy
            val n = p.size / 2
            if (area.ring) {
                sink.moveTo((p[0] + p[2 * n - 2]) / 2, (p[1] + p[2 * n - 1]) / 2)
                for (i in 0 until n) {
                    val k = (i + 1) % n
                    sink.quadTo(p[2 * i], p[2 * i + 1], (p[2 * i] + p[2 * k]) / 2, (p[2 * i + 1] + p[2 * k + 1]) / 2)
                }
            } else {
                edge(p, 0, n / 2, sink, true)
                edge(p, n / 2, n, sink, false)
            }
            sink.close()
        }
    }

    /** Points [from] until [to]: the first and the last are kept, the curve bends softly at those between. */
    private fun edge(p: FloatArray, from: Int, to: Int, sink: PathSink, start: Boolean) {
        if (start) sink.moveTo(p[2 * from], p[2 * from + 1]) else sink.lineTo(p[2 * from], p[2 * from + 1])
        for (i in from + 1 until to - 1) {
            val x = p[2 * i]
            val y = p[2 * i + 1]
            val last = i == to - 2
            sink.quadTo(x, y, if (last) p[2 * i + 2] else (x + p[2 * i + 2]) / 2, if (last) p[2 * i + 3] else (y + p[2 * i + 3]) / 2)
        }
        if (to - from == 2) sink.lineTo(p[2 * to - 2], p[2 * to - 1])
    }

    /** Leaves out points the line does not need: what is left stays within [tolerance] in place and thickness. */
    fun simplify(p: FloatArray, tolerance: Float): FloatArray {
        val n = p.size / 3
        if (n < 3) return p
        val keep = BooleanArray(n)
        keep[0] = true
        keep[n - 1] = true
        val stack = IntArray(2 * n)
        var top = 0
        stack[top++] = 0
        stack[top++] = n - 1
        while (top > 0) {
            val b = stack[--top]
            val a = stack[--top]
            if (b - a < 2) continue
            val ax = p[3 * a]
            val ay = p[3 * a + 1]
            val aw = p[3 * a + 2]
            val ex = p[3 * b] - ax
            val ey = p[3 * b + 1] - ay
            val ew = p[3 * b + 2] - aw
            val l2 = ex * ex + ey * ey
            var worst = -1f
            var at = -1
            for (i in a + 1 until b) {
                val px = p[3 * i] - ax
                val py = p[3 * i + 1] - ay
                val t = if (l2 < 1e-9f) 0f else ((px * ex + py * ey) / l2).coerceIn(0f, 1f)
                val d = hypot(px - t * ex, py - t * ey) + 0.5f * abs(p[3 * i + 2] - aw - t * ew)
                if (d > worst) { worst = d; at = i }
            }
            if (worst > tolerance) {
                keep[at] = true
                stack[top++] = a
                stack[top++] = at
                stack[top++] = at
                stack[top++] = b
            }
        }
        val out = Floats(3 * n)
        for (i in 0 until n) if (keep[i]) out.add(p[3 * i], p[3 * i + 1], p[3 * i + 2])
        return out.toArray()
    }
}
