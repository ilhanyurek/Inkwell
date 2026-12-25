package com.office.core.rtf

import com.office.core.text.ListType
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import java.util.BitSet

/**
 * Puts what was changed in a text into the RTF file that it was read from. All the rest stays as it stands there: fonts,
 * pictures, tables, headers and whatever else we do not show.
 */
internal class RtfSaver(private val src: ByteArray, private val doc: TextDocument) {
    private val file = RtfReader(src).read()
    private val old = file.paragraphs.ifEmpty { listOf(RtfParagraph(emptyList(), file.tail, file.tail, ParaProps(), CharProps(), emptyList(), emptyList(), Paragraph(emptyList()))) }

    /** One character of the file or of the text as it is now; [PAR] ends a paragraph. */
    private class Then(val ch: Char, val start: Int, val end: Int, val props: CharProps, val embed: Int?, val paragraph: Int)
    private class Now(val ch: Char, val run: TextRun?, val paragraph: Int)

    // --- the file as it will be ---------------------------------------------------------------------------------

    private var out = ByteArray(src.size + 4096)
    private var size = 0
    /** Up to where the old file was taken over or left out. */
    private var cursor = 0
    private var seam = true
    private var cuts: List<IntRange> = emptyList()

    private fun byte(b: Byte) {
        if (size == out.size) out = out.copyOf(size * 2)
        out[size++] = b
    }

    /** A control word goes on until something ends it: here that has to be a space. */
    private fun open(): Boolean {
        var i = size - 1
        while (i >= 0 && (out[i] in 48..57 || out[i] == '-'.code.toByte())) i--
        val letters = i
        while (i >= 0 && (out[i] in 97..122 || out[i] in 65..90)) i--
        if (i == letters || i < 0 || out[i] != '\\'.code.toByte()) return false
        var slashes = 0
        while (i >= 0 && out[i] == '\\'.code.toByte()) { slashes++; i-- }
        return slashes % 2 == 1
    }

    private fun join(next: Byte) {
        if ((next in 48..57 || next in 97..122 || next in 65..90 || next == '-'.code.toByte() || next == ' '.code.toByte()) && open()) byte(' '.code.toByte())
    }

    private fun say(s: String) {
        if (s.isEmpty()) return
        join(s[0].code.toByte())
        for (c in s) byte(c.code.toByte())
        seam = true
    }

    private fun copyTo(end: Int) {
        while (cursor < end) {
            val cut = cuts.firstOrNull { it.last >= cursor && it.first < end }
            val until = if (cut == null) end else maxOf(cut.first, cursor)
            if (until > cursor) {
                if (seam) join(src[cursor])
                seam = false
                while (size + until - cursor > out.size) out = out.copyOf(out.size * 2)
                System.arraycopy(src, cursor, out, size, until - cursor)
                size += until - cursor
                cursor = until
            }
            if (cut != null) leave(minOf(cut.last + 1, maxOf(end, cut.last + 1)))
        }
    }

    /** Leaves everything out until [end], but not braces whose other half stays. */
    private fun leave(end: Int) {
        if (end <= cursor) return
        var closing = 0
        var opening = 0
        var i = cursor
        while (i < end) {
            when (src[i].toInt().toChar()) {
                '\\' -> i++
                '{' -> opening++
                '}' -> if (opening > 0) opening-- else closing++
            }
            i++
        }
        cursor = end
        seam = true
        say("}".repeat(closing) + "{".repeat(opening))
    }

    // --- the change ---------------------------------------------------------------------------------------------

    fun save(): ByteArray {
        val now = doc.paragraphs
        val origins = now.map { p -> p.source?.takeIf { it.startsWith(RtfReader.ORIGIN) }?.removePrefix(RtfReader.ORIGIN)?.toIntOrNull()?.takeIf { it in old.indices } }
        val pairs = rising(origins)
        cursor = file.head
        val steps = (listOf(0 to 0) + pairs.filter { it.first > 0 && it.second > 0 }) + listOf(old.size to now.size)
        for (k in 0 until steps.size - 1) block(steps[k].first, steps[k + 1].first, steps[k].second, steps[k + 1].second)
        cuts = emptyList()
        copyTo(src.size)
        return front() + out.copyOf(size)
    }

