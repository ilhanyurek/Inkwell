package com.office.core.ink

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** A clean shape: what a hand-drawn line was meant to be. */
class FoundShape(
    val kind: Kind,
    /** The corners, or points along a curve, as x, y pairs. */
    val xy: FloatArray,
) {
    enum class Kind { LINE, ARROW, POLYLINE, CURVE, TRIANGLE, RECTANGLE, POLYGON, ELLIPSE }

    val closed: Boolean get() = kind == Kind.TRIANGLE || kind == Kind.RECTANGLE || kind == Kind.POLYGON || kind == Kind.ELLIPSE
    val straight: Boolean get() = kind != Kind.CURVE && kind != Kind.ELLIPSE

    private fun span(offset: Int): Pair<Float, Float> {
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (i in offset until xy.size step 2) { lo = min(lo, xy[i]); hi = max(hi, xy[i]) }
        return lo to hi
    }

    val centerX: Float get() = span(0).let { (it.first + it.second) / 2 }
    val centerY: Float get() = span(1).let { (it.first + it.second) / 2 }

    fun transformed(t: Similarity): FoundShape {
        val out = FloatArray(xy.size)
        for (i in xy.indices step 2) {
            out[i] = t.x(xy[i], xy[i + 1])
            out[i + 1] = t.y(xy[i], xy[i + 1])
        }
        return FoundShape(kind, out)
    }

    /**
     * The shape after the pen that is still down moved from where it was found to ([toX], [toY]): the end of a line
     * follows the pen, other shapes grow and turn around their middle.
     */
    fun follow(fromX: Float, fromY: Float, toX: Float, toY: Float): FoundShape {
        if (kind == Kind.LINE || kind == Kind.ARROW) {
            val line = line(xy[0], xy[1], xy[2] + toX - fromX, xy[3] + toY - fromY)
            return if (kind == Kind.ARROW) arrow(line.xy[0], line.xy[1], line.xy[2], line.xy[3]) else line
        }
        val cx = centerX
        val cy = centerY
        val d0 = hypot(fromX - cx, fromY - cy)
        val d1 = hypot(toX - cx, toY - cy)
        if (d0 < 3f) return transformed(Similarity.move(toX - fromX, toY - fromY))
        var turn = atan2(toY - cy, toX - cx) - atan2(fromY - cy, fromX - cx)
        if (turn > PI) turn -= (2 * PI).toFloat()
        if (turn < -PI) turn += (2 * PI).toFloat()
        // A small turn is the hand, not a wish.
        val dead = 0.14f
        turn = if (abs(turn) < dead) 0f else if (turn > 0) turn - dead else turn + dead
        return transformed(Similarity.about(cx, cy, (d1 / d0).coerceAtLeast(0.05f), turn))
    }

    fun stroke(pen: Pen, color: Int, width: Float, dash: Dash = Dash.SOLID, fill: Int? = null): Stroke {
        val n = xy.size / 2
        val p = FloatArray(3 * n)
        for (i in 0 until n) {
            p[3 * i] = xy[2 * i]
            p[3 * i + 1] = xy[2 * i + 1]
            p[3 * i + 2] = width
        }
        return Stroke(pen, color, width, p, straight = straight, closed = closed, dash = dash, fill = if (closed) fill else null)
    }

    companion object {
        /** A line that becomes level, upright or diagonal when it nearly is. */
        fun line(x1: Float, y1: Float, x2: Float, y2: Float): FoundShape {
            val dx = x2 - x1
            val dy = y2 - y1
            val eighth = (PI / 4).toFloat()
            val a = atan2(dy, dx)
            val k = (a / eighth).roundToInt()
            val near = if (k % 2 == 0) 0.07f else 0.045f
            if (abs(a - k * eighth) > near) return FoundShape(Kind.LINE, floatArrayOf(x1, y1, x2, y2))
            val l = hypot(dx, dy)
            return when (((k % 8) + 8) % 8) {
                0, 4 -> FoundShape(Kind.LINE, floatArrayOf(x1, y1, x2, y1))
                2, 6 -> FoundShape(Kind.LINE, floatArrayOf(x1, y1, x1, y2))
                else -> FoundShape(Kind.LINE, floatArrayOf(x1, y1, x1 + l * cos(k * eighth), y1 + l * sin(k * eighth)))
            }
        }

        /** An arrow drawn in one line: along the shaft, then out to each side of the head. */
        fun arrow(x1: Float, y1: Float, x2: Float, y2: Float): FoundShape {
            val l = hypot(x2 - x1, y2 - y1)
            val head = min(l * 0.4f, 6f + l * 0.1f)
            val back = atan2(y1 - y2, x1 - x2)
            val spread = 0.52f
            val ax = x2 + head * cos(back + spread)
            val ay = y2 + head * sin(back + spread)
            val bx = x2 + head * cos(back - spread)
            val by = y2 + head * sin(back - spread)
            return FoundShape(Kind.ARROW, floatArrayOf(x1, y1, x2, y2, ax, ay, x2, y2, bx, by))
        }

        fun rectangle(l: Float, t: Float, r: Float, b: Float) = FoundShape(Kind.RECTANGLE, floatArrayOf(l, t, r, t, r, b, l, b))

        fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float, angle: Float = 0f): FoundShape {
            val n = 48
            val c = cos(angle)
            val s = sin(angle)
            val out = FloatArray(2 * n)
            for (i in 0 until n) {
                val a = 2 * PI * i / n
                val u = rx * cos(a).toFloat()
                val v = ry * sin(a).toFloat()
                out[2 * i] = cx + u * c - v * s
                out[2 * i + 1] = cy + u * s + v * c
            }
            return FoundShape(Kind.ELLIPSE, out)
        }
    }
}

