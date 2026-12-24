package com.office.core.doc

import com.office.core.doc.DocProps.Companion.line
import com.office.core.doc.DocStyles.Companion.numbered
import com.office.core.docx.Symbols
import com.office.core.ole.Cfb
import com.office.core.word.OldCell
import com.office.core.word.OldRow
import com.office.core.word.OldTable
import com.office.core.word.Props
import com.office.core.word.WordPackage
import com.office.core.word.WordValues
import com.office.core.xml.xmlEscape
import com.office.core.xml.xmlEscapeText
import com.office.core.zip.ZipPackage
import java.util.Locale

/** Makes a .docx file of a Word 97-2003 file, so that everything the app can do with the one works for the other too. */
internal class DocConverter(bytes: ByteArray) {
    private val file = DocFile(Cfb.read(bytes))
    private val text = file.text
    private val fonts = DocFonts(file)
    private val props = DocProps(fonts.names)
    private val styles = DocStyles(file, props, fonts.names)
    private val out = WordPackage()
    private val shapes = DocShapes(file, out) { from, to, part, into -> story(from, to, Kind.BOX, part, into = into) }
    private val pictures = DocPictures(file, out, shapes)

    private class Paragraph(val start: Int, val mark: Int, val style: Int, val facts: ParagraphFacts, val sprms: List<Sprms>)
    private class Section(val end: Int, val sprms: Sprms)

    private val sections: List<Section> = file.list(0xCA, 12).let { list ->
        (0 until list.count).map { i ->
            val at = file.table.i32(list.data(i) + 2)
            val size = if (at <= 0) 0 else file.word.u16(at)
            Section(minOf(list.cp(i + 1), file.footnotes), if (size == 0 || at + 2 + size > file.word.b.size) DocFile.NONE else Sprms(file.word, at + 2, at + 2 + size))
        }
    }.ifEmpty { listOf(Section(file.footnotes, DocFile.NONE)) }

    /** Where notes are mentioned in the text, with their numbers. */
    private val footnotes = notes(0xAA)
    private val endnotes = notes(0x20A)
    private val comments = notes(0xBA, 30)
    private val authors = strings(0x232)
    private val bookmarks = HashMap<Int, StringBuilder>()

    fun convert(): ZipPackage {
        styles.write(out.styles)
        runCatching { DocLists(file, props, styles).write { out.numbering } }
        fonts.write(out.fonts)
        runCatching { readBookmarks() }
        runCatching { readRemarks() }

        shapes.background()?.let { out.document.xml.append(it); out.settings.xml.append("<w:displayBackgroundShape/>") }
        val body = out.document.xml.append("<w:body>")
        val ends = sections.dropLast(1).mapIndexed { i, s -> s.end - 1 to i }.toMap()
        story(0, file.footnotes, Kind.TEXT, out.document, ends)
        body.append("<w:sectPr>").append(section(sections.size - 1)).append("</w:sectPr></w:body>")

        noteTexts(footnotes, 0xB2, file.footnotes, file.headers, Kind.FOOTNOTE)
        noteTexts(endnotes, 0x212, file.endnotes, file.boxes, Kind.ENDNOTE)
        commentTexts()
        settings()
        return out.build()
    }

    // --- parts of the text --------------------------------------------------------------------------------

    private enum class Kind { TEXT, HEADER, FOOTNOTE, ENDNOTE, COMMENT, BOX }

    /** One part of the text with the fields in it, by each of their signs, and the paragraphs with which its sections end. */
    private class Story(val part: WordPackage.Part, val kind: Kind, val ends: Map<Int, Int>, val marks: Map<Int, Field>) {
        /** The fields that have begun and are kept, in the order they stand in each other. */
        val open = ArrayList<Field>()
        /** Nothing in front of this place is written. */
        var hidden = 0
        fun code() = open.any { !it.inResult }
    }

    /** Writes the text between two places into [part], [into] a place of its own there or at its end. */
    private fun story(from: Int, to: Int, kind: Kind, part: WordPackage.Part, ends: Map<Int, Int> = emptyMap(), into: StringBuilder = part.xml) {
        val end = minOf(to, text.size)
        val list = paragraphs(from, end, kind == Kind.TEXT)
        if (list.isEmpty()) into.append("<w:p/>") else blocks(list, 0, list.size, 0, into, Story(part, kind, ends, fields(from, end)))
    }

