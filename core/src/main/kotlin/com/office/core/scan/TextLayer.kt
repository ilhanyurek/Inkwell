package com.office.core.scan

/** A recognised word and its box in image pixels (y grows downwards). */
data class WordBox(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * Where an image of a page lies on a PDF page: the page's visible box (its crop box, in PDF units with y growing
 * upwards), the page's rotation (clockwise, as in the PDF /Rotate entry) and the size of the image in pixels.
 * The image shows the page as a reader sees it: turned by [rotation] and filling the visible box.
 */
data class PageFrame(
    val left: Float,
    val bottom: Float,
    val width: Float,
    val height: Float,
    val rotation: Int,
    val imageWidth: Int,
    val imageHeight: Int,
)

/** One piece of invisible text: drawn from ([x], [y]) on its baseline, turned [angle] degrees anticlockwise. */
data class TextPlacement(
    val text: String,
    val x: Float,
    val y: Float,
    val size: Float,
    /** Horizontal scaling in percent, so the text is exactly as wide as the word in the image. */
    val scale: Float,
    val angle: Int,
)

/**
 * Lays recognised words over a page as an invisible text layer, so a scanned page can be searched, selected
 * and copied while it still shows the image.
 */
object TextLayer {

    /**
     * [lines] are lines of words in reading order. [ascent] and [descent] are the font's, as fractions of the
     * font size (both positive); [width] gives the width of a text at font size 1. Each line keeps one height
     * (from its tallest word), and each word is stretched to the width of its box. Spaces fill the gaps between
     * words, so text extraction reads separate words.
     */
    fun place(
        lines: List<List<WordBox>>,
        frame: PageFrame,
        ascent: Float,
        descent: Float,
        width: (String) -> Float,
    ): List<TextPlacement> {
        val rotation = ((frame.rotation % 360) + 360) % 360 / 90 * 90
        val turned = rotation == 90 || rotation == 270
        // Size of the page as shown, in PDF units, and pixels to PDF units.
        val shownW = if (turned) frame.height else frame.width
        val shownH = if (turned) frame.width else frame.height
        val sx = shownW / frame.imageWidth.coerceAtLeast(1)
        val sy = shownH / frame.imageHeight.coerceAtLeast(1)
        val em = (ascent + descent).takeIf { it > 0f } ?: 1f
        val out = ArrayList<TextPlacement>()

        // A point of the shown page (from its top left, y down) in PDF page space.
        fun toPage(dx: Float, dy: Float): Pair<Float, Float> {
            val x0 = frame.left
            val y0 = frame.bottom
            return when (rotation) {
                90 -> (x0 + dy) to (y0 + dx)
                180 -> (x0 + frame.width - dx) to (y0 + dy)
                270 -> (x0 + frame.width - dy) to (y0 + frame.height - dx)
                else -> (x0 + dx) to (y0 + frame.height - dy)
            }
        }

        fun add(text: String, left: Float, right: Float, baseline: Float, size: Float) {
            val w = right - left
            if (text.isEmpty() || w <= 0f || size <= 0f) return
            val natural = width(text) * size
            val scale = if (natural > 0f) (w / natural * 100f).coerceIn(5f, 2000f) else 100f
            val (x, y) = toPage(left, baseline)
            out += TextPlacement(text, x, y, size, scale, rotation)
        }

        for (line in lines) {
            val words = line.filter { it.text.isNotBlank() && it.right > it.left && it.bottom > it.top }.sortedBy { it.left }
            if (words.isEmpty()) continue
            val top = words.minOf { it.top } * sy
            val bottom = words.maxOf { it.bottom } * sy
            val size = (bottom - top) / em
            val baseline = bottom - descent * size
            words.forEachIndexed { i, word ->
                val left = word.left * sx
                val right = word.right * sx
                add(word.text.trim(), left, right, baseline, size)
                val next = words.getOrNull(i + 1) ?: return@forEachIndexed
                val gapEnd = next.left * sx
                if (gapEnd > right) add(" ", right, gapEnd, baseline, size)
            }
        }
        return out
    }
}