/**
 * Finds the shape a hand-drawn line was meant to be: lines, arrows, rectangles, triangles, other polygons, circles,
 * ellipses, joined lines and simple curves. What does not look like any of them is left alone.
 */
object ShapeFinder {

    private const val N = 128
    private const val TAU = (2 * PI).toFloat()

    /** @param track x, y and a third number per point; [dpPerPt] tells how large it looks on the screen. */
    fun find(track: FloatArray, dpPerPt: Float): FoundShape? {
        val raw = settle(track, 3f / dpPerPt)
        val length = length(raw, false)
        if (raw.size < 4 || length * dpPerPt < 14f) return null
        val p = smooth(resample(raw, N, false), false)
        val sx = raw[0]
        val sy = raw[1]
        val ex = raw[raw.size - 2]
        val ey = raw[raw.size - 1]
        val chord = hypot(ex - sx, ey - sy)

        if (chord > 0.88f * length || (chord > 0.8f * length && chord * dpPerPt < 60f)) {
            var worst = 0f
            for (i in 0 until N) worst = max(worst, distance(p[2 * i], p[2 * i + 1], sx, sy, ex, ey))
            if (worst <= max(0.06f * chord, 3f / dpPerPt)) return FoundShape.line(sx, sy, ex, ey)
        }
        return closed(p, length) ?: open(p, length, dpPerPt)
    }

    /** The pen rests where it touches down and where it is held: those crumbs are not part of the shape. */
    private fun settle(track: FloatArray, near: Float): FloatArray {
        val n = track.size / 3
        if (n == 0) return FloatArray(0)
        val lx = track[3 * n - 3]
        val ly = track[3 * n - 2]
        var end = n - 1
        while (end > 0 && hypot(track[3 * end - 3] - lx, track[3 * end - 2] - ly) < near) end--
        var start = 0
        while (start < end && hypot(track[3 * start + 3] - track[0], track[3 * start + 4] - track[1]) < near) start++
        val out = Floats(2 * n + 4)
        out.add(track[0], track[1])
        for (i in start + 1 until end) out.add(track[3 * i], track[3 * i + 1])
        if (end > 0) out.add(lx, ly)
        return out.toArray()
    }

    // Closed shapes

