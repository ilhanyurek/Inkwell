package com.office.core.doc

import com.office.core.word.Props
import com.office.core.word.WordPackage
import com.office.core.word.WordValues
import com.office.core.xml.xmlEscape

/** The styles of an old Word file. */
internal class DocStyles(private val file: DocFile, private val props: DocProps, private val fonts: List<String>) {
    class Style(
        val number: Int, val known: Int, val kind: Int, val base: Int, val next: Int, val link: Int, val name: String,
        val paragraph: Sprms?, val letters: Sprms?,
    ) {
        var id = ""
        /** What it switches on or off itself. */
        val switches = HashMap<String, Boolean>()
        val facts = ParagraphFacts()
        /** Letters as they look in it, without the styles it is based on. */
        val look = Props.letters()
    }

    private val all = HashMap<Int, Style>()
    /** Fonts of documents that name none, for Latin, East Asian, other and right-to-left letters. */
    private var plain = IntArray(4)

    operator fun get(number: Int): Style? = all[number]

    init {
        runCatching { read() }
        val ids = HashSet<String>()
        for (s in all.values.sortedBy { it.number }) {
            val name = WordValues.style(s.known) ?: s.name
            val word = name.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }.joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }.let { if (it.startsWith("Toc")) "TOC" + it.drop(3) else it }.ifEmpty { "Style${s.number}" }
            var id = word
            var n = 1
            while (!ids.add(id.lowercase())) id = word + n++
            s.id = id
        }
        // A style can switch something to the opposite of what the one below it says, so those come first.
        val done = HashSet<Int>()
        fun prepare(s: Style) {
            if (!done.add(s.number)) return
            all[s.base]?.let(::prepare)
            s.paragraph?.let { props.facts(it, s.facts) }
            s.letters?.let { props.letters(it, s.look, LetterFacts()) { name -> s.kind != LETTERS && on(s.base, name) } }
            for (name in SWITCHES) if (name in s.look) s.switches[name] = s.look[name] != "0"
        }
        for (s in all.values) prepare(s)
    }

    private fun read() {
        val t = file.table
        val (at, length) = file.position(0xA2)
        if (length <= 4) return
        val count = t.u16(at + 2)
        val base = t.u16(at + 4)
        plain = intArrayOf(t.u16(at + 14), t.u16(at + 16), t.u16(at + 18), if (t.u16(at) >= 20) t.u16(at + 20) else 0)
        var p = at + 2 + t.u16(at)
        for (number in 0 until count) {
            if (p + 2 > at + length) break
            val size = t.u16(p)
            val std = p + 2
            p = std + size
            if (size < base + 2) continue
            val kind = t.u16(std + 2) and 15
            val letters = t.u16(std + base).coerceIn(0, 255)
            val name = String(CharArray(letters) { t.u16(std + base + 2 + it * 2).toChar() }).trim('\u0000')
            var x = std + base + 2 + (letters + 1) * 2
            val parts = ArrayList<Sprms>()
            for (i in 0 until (t.u16(std + 4) and 15)) {
                if ((x - std) % 2 == 1) x++
                val bytes = t.u16(x)
                if (x + 2 + bytes > p) break
                // The properties of paragraphs begin with the number of the style.
                val skip = if (kind == PARAGRAPH && i == 0 || kind == TABLE && i == 1 || kind == LIST) 2 else 0
                parts += Sprms(t, x + 2 + minOf(skip, bytes), x + 2 + bytes)
                x += 2 + bytes
            }
            all[number] = Style(
                number, t.u16(std) and 0xFFF, kind, t.u16(std + 2) ushr 4, t.u16(std + 4) ushr 4, if (base >= 18) t.u16(std + 10) and 0xFFF else 0, name,
                parts.getOrNull(if (kind == TABLE) 1 else 0).takeIf { kind != LETTERS }, parts.getOrNull(when (kind) { LETTERS -> 0; TABLE -> 2; else -> 1 }).takeIf { kind != LIST },
            )
        }
    }

    private inline fun <T> up(number: Int, f: (Style) -> T?): T? {
        var n = number
        var guard = 0
        while (guard++ < 30) { val s = all[n] ?: return null; f(s)?.let { return it }; n = s.base }
        return null
    }

    /** Whether the style [number], or one that it is based on, switches [name] on. */
    fun on(number: Int, name: String): Boolean = up(number) { it.switches[name] } ?: false

    fun toRight(number: Int): Boolean = up(number) { s -> s.paragraph?.takeIf { it.find(0x2441) != null }?.let { s.facts.toRight } } ?: false

    /** The font a style gives to its letters. */
    fun font(number: Int): String? = up(number) { s -> s.look["rFonts", "ascii"] } ?: fonts.getOrNull(plain[0])

    fun write(part: WordPackage.Part) {
        val x = part.xml
        val letters = Props.letters()
        fun font(i: Int) = fonts.getOrNull(plain[i])
        letters.set("rFonts", "ascii" to font(0), "hAnsi" to (font(2) ?: font(0)), "eastAsia" to font(1), "cs" to font(3))
        letters.set("sz", "val" to 20)
        letters.set("szCs", "val" to 20)
        x.append("<w:docDefaults><w:rPrDefault>").append(letters.within("rPr")).append("</w:rPrDefault><w:pPrDefault/></w:docDefaults>")
        for (s in all.values.sortedBy { it.number }) {
            val kind = when (s.kind) { PARAGRAPH -> "paragraph"; LETTERS -> "character"; TABLE -> "table"; LIST -> "numbering"; else -> continue }
            x.append("<w:style w:type=\"$kind\"")
            if (s.known in DEFAULTS) x.append(" w:default=\"1\"")
            val name = WordValues.style(s.known) ?: s.name.ifEmpty { s.id }
            x.append(" w:styleId=\"${s.id}\"><w:name w:val=\"${xmlEscape(name, attribute = true)}\"/>")
            all[s.base]?.takeIf { it !== s && it.kind == s.kind }?.let { x.append("<w:basedOn w:val=\"${it.id}\"/>") }
            all[s.next]?.takeIf { it !== s && it.kind == PARAGRAPH && s.kind == PARAGRAPH }?.let { x.append("<w:next w:val=\"${it.id}\"/>") }
            all[s.link]?.takeIf { s.link != 0 && it !== s && it.kind + s.kind == PARAGRAPH + LETTERS }?.let { x.append("<w:link w:val=\"${it.id}\"/>") }
            if (s.known in 1..9 || s.known == 0 || s.known == 62) x.append("<w:qFormat/>")
            s.paragraph?.let { sprms ->
                val p = Props.paragraph()
                props.paragraph(listOf(sprms), p, s.base != s.number && toRight(s.base))
                p.numbered(s.facts.list, s.facts.level)
                x.append(p.within("pPr"))
            }
            x.append(s.look.within("rPr")).append("</w:style>")
        }
    }

    companion object {
        const val PARAGRAPH = 1
        const val LETTERS = 2
        const val TABLE = 3
        const val LIST = 4
        /** Normal, Default Paragraph Font, Normal Table, No List. */
        private val DEFAULTS = setOf(0, 65, 105, 107)
        private val SWITCHES = listOf("b", "i", "strike", "dstrike", "outline", "shadow", "smallCaps", "caps", "vanish", "imprint", "emboss", "bCs", "iCs")

        /** The list a paragraph belongs to; 0 takes it out of the list of its style. */
        fun Props.numbered(list: Int?, level: Int?) {
            if (list == null && level == null) return
            val id = list?.let { if (it in 1..2046) it else 0 }
            content("numPr", (if (level != null && id != 0) "<w:ilvl w:val=\"$level\"/>" else "") + (if (id != null) "<w:numId w:val=\"$id\"/>" else ""))
        }
    }
}
