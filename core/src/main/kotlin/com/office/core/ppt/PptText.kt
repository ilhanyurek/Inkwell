package com.office.core.ppt

import com.office.core.docx.Symbols
import com.office.core.drawing.Shadow
import com.office.core.ole.ArtLook
import com.office.core.ole.Rec
import com.office.core.pptx.SlideParagraph
import com.office.core.pptx.SlideRun
import com.office.core.pptx.SlideSign
import com.office.core.pptx.TextReader
import com.office.core.text.Alignment
import com.office.core.text.ParaLook
import com.office.core.text.TabStop

/** Reads one value after the other. */
private class Reader(val r: Rec, var at: Int = 0) {
    val more: Boolean get() = at < r.size
    fun u16() = r.u16(at).also { at += 2 }
    fun i16() = r.i16(at).also { at += 2 }
    fun i32() = r.i32(at).also { at += 4 }
}

/** What one place in the file says about paragraphs; null where it says nothing and what lies beneath counts. Lengths are in 1/576 inch. */
internal class ParaSays(
    val bullet: Boolean? = null, val ownFont: Boolean? = null, val ownColor: Boolean? = null, val ownSize: Boolean? = null,
    val sign: Int? = null, val font: Int? = null, val size: Int? = null, val color: Int? = null, val align: Int? = null,
    /** Percent of the height of a line, or negative for a length. */
    val line: Int? = null, val before: Int? = null, val after: Int? = null,
    val left: Int? = null, /** Where the first line begins, counted from the edge like [left]. */ val indent: Int? = null, val tabs: List<TabStop>? = null, val rtl: Boolean? = null,
    /** The way between two stops that nobody has set. */
    val every: Int? = null,
) {
    fun over(b: ParaSays) = ParaSays(
        bullet ?: b.bullet, ownFont ?: b.ownFont, ownColor ?: b.ownColor, ownSize ?: b.ownSize, sign ?: b.sign, font ?: b.font, size ?: b.size, color ?: b.color, align ?: b.align,
        line ?: b.line, before ?: b.before, after ?: b.after, left ?: b.left, indent ?: b.indent, tabs ?: b.tabs, rtl ?: b.rtl, every ?: b.every,
    )

    companion object {
        val EMPTY = ParaSays()
    }
}

internal class RunSays(
    val bold: Boolean? = null, val italic: Boolean? = null, val underline: Boolean? = null, val font: Int? = null, val symbols: Int? = null, val size: Int? = null,
    val color: Int? = null, val position: Int? = null, /** Which entry of the list that newer versions added belongs to this text. */ val extra: Int? = null,
    val shadow: Boolean? = null,
) {
    fun over(b: RunSays) = RunSays(bold ?: b.bold, italic ?: b.italic, underline ?: b.underline, font ?: b.font, symbols ?: b.symbols, size ?: b.size, color ?: b.color, position ?: b.position, extra, shadow ?: b.shadow)

    companion object {
        val EMPTY = RunSays()
    }
}

/** Numbers in front of paragraphs, which only newer versions know. */
internal class Counted(val on: Boolean?, val kind: Int?, val start: Int?, /** A picture that stands there instead. */ val picture: Int?)

private fun Reader.paragraph(): ParaSays {
    val has = i32()
    fun bit(n: Int) = has and (1 shl n) != 0
    val flags = if (has and 0xF != 0) u16() else 0
    fun flag(n: Int) = if (bit(n)) flags and (1 shl n) != 0 else null
    val sign = if (bit(7)) u16() else null
    val font = if (bit(4)) u16() else null
    val size = if (bit(6)) i16() else null
    val color = if (bit(5)) i32() else null
    val align = if (bit(11)) u16() else null
    val line = if (bit(12)) i16() else null
    val before = if (bit(13)) i16() else null
    val after = if (bit(14)) i16() else null
    val left = if (bit(8)) i16() else null
    val indent = if (bit(10)) i16() else null
    val every = if (bit(15)) u16() else null
    val tabs = if (bit(20)) tabs() else null
    if (bit(16)) u16()
    if (has and (7 shl 17) != 0) u16()
    val rtl = if (bit(21)) u16() == 1 else null
    return ParaSays(flag(0), flag(1), flag(2), flag(3), sign, font, size, color, align, line, before, after, left, indent, tabs, rtl, every)
}