    private fun closed(p: FloatArray, length: Float): FoundShape? {
        // The ends of the line may cross or miss each other a little.
        val reach = N / 5
        var best = Float.MAX_VALUE
        var from = 0
        var to = N - 1
        for (i in 0 until reach) for (j in N - reach until N) {
            val d = hypot(p[2 * i] - p[2 * j], p[2 * i + 1] - p[2 * j + 1])
            if (d < best - 1e-4f) { best = d; from = i; to = j }
        }
        val gap = hypot(p[0] - p[2 * N - 2], p[1] - p[2 * N - 1])
        if (gap > 0.15f * length && best > 0.03f * length) return null
        if (best > 0.03f * length) { from = 0; to = N - 1 }
        val loop = resample(p.copyOfRange(2 * from, 2 * to + 2), N, true)
        val round = length(loop, true)

        var area = 0f
        var cx = 0f
        var cy = 0f
        for (i in 0 until N) {
            val k = (i + 1) % N
            val cross = loop[2 * i] * loop[2 * k + 1] - loop[2 * k] * loop[2 * i + 1]
            area += cross
            cx += (loop[2 * i] + loop[2 * k]) * cross
            cy += (loop[2 * i + 1] + loop[2 * k + 1]) * cross
        }
        area /= 2
        if (abs(area) < 0.012f * round * round) return null
        cx /= 6 * area
        cy /= 6 * area
        val size = size(loop)

        var corners = corners(loop, true, 0.05f * size, cx, cy)
        var polygon = if (corners.size in 3..12) fit(loop, corners) else null
        var polygonError = polygon?.let { error(loop, it, true) / size } ?: 1f
        // A corner that can be left out with little harm came from the ends of the line, or from a slip of the hand.
        while (polygon != null && corners.size > 3) {
            val fewer = corners.indices.map { j -> corners.filterIndexed { i, _ -> i != j }.toIntArray() }
                .map { it to fit(loop, it) }.minBy { error(loop, it.second, true) }
            val e = error(loop, fewer.second, true) / size
            if (e > 0.04f || e > max(0.017f, polygonError + 0.0045f)) break
            corners = fewer.first
            polygon = fewer.second
            polygonError = e
        }
        val n = corners.size
        val sharp = if (polygon != null) sharpness(loop, corners, true) else 0f
        val ellipse = momentsEllipse(loop, area, cx, cy)
        val ellipseError = ellipse?.let { ellipseError(loop, cx, cy, it) / size } ?: 1f

        // Circles are drawn far more often than hexagons, so those have to be clear.
        val isPolygon = polygon != null && polygonError < 0.04f && ellipseError > 0.0145f && when {
            n > 6 -> sharp > 0.8f && ellipseError > 0.035f
            n > 4 -> sharp > 0.8f && polygonError < 0.5f * ellipseError
            sharp > 0.78f -> polygonError < 0.9f * ellipseError
            sharp > 0.55f -> ellipseError > 1.8f * polygonError && ellipseError > 0.022f
            else -> ellipseError > 0.05f && ellipseError > 2.5f * polygonError
        }
        if (isPolygon) return tidy(polygon!!)
        if (ellipse != null && ellipseError < 0.045f) {
            var (rx, ry, angle) = ellipse
            if (min(rx, ry) / max(rx, ry) > 0.84f) {
                val r = sqrt(rx * ry)
                return FoundShape.ellipse(cx, cy, r, r)
            }
            val quarter = (PI / 2).toFloat()
            val k = (angle / quarter).roundToInt()
            if (abs(angle - k * quarter) < 0.2f) angle = k * quarter
            return FoundShape.ellipse(cx, cy, rx, ry, angle)
        }
        return null
    }

    /** The ellipse with the same middle, area and lean as the loop: half axes and angle. */
    private fun momentsEllipse(p: FloatArray, area: Float, cx: Float, cy: Float): Triple<Float, Float, Float>? {
        var xx = 0f
        var yy = 0f
        var xy = 0f
        for (i in 0 until N) {
            val k = (i + 1) % N
            val x0 = p[2 * i] - cx
            val y0 = p[2 * i + 1] - cy
            val x1 = p[2 * k] - cx
            val y1 = p[2 * k + 1] - cy
            val c = x0 * y1 - x1 * y0
            xx += c * (x0 * x0 + x0 * x1 + x1 * x1)
            yy += c * (y0 * y0 + y0 * y1 + y1 * y1)
            xy += c * (x0 * y1 + 2 * x0 * y0 + 2 * x1 * y1 + x1 * y0)
        }
        xx /= 12 * area
        yy /= 12 * area
        xy /= 24 * area
        val mid = (xx + yy) / 2
        val off = sqrt((xx - yy) * (xx - yy) / 4 + xy * xy)
        val a2 = mid + off
        val b2 = mid - off
        if (b2 <= 0f) return null
        return Triple(2 * sqrt(a2), 2 * sqrt(b2), atan2(2 * xy, xx - yy) / 2)
    }

    private fun ellipseError(p: FloatArray, cx: Float, cy: Float, e: Triple<Float, Float, Float>): Float {
        val c = cos(e.third)
        val s = sin(e.third)
        var sum = 0f
        for (i in 0 until N) {
            val dx = p[2 * i] - cx
            val dy = p[2 * i + 1] - cy
            val u = (dx * c + dy * s) / e.first
            val v = (-dx * s + dy * c) / e.second
            val rho = hypot(u, v)
            sum += if (rho < 1e-3f) e.second else hypot(dx, dy) * abs(1 - 1 / rho)
        }
        return sum / N
    }

    // Open shapes

