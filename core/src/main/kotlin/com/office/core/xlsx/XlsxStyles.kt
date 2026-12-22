package com.office.core.xlsx

import com.office.core.sheet.BorderSide
import com.office.core.sheet.CellBorders
import com.office.core.sheet.CellStyle
import com.office.core.sheet.HAlign
import com.office.core.sheet.NumberFormat
import com.office.core.xml.XmlElement
import com.office.core.xml.XmlNode
import com.office.core.xml.XmlParser
import com.office.core.xml.XmlWriter
import com.office.core.xml.withChildren
import com.office.core.xml.xmlEscape
import kotlin.math.roundToInt

/** Colours as the file gives them: directly, from the document's theme or from the old palette. */
internal class XlsxColors(theme: XmlElement?, styles: XmlElement?) {

    private val themed: List<Long?> = theme?.descendants("clrScheme")?.firstOrNull()?.let { scheme ->
        // The first two pairs are listed dark-light in the theme and counted light-dark in the styles.
        listOf("lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink").map { name ->
            scheme.child(name)?.elements?.firstOrNull()?.let { c -> (c.attr("lastClr") ?: c.attr("val"))?.toLongOrNull(16)?.let(::opaque) }
        }
    } ?: DEFAULT_THEME

    private val palette: List<Long> = styles?.child("colors")?.child("indexedColors")?.children("rgbColor")
        ?.map { it.attr("rgb")?.toLongOrNull(16)?.let(::opaque) ?: 0xFF000000 }?.takeIf { it.isNotEmpty() } ?: PALETTE

    /** The colour of a `color`, `fgColor` or `bgColor` element; null for the automatic one. */
    fun of(el: XmlElement?): Long? {
        if (el == null) return null
        val base = el.attr("rgb")?.toLongOrNull(16)?.let(::opaque)
            ?: el.attr("theme")?.toIntOrNull()?.let { themed.getOrNull(it) }
            ?: el.attr("indexed")?.toIntOrNull()?.let { palette.getOrNull(it) ?: PALETTE.getOrNull(it) }
            ?: return null
        val tint = el.attr("tint")?.toDoubleOrNull() ?: 0.0
        return if (tint == 0.0) base else tinted(base, tint.coerceIn(-1.0, 1.0))
    }

    companion object {
        /** Excel ignores the alpha byte (openpyxl writes 00), so colours are always opaque. */
        fun opaque(v: Long): Long = 0xFF000000 or (v and 0xFFFFFF)

        private val DEFAULT_THEME = longArrayOf(
            0xFFFFFF, 0x000000, 0xEEECE1, 0x1F497D, 0x4F81BD, 0xC0504D, 0x9BBB59, 0x8064A2, 0x4BACC6, 0xF79646, 0x0000FF, 0x800080,
        ).map(::opaque)

        private val PALETTE = longArrayOf(
            0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF, 0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00,
            0xFF00FF, 0x00FFFF, 0x800000, 0x008000, 0x000080, 0x808000, 0x800080, 0x008080, 0xC0C0C0, 0x808080, 0x9999FF, 0x993366, 0xFFFFCC, 0xCCFFFF,
            0x660066, 0xFF8080, 0x0066CC, 0xCCCCFF, 0x000080, 0xFF00FF, 0xFFFF00, 0x00FFFF, 0x800080, 0x800000, 0x008080, 0x0000FF, 0x00CCFF, 0xCCFFFF,
            0xCCFFCC, 0xFFFF99, 0x99CCFF, 0xFF99CC, 0xCC99FF, 0xFFCC99, 0x3366FF, 0x33CCCC, 0x99CC00, 0xFFCC00, 0xFF9900, 0xFF6600, 0x666699, 0x969696,
            0x003366, 0x339966, 0x003300, 0x333300, 0x993300, 0x993366, 0x333399, 0x333333,
        ).map(::opaque)

        fun palette(index: Int): Long? = PALETTE.getOrNull(index)

        /** Makes a colour lighter ([tint] above 0) or darker, on its lightness as Excel does. */
        fun tinted(argb: Long, tint: Double): Long {
            val r = (argb shr 16 and 0xFF) / 255.0
            val g = (argb shr 8 and 0xFF) / 255.0
            val b = (argb and 0xFF) / 255.0
            val max = maxOf(r, g, b)
            val min = minOf(r, g, b)
            var l = (max + min) / 2
            val d = max - min
            val s = if (d == 0.0) 0.0 else if (l > 0.5) d / (2 - max - min) else d / (max + min)
            val h = when {
                d == 0.0 -> 0.0
                max == r -> ((g - b) / d + if (g < b) 6 else 0) / 6
                max == g -> ((b - r) / d + 2) / 6
                else -> ((r - g) / d + 4) / 6
            }
            l = if (tint < 0) l * (1 + tint) else l * (1 - tint) + tint
            val q = if (l < 0.5) l * (1 + s) else l + s - l * s
            val p = 2 * l - q
            fun channel(shift: Double): Long {
                val t = (h + shift).let { if (it < 0) it + 1 else if (it > 1) it - 1 else it }
                val v = when {
                    t < 1.0 / 6 -> p + (q - p) * 6 * t
                    t < 0.5 -> q
                    t < 2.0 / 3 -> p + (q - p) * (2.0 / 3 - t) * 6
                    else -> p
                }
                return (v * 255).roundToInt().coerceIn(0, 255).toLong()
            }
            return if (s == 0.0) (l * 255).roundToInt().coerceIn(0, 255).toLong().let { opaque(it shl 16 or (it shl 8) or it) }
            else opaque(channel(1.0 / 3) shl 16 or (channel(0.0) shl 8) or channel(-1.0 / 3))
        }

        fun mixed(a: Long, b: Long, share: Double): Long {
            fun part(shift: Int) = ((a shr shift and 0xFF) * share + (b shr shift and 0xFF) * (1 - share)).roundToInt().toLong() shl shift
            return opaque(part(16) or part(8) or part(0))
        }
    }
}