    /** The longest row of paragraphs that stand in the order they had, as pairs of their numbers then and now. */
    private fun rising(origins: List<Int?>): List<Pair<Int, Int>> {
        val ends = ArrayList<Int>()
        val before = IntArray(origins.size) { -1 }
        for ((i, o) in origins.withIndex()) {
            if (o == null) continue
            var lo = 0
            var hi = ends.size
            while (lo < hi) { val mid = (lo + hi) / 2; if (origins[ends[mid]]!! < o) lo = mid + 1 else hi = mid }
            if (lo < ends.size && origins[ends[lo]] == o) continue
            if (lo > 0) before[i] = ends[lo - 1]
            if (lo == ends.size) ends += i else ends[lo] = i
        }
        val out = ArrayList<Pair<Int, Int>>()
        var i = ends.lastOrNull() ?: -1
        while (i >= 0) { out += origins[i]!! to i; i = before[i] }
        return out.asReversed()
    }

    private fun block(from: Int, to: Int, nowFrom: Int, nowTo: Int) {
        if (to - from == nowTo - nowFrom && (from until to).all { same(old[it].shown, doc.paragraphs[nowFrom + it - from]) }) {
            if (to > from) { cuts = emptyList(); copyTo(old[to - 1].end) }
            return
        }
        val then = ArrayList<Then>()
        for (k in from until to) {
            old[k].chars.mapTo(then) { Then(it.ch, it.start, it.end, it.props, it.embed, k) }
            then += Then(PAR, old[k].mark, old[k].end, old[k].markProps, null, k)
        }
        val now = ArrayList<Now>()
        for (j in nowFrom until nowTo) {
            for (r in doc.paragraphs[j].runs) if (r.embedId != null) now += Now(EMBED, r, j) else r.text.forEach { now += Now(it, r, j) }
            now += Now(PAR, null, j)
        }
        Change(then, now, align(then, now)).write()
    }

    private fun same(a: Paragraph, b: Paragraph) = a.list == b.list && a.alignment == b.alignment && a.style == b.style && a.runs.filter { it.text.isNotEmpty() } == b.runs.filter { it.text.isNotEmpty() }

    /** For each character of the file the one it is now, or -1. Words stay together. */
    private fun align(then: List<Then>, now: List<Now>): IntArray {
        val a = words(then.size) { then[it].ch }
        val b = words(now.size) { now[it].ch }
        fun equal(i: Int, j: Int): Boolean {
            val x = a[i]
            val y = b[j]
            if (x.last - x.first != y.last - y.first) return false
            return (0..x.last - x.first).all { k -> then[x.first + k].let { t -> now[y.first + k].let { n -> t.ch == n.ch && t.embed == n.run?.embedId } } }
        }
        val match = IntArray(then.size) { -1 }
        // New paragraphs at the end belong to the last one, whose mark comes behind them. A table has none.
        val end = if (old[then.last().paragraph].table) 0 else 1
        if (end == 1) match[then.lastIndex] = now.lastIndex
        fun pair(i: Int, j: Int) { for (k in 0..a[i].last - a[i].first) match[a[i].first + k] = b[j].first + k }
        var front = 0
        while (front < a.size - end && front < b.size - end && equal(front, front)) { pair(front, front); front++ }
        var back = end
        while (back < a.size - front && back < b.size - front && equal(a.size - 1 - back, b.size - 1 - back)) { pair(a.size - 1 - back, b.size - 1 - back); back++ }
        val n = a.size - front - back
        val m = b.size - front - back
        if (n == 0 || m == 0 || n.toLong() * m > 9_000_000) return match
        val best = Array(n + 1) { IntArray(m + 1) }
        val eq = Array(n) { i -> BitSet(m).also { s -> for (j in 0 until m) if (equal(front + i, front + j)) s.set(j) } }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
            best[i][j] = if (eq[i][j]) best[i + 1][j + 1] + 1 else maxOf(best[i + 1][j], best[i][j + 1])
        var i = 0
        var j = 0
        while (i < n && j < m) when {
            eq[i][j] -> { pair(front + i, front + j); i++; j++ }
            best[i + 1][j] >= best[i][j + 1] -> i++
            else -> j++
        }
        return match
    }

