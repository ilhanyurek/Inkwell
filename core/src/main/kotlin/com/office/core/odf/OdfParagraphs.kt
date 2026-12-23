package com.office.core.odf

import com.office.core.docx.Symbols
import com.office.core.drawing.Fill
import com.office.core.drawing.PictureSize
import com.office.core.drawing.Shadow
import com.office.core.drawing.Stroke
import com.office.core.pptx.SlideParagraph
import com.office.core.pptx.SlideRun
import com.office.core.pptx.SlideSign
import com.office.core.pptx.TextReader
import com.office.core.text.Alignment
import com.office.core.text.ParaLook
import com.office.core.text.TabStop
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlText
import java.util.Locale

/**
 * Reads the text of shapes and of the cells of tables. [words] knows what the fields of a slide show, such as its number;
 * [addsSpace] tells whether the space below a paragraph and that above the next add up, otherwise the larger one counts.
 */
internal class OdfParagraphs(private val book: OdfBook, private val looks: OdfLooks, private val addsSpace: Boolean, private val words: (XmlElement) -> String?) {

    /** What text looks like before its paragraphs say something: for every depth of lists, from 0 on. [ink] is the colour of text that has none and [size] how large it is where no style says that. */
    class Base(val master: Boolean, val ink: Long, val size: (Int) -> Float = { 18f }, val side: Alignment = Alignment.START, val at: (Int) -> OdfLook)

    private class Line(val el: XmlElement, val depth: Int, val list: XmlElement?, val bullet: Boolean, val start: Int?)

    private class Count(val kind: String, var value: Int)

    fun paragraphs(holder: XmlElement, base: Base): List<SlideParagraph> {
        val lines = ArrayList<Line>()
        fun walk(e: XmlElement, depth: Int, list: XmlElement?) {
            for (c in e.elements) when (c.localName) {
                "p", "h" -> lines += Line(c, depth, list, false, null)
                "list" -> {
                    val own = book.find("list-style", c.attr("text:style-name"), base.master) ?: list ?: base.at(depth).child("graphic-properties", "list-style")
                    for (item in c.elements) {
                        val from = lines.size
                        walk(item, depth + 1, own)
                        // Only the first paragraph of an item has a bullet; the others stand below it.
                        val first = lines.getOrNull(from)?.takeIf { it.depth == depth + 1 && item.localName == "list-item" } ?: continue
                        lines[from] = Line(first.el, first.depth, first.list, true, item.attr("text:start-value")?.toIntOrNull())
                    }
                }
                "section", "numbered-paragraph" -> walk(c, depth, list)
            }
        }
        walk(holder, 0, null)
        val counts = arrayOfNulls<Count>(11)
        val out = ArrayList<SlideParagraph>(lines.size)
        var below = 0f
        for ((i, line) in lines.withIndex()) {
            val p = paragraph(line, base, counts, i == 0, i == lines.lastIndex)
            val before = if (addsSpace) p.look.spaceBefore else (p.look.spaceBefore - below).coerceAtLeast(0f)
            below = p.look.spaceAfter
            out += if (before == p.look.spaceBefore) p else p.copy(look = p.look.copy(spaceBefore = before))
        }
        return out
    }

