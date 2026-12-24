package com.office.core.text

import com.office.core.drawing.Fill
import com.office.core.drawing.Shadow
import com.office.core.drawing.Stroke

/** How a run of text really looks once styles and direct formatting are combined. */
data class RunLook(
    val font: String? = null,
    val sizePt: Float? = null,
    /** ARGB, or null for the automatic text colour. */
    val color: Long? = null,
    /** ARGB background behind the text (highlight or shading). */
    val highlight: Long? = null,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    /** 1 superscript, -1 subscript, 0 normal. */
    val vertical: Int = 0,
    val caps: Boolean = false,
    val smallCaps: Boolean = false,
    /** Hidden text, which is neither printed nor shown in Word. */
    val hidden: Boolean = false,
    /** The language of the text, such as "tr-TR". */
    val language: String? = null,
    /** Room added between the letters, in points; negative where they stand closer. */
    val spacingPt: Float = 0f,
    val shadow: Shadow? = null,
    /** What the letters are painted with when that is more than their [color]. */
    val fill: Fill? = null,
    /** The line around the letters. */
    val outline: Stroke? = null,
    /** How far the letters stand above their line, in points; negative below it. */
    val raisedPt: Float = 0f,
    /** How wide the letters are next to those of the font. */
    val stretch: Float = 1f,
)

/** A line beside something, such as one side of a cell; null colour stands for the automatic one. [widthPt] is that of all its parts together. */
data class BorderLine(
    val widthPt: Float, val color: Long?,
    /** Name of the pattern of dots and dashes as [Stroke] has them; null for a line without gaps. */
    val dash: String? = null,
    /** How wide the lines and the gaps between them are, one after the other, where it is more than one line. */
    val stripes: List<Float> = emptyList(),
) {
    companion object {
        /** The line that Word files give this [name], or null for none; [size] is how wide they say it is, in points. */
        fun named(name: String?, size: Float, color: Long?): BorderLine? {
            val w = size.coerceIn(0.25f, 12f)
            fun of(vararg stripes: Float) = BorderLine(stripes.sum(), color, stripes = stripes.toList())
            return when (name) {
                null, "nil", "none" -> null
                "double", "doubleWave" -> of(w, w, w)
                "triple" -> of(w, w, w, w, w)
                "dotted" -> BorderLine(w, color, "sysDot")
                "dashed" -> BorderLine(w, color, "dash")
                "dashSmallGap" -> BorderLine(w, color, "sysDash")
                "dotDash", "dashDotStroked" -> BorderLine(w, color, "sysDashDot")
                "dotDotDash" -> BorderLine(w, color, "sysDashDotDot")
                "thinThickSmallGap", "thinThickLargeGap" -> of(FINE, if ("Large" in name) w else FINE, w)
                "thickThinSmallGap", "thickThinLargeGap" -> of(w, if ("Large" in name) w else FINE, FINE)
                "thinThickMediumGap" -> of(w / 2, w / 2, w)
                "thickThinMediumGap" -> of(w, w / 2, w / 2)
                "thinThickThinSmallGap" -> of(FINE, FINE, w, FINE, FINE)
                "thinThickThinMediumGap" -> of(w / 2, w / 2, w, w / 2, w / 2)
                "thinThickThinLargeGap" -> of(FINE, w, w, w, FINE)
                "single", "thick", "wave", "threeDEmboss", "threeDEngrave", "outset", "inset" -> BorderLine(w, color)
                // Rows of small pictures, which can only stand around a page.
                else -> BorderLine(FINE, color)
            }
        }

        private const val FINE = 0.75f
    }
}

/** A line on one side of a paragraph and how far it is away from the text, in points. */
data class ParaBorder(val line: BorderLine, val spacePt: Float = 1f)

/** The lines around a paragraph. Paragraphs with the same ones share a box, with [between] separating them. */
data class ParaBorders(
    val top: ParaBorder? = null,
    val bottom: ParaBorder? = null,
    val left: ParaBorder? = null,
    val right: ParaBorder? = null,
    val between: ParaBorder? = null,
)

/** A place in the line, measured from the left edge of the text, that a tab moves on to. */
data class TabStop(val at: Float, val kind: Kind = Kind.LEFT, /** Fills the way to it, such as the dots in a table of contents. */ val leader: Char? = null) {
    enum class Kind { LEFT, CENTER, RIGHT, DECIMAL }
}

