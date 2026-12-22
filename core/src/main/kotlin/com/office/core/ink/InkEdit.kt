package com.office.core.ink

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Erasing, selecting and straightening what is on a page. */
object InkEdit {

    /** The distance from a point to the line between a and b. */
    fun distance(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val l = dx * dx + dy * dy
        val t = if (l < 1e-12f) 0f else (((px - ax) * dx + (py - ay) * dy) / l).coerceIn(0f, 1f)
        return hypot(px - ax - t * dx, py - ay - t * dy)
    }

    /** Whether the point is inside the shape whose corners are the [n] x, y pairs of [xy], [stride] numbers apart. */
    fun inside(x: Float, y: Float, xy: FloatArray, n: Int = xy.size / 2, stride: Int = 2): Boolean {
        var within = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = xy[stride * i]
            val yi = xy[stride * i + 1]
            val xj = xy[stride * j]
            val yj = xy[stride * j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) within = !within
            j = i
        }
        return within
    }

    /** Whether something round of [radius], moved from a to b, touches the item. */
    fun touches(item: InkItem, ax: Float, ay: Float, bx: Float, by: Float, radius: Float): Boolean {
        val swept = InkBox(min(ax, bx) - radius, min(ay, by) - radius, max(ax, bx) + radius, max(ay, by) + radius)
        if (!item.bounds.intersects(swept)) return false
        if (item is PlacedItem) {
            val steps = (hypot(bx - ax, by - ay) / 4f).toInt().coerceIn(1, 64)
            return (0..steps).any { item.hit(ax + (bx - ax) * it / steps, ay + (by - ay) * it / steps, radius) }
        }
        val s = item as Stroke
        if (s.fill != null && s.closed && (inside(ax, ay, s.points, s.size, 3) || inside(bx, by, s.points, s.size, 3))) return true
        if (s.size == 1) return distance(s.x(0), s.y(0), ax, ay, bx, by) <= radius + s.w(0) / 2
        val sides = if (s.closed) s.size else s.size - 1
        for (i in 0 until sides) {
            val k = (i + 1) % s.size
            val reach = radius + max(s.w(i), s.w(k)) / 2
            if (max(s.x(i), s.x(k)) + reach < swept.left || min(s.x(i), s.x(k)) - reach > swept.right) continue
            if (max(s.y(i), s.y(k)) + reach < swept.top || min(s.y(i), s.y(k)) - reach > swept.bottom) continue
            if (segments(s.x(i), s.y(i), s.x(k), s.y(k), ax, ay, bx, by) <= reach) return true
        }
        return false
    }

    /** The shortest distance between two lines. */
    private fun segments(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float, dx: Float, dy: Float): Float {
        fun side(px: Float, py: Float, qx: Float, qy: Float, rx: Float, ry: Float) = (qx - px) * (ry - py) - (qy - py) * (rx - px)
        val d1 = side(ax, ay, bx, by, cx, cy)
        val d2 = side(ax, ay, bx, by, dx, dy)
        val d3 = side(cx, cy, dx, dy, ax, ay)
        val d4 = side(cx, cy, dx, dy, bx, by)
        if (d1 * d2 < 0 && d3 * d4 < 0) return 0f
        return minOf(
            distance(ax, ay, cx, cy, dx, dy), distance(bx, by, cx, cy, dx, dy),
            distance(cx, cy, ax, ay, bx, by), distance(dx, dy, ax, ay, bx, by),
        )
    }

    /**
     * What is left of a stroke after an eraser of [radius] went from a to b; null when it did not touch the stroke.
     * The gap is as wide as the eraser, whatever the thickness of the line.
     */
    fun cut(s: Stroke, ax: Float, ay: Float, bx: Float, by: Float, radius: Float): List<Stroke>? {
        val swept = InkBox(min(ax, bx) - radius, min(ay, by) - radius, max(ax, bx) + radius, max(ay, by) + radius)
        if (!s.bounds.intersects(swept)) return null
        if (s.size == 1) return if (distance(s.x(0), s.y(0), ax, ay, bx, by) <= radius + s.w(0) / 2) emptyList() else null

        // A closed line is an open one that comes back to its first point.
        val p = if (s.closed) s.points + floatArrayOf(s.x(0), s.y(0), s.w(0)) else s.points
        val n = p.size / 3
        // How far a place on side i, at t, is outside the eraser.
        fun outside(i: Int, t: Float): Float {
            val x = p[3 * i] + (p[3 * i + 3] - p[3 * i]) * t
            val y = p[3 * i + 1] + (p[3 * i + 4] - p[3 * i + 1]) * t
            val w = p[3 * i + 2] + (p[3 * i + 5] - p[3 * i + 2]) * t
            return distance(x, y, ax, ay, bx, by) - radius - w / 2
        }
        fun edge(i: Int, inT: Float, outT: Float): Float {
            var lo = inT
            var hi = outT
            repeat(18) {
                val mid = (lo + hi) / 2
                if (outside(i, mid) < 0f) lo = mid else hi = mid
            }
            return hi
        }

        val pieces = ArrayList<FloatArray>()
        val run = Floats(p.size + 6)
        var touched = false
        fun end() {
            if (run.size >= 6) pieces += run.toArray()
            run.clear()
        }
        fun at(i: Int, t: Float) = run.add(
            p[3 * i] + (p[3 * i + 3] - p[3 * i]) * t,
            p[3 * i + 1] + (p[3 * i + 4] - p[3 * i + 1]) * t,
            p[3 * i + 2] + (p[3 * i + 5] - p[3 * i + 2]) * t,
        )
        if (outside(0, 0f) >= 0f) run.add(p[0], p[1], p[2])
        for (i in 0 until n - 1) {
            val reach = radius + max(p[3 * i + 2], p[3 * i + 5]) / 2
            val far = max(p[3 * i], p[3 * i + 3]) + reach < swept.left + radius || min(p[3 * i], p[3 * i + 3]) - reach > swept.right - radius ||
                max(p[3 * i + 1], p[3 * i + 4]) + reach < swept.top + radius || min(p[3 * i + 1], p[3 * i + 4]) - reach > swept.bottom - radius
            if (far) { run.add(p[3 * i + 3], p[3 * i + 4], p[3 * i + 5]); continue }
            // The distance to the eraser falls, then rises along the side: look for its lowest place.
            var lo = 0f
            var hi = 1f
            repeat(26) {
                val m1 = lo + (hi - lo) / 3
                val m2 = hi - (hi - lo) / 3
                if (outside(i, m1) <= outside(i, m2)) hi = m2 else lo = m1
            }
            val low = (lo + hi) / 2
            val start = outside(i, 0f) >= 0f
            val stop = outside(i, 1f) >= 0f
            if (start && stop && outside(i, low) >= 0f) { run.add(p[3 * i + 3], p[3 * i + 4], p[3 * i + 5]); continue }
            touched = true
            if (start) at(i, edge(i, if (outside(i, low) < 0f) low else 1f, 0f))
            end()
            if (stop) {
                at(i, edge(i, if (outside(i, low) < 0f) low else 0f, 1f))
                run.add(p[3 * i + 3], p[3 * i + 4], p[3 * i + 5])
            }
        }
        end()
        if (!touched) return null
        // A closed line cut somewhere else than at its start stays whole there.
        if (s.closed && pieces.size > 1) {
            val first = pieces.first()
            val last = pieces.last()
            if (first[0] == p[0] && first[1] == p[1] && last[last.size - 3] == p[0] && last[last.size - 2] == p[1]) {
                pieces.removeAt(pieces.size - 1)
                pieces[0] = last + first.copyOfRange(3, first.size)
            }
        }
        return pieces.filter { q ->
            var l = 0f
            var w = 0f
            for (i in 1 until q.size / 3) { l += hypot(q[3 * i] - q[3 * i - 3], q[3 * i + 1] - q[3 * i - 2]); w = max(w, q[3 * i + 2]) }
            l > 0.12f * w + 0.1f
        }.map { s.copy(points = it, closed = false, fill = null) }
    }

    /** The items a line drawn around them ([lasso], x, y pairs) catches: those that are mostly inside. */
    fun caught(items: List<InkItem>, lasso: FloatArray): List<Int> {
        if (lasso.size < 6) return emptyList()
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in lasso.indices step 2) {
            l = min(l, lasso[i]); r = max(r, lasso[i])
            t = min(t, lasso[i + 1]); b = max(b, lasso[i + 1])
        }
        val box = InkBox(l, t, r, b)
        return items.indices.filter { i ->
            val item = items[i]
            item.bounds.intersects(box) && when (item) {
                is Stroke -> share(item, lasso) >= 0.5f
                is PlacedItem -> {
                    val c = item.corners()
                    inside(item.centerX, item.centerY, lasso) || (0..3).count { inside(c[2 * it], c[2 * it + 1], lasso) } >= 3
                }
            }
        }
    }

    /** How much of the length of a stroke is inside. */
    private fun share(s: Stroke, lasso: FloatArray): Float {
        if (s.size == 1) return if (inside(s.x(0), s.y(0), lasso)) 1f else 0f
        var all = 0f
        var within = 0f
        for (i in 0 until if (s.closed) s.size else s.size - 1) {
            val k = (i + 1) % s.size
            val d = hypot(s.x(k) - s.x(i), s.y(k) - s.y(i))
            // A long side is looked at in several places.
            val parts = (d / 6f).toInt().coerceIn(1, 40)
            for (q in 0 until parts) {
                val m = (q + 0.5f) / parts
                if (inside(s.x(i) + (s.x(k) - s.x(i)) * m, s.y(i) + (s.y(k) - s.y(i)) * m, lasso)) within += d / parts
            }
            all += d
        }
        return if (all < 1e-6f) (if (inside(s.x(0), s.y(0), lasso)) 1f else 0f) else within / all
    }

    /** The topmost item at a point, or -1. */
    fun at(items: List<InkItem>, x: Float, y: Float, slack: Float): Int {
        // Lines are thin and easily missed, so they win over a picture they are drawn on.
        val line = items.indices.lastOrNull { items[it] is Stroke && touches(items[it], x, y, x, y, slack) }
        val placed = items.indices.lastOrNull { val i = items[it]; i is PlacedItem && i.hit(x, y, slack / 2) }
        return line ?: placed ?: -1
    }

    /**
     * Straightens handwriting: finds the lines of writing among the strokes and puts each on a level, even base.
     * Returns the moved strokes in the same order.
     */
    fun straighten(strokes: List<Stroke>): List<Stroke> {
        if (strokes.isEmpty()) return strokes
        class Mark(val index: Int, val s: Stroke) {
            val cx = s.bounds.centerX
            val cy = s.bounds.centerY
        }
        val marks = strokes.mapIndexed { i, s -> Mark(i, s) }
        // The usual height of a letter.
        val heights = strokes.map { max(it.bounds.height, it.bounds.width * 0.5f) }.sorted()
        val tall = max(heights[heights.size * 2 / 3], 2f)

        // The angle at which the writing falls into the clearest lines.
        val all = InkBox.around(strokes)!!
        fun rowsAt(angle: Float): Float {
            val c = cos(-angle)
            val s = sin(-angle)
            val cell = tall * 0.35f
            val bins = HashMap<Int, Float>()
            for (m in marks) {
                val weight = min(m.s.bounds.width + m.s.bounds.height, 3 * tall)
                var i = 0
                val step = max(1, m.s.size / 24)
                while (i < m.s.size) {
                    val y = (m.s.x(i) - all.centerX) * s + (m.s.y(i) - all.centerY) * c
                    val at = y / cell
                    val low = kotlin.math.floor(at).toInt()
                    val f = at - low
                    val v = weight * step / m.s.size
                    bins[low] = (bins[low] ?: 0f) + v * (1 - f)
                    bins[low + 1] = (bins[low + 1] ?: 0f) + v * f
                    i += step
                }
            }
            return bins.values.sumOf { (it * it).toDouble() }.toFloat()
        }
        var lean = 0f
        if (all.width > 2.5f * tall) {
            var best = -1f
            for (k in -30..30) {
                val a = (k * PI / 180).toFloat()
                // Ties go to the smaller angle.
                val score = rowsAt(a) * (1f - 0.0004f * abs(k))
                if (score > best) { best = score; lean = a }
            }
        }

        val c = cos(-lean)
        val s = sin(-lean)
        fun row(m: Mark) = (m.cx - all.centerX) * s + (m.cy - all.centerY) * c
        // Tall strokes first: dots and accents then join the line they are nearest to.
        val lines = ArrayList<MutableList<Mark>>()
        fun mid(l: List<Mark>) = l.sumOf { (row(it) * it.s.bounds.height.coerceAtLeast(1f)).toDouble() }.toFloat() /
            l.sumOf { it.s.bounds.height.coerceAtLeast(1f).toDouble() }.toFloat()
        val (big, small) = marks.partition { it.s.bounds.height > 0.4f * tall }
        for (m in big.sortedBy { row(it) }) {
            val near = lines.minByOrNull { abs(mid(it) - row(m)) }
            if (near != null && abs(mid(near) - row(m)) < 0.75f * tall) near += m else lines += mutableListOf(m)
        }
        for (m in small) {
            val near = lines.minByOrNull { abs(mid(it) - row(m)) }
            if (near != null && abs(mid(near) - row(m)) < 1.4f * tall) near += m else lines += mutableListOf(m)
        }

        val out = strokes.toMutableList()
        for (line in lines) {
            val box = InkBox.around(line.map { it.s })!!
            // The slope of this very line, when it is long enough to tell.
            var angle = lean
            if (box.width > 5 * tall) slope(line.map { it.s })?.let { if (abs(it - lean) < 0.25f) angle = it }
            val turn = Similarity.about(box.centerX, box.centerY, 1f, -angle)
            val turned = line.map { it to it.s.transformed(turn) }
            // Long lines sag or climb: level what is left with a soft curve through the letters.
            val bow = if (box.width > 8 * tall) curve(turned.map { it.second }) else null
            for ((m, t) in turned) {
                val shift = bow?.let { -it(t.bounds.centerX) } ?: 0f
                out[m.index] = if (shift == 0f) t else t.transformed(Similarity.move(0f, shift))
            }
        }
        return out
    }

    private fun slope(strokes: List<Stroke>): Float? {
        var w = 0.0; var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
        for (s in strokes) for (i in 1 until s.size) {
            val d = hypot(s.x(i) - s.x(i - 1), s.y(i) - s.y(i - 1)).toDouble()
            val x = (s.x(i) + s.x(i - 1)) / 2.0
            val y = (s.y(i) + s.y(i - 1)) / 2.0
            w += d; sx += d * x; sy += d * y; sxx += d * x * x; sxy += d * x * y
        }
        val det = w * sxx - sx * sx
        return if (w <= 0 || det < 1e-6) null else atan2(((w * sxy - sx * sy) / det).toFloat(), 1f)
    }

    /** How far the line is above or below its mean at each x: a parabola through the strokes, never steep. */
    private fun curve(strokes: List<Stroke>): (Float) -> Float {
        val box = InkBox.around(strokes)!!
        val half = box.width / 2
        // Weighted least squares for y = a + b·u + c·u² with u from -1 to 1.
        val m = Array(3) { DoubleArray(4) }
        for (s in strokes) for (i in 1 until s.size) {
            val d = hypot(s.x(i) - s.x(i - 1), s.y(i) - s.y(i - 1)).toDouble()
            val u = ((s.x(i) + s.x(i - 1)) / 2.0 - box.centerX) / half
            val y = (s.y(i) + s.y(i - 1)) / 2.0 - box.centerY
            val f = doubleArrayOf(1.0, u, u * u)
            for (r in 0..2) { for (k in 0..2) m[r][k] += d * f[r] * f[k]; m[r][3] += d * f[r] * y }
        }
        for (i in 0..2) {
            val pivot = (i..2).maxByOrNull { abs(m[it][i]) }!!
            val t = m[i]; m[i] = m[pivot]; m[pivot] = t
            if (abs(m[i][i]) < 1e-9) return { 0f }
            for (r in 0..2) if (r != i) {
                val k = m[r][i] / m[i][i]
                for (q in i..3) m[r][q] -= k * m[i][q]
            }
        }
        val b = (m[1][3] / m[1][1]).toFloat()
        val c = (m[2][3] / m[2][2]).toFloat()
        val limit = box.height * 0.6f
        return { x ->
            val u = ((x - box.centerX) / half).coerceIn(-1f, 1f)
            (b * u + c * (u * u - 1f / 3)).coerceIn(-limit, limit)
        }
    }

    /** The length of the line, in points. */
    fun length(s: Stroke): Float {
        var sum = 0f
        for (i in 1 until s.size) sum += hypot(s.x(i) - s.x(i - 1), s.y(i) - s.y(i - 1))
        return sum
    }
}
