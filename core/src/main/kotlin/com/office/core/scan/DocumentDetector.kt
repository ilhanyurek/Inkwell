package com.office.core.scan

/**
 * Finds a sheet of paper in a photo: the largest light area that stands out from a darker surface around it.
 * Works on a small copy of the photo, so it takes a few milliseconds.
 */
object DocumentDetector {

    /** Long side of the working copy, in pixels. */
    private const val WORK = 320

    /**
     * The corners of the page in [argb] ([width] × [height] pixels), in the photo's pixels, or null when no
     * clear page stands out (the whole photo is then used).
     */
    fun detect(argb: IntArray, width: Int, height: Int): Quad? {
        if (width < 16 || height < 16 || argb.size < width * height) return null
        val scale = minOf(1f, WORK.toFloat() / maxOf(width, height))
        val w = maxOf(16, (width * scale).toInt())
        val h = maxOf(16, (height * scale).toInt())
        val lum = boxBlur(downscaleLuminance(argb, width, height, w, h), w, h, 2)

        val (threshold, separation) = otsu(lum)
        // Too little difference between light and dark: no page edge to find.
        if (separation < 30) return null
        val mask = BooleanArray(w * h) { lum[it] > threshold }
        val component = largestComponent(mask, w, h) ?: return null
        if (component.size < 0.10 * w * h) return null

        val inside = BooleanArray(w * h)
        for (i in component) inside[i] = true
        val edge = ArrayList<Pt>()
        for (i in component) {
            val x = i % w
            val y = i / w
            if (x == 0 || y == 0 || x == w - 1 || y == h - 1 || !inside[i - 1] || !inside[i + 1] || !inside[i - w] || !inside[i + w]) {
                edge += Pt(x + 0.5f, y + 0.5f)
            }
        }
        val hull = convexHull(edge)
        if (hull.size < 4) return null
        val corners = largestQuad(hull) ?: return null
        val quad = Quad.ordered(corners)
        // A page seen at an angle is still a clear four-sided shape that fills most of its outline.
        if (!quad.isConvex || quad.area < 0.80f * Quad.polygonArea(hull)) return null
        return quad.scaled(width.toFloat() / w, height.toFloat() / h)
    }

    /** Luminance (0–255) of an area-averaged smaller copy. */
    internal fun downscaleLuminance(argb: IntArray, width: Int, height: Int, w: Int, h: Int): IntArray {
        val sum = LongArray(w * h)
        val count = IntArray(w * h)
        for (y in 0 until height) {
            val ty = (y.toLong() * h / height).toInt()
            val row = y * width
            for (x in 0 until width) {
                val tx = (x.toLong() * w / width).toInt()
                val c = argb[row + x]
                val l = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
                sum[ty * w + tx] += l.toLong()
                count[ty * w + tx]++
            }
        }
        return IntArray(w * h) { if (count[it] == 0) 0 else (sum[it] / count[it]).toInt() }
    }

