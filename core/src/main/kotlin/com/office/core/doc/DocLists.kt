package com.office.core.doc

import com.office.core.word.Props
import com.office.core.word.WordPackage
import com.office.core.word.WordValues
import com.office.core.xml.xmlEscape

/** The numbered and bulleted lists of an old Word file: what each level looks like, and lists that start again or differ from others. */
internal class DocLists(private val file: DocFile, private val props: DocProps, private val styles: DocStyles) {
    private class Level(val xml: (Int) -> String, val end: Int)

    fun write(part: () -> WordPackage.Part) {
        val t = file.table
        val (lst, lstSize) = file.position(0x2E2)
        val (lfo, lfoSize) = file.position(0x2EA)
        if (lstSize < 2 || lfoSize < 4) return
        val x = part().xml
        val count = t.i16(lst).coerceIn(0, (lstSize - 2) / 28)
        val byId = HashMap<Int, Int>()
        var at = lst + 2 + count * 28
        for (i in 0 until count) {
            val head = lst + 2 + i * 28
            byId[t.i32(head)] = i
            val simple = t.u8(head + 26) and 1 != 0
            x.append("<w:abstractNum w:abstractNumId=\"$i\"><w:multiLevelType w:val=\"${if (simple) "singleLevel" else if (t.u8(head + 26) and 0x10 != 0) "hybridMultilevel" else "multilevel"}\"/>")
            for (l in 0 until if (simple) 1 else 9) {
                if (at + 28 > t.b.size) break
                val level = level(at, styles[t.u16(head + 8 + l * 2)]?.takeIf { it.kind == DocStyles.PARAGRAPH && t.u16(head + 8 + l * 2) != 0xFFF && it.facts.list != null }?.id)
                x.append(level.xml(l))
                at = level.end
            }
            x.append("</w:abstractNum>")
        }

        val lists = t.i32(lfo).coerceIn(0, minOf(2046, (lfoSize - 4) / 16))
        at = lfo + 4 + lists * 16
        for (i in 0 until lists) {
            val head = lfo + 4 + i * 16
            val changes = t.u8(head + 12)
            val own = StringBuilder()
            if (changes in 1..9) {
                while (t.i32(at) == -1 && at < t.b.size) at += 4
                for (n in 0 until changes) {
                    val start = t.i32(at)
                    val flags = t.i32(at + 4)
                    at += 8
                    val l = flags and 15
                    own.append("<w:lvlOverride w:ilvl=\"${l.coerceAtMost(8)}\">")
                    if (flags and 0x10 != 0 && flags and 0x20 == 0) own.append("<w:startOverride w:val=\"${start.coerceIn(0, 32767)}\"/>")
                    if (flags and 0x20 != 0) {
                        val level = level(at, null)
                        own.append(level.xml(l.coerceAtMost(8)))
                        at = level.end
                    }
                    own.append("</w:lvlOverride>")
                }
            }
            val kind = byId[t.i32(head)] ?: continue
            x.append("<w:num w:numId=\"${i + 1}\"><w:abstractNumId w:val=\"$kind\"/>").append(own).append("</w:num>")
        }
    }

    private fun level(at: Int, style: String?): Level {
        val t = file.table
        val start = t.i32(at).coerceIn(0, 32767)
        val format = t.u8(at + 4)
        val flags = t.u8(at + 5)
        val follow = t.u8(at + 15)
        val letterBytes = t.u8(at + 24)
        val paragraphBytes = t.u8(at + 25)
        val restart = t.u8(at + 26)
        val paragraph = Props.paragraph()
        val sprms = Sprms(t, at + 28, at + 28 + paragraphBytes)
        props.paragraph(listOf(sprms), paragraph, false)
        val letters = Props.letters()
        props.letters(Sprms(t, sprms.to, sprms.to + letterBytes), letters, LetterFacts()) { false }
        val size = t.u16(sprms.to + letterBytes).coerceIn(0, 255)
        val text = StringBuilder()
        for (i in 0 until size) t.u16(sprms.to + letterBytes + 2 + i * 2).let { c -> if (c < 9) text.append('%').append(c + 1) else text.append(c.toChar()) }
        return Level({ l ->
            buildString {
                append("<w:lvl w:ilvl=\"$l\"><w:start w:val=\"$start\"/><w:numFmt w:val=\"${WordValues.number(format)}\"/>")
                if (flags and 8 != 0) append("<w:lvlRestart w:val=\"${restart.coerceAtMost(9)}\"/>")
                if (style != null) append("<w:pStyle w:val=\"$style\"/>")
                if (flags and 4 != 0) append("<w:isLgl/>")
                if (follow != 0) append("<w:suff w:val=\"${if (follow == 1) "space" else "nothing"}\"/>")
                append("<w:lvlText w:val=\"${xmlEscape(text.toString(), attribute = true)}\"/><w:lvlJc w:val=\"${WordValues.align(flags and 3)}\"/>")
                append(paragraph.within("pPr")).append(letters.within("rPr")).append("</w:lvl>")
            }
        }, sprms.to + letterBytes + 2 + size * 2)
    }
}