    private fun words(size: Int, at: (Int) -> Char): List<IntRange> {
        val out = ArrayList<IntRange>()
        var i = 0
        while (i < size) {
            var k = i + 1
            if (at(i).isLetterOrDigit()) while (k < size && at(k).isLetterOrDigit()) k++
            out += i until k
            i = k
        }
        return out
    }

    /** Writes one part of the text. [match] says what [then] is [now]. */
    private inner class Change(private val then: List<Then>, private val now: List<Now>, private val match: IntArray) {
        private val pending = StringBuilder()
        private var pendingWords = ""
        /** The paragraph now for which something was written already. */
        private var begun = -1
        /** Whether the words about the paragraph were changed in this one. */
        private var altered = false
        /** Whether text stands behind a table in the same paragraph. */
        private var loose = false
        /** Old paragraphs whose bullet or number stays, by the paragraphs they are now. */
        private val labelled = HashMap<Int, Int>()

        fun write() {
            cuts = cuts()
            var i = 0
            var j = 0
            while (i < then.size || j < now.size) when {
                i < then.size && match[i] == j -> { keep(then[i], now[j]); i++; j++ }
                i < then.size && match[i] < 0 && !(j < now.size && replaces(i, j)) -> {
                    flush()
                    copyTo(then[i].start)
                    leave(then[i].end)
                    i++
                }
                else -> { insert(i, now[j]); j++ }
            }
            flush()
        }

        /** Whether what is new comes in the place of the old character [i]: there it looks the same. */
        private fun replaces(i: Int, j: Int): Boolean {
            val nextKept = (i until then.size).firstOrNull { match[it] >= 0 }?.let { match[it] } ?: now.size
            return j < nextKept
        }

        private fun cuts(): List<IntRange> {
            val out = ArrayList<IntRange>()
            var at = 0
            var lastMark = -1
            for (k in then.first().paragraph..then.last().paragraph) {
                val p = old[k]
                val begins = if (at == 0) now.firstOrNull()?.paragraph else if (lastMark >= 0) now.getOrNull(lastMark + 1)?.paragraph else null
                if (begins != null && doc.paragraphs[begins].list == p.shown.list && p.labels.isNotEmpty()) labelled[begins] = k else out += p.labels
                for ((place, range) in p.fields) {
                    if (range.any { match[at + it] >= 0 }) continue
                    val before = (at + range.first - 1 downTo 0).firstOrNull { match[it] >= 0 }?.let { match[it] } ?: -1
                    val after = (at + range.last + 1 until then.size).firstOrNull { match[it] >= 0 }?.let { match[it] } ?: now.size
                    if (after == before + 1) out += place
                }
                // Pages and sections of which nothing is left.
                if (at > 0 && lastMark < 0) out += p.breaks.filter { it.first < (p.chars.firstOrNull()?.start ?: p.mark) }
                if ((at..at + p.chars.size).all { match[it] < 0 }) out += p.breaks
                at += p.chars.size + 1
                lastMark = match[at - 1]
            }
            return out.distinct().sortedBy { it.first }
        }

        /** The text goes on with [n], which stands in the old paragraph [k]. */
        private fun begin(n: Now, k: Int) {
            if (begun == n.paragraph) return
            begun = n.paragraph
            altered = false
            val p = doc.paragraphs[n.paragraph]
            val was = old[k]
            if (differs(p, was) || was.table && n.run?.embedId.let { it == null || doc.embeds[it]?.block != true }) { altered = true; say(about(p, was)) }
            if (p.list != ListType.NONE && n.paragraph !in labelled) {
                val label = was.labels.firstOrNull()?.takeIf { was.shown.list == p.list }
                say(label?.let { String(src, it.first, it.last - it.first + 1, Charsets.ISO_8859_1) } ?: RtfWriter.label(p.list, 1))
            }
        }

        private fun keep(t: Then, n: Now) {
            val changed = t.ch != PAR && n.run != null && t.embed == null && !alike(t.props, n)
            if (t.ch == PAR) { flush(); mark(t, n); return }
            if (!changed) {
                flush()
                if (old[t.paragraph].table && begun == n.paragraph) say("\\par ")
                copyTo(t.start)
                begin(n, t.paragraph)
                copyTo(t.end)
                return
            }
            // Only what stands between two such characters may keep them apart.
            val words = look(n, t.props)
            if (pending.isEmpty() || words != pendingWords || (cursor until t.start).any { src[it] > 32 }) {
                flush()
                copyTo(t.start)
                begin(n, t.paragraph)
                pendingWords = words
            }
            pending.append(t.ch)
            leave(maxOf(t.end, cursor))
        }

        private fun insert(i: Int, n: Now) {
            val last = then.getOrNull(i - 1)?.takeIf { it.ch != PAR || i == then.size }
            val next = then.getOrNull(i)
            // In the place of a character, else behind the one before it, or in front of the first one.
            val place = if (next != null && (last == null || next.ch != PAR && match[i] < 0 && next.embed == null)) next else last!!
            if (n.ch == PAR) {
                flush()
                if (place === next) copyTo(next.start)
                begin(n, place.paragraph)
                val was = old[place.paragraph]
                val p = doc.paragraphs[n.paragraph]
                loose = false
                say(if (altered) "\\par" + about(null, was) else if (differs(p, was)) "{" + about(p, was) + "\\par}" else "\\par")
                begun = -1
                return
            }
            if (last != null && place === last && old[last.paragraph].table) loose = true
            val words = look(n, place.props)
            if (pending.isEmpty() || words != pendingWords) {
                flush()
                if (place === next) copyTo(next.start)
                begin(n, place.paragraph)
                pendingWords = words
            }
            if (n.run?.embedId != null) { flush(); say(RtfWriter.picture(doc.embeds[n.run.embedId]).orEmpty()) } else pending.append(n.ch)
        }

        /** The mark at the end of a paragraph, which says what the whole paragraph is like. */
        private fun mark(t: Then, n: Now) {
            copyTo(t.start)
            begin(n, t.paragraph)
            val was = old[t.paragraph]
            val p = doc.paragraphs[n.paragraph]
            begun = -1
            if (loose) { say("\\par "); loose = false; return }
            if (t.end == t.start) {
                // The end of the text is the mark of the last paragraph.
                if (!was.table && differs(p, was)) say(about(p, was))
                return
            }
            if (differs(p, was)) {
                say("{" + about(p, was))
                copyTo(t.end)
                say("}")
            } else copyTo(t.end)
            if (altered) say(about(null, was))
        }

        private fun flush() {
            if (pending.isEmpty()) return
            val text = RtfWriter.escape(pending.toString())
            val wide = pending.any { it.code >= 0x80 }
            say(if (pendingWords.isEmpty() && !wide) text else "{$pendingWords${if (wide) "\\uc1" else ""} $text}")
            pending.clear()
        }
    }

