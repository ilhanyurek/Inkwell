package com.office.app.ui.document

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.office.core.text.Alignment
import com.office.core.text.CharStyle
import com.office.core.text.Embed
import com.office.core.text.EmbedKind
import com.office.core.text.LINE_BREAK
import com.office.core.text.ListType
import com.office.core.text.ParaAttrs
import com.office.core.text.ParaLook
import com.office.core.text.ParagraphStyle as DocParagraphStyle
import com.office.core.text.RichText
import com.office.core.text.TextFormatting
import java.util.Locale

/**
 * Renders a [RichText] model inside a plain text field: character styles become spans,
 * paragraph attributes become paragraph styles, and list markers are inserted visually
 * (they are not part of the editable text).
 *
 * Every line that the text itself ends becomes a paragraph of its own on the screen. The line ends are not shown as
 * such: behind them the text field would leave an empty line.
 */
class RichTextTransformation(
    private val model: RichText,
    private val baseSize: TextUnit,
    private val mutedColor: Color,
    private val accentColor: Color,
    private val embeds: Map<Int, Embed> = emptyMap(),
    /** Text shown in place of an embed; an empty string hides it (bookmarks and similar markers). */
    private val embedLabel: (Embed) -> String = { "" },
    private val chipBackground: Color = Color.Transparent,
    /**
     * Embeds drawn over the text (tables, pictures) with the space to leave for them. A paragraph
     * holding only such an embed becomes one empty line of that height.
     */
    private val blockHeights: Map<Int, TextUnit> = emptyMap(),
    /** Resolves the document's own fonts, colours, indents, spacing and list numbers; null for plain rendering. */
    private val formatting: TextFormatting? = null,
    /** Page background, used to keep document colours readable in the dark theme. */
    private val background: Color = Color.Unspecified,
    /** Small pictures: next to text they stand in its line instead of having one of their own. */
    private val signs: Map<Int, Sign> = emptyMap(),
) : VisualTransformation {

    /** Room for a picture between letters: how many times as wide as [SIGN] it is, and how high in sp. */
    data class Sign(val wide: Float, val high: Float)

    /** Where a drawn embed sits: its offset in the model and in the transformed text, and on which side of the page. */
    data class BlockAnchor(val offset: Int, val transformedOffset: Int, val embedId: Int, val alignment: Alignment = Alignment.START, val inLine: Boolean = false)

    /** A paragraph with a background or lines around it: from its first character shown to its last, and its left edge in sp. */
    data class Framed(val paragraph: Int, val start: Int, val end: Int, val left: Float, val look: ParaLook)

    /** Filled by [filter]; read after layout to place the block views. */
    var blockAnchors: List<BlockAnchor> = emptyList()
        private set
    var framed: List<Framed> = emptyList()
        private set

    private var places = IntArray(0)

    /** Where the character at [offset] of the model is in the transformed text. */
    fun placeOf(offset: Int): Int = places.getOrElse(offset) { 0 }

    /** One line of the text itself in the transformed text; [first] of its paragraph, or only there for the [picture] it holds. */
    private class Line(val start: Int, val end: Int, val first: Boolean, val picture: Int? = null)

    override fun filter(text: AnnotatedString): TransformedText {
        if (text.text != model.text || model.isBlank) {
            blockAnchors = emptyList()
            framed = emptyList()
            places = IntArray(0)
            return TransformedText(text, OffsetMapping.Identity)
        }

        val src = model.text
        val out = AnnotatedString.Builder(src.length + 16)
        val origToTrans = IntArray(src.length + 1)
        val transToOrig = ArrayList<Int>(src.length + 16)
        /** Something that is not in the text but stands for the character at [offset]. */
        fun show(s: String, offset: Int) {
            out.append(s)
            repeat(s.length) { transToOrig += offset }
        }

        val starts = model.lineStarts()
        val anchors = ArrayList<BlockAnchor>()
        val frames = ArrayList<Framed>()
        var number = 0
        val labels = formatting?.let { f -> runCatching { f.listLabels(model.paras) }.getOrNull() }
        var previousLook: ParaLook? = null
        for (p in model.paras.indices) {
            val attrs = model.paras[p]
            val start = starts[p]
            val end = if (p + 1 < starts.size) starts[p + 1] - 1 else src.length
            // A paragraph that holds one drawn block (table, picture, page break) and nothing else visible.
            val block = blockIn(start, end)
            val ownLook = formatting?.let { f -> runCatching { f.paraLook(attrs) }.getOrNull() }
            val look = if (block != null) null else ownLook
            val side = if (attrs.alignment != Alignment.START) attrs.alignment else ownLook?.alignment ?: Alignment.START

            // Space between paragraphs: an empty line of that height, mapped to the paragraph start.
            if (look != null && p > 0) {
                val gapPt = previousLook?.let { formatting?.spaceBetween(it, look) } ?: look.spaceBefore
                if (gapPt >= 1f) {
                    val gapStart = out.length
                    show(EMPTY, start)
                    out.addStyle(SpanStyle(fontSize = 1.sp), gapStart, out.length)
                    out.addStyle(ParagraphStyle(lineHeight = (gapPt.coerceAtMost(72f) * baseSize.value / 11f).sp, lineHeightStyle = WHOLE_LINE), gapStart, out.length)
                }
            }
            previousLook = look
            var paraStart = out.length

            if (block != null) {
                val (blockOffset, blockId) = block
                number = 0
                anchors += BlockAnchor(blockOffset, out.length, blockId, side)
                // One invisible character per model character keeps the caret mapping one-to-one.
                for (k in start until end) {
                    origToTrans[k] = out.length
                    show(EMPTY, k)
                }
                origToTrans[end] = out.length
                if (end < src.length) show(EMPTY, end)
                out.addStyle(ParagraphStyle(lineHeight = blockHeights.getValue(blockId), lineHeightStyle = WHOLE_LINE), paraStart, out.length)
                continue
            }

            // A picture next to text has a line of its own, with everything that cannot be seen behind it.
            var i = start
            var closed = false
            val lines = ArrayList<Line>()
            fun picture(at: Int) {
                val from = out.length
                val id = model.styles[at].embedId!!
                anchors += BlockAnchor(at, from, id, side)
                do { origToTrans[i] = out.length; show(EMPTY, i); i++ } while (i <= at || i < end && unseen(i))
                closed = i == end
                if (closed) { origToTrans[end] = out.length; if (end < src.length) show(EMPTY, end) }
                lines += Line(from, out.length, false, id)
            }
            // Those that the paragraph begins with stand above it, number and all.
            while (!closed) picture((i until end).firstOrNull { !unseen(it) }?.takeIf(::standsAlone) ?: break)
            paraStart = out.length

            val label = labels?.getOrNull(p)
            number = if (attrs.list == ListType.NUMBERED && label == null) number + 1 else 0
            val marker = when {
                label != null -> if (label.text.isEmpty()) "" else label.text + "\u2002"
                attrs.list == ListType.NONE -> ""
                attrs.list == ListType.BULLET -> "\u2022\u2002"
                else -> "$number.\u2002"
            }
            val page = look?.fill?.let { Color(it) } ?: background
            var maxFontSp = baseSize.value * headingFactor(attrs.style)
            var runs = 0
            if (marker.isNotEmpty() && !closed) {
                // The number of a heading looks like the heading, that of a list like its text, in the colour of the app.
                val own = label?.let { formatting?.runLook(attrs, CharStyle.PLAIN) }?.let { lookSpanStyle(it, baseSize.value, page) }
                out.pushStyle(if (own == null) SpanStyle(color = accentColor) else if (attrs.list == ListType.NONE) own else own.copy(color = accentColor))
                show(marker, i)
                out.pop()
            }

            var lineStart = paraStart
            fun endLine() {
                if (out.length > lineStart) lines += Line(lineStart, out.length, lines.all { it.picture != null })
                lineStart = out.length
            }
            // Characters of this paragraph, grouped into style runs.
            while (i < end) {
                val st = model.styles[i]
                if (standsAlone(i)) {
                    endLine()
                    picture(i)
                    lineStart = out.length
                    continue
                }
                val sign = signs[st.embedId]
                if (sign != null) {
                    origToTrans[i] = out.length
                    show(EMPTY, i)
                    anchors += BlockAnchor(i, out.length, st.embedId!!, side, inLine = true)
                    show(SIGN, i)
                    out.addStyle(SpanStyle(color = Color.Transparent, fontSize = baseSize, textGeometricTransform = TextGeometricTransform(scaleX = sign.wide)), out.length - SIGN.length, out.length)
                    show(EMPTY, i)
                    maxFontSp = maxOf(maxFontSp, sign.high)
                    i++
                    continue
                }
                if (src[i] == LINE_BREAK) {
                    origToTrans[i] = out.length
                    show(EMPTY, i)
                    endLine()
                    i++
                    continue
                }
                if (st.embedId != null) {
                    val embed = embeds[st.embedId]
                    val chip = embed?.let(embedLabel).orEmpty().ifEmpty { EMPTY }
                    // A page break between words has a line of its own.
                    val breaks = embed != null && st.embedId in blockHeights && embed.kind == EmbedKind.FIELD
                    if (breaks) endLine()
                    val chipStart = out.length
                    origToTrans[i] = chipStart
                    show(if (breaks) PAGE_BREAK else chip, i)
                    if (embed != null && chip != EMPTY) out.addStyle(embedSpan(embed), chipStart, out.length)
                    if (breaks) endLine()
                    i++
                    continue
                }
                var j = i + 1
                while (j < end && model.styles[j] == st && src[j] != LINE_BREAK) j++
                val runLook = formatting?.let { f -> runCatching { f.runLook(attrs, st) }.getOrNull() }
                if (runLook?.hidden == true) {
                    for (k in i until j) origToTrans[k] = out.length
                    i = j
                    continue
                }
                if (runLook != null) {
                    val sp = lookFontSp(runLook, baseSize.value)
                    if (runs == 0 || sp > maxFontSp) maxFontSp = sp
                    runs++
                } else {
                    runFontSp(st)?.let { if (it > maxFontSp) maxFontSp = it }
                }
                val spanStart = out.length
                for (k in i until j) {
                    origToTrans[k] = spanStart + (k - i)
                    transToOrig += k
                }
                // Capital letters are only a look; a sign that would become two stays as it is.
                if (runLook?.caps == true) {
                    val locale = runLook.language?.let(Locale::forLanguageTag) ?: Locale.getDefault()
                    for (k in i until j) out.append(src[k].toString().uppercase(locale).singleOrNull() ?: src[k])
                } else out.append(src, i, j)
                (if (runLook != null) lookSpanStyle(runLook, baseSize.value, page) else charSpan(st))?.let { out.addStyle(it, spanStart, out.length) }
                i = j
            }
            val textEnd = out.length
            if (!closed) {
                origToTrans[end] = out.length
                // Something has to be there for the caret, also on an empty last line.
                if (end < src.length || out.length == lineStart) show(EMPTY, end)
                endLine()
            }

            if (look == null) headingSpan(attrs.style)?.let { if (textEnd > paraStart) out.addStyle(it, paraStart, textEnd) }
            else if (runs == 0) maxFontSp = lookFontSp(formatting!!.runLook(attrs, model.typingStyleAt(start, formatting)), baseSize.value)
            if (textEnd == paraStart && out.length > paraStart) out.addStyle(SpanStyle(fontSize = maxFontSp.sp), paraStart, out.length)
            // Line height follows the largest text in the paragraph; an em value would be relative to
            // the body size and make the lines of a wrapped heading overlap.
            val multiplier = if (attrs.style == DocParagraphStyle.NORMAL || attrs.style == DocParagraphStyle.QUOTE) 1.5f else 1.25f
            val style = if (look != null) lookParagraphStyle(look, attrs, maxFontSp, label != null)
            else paragraphStyle(attrs.style, attrs.list != ListType.NONE, attrs.alignment, (maxFontSp * multiplier).sp)
            // Behind a line break the text goes on where the lines that wrap do.
            val next = style.copy(textIndent = style.textIndent?.let { TextIndent(it.restLine, it.restLine) })
            for (line in lines) {
                val own = line.picture?.let { ParagraphStyle(lineHeight = blockHeights.getValue(it), lineHeightStyle = WHOLE_LINE) }
                out.addStyle(own ?: if (line.first) style else next, line.start, line.end)
            }
            if (look != null && (look.fill != null || look.borders != null) && out.length > paraStart) {
                val left = style.textIndent?.let { minOf(it.firstLine.value, it.restLine.value) } ?: 0f
                frames += Framed(p, paraStart, out.length - 1, left, look)
            }
        }
        transToOrig += src.length
        blockAnchors = anchors
        framed = frames

        places = origToTrans
        val transformed = out.toAnnotatedString()
        val mapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int =
                origToTrans[offset.coerceIn(0, src.length)].coerceIn(0, transformed.length)

            override fun transformedToOriginal(offset: Int): Int =
                transToOrig[offset.coerceIn(0, transToOrig.size - 1)].coerceIn(0, src.length)
        }
        return TransformedText(transformed, mapping)
    }

    private fun embedSpan(e: Embed): SpanStyle = if (e.kind == EmbedKind.LINK) {
        SpanStyle(color = accentColor, textDecoration = TextDecoration.Underline)
    } else {
        SpanStyle(color = accentColor, background = chipBackground, fontSize = (baseSize.value * 0.85f).sp)
    }

    private fun charSpan(st: CharStyle): SpanStyle? {
        if (st == CharStyle.PLAIN) return null
        val decorations = buildList {
            if (st.underline) add(TextDecoration.Underline)
            if (st.strike) add(TextDecoration.LineThrough)
        }
        return SpanStyle(
            fontWeight = if (st.bold) FontWeight.Bold else null,
            fontStyle = if (st.italic) FontStyle.Italic else null,
            textDecoration = if (decorations.isEmpty()) null else TextDecoration.combine(decorations),
            fontSize = runFontSp(st)?.sp ?: TextUnit.Unspecified,
        )
    }

    /** Whether the embed at [k] is drawn, and not between letters. */
    private fun standsAlone(k: Int): Boolean = model.styles[k].embedId.let { it != null && it in blockHeights && it !in signs && embeds[it]?.kind != EmbedKind.FIELD }

    private fun unseen(k: Int): Boolean {
        val id = model.styles[k].embedId ?: return false
        val e = embeds[id]
        return id !in blockHeights && id !in signs && e != null && (e.wrapper != null || embedLabel(e).isEmpty())
    }

    /** Offset and id of the single drawn block in a paragraph whose other characters are invisible markers. */
    private fun blockIn(start: Int, end: Int): Pair<Int, Int>? {
        if (end <= start) return null
        var found: Pair<Int, Int>? = null
        for (k in start until end) {
            val id = model.styles[k].embedId ?: return null
            if (id in blockHeights) {
                if (found != null) return null
                found = k to id
            } else {
                val e = embeds[id] ?: return null
                if (e.wrapper == null && embedLabel(e).isNotEmpty()) return null
            }
        }
        return found
    }

    // --- rendering with the document's own formatting ------------------------------------------

    private fun lookParagraphStyle(look: ParaLook, attrs: ParaAttrs, maxFontSp: Float, hasLabel: Boolean): ParagraphStyle {
        // Indents are scaled down: the screen is much narrower than a page.
        val k = baseSize.value / 11f * 0.6f
        var left = (look.indentLeft * k).coerceIn(0f, 140f)
        var first = (left + look.firstLine * k).coerceIn(0f, 160f)
        if (attrs.list != ListType.NONE && !hasLabel && left == 0f && first == 0f) {
            first = baseSize.value * 0.4f
            left = baseSize.value * 1.6f
        }
        val line = when {
            look.lineExactPt != null -> maxOf(look.lineExactPt!! / 11f * baseSize.value, maxFontSp)
            else -> maxFontSp * 1.2f * (look.lineMultiple ?: 1f).coerceIn(0.9f, 3f)
        }
        return ParagraphStyle(
            textAlign = textAlign(if (attrs.alignment != Alignment.START) attrs.alignment else look.alignment ?: Alignment.START),
            textDirection = if (look.rtl) TextDirection.Rtl else TextDirection.Content,
            textIndent = if (left == 0f && first == 0f) null else TextIndent(firstLine = first.sp, restLine = left.sp),
            lineHeight = line.sp,
        )
    }

    /** Font size in sp of a run with an explicit size, or null for the paragraph's own size. */
    private fun runFontSp(st: CharStyle): Float? = st.sizePt?.let { (it / 11f * baseSize.value).coerceIn(9f, 56f) }

    private fun headingFactor(style: DocParagraphStyle): Float = when (style) {
        DocParagraphStyle.TITLE -> 1.85f
        DocParagraphStyle.HEADING1 -> 1.5f
        DocParagraphStyle.HEADING2 -> 1.3f
        DocParagraphStyle.HEADING3 -> 1.15f
        DocParagraphStyle.QUOTE, DocParagraphStyle.NORMAL -> 1f
    }

    private fun headingSpan(style: DocParagraphStyle): SpanStyle? {
        if (style == DocParagraphStyle.QUOTE) return SpanStyle(fontStyle = FontStyle.Italic, color = mutedColor)
        if (style == DocParagraphStyle.NORMAL) return null
        return SpanStyle(
            fontSize = (baseSize.value * headingFactor(style)).sp,
            fontWeight = if (style == DocParagraphStyle.TITLE) FontWeight.Normal else FontWeight.SemiBold,
            letterSpacing = if (style == DocParagraphStyle.TITLE) (-0.02).em else TextUnit.Unspecified,
        )
    }

    private fun paragraphStyle(style: DocParagraphStyle, list: Boolean, alignment: Alignment, lineHeight: TextUnit) = ParagraphStyle(
        textAlign = textAlign(alignment),
        textDirection = TextDirection.Content,
        textIndent = when {
            list -> TextIndent(firstLine = 0.4.em, restLine = 1.6.em)
            style == DocParagraphStyle.QUOTE -> TextIndent(firstLine = 1.2.em, restLine = 1.2.em)
            else -> null
        },
        lineHeight = lineHeight,
    )

    private fun textAlign(alignment: Alignment) = when (alignment) {
        Alignment.START -> TextAlign.Start
        Alignment.CENTER -> TextAlign.Center
        Alignment.END -> TextAlign.End
        Alignment.JUSTIFY -> TextAlign.Justify
    }

    companion object {
        /** Stands in the text for a small picture that is drawn over it. */
        const val SIGN = "\u25A3"
        /** Takes no room, but holds a line open and gives the caret a place. */
        private const val EMPTY = "\u200B"
        private const val PAGE_BREAK = "\u2013 \u2013 \u2013 \u2013 \u2013 \u2013 \u2013 \u2013"

        /** A line that is as high as it says, also at the edges of its paragraph. */
        private val WHOLE_LINE = LineHeightStyle(LineHeightStyle.Alignment.Top, LineHeightStyle.Trim.None)
    }
}
