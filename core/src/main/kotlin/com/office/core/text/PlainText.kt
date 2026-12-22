package com.office.core.text

object PlainTextCodec {
    fun read(bytes: ByteArray): TextDocument = read(TextFormat.read(bytes).first)

    fun read(text: String): TextDocument = TextDocument(text.split('\n').map { Paragraph.plain(it) })

    fun write(doc: TextDocument, format: TextFormat = TextFormat()): ByteArray {
        var number = 0
        return format.encode(
            doc.paragraphs.joinToString("\n") { p ->
                number = if (p.list == ListType.NUMBERED) number + 1 else 0
                when (p.list) {
                    ListType.BULLET -> "• "
                    ListType.NUMBERED -> "$number. "
                    else -> ""
                } + doc.readableText(p)
            },
        )
    }
}

/**
 * A deliberately small Markdown subset: headings, bullet and numbered lists, quotes, **bold**, *italic*, ~~strike~~.
 * Lines that were not changed are written back exactly as they were, whatever is in them.
 */
object MarkdownCodec {
    private val NUMBERED = Regex("""^(\d{1,9})[.)]\s+""")
    private val FENCE = Regex("""^ {0,3}(```+|~~~+)""")
    private const val PUNCTUATION = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"

    fun read(bytes: ByteArray): TextDocument = read(TextFormat.read(bytes).first)

    fun read(text: String): TextDocument {
        var fence: String? = null
        return TextDocument(
            text.split('\n').map { line ->
                val p = if (fence == null && !FENCE.containsMatchIn(line)) parseLine(line) else Paragraph.plain(line)
                fence = fence(line, fence)
                p.copy(source = line)
            },
        )
    }

    /** The mark that ends the block of code we are in after [line], or null outside of one. */
    private fun fence(line: String, open: String?): String? {
        val mark = FENCE.find(line)?.groupValues?.get(1)
        return when {
            open == null -> mark
            mark != null && mark[0] == open[0] && mark.length >= open.length && line.trim().all { it == mark[0] } -> null
            else -> open
        }
    }

    private fun parseLine(line: String): Paragraph {
        var body = line
        var style = ParagraphStyle.NORMAL
        var list = ListType.NONE
        when {
            body.startsWith("### ") -> { style = ParagraphStyle.HEADING3; body = body.substring(4) }
            body.startsWith("## ") -> { style = ParagraphStyle.HEADING2; body = body.substring(3) }
            body.startsWith("# ") -> { style = ParagraphStyle.HEADING1; body = body.substring(2) }
            body.startsWith("> ") -> { style = ParagraphStyle.QUOTE; body = body.substring(2) }
            RULE.matches(body) -> return Paragraph.plain(body)
            body.startsWith("- ") || body.startsWith("* ") || body.startsWith("+ ") -> { list = ListType.BULLET; body = body.substring(2) }
            NUMBERED.containsMatchIn(body) -> { list = ListType.NUMBERED; body = body.replaceFirst(NUMBERED, "") }
        }
        return Paragraph(parseInline(body), style, list).normalized()
    }

    /** A line across the page. */
    private val RULE = Regex("""^ {0,3}(?:(?:\* *){3,}|(?:- *){3,}|(?:_ *){3,})$""")

    /** Where the code that starts with the backticks at [i] ends; -1 when nothing closes it. */
    private fun codeEnd(s: String, i: Int): Int {
        var n = 0
        while (i + n < s.length && s[i + n] == '`') n++
        var j = i + n
        while (j < s.length) {
            if (s[j] != '`') { j++; continue }
            var m = 0
            while (j + m < s.length && s[j + m] == '`') m++
            if (m == n) return j + m
            j += m
        }
        return -1
    }

    private fun opens(s: String, i: Int, length: Int): Boolean {
        val next = s.getOrNull(i + length) ?: return false
        if (next.isWhitespace()) return false
        return s[i] != '_' || i == 0 || !s[i - 1].isLetterOrDigit()
    }

    private fun closes(s: String, i: Int, length: Int): Boolean {
        if (i == 0 || s[i - 1].isWhitespace()) return false
        return s[i] != '_' || s.getOrNull(i + length)?.isLetterOrDigit() != true
    }

    /** Whether something behind [from] closes what [mark] opened. */
    private fun closed(s: String, mark: String, from: Int): Boolean {
        var i = from
        while (i < s.length) {
            when {
                s[i] == '\\' -> i += 2
                s[i] == '`' -> i = codeEnd(s, i).let { if (it < 0) i + 1 else it }
                s.startsWith(mark, i) && closes(s, i, mark.length) && (mark.length == 2 || i > from) -> {
                    // A single star that belongs to a pair does not close a single one.
                    if (mark.length == 1 && s.getOrNull(i + 1) == s[i] && s.getOrNull(i + 2) != s[i]) i += 2 else return true
                }
                else -> i++
            }
        }
        return false
    }

