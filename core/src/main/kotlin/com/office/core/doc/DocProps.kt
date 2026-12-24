package com.office.core.doc

import com.office.core.ole.Bin
import com.office.core.word.Props
import com.office.core.word.WordValues
import java.util.TreeMap

/** What the properties of a paragraph say besides how it looks. */
internal class ParagraphFacts {
    /** In how many tables, one in the other, it stands. */
    var depth = 0
    /** It only holds what is said about the row above it. */
    var rowEnd = false
    /** It is the last one in a cell of a table that stands in another table. */
    var cellEnd = false
    var style: Int? = null
    var list: Int? = null
    var level: Int? = null
    var toRight = false
}

/** What the properties of letters say besides how they look. */
internal class LetterFacts {
    var style = 0
    /** The letter is a sign for something else: a picture, the number of a note. */
    var special = false
    /** Where the picture or the data of a field stand. */
    var picture = -1
    var data = false
    var embedded = false
    /** A letter of a font that has signs instead of letters. */
    var symbol = 0
    var symbolFont = -1
    var inserted = false; var insertedBy = 0; var insertedAt = 0
    var deleted = false; var deletedBy = 0; var deletedAt = 0
}

/** Turns the properties in old Word files into those of a .docx file. */
internal class DocProps(private val fonts: List<String>) {

    /** Reads [s] into [to]. [below] tells whether the styles switch something on: letters can ask for the opposite of it. */
    fun letters(s: Sprms, to: Props, facts: LetterFacts, below: (String) -> Boolean) {
        val b = s.b
        s.each { op, at, size ->
            fun switch(name: String) {
                when (b.u8(at)) {
                    0 -> to.switch(name, false)
                    1 -> to.switch(name, true)
                    0x80 -> to.drop(name)
                    0x81 -> to.switch(name, !below(name))
                }
            }
            fun font(vararg names: String) { fonts.getOrNull(b.u16(at))?.let { f -> to.add("rFonts", *names.map { it to f }.toTypedArray()) } }
            when (op) {
                0x0800 -> facts.deleted = b.u8(at) != 0
                0x0801 -> facts.inserted = b.u8(at) != 0
                0x4804 -> facts.insertedBy = b.u16(at)
                0x6805 -> facts.insertedAt = b.i32(at)
                0x4863 -> facts.deletedBy = b.u16(at)
                0x6864 -> facts.deletedAt = b.i32(at)
                0x6A03 -> { facts.picture = b.i32(at); facts.special = true }
                0x0806 -> facts.data = b.u8(at) != 0
                0x080A -> facts.embedded = b.u8(at) != 0
                0x0856 -> facts.embedded = b.u8(at) != 0
                0x0855 -> facts.special = b.u8(at) != 0
                0x6A09 -> { facts.symbolFont = b.u16(at); facts.symbol = b.u16(at + 2); facts.special = true }
                0x4A30 -> { facts.style = b.u16(at) }
                0x2A33 -> to.clear()
                0x0835 -> switch("b")
                0x0836 -> switch("i")
                0x0837 -> switch("strike")
                0x0838 -> switch("outline")
                0x0839 -> switch("shadow")
                0x083A -> switch("smallCaps")
                0x083B -> switch("caps")
                0x083C -> switch("vanish")
                0x0854 -> switch("imprint")
                0x0858 -> switch("emboss")
                0x085C -> switch("bCs")
                0x085D -> switch("iCs")
                0x2A53 -> switch("dstrike")
                0x085A -> switch("rtl")
                0x0882 -> switch("cs")
                0x0875 -> switch("noProof")
                0x0818 -> switch("specVanish")
                0x2A34 -> to.set("em", "val" to listOf("none", "dot", "comma", "circle", "underDot").getOrElse(b.u8(at)) { "none" })
                0x2A0C -> to.set("highlight", "val" to WordValues.highlight(b.u8(at)))
                0x2A3E -> to.add("u", "val" to WordValues.underline(b.u8(at)))
                0x6877 -> color(b, at).let { if (it != "auto" && "u" in to) to.add("u", "color" to it) }
                0x8840 -> to.set("spacing", "val" to b.i16(at))
                0x2A42 -> to.set("color", "val" to WordValues.color(b.u8(at)))
                0x6870 -> to.set("color", "val" to color(b, at))
                0x4A43 -> to.set("sz", "val" to b.u16(at))
                0x4A61 -> to.set("szCs", "val" to b.u16(at))
                0x4845 -> to.set("position", "val" to b.i16(at))
                0x2A48 -> to.set("vertAlign", "val" to listOf("baseline", "superscript", "subscript").getOrElse(b.u8(at)) { "baseline" })
                0x484B -> to.set("kern", "val" to b.u16(at))
                0x4852 -> if (b.u16(at) in 1..600) to.set("w", "val" to b.u16(at))
                0x4A4F -> font("ascii")
                0x4A50 -> font("eastAsia")
                0x4A51 -> font("hAnsi")
                0x4A5E -> font("cs")
                0x6865 -> to.line("bdr", b, at, false)
                0xCA72 -> if (size >= 8) to.line("bdr", b, at, true)
                0x4866 -> to.oldShade(b.u16(at))
                0xCA71 -> if (size >= 10) to.shade(b, at)
                0x486D, 0x4873 -> WordValues.language(b.u16(at))?.let { to.add("lang", "val" to it) }
                0x486E, 0x4874 -> WordValues.language(b.u16(at))?.let { to.add("lang", "eastAsia" to it) }
                0x485F -> WordValues.language(b.u16(at))?.let { to.add("lang", "bidi" to it) }
                0x2859 -> to.set("effect", "val" to listOf("none", "lights", "blinkBackground", "sparkle", "antsBlack", "antsRed", "shimmer").getOrElse(b.u8(at)) { "none" })
            }
        }
    }

