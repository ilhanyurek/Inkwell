package com.office.core.text

data class CharStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val sizePt: Float? = null,
    /** Set on the single [EMBED_CHAR] that stands for an embedded object. */
    val embedId: Int? = null,
    val extraXml: String? = null,
) {
    /** The style text typed next to this character should get (never an embed). */
    val forTyping: CharStyle get() = if (embedId == null) this else copy(embedId = null)

    companion object {
        val PLAIN = CharStyle()
        fun of(run: TextRun) = CharStyle(run.bold, run.italic, run.underline, run.strike, run.sizePt, run.embedId, run.extraXml)
    }
}

enum class InlineAttr { BOLD, ITALIC, UNDERLINE, STRIKE }

/** A line break inside a paragraph, as opposed to the `\n` between two of them. */
const val LINE_BREAK = '\u2028'

data class ParaAttrs(
    val style: ParagraphStyle = ParagraphStyle.NORMAL,
    val list: ListType = ListType.NONE,
    val alignment: Alignment = Alignment.START,
    val extraXml: String? = null,
    val customStyleId: String? = null,
    val numXml: String? = null,
    val numType: ListType = ListType.NONE,
    val source: String? = null,
) {
    /** The attributes of plain body text; the end of a section stays where it is. */
    fun cleared() = ParaAttrs(extraXml = ParagraphXml.endOf(extraXml))
}

/**
 * Immutable editing model behind the document editor: one string where paragraphs are
 * separated by `\n`, a style per character, and attributes per paragraph. A line break within a paragraph is a
 * [LINE_BREAK].
 *
 * The UI hands every keystroke's new text to [applyEdit], which diffs it against the
 * current text so formatting survives edits made by any IME.
 */
