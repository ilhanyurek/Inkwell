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
        ScanFilter.GREY -> enhance(argb, w, h).also { for (i in it.indices) it[i] = grey(it[i]) }
        ScanFilter.BLACK_WHITE -> blackWhite(argb, w, h)
    }

    fun luminance(c: Int): Int = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000

    private fun grey(c: Int): Int {
        val l = luminance(c)
        return (0xFF shl 24) or (l shl 16) or (l shl 8) or l
    }

    /**
     * Evens out the light: shadows and the colour of the lamp are taken out, so the paper turns white while
     * ink, coloured marks and dark areas keep their colour.
     */
    fun enhance(argb: IntArray, w: Int, h: Int): IntArray {
        val light = Light.of(argb, w, h)
        val out = IntArray(argb.size)
        val level = IntArray(w)
        for (y in 0 until h) {
            light.row(y, level)
            val row = y * w
            for (x in 0 until w) {
                val c = argb[row + x]
                val b = level[x].coerceAtLeast(DARKEST)
                out[row + x] = (0xFF shl 24) or
                    (lift((c shr 16) and 0xFF, b * light.red) shl 16) or
                    (lift((c shr 8) and 0xFF, b * light.green) shl 8) or
                    lift(c and 0xFF, b * light.blue)
            }
        }
        return out
    }

    /** A channel divided by what the paper has there ([paper] / [Light.ONE]), with near-white pushed to white and ink a bit deeper. */
    private fun lift(v: Int, paper: Int): Int {
        val n = v * 255 * Light.ONE / paper
        if (n >= 232) return 255
        // Slightly more contrast below the paper colour.
        return (255 - (255 - n) * 6 / 5).coerceIn(0, 255)
    }

    /**
     * Black on white: a pixel is ink when it is darker than what is around it, so uneven light does not turn
     * parts of the page black, or when it is far darker than the paper, so dark areas stay dark.
     */
    fun blackWhite(argb: IntArray, w: Int, h: Int): IntArray {
        val light = Light.of(argb, w, h)
        val level = IntArray(w)
        val half = maxOf(8, minOf(w, h) / 24)
        // The brightness of each column within the rows around the one being made.
        val columns = IntArray(w)
        fun row(y: Int, sign: Int) { val o = y * w; for (x in 0 until w) columns[x] += sign * luminance(argb[o + x]) }
        for (y in 0 until minOf(h, half)) row(y, 1)
        val out = IntArray(argb.size)
        for (y in 0 until h) {
            if (y + half < h) row(y + half, 1)
            if (y - half - 1 >= 0) row(y - half - 1, -1)
            val rows = minOf(h, y + half + 1) - maxOf(0, y - half)
            light.row(y, level)
            var sum = 0
            for (x in 0 until minOf(w, half)) sum += columns[x]
            val o = y * w
            for (x in 0 until w) {
                if (x + half < w) sum += columns[x + half]
                if (x - half - 1 >= 0) sum -= columns[x - half - 1]
                val count = (minOf(w, x + half + 1) - maxOf(0, x - half)) * rows
                val l = luminance(argb[o + x])
                // Darker than 85% of the surroundings, or than 45% of the paper.
                out[o + x] = if (l * count * 100 < sum * 85 || l * 100 < level[x] * 45) BLACK else WHITE
            }
        }
        return out
    }

    /** The paper is never taken for darker than this. */
    private const val DARKEST = 40
    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = -1
}

/**
 * The light on the paper: how bright the paper is at each place, and its colour, [red], [green] and [blue],
 * each as a part of that brightness (in [ONE]ths).
 */
