package com.office.core.pptx

import com.office.core.docx.DocxNumbering
import com.office.core.docx.Symbols
import com.office.core.drawing.Fill
import com.office.core.drawing.LookReader
import com.office.core.drawing.Palette
import com.office.core.drawing.Shadow
import com.office.core.drawing.yes
import com.office.core.text.Alignment
import com.office.core.text.ParaLook
import com.office.core.text.TabStop
import com.office.core.xml.XmlElement
import java.util.Locale

private const val EMU_PER_POINT = 12700f

/** What one place in the file says about paragraphs; null where it says nothing and what lies beneath counts. */
internal class ParaProps(
    val align: String? = null, val left: Float? = null, val right: Float? = null, val indent: Float? = null, val rtl: Boolean? = null,
    val line: XmlElement? = null, val before: XmlElement? = null, val after: XmlElement? = null,
    val bullet: XmlElement? = null, val bulletFont: XmlElement? = null, val bulletColor: XmlElement? = null, val bulletSize: XmlElement? = null,
    val tabs: XmlElement? = null, val tabEvery: Float? = null,
) {
    fun over(b: ParaProps) = ParaProps(
        align ?: b.align, left ?: b.left, right ?: b.right, indent ?: b.indent, rtl ?: b.rtl, line ?: b.line, before ?: b.before, after ?: b.after,
        bullet ?: b.bullet, bulletFont ?: b.bulletFont, bulletColor ?: b.bulletColor, bulletSize ?: b.bulletSize, tabs ?: b.tabs, tabEvery ?: b.tabEvery,
    )

    companion object {
        val EMPTY = ParaProps()

        fun of(p: XmlElement?): ParaProps {
            if (p == null) return EMPTY
            fun points(n: String) = p.attr(n)?.toFloatOrNull()?.div(EMU_PER_POINT)
            return ParaProps(
                p.attr("algn"), points("marL"), points("marR"), points("indent"), p.attr("rtl")?.yes(),
                p.child("lnSpc"), p.child("spcBef"), p.child("spcAft"),
                p.elements.firstOrNull { it.localName in BULLETS }, p.elements.firstOrNull { it.localName == "buFont" || it.localName == "buFontTx" },
                p.elements.firstOrNull { it.localName == "buClr" || it.localName == "buClrTx" }, p.elements.firstOrNull { it.localName.startsWith("buSz") }, p.child("tabLst"), points("defTabSz"),
            )
        }

        private val BULLETS = setOf("buNone", "buChar", "buAutoNum", "buBlip")
    }
}

/** What one place in the file says about the look of text. */
internal class RunProps(
    val size: Float? = null, val bold: Boolean? = null, val italic: Boolean? = null, val underline: Boolean? = null, val strike: Boolean? = null,
    val baseline: Int? = null, val caps: String? = null, val color: Long? = null, val highlight: Long? = null, val font: String? = null, val language: String? = null,
    val spacing: Float? = null, val fill: Fill? = null, val outline: LookReader.Line? = null, val shadow: Shadow? = null,
) {
    fun over(b: RunProps) = RunProps(
        size ?: b.size, bold ?: b.bold, italic ?: b.italic, underline ?: b.underline, strike ?: b.strike, baseline ?: b.baseline, caps ?: b.caps,
        color ?: b.color, highlight ?: b.highlight, font ?: b.font, language ?: b.language, spacing ?: b.spacing, fill ?: b.fill, outline?.over(b.outline) ?: b.outline, shadow ?: b.shadow,
    )

    companion object {
        val EMPTY = RunProps()

        /** Says that there is no shadow, whatever lies beneath. */
        private val NO_SHADOW = Shadow(0L, 0f, 0f, 0f)

        /** [looks] also knows the pictures of the part that [r] stands in. */
        fun of(r: XmlElement?, palette: Palette, looks: LookReader = LookReader(palette) { null }): RunProps {
            if (r == null) return EMPTY
            // A picture that is not there is no reason to show nothing.
            val fill = looks.fill(r)?.takeIf { it != Fill.None || r.child("noFill") != null }
            val color = (fill as? Fill.Pattern)?.front ?: fill?.main
            return RunProps(
                r.attr("sz")?.toFloatOrNull()?.div(100f)?.takeIf { it > 0f }, r.attr("b")?.yes(), r.attr("i")?.yes(), r.attr("u")?.let { it != "none" }, r.attr("strike")?.let { it != "noStrike" },
                r.attr("baseline")?.removeSuffix("%")?.toFloatOrNull()?.let { if (it > 0) 1 else if (it < 0) -1 else 0 },
                r.attr("cap"), color, r.child("highlight")?.let(palette::inside), palette.theme.font(r.child("latin")?.attr("typeface")), r.attr("lang"),
                r.attr("spc")?.let { v -> if (v.endsWith("pt")) v.dropLast(2).toFloatOrNull() else v.toFloatOrNull()?.div(100f) },
                fill, looks.line(r.child("ln")), if (r.child("effectLst") == null) null else looks.shadow(r) ?: NO_SHADOW,
            )
        }
    }
}

