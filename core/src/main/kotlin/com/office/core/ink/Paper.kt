package com.office.core.ink

import kotlin.math.abs
import kotlin.math.floor

enum class PaperStyle { BLANK, RULED, GRID, DOTS, CORNELL, TODO, MUSIC }

/** What a page is made of: its pattern, its colour and how far the lines are apart, in points. */
data class Paper(val style: PaperStyle = PaperStyle.RULED, val color: Int = WHITE, val spacing: Float = MEDIUM) {

    val dark: Boolean get() = brightness(color) < 0.45f

    /** The colour of the pattern: a shade that shows on this paper without getting in the way of the writing. */
    val lineColor: Int get() = if (dark) blend(color, 0xFFFFFF, 0.20f) else blend(color, 0x3F5F8A, 0.26f)

    /** The red margin and dividers of some patterns. */
    val accentColor: Int get() = if (dark) blend(color, 0xF87171, 0.45f) else blend(color, 0xDC4C4C, 0.42f)

    /** A pattern made of lines, dots and boxes. All are x, y numbers: lines have four, dots two, boxes four (left, top, right, bottom). */
    class Marks(val lines: FloatArray, val accents: FloatArray, val dots: FloatArray, val boxes: FloatArray) {
        val lineWidth: Float get() = 0.6f
        val dotSize: Float get() = 1.5f
    }

    /** The pattern for a page of this size. */
    fun marks(width: Float, height: Float): Marks {
        val lines = Floats()
        val accents = Floats()
        val dots = Floats()
        val boxes = Floats()
        val s = spacing.coerceIn(8f, 80f)
        fun rule(from: Float, x0: Float, x1: Float, to: Float = height - s * 0.5f) {
            var y = from
            while (y < to) { lines.add(x0, y); lines.add(x1, y); y += s }
        }
        when (style) {
            PaperStyle.BLANK -> Unit
            PaperStyle.RULED -> rule(top(height), 0f, width)
            PaperStyle.GRID, PaperStyle.DOTS -> {
                // Whole squares, with what is left over shared by the edges.
                val nx = floor(width / s).toInt()
                val ny = floor(height / s).toInt()
                val ox = (width - nx * s) / 2
                val oy = (height - ny * s) / 2
                if (style == PaperStyle.GRID) {
                    for (i in 0..nx) { val x = ox + i * s; if (x > 1 && x < width - 1) { lines.add(x, 0f); lines.add(x, height) } }
                    for (i in 0..ny) { val y = oy + i * s; if (y > 1 && y < height - 1) { lines.add(0f, y); lines.add(width, y) } }
                } else {
                    for (j in 0..ny) for (i in 0..nx) {
                        val x = ox + i * s
                        val y = oy + j * s
                        if (x > 2 && x < width - 2 && y > 2 && y < height - 2) dots.add(x, y)
                    }
                }
            }
            PaperStyle.CORNELL -> {
                val head = height * 0.10f
                val foot = height * 0.80f
                val cue = width * 0.28f
                rule(head + s, cue + 6f, width - 14f, foot - s * 0.4f)
                accents.add(0f, head); accents.add(width, head)
                accents.add(cue, head); accents.add(cue, foot)
                accents.add(0f, foot); accents.add(width, foot)
            }
            PaperStyle.TODO -> {
                val box = (s * 0.5f).coerceIn(8f, 16f)
                val left = width * 0.07f
                var y = top(height)
                val step = maxOf(s, 20f)
                while (y < height - s * 0.5f) {
                    lines.add(left, y); lines.add(width - left, y)
                    boxes.add(left, y - step / 2 - box / 2); boxes.add(left + box, y - step / 2 + box / 2)
                    y += step
                }
            }
            PaperStyle.MUSIC -> {
                val gap = s * 0.32f
                val left = width * 0.05f
                var y = top(height) * 0.9f
                while (y + 4 * gap < height - gap * 3) {
                    for (i in 0..4) { lines.add(left, y + i * gap); lines.add(width - left, y + i * gap) }
                    lines.add(left, y); lines.add(left, y + 4 * gap)
                    lines.add(width - left, y); lines.add(width - left, y + 4 * gap)
                    y += 4 * gap + s * 1.7f
                }
            }
        }
        return Marks(lines.toArray(), accents.toArray(), dots.toArray(), boxes.toArray())
    }

    /** The first line leaves room for a heading. */
    private fun top(height: Float) = (height * 0.085f).coerceAtLeast(spacing * 1.6f)

    companion object {
        const val WHITE = 0xFFFFFF
        const val CREAM = 0xFBF5E6
        const val GREY = 0xECEEF1
        const val SLATE = 0x1F242D
        const val BLACK = 0x101216
        const val NARROW = 17f
        const val MEDIUM = 22f
        const val WIDE = 28f

        val COLORS = listOf(WHITE, CREAM, GREY, SLATE, BLACK)

        fun brightness(rgb: Int): Float =
            (0.299f * ((rgb shr 16) and 0xFF) + 0.587f * ((rgb shr 8) and 0xFF) + 0.114f * (rgb and 0xFF)) / 255f

        /** [share] of [over] laid on [base]. */
        fun blend(base: Int, over: Int, share: Float): Int {
            fun ch(shift: Int): Int {
                val a = (base shr shift) and 0xFF
                val b = (over shr shift) and 0xFF
                return (a + (b - a) * share + 0.5f).toInt().coerceIn(0, 255)
            }
            return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }

        /** Whether ink of this colour stands out from [paper]. */
        fun shows(ink: Int, paper: Int): Boolean = abs(brightness(ink) - brightness(paper)) > 0.19f

        /** The same hue, as light as the colour is dark. Turned twice, it is the first colour again. */
        fun turned(rgb: Int): Int {
            val ch = intArrayOf((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)
            val by = 255 - ch.max() - ch.min()
            return ((ch[0] + by) shl 16) or ((ch[1] + by) shl 8) or (ch[2] + by)
        }

        /** The colour itself, or its light or dark twin when it would vanish on [paper]. */
        fun readable(ink: Int, paper: Int): Int {
            if (shows(ink, paper)) return ink
            val twin = turned(ink)
            // Pure blue is its own twin: it needs some white to show on a dark sheet.
            return if (shows(twin, paper)) twin else blend(twin, if (brightness(paper) < 0.5f) WHITE else 0, 0.4f)
        }
    }
}