class RichText private constructor(
    val text: String,
    val styles: List<CharStyle>,
    val paras: List<ParaAttrs>,
) {
    init {
        require(styles.size == text.length) { "styles must match text length" }
        require(paras.size == text.count { it == '\n' } + 1) { "one ParaAttrs per paragraph" }
    }

    val paragraphCount get() = paras.size

    /** Nothing has been written or set yet. */
    val isBlank: Boolean get() = text.isEmpty() && paras.first() == ParaAttrs()

    fun lineIndexAt(offset: Int): Int {
        var n = 0
        val end = offset.coerceIn(0, text.length)
        for (i in 0 until end) if (text[i] == '\n') n++
        return n
    }

    /** Start offsets of each paragraph. */
    fun lineStarts(): IntArray {
        val out = IntArray(paras.size)
        var k = 1
        for (i in text.indices) if (text[i] == '\n') out[k++] = i + 1
        return out
    }

    fun lineRange(index: Int): IntRange {
        val starts = lineStarts()
        val start = starts[index]
        val end = if (index + 1 < starts.size) starts[index + 1] - 1 else text.length
        return start until end
    }

    fun styleAt(offset: Int): CharStyle = styles.getOrNull(offset) ?: CharStyle.PLAIN

    /**
     * Style a character typed at [cursor] would get: that of the preceding character on the same line. On an empty
     * line it goes on like the paragraph before it, or the one behind it, when that is of the same kind.
     */
    fun typingStyleAt(cursor: Int, formatting: TextFormatting? = null): CharStyle {
        val at = cursor.coerceIn(0, text.length)
        val start = if (at == 0) 0 else text.lastIndexOf('\n', at - 1) + 1
        for (i in at - 1 downTo start) if (styles[i].embedId == null) return styles[i]
        val end = text.indexOf('\n', at).let { if (it < 0) text.length else it }
        for (i in at until end) if (styles[i].embedId == null) return styles[i]
        val line = lineIndexAt(at)
        formatting?.markStyle(paras[line])?.let { return it }
        fun like(other: Int) = paras[other].style == paras[line].style && paras[other].customStyleId == paras[line].customStyleId
        var i = start - 1
        var n = line - 1
        while (n >= 0 && like(n)) {
            i--
            while (i >= 0 && text[i] != '\n') { if (styles[i].embedId == null) return styles[i]; i-- }
            n--
        }
        i = end + 1
        n = line + 1
        while (n < paras.size && like(n)) {
            while (i < text.length && text[i] != '\n') { if (styles[i].embedId == null) return styles[i]; i++ }
            i++
            n++
        }
        return CharStyle.PLAIN
    }

    /**
     * Replaces [start, end) with [insert]. Inserted characters take [insertStyle].
     *
     * What is left of a paragraph keeps its attributes: Enter in front of a heading moves the heading down, Enter
     * behind it starts body text, and taking away the empty line above a heading leaves it a heading.
     */
    fun replace(start: Int, end: Int, insert: String, insertStyle: CharStyle): RichText {
        val s = start.coerceIn(0, text.length)
        val e = end.coerceIn(s, text.length)
        val firstLine = lineIndexAt(s)
        val removedBreaks = (s until e).count { text[it] == '\n' }
        val addedBreaks = insert.count { it == '\n' }
        val lineStart = if (s == 0) 0 else text.lastIndexOf('\n', s - 1) + 1
        val lastStart = if (e == 0) 0 else text.lastIndexOf('\n', e - 1) + 1
        val lastEnd = text.indexOf('\n', e).let { if (it < 0) text.length else it }

        val newText = text.substring(0, s) + insert + text.substring(e)
        val newStyles = ArrayList<CharStyle>(newText.length)
        newStyles.addAll(styles.subList(0, s))
        val typed = insertStyle.forTyping
        repeat(insert.length) { i -> newStyles.add(if (insert[i] == '\n') CharStyle.PLAIN else typed) }
        newStyles.addAll(styles.subList(e, styles.size))

        val newParas = ArrayList<ParaAttrs>(paras.size - removedBreaks + addedBreaks)
        newParas.addAll(paras.subList(0, firstLine))
        val first = paras[firstLine]
        val last = paras[firstLine + removedBreaks]
        val front = s > lineStart
        val behind = e < lastEnd
        if (addedBreaks == 0) {
            val whole = when {
                removedBreaks == 0 -> first
                // Nothing of the first one is left, so what stays is the last one.
                !front && insert.isEmpty() && (behind || e == lastStart) -> last
                // The mark at the end of the last one is what stays, and with it the end of its section.
                else -> first.copy(extraXml = ParagraphXml.join(ParagraphXml.withoutEnd(first.extraXml), ParagraphXml.endOf(last.extraXml)))
            }
            newParas += whole
        } else {
            val heading = first.style != ParagraphStyle.NORMAL && first.style != ParagraphStyle.QUOTE
            // A paragraph split off a heading continues as body text; lists continue as lists.
            val next = first.copy(style = if (heading) ParagraphStyle.NORMAL else first.style, extraXml = ParagraphXml.forNext(first.extraXml))
            val opens = front || insert[0] != '\n'
            newParas += if (!opens && heading && behind) next else first.copy(extraXml = ParagraphXml.withoutEnd(first.extraXml))
            repeat(addedBreaks - 1) { newParas += next }
            newParas += when {
                !behind -> next.copy(extraXml = ParagraphXml.join(next.extraXml, ParagraphXml.endOf(last.extraXml)))
                removedBreaks > 0 -> last
                else -> last.copy(extraXml = ParagraphXml.withoutStart(last.extraXml))
            }
        }
        newParas.addAll(paras.subList(firstLine + 1 + removedBreaks, paras.size))
        return RichText(newText, newStyles, newParas)
    }

    /**
     * Inserts the embed [embedId] as a paragraph of its own at [offset], splitting the current
     * paragraph when needed. Returns the new model and the offset of the embed character.
     */
    fun insertEmbedParagraph(offset: Int, embedId: Int): Pair<RichText, Int> {
        val s = offset.coerceIn(0, text.length)
        val pre = if (s > 0 && text[s - 1] != '\n') "\n" else ""
        val post = if (s == text.length || text[s] != '\n') "\n" else ""
        val inserted = replace(s, s, pre + EMBED_CHAR + post, CharStyle.PLAIN)
        val at = s + pre.length
        val styled = inserted.mapStyles(at..at) { CharStyle(embedId = embedId) }
        val line = styled.lineIndexAt(at)
        // The empty line made behind it starts anew as well: nobody wants a bullet there.
        val fresh = if (post.isNotEmpty() && line + 1 < styled.paras.size && styled.lineRange(line + 1).isEmpty()) line..line + 1 else line..line
        return styled.withParas(fresh) { it.cleared() } to at
    }

    /** Points the embed character at [offset] to another embed (after its content was edited). */
    fun withEmbedId(offset: Int, embedId: Int): RichText =
        if (styles.getOrNull(offset)?.embedId == null) this else mapStyles(offset..offset) { it.copy(embedId = embedId) }

    /** Removes the embed character at [offset] together with the paragraph break it leaves behind. */
    fun removeEmbedParagraph(offset: Int): RichText {
        if (styles.getOrNull(offset)?.embedId == null) return this
        val line = lineRange(lineIndexAt(offset))
        val alone = line.first == offset && line.last == offset
        return when {
            !alone -> replace(offset, offset + 1, "", CharStyle.PLAIN)
            offset > 0 -> replace(offset - 1, offset + 1, "", CharStyle.PLAIN)
            offset + 1 < text.length -> replace(offset, offset + 2, "", CharStyle.PLAIN)
            else -> replace(offset, offset + 1, "", CharStyle.PLAIN)
        }
    }

    /**
     * Applies a whole-text change coming from a text field. Returns the new model, or
     * this model unchanged when the edit was interpreted as a command (e.g. Enter on an
     * empty list item ends the list instead of adding a line).
     */
    fun applyEdit(newText: String, typingStyle: CharStyle, cursor: Int? = null): RichText {
        if (newText == text) return this
        val (prefix, removedEnd, inserted) = changeTo(newText, cursor)

        if (inserted == "\n" && removedEnd == prefix) {
            val line = lineIndexAt(prefix)
            val range = lineRange(line)
            if (paras[line].list != ListType.NONE && range.isEmpty()) {
                return withParas(line..line) { it.copy(list = ListType.NONE) }
            }
        }
        // Backspace at the start of a list item first removes the bullet.
        if (inserted.isEmpty() && removedEnd - prefix == 1 && text[prefix] == '\n') {
            val next = lineIndexAt(prefix) + 1
            if (next < paras.size && paras[next].list != ListType.NONE && lineRange(next).first == prefix + 1 && newText.length == text.length - 1) {
                // Only treat it as "remove bullet" when the cursor was at the start of that list line.
                return withParas(next..next) { it.copy(list = ListType.NONE) }
            }
        }
        return replace(prefix, removedEnd, clean(inserted), typingStyle)
    }

    /** Text from elsewhere: one kind of line end, and no signs that stand for pictures and the like in another place. */
    private fun clean(s: String): String =
        if (s.none { it == '\r' || it == '\u2029' || it == '\u000B' || it == EMBED_CHAR }) s
        else s.replace("\r\n", "\n").replace('\r', '\n').replace('\u2029', '\n').replace('\u000B', LINE_BREAK).replace(EMBED_CHAR.toString(), "")

    /** One change of the text: [start, end) gives way to [inserted]. */
    data class Change(val start: Int, val end: Int, val inserted: String)

    /**
     * What was changed to get [newText]. Of several equal letters or empty lines in a row the text alone does not tell
     * which one was typed or deleted; [cursor], its place in the new text, does.
     */
    fun changeTo(newText: String, cursor: Int? = null): Change {
        if (cursor != null && cursor in 0..newText.length) {
            val tail = newText.length - cursor
            if (tail <= text.length && text.regionMatches(text.length - tail, newText, cursor, tail)) {
                val end = text.length - tail
                var prefix = 0
                val max = minOf(end, cursor)
                while (prefix < max && text[prefix] == newText[prefix]) prefix++
                return Change(prefix, end, newText.substring(prefix, cursor))
            }
        }
        var prefix = 0
        val maxPrefix = minOf(text.length, newText.length)
        while (prefix < maxPrefix && text[prefix] == newText[prefix]) prefix++
        var suffix = 0
        val maxSuffix = minOf(text.length, newText.length) - prefix
        while (suffix < maxSuffix && text[text.length - 1 - suffix] == newText[newText.length - 1 - suffix]) suffix++
        return Change(prefix, text.length - suffix, newText.substring(prefix, newText.length - suffix))
    }

    /** Switches [attr] on, or off when all of the text shows it already; [formatting] knows what the styles add. */
    fun toggleInline(start: Int, end: Int, attr: InlineAttr, formatting: TextFormatting? = null): RichText {
        if (start >= end) return this
        val range = start until end
        fun lines(each: (Int, ParaAttrs) -> Unit) {
            var line = lineIndexAt(start)
            for (i in range) if (text[i] == '\n') line++ else if (styles[i].embedId == null) each(i, paras[line])
        }
        var allOn = true
        lines { i, p -> if (allOn && !(formatting?.shows(p, styles[i], attr) ?: styles[i].has(attr))) allOn = false }
        val newStyles = styles.toMutableList()
        lines { i, p -> newStyles[i] = formatting?.switched(p, styles[i], attr, !allOn) ?: styles[i].with(attr, !allOn) }
        return RichText(text, newStyles, paras)
    }

    fun setSize(start: Int, end: Int, sizePt: Float?): RichText =
        if (start >= end) this else mapStyles(start until end) { it.copy(sizePt = sizePt) }

    fun clearFormatting(start: Int, end: Int): RichText =
        if (start >= end) this else mapStyles(start until end) { CharStyle(embedId = it.embedId) }

    private fun mapStyles(range: IntRange, f: (CharStyle) -> CharStyle): RichText {
        val newStyles = styles.toMutableList()
        for (i in range) if (text[i] != '\n') newStyles[i] = f(newStyles[i])
        return RichText(text, newStyles, paras)
    }

    /** Paragraph indices touched by the selection [start, end]. */
    fun paragraphsIn(start: Int, end: Int): IntRange = lineIndexAt(start)..lineIndexAt(maxOf(start, end))

    fun withParas(lines: IntRange, f: (ParaAttrs) -> ParaAttrs): RichText {
        val newParas = paras.toMutableList()
        for (i in lines) if (i in newParas.indices) newParas[i] = f(newParas[i])
        return RichText(text, styles, newParas)
    }

    /** Gives the paragraphs this [style]; with [toggle] they go back to body text when all of them have it already. */
    fun setParagraphStyle(start: Int, end: Int, style: ParagraphStyle, toggle: Boolean = true): RichText {
        val lines = paragraphsIn(start, end)
        val allSame = toggle && lines.all { paras[it].style == style }
        val target = if (allSame) ParagraphStyle.NORMAL else style
        return withParas(lines) { it.copy(style = target, list = if (target == ParagraphStyle.NORMAL) it.list else ListType.NONE) }
    }

    fun toggleList(start: Int, end: Int, type: ListType): RichText {
        val lines = paragraphsIn(start, end)
        val allSame = lines.all { paras[it].list == type }
        // A list right below another one of the same kind goes on with its numbers and looks.
        val above = if (allSame) null else paras.getOrNull(lines.first - 1)?.takeIf { it.list == type && it.numType == type && !it.numXml.isNullOrEmpty() }
        return withParas(lines) {
            when {
                allSame -> it.copy(list = ListType.NONE)
                above != null && it.numType != type -> it.copy(list = type, style = ParagraphStyle.NORMAL, numXml = above.numXml, numType = type)
                else -> it.copy(list = type, style = ParagraphStyle.NORMAL)
            }
        }
    }

    fun setAlignment(start: Int, end: Int, alignment: Alignment, formatting: TextFormatting? = null): RichText =
        withParas(paragraphsIn(start, end)) { formatting?.aligned(it, alignment) ?: it.copy(alignment = alignment) }

    fun findAll(query: String, ignoreCase: Boolean = true): List<IntRange> {
        if (query.isEmpty()) return emptyList()
        val out = ArrayList<IntRange>()
        var i = text.indexOf(query, 0, ignoreCase)
        while (i >= 0) {
            out += i until i + query.length
            i = text.indexOf(query, i + query.length, ignoreCase)
        }
        return out
    }

    fun replaceAll(query: String, replacement: String, ignoreCase: Boolean = true): Pair<RichText, Int> {
        val hits = findAll(query, ignoreCase)
        var model = this
        for (h in hits.asReversed()) model = model.replace(h.first, h.last + 1, replacement, model.styleAt(h.first))
        return model to hits.size
    }

    fun toDocument(lossy: Boolean = false, embeds: Map<Int, Embed> = emptyMap()): TextDocument {
        val starts = lineStarts()
        val paragraphs = paras.indices.map { i ->
            val start = starts[i]
            val end = if (i + 1 < starts.size) starts[i + 1] - 1 else text.length
            val runs = ArrayList<TextRun>()
            var runStart = start
            for (k in start + 1..end) {
                if (k == end || styles[k] != styles[runStart]) {
                    if (k > runStart) {
                        val st = styles[runStart]
                        runs += TextRun(text.substring(runStart, k).replace(LINE_BREAK, '\n'), st.bold, st.italic, st.underline, st.strike, st.sizePt, st.embedId, st.extraXml)
                    }
                    runStart = k
                }
            }
            val a = paras[i]
            Paragraph(runs, a.style, a.list, a.alignment, a.extraXml, a.customStyleId, a.numXml, a.numType, a.source).normalized()
        }
        return TextDocument(paragraphs, lossy, embeds)
    }

    /** What has to stand in another text, between its first [head] and its last [tail] characters, to make it this one. */
    internal class Patch(val head: Int, val tail: Int, val text: String, val styles: List<CharStyle>, val firstPara: Int, val paraTail: Int, val paras: List<ParaAttrs>)

    /** How this text differs from [other]. */
    internal fun since(other: RichText): Patch {
        val most = minOf(text.length, other.text.length)
        val shift = other.text.length - text.length
        var head = 0
        while (head < most && text[head] == other.text[head] && styles[head] == other.styles[head]) head++
        var tail = 0
        while (tail < most - head && (text.length - 1 - tail).let { text[it] == other.text[it + shift] && styles[it] == other.styles[it + shift] }) tail++
        val mostParas = minOf(paras.size, other.paras.size)
        var first = 0
        while (first < mostParas && paras[first] == other.paras[first]) first++
        var last = 0
        while (last < mostParas - first && paras[paras.size - 1 - last] == other.paras[other.paras.size - 1 - last]) last++
        return Patch(
            head, tail, text.substring(head, text.length - tail), ArrayList(styles.subList(head, styles.size - tail)),
            first, last, ArrayList(paras.subList(first, paras.size - last)),
        )
    }

    internal fun patched(p: Patch): RichText = RichText(
        text.substring(0, p.head) + p.text + text.substring(text.length - p.tail),
        styles.subList(0, p.head) + p.styles + styles.subList(styles.size - p.tail, styles.size),
        paras.subList(0, p.firstPara) + p.paras + paras.subList(paras.size - p.paraTail, paras.size),
    )

    override fun equals(other: Any?) =
        other is RichText && other.text == text && other.styles == styles && other.paras == paras

    override fun hashCode() = text.hashCode()

    companion object {
        fun empty() = RichText("", emptyList(), listOf(ParaAttrs()))

        fun plain(text: String) = RichText(text, List(text.length) { CharStyle.PLAIN }, List(text.count { it == '\n' } + 1) { ParaAttrs() })

        fun fromDocument(doc: TextDocument): RichText {
            if (doc.paragraphs.isEmpty()) return empty()
            val sb = StringBuilder()
            val styles = ArrayList<CharStyle>()
            val paras = ArrayList<ParaAttrs>()
            doc.paragraphs.forEachIndexed { i, p ->
                if (i > 0) {
                    sb.append('\n'); styles.add(CharStyle.PLAIN)
                }
                for (r in p.runs) {
                    val st = CharStyle.of(r)
                    for (ch in r.text) { sb.append(if (ch == '\n') LINE_BREAK else ch); styles.add(st) }
                }
                paras.add(p.attrs())
            }
            return RichText(sb.toString(), styles, paras)
        }
    }
}

private fun Paragraph.attrs() = ParaAttrs(style, list, alignment, extraXml, customStyleId, numXml, numType, source)

fun CharStyle.has(attr: InlineAttr) = when (attr) {
    InlineAttr.BOLD -> bold
    InlineAttr.ITALIC -> italic
    InlineAttr.UNDERLINE -> underline
    InlineAttr.STRIKE -> strike
}

fun CharStyle.with(attr: InlineAttr, on: Boolean) = when (attr) {
    InlineAttr.BOLD -> copy(bold = on)
    InlineAttr.ITALIC -> copy(italic = on)
    InlineAttr.UNDERLINE -> copy(underline = on)
    InlineAttr.STRIKE -> copy(strike = on)
}