/** The stylesheet of a workbook: its cell formats as [CellStyle]s, and new records for styles that were changed. */
internal class XlsxStyles(private val root: XmlElement?, private val colors: XlsxColors) {

    private val fonts = root?.child("fonts")?.children("font").orEmpty()
    private val fills = root?.child("fills")?.children("fill").orEmpty()
    private val borders = root?.child("borders")?.children("border").orEmpty()
    private val xfs = root?.child("cellXfs")?.children("xf").orEmpty()
    private val numFmts: Map<Int, String> = HashMap<Int, String>().also { map ->
        root?.child("numFmts")?.children("numFmt")?.forEach { f -> f.attr("numFmtId")?.toIntOrNull()?.let { map[it] = f.attr("formatCode").orEmpty() } }
    }
    private val defaultSize = fonts.firstOrNull()?.child("sz")?.attr("val")?.toFloatOrNull()
    private val defaultColor = colors.of(fonts.firstOrNull()?.child("color"))

    /** One style per cellXfs record. */
    val styles: List<CellStyle> = xfs.mapIndexed(::read)

    private fun on(e: XmlElement?, name: String): Boolean {
        val c = e?.child(name) ?: return false
        val v = c.attr("val") ?: return true
        return v != "0" && v != "false" && v != "none"
    }

    private fun fill(e: XmlElement?): Long? {
        val pattern = e?.child("patternFill")
        if (pattern == null) {
            val stops = e?.child("gradientFill")?.children("stop")?.mapNotNull { colors.of(it.child("color")) }.orEmpty()
            return if (stops.isEmpty()) null else XlsxColors.mixed(stops.first(), stops.last(), 0.5)
        }
        val share = when (pattern.attr("patternType")) {
            null, "none" -> return null
            "solid" -> return colors.of(pattern.child("fgColor")) ?: colors.of(pattern.child("bgColor"))
            "darkGray" -> 0.75
            "mediumGray" -> 0.5
            "gray125" -> 0.125
            "gray0625" -> 0.0625
            else -> 0.3
        }
        if (pattern.elements.isEmpty()) return if (share == 0.125) null else XlsxColors.mixed(0xFF000000, 0xFFFFFFFF, share)
        return XlsxColors.mixed(colors.of(pattern.child("fgColor")) ?: 0xFF000000, colors.of(pattern.child("bgColor")) ?: 0xFFFFFFFF, share)
    }