    private fun paragraph(line: Line, base: Base, counts: Array<Count?>, first: Boolean, last: Boolean): SlideParagraph {
        val level = (line.depth - 1).coerceIn(0, 9)
        val look = book.look("paragraph", line.el.attr("text:style-name"), base.master) + base.at(level)
        var runs = Runs(look, base, level).of(line.el)
        fun said(n: String) = look.get("paragraph-properties", n)

        // --- the bullet or number
        val counted = line.depth > 0 && said("text:enable-numbering") != "false"
        val item = if (counted) line.list?.elements?.firstOrNull { it.attr("text:level") == (level + 1).toString() } else null
        val place = item?.child("list-level-properties")
        var marker: SlideRun? = null
        var kind: String? = null
        var number = 0
        var begins = false
        var sign: SlideSign? = null
        val lead = runs.firstOrNull { it.text.isNotEmpty() } ?: runs[0]
        if (item != null && line.bullet) {
            val face = item.child("text-properties")
            val share = (OdfLooks.percent(face?.attr("fo:font-size")) ?: OdfLooks.percent(item.attr("text:bullet-relative-size")) ?: 1.0).toFloat()
            val auto = face?.attr("style:use-window-font-color") == "true"
            val color = if (auto) base.ink else OdfLooks.color(face?.attr("fo:color")) ?: lead.color
            val font = face?.attr("fo:font-family")?.let(::family) ?: book.font(face?.attr("style:font-name"))
            val mark = lead.copy(
                color = color, sizePt = (lead.sizePt ?: 18f) * share, underline = false, strike = false, vertical = 0, link = null, highlight = null, shadow = null, outline = null, fill = null,
            )
            when (item.localName) {
                "list-level-style-bullet" -> {
                    val shape = sign(item.attr("text:bullet-char").orEmpty(), font)
                    // A large dot made small stands in the middle of the line here, but on the line elsewhere: the small dot is always in the middle.
                    val small = SMALL[shape]?.takeIf { share <= 0.7f }
                    marker = mark.copy(text = small ?: shape, sizePt = if (small == null) mark.sizePt else (mark.sizePt ?: 18f) / 0.35f, font = font?.takeIf { !picturesOnly(it) } ?: mark.font, bold = false, italic = false)
                }
                "list-level-style-number" -> {
                    val type = numbering(item)
                    val start = item.attr("text:start-value")?.toIntOrNull() ?: 1
                    if (type != null) {
                        val key = "$type $start"
                        val count = counts[level]
                        begins = count == null || count.kind != key || line.start != null
                        if (begins) counts[level] = Count(key, line.start ?: start) else count!!.value++
                        number = counts[level]!!.value
                        kind = type
                        marker = mark.copy(text = TextReader.numeral(type, number))
                    }
                }
                "list-level-style-image" -> {
                    val href = item.attr("xlink:href")
                    val bytes = book.bytes(href) ?: looks.binary(item)
                    if (bytes != null && PictureSize.of(bytes) != null) {
                        // Pictures say how large they are, and not how large they are next to the letters.
                        val high = Odf.toPt(place?.attr("fo:height")) ?: (lead.sizePt ?: 18f)
                        marker = mark.copy(text = "•", sizePt = (high / 0.72f).coerceIn(1f, 400f))
                        sign = SlideSign(bytes, href?.let(book::path) ?: "Pictures/bullet.png")
                    }
                }
            }
            marker = marker?.takeIf { it.text.isNotEmpty() }
            // Items without text have their bullet all the same, which other programs only show next to something.
            if (marker != null && runs.none { it.text.isNotBlank() }) runs = listOf(lead.copy(text = "\u200B"))
        }
        if (line.depth > 0 && line.bullet) for (i in counts.indices) if (i > level || i == level && kind == null) counts[i] = null

        // --- indents and space
        fun points(n: String) = Odf.toPt(said(n))
        val side = points("fo:margin") ?: 0f
        val exact = place?.child("list-level-label-alignment")
        val room = if (exact != null) Odf.toPt(exact.attr("fo:margin-left")) ?: 0f else (Odf.toPt(place?.attr("text:space-before")) ?: 0f) + (Odf.toPt(place?.attr("text:min-label-width")) ?: 0f)
        val hang = if (exact != null) -(Odf.toPt(exact.attr("fo:text-indent")) ?: 0f) else Odf.toPt(place?.attr("text:min-label-width")) ?: 0f
        val rtl = said("style:writing-mode")?.startsWith("rl") == true
        val left = (points("fo:margin-left") ?: side) + room
        val height = said("fo:line-height")
        val share = OdfLooks.percent(height)?.toFloat() ?: points("style:line-spacing")?.let { 1f + it / ((lead.sizePt ?: 18f) * 1.2f) }
        val fixed = if (share == null) Odf.toPt(height) else null
        val least = if (fixed == null) points("style:line-height-at-least")?.takeIf { it > 0f } else null
        val tabs = look.child("paragraph-properties", "tab-stops")?.children("tab-stop").orEmpty().mapNotNull { t ->
            val at = Odf.toPt(t.attr("style:position")) ?: return@mapNotNull null
            TabStop(at + room, when (t.attr("style:type")) { "right" -> TabStop.Kind.RIGHT; "center" -> TabStop.Kind.CENTER; "char" -> TabStop.Kind.DECIMAL; else -> TabStop.Kind.LEFT }, t.attr("style:leader-text")?.firstOrNull()?.takeIf { it != ' ' })
        }.sortedBy { it.at }
        val para = ParaLook(
            indentLeft = if (rtl) points("fo:margin-right") ?: side else left, indentRight = if (rtl) left else points("fo:margin-right") ?: side,
            firstLine = ((points("fo:text-indent") ?: 0f) - if (marker != null) hang else 0f).coerceAtLeast(-left),
            spaceBefore = if (first) 0f else points("fo:margin-top") ?: side, spaceAfter = if (last) 0f else points("fo:margin-bottom") ?: side,
            lineMultiple = share?.coerceIn(0.2f, 10f)?.takeIf { it != 1f }, lineExactPt = fixed ?: least, lineAtLeast = least != null, rtl = rtl, tabs = tabs, tabEvery = points("style:tab-stop-distance"),
        )
        val alignment = when (said("fo:text-align")) {
            "center" -> Alignment.CENTER
            "end", "right" -> Alignment.END
            "justify" -> Alignment.JUSTIFY
            null -> base.side
            else -> Alignment.START
        }
        return SlideParagraph(runs, if (line.depth > 0) level.coerceAtMost(8) else 0, marker, alignment, para, kind, number, begins, sign)
    }