    private fun open(p: FloatArray, length: Float, dpPerPt: Float): FoundShape? {
        arrow(p, length)?.let { return it }
        val size = size(p)
        // The control points of one bend or an S.
        val c = bezier(p)
        val curve = FloatArray(2 * 33)
        for (i in 0..32) {
            val t = i / 32f
            curve[2 * i] = cubic(c, 0, t)
            curve[2 * i + 1] = cubic(c, 1, t)
        }
        val curveError = error(p, curve, false)
        val corners = corners(p, false, 0.045f * size, 0f, 0f)
        if (corners.size in 3..8) {
            val xy = FloatArray(2 * corners.size) { p[2 * corners[it / 2] + it % 2] }
            val e = error(p, xy, false)
            if (e < 0.03f * size && e < 0.8f * curveError && sharpness(p, corners, false) > 0.66f) return FoundShape(FoundShape.Kind.POLYLINE, level(xy))
        }
        return if (curveError <= max(0.022f * size, 1.2f / dpPerPt)) FoundShape(FoundShape.Kind.CURVE, curve) else null
    }

    /** A shaft with a head on its end, drawn without lifting the pen. */
    private fun arrow(p: FloatArray, length: Float): FoundShape? {
        // The tip is where the line first comes back after going as far as it will from its start.
        val sx = p[0]
        val sy = p[1]
        var tip = 0
        var far = 0f
        for (i in 0 until N) {
            val d = hypot(p[2 * i] - sx, p[2 * i + 1] - sy)
            if (d > far * 1.001f) { far = d; tip = i }
        }
        // Coming back to the tip between the two sides can go a hair further than the first time.
        for (i in N / 3 until tip) {
            val d = hypot(p[2 * i] - p[2 * tip], p[2 * i + 1] - p[2 * tip + 1])
            if (d < 0.05f * far && hypot(p[2 * i] - sx, p[2 * i + 1] - sy) > 0.95f * far) { tip = i; break }
        }
        if (tip < N * 0.4f || tip > N * 0.93f) return null
        val tx = p[2 * tip]
        val ty = p[2 * tip + 1]
        val shaft = hypot(tx - sx, ty - sy)
        for (i in 0..tip) if (distance(p[2 * i], p[2 * i + 1], sx, sy, tx, ty) > 0.07f * shaft) return null
        // Behind the tip the line has to go to both sides, and not far.
        val ux = (tx - sx) / shaft
        val uy = (ty - sy) / shaft
        var left = 0f
        var right = 0f
        var back = 0f
        for (i in tip until N) {
            val dx = p[2 * i] - tx
            val dy = p[2 * i + 1] - ty
            val along = dx * ux + dy * uy
            val side = -dx * uy + dy * ux
            left = min(left, side)
            right = max(right, side)
            back = min(back, along)
            if (along > 0.12f * shaft) return null
        }
        val tail = length * (N - 1 - tip) / (N - 1)
        if (-left < 0.04f * shaft || right < 0.04f * shaft) return null
        if (-back < 0.04f * shaft || -back > 0.6f * shaft || right - left > 0.9f * shaft) return null
        if (tail > 2.2f * shaft) return null
        val line = FoundShape.line(sx, sy, tx, ty)
        return FoundShape.arrow(line.xy[0], line.xy[1], line.xy[2], line.xy[3])
    }

    /** One cubic curve with the same ends, as close to the points as it gets: eight numbers. */
    private fun bezier(p: FloatArray): FloatArray {
        val n = p.size / 2
        val t = FloatArray(n) { it / (n - 1f) }
        val c = FloatArray(8)
        c[0] = p[0]; c[1] = p[1]; c[6] = p[2 * n - 2]; c[7] = p[2 * n - 1]
        repeat(6) {
            var a11 = 0f; var a12 = 0f; var a22 = 0f
            val b1 = FloatArray(2)
            val b2 = FloatArray(2)
            for (i in 0 until n) {
                val u = 1 - t[i]
                val f0 = u * u * u
                val f1 = 3 * u * u * t[i]
                val f2 = 3 * u * t[i] * t[i]
                val f3 = t[i] * t[i] * t[i]
                a11 += f1 * f1; a12 += f1 * f2; a22 += f2 * f2
                for (d in 0..1) {
                    val r = p[2 * i + d] - f0 * c[d] - f3 * c[6 + d]
                    b1[d] += f1 * r
                    b2[d] += f2 * r
                }
            }
            val det = a11 * a22 - a12 * a12
            if (abs(det) < 1e-9f) return c
            for (d in 0..1) {
                c[2 + d] = (b1[d] * a22 - b2[d] * a12) / det
                c[4 + d] = (b2[d] * a11 - b1[d] * a12) / det
            }
            // Move each point to the nearest place on the new curve.
            for (i in 1 until n - 1) {
                val x = cubic(c, 0, t[i]) - p[2 * i]
                val y = cubic(c, 1, t[i]) - p[2 * i + 1]
                val dx = cubicSlope(c, 0, t[i])
                val dy = cubicSlope(c, 1, t[i])
                val l = dx * dx + dy * dy
                if (l > 1e-9f) t[i] = (t[i] - (x * dx + y * dy) / l).coerceIn(0f, 1f)
            }
        }
        return c
    }