    private fun borders(e: XmlElement?): CellBorders? {
        fun side(vararg names: String): BorderSide? {
            val s = names.firstNotNullOfOrNull { e?.child(it) } ?: return null
            val style = s.attr("style")?.takeIf { it != "none" } ?: return null
            return BorderSide(style, colors.of(s.child("color")))
        }
        return CellBorders(side("left", "start"), side("top"), side("right", "end"), side("bottom")).takeIf { !it.isEmpty }
    }

    private fun read(index: Int, xf: XmlElement): CellStyle {
        val font = xf.attr("fontId")?.toIntOrNull()?.let(fonts::getOrNull)
        val numFmtId = xf.attr("numFmtId")?.toIntOrNull() ?: 0
        val code = numFmts[numFmtId] ?: NumberFormat.builtin(numFmtId)
        val align = xf.child("alignment")
        return CellStyle(
            bold = on(font, "b"),
            italic = on(font, "i"),
            underline = on(font, "u"),
            strike = on(font, "strike"),
            // The text colour of the document itself is no colour, so that it can follow a dark screen.
            fontColor = colors.of(font?.child("color"))?.takeIf { it != defaultColor && !(it == 0xFF000000 && font?.child("color")?.attr("rgb") == null) },
            fontSizePt = font?.child("sz")?.attr("val")?.toFloatOrNull()?.takeIf { it != defaultSize },
            fill = xf.attr("fillId")?.toIntOrNull()?.let(fills::getOrNull)?.let(::fill),
            borders = borders(xf.attr("borderId")?.toIntOrNull()?.let(borders::getOrNull)),
            hAlign = when (align?.attr("horizontal")) {
                "left" -> HAlign.LEFT
                "center", "centerContinuous", "distributed" -> HAlign.CENTER
                "right" -> HAlign.RIGHT
                else -> null
            },
            wrap = align?.attr("wrapText").let { it == "1" || it == "true" } || align?.attr("horizontal") == "justify",
            numFmt = code?.takeIf { numFmtId != 0 && !it.equals("General", ignoreCase = true) },
            sourceXf = index,
        )
    }

    // --- writing ------------------------------------------------------------------------------

    private val prefix = root?.name?.substringBefore(':', "").let { if (it.isNullOrEmpty()) "" else "$it:" }

    private class Table(val base: Int) {
        val added = LinkedHashMap<String, Int>()
        fun id(xml: String): Int = added.getOrPut(xml) { base + added.size }
    }

    private val newFonts = Table(fonts.size.coerceAtLeast(1))
    private val newFills = Table(fills.size.coerceAtLeast(2))
    private val newBorders = Table(borders.size.coerceAtLeast(1))
    private val newXfs = Table(xfs.size.coerceAtLeast(1))
    private val newFmts = LinkedHashMap<String, Int>()
    private var nextFmt = maxOf(164, (numFmts.keys.maxOrNull() ?: 0) + 1)
    private val done = HashMap<CellStyle, Int>()

    private fun argb(c: Long) = "%08X".format(java.util.Locale.ROOT, c and 0xFFFFFFFFL)

    /** The cellXfs record for [st], made from the one it was read from where that fits. */
    fun index(st: CellStyle): Int = done.getOrPut(st) {
        val old = st.sourceXf?.let(styles::getOrNull)
        when {
            old == st -> st.sourceXf!!
            old == null && st.copy(sourceXf = null).isDefault -> 0
            else -> newXfs.id(xf(st, old, st.sourceXf?.let(xfs::getOrNull)))
        }
    }