    /** The kind of number an item of a list has, by the names that slides have for them. */
    private fun numbering(item: XmlElement): String? {
        val form = when (item.attr("style:num-format")) { null, "" -> return null; "a" -> "alphaLc"; "A" -> "alphaUc"; "i" -> "romanLc"; "I" -> "romanUc"; else -> "arabic" }
        val before = item.attr("style:num-prefix").orEmpty().trim()
        val after = item.attr("style:num-suffix").orEmpty().trim()
        return form + when {
            before.endsWith("(") && after.startsWith(")") -> "ParenBoth"
            after.startsWith(")") -> "ParenR"
            after.isEmpty() && form == "arabic" -> "Plain"
            else -> "Period"
        }
    }

    /** Puts the runs of one paragraph together. White space counts once, and not at all where the paragraph begins. */
    private inner class Runs(private val para: OdfLook, private val base: Base, private val depth: Int) {
        private val out = ArrayList<SlideRun>()
        private var space = true

        fun of(p: XmlElement): List<SlideRun> {
            walk(p, para, run(para, null), null)
            return out.ifEmpty { listOf(run(para, null)) }
        }

        private fun put(text: String, look: SlideRun) {
            if (text.isEmpty()) return
            val before = out.lastOrNull()
            if (before != null && before.copy(text = "") == look) out[out.lastIndex] = before.copy(text = before.text + text) else out += look.copy(text = text)
        }

        private fun walk(e: XmlElement, look: OdfLook, run: SlideRun, link: String?) {
            for (n in e.children) when (n) {
                is XmlText -> put(plain(n.text).let { cased(it, look) }, run)
                is XmlElement -> when (n.localName) {
                    "span" -> { val own = book.look("text", n.attr("text:style-name"), base.master) + look; walk(n, own, if (own === look) run else run(own, link), link) }
                    "a" -> { val to = n.attr("xlink:href")?.takeIf { it.isNotBlank() }; val own = book.look("text", n.attr("text:style-name"), base.master) + look; walk(n, own, run(own, to), to) }
                    "s" -> { put(" ".repeat((n.attr("text:c")?.toIntOrNull() ?: 1).coerceIn(1, 1000)), run); space = false }
                    "tab" -> { put("\t", run); space = false }
                    "line-break" -> { put("\n", run); space = true }
                    "annotation", "annotation-end", "note", "ruby-text", "bookmark", "bookmark-start", "bookmark-end", "soft-page-break", "event-listeners" -> {}
                    else -> { val own = words(n); if (own != null) { put(own, run); space = false } else walk(n, look, run, link) }
                }
            }
        }

        private fun plain(s: String): String {
            val sb = StringBuilder(s.length)
            for (c in s) if (c == ' ' || c == '\n' || c == '\t' || c == '\r') { if (!space) sb.append(' '); space = true } else { sb.append(c); space = false }
            return sb.toString()
        }

        private fun cased(s: String, look: OdfLook): String {
            val how = look.get(TEXT, "fo:text-transform") ?: return s
            val language = look.get(TEXT, "fo:language")?.takeIf { it.length in 2..3 && it != "zxx" }?.let(Locale::forLanguageTag) ?: Locale.ROOT
            return when (how) {
                "uppercase" -> s.uppercase(language)
                "lowercase" -> s.lowercase(language)
                "capitalize" -> s.mapIndexed { i, c -> if (i == 0 && (out.lastOrNull()?.text?.last()?.isLetterOrDigit() != true) || i > 0 && !s[i - 1].isLetterOrDigit()) c.toString().uppercase(language) else c.toString() }.joinToString("")
                else -> s
            }
        }

        private fun run(look: OdfLook, link: String?): SlideRun {
            fun said(n: String) = look.get(TEXT, n)
            val size = size(look, base.size(depth))
            val color = color(look, base.ink)
            val raised = said("style:text-position")?.trim()?.substringBefore(' ')
            val hollow = said("style:text-outline") == "true"
            val dark = luminance(color) < 8
            return SlideRun(
                "", bold = said("fo:font-weight").let { it == "bold" || (it?.toIntOrNull() ?: 0) >= 600 }, italic = said("fo:font-style").let { it == "italic" || it == "oblique" },
                underline = link != null || (said("style:text-underline-style") ?: said("style:text-underline") ?: "none") != "none",
                sizePt = size, color = color, font = look.parts.firstNotNullOfOrNull { p -> p.child("text-properties")?.let { t -> t.attributes["fo:font-family"]?.let(::family) ?: book.font(t.attributes["style:font-name"]) } }?.takeIf { !picturesOnly(it) },
                strike = (said("style:text-line-through-style") ?: said("style:text-line-through-type") ?: said("style:text-crossing-out") ?: "none") != "none",
                vertical = when { raised == null -> 0; raised == "super" -> 1; raised == "sub" -> -1; else -> (raised.removeSuffix("%").toFloatOrNull() ?: 0f).let { if (it > 0) 1 else if (it < 0) -1 else 0 } },
                highlight = OdfLooks.color(said("fo:background-color")), smallCaps = said("fo:font-variant") == "small-caps", link = link, spacingPt = Odf.toPt(said("fo:letter-spacing")) ?: 0f,
                // A copy in grey behind dark letters and in black behind all others.
                shadow = if ((said("fo:text-shadow") ?: "none") == "none") null else Shadow(if (dark) 0xFFC0C0C0 else 0xFF000000, 0f, size / 24, size / 24),
                fill = if (hollow) Fill.Solid(0xFFFFFFFF) else null, outline = if (hollow) Stroke(size / 40, color) else null,
            )
        }
    }