    /** Only what says where a paragraph stands and which style and list it has. */
    fun facts(s: Sprms, facts: ParagraphFacts) {
        val b = s.b
        s.each { op, at, _ ->
            when (op) {
                0x4600 -> facts.style = b.u16(at)
                0x460B -> facts.list = b.u16(at)
                0x260A -> facts.level = b.u8(at).coerceAtMost(8)
                0x2416 -> if (b.u8(at) == 0) facts.depth = 0 else facts.depth = maxOf(facts.depth, 1)
                0x2417 -> facts.rowEnd = b.u8(at) != 0
                0x6649 -> facts.depth = b.i32(at).coerceIn(0, 40)
                0x664A -> facts.depth = (facts.depth + b.i32(at)).coerceIn(0, 40)
                0x244B -> facts.cellEnd = b.u8(at) != 0
                0x244C -> facts.rowEnd = b.u8(at) != 0
                0x2441 -> facts.toRight = b.u8(at) != 0
            }
        }
    }

    /** Reads what [list] says about the look of a paragraph into [to]; [toRight] when its style writes from right to left. */
    fun paragraph(list: List<Sprms>, to: Props, toRight: Boolean) {
        val lines = Props.sides()
        val tabs = TreeMap<Int, String>()
        val frame = Frame()
        for (s in list) {
            val b = s.b
            var rtl = toRight
            s.find(0x2441)?.let { rtl = b.u8(it) != 0 }
            // The newer properties know which side is the first one; the older ones only know left and right.
            val start = if (rtl) "right" else "left"
            val end = if (rtl) "left" else "right"
            s.each { op, at, size ->
                fun on() = b.u8(at) != 0
                when (op) {
                    0x2403 -> WordValues.align(b.u8(at)).let { to.set("jc", "val" to if (rtl && it == "left") "right" else if (rtl && it == "right") "left" else it) }
                    0x2461 -> to.set("jc", "val" to WordValues.align(b.u8(at)))
                    0x2405 -> to.switch("keepLines", on())
                    0x2406 -> to.switch("keepNext", on())
                    0x2407 -> to.switch("pageBreakBefore", on())
                    0x240C -> to.switch("suppressLineNumbers", on())
                    0x242A -> to.switch("suppressAutoHyphens", on())
                    0x2431 -> to.switch("widowControl", on())
                    0x2433 -> to.switch("kinsoku", on())
                    0x2434 -> to.switch("wordWrap", on())
                    0x2435 -> to.switch("overflowPunct", on())
                    0x2436 -> to.switch("topLinePunct", on())
                    0x2437 -> to.switch("autoSpaceDE", on())
                    0x2438 -> to.switch("autoSpaceDN", on())
                    0x2447 -> to.switch("snapToGrid", on())
                    0x2448 -> to.switch("adjustRightInd", on())
                    0x2441 -> to.switch("bidi", on())
                    0x246D -> to.switch("contextualSpacing", on())
                    0x2470 -> to.switch("mirrorIndents", on())
                    0x4439 -> to.set("textAlignment", "val" to listOf("top", "center", "baseline", "bottom", "auto").getOrElse(b.u16(at)) { "auto" })
                    0x2640 -> if (b.u8(at) < 9) to.set("outlineLvl", "val" to b.u8(at)) else to.drop("outlineLvl")
                    0x840F -> to.add("ind", start to b.i16(at))
                    0x840E -> to.add("ind", end to b.i16(at))
                    0x845E -> to.add("ind", "left" to b.i16(at))
                    0x845D -> to.add("ind", "right" to b.i16(at))
                    0x8411, 0x8460 -> b.i16(at).let { v ->
                        to.add("ind", (if (v < 0) "hanging" else "firstLine") to kotlin.math.abs(v))
                        to.drop("ind", if (v < 0) "firstLine" else "hanging")
                    }
                    0x6412 -> {
                        val v = b.i16(at)
                        when {
                            b.u16(at + 2) != 0 -> if (v > 0) to.add("spacing", "line" to v, "lineRule" to "auto")
                            v == 0 -> to.add("spacing", "line" to 240, "lineRule" to "auto")
                            else -> to.add("spacing", "line" to kotlin.math.abs(v), "lineRule" to if (v < 0) "exact" else "atLeast")
                        }
                    }
                    0xA413 -> to.add("spacing", "before" to b.u16(at))
                    0xA414 -> to.add("spacing", "after" to b.u16(at))
                    0x245B -> to.add("spacing", "beforeAutospacing" to b.u8(at).coerceAtMost(1))
                    0x245C -> to.add("spacing", "afterAutospacing" to b.u8(at).coerceAtMost(1))
                    0xC60D -> tabs(b, at, size, 2, tabs)
                    0xC615 -> tabs(b, at, size, 4, tabs)
                    0x6424, 0x6425, 0x6426, 0x6427, 0x6428, 0x6629 -> lines.line(BORDERS[if (op == 0x6629) 5 else op - 0x6424], b, at, false)
                    0xC64E, 0xC64F, 0xC650, 0xC651, 0xC652, 0xC653 -> if (size >= 8) lines.line(BORDERS[op - 0xC64E], b, at, true)
                    0x442D -> to.oldShade(b.u16(at))
                    0xC64D -> if (size >= 10) to.shade(b, at)
                    0x443A -> flow(b.u16(at))?.let { to.set("textDirection", "val" to it) }
                    0x261B -> frame.anchors = b.u8(at)
                    0x8418 -> frame.x = b.i16(at)
                    0x8419 -> frame.y = b.i16(at)
                    0x841A -> frame.width = b.i16(at)
                    0x442B -> frame.height = b.u16(at)
                    0x842E -> frame.roomY = b.i16(at)
                    0x842F -> frame.roomX = b.i16(at)
                    0x2423 -> frame.wrap = b.u8(at)
                    0x442C -> frame.drop = b.u16(at)
                }
            }
        }
        to.content("pBdr", lines.inside())
        if (tabs.isNotEmpty()) to.content("tabs", tabs.values.joinToString(""))
        frame.write(to)
    }