    private fun xf(st: CellStyle, old: CellStyle?, from: XmlElement?): String {
        fun kept(name: String) = from?.attr(name)?.toIntOrNull() ?: 0
        val sameFont = old != null && old.bold == st.bold && old.italic == st.italic && old.underline == st.underline && old.strike == st.strike &&
            old.fontColor == st.fontColor && old.fontSizePt == st.fontSizePt
        val plainFont = !st.bold && !st.italic && !st.underline && !st.strike && st.fontColor == null && st.fontSizePt == null
        val fontId = if (sameFont) kept("fontId") else if (old == null && plainFont) 0 else newFonts.id(font(st, old, fonts.getOrNull(kept("fontId"))))
        val fillId = if (old != null && old.fill == st.fill) kept("fillId") else st.fill?.let { c ->
            newFills.id("""<fill><patternFill patternType="solid"><fgColor rgb="${argb(c)}"/><bgColor indexed="64"/></patternFill></fill>""")
        } ?: 0
        val borderId = if (old != null && old.borders == st.borders) kept("borderId") else st.borders?.let { newBorders.id(border(it)) } ?: 0
        val numFmtId = if (old != null && old.numFmt == st.numFmt) kept("numFmtId") else st.numFmt?.let(::format) ?: 0

        val attributes = LinkedHashMap<String, String>()
        from?.attributes?.let { attributes += it }
        attributes["numFmtId"] = numFmtId.toString()
        attributes["fontId"] = fontId.toString()
        attributes["fillId"] = fillId.toString()
        attributes["borderId"] = borderId.toString()
        if (attributes["xfId"] == null) attributes["xfId"] = "0"
        if (numFmtId != 0) attributes["applyNumberFormat"] = "1"
        if (fontId != 0) attributes["applyFont"] = "1"
        if (fillId != 0) attributes["applyFill"] = "1"
        if (borderId != 0) attributes["applyBorder"] = "1"

        val alignment = LinkedHashMap<String, String>()
        from?.child("alignment")?.attributes?.let { alignment += it }
        if (old == null || old.hAlign != st.hAlign) {
            if (st.hAlign == null) alignment.remove("horizontal") else alignment["horizontal"] = st.hAlign.name.lowercase(java.util.Locale.ROOT)
        }
        if (old == null || old.wrap != st.wrap) {
            if (st.wrap) alignment["wrapText"] = "1" else { alignment.remove("wrapText"); if (alignment["horizontal"] == "justify") alignment.remove("horizontal") }
        }
        if (alignment.isNotEmpty()) attributes["applyAlignment"] = "1"
        val children = ArrayList<XmlNode>()
        if (alignment.isNotEmpty()) children += XmlElement("alignment", alignment, emptyList())
        from?.elements?.filter { it.localName != "alignment" }?.let { children += it.map(::bare) }
        return XmlWriter.write(XmlElement("xf", attributes, children))
    }

    /** The element without namespace prefixes; [appended] gives them back. */
    private fun bare(e: XmlElement): XmlElement = XmlElement(e.localName, e.attributes, e.children.map { if (it is XmlElement) bare(it) else it })

    private val fontOrder = listOf("b", "i", "strike", "condense", "extend", "outline", "shadow", "u", "vertAlign", "sz", "color", "name", "family", "charset", "scheme")

    private fun font(st: CellStyle, old: CellStyle?, from: XmlElement?): String {
        val parts = LinkedHashMap<String, XmlElement>()
        (from ?: fonts.firstOrNull())?.elements?.forEach { parts[it.localName] = bare(it) }
        fun flag(name: String, value: Boolean, before: Boolean?) {
            if (value == before) return
            if (value) parts[name] = XmlElement(name, emptyMap(), emptyList()) else parts.remove(name)
        }
        flag("b", st.bold, old?.bold)
        flag("i", st.italic, old?.italic)
        flag("strike", st.strike, old?.strike)
        flag("u", st.underline, old?.underline)
        if (old == null || old.fontSizePt != st.fontSizePt || parts["sz"] == null) {
            val size = st.fontSizePt ?: defaultSize ?: 11f
            parts["sz"] = XmlElement("sz", mapOf("val" to if (size == size.toInt().toFloat()) size.toInt().toString() else size.toString()), emptyList())
        }
        if (old == null || old.fontColor != st.fontColor) {
            val plain = fonts.firstOrNull()?.child("color")?.let(::bare)
            val color = st.fontColor?.let { XmlElement("color", mapOf("rgb" to argb(it)), emptyList()) } ?: plain
            if (color != null) parts["color"] = color else parts.remove("color")
        }
        if (parts["name"] == null) parts["name"] = XmlElement("name", mapOf("val" to "Calibri"), emptyList())
        val children = parts.values.sortedBy { fontOrder.indexOf(it.localName).let { i -> if (i < 0) fontOrder.size else i } }
        return XmlWriter.write(XmlElement("font", emptyMap(), children))
    }