    /** The paragraphs between two places in the text. */
    private fun paragraphs(from: Int, to: Int, main: Boolean): List<Paragraph> {
        val list = ArrayList<Paragraph>()
        var start = from
        val sectionEnds = if (main) sections.mapTo(HashSet()) { it.end - 1 } else emptySet<Int>()
        for (cp in from until to) {
            val c = text[cp]
            // The sign of a new page only ends a paragraph where a section ends too.
            if (c != '\r' && c != '\u0007' && !(c == '\u000C' && cp in sectionEnds) && cp != to - 1) continue
            val sprms = file.paragraphSprms(cp)
            val facts = ParagraphFacts()
            for (s in sprms) props.facts(s, facts)
            val style = facts.style ?: file.paragraph(cp)?.style ?: 0
            // Without a sign for the end of the last paragraph all of its letters count.
            val mark = if (c == '\r' || c == '\u0007' || c == '\u000C') cp else cp + 1
            list += Paragraph(start, mark, style, facts, sprms)
            start = cp + 1
        }
        return list
    }

    /** Writes paragraphs that stand in [depth] tables; those deeper inside become tables here. */
    private fun blocks(list: List<Paragraph>, from: Int, to: Int, depth: Int, into: StringBuilder, story: Story) {
        var i = from
        while (i < to) {
            if (list[i].facts.depth <= depth) { paragraph(list[i++], into, story); continue }
            var end = i
            while (end < to && list[end].facts.depth > depth) end++
            table(list, i, end, depth + 1, into, story)
            i = end
        }
    }

    private fun table(list: List<Paragraph>, from: Int, to: Int, depth: Int, into: StringBuilder, story: Story) {
        val rows = ArrayList<OldRow>()
        var cells = ArrayList<String>()
        var start = from
        fun content(until: Int) {
            val cell = StringBuilder()
            blocks(list, start, until, depth, cell, story)
            if (!cell.endsWith("</w:p>")) cell.append("<w:p/>")
            cells += cell.toString()
        }
        for (i in from until to) {
            val p = list[i]
            if (p.facts.depth != depth) continue
            val sign = p.mark < text.size && text[p.mark] == '\u0007'
            when {
                p.facts.rowEnd && (sign || depth > 1) -> {
                    if (start < i) content(i)
                    rows += row(DocRows.row(p.sprms), cells)
                    cells = ArrayList()
                    start = i + 1
                }
                depth == 1 && sign || depth > 1 && p.facts.cellEnd -> { content(i + 1); start = i + 1 }
            }
        }
        // A row whose end is missing.
        if (start < to) content(to)
        if (cells.isNotEmpty()) rows += row(OldRow().also { r -> rows.lastOrNull()?.let { last -> r.left = last.left; r.table.putAll(last.table); r.borders.putAll(last.borders); r.margins.putAll(last.margins); last.cells.forEach { c -> r.cells += OldCell(c.right) } } }, cells)
        if (rows.isNotEmpty()) into.append(OldTable.xml(rows))
    }

    private fun row(row: OldRow, contents: List<String>): OldRow {
        val wide = if (row.cells.isEmpty()) 9000 / contents.size.coerceAtLeast(1) else 1000
        while (row.cells.size < contents.size) row.cells += OldCell((row.cells.lastOrNull()?.right ?: row.left) + wide)
        contents.forEachIndexed { i, c -> row.cells[i].content = c }
        return row
    }

    private fun paragraph(p: Paragraph, into: StringBuilder, story: Story) {
        val look = Props.paragraph()
        styles[p.style]?.takeIf { it.kind == DocStyles.PARAGRAPH && it.known != 0 }?.let { look.set("pStyle", "val" to it.id) }
        props.paragraph(p.sprms, look, styles.toRight(p.style))
        if (p.facts.list != null) look.numbered(p.facts.list, p.facts.level ?: 0) else look.numbered(null, p.facts.level?.takeIf { styles[p.style]?.facts?.list != null })
        look.content("rPr", if (p.mark < text.size) look(p.mark, p.style).xml.removePrefix("<w:rPr>").removeSuffix("</w:rPr>") else "")
        story.ends[p.mark]?.let { look.content("sectPr", section(it)) }
        into.append("<w:p>").append(look.within("pPr"))
        Runs(into, story, p.style).write(p.start, p.mark)
        into.append("</w:p>")
    }

    // --- letters ------------------------------------------------------------------------------------------

    private class Look(val xml: String, val facts: LetterFacts, val font: String?) {
        /** Whether somebody has added or taken away these letters since. */
        val change = if (facts.deleted) "del" else if (facts.inserted) "ins" else ""
    }