private fun Reader.tabs(): List<TabStop> = List(u16().coerceAtMost((r.size - at).coerceAtLeast(0) / 4)) {
    val place = i16() / 8f
    TabStop(place, when (u16()) { 1 -> TabStop.Kind.CENTER; 2 -> TabStop.Kind.RIGHT; 3 -> TabStop.Kind.DECIMAL; else -> TabStop.Kind.LEFT })
}.sortedBy { it.at }

private fun Reader.run(): RunSays {
    val has = i32()
    fun bit(n: Int) = has and (1 shl n) != 0
    val flags = if (has and 0xFFFF != 0) u16() else 0
    fun flag(n: Int) = if (bit(n)) flags and (1 shl n) != 0 else null
    val font = if (bit(16)) u16() else null
    if (bit(21)) u16()
    if (bit(22)) u16()
    val symbols = if (bit(23)) u16() else null
    val size = if (bit(17)) u16().takeIf { it in 1..4000 } else null
    val color = if (bit(18)) i32() else null
    val position = if (bit(19)) i16() else null
    return RunSays(flag(0), flag(1), flag(2), font, symbols, size, color, position, if (has and 0x3C00 != 0) flags ushr 10 and 0xF else null, flag(4))
}

private fun Reader.counted(): Counted {
    val has = i32()
    val picture = if (has and (1 shl 23) != 0) u16().takeIf { it != 0xFFFF } else null
    val on = if (has and (1 shl 25) != 0) u16() != 0 else null
    val scheme = has and (1 shl 24) != 0
    return Counted(on, if (scheme) u16() else null, if (scheme) u16() else null, picture)
}

/** The entries of the list that belongs to a text; which of them counts is said where its letters are. */
private fun counts(r: Rec): List<Counted> {
    val read = Reader(r)
    val out = ArrayList<Counted>()
    while (read.more && out.size < 1000) {
        out += read.counted()
        if (read.i32() and (1 shl 20) != 0) read.i32()
        val special = read.i32()
        for (bit in listOf(0, 1, 2, 6)) if (special and (1 shl bit) != 0) read.u16()
        if (special and 0x20 != 0) read.i32()
        if (special and 0x200 != 0) read.at += 4 * read.i32().coerceIn(0, 10_000)
    }
    return out
}

/** The styles of a master: for each kind of text how its five levels look. */
internal class PptStyles(master: Rec?, private val environment: Rec?) {
    private class Level(val para: ParaSays, val run: RunSays, val counted: Counted? = null)

    private val kinds = HashMap<Int, List<Level>>()
    private val known = HashMap<Int, Level>()
    private val plainPara = environment?.child(0x0FA5)?.let { r -> runCatching { Reader(r, 2).paragraph() }.getOrNull() } ?: ParaSays.EMPTY
    private val plainRun = environment?.child(0x0FA4)?.let { r -> runCatching { Reader(r).run() }.getOrNull() } ?: RunSays.EMPTY

    init {
        for (r in environment?.all(STYLE).orEmpty() + master?.all(STYLE).orEmpty()) {
            // Text that is not in one of the master's places looks as the whole file says.
            if (r.instance != OTHER || OTHER !in kinds) kinds[r.instance] = levels(r)
        }
        // Newer versions keep what they know about numbers apart from the rest.
        for (r in master?.all(TAGS).orEmpty().flatMap(::added).filter { it.type == 0x0FAD }) {
            val read = Reader(r)
            val counted = List(read.u16().coerceAtMost(5)) { read.counted().also { if (read.i32() and (1 shl 20) != 0) read.i32() } }
            kinds[r.instance] = kinds[r.instance].orEmpty().mapIndexed { i, l -> Level(l.para, l.run, counted.getOrNull(i)) }
        }
    }

    private fun levels(r: Rec): List<Level> {
        val read = Reader(r)
        return List(read.u16().coerceAtMost(5)) {
            if (r.instance >= 5) read.u16()
            Level(read.paragraph(), read.run())
        }
    }

    private fun level(kind: Int, n: Int): Level = known.getOrPut(kind * 8 + n) {
        var para = ParaSays.EMPTY
        var run = RunSays.EMPTY
        var counted: Counted? = null
        for (k in listOfNotNull(kind, when (kind) { 5, 7, 8 -> 1; 6 -> 0; else -> null })) {
            val all = kinds[k].orEmpty()
            for (i in n downTo 0) all.getOrNull(i)?.let { l -> para = para.over(l.para); run = run.over(l.run); if (i == n) counted = counted ?: l.counted }
        }
        Level(para.over(plainPara), run.over(plainRun), counted)
    }