    private fun cubic(c: FloatArray, d: Int, t: Float): Float {
        val u = 1 - t
        return u * u * u * c[d] + 3 * u * u * t * c[2 + d] + 3 * u * t * t * c[4 + d] + t * t * t * c[6 + d]
    }

    private fun cubicSlope(c: FloatArray, d: Int, t: Float): Float {
        val u = 1 - t
        return 3 * u * u * (c[2 + d] - c[d]) + 6 * u * t * (c[4 + d] - c[2 + d]) + 3 * t * t * (c[6 + d] - c[4 + d])
    }

    // Corners

    /** The points where the line turns, as positions in [p]. */
    private fun corners(p: FloatArray, closed: Boolean, tolerance: Float, cx: Float, cy: Float): IntArray {
        val n = p.size / 2
        val keep = BooleanArray(n)
        fun split(a: Int, b: Int) {
            // b may lie past the end of a loop.
            if (b - a < 2) return
            val ax = p[2 * (a % n)]
            val ay = p[2 * (a % n) + 1]
            val bx = p[2 * (b % n)]
            val by = p[2 * (b % n) + 1]
            var worst = 0f
            var at = -1
            for (i in a + 1 until b) {
                val d = distance(p[2 * (i % n)], p[2 * (i % n) + 1], ax, ay, bx, by)
                if (d > worst) { worst = d; at = i }
            }
            if (worst > tolerance) {
                keep[at % n] = true
                split(a, at)
                split(at, b)
            }
        }
        if (closed) {
            var first = 0
            var far = -1f
            for (i in 0 until n) {
                val d = hypot(p[2 * i] - cx, p[2 * i + 1] - cy)
                if (d > far) { far = d; first = i }
            }
            var second = first
            far = -1f
            for (i in 0 until n) {
                val d = hypot(p[2 * i] - p[2 * first], p[2 * i + 1] - p[2 * first + 1])
                if (d > far) { far = d; second = i }
            }
            keep[first] = true
            keep[second] = true
            val b = if (second > first) second else second + n
            split(first, b)
            split(b, first + n)
        } else {
            keep[0] = true
            keep[n - 1] = true
            split(0, n - 1)
        }
        var found = (0 until n).filter { keep[it] }.toMutableList()

        // Corners right beside each other are one corner; the sharper one stays.
        val near = if (closed) n / 18 else n / 22
        var i = 0
        while (found.size > (if (closed) 3 else 2) && i < found.size) {
            val k = if (i + 1 < found.size) i + 1 else if (closed) 0 else break
            val steps = (found[k] - found[i] + n) % n
            if (steps <= near) {
                val drop = when {
                    !closed && i == 0 -> k
                    !closed && k == found.size - 1 -> i
                    bend(p, found[i], closed) >= bend(p, found[k], closed) -> k
                    else -> i
                }
                found.removeAt(drop)
                i = 0
            } else {
                i++
            }
        }
        // A corner where the line goes nearly straight on is none.
        while (true) {
            val m = found.size
            if (m <= (if (closed) 3 else 2)) break
            var weakest = -1
            var least = 0.38f
            for (j in 0 until m) {
                if (!closed && (j == 0 || j == m - 1)) continue
                val turn = abs(turn(p, found[(j + m - 1) % m], found[j], found[(j + 1) % m]))
                if (turn < least) { least = turn; weakest = j }
            }
            if (weakest < 0) break
            found.removeAt(weakest)
        }
        return found.toIntArray()
    }

    /** How much the line turns right around point [i]. */
    private fun bend(p: FloatArray, i: Int, closed: Boolean): Float {
        val n = p.size / 2
        val k = n / 24
        val a = if (closed) (i - k + n) % n else max(0, i - k)
        val b = if (closed) (i + k) % n else min(n - 1, i + k)
        return abs(turn(p, a, i, b))
    }

    private fun turn(p: FloatArray, a: Int, b: Int, c: Int): Float {
        val ux = p[2 * b] - p[2 * a]
        val uy = p[2 * b + 1] - p[2 * a + 1]
        val vx = p[2 * c] - p[2 * b]
        val vy = p[2 * c + 1] - p[2 * b + 1]
        return atan2(ux * vy - uy * vx, ux * vx + uy * vy)
    }

