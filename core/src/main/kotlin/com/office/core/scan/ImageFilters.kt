package com.office.core.scan

/** The looks a scanned page can have. */
enum class ScanFilter { AUTO, ORIGINAL, GREY, BLACK_WHITE }

/**
 * Filters for scanned pages, on ARGB pixels. Each returns a new array of the same size.
 */
object ImageFilters {

    fun apply(filter: ScanFilter, argb: IntArray, w: Int, h: Int): IntArray = when (filter) {
        ScanFilter.AUTO -> enhance(argb, w, h)
        ScanFilter.ORIGINAL -> argb.copyOf()
        ScanFilter.GREY -> grey(enhance(argb, w, h))
        ScanFilter.BLACK_WHITE -> blackWhite(argb, w, h)
    }

    fun luminance(c: Int): Int = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000

    fun grey(argb: IntArray): IntArray = IntArray(argb.size) {
        val l = luminance(argb[it])
        (0xFF shl 24) or (l shl 16) or (l shl 8) or l
    }

    /**
     * Evens out the light: shadows and the colour of the lamp are taken out, so the paper turns white while
     * ink and coloured marks keep their colour.
     */
    fun enhance(argb: IntArray, w: Int, h: Int): IntArray {
        val bg = background(argb, w, h)
        val out = IntArray(argb.size)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val c = argb[row + x]
                val b = bg[row + x].coerceAtLeast(40)
                out[row + x] = (0xFF shl 24) or
                    (lift(((c shr 16) and 0xFF), b) shl 16) or
                    (lift(((c shr 8) and 0xFF), b) shl 8) or
                    lift(c and 0xFF, b)
            }
        }
        return out
    }

    /** A channel divided by the paper's brightness there, with near-white pushed to white and ink a bit deeper. */
    private fun lift(v: Int, bg: Int): Int {
        val n = v * 255 / bg
        if (n >= 232) return 255
        // Slightly more contrast below the paper colour.
        return (255 - (255 - n) * 6 / 5).coerceIn(0, 255)
    }

    /**
     * The brightness of the paper at each pixel: the brightest values of small cells (paper, not ink), spread
     * over neighbouring cells so large dark areas take the paper colour around them, then smoothed.
     */
    internal fun background(argb: IntArray, w: Int, h: Int): IntArray {
        val cell = maxOf(8, minOf(w, h) / 32)
        val gw = (w + cell - 1) / cell
        val gh = (h + cell - 1) / cell
        val grid = IntArray(gw * gh)
        val hist = IntArray(256)
        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                hist.fill(0)
                var n = 0
                val x0 = gx * cell
                val y0 = gy * cell
                val x1 = minOf(w, x0 + cell)
                val y1 = minOf(h, y0 + cell)
                var y = y0
                while (y < y1) {
                    var x = x0
                    while (x < x1) {
                        hist[luminance(argb[y * w + x])]++
                        n++
                        x += 2
                    }
                    y += 2
                }
                // 90th percentile: the paper, ignoring a few bright specks.
                var acc = 0
                var v = 255
                val target = n * 9 / 10
                for (i in 0 until 256) {
                    acc += hist[i]
                    if (acc >= target) { v = i; break }
                }
                grid[gy * gw + gx] = v
            }
        }
        // Spread the paper colour into cells covered by ink or pictures, then smooth.
        val spread = IntArray(grid.size)
        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                var m = 0
                for (dy in -1..1) for (dx in -1..1) {
                    val xx = gx + dx
                    val yy = gy + dy
                    if (xx in 0 until gw && yy in 0 until gh) m = maxOf(m, grid[yy * gw + xx])
                }
                spread[gy * gw + gx] = m
            }
        }
        val smooth = DocumentDetector.boxBlur(spread, gw, gh, 1)
        // Bilinear interpolation between cell centres.
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val fy = ((y + 0.5f) / cell - 0.5f).coerceIn(0f, (gh - 1).toFloat())
            val y0 = fy.toInt()
            val y1 = minOf(gh - 1, y0 + 1)
            val ty = fy - y0
            for (x in 0 until w) {
                val fx = ((x + 0.5f) / cell - 0.5f).coerceIn(0f, (gw - 1).toFloat())
                val x0 = fx.toInt()
                val x1 = minOf(gw - 1, x0 + 1)
                val tx = fx - x0
                val top = smooth[y0 * gw + x0] * (1 - tx) + smooth[y0 * gw + x1] * tx
                val bottom = smooth[y1 * gw + x0] * (1 - tx) + smooth[y1 * gw + x1] * tx
                out[y * w + x] = (top * (1 - ty) + bottom * ty).toInt()
            }
        }
        return out
    }

    /**
     * Black text on white: each pixel is compared with the average around it (adaptive threshold), so uneven
     * light does not turn parts of the page black.
     */
    fun blackWhite(argb: IntArray, w: Int, h: Int): IntArray {
        val lum = IntArray(argb.size) { luminance(argb[it]) }
        // Integral image; 255 × the largest page we make (about 4 million pixels) still fits an Int.
        val stride = w + 1
        val integral = IntArray(stride * (h + 1))
        for (y in 0 until h) {
            var rowSum = 0
            for (x in 0 until w) {
                rowSum += lum[y * w + x]
                integral[(y + 1) * stride + x + 1] = integral[y * stride + x + 1] + rowSum
            }
        }
        val half = maxOf(8, minOf(w, h) / 24)
        val black = 0xFF000000.toInt()
        val white = -1
        val out = IntArray(argb.size)
        for (y in 0 until h) {
            val y0 = maxOf(0, y - half)
            val y1 = minOf(h, y + half + 1)
            for (x in 0 until w) {
                val x0 = maxOf(0, x - half)
                val x1 = minOf(w, x + half + 1)
                val sum = integral[y1 * stride + x1] - integral[y0 * stride + x1] - integral[y1 * stride + x0] + integral[y0 * stride + x0]
                val count = (x1 - x0) * (y1 - y0)
                // Darker than 85% of the surroundings is ink.
                out[y * w + x] = if (lum[y * w + x] * count * 100 < sum * 85) black else white
            }
        }
        return out
    }
}