internal class Light private constructor(
    private val w: Int,
    private val h: Int,
    private val cell: Int,
    private val gw: Int,
    private val gh: Int,
    private val level: IntArray,
    val red: Int,
    val green: Int,
    val blue: Int,
) {
    /** Writes the brightness of the paper at each pixel of row [y] to [out]. */
    fun row(y: Int, out: IntArray) {
        // Between the middles of the cells the brightness changes evenly.
        val fy = ((y + 0.5f) / cell - 0.5f).coerceIn(0f, (gh - 1).toFloat())
        val y0 = fy.toInt()
        val y1 = minOf(gh - 1, y0 + 1)
        val ty = fy - y0
        for (x in 0 until w) {
            val fx = ((x + 0.5f) / cell - 0.5f).coerceIn(0f, (gw - 1).toFloat())
            val x0 = fx.toInt()
            val x1 = minOf(gw - 1, x0 + 1)
            val tx = fx - x0
            val top = level[y0 * gw + x0] * (1 - tx) + level[y0 * gw + x1] * tx
            val bottom = level[y1 * gw + x0] * (1 - tx) + level[y1 * gw + x1] * tx
            out[x] = (top * (1 - ty) + bottom * ty).toInt()
        }
    }

    companion object {
        const val ONE = 256

        /**
         * Looks at the brightest values of small cells (paper, not ink). Cells that are far darker than the
         * paper or have a colour of their own are pictures and coloured areas, not shadows: they get the light
         * of the paper around them.
         */
        fun of(argb: IntArray, w: Int, h: Int): Light {
            val cell = maxOf(8, minOf(w, h) / 32)
            val gw = (w + cell - 1) / cell
            val gh = (h + cell - 1) / cell
            val level = IntArray(gw * gh)
            // The colour of the bright part of each cell.
            val tint = Array(3) { IntArray(gw * gh) }
            val hist = IntArray(256)
            for (gy in 0 until gh) {
                for (gx in 0 until gw) {
                    hist.fill(0)
                    val xs = gx * cell until minOf(w, (gx + 1) * cell) step 2
                    val ys = gy * cell until minOf(h, (gy + 1) * cell) step 2
                    var n = 0
                    for (y in ys) for (x in xs) { hist[ImageFilters.luminance(argb[y * w + x])]++; n++ }
                    // 90th percentile: the paper, ignoring a few bright specks.
                    var acc = 0
                    var v = 0
                    while (v < 255) { acc += hist[v]; if (acc >= n * 9 / 10 && acc > 0) break; v++ }
                    val at = gy * gw + gx
                    level[at] = v
                    var r = 0
                    var g = 0
                    var b = 0
                    var l = 0
                    for (y in ys) for (x in xs) {
                        val c = argb[y * w + x]
                        val lum = ImageFilters.luminance(c)
                        if (lum >= v - 6) { r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF; l += lum }
                    }
                    if (l == 0) l = 1
                    tint[0][at] = r * ONE / l
                    tint[1][at] = g * ONE / l
                    tint[2][at] = b * ONE / l
                }
            }
            val paper = level.sortedArray()[level.size * 3 / 4]
            val bright = level.indices.filter { level[it] * 10 >= paper * 7 }
            fun middle(of: IntArray) = bright.map { of[it] }.sorted().let { it[it.size / 2] }.coerceIn(ONE / 2, ONE * 8 / 5)
            val colour = tint.map { middle(it) }

            val known = BooleanArray(level.size) { at ->
                level[at] * 100 >= paper * 35 && tint.indices.all { c -> kotlin.math.abs(tint[c][at] - colour[c]) * 4 <= colour[c] }
            }
            if (known.none { it }) { known.fill(true); level.fill(paper) }
            fill(level, known, gw, gh)
            // The light of the brightest neighbour: ink that covers most of a cell does not count. Then smoothed.
            val spread = IntArray(level.size)
            for (gy in 0 until gh) for (gx in 0 until gw) {
                var m = 0
                for (yy in maxOf(0, gy - 1)..minOf(gh - 1, gy + 1)) for (xx in maxOf(0, gx - 1)..minOf(gw - 1, gx + 1)) m = maxOf(m, level[yy * gw + xx])
                spread[gy * gw + gx] = m
            }
            return Light(w, h, cell, gw, gh, DocumentDetector.boxBlur(spread, gw, gh, 1), colour[0], colour[1], colour[2])
        }

        /** Gives the cells that are not [known] the average of their neighbours, from the edge of the gaps inwards. */
        private fun fill(level: IntArray, known: BooleanArray, gw: Int, gh: Int) {
            var open = level.indices.filter { !known[it] }
            while (open.isNotEmpty()) {
                val found = ArrayList<Pair<Int, Int>>()
                for (at in open) {
                    var sum = 0
                    var n = 0
                    val gx = at % gw
                    val gy = at / gw
                    for (yy in maxOf(0, gy - 1)..minOf(gh - 1, gy + 1)) for (xx in maxOf(0, gx - 1)..minOf(gw - 1, gx + 1)) {
                        if (known[yy * gw + xx]) { sum += level[yy * gw + xx]; n++ }
                    }
                    if (n > 0) found += at to sum / n
                }
                for ((at, v) in found) { level[at] = v; known[at] = true }
                open = open.filter { !known[it] }
            }
        }
    }
}