    /** 1 when the line turns only at its corners, less the more it bends between them. */
    private fun sharpness(p: FloatArray, corners: IntArray, closed: Boolean): Float {
        val n = p.size / 2
        val m = corners.size
        val step = 2
        val half = max(3, n / 26)
        fun heading(i: Int): Pair<Float, Float> {
            val a = if (closed) (i - step + n) % n else (i - step).coerceIn(0, n - 1)
            val b = if (closed) (i + step) % n else (i + step).coerceIn(0, n - 1)
            return (p[2 * b] - p[2 * a]) to (p[2 * b + 1] - p[2 * a + 1])
        }
        var got = 0f
        var want = 0f
        for (j in 0 until m) {
            if (!closed && (j == 0 || j == m - 1)) continue
            val full = turn(p, corners[(j + m - 1) % m], corners[j], corners[(j + 1) % m])
            val a = heading(if (closed) (corners[j] - half + n) % n else max(0, corners[j] - half))
            val b = heading(if (closed) (corners[j] + half) % n else min(n - 1, corners[j] + half))
            val near = atan2(a.first * b.second - a.second * b.first, a.first * b.first + a.second * b.second)
            got += if (near * full > 0) min(abs(near), abs(full)) else 0f
            want += abs(full)
        }
        return if (want < 1e-3f) 0f else got / want
    }

    /** Better corners: where the straight parts between them, continued, meet. */
    private fun fit(p: FloatArray, corners: IntArray): FloatArray {
        val n = p.size / 2
        val m = corners.size
        // Each side as a point on it and its direction.
        val side = Array(m) { j ->
            val a = corners[j]
            val b = corners[(j + 1) % m].let { if (it <= a) it + n else it }
            val skip = (b - a) / 6
            var sx = 0f; var sy = 0f
            var count = 0
            for (i in a + skip..b - skip) { sx += p[2 * (i % n)]; sy += p[2 * (i % n) + 1]; count++ }
            sx /= count; sy /= count
            var xx = 0f; var yy = 0f; var xy = 0f
            for (i in a + skip..b - skip) {
                val dx = p[2 * (i % n)] - sx
                val dy = p[2 * (i % n) + 1] - sy
                xx += dx * dx; yy += dy * dy; xy += dx * dy
            }
            val angle = atan2(2 * xy, xx - yy) / 2
            floatArrayOf(sx, sy, cos(angle), sin(angle))
        }
        val size = size(p)
        val out = FloatArray(2 * m)
        for (j in 0 until m) {
            val a = side[(j + m - 1) % m]
            val b = side[j]
            val x = p[2 * corners[j]]
            val y = p[2 * corners[j] + 1]
            out[2 * j] = x
            out[2 * j + 1] = y
            val det = a[2] * b[3] - a[3] * b[2]
            if (abs(det) < 0.2f) continue
            val t = ((b[0] - a[0]) * b[3] - (b[1] - a[1]) * b[2]) / det
            val ix = a[0] + t * a[2]
            val iy = a[1] + t * a[3]
            if (hypot(ix - x, iy - y) < 0.12f * size) { out[2 * j] = ix; out[2 * j + 1] = iy }
        }
        return out
    }

    // Tidying up

    private fun tidy(xy: FloatArray): FoundShape {
        val n = xy.size / 2
        if (n == 4) rectangle(xy)?.let { return it }
        if (n == 3) return FoundShape(FoundShape.Kind.TRIANGLE, triangle(align(xy)))
        if (n in 5..8) regular(xy)?.let { return it }
        return FoundShape(FoundShape.Kind.POLYGON, align(xy))
    }

    private fun rectangle(xy: FloatArray): FoundShape? {
        var c4 = 0f
        var s4 = 0f
        for (i in 0..3) {
            val turn = turn(xy, (i + 3) % 4, i, (i + 1) % 4)
            if (abs(abs(turn) - PI.toFloat() / 2) > 0.33f) return null
            val dx = xy[2 * ((i + 1) % 4)] - xy[2 * i]
            val dy = xy[2 * ((i + 1) % 4) + 1] - xy[2 * i + 1]
            val a = atan2(dy, dx)
            val l = hypot(dx, dy)
            c4 += l * cos(4 * a)
            s4 += l * sin(4 * a)
        }
        var angle = atan2(s4, c4) / 4
        val eighth = (PI / 4).toFloat()
        if (abs(angle) < 0.17f) angle = 0f
        if (abs(angle) > eighth - 0.13f) angle = eighth
        val cx = (xy[0] + xy[2] + xy[4] + xy[6]) / 4
        val cy = (xy[1] + xy[3] + xy[5] + xy[7]) / 4
        val c = cos(angle)
        val s = sin(angle)
        // Every corner tells half the width and half the height.
        var hw = 0f
        var hh = 0f
        for (i in 0..3) {
            val dx = xy[2 * i] - cx
            val dy = xy[2 * i + 1] - cy
            hw += abs(dx * c + dy * s) / 4
            hh += abs(-dx * s + dy * c) / 4
        }
        if (min(hw, hh) / max(hw, hh) > 0.87f) { hw = (hw + hh) / 2; hh = hw }
        val out = FloatArray(8)
        val sx = floatArrayOf(-hw, hw, hw, -hw)
        val sy = floatArrayOf(-hh, -hh, hh, hh)
        for (i in 0..3) {
            out[2 * i] = cx + sx[i] * c - sy[i] * s
            out[2 * i + 1] = cy + sx[i] * s + sy[i] * c
        }
        return FoundShape(FoundShape.Kind.RECTANGLE, out)
    }