    fun para(kind: Int, n: Int) = level(kind, n).para
    fun run(kind: Int, n: Int) = level(kind, n).run
    fun counted(kind: Int, n: Int) = level(kind, n).counted

    companion object {
        private const val STYLE = 0x0FA3
        private const val OTHER = 4
        const val TAGS = 0x1388

        /** What version 9 added to the thing whose [tags] these are. */
        fun added(tags: Rec): List<Rec> = tags.all(0x138A).filter { it.child(0x0FBA)?.wide()?.trimEnd('\u0000') == "___PPT9" }.flatMap { it.child(0x138B)?.children.orEmpty() }
    }
}

/** Text as it stands in the file, together with everything that is said about it. */
internal class PptText(val kind: Int) {
    var text = ""
    var style: Rec? = null
    var ruler: Rec? = null

    /** What versions from 9 on have to say about its paragraphs. */
    var extra: Rec? = null

    /** Letters that stand for something else, by their place: the number of the slide, the date and the like. */
    val fields = java.util.TreeMap<Int, Rec>()
    val links = ArrayList<Triple<Int, Int, Int>>()

    companion object {
        /** The texts among [records], which follow each other there. */
        fun of(records: List<Rec>): List<PptText> {
            val out = ArrayList<PptText>()
            var link = 0
            for (r in records) {
                if (r.type == 0x0F9F) { out += PptText(r.i32(0)); continue }
                val t = out.lastOrNull() ?: continue
                when (r.type) {
                    0x0FA0 -> t.text = r.wide()
                    0x0FA8 -> t.text = String(r.b.b, r.data, r.size, Charsets.ISO_8859_1)
                    0x0FA1 -> t.style = r
                    0x0FA6 -> t.ruler = r
                    0x0FD8, 0x0FF7, 0x0FF8, 0x0FF9, 0x0FFA, 0x1015 -> t.fields[r.i32(0)] = r
                    0x0FF2 -> link = r.child(0x0FF3)?.takeIf { it.u8(8) == 4 || it.i32(4) > 0 }?.i32(4) ?: 0
                    0x0FDF -> { if (link > 0) t.links += Triple(r.i32(0), r.i32(4), link); link = 0 }
                }
            }
            return out
        }
    }
}

/** What stands for the fields of a slide. */
internal class PptFields(val number: Int, val date: (Rec) -> String, val footer: String, val header: String)

/** Makes paragraphs out of the texts of an old presentation. */
internal class PptTextReader(private val fonts: List<String?>, private val links: Map<Int, String>, private val environment: Rec?, private val pictures: (Int) -> SlideSign?) {

    private class Part(val length: Int, val level: Int, val para: ParaSays?, val run: RunSays?)

    private fun color(v: Int?, scheme: List<Long>): Long? = when (val i = (v ?: return null) ushr 24) {
        0xFE -> ArtLook.rgb(v and 0xFF, v ushr 8 and 0xFF, v ushr 16 and 0xFF)
        else -> scheme.getOrNull(i)
    }