    fun parseInline(s: String): List<TextRun> {
        val runs = ArrayList<TextRun>()
        var bold: String? = null
        var italic: String? = null
        var strike = false
        val buf = StringBuilder()
        fun flush() {
            if (buf.isEmpty()) return
            runs += TextRun(buf.toString(), bold = bold != null, italic = italic != null, strike = strike)
            buf.setLength(0)
        }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length && s[i + 1] in PUNCTUATION) { buf.append(s[i + 1]); i += 2; continue }
            if (c == '`') {
                val end = codeEnd(s, i).let { if (it < 0) i + 1 else it }
                buf.append(s, i, end)
                i = end
                continue
            }
            if (c == '*' || c == '_') {
                val two = "$c$c"
                if (s.startsWith(two, i)) {
                    if (bold == two && closes(s, i, 2) && !(italic == "$c" && s.getOrNull(i + 2) != c)) { flush(); bold = null; i += 2; continue }
                    if (bold == null && opens(s, i, 2) && closed(s, two, i + 2)) { flush(); bold = two; i += 2; continue }
                }
                if (italic == "$c" && closes(s, i, 1)) { flush(); italic = null; i++; continue }
                if (italic == null && opens(s, i, 1) && s.getOrNull(i + 1) != c && closed(s, "$c", i + 1)) { flush(); italic = "$c"; i++; continue }
            }
            if (s.startsWith("~~", i)) {
                if (strike && closes(s, i, 2)) { flush(); strike = false; i += 2; continue }
                if (!strike && opens(s, i, 2) && closed(s, "~~", i + 2)) { flush(); strike = true; i += 2; continue }
            }
            buf.append(c)
            i++
        }
        flush()
        return runs
    }

    /** Text with a backslash before what would be taken for formatting. */
    private fun escaped(s: String): String = buildString(s.length + 8) {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '`') {
                val end = codeEnd(s, i)
                if (end > 0) { append(s, i, end); i = end; continue }
            }
            val special = when (c) {
                '*' -> !(s.getOrNull(i - 1)?.isWhitespace() != false && s.getOrNull(i + 1)?.isWhitespace() != false)
                '_' -> s.getOrNull(i - 1)?.isLetterOrDigit() != true || s.getOrNull(i + 1)?.isLetterOrDigit() != true
                '~' -> s.getOrNull(i - 1) == '~' || s.getOrNull(i + 1) == '~'
                '\\' -> s.getOrNull(i + 1)?.let { it in PUNCTUATION } == true
                else -> false
            }
            if (special) append('\\')
            append(c)
            i++
        }
    }

    fun write(doc: TextDocument, format: TextFormat = TextFormat()): ByteArray {
        val lines = ArrayList<String>(doc.paragraphs.size)
        var fence: String? = null
        var number = 0
        doc.paragraphs.forEachIndexed { i, p ->
            val numbered = p.list == ListType.NUMBERED && fence == null
            if (numbered && number == 0) {
                // A list keeps the number it started with.
                number = p.source?.let { NUMBERED.find(it) }?.groupValues?.get(1)?.toIntOrNull() ?: 1
            } else if (numbered) number++ else number = 0
            val line = when {
                fence != null || FENCE.containsMatchIn(p.text) && p.style == ParagraphStyle.NORMAL && p.list == ListType.NONE -> p.text
                p.source != null && parseLine(p.source) == p.copy(source = null) && !(numbered && renumbered(doc.paragraphs, i)) -> p.source
                else -> prefix(p, number) + inline(doc, p)
            }
            fence = fence(line, fence)
            lines += line
        }
        return format.encode(lines.joinToString("\n"))
    }

    /** Whether an item before this one was added or taken away, so that its number is another one now. */
    private fun renumbered(all: List<Paragraph>, index: Int): Boolean {
        val source = all[index].source ?: return true
        val before = all.getOrNull(index - 1)?.takeIf { it.list == ListType.NUMBERED } ?: return false
        val previous = before.source?.let { NUMBERED.find(it) }?.groupValues?.get(1)?.toIntOrNull() ?: return true
        val own = NUMBERED.find(source)?.groupValues?.get(1)?.toIntOrNull() ?: return true
        // Lists may also give every item the same number.
        return own != previous + 1 && own != previous || renumbered(all, index - 1)
    }

    private fun prefix(p: Paragraph, number: Int): String = when {
        p.style == ParagraphStyle.HEADING1 || p.style == ParagraphStyle.TITLE -> "# "
        p.style == ParagraphStyle.HEADING2 -> "## "
        p.style == ParagraphStyle.HEADING3 -> "### "
        p.style == ParagraphStyle.QUOTE -> "> "
        p.list == ListType.BULLET -> p.source?.take(2)?.takeIf { it == "* " || it == "+ " } ?: "- "
        p.list == ListType.NUMBERED -> "$number. "
        else -> ""
    }

    private fun inline(doc: TextDocument, p: Paragraph): String = p.runs
        .filter { it.embedId == null || doc.embeds[it.embedId]?.kind == EmbedKind.LINK }
        .joinToString("") { r ->
            val text = r.embedId?.let { doc.embeds[it]?.label } ?: r.text
            // Marks next to a space would not count, so spaces stay outside of them.
            val core = text.trim()
            if (core.isEmpty()) return@joinToString text
            var t = escaped(core)
            if (r.strike) t = "~~$t~~"
            if (r.italic) t = "*$t*"
            if (r.bold) t = "**$t**"
            text.substring(0, text.indexOf(core)) + t + text.substring(text.indexOf(core) + core.length)
        }
}