    /** Turns the whole shape a little when one of its sides is nearly level or upright. */
    private fun align(xy: FloatArray): FloatArray {
        val n = xy.size / 2
        val quarter = (PI / 2).toFloat()
        var fix = 0f
        var longest = 0f
        for (i in 0 until n) {
            val k = (i + 1) % n
            val dx = xy[2 * k] - xy[2 * i]
            val dy = xy[2 * k + 1] - xy[2 * i + 1]
            val a = atan2(dy, dx)
            val off = a - (a / quarter).roundToInt() * quarter
            val l = hypot(dx, dy)
            if (abs(off) < 0.14f && l > longest) { longest = l; fix = -off }
        }
        if (fix == 0f) return xy
        var cx = 0f
        var cy = 0f
        for (i in 0 until n) { cx += xy[2 * i] / n; cy += xy[2 * i + 1] / n }
        return FoundShape(FoundShape.Kind.POLYGON, xy).transformed(Similarity.about(cx, cy, 1f, fix)).xy
    }

    /** Makes a nearly right angle right, or two nearly equal sides equal. */
    private fun triangle(xy: FloatArray): FloatArray {
        val out = xy.copyOf()
        fun len(a: Int, b: Int) = hypot(xy[2 * a] - xy[2 * b], xy[2 * a + 1] - xy[2 * b + 1])
        for (i in 0..2) {
            val a = (i + 1) % 3
            val b = (i + 2) % 3
            val ux = xy[2 * a] - xy[2 * i]
            val uy = xy[2 * a + 1] - xy[2 * i + 1]
            val vx = xy[2 * b] - xy[2 * i]
            val vy = xy[2 * b + 1] - xy[2 * i + 1]
            val angle = abs(atan2(ux * vy - uy * vx, ux * vx + uy * vy))
            if (abs(angle - PI.toFloat() / 2) < 0.13f) {
                // The longer of the two sides keeps its direction.
                val (keep, move) = if (hypot(ux, uy) >= hypot(vx, vy)) a to b else b to a
                val kx = xy[2 * keep] - xy[2 * i]
                val ky = xy[2 * keep + 1] - xy[2 * i + 1]
                val l = hypot(kx, ky)
                val mx = xy[2 * move] - xy[2 * i]
                val my = xy[2 * move + 1] - xy[2 * i + 1]
                val h = (-mx * ky + my * kx) / l
                out[2 * move] = xy[2 * i] - ky / l * h
                out[2 * move + 1] = xy[2 * i + 1] + kx / l * h
                return out
            }
        }
        for (i in 0..2) {
            val a = (i + 1) % 3
            val b = (i + 2) % 3
            val la = len(i, a)
            val lb = len(i, b)
            if (abs(la - lb) < 0.1f * max(la, lb)) {
                val mx = (xy[2 * a] + xy[2 * b]) / 2
                val my = (xy[2 * a + 1] + xy[2 * b + 1]) / 2
                val ex = xy[2 * b] - xy[2 * a]
                val ey = xy[2 * b + 1] - xy[2 * a + 1]
                val l = hypot(ex, ey)
                val h = ((xy[2 * i] - mx) * -ey + (xy[2 * i + 1] - my) * ex) / l
                out[2 * i] = mx - ey / l * h
                out[2 * i + 1] = my + ex / l * h
                return out
            }
        }
        return out
    }