/**
 * How text looks before anything is said about it in place: for every level what the [lists] say, the first of them counting
 * most. [own] of them belong to the shape; the font its style asks for comes behind those.
 */
internal class TextStyles(private val lists: List<XmlElement?>, private val palette: Palette, private val own: Int = 0, private val font: XmlElement? = null) {
    private val levels = arrayOfNulls<Pair<ParaProps, RunProps>>(9)

    fun level(n: Int): Pair<ParaProps, RunProps> {
        val at = n.coerceIn(0, 8)
        return levels[at] ?: run {
            var para = ParaProps.EMPTY
            var run = RunProps.EMPTY
            for ((i, list) in (lists + null).withIndex()) {
                if (i == own && font != null) {
                    val face = when (font.attr("idx")) { "major" -> palette.theme.majorFont; "minor" -> palette.theme.minorFont; else -> null }
                    run = run.over(RunProps(color = palette.inside(font), font = face))
                }
                for (el in listOfNotNull(list?.child("lvl${at + 1}pPr"), list?.child("defPPr"))) {
                    para = para.over(ParaProps.of(el))
                    run = run.over(RunProps.of(el.child("defRPr"), palette))
                }
            }
            (para to run).also { levels[at] = it }
        }
    }
}

/** Reads the paragraphs of a text body. */
internal class TextReader(
    private val palette: Palette, private val slideNumber: Int, private val link: (String) -> String? = { null },
    /** What the sizes and the space between lines are multiplied with, for text that was made smaller to fit. */
    private val scale: Float = 1f, private val lessSpace: Float = 0f,
    /** The picture that this `buBlip` stands for. */
    private val picture: (XmlElement) -> SlideSign? = { null },
    private val looks: LookReader = LookReader(palette) { null },
) {
    /** A number of the slide was among the text. */
    var numbered = false
        private set

    private class Count(var kind: String, var value: Int)

    fun paragraphs(body: XmlElement?, styles: TextStyles): List<SlideParagraph> {
        val all = body?.children("p").orEmpty()
        val counts = arrayOfNulls<Count>(9)
        return all.mapIndexed { i, p -> paragraph(p, styles, counts, i == 0, i == all.lastIndex) }
    }

    private fun paragraph(p: XmlElement, styles: TextStyles, counts: Array<Count?>, first: Boolean, last: Boolean): SlideParagraph {
        val pPr = p.child("pPr")
        val level = (pPr?.attr("lvl")?.toIntOrNull() ?: 0).coerceIn(0, 8)
        val (basePara, baseRun) = styles.level(level)
        val para = ParaProps.of(pPr).over(basePara)
        val end = RunProps.of(p.child("endParaRPr"), palette).over(baseRun)
        val runs = ArrayList<SlideRun>()
        for (el in p.elements) when (el.localName) {
            "r", "fld" -> {
                val rPr = el.child("rPr")
                val own = RunProps.of(rPr, palette, looks).over(baseRun)
                var text = el.child("t")?.text().orEmpty()
                if (el.localName == "fld" && el.attr("type") == "slidenum") { text = slideNumber.toString(); numbered = true }
                runs += run(text, own, rPr)
            }
            "br" -> runs += run("\n", RunProps.of(el.child("rPr"), palette).over(baseRun), null)
            // Formulas in their own element: at least what stands in them.
            "m", "oMath", "oMathPara" -> el.descendants("t").joinToString("") { it.text() }.takeIf { it.isNotEmpty() }?.let { runs += run(it, baseRun, null) }
        }
        val shown = runs.any { it.text.isNotBlank() }
        if (runs.isEmpty()) runs += run("", end, null)
        // Bullets look like the first letter behind them, even if that is a space.
        val lead = runs.firstOrNull { it.text.isNotEmpty() } ?: runs[0]
        val height = (lead.sizePt ?: 18f) * 1.2f

        // --- the bullet or number
        var marker: SlideRun? = null
        var kind: String? = null
        var number = 0
        var begins = false
        var sign: SlideSign? = null
        val bullet = para.bullet
        when (bullet?.localName) {
            "buAutoNum" -> {
                val type = bullet.attr("type") ?: "arabicPeriod"
                val start = bullet.attr("startAt")?.toIntOrNull() ?: 1
                val count = counts[level]
                if (shown) {
                    begins = count == null || count.kind != "$type $start"
                    if (begins) counts[level] = Count("$type $start", start) else count!!.value++
                    number = counts[level]!!.value
                    kind = type
                    marker = lead.copy(text = numeral(type, number))
                }
            }
            "buChar" -> if (shown) marker = lead.copy(text = sign(bullet.attr("char").orEmpty(), para.bulletFont?.attr("typeface")))
            "buBlip" -> if (shown) { marker = lead.copy(text = "•"); sign = picture(bullet) }
        }
        // What stands between two numbers begins the count anew, except for what belongs to the first of them.
        for (i in counts.indices) if (i > level || i == level && kind == null && shown) counts[i] = null
        marker = marker?.takeIf { it.text.isNotEmpty() }?.let { m ->
            val color = para.bulletColor?.takeIf { it.localName == "buClr" }?.let(palette::inside)
            val size = para.bulletSize?.let { s ->
                val v = s.attr("val")
                when (s.localName) {
                    "buSzPct" -> v?.let { (it.removeSuffix("%").toFloatOrNull() ?: 100f) / if (it.endsWith("%")) 100f else 100000f }?.let { (lead.sizePt ?: 18f) * it }
                    "buSzPts" -> v?.toFloatOrNull()?.div(100f)?.times(scale)
                    else -> null
                }
            }
            val face = para.bulletFont?.takeIf { it.localName == "buFont" }?.attr("typeface")?.let(palette.theme::font)?.takeIf { !Symbols.isFont(it) }
            m.copy(color = color ?: m.color, sizePt = size ?: m.sizePt, font = face ?: m.font, underline = false, strike = false, link = null, vertical = 0, highlight = null, italic = m.italic && kind != null, fill = m.fill.takeIf { color == null })
        }

        // --- indents and space
        val rtl = para.rtl == true
        val left = para.left ?: 0f
        fun space(el: XmlElement?): Float {
            el?.child("spcPts")?.attr("val")?.toFloatOrNull()?.let { return it / 100f }
            return percent(el)?.let { it * height } ?: 0f
        }
        val lines = percent(para.line)
        val look = ParaLook(
            indentLeft = if (rtl) para.right ?: 0f else left, indentRight = if (rtl) left else para.right ?: 0f,
            firstLine = (para.indent ?: 0f).coerceAtLeast(-left),
            spaceBefore = if (first) 0f else space(para.before), spaceAfter = if (last) 0f else space(para.after),
            lineMultiple = ((lines ?: 1f) - lessSpace).coerceAtLeast(0.2f).takeIf { it != 1f },
            lineExactPt = para.line?.child("spcPts")?.attr("val")?.toFloatOrNull()?.let { it / 100f * scale },
            rtl = rtl,
            tabs = para.tabs?.children("tab").orEmpty().mapNotNull { t ->
                val at = t.attr("pos")?.toFloatOrNull()?.div(EMU_PER_POINT) ?: return@mapNotNull null
                TabStop(at, when (t.attr("algn")) { "r" -> TabStop.Kind.RIGHT; "ctr" -> TabStop.Kind.CENTER; "dec" -> TabStop.Kind.DECIMAL; else -> TabStop.Kind.LEFT })
            }.sortedBy { it.at },
            tabEvery = para.tabEvery,
        )
        val alignment = when (para.align) {
            "ctr" -> Alignment.CENTER
            "r" -> if (rtl) Alignment.START else Alignment.END
            "just", "dist", "justLow", "thaiDist" -> Alignment.JUSTIFY
            "l" -> if (rtl) Alignment.END else Alignment.START
            else -> Alignment.START
        }
        return SlideParagraph(runs, level, marker, alignment, look, kind, number, begins, sign)
    }

    private fun percent(el: XmlElement?): Float? = el?.child("spcPct")?.attr("val")?.let { v -> if (v.endsWith("%")) v.dropLast(1).toFloatOrNull()?.div(100f) else v.toFloatOrNull()?.div(100000f) }

    private fun run(text: String, p: RunProps, rPr: XmlElement?): SlideRun {
        val click = rPr?.child("hlinkClick")
        val target = click?.attr("r:id")?.let(link)
        // A link has the colour of links unless it says that it keeps that of the text.
        val linkColor = if (click == null || click.descendants("hlinkClr").any { it.attr("val") == "tx" }) null else palette.named("hlink")
        return SlideRun(
            text = (if (p.caps == "all") text.uppercase(p.language?.let(Locale::forLanguageTag) ?: Locale.ROOT) else text).replace('\u000B', '\n').replace("\r", ""),
            bold = p.bold == true, italic = p.italic == true, underline = p.underline == true || linkColor != null,
            sizePt = (p.size ?: 18f) * scale, color = linkColor ?: p.color ?: palette.named("tx1") ?: 0xFF000000,
            font = p.font, strike = p.strike == true, vertical = p.baseline ?: 0, highlight = p.highlight, smallCaps = p.caps == "small", link = target,
            spacingPt = (p.spacing ?: 0f) * scale, shadow = p.shadow?.takeIf { it.color ushr 24 != 0L },
            fill = p.fill?.takeIf { linkColor == null && it !is Fill.Solid }, outline = p.outline?.stroke(),
        )
    }

    companion object {
        /** The character of a bullet as one that every font has. */
        fun sign(char: String, font: String?): String {
            if (char.isEmpty()) return ""
            if (font == null || !Symbols.isFont(font)) return if (char[0] in '\uF000'..'\uF0FF') Symbols.show("Wingdings", "%X".format(char[0].code)).replace("□", "•") else char
            return Symbols.show(font, "%X".format(char[0].code)).replace("□", if (char[0].code and 0xFF in 0x6F..0x72 || char[0].code and 0xFF == 0xA8) "□" else "•")
        }

        /** Number [n] the way lists of this [type] show it. */
        fun numeral(type: String, n: Int): String {
            val form = when {
                type.startsWith("alphaLc") -> "lowerLetter"
                type.startsWith("alphaUc") -> "upperLetter"
                type.startsWith("romanLc") -> "lowerRoman"
                type.startsWith("romanUc") -> "upperRoman"
                else -> "decimal"
            }
            val text = DocxNumbering.format(n, form)
            return when {
                type.endsWith("ParenBoth") -> "($text)"
                type.endsWith("ParenR") -> "$text)"
                type.endsWith("Plain") -> text
                type.endsWith("Minus") -> "$text-"
                else -> "$text."
            }
        }
    }
}