    fun paragraphs(t: PptText, styles: PptStyles, scheme: List<Long>, fields: PptFields): List<SlideParagraph> {
        val text = t.text.removeSuffix("\u0000")
        val paras = ArrayList<Part>()
        val runs = ArrayList<Part>()
        t.style?.let { st ->
            val read = Reader(st)
            var seen = 0
            while (seen <= text.length && read.more) {
                val n = read.i32()
                paras += Part(n, read.u16().coerceIn(0, 4), read.paragraph(), null)
                seen += n.coerceAtLeast(1)
            }
            seen = 0
            while (seen <= text.length && read.more) {
                val n = read.i32()
                runs += Part(n, 0, null, read.run())
                seen += n.coerceAtLeast(1)
            }
        }
        fun List<Part>.at(place: Int): Part? {
            var from = 0
            for (p in this) { if (place < from + p.length) return p; from += p.length }
            return lastOrNull()
        }
        // --- where something changes
        val cuts = java.util.TreeSet<Int>()
        runs.runningFold(0) { at, p -> at + p.length }.let(cuts::addAll)
        for (f in t.fields.keys) { cuts += f; cuts += f + 1 }
        for ((from, to, _) in t.links) { cuts += from; cuts += to }

        val rulers = listOfNotNull(t.ruler, environment?.child(0x0FAB)?.takeIf { t.kind == 4 }).map(::ruler)
        val counts = t.extra?.let(::counts).orEmpty()
        val numbers = arrayOfNulls<Pair<String, Int>>(5)
        val lines = text.split('\r')
        val out = ArrayList<SlideParagraph>()
        var start = 0
        for ((i, line) in lines.withIndex()) {
            val end = start + line.length
            val part = paras.at(start)
            val level = part?.level ?: 0
            var para = (part?.para ?: ParaSays.EMPTY)
            for (r in rulers) para = para.over(r[level])
            para = para.over(styles.para(t.kind, level))
            val base = styles.run(t.kind, level)
            val pieces = ArrayList<SlideRun>()
            val edges = listOf(start) + cuts.subSet(start, false, end.coerceAtLeast(start + 1), false).filter { it < end } + end
            for ((a, z) in edges.zipWithNext()) if (z > a) {
                val run = (runs.at(a)?.run ?: RunSays.EMPTY).over(base)
                val field = t.fields[a]
                val shown = if (field == null) text.substring(a, z) else when (field.type) { 0x0FD8 -> fields.number.toString(); 0x0FFA -> fields.footer; 0x0FF9 -> fields.header; else -> fields.date(field) }
                val link = t.links.firstOrNull { a >= it.first && a < it.second }?.let { links[it.third] }
                pieces += run(shown, run, scheme, t.kind, link)
            }
            if (pieces.isEmpty()) pieces += run("", (runs.at(start)?.run ?: RunSays.EMPTY).over(base), scheme, t.kind, null)
            val shown = pieces.any { it.text.isNotBlank() }
            val lead = pieces.firstOrNull { it.text.isNotEmpty() } ?: pieces[0]
            val height = (lead.sizePt ?: 18f) * 1.2f

            // --- the bullet or number
            var marker: SlideRun? = null
            var kind: String? = null
            var number = 0
            var begins = false
            var seen: SlideSign? = null
            val counted = counts.getOrNull(runs.at(start)?.run?.extra ?: 0)?.takeIf { it.on != null || it.kind != null || it.picture != null } ?: styles.counted(t.kind, level)
            if (para.bullet == true && shown) {
                if (counted?.on == true) {
                    kind = KINDS.getOrNull(counted.kind ?: 3) ?: "arabicPeriod"
                    val first = (counted.start ?: 1).coerceAtLeast(1)
                    val before = numbers[level]
                    begins = before == null || before.first != "$kind $first"
                    number = if (begins) first else before!!.second + 1
                    numbers[level] = "$kind $first" to number
                    marker = lead.copy(text = TextReader.numeral(kind, number))
                } else {
                    val font = if (para.ownFont != false) para.font?.let(fonts::getOrNull) else null
                    seen = counted?.picture?.let(pictures)
                    val sign = if (seen != null) "•" else TextReader.sign((para.sign ?: 0x2022).toChar().toString(), font)
                    marker = lead.copy(text = sign, italic = false)
                }
                marker = marker.copy(
                    color = if (para.ownColor == false) marker.color else color(para.color, scheme) ?: marker.color,
                    sizePt = if (para.ownSize == false) marker.sizePt else para.size?.let { if (it < 0) -it.toFloat() else (lead.sizePt ?: 18f) * it.coerceIn(25, 400) / 100f } ?: marker.sizePt,
                    font = if (para.ownFont != false) para.font?.let(fonts::getOrNull)?.takeIf { !Symbols.isFont(it) } ?: marker.font else marker.font,
                    underline = false, link = null, vertical = 0,
                )
            }
            for (k in numbers.indices) if (k > level || k == level && kind == null && shown) numbers[k] = null

            // --- indents and space
            fun space(v: Int?) = if (v == null) 0f else if (v < 0) -v / 8f else v / 100f * height
            val rtl = para.rtl == true
            val left = (para.left ?: 0) / 8f
            val first = ((para.indent ?: 0) / 8f - left).coerceAtLeast(-left)
            val look = ParaLook(
                indentLeft = if (rtl) 0f else left, indentRight = if (rtl) left else 0f, firstLine = first,
                spaceBefore = if (i == 0) 0f else space(para.before), spaceAfter = if (i == lines.lastIndex) 0f else space(para.after),
                lineMultiple = para.line?.takeIf { it > 0 && it != 100 }?.let { it / 100f }, lineExactPt = para.line?.takeIf { it < 0 }?.let { -it / 8f },
                rtl = rtl, tabs = para.tabs.orEmpty(), tabEvery = para.every?.takeIf { it > 0 }?.let { it / 8f },
            )
            val alignment = when (para.align) {
                1 -> Alignment.CENTER
                2 -> if (rtl) Alignment.START else Alignment.END
                3, 4, 5, 6 -> Alignment.JUSTIFY
                0 -> if (rtl) Alignment.END else Alignment.START
                else -> Alignment.START
            }
            out += SlideParagraph(pieces, level, marker, alignment, look, kind, number, begins, seen)
            start = end + 1
        }
        return out
    }