    private var lastSpan: DocFile.Span? = null
    private var lastGiven: Sprms? = null
    private var lastStyle = -1
    private var lastLook: Look? = null

    /** How the letter at [cp] looks in a paragraph of this [style]. */
    private fun look(cp: Int, style: Int): Look {
        val span = file.letters(cp)
        val given = file.given(file.piece(cp))
        lastLook?.let { if (span === lastSpan && given === lastGiven && style == lastStyle) return it }
        val look = Props.letters()
        val facts = LetterFacts()
        val all = listOfNotNull(span?.sprms, given)
        for (s in all) s.find(0x4A30)?.let { facts.style = s.b.u16(it) }
        val own = styles[facts.style]?.takeIf { it.kind == DocStyles.LETTERS && it.known != 65 }
        for (s in all) props.letters(s, look, facts) { name -> styles.on(style, name) != (own != null && styles.on(own.number, name)) }
        if (own != null) look.set("rStyle", "val" to own.id)
        val font = look["rFonts", "ascii"] ?: own?.let { styles.font(it.number) } ?: styles.font(style)
        return Look(look.within("rPr"), facts, font).also { lastLook = it; lastSpan = span; lastGiven = given; lastStyle = style }
    }

    /** Collects the letters of one paragraph as runs. */
    private inner class Runs(private val into: StringBuilder, private val story: Story, private val style: Int) {
        private var look: Look? = null
        private var tag = "t"
        private val words = StringBuilder()
        private val run = StringBuilder()

        private fun words() {
            if (words.isNotEmpty()) run.append("<w:$tag xml:space=\"preserve\">").append(xmlEscapeText(words.toString())).append("</w:$tag>")
            words.setLength(0)
        }

        private fun end() {
            words()
            val l = look
            if (run.isNotEmpty() && l != null) {
                val f = l.facts
                when (l.change) { "ins" -> into.append(change("ins", f.insertedBy, f.insertedAt)); "del" -> into.append(change("del", f.deletedBy, f.deletedAt)) }
                into.append("<w:r>").append(l.xml).append(run).append("</w:r>")
                if (l.change.isNotEmpty()) into.append("</w:${l.change}>")
            }
            run.setLength(0)
        }

        private fun change(name: String, by: Int, at: Int) =
            "<w:$name w:id=\"${out.id()}\" w:author=\"${xmlEscape(authors.getOrElse(by) { "" }.ifEmpty { "?" }, attribute = true)}\"${date(at)?.let { " w:date=\"$it\"" } ?: ""}>"

        private fun use(l: Look) {
            if (l === look) return
            if (l.xml != look?.xml || l.change != look?.change) end()
            look = l
        }

        private fun letter(l: Look, c: Char) {
            use(l)
            val t = if (story.code()) if (l.facts.deleted) "delInstrText" else "instrText" else if (l.facts.deleted) "delText" else "t"
            if (t != tag) { words(); tag = t }
            words.append(c)
        }

        private fun put(l: Look, xml: String) { use(l); words(); run.append(xml) }

        private fun outside(xml: String) { end(); into.append(xml) }

        fun write(from: Int, to: Int) {
            for (cp in from until to) {
                bookmarks.remove(cp)?.let { outside(it.toString()) }
                val c = text[cp]
                val field = story.marks[cp]
                if (field != null) { field(field, cp); continue }
                if (cp < story.hidden) continue
                letter(cp, c, look(cp, style))
            }
            bookmarks.remove(to)?.let { outside(it.toString()) }
            end()
        }

        private fun letter(cp: Int, c: Char, l: Look) {
            val f = l.facts
            if (story.code()) { if (c >= ' ' || c == '\t') letter(l, c); return }
            val note = footnotes[cp]?.let { "footnote" to it } ?: endnotes[cp]?.let { "endnote" to it }
            if (note != null) {
                val auto = c == '\u0002'
                put(l, "<w:${note.first}Reference${if (auto) "" else " w:customMarkFollows=\"1\""} w:id=\"${note.second}\"/>")
                if (auto) return
            }
            when {
                f.symbolFont >= 0 && f.special && (c == '(' || c in '\uF020'..'\uF0FF') -> put(l, sign(fonts.names.getOrNull(f.symbolFont), f.symbol))
                c in '\uF020'..'\uF0FF' -> put(l, sign(l.font, c.code))
                c.code in 0x21..0xFF && Symbols.isFont(l.font) -> put(l, sign(l.font, 0xF000 + c.code))
                c >= ' ' && c != '\uFFFE' && c != '\uFFFF' -> letter(l, c)
                c == '\t' -> put(l, "<w:tab/>")
                c == '\u0001' -> if (f.special && f.picture >= 0 && !f.data) runCatching { pictures.inline(f.picture, story.part) }.getOrNull()?.let { put(l, it) }
                c == '\u0002' && story.kind == Kind.FOOTNOTE -> put(l, "<w:footnoteRef/>")
                c == '\u0002' && story.kind == Kind.ENDNOTE -> put(l, "<w:endnoteRef/>")
                c == '\u0005' -> if (story.kind == Kind.COMMENT) put(l, "<w:annotationRef/>") else comments[cp]?.let { put(l, "<w:commentReference w:id=\"$it\"/>") }
                c == '\u0008' -> if (f.special) runCatching { shapes.at(cp, story.part) }.getOrNull()?.let { put(l, it) }
                c == '\u000B' -> put(l, "<w:br/>")
                c == '\u000C' -> put(l, "<w:br w:type=\"page\"/>")
                c == '\u000E' -> put(l, "<w:br w:type=\"column\"/>")
                c == '\u001E' -> put(l, "<w:noBreakHyphen/>")
                c == '\u001F' -> put(l, "<w:softHyphen/>")
            }
        }

        private fun sign(font: String?, code: Int) = "<w:sym w:font=\"${xmlEscape(font ?: "Symbol", attribute = true)}\" w:char=\"${"%04X".format(code and 0xFFFF)}\"/>"

        /** One of the three signs of a field: where it begins, where its result begins and where it ends. */
        private fun field(field: Field, cp: Int) {
            val l = look(cp, style)
            when (field.way) {
                Way.SHOWN -> if (cp == field.begin && field.middle > cp) story.hidden = maxOf(story.hidden, field.middle)
                Way.LINK -> when (cp) {
                    field.begin -> { story.hidden = maxOf(story.hidden, field.middle); outside("<w:hyperlink${link(field)} w:history=\"1\">") }
                    field.end -> outside("</w:hyperlink>")
                }
                Way.KEPT -> {
                    if (cp < story.hidden) return
                    val kind = when (cp) { field.begin -> "begin"; field.middle -> "separate"; else -> "end" }
                    if (cp == field.begin) story.open += field
                    if (cp == field.middle) field.inResult = true
                    val form = if (cp == field.begin && field.name.startsWith("FORM")) form(field) else ""
                    put(l, "<w:fldChar w:fldCharType=\"$kind\"" + if (form.isEmpty()) "/>" else ">$form</w:fldChar>")
                    if (cp == field.end) story.open -= field
                }
            }
        }

        private fun link(field: Field): String {
            val words = arguments(field.code)
            var address = ""
            var anchor = ""
            var tip = ""
            var i = 1
            while (i < words.size) {
                when (words[i].lowercase()) {
                    "\\l" -> anchor = words.getOrElse(++i) { "" }
                    "\\o" -> tip = words.getOrElse(++i) { "" }
                    "\\t" -> i++
                    else -> if (!words[i].startsWith("\\") && address.isEmpty()) address = words[i]
                }
                i++
            }
            return (if (address.isEmpty()) "" else " r:id=\"${story.part.link(address)}\"") + (if (anchor.isEmpty()) "" else " w:anchor=\"${xmlEscape(anchor, attribute = true)}\"") +
                if (tip.isEmpty()) "" else " w:tooltip=\"${xmlEscape(tip, attribute = true)}\""
        }

        /** What is known about a field that is filled in: a box to tick, a list to choose from or a place for text. */
        private fun form(field: Field): String {
            val at = (field.begin until maxOf(field.middle, field.end)).firstOrNull { text[it] == '\u0001' }?.let { look(it, style).facts.takeIf { f -> f.data }?.picture } ?: return ""
            return runCatching { DocForms.read(file.data, at) }.getOrDefault("")
        }
    }

    // --- fields -------------------------------------------------------------------------------------------

    /** How a field gets into the new file: as one, as a link, or only what it shows. */
    private enum class Way { KEPT, LINK, SHOWN }

    private class Field(val begin: Int) {
        var middle = -1
        var end = -1
        var way = Way.SHOWN
        var code = ""
        var inResult = false
        val name: String get() = code.trim().substringBefore(' ').uppercase(Locale.ROOT)
    }

    private fun fields(from: Int, to: Int): Map<Int, Field> {
        val marks = HashMap<Int, Field>()
        val stack = ArrayList<Field>()
        for (cp in from until to) when (text[cp]) {
            '\u0013' -> Field(cp).let { stack += it; marks[cp] = it }
            '\u0014' -> stack.lastOrNull()?.takeIf { it.middle < 0 }?.let { it.middle = cp; marks[cp] = it }
            '\u0015' -> stack.removeLastOrNull()?.let { f ->
                f.end = cp
                marks[cp] = f
                val code = StringBuilder()
                var deep = 0
                for (k in f.begin + 1 until if (f.middle >= 0) f.middle else cp) when (val c = text[k]) {
                    '\u0013' -> deep++
                    '\u0015' -> deep--
                    else -> if (deep == 0 && c >= ' ') code.append(c)
                }
                f.code = code.toString()
                val inCode = stack.any { it.middle < 0 }
                val inLink = stack.any { it.middle >= 0 && it.code.isEmpty() && begins(it, "HYPERLINK") }
                f.way = when {
                    f.name == "HYPERLINK" && f.middle >= 0 -> if (inCode || inLink || (f.begin..cp).any { text[it] == '\r' || text[it] == '\u0007' } || arguments(f.code).size < 2) Way.SHOWN else Way.LINK
                    f.name in ONLY_SHOWN && f.middle >= 0 -> Way.SHOWN
                    else -> Way.KEPT
                }
            }
        }
        // One that never ends only shows what it has.
        for (f in stack) f.way = Way.SHOWN
        return marks
    }

    private fun begins(f: Field, name: String): Boolean {
        val code = String(text, f.begin + 1, minOf(name.length + 4, text.size - f.begin - 1))
        return code.trimStart().startsWith(name, ignoreCase = true)
    }

    /** The words of a field; a backslash inside quotation marks stands in front of another one. */
    private fun arguments(code: String): List<String> {
        val list = ArrayList<String>()
        var i = 0
        while (i < code.length) {
            if (code[i].isWhitespace()) { i++; continue }
            val word = StringBuilder()
            if (code[i] == '"' || code[i] == '\u201C') {
                i++
                while (i < code.length && code[i] != '"' && code[i] != '\u201D') { if (code[i] == '\\' && i + 1 < code.length) i++; word.append(code[i++]) }
                i++
            } else while (i < code.length && !code[i].isWhitespace()) word.append(code[i++])
            list += word.toString()
        }
        return list
    }

    // --- notes, names and people --------------------------------------------------------------------------

    private fun notes(at: Int, size: Int = 2): Map<Int, Int> = runCatching { file.list(at, size).let { list -> (0 until list.count).associate { list.cp(it) to it + 1 } } }.getOrDefault(emptyMap())

    private fun noteTexts(notes: Map<Int, Int>, at: Int, from: Int, to: Int, kind: Kind) {
        if (notes.isEmpty()) return
        val foot = kind == Kind.FOOTNOTE
        val part = if (foot) out.footnotes else out.endnotes
        val name = if (foot) "footnote" else "endnote"
        part.xml.append("<w:$name w:type=\"separator\" w:id=\"-1\"><w:p><w:r><w:separator/></w:r></w:p></w:$name>")
        part.xml.append("<w:$name w:type=\"continuationSeparator\" w:id=\"0\"><w:p><w:r><w:continuationSeparator/></w:r></w:p></w:$name>")
        val places = file.list(at, 0)
        for (i in 0 until notes.size) {
            part.xml.append("<w:$name w:id=\"${i + 1}\">")
            val start = from + places.cp(i)
            val end = minOf(from + places.cp(i + 1), to)
            if (i < places.count && start in from until end) story(start, end, kind, part) else part.xml.append("<w:p/>")
            part.xml.append("</w:$name>")
        }
    }

    /** What people have written beside the text, with their names. */
    private fun commentTexts() {
        if (comments.isEmpty()) return
        val signs = file.list(0xBA, 30)
        val places = file.list(0xC2, 0)
        val t = file.table
        val people = runCatching { owners() }.getOrDefault(emptyList())
        // Only newer files know when.
        val (days, room) = file.position(0x41A)
        for (i in 0 until comments.size) {
            val o = signs.data(i)
            val short = String(CharArray(t.u16(o).coerceIn(0, 9)) { t.u16(o + 2 + it * 2).toChar() })
            val name = people.getOrNull(t.u16(o + 20))?.ifEmpty { null } ?: short.ifEmpty { "?" }
            val time = if (i * 18 + 4 <= room) date(t.i32(days + i * 18)) else null
            val into = out.comments.xml
            into.append("<w:comment w:id=\"${i + 1}\" w:author=\"${xmlEscape(name, attribute = true)}\"${time?.let { " w:date=\"$it\"" } ?: ""} w:initials=\"${xmlEscape(short, attribute = true)}\">")
            val start = file.comments + places.cp(i)
            val end = minOf(file.comments + places.cp(i + 1), file.endnotes)
            if (i < places.count && start in file.comments until end) story(start, end, Kind.COMMENT, out.comments) else into.append("<w:p/>")
            into.append("</w:comment>")
        }
    }

    /** The names of those who wrote comments, one behind the other. */
    private fun owners(): List<String> {
        val (from, size) = file.position(0x1BA)
        val list = ArrayList<String>()
        var p = from
        while (p + 2 <= from + size) {
            val n = file.table.u16(p)
            if (p + 2 + n * 2 > from + size) break
            list += String(CharArray(n) { file.table.u16(p + 2 + it * 2).toChar() })
            p += 2 + n * 2
        }
        return list
    }

    /** The words that comments are about. */
    private fun readRemarks() {
        if (comments.isEmpty()) return
        val t = file.table
        val (at, size) = file.position(0x1C2)
        if (size < 6) return
        val extra = t.u16(at + 4)
        val starts = file.list(0x1EA, 4)
        val ends = file.list(0x1F2, 0)
        val places = HashMap<Int, IntRange>()
        var p = at + 6
        for (i in 0 until minOf(t.u16(at + 2), starts.count)) {
            p += 2 + t.u16(p) * 2
            if (p + extra > at + size) break
            places[t.i32(p + 2)] = starts.cp(i)..ends.cp(t.u16(starts.data(i)))
            p += extra
        }
        val signs = file.list(0xBA, 30)
        for (i in 0 until comments.size) {
            val place = places[t.i32(signs.data(i) + 26)] ?: continue
            if (place.first < 0 || place.last <= place.first || place.last > text.size) continue
            bookmarks.getOrPut(place.first) { StringBuilder() }.append("<w:commentRangeStart w:id=\"${i + 1}\"/>")
            bookmarks.getOrPut(place.last) { StringBuilder() }.insert(0, "<w:commentRangeEnd w:id=\"${i + 1}\"/>")
        }
    }

    /** A list of texts, such as names of people, as Word files have many of them. */
    private fun strings(at: Int): List<String> = runCatching {
        val (from, size) = file.position(at)
        val t = file.table
        if (size < 6) return@runCatching emptyList()
        val wide = t.u16(from) == 0xFFFF
        var p = if (wide) from + 2 else from
        val count = t.u16(p)
        val extra = t.u16(p + 2)
        p += 4
        val list = ArrayList<String>()
        for (i in 0 until count) {
            if (p >= from + size) break
            val length = if (wide) t.u16(p) else t.u8(p)
            p += if (wide) 2 else 1
            list += String(CharArray(length) { if (wide) t.u16(p + it * 2).toChar() else t.u8(p + it).toChar() })
            p += length * (if (wide) 2 else 1) + extra
        }
        list
    }.getOrDefault(emptyList())

    private fun readBookmarks() {
        val names = strings(0x142)
        val starts = file.list(0x14A, 4)
        val ends = file.list(0x152, 0)
        for (i in 0 until minOf(names.size, starts.count)) {
            val from = starts.cp(i)
            val to = ends.cp(file.table.u16(starts.data(i)))
            if (from < 0 || to < from || to > text.size) continue
            val id = out.id()
            val start = "<w:bookmarkStart w:id=\"$id\" w:name=\"${xmlEscape(names[i], attribute = true)}\"/>"
            val end = "<w:bookmarkEnd w:id=\"$id\"/>"
            if (from == to) bookmarks.getOrPut(from) { StringBuilder() }.append(start).append(end)
            else { bookmarks.getOrPut(from) { StringBuilder() }.append(start); bookmarks.getOrPut(to) { StringBuilder() }.insert(0, end) }
        }
    }

    /** A moment as Word packs it into 32 bits: minute, hour, day, month and years since 1900. */
    private fun date(v: Int): String? {
        val day = v ushr 11 and 31
        val month = v ushr 16 and 15
        return if (day == 0 || month !in 1..12) null else "%04d-%02d-%02dT%02d:%02d:00Z".format(1900 + (v ushr 20 and 511), month, day, (v ushr 6 and 31).coerceAtMost(23), (v and 63).coerceAtMost(59))
    }

    // --- pages --------------------------------------------------------------------------------------------

    /** The paper, the margins, the columns and the headers of a section. */
    private fun section(index: Int): String {
        val s = sections[index].sprms
        val b = s.b
        val look = Props.section()
        val page = linkedMapOf("w" to 12240, "h" to 15840)
        val margins = linkedMapOf("top" to 1440, "right" to 1800, "bottom" to 1440, "left" to 1800, "header" to 720, "footer" to 720, "gutter" to 0)
        var columns = 1
        var space = 720
        var between = false
        var even = true
        val widths = java.util.TreeMap<Int, Int>()
        val spaces = java.util.TreeMap<Int, Int>()
        val lines = Props.sides()
        var around = 0
        val foot = StringBuilder()
        val end = StringBuilder()
        s.each { op, at, size ->
            when (op) {
                0x3009 -> when (b.u8(at)) { 0 -> "continuous"; 1 -> "nextColumn"; 3 -> "evenPage"; 4 -> "oddPage"; else -> null }.let { if (it != null) look.set("type", "val" to it) else look.drop("type") }
                0x300A -> if (b.u8(at) != 0) look.set("titlePg")
                0x500B -> columns = b.u16(at).coerceIn(0, 44) + 1
                0x900C -> space = b.u16(at)
                0xF203 -> widths[b.u8(at)] = b.u16(at + 1)
                0xF204 -> spaces[b.u8(at)] = b.u16(at + 1)
                0x3005 -> even = b.u8(at) != 0
                0x3019 -> between = b.u8(at) != 0
                0x300E -> look.add("pgNumType", "fmt" to WordValues.number(b.u8(at)))
                0x3011 -> if (b.u8(at) != 0 && look["pgNumType", "start"] == null) look.add("pgNumType", "start" to 1)
                0x501C -> look.add("pgNumType", "start" to b.u16(at))
                0x7044 -> look.add("pgNumType", "start" to b.i32(at).coerceAtLeast(0))
                0xB017 -> margins["header"] = b.u16(at)
                0xB018 -> margins["footer"] = b.u16(at)
                0xB021 -> margins["left"] = b.u16(at)
                0xB022 -> margins["right"] = b.u16(at)
                0x9023 -> margins["top"] = b.i16(at)
                0x9024 -> margins["bottom"] = b.i16(at)
                0xB025 -> margins["gutter"] = b.u16(at)
                0xB01F -> if (b.u16(at) > 0) page["w"] = b.u16(at)
                0xB020 -> if (b.u16(at) > 0) page["h"] = b.u16(at)
                0x301D -> if (b.u8(at) == 2) look.set("pgSz", "orient" to "landscape") else look.drop("pgSz")
                0x301A -> when (b.u8(at)) { 1 -> "center"; 2 -> "both"; 3 -> "bottom"; else -> null }?.let { look.set("vAlign", "val" to it) }
                0x3228 -> if (b.u8(at) != 0) look.set("bidi")
                0x322A -> if (b.u8(at) != 0) look.set("rtlGutter")
                0x5033 -> DocProps.flow(b.u16(at))?.let { look.set("textDirection", "val" to it) }
                0x702B, 0x702C, 0x702D, 0x702E -> lines.line(SIDES[op - 0x702B], b, at, false)
                0xD234, 0xD235, 0xD236, 0xD237 -> if (size >= 8) lines.line(SIDES[op - 0xD234], b, at, true)
                0x522F -> around = b.u16(at)
                0x5015 -> if (b.u16(at) != 0) look.add("lnNumType", "countBy" to b.u16(at))
                0x3013 -> look.takeIf { "lnNumType" in it }?.add("lnNumType", "restart" to listOf("newPage", "newSection", "continuous").getOrElse(b.u8(at)) { "newPage" })
                0x9016 -> look.takeIf { "lnNumType" in it }?.add("lnNumType", "distance" to b.u16(at))
                0x303B -> if (b.u8(at) == 2) foot.insert(0, "<w:pos w:val=\"beneathText\"/>")
                0x5040 -> foot.append("<w:numFmt w:val=\"${WordValues.number(b.u16(at))}\"/>")
                0x503F -> if (b.u16(at) > 1) foot.append("<w:numStart w:val=\"${b.u16(at)}\"/>")
                0x303C -> restart(b.u8(at))?.let { foot.append(it) }
                0x5042 -> end.append("<w:numFmt w:val=\"${WordValues.number(b.u16(at))}\"/>")
                0x5041 -> if (b.u16(at) > 1) end.append("<w:numStart w:val=\"${b.u16(at)}\"/>")
                0x303E -> restart(b.u8(at))?.let { end.append(it) }
                0x5032 -> when (b.u16(at)) { 1 -> "linesAndChars"; 2 -> "lines"; 3 -> "snapToChars"; else -> null }?.let { look.add("docGrid", "type" to it) }
                0x9031 -> look.add("docGrid", "linePitch" to b.u16(at))
            }
        }
        if (look["docGrid", "type"] == null) look.drop("docGrid")
        look.add("pgSz", *page.map { it.key to it.value }.toTypedArray())
        look.set("pgMar", *margins.map { it.key to it.value }.toTypedArray())
        look.set("cols", "num" to columns.takeIf { it > 1 }, "sep" to if (between) 1 else null, "space" to space, "equalWidth" to if (!even && columns > 1) 0 else null)
        if (!even && columns > 1) look.content("cols", (0 until columns).joinToString("") { i -> "<w:col w:w=\"${widths[i] ?: 1440}\"${if (i < columns - 1) " w:space=\"${spaces[i] ?: space}\"" else ""}/>" })
        // The paper lying on its side is said with its size too.
        if (look["pgSz", "orient"] != null && page.getValue("w") < page.getValue("h")) look.drop("pgSz", "orient")
        if (!lines.isEmpty) {
            look.set("pgBorders", "display" to when (around and 7) { 1 -> "firstPage"; 2 -> "notFirstPage"; else -> null }, "offsetFrom" to if (around ushr 5 and 7 == 1) "page" else null, "zOrder" to if (around ushr 3 and 3 == 1) "back" else null)
            look.content("pgBorders", lines.inside())
        }
        look.content("footnotePr", foot.toString())
        look.content("endnotePr", end.toString())
        return margins(index) + look.inside()
    }

    private fun restart(v: Int) = when (v) { 1 -> "<w:numRestart w:val=\"eachSect\"/>"; 2 -> "<w:numRestart w:val=\"eachPage\"/>"; else -> null }

    /** The headers and footers that a section has itself; without one it has that of the section in front of it. */
    private fun margins(index: Int): String {
        val list = file.list(0xF2, 0)
        val out = StringBuilder()
        for ((k, what) in listOf("default" to 1, "even" to 0, "first" to 4, "default" to 3, "even" to 2, "first" to 5).withIndex()) {
            val n = 6 + index * 6 + what.second
            if (n >= list.count) continue
            val from = file.headers + list.cp(n)
            // Behind each of them stands one more end of a paragraph.
            val to = minOf(file.headers + list.cp(n + 1) - 1, file.comments)
            if (to - from < 1 || from < file.headers) continue
            val (part, id) = this.out.margin(k < 3)
            story(from, to, Kind.HEADER, part)
            out.append("<w:${if (k < 3) "header" else "footer"}Reference w:type=\"${what.first}\" r:id=\"$id\"/>")
        }
        return out.toString()
    }

    private fun settings() {
        val (at, size) = file.position(0x192)
        val t = file.table
        val x = out.settings.xml
        fun on(offset: Int, bit: Int) = offset < size && t.u8(at + offset) and bit != 0
        if (on(6, 0x20)) x.append("<w:mirrorMargins/>")
        val tab = if (size > 12) t.u16(at + 10) else 0
        x.append("<w:defaultTabStop w:val=\"${if (tab in 1..31680) tab else 720}\"/>")
        if (on(5, 0x10)) x.append("<w:autoHyphenation/>")
        if (on(0, 1)) x.append("<w:evenAndOddHeaders/>")
        if (footnotes.isNotEmpty()) x.append("<w:footnotePr><w:footnote w:id=\"-1\"/><w:footnote w:id=\"0\"/></w:footnotePr>")
        if (endnotes.isNotEmpty()) x.append("<w:endnotePr><w:endnote w:id=\"-1\"/><w:endnote w:id=\"0\"/></w:endnotePr>")
        // Room above and below paragraphs adds up unless the document says that it does as web pages do.
        x.append("<w:compat>")
        if (!on(9, 0x20)) x.append("<w:doNotExpandShiftReturn/>")
        if (size < 516 || on(512, 4)) x.append("<w:doNotUseHTMLParagraphAutoSpacing/>")
        x.append("</w:compat>")
    }

    private companion object {
        val SIDES = listOf("top", "left", "bottom", "right")
        /** Fields for things that stand in the file themselves. */
        val ONLY_SHOWN = setOf("EMBED", "LINK", "INCLUDEPICTURE", "SHAPE", "CONTROL", "IMPORT", "DDE", "DDEAUTO")
    }
}