/** Paragraph layout once styles, list levels and direct formatting are combined. Lengths are in points. */
data class ParaLook(
    val indentLeft: Float = 0f,
    val indentRight: Float = 0f,
    /** Extra indent of the first line; negative for a hanging indent. */
    val firstLine: Float = 0f,
    val spaceBefore: Float = 0f,
    val spaceAfter: Float = 0f,
    /** Line spacing as a multiple of single spacing, or null when [lineExactPt] applies. */
    val lineMultiple: Float? = null,
    val lineExactPt: Float? = null,
    /** Alignment that is spelled out in the paragraph or comes from its style; counts when the paragraph has none in the model. */
    val alignment: Alignment? = null,
    val pageBreakBefore: Boolean = false,
    /** No space between neighbouring paragraphs of the same style. */
    val contextualSpacing: Boolean = false,
    val styleId: String? = null,
    /** The paragraph runs from right to left. */
    val rtl: Boolean = false,
    /** Stays on the same page as the paragraph behind it. */
    val keepNext: Boolean = false,
    /** ARGB background of the whole paragraph. */
    val fill: Long? = null,
    val borders: ParaBorders? = null,
    val tabs: List<TabStop> = emptyList(),
    /** The way between the tab stops that nobody has set; null where the file does not say it. */
    val tabEvery: Float? = null,
    /** [lineExactPt] is the least height of a line rather than its exact one. */
    val lineAtLeast: Boolean = false,
    /** All lines stay on one page. */
    val keepLines: Boolean = false,
    /** Leaves no single line of the paragraph alone on a page. */
    val widowControl: Boolean = true,
    /** Its lines keep to the rows of the page where it has some. */
    val onGrid: Boolean = true,
    /** The distance of these rows, in points; 0 where there are none. */
    val gridPt: Float = 0f,
    /** Lines that end with a line break are as wide as the others when the text is justified. */
    val fullBreaks: Boolean = false,
)

/** The marker of a list paragraph, e.g. "2.1" or "•", and its nesting level. */
data class ListLabel(val text: String, val level: Int)

/** Resolves the look of text for the editor; implemented per file format. */
interface TextFormatting {
    fun runLook(paragraph: ParaAttrs, style: CharStyle): RunLook
    fun paraLook(paragraph: ParaAttrs): ParaLook
    /** One entry per paragraph: its list marker, or null when it has none or it cannot be computed. */
    fun listLabels(paragraphs: List<ParaAttrs>): List<ListLabel?>

    /** Whether the space below a paragraph and the one above the next add up; otherwise the larger of them counts. */
    val addsSpace: Boolean get() = false

    /** The space between two paragraphs, in points. */
    fun spaceBetween(above: ParaLook, below: ParaLook): Float {
        val same = above.styleId == below.styleId
        val after = if (same && above.contextualSpacing) 0f else above.spaceAfter
        val before = if (same && below.contextualSpacing) 0f else below.spaceBefore
        return if (addsSpace) after + before else maxOf(after, before)
    }

    /** The style that Word keeps for an empty paragraph: what is typed there looks like this. */
    fun markStyle(paragraph: ParaAttrs): CharStyle? = null

    /** Whether text of this style shows [attr], be it from the text itself or from the styles of the paragraph. */
    fun shows(paragraph: ParaAttrs, style: CharStyle, attr: InlineAttr): Boolean = runLook(paragraph, style).let {
        when (attr) {
            InlineAttr.BOLD -> it.bold
            InlineAttr.ITALIC -> it.italic
            InlineAttr.UNDERLINE -> it.underline
            InlineAttr.STRIKE -> it.strike
        }
    }

    /** [style] with [attr] switched [on] or off, also where the styles of the paragraph say otherwise. */
    fun switched(paragraph: ParaAttrs, style: CharStyle, attr: InlineAttr, on: Boolean): CharStyle = style.with(attr, on)

    /** [paragraph] with this [alignment], also where its style says otherwise. */
    fun aligned(paragraph: ParaAttrs, alignment: Alignment): ParaAttrs = paragraph.copy(alignment = alignment)
}