    /** Box blur of radius [r] in both directions. */
    internal fun boxBlur(src: IntArray, w: Int, h: Int, r: Int): IntArray {
        val tmp = IntArray(w * h)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var s = 0
                var n = 0
                for (k in -r..r) {
                    val xx = x + k
                    if (xx in 0 until w) { s += src[y * w + xx]; n++ }
                }
                tmp[y * w + x] = s / n
            }
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                var s = 0
                var n = 0
                for (k in -r..r) {
                    val yy = y + k
                    if (yy in 0 until h) { s += tmp[yy * w + x]; n++ }
                }
                out[y * w + x] = s / n
            }
        }
        return out
    }

    /** Otsu's threshold and the difference between the mean light and mean dark values it separates. */
    internal fun otsu(values: IntArray): Pair<Int, Int> {
        val hist = IntArray(256)
        for (v in values) hist[v.coerceIn(0, 255)]++
        val total = values.size.toDouble()
        var sumAll = 0.0
        for (i in 0 until 256) sumAll += i * hist[i].toDouble()
        var sumB = 0.0
        var wB = 0.0
        var best = -1.0
        var threshold = 127
        var separation = 0
        for (t in 0 until 256) {
            wB += hist[t]
            if (wB == 0.0) continue
            val wF = total - wB
            if (wF == 0.0) break
            sumB += t * hist[t].toDouble()
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val between = wB * wF * (mB - mF) * (mB - mF)
            if (between > best) {
                best = between
                threshold = t
                separation = (mF - mB).toInt()
            }
        }
        return threshold to separation
    }

    /** Pixel indices of the largest 4-connected area of the mask, or null when the mask is empty. */
    internal fun largestComponent(mask: BooleanArray, w: Int, h: Int): IntArray? {
        val seen = BooleanArray(mask.size)
        val queue = IntArray(mask.size)
        var best: IntArray? = null
        for (start in mask.indices) {
            if (!mask[start] || seen[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            seen[start] = true
            while (head < tail) {
                val i = queue[head++]
                val x = i % w
                if (x > 0 && mask[i - 1] && !seen[i - 1]) { seen[i - 1] = true; queue[tail++] = i - 1 }
                if (x < w - 1 && mask[i + 1] && !seen[i + 1]) { seen[i + 1] = true; queue[tail++] = i + 1 }
                if (i >= w && mask[i - w] && !seen[i - w]) { seen[i - w] = true; queue[tail++] = i - w }
                if (i < w * (h - 1) && mask[i + w] && !seen[i + w]) { seen[i + w] = true; queue[tail++] = i + w }
            }
            if (tail > (best?.size ?: 0)) best = queue.copyOf(tail)
        }
        return best
    }

    /** Convex hull (Andrew's monotone chain), counter-clockwise in maths terms. */
    internal fun convexHull(points: List<Pt>): List<Pt> {
        val p = points.distinct().sortedWith(compareBy<Pt> { it.x }.thenBy { it.y })
        if (p.size < 3) return p
        fun cross(o: Pt, a: Pt, b: Pt) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
        val lower = ArrayList<Pt>()
        for (pt in p) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], pt) <= 0) lower.removeAt(lower.size - 1)
            lower += pt
        }
        val upper = ArrayList<Pt>()
        for (pt in p.asReversed()) {
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], pt) <= 0) upper.removeAt(upper.size - 1)
            upper += pt
        }
        lower.removeAt(lower.size - 1)
        upper.removeAt(upper.size - 1)
        return lower + upper
    }

    /** The four hull points that enclose the largest area. */
    internal fun largestQuad(hull: List<Pt>): List<Pt>? {
        // A hull of a few hundred pixels has few corners; thin it out only in unusual cases.
        val pts = if (hull.size > 240) hull.filterIndexed { i, _ -> i % ((hull.size + 239) / 240) == 0 } else hull
        val n = pts.size
        if (n < 4) return null
        fun tri(a: Pt, b: Pt, c: Pt) = kotlin.math.abs((b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)) / 2f
        var best = 0f
        var result: List<Pt>? = null
        for (i in 0 until n) {
            for (k in i + 2 until n) {
                if (i == 0 && k == n - 1) continue
                var bestJ = -1
                var areaJ = 0f
                for (j in i + 1 until k) {
                    val a = tri(pts[i], pts[j], pts[k])
                    if (a > areaJ) { areaJ = a; bestJ = j }
                }
                var bestL = -1
                var areaL = 0f
                var l = (k + 1) % n
                while (l != i) {
                    val a = tri(pts[k], pts[l], pts[i])
                    if (a > areaL) { areaL = a; bestL = l }
                    l = (l + 1) % n
                }
                if (bestJ >= 0 && bestL >= 0 && areaJ + areaL > best) {
                    best = areaJ + areaL
                    result = listOf(pts[i], pts[bestJ], pts[k], pts[bestL])
                }
            }
        }
        return result
    }
}