    companion object {
        private const val TEXT = "text-properties"

        /** The colour that text without one has. */
        fun ink(dark: Boolean) = if (dark) 0xFFFFFFFF else 0xFF000000

        /** The size of letters; styles may give it as a share of what they are based on. */
        fun size(look: OdfLook, plain: Float = 18f): Float {
            var share = 1.0
            for (p in look.parts) {
                val v = p.child(TEXT)?.attributes?.get("fo:font-size") ?: continue
                OdfLooks.percent(v)?.let { share *= it } ?: Odf.toPt(v)?.takeIf { it > 0f }?.let { return (it * share).toFloat() }
            }
            return (plain * share).toFloat()
        }

        /** The colour of letters, or [auto] where the nearest style that speaks of it leaves it open. */
        fun color(look: OdfLook, auto: Long): Long {
            val el = look.parts.firstNotNullOfOrNull { p -> p.child(TEXT)?.takeIf { "fo:color" in it.attributes || it.attributes["style:use-window-font-color"] == "true" } } ?: return auto
            // LibreOffice says of the automatic colour that nothing is seen of it, which is not meant.
            if (el.attributes["style:use-window-font-color"] == "true") return auto
            val clear = look.get(TEXT, "loext:opacity")?.let(OdfLooks::percent) ?: 1.0
            val color = OdfLooks.color(el.attributes["fo:color"]) ?: auto
            return if (clear >= 1) color else color and 0xFFFFFF or ((clear * 255).toLong().coerceIn(0, 255) shl 24)
        }

        fun luminance(color: Long): Int = (((color ushr 16 and 0xFF) * 76 + (color ushr 8 and 0xFF) * 151 + (color and 0xFF) * 29) / 256).toInt()

        private fun family(name: String) = name.split(',')[0].trim().trim('\'', '"').ifEmpty { null }

        private fun picturesOnly(font: String) = Symbols.isFont(font) || font.lowercase().let { it == "starsymbol" || it == "opensymbol" || it == "star symbol" }

        private val SMALL = mapOf("●" to "•", "■" to "▪")

        /** The signs that only LibreOffice's own font has, in the place where fonts put those of their own. */
        private val OWN = mapOf(
            0xE001 to "♦", 0xE002 to "♦", 0xE003 to "◆", 0xE004 to "◆", 0xE005 to "❍", 0xE006 to "➔", 0xE007 to "✓", 0xE008 to "●", 0xE009 to "❍", 0xE00A to "■", 0xE00B to "❒", 0xE00C to "◆", 0xE00D to "❖", 0xE00E to "♦",
            0xE00F to "⓿", 0xE010 to "⓪", 0xE019 to "✉", 0xE01A to "✉", 0xE01B to "✍", 0xE01E to "•", 0xE021 to "©", 0xE024 to "®", 0xE025 to "⇨", 0xE026 to "⇩", 0xE027 to "⇦", 0xE028 to "⇧", 0xE02A to "✆",
            0xE02B to "➡", 0xE02C to "⬇", 0xE02D to "⬅", 0xE02E to "⬆", 0xE02F to "✹", 0xE030 to "✹", 0xE032 to "✿",
        )

        /** The sign of a bullet as one that every font has. */
        fun sign(char: String, font: String?): String {
            if (char.isEmpty()) return ""
            OWN[char[0].code]?.let { return it }
            return TextReader.sign(char, font?.takeIf { Symbols.isFont(it) })
        }
    }
}
