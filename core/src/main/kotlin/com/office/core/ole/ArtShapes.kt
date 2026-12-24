package com.office.core.ole

import com.office.core.drawing.Fill
import com.office.core.drawing.Geometry
import com.office.core.drawing.ShapeLook
import com.office.core.drawing.TextWarp
import com.office.core.pptx.Frame
import com.office.core.pptx.SlideParagraph
import com.office.core.pptx.SlideRun
import com.office.core.pptx.SlideShape
import com.office.core.pptx.TextPlace
import com.office.core.text.Alignment
import kotlin.math.roundToLong

/** What the shapes of the old formats become: those of binary files, and those that Word up to 2007 wrote down as VML. */
internal class ArtShapes(private val art: ArtLook) {

    class Outside(val frame: Frame, val look: ShapeLook)

    /** A shape without its text. [raw] is its place in the group that [inside] knows the place of; [own] is a form that the shape brings itself. */
    fun outside(type: Int, p: ArtProps, raw: Frame, own: Geometry? = null, inside: (Frame) -> Frame = { it }): Outside {
        val form = if (own != null) ArtForms.Form(own) else ArtForms.of(type, p, raw.width.toDouble(), raw.height.toDouble())
        val frame = inside(raw).let { if (form.upsideDown) it.copy(flipV = !it.flipV) else it }
        // Pictures have neither a ground nor a frame unless it is said of themselves.
        val bare = type == ArtForms.PICTURE
        val fill = if (ArtForms.isLine(type) || bare && p.on(ArtLook.FILL_FLAGS, 0x10) != true) null else art.fill(p)
        val stroke = if (bare && p.on(ArtLook.LINE_FLAGS, 0x8) != true) null else art.stroke(p)
        return Outside(frame, ShapeLook(form.geometry, fill, stroke, art.shadow(p)))
    }

    /** Text whose letters are painted the way other shapes are. */
    fun wordArt(type: Int, p: ArtProps, frame: Frame, look: ShapeLook): SlideShape? {
        val words = p.text(0x00C0)?.takeIf { it.isNotBlank() } ?: return null
        fun flag(bit: Int) = p.on(0x00FF, bit) == true
        val size = p.fixed(0x00C3)?.takeIf { it > 0f } ?: 36f
        val run = SlideRun(
            "", bold = flag(0x20), italic = flag(0x10), underline = flag(0x8), strike = flag(0x1), smallCaps = flag(0x2), sizePt = size, color = look.fill?.main ?: 0xFF000000,
            font = p.text(0x00C5), spacingPt = ((p.fixed(0x00C4) ?: 1f) - 1f) * size / 2, shadow = look.shadow, fill = (look.fill ?: Fill.None).takeIf { it !is Fill.Solid }, outline = look.stroke,
        )
        val side = when (p[0x00C2] ?: 1) { 1 -> Alignment.CENTER; 2 -> Alignment.START; 3 -> Alignment.END; else -> Alignment.JUSTIFY }
        val lines = words.trimEnd().replace("\r\n", "\n").split('\r', '\n', '\u000B').map { SlideParagraph(listOf(run.copy(text = it)), alignment = side) }
        return SlideShape.TextBox(frame, lines, place = TextPlace(0f, 0f, 0f, 0f, wrap = false, warp = TextWarp.old(type, p[0x0147], p[0x0148])))
    }

    companion object {
        /**
         * The place between the corners [box], whose numbers are [unit] EMU each. Shapes that lie on their side have the place
         * of what one sees when that is what the file says ([seen]).
         */
        fun frame(box: IntArray, flags: Int, turn: Float, unit: Double, seen: Boolean = true): Frame {
            val across = flags and 0x40 != 0
            val down = flags and 0x80 != 0
            var w = (box[2].toLong() - box[0]) * unit
            var h = (box[3].toLong() - box[1]) * unit
            val (mx, my) = box[0] * unit + w / 2 to box[1] * unit + h / 2
            if (seen && ((turn.mod(360f) + 45) / 90).toInt() % 2 == 1) w = h.also { h = w }
            // They are turned first and mirrored then; newer files do it the other way round.
            val angle = (if (across != down) -turn else turn).mod(360f)
            return Frame((mx - w / 2).roundToLong(), (my - h / 2).roundToLong(), w.roundToLong().coerceAtLeast(0), h.roundToLong().coerceAtLeast(0), angle, across, down)
        }

        /** Where the text of a shape stands in it. */
        fun place(p: ArtProps): TextPlace {
            fun inset(id: Int, plain: Int) = (p[id] ?: plain) / 12700f
            val anchor = p[0x0087] ?: 0
            val grows = p.on(0x00BF, 0x2) == true
            val turned = when (p[0x0088] ?: 0) { 1, 3, 5 -> 90f; 2 -> 270f; else -> 0f } + (p[0x0089] ?: 0).coerceIn(0, 3) * 90f
            return TextPlace(
                inset(0x0081, 91440), inset(0x0082, 45720), inset(0x0083, 91440), inset(0x0084, 45720),
                anchor = when (anchor) { 1, 4 -> 1; 2, 5, 7, 9 -> 2; else -> 0 }, centered = anchor in 3..5 || anchor == 8 || anchor == 9,
                wrap = p[0x0085] != 2, fitted = grows, turned = turned.mod(360f),
            )
        }
    }
}