    // --- looks --------------------------------------------------------------------------------------------------

    /** A heading that was none before has to say that it is bold and large. */
    private fun run(n: Now): TextRun {
        val p = doc.paragraphs[n.paragraph]
        val r = n.run!!
        val was = p.source?.takeIf { it.startsWith(RtfReader.ORIGIN) }?.removePrefix(RtfReader.ORIGIN)?.toIntOrNull()?.let(old::getOrNull)
        val size = RtfWriter.sizeOf(p.style)
        return if (size == null || was?.shown?.style == p.style) r else r.copy(bold = true, sizePt = r.sizePt ?: (size / 2f))
    }

    private fun alike(p: CharProps, n: Now): Boolean {
        val r = run(n)
        return r.bold == p.bold && r.italic == p.italic && r.underline == p.underline && r.strike == p.strike && r.sizePt == p.halfPoints?.let { it / 2f } && r.extraXml == extra(p)
    }

    private val extras = HashMap<CharProps, String?>()
    private fun extra(p: CharProps): String? = extras.getOrPut(p) { file.extra(p) }

    /** Looks that stand somewhere in the file, by what we say about them. */
    private val known: Map<String?, CharProps> by lazy {
        HashMap<String?, CharProps>().also { m -> for (p in old) for (c in p.chars) if (c.embed == null) m.putIfAbsent(extra(c.props), c.props) }
    }