    private fun border(b: CellBorders): String = buildString {
        fun side(name: String, s: BorderSide?) {
            if (s == null) append("<$name/>") else append("""<$name style="${xmlEscape(s.style)}">${s.color?.let { """<color rgb="${argb(it)}"/>""" } ?: """<color auto="1"/>"""}</$name>""")
        }
        append("<border>")
        side("left", b.left)
        side("right", b.right)
        side("top", b.top)
        side("bottom", b.bottom)
        append("<diagonal/></border>")
    }

    private fun format(code: String): Int =
        NumberFormat.builtinId(code) ?: numFmts.entries.firstOrNull { it.value == code }?.key ?: newFmts.getOrPut(code) { nextFmt++ }

    /** The stylesheet [original] with the new records added, or a complete one when there was none. */
    fun written(original: String?): String {
        if (original == null || root == null) return fresh()
        var out: XmlElement = root
        fun add(tag: String, items: Collection<String>) {
            if (items.isEmpty()) return
            val new = items.map { prefixed(XmlParser.parse(it)) }
            val existing = out.child(tag)
            val whole = if (existing != null) {
                XmlElement(existing.name, LinkedHashMap(existing.attributes).also { it["count"] = (existing.elements.size + new.size).toString() }, existing.children + new)
            } else {
                XmlElement(prefix + tag, mapOf("count" to new.size.toString()), new)
            }
            out = if (existing != null) out.withChildren(out.children.map { if (it === existing) whole else it }) else {
                val after = ORDER.indexOf(tag)
                val at = out.children.indexOfFirst { it is XmlElement && ORDER.indexOf(it.localName) > after }.let { if (it < 0) out.children.size else it }
                out.withChildren(out.children.subList(0, at) + whole + out.children.subList(at, out.children.size))
            }
        }
        add("numFmts", newFmts.map { (code, id) -> """<numFmt numFmtId="$id" formatCode="${xmlEscape(code)}"/>""" })
        add("fonts", if (fonts.isEmpty() && (newFonts.added.isNotEmpty() || xfs.isEmpty())) listOf(PLAIN_FONT) + newFonts.added.keys else newFonts.added.keys)
        add("fills", if (newFills.added.isNotEmpty()) PLAIN_FILLS.drop(fills.size) + newFills.added.keys else emptyList())
        add("borders", if (newBorders.added.isNotEmpty() && borders.isEmpty()) listOf(PLAIN_BORDER) + newBorders.added.keys else newBorders.added.keys)
        add("cellXfs", if (newXfs.added.isNotEmpty() && xfs.isEmpty()) listOf(PLAIN_XF) + newXfs.added.keys else newXfs.added.keys)
        return if (out === root) original else XmlWriter.write(out, declaration = true)
    }

    private fun prefixed(e: XmlElement): XmlElement =
        if (prefix.isEmpty()) e else XmlElement(prefix + e.localName, e.attributes, e.children.map { if (it is XmlElement) prefixed(it) else it })

    private fun fresh(): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><styleSheet xmlns="$MAIN_NS">""")
        fun table(tag: String, items: Collection<String>) {
            if (items.isEmpty()) return
            append("""<$tag count="${items.size}">""")
            items.forEach { append(it) }
            append("</$tag>")
        }
        table("numFmts", newFmts.map { (code, id) -> """<numFmt numFmtId="$id" formatCode="${xmlEscape(code)}"/>""" })
        table("fonts", listOf(PLAIN_FONT) + newFonts.added.keys)
        table("fills", PLAIN_FILLS + newFills.added.keys)
        table("borders", listOf(PLAIN_BORDER) + newBorders.added.keys)
        append("""<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>""")
        table("cellXfs", listOf(PLAIN_XF) + newXfs.added.keys)
        append("""<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>""")
    }

    companion object {
        const val MAIN_NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        private const val PLAIN_FONT = """<font><sz val="11"/><name val="Calibri"/><family val="2"/></font>"""
        private val PLAIN_FILLS = listOf("""<fill><patternFill patternType="none"/></fill>""", """<fill><patternFill patternType="gray125"/></fill>""")
        private const val PLAIN_BORDER = "<border><left/><right/><top/><bottom/><diagonal/></border>"
        private const val PLAIN_XF = """<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>"""
        private val ORDER = listOf("numFmts", "fonts", "fills", "borders", "cellStyleXfs", "cellXfs", "cellStyles", "dxfs", "tableStyles", "colors", "extLst")
    }
}