    /** A pentagon, hexagon and so on with equal sides, when it nearly has them. */
    private fun regular(xy: FloatArray): FoundShape? {
        val n = xy.size / 2
        var cx = 0f
        var cy = 0f
        for (i in 0 until n) { cx += xy[2 * i] / n; cy += xy[2 * i + 1] / n }
        val radii = FloatArray(n) { hypot(xy[2 * it] - cx, xy[2 * it + 1] - cy) }
        val r = radii.average().toFloat()
        if (radii.any { abs(it - r) > 0.17f * r }) return null
        val step = TAU / n
        val way = if (turn(xy, 0, 1, 2) > 0) 1f else -1f
        var c = 0f
        var s = 0f
        for (i in 0 until n) {
            val a = atan2(xy[2 * i + 1] - cy, xy[2 * i] - cx) - way * i * step
            c += cos(a); s += sin(a)
        }
        // Corners that are not evenly spread around do not agree on where the first one is.
        if (hypot(c, s) / n < cos(step * 0.22f)) return null
        val a0 = atan2(s, c)
        val out = FloatArray(2 * n)
        for (i in 0 until n) {
            out[2 * i] = cx + r * cos(a0 + way * i * step)
            out[2 * i + 1] = cy + r * sin(a0 + way * i * step)
        }
        return FoundShape(FoundShape.Kind.POLYGON, align(out))
    }

    /** Joined lines: the sides that are nearly level or upright become so. */
    private fun level(xy: FloatArray): FloatArray {
        val out = xy.copyOf()
        for (i in 1 until xy.size / 2) {
            val dx = xy[2 * i] - xy[2 * i - 2]
            val dy = xy[2 * i + 1] - xy[2 * i - 1]
            out[2 * i] = out[2 * i - 2] + dx
            out[2 * i + 1] = out[2 * i - 1] + dy
            if (abs(dy) < 0.12f * abs(dx)) out[2 * i + 1] = out[2 * i - 1]
            if (abs(dx) < 0.12f * abs(dy)) out[2 * i] = out[2 * i - 2]
        }
        return out
    }

    // Basics

    private fun size(p: FloatArray): Float {
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in p.indices step 2) {
            l = min(l, p[i]); r = max(r, p[i])
            t = min(t, p[i + 1]); b = max(b, p[i + 1])
        }
        return max(max(r - l, b - t), 1e-3f)
    }

    private fun length(p: FloatArray, closed: Boolean): Float {
        var sum = 0f
        for (i in 2 until p.size step 2) sum += hypot(p[i] - p[i - 2], p[i + 1] - p[i - 1])
        if (closed && p.size >= 4) sum += hypot(p[0] - p[p.size - 2], p[1] - p[p.size - 1])
        return sum
    }

    /** [n] points at equal distances along the line; a closed one ends one step before its start. */
    private fun resample(p: FloatArray, n: Int, closed: Boolean): FloatArray {
        val src = if (closed) p + floatArrayOf(p[0], p[1]) else p
        val step = length(src, false) / (if (closed) n else n - 1)
        val out = FloatArray(2 * n)
        out[0] = src[0]
        out[1] = src[1]
        var k = 1
        var walked = 0f
        var i = 2
        while (i < src.size && k < n) {
            val dx = src[i] - src[i - 2]
            val dy = src[i + 1] - src[i - 1]
            val l = hypot(dx, dy)
            while (k < n && l > 0f && walked + l >= k * step) {
                val t = (k * step - walked) / l
                out[2 * k] = src[i - 2] + dx * t
                out[2 * k + 1] = src[i - 1] + dy * t
                k++
            }
            walked += l
            i += 2
        }
        while (k < n) { out[2 * k] = src[src.size - 2]; out[2 * k + 1] = src[src.size - 1]; k++ }
        return out
    }

    private fun smooth(p: FloatArray, closed: Boolean): FloatArray {
        var a = p
        val n = p.size / 2
        repeat(2) {
            val b = a.copyOf()
            for (i in 0 until n) {
                if (!closed && (i == 0 || i == n - 1)) continue
                val l = (i + n - 1) % n
                val r = (i + 1) % n
                b[2 * i] = (a[2 * l] + 2 * a[2 * i] + a[2 * r]) / 4
                b[2 * i + 1] = (a[2 * l + 1] + 2 * a[2 * i + 1] + a[2 * r + 1]) / 4
            }
            a = b
        }
        return a
    }

    /** The mean distance of the points to the sides of a shape. */
    private fun error(p: FloatArray, shape: FloatArray, closed: Boolean): Float {
        val m = shape.size / 2
        var sum = 0f
        for (i in 0 until p.size / 2) {
            var best = Float.MAX_VALUE
            for (j in 0 until if (closed) m else m - 1) {
                val k = (j + 1) % m
                best = min(best, distance(p[2 * i], p[2 * i + 1], shape[2 * j], shape[2 * j + 1], shape[2 * k], shape[2 * k + 1]))
            }
            sum += best
        }
        return sum / (p.size / 2)
    }

    private fun distance(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float = InkEdit.distance(px, py, ax, ay, bx, by)
}