    /** The words that make text look like [n] where it would look like [p]. */
    private fun look(n: Now, p: CharProps): String {
        if (n.run == null || n.run.embedId != null) return ""
        val r = run(n)
        return buildString {
            if (r.bold != p.bold) append(if (r.bold) "\\b" else "\\b0")
            if (r.italic != p.italic) append(if (r.italic) "\\i" else "\\i0")
            if (r.underline != p.underline) append(if (r.underline) "\\ul" else "\\ulnone")
            if (r.strike != p.strike) append(if (r.strike) "\\strike" else "\\strike0")
            val half = r.sizePt?.let { (it * 2).toInt() }
            if (half != p.halfPoints) append("\\fs").append(half ?: 24)
            if (r.extraXml != extra(p)) {
                val k = known[r.extraXml] ?: CharProps()
                if (k.font != p.font && k.font >= 0) append("\\f").append(k.font)
                if (k.color != p.color) append("\\cf").append(k.color)
                if (k.back != p.back) append("\\highlight").append(k.back).append("\\chcbpat").append(k.back)
                if (k.raise != p.raise) append(if (k.raise > 0) "\\super" else if (k.raise < 0) "\\sub" else "\\nosupersub")
            }
        }
    }

    private fun differs(p: Paragraph, was: RtfParagraph) = p.alignment != was.shown.alignment || p.list != was.shown.list || p.style != was.shown.style

    private val newStyles = LinkedHashMap<ParagraphStyle, Int>()
    private val newLists = LinkedHashMap<ListType, Int>()

    /** The words that make a paragraph like [p] out of what [was] there, or, without [p], make it again what it was. */
    private fun about(p: Paragraph?, was: RtfParagraph): String {
        val words = was.props.words
        if (p == null) return "\\pard" + words.joinToString("")
        fun String.name() = drop(1).takeWhile { it.isLetter() }
        val kept = words.filterNot { w ->
            w.name().let { n ->
                n in ALIGNMENT && p.alignment != was.shown.alignment || (n == "s" || n == "outlinelevel") && p.style != was.shown.style ||
                    p.list != was.shown.list && (n in LIST || w.startsWith("{"))
            }
        }
        return buildString {
            append("\\pard")
            kept.forEach(::append)
            if (p.alignment != was.shown.alignment) append(RtfWriter.alignment(p.alignment))
            if (p.style != was.shown.style) {
                append("\\s").append(styleNumber(p.style))
                RtfWriter.level(p.style).let { if (it >= 0) append("\\outlinelevel").append(it) }
            }
            if (p.list != was.shown.list && p.list != ListType.NONE)
                append("\\ls").append(newLists.getOrPut(p.list) { (file.lists.maxOrNull() ?: 0) + newLists.size + 1 }).append("\\ilvl0\\fi-360\\li720")
        }
    }

    private fun styleNumber(style: ParagraphStyle): Int {
        if (style == ParagraphStyle.NORMAL) return 0
        val name = RtfWriter.nameOf(style).lowercase()
        return file.styles.entries.firstOrNull { it.value == name }?.key ?: newStyles.getOrPut(style) { (file.styles.keys.maxOrNull() ?: 0) + newStyles.size + 1 }
    }

    /** What stands in front of the text, with the styles and lists that are new. */
    private fun front(): ByteArray {
        val body = out.copyOf(size)
        val more = java.util.TreeMap<Int, String>()
        fun add(table: String, entries: String, whole: (String) -> String) {
            if (entries.isEmpty()) return
            val at = file.tables[table]
            if (at != null) more[at] = entries else more[file.head] = more[file.head].orEmpty() + whole(entries)
        }
        add("styles", newStyles.entries.joinToString("") { (s, n) -> "{\\s$n ${RtfWriter.nameOf(s)};}" }) { "{\\stylesheet{\\s0 Normal;}$it}" }
        add("lists", newLists.keys.joinToString("") { RtfWriter.list(it) }) { "{\\*\\listtable$it}" }
        add("overrides", newLists.entries.joinToString("") { (l, n) -> RtfWriter.override(l, n) }) { "{\\*\\listoverridetable$it}" }
        size = 0
        cursor = 0
        seam = true
        cuts = emptyList()
        for ((at, what) in more) { copyTo(at); say(what) }
        copyTo(file.head)
        val front = out.copyOf(size)
        out = body
        size = body.size
        return front
    }

    private companion object {
        const val PAR = '\u2029'
        const val EMBED = com.office.core.text.EMBED_CHAR
        val ALIGNMENT = setOf("ql", "qc", "qr", "qj", "qd", "qk", "qt")
        val LIST = setOf("ls", "ilvl", "fi", "li", "lin", "tx", "tqr", "tqc", "tqdec", "tb")
    }
}