    /** Tab stops: first those that go, with [gone] bytes for each, then the new ones and what they are like. */
    private fun tabs(b: Bin, at: Int, size: Int, gone: Int, tabs: TreeMap<Int, String>) {
        val end = at + size
        var p = at
        val away = b.u8(p++)
        for (i in 0 until away) if (p + i * 2 + 2 <= end) b.i16(p + i * 2).let { tabs[it] = "<w:tab w:val=\"clear\" w:pos=\"$it\"/>" }
        p += away * gone
        if (p >= end) return
        val more = b.u8(p++)
        for (i in 0 until more) {
            if (p + more * 2 + i >= end) break
            val place = b.i16(p + i * 2)
            val kind = b.u8(p + more * 2 + i)
            val name = when (kind and 7) { 1 -> "center"; 2 -> "right"; 3 -> "decimal"; 4 -> "bar"; 6 -> "num"; else -> "left" }
            val leader = when (kind ushr 3 and 7) { 1 -> "dot"; 2 -> "hyphen"; 3 -> "underscore"; 4 -> "heavy"; 5 -> "middleDot"; else -> null }
            tabs[place] = "<w:tab w:val=\"$name\"${if (leader == null) "" else " w:leader=\"$leader\""} w:pos=\"$place\"/>"
        }
    }

    /** A paragraph with its own place on the page, such as a large first letter. */
    private class Frame {
        var anchors = 0
        var x: Int? = null
        var y: Int? = null
        var width = 0
        var height = 0
        var roomX = 0
        var roomY = 0
        var wrap = 0
        var drop = 0

        fun write(to: Props) {
            if (x == null && y == null && width == 0 && height == 0 && anchors == 0 && drop == 0) return
            val kind = drop and 7
            if (kind != 0) to.add("framePr", "dropCap" to if (kind == 1) "drop" else "margin", "lines" to (drop ushr 3 and 31).coerceAtLeast(1))
            if (width != 0) to.add("framePr", "w" to width)
            if (height and 0x7FFF != 0) to.add("framePr", "h" to (height and 0x7FFF), "hRule" to if (height and 0x8000 != 0) "atLeast" else "exact")
            if (roomX != 0) to.add("framePr", "hSpace" to roomX)
            if (roomY != 0) to.add("framePr", "vSpace" to roomY)
            to.add("framePr", "wrap" to when (wrap) { 1 -> "notBeside"; 2 -> "around"; 3 -> "none"; 4 -> "tight"; 5 -> "through"; else -> "auto" })
            to.add("framePr", "vAnchor" to when (anchors ushr 4 and 3) { 0 -> "margin"; 1 -> "page"; else -> "text" }, "hAnchor" to when (anchors ushr 6 and 3) { 1 -> "margin"; 2 -> "page"; else -> "text" })
            when (val v = x) {
                null, 0 -> Unit
                -4 -> to.add("framePr", "xAlign" to "center")
                -8 -> to.add("framePr", "xAlign" to "right")
                -12 -> to.add("framePr", "xAlign" to "inside")
                -16 -> to.add("framePr", "xAlign" to "outside")
                else -> to.add("framePr", "x" to v)
            }
            when (val v = y) {
                null, 0 -> Unit
                -4 -> to.add("framePr", "yAlign" to "top")
                -8 -> to.add("framePr", "yAlign" to "center")
                -12 -> to.add("framePr", "yAlign" to "bottom")
                -16 -> to.add("framePr", "yAlign" to "inside")
                -20 -> to.add("framePr", "yAlign" to "outside")
                else -> to.add("framePr", "y" to v)
            }
        }
    }

    companion object {
        private val BORDERS = listOf("top", "left", "bottom", "right", "between", "bar")

        /** Red, green, blue and whether it is left to the program. */
        fun color(b: Bin, at: Int): String = if (b.u8(at + 3) == 0xFF) "auto" else "%02X%02X%02X".format(b.u8(at), b.u8(at + 1), b.u8(at + 2))

        /** A line in the short form of Word 97 or, with any colour, in the form of later versions. */
        fun Props.line(name: String, b: Bin, at: Int, long: Boolean) {
            val color: String
            val p: Int
            if (long) { color = color(b, at); p = at + 4 } else { color = WordValues.color(b.u8(at + 2)); p = at }
            val width = b.u8(p)
            val kind = b.u8(p + 1)
            val more = b.u8(if (long) p + 2 else p + 3)
            if (kind == 0 || kind == 0xFF) { set(name, "val" to "nil"); return }
            set(name, "val" to WordValues.border(kind), "sz" to if (kind >= 64) width * 8 else width, "space" to (more and 31), "color" to color)
            if (more and 0x20 != 0) add(name, "shadow" to 1)
        }

        /** The ground of letters, a paragraph or a cell, two colours and a pattern of them, in 16 bits. */
        fun Props.oldShade(v: Int) {
            if (v == 0xFFFF) return drop("shd")
            set("shd", "val" to WordValues.pattern(v ushr 10 and 0x3F), "color" to WordValues.color(v and 0x1F), "fill" to WordValues.color(v ushr 5 and 0x1F))
        }

        fun Props.shade(b: Bin, at: Int) {
            val kind = b.u16(at + 8)
            if (kind == 0xFFFF) return drop("shd")
            set("shd", "val" to WordValues.pattern(kind), "color" to color(b, at), "fill" to color(b, at + 4))
        }

        /** In which direction lines run. */
        fun flow(v: Int): String? = when (v and 7) { 1 -> "tbRl"; 3 -> "btLr"; 4 -> "lrTbV"; 5 -> "tbRlV"; else -> null }
    }
}