    private fun run(text: String, p: RunSays, scheme: List<Long>, kind: Int, link: String?): SlideRun {
        val font = p.font?.let(fonts::getOrNull)
        val linkColor = if (link == null) null else scheme.getOrNull(6)
        val color = linkColor ?: color(p.color, scheme) ?: scheme.getOrNull(if (kind == 0 || kind == 6) 3 else 1) ?: 0xFF000000
        return SlideRun(
            Symbols.plain(text.replace('\u000B', '\n').replace('\u0000', ' '), font, p.symbols?.let(fonts::getOrNull)),
            bold = p.bold == true, italic = p.italic == true, underline = p.underline == true || link != null, sizePt = (p.size ?: 18).toFloat(),
            color = color,
            font = font?.takeIf { !Symbols.isFont(it) }, vertical = (p.position ?: 0).let { if (it > 0) 1 else if (it < 0) -1 else 0 }, link = link, shadow = if (p.shadow == true) shadow(color) else null,
        )
    }

    /** What a ruler says about each level. */
    private fun ruler(r: Rec): List<ParaSays> {
        val read = Reader(r)
        val has = read.i32()
        if (has and 2 != 0) read.u16()
        val every = if (has and 1 != 0) read.u16() else null
        val tabs = if (has and 4 != 0) read.tabs() else null
        return List(5) { i ->
            val left = if (has and (8 shl i) != 0) read.i16() else null
            val indent = if (has and (0x100 shl i) != 0) read.i16() else null
            ParaSays(left = left, indent = indent, tabs = tabs, every = every)
        }
    }

    companion object {
        /** The shadow of text in this [color]: programs of that time made it light behind dark letters and black behind light ones. */
        fun shadow(color: Long): Shadow {
            val light = (0.299 * (color shr 16 and 0xFF) + 0.587 * (color shr 8 and 0xFF) + 0.114 * (color and 0xFF)) / 255
            return Shadow(if (light < 0.5) 0xFFC0C0C0 else 0xFF000000, 3f, 2.12f, 2.12f)
        }

        /** The ways to count, in the order of their numbers. */
        private val KINDS = listOf(
            "alphaLcPeriod", "alphaUcPeriod", "arabicParenR", "arabicPeriod", "romanLcParenBoth", "romanLcParenR", "romanLcPeriod", "romanUcPeriod", "alphaLcParenBoth", "alphaLcParenR",
            "alphaUcParenBoth", "alphaUcParenR", "arabicParenBoth", "arabicPlain", "romanUcParenBoth", "romanUcParenR", "ea1ChsPlain", "ea1ChsPeriod", "circleNumDbPlain", "circleNumWdWhitePlain",
            "circleNumWdBlackPlain", "ea1ChtPlain", "ea1ChtPeriod", "arabic1Minus", "arabic2Minus", "hebrew2Minus", "ea1JpnKorPlain", "ea1JpnKorPeriod", "arabicDbPlain", "arabicDbPeriod",
            "thaiAlphaPeriod", "thaiAlphaParenR", "thaiAlphaParenBoth", "thaiNumPeriod", "thaiNumParenR", "thaiNumParenBoth", "hindiAlphaPeriod", "hindiNumPeriod", "ea1JpnChsDbPeriod", "hindiNumParenR", "hindiAlpha1Period",
        )
    }
}
