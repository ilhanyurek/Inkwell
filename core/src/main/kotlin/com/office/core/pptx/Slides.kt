package com.office.core.pptx

import com.office.core.docx.LayoutItem
import com.office.core.docx.TableLayout
import com.office.core.drawing.Edges
import com.office.core.drawing.Fill
import com.office.core.drawing.PictureChanges
import com.office.core.drawing.Shadow
import com.office.core.drawing.ShapeLook
import com.office.core.drawing.Stroke
import com.office.core.drawing.TextWarp
import com.office.core.text.Alignment
import com.office.core.text.ParaLook
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/** A place on a slide in EMUs (914400 per inch). What stands there is mirrored first and then turned clockwise around its middle, by [turned] degrees. */
data class Frame(
    val x: Long, val y: Long, val width: Long, val height: Long,
    val turned: Float = 0f, val flipH: Boolean = false, val flipV: Boolean = false,
) {
    /** Lies on its side, so that its width is what one sees as its height. */
    val onSide: Boolean get() = (abs(turned) % 180f).let { it > 45f && it < 135f }

    /** This place, given in the units of a group whose own space is [space], on the slide where the group stands at [group]. */
    fun inside(group: Frame, space: Frame): Frame {
        val sx = if (space.width == 0L) 1.0 else group.width.toDouble() / space.width
        val sy = if (space.height == 0L) 1.0 else group.height.toDouble() / space.height
        val w = width * if (onSide) sy else sx
        val h = height * if (onSide) sx else sy
        val mx = group.x + group.width / 2.0
        val my = group.y + group.height / 2.0
        var cx = group.x + (x + width / 2.0 - space.x) * sx
        var cy = group.y + (y + height / 2.0 - space.y) * sy
        var turn = turned
        if (group.flipH) { cx = 2 * mx - cx; turn = -turn }
        if (group.flipV) { cy = 2 * my - cy; turn = -turn }
        if (group.turned != 0f) {
            val a = group.turned * PI / 180
            val dx = cx - mx
            val dy = cy - my
            cx = mx + dx * cos(a) - dy * sin(a)
            cy = my + dx * sin(a) + dy * cos(a)
            turn += group.turned
        }
        return Frame((cx - w / 2).roundToLong(), (cy - h / 2).roundToLong(), w.roundToLong(), h.roundToLong(), turn.mod(360f), flipH != group.flipH, flipV != group.flipV)
    }
}

data class SlideRun(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val sizePt: Float? = null,
    /** ARGB colour, or null to use the theme text colour. */
    val color: Long? = null,
    val font: String? = null,
    val strike: Boolean = false,
    /** 1 superscript, -1 subscript, 0 normal. */
    val vertical: Int = 0,
    val highlight: Long? = null,
    val smallCaps: Boolean = false,
    /** The address a link leads to. */
    val link: String? = null,
    /** Room added between the letters, in points. */
    val spacingPt: Float = 0f,
    val shadow: Shadow? = null,
    /** What the letters are painted with when that is more than their [color]. */
    val fill: Fill? = null,
    /** The line around the letters. */
    val outline: Stroke? = null,
)

/** A picture that stands in front of a paragraph as its bullet. */
class SlideSign(val image: ByteArray, val path: String) {
    override fun equals(other: Any?) = other is SlideSign && other.path == path && other.image.size == image.size
    override fun hashCode() = path.hashCode()
}

data class SlideParagraph(
    val runs: List<SlideRun>,
    val level: Int = 0,
    /** The bullet or number in front of the text, as it is shown. */
    val marker: SlideRun? = null,
    val alignment: Alignment = Alignment.START,
    /** Indents and space around the paragraph; lengths are in points. */
    val look: ParaLook = ParaLook(),
    /** The kind of number the [marker] is, such as "arabicPeriod", for paragraphs that are counted. */
    val numbering: String? = null,
    /** The number itself. */
    val number: Int = 0,
    /** The list does not go on from the paragraphs in front, it begins here. */
    val startsList: Boolean = false,
    /** What is seen in place of the [marker], which has a dot for those who cannot show it. */
    val sign: SlideSign? = null,
) {
    val text get() = runs.joinToString("") { it.text }
    val bullet: Boolean get() = marker != null
}

/** Where the text stands in a shape; lengths are in points. */
data class TextPlace(
    val left: Float = 7.2f, val top: Float = 3.6f, val right: Float = 7.2f, val bottom: Float = 3.6f,
    /** 0 at the top, 1 in the middle, 2 at the bottom. */
    val anchor: Int = 0,
    /** The text as a whole stands in the middle, whatever way its lines are aligned. */
    val centered: Boolean = false,
    val wrap: Boolean = true,
    /** Text that does not fit is made smaller. */
    val shrinks: Boolean = false,
    /** The shape has been made as high as its text, so there is no more of it than fits. */
    val fitted: Boolean = false,
    /** Degrees the text is turned in the shape. */
    val turned: Float = 0f,
    val columns: Int = 1,
    val columnGap: Float = 0f,
    val warp: TextWarp? = null,
)

sealed class SlideShape {
    abstract val frame: Frame

    /** The same at another place. */
    abstract fun at(frame: Frame): SlideShape

    data class TextBox(
        override val frame: Frame,
        val paragraphs: List<SlideParagraph>,
        val look: ShapeLook = ShapeLook.NONE,
        val isTitle: Boolean = false,
        val place: TextPlace = TextPlace(),
        /** `cNvPr/@id` of the shape, used to edit its text; null for text we cannot edit. */
        val shapeId: String? = null,
    ) : SlideShape() {
        override fun at(frame: Frame) = copy(frame = frame)
        val text: String get() = paragraphs.joinToString("\n") { it.text }
    }

    data class Picture(
        override val frame: Frame, val image: ByteArray, val contentPath: String,
        val look: ShapeLook = ShapeLook.NONE,
        /** What is cut off at the edges of the picture. */
        val cut: Edges = Edges.NONE,
        val changes: PictureChanges = PictureChanges(),
    ) : SlideShape() {
        override fun at(frame: Frame) = copy(frame = frame)
        override fun equals(other: Any?) = other is Picture && other.frame == frame && other.contentPath == contentPath && other.cut == cut && other.changes == changes
        override fun hashCode() = frame.hashCode() * 31 + contentPath.hashCode()
    }

    /** A shape or a line without text. */
    data class Figure(override val frame: Frame, val look: ShapeLook) : SlideShape() {
        override fun at(frame: Frame) = copy(frame = frame)
    }

    /** A shape of a Word document with what is written in it. */
    data class Words(
        override val frame: Frame, val look: ShapeLook, val place: TextPlace, val items: List<LayoutItem>,
        /** The colour of letters that have none of their own. */
        val ink: Long? = null,
    ) : SlideShape() {
        override fun at(frame: Frame) = copy(frame = frame)
    }

    data class Table(override val frame: Frame, val layout: TableLayout) : SlideShape() {
        override fun at(frame: Frame) = copy(frame = frame)
    }

    data class Chart(override val frame: Frame, val chart: SlideChart) : SlideShape() {
        override fun at(frame: Frame) = copy(frame = frame)
    }
}

data class Slide(
    val shapes: List<SlideShape>,
    val background: Fill?,
    val notes: String,
    val path: String = "",
    /** What the master of the slide puts behind it, the same for many slides. */
    val backdrop: List<SlideShape> = emptyList(),
    /** Left out when the slides are presented. */
    val hidden: Boolean = false,
)

data class Presentation(val width: Long, val height: Long, val slides: List<Slide>) {
    val aspectRatio: Float get() = if (height == 0L) 16f / 9f else width.toFloat() / height
}
