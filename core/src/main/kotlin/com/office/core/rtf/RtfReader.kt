package com.office.core.rtf

import com.office.core.docx.DocxImages
import com.office.core.docx.DocxTable
import com.office.core.docx.Symbols
import com.office.core.drawing.PictureSize
import com.office.core.ole.Blips
import com.office.core.text.Alignment
import com.office.core.text.EMBED_CHAR
import com.office.core.text.Embed
import com.office.core.text.EmbedKind
import com.office.core.text.ListType
import com.office.core.text.Paragraph
import com.office.core.text.ParagraphStyle
import com.office.core.text.TextDocument
import com.office.core.text.TextRun
import com.office.core.xml.xmlEscape
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/** How text looks. [color] and [back] count the entries of the colour table, [raise] is 1 for superscript and -1 for subscript. */
internal data class CharProps(
    var bold: Boolean = false,
    var italic: Boolean = false,
    var underline: Boolean = false,
    var strike: Boolean = false,
    var halfPoints: Int? = null,
    var color: Int = 0,
    var font: Int = -1,
    var hidden: Boolean = false,
    var back: Int = 0,
    var raise: Int = 0,
)

/** What a paragraph is like. [words] are all control words about it since the last `\pard`, as they stand in the file. */
internal data class ParaProps(
    var align: Alignment = Alignment.START,
    var style: Int = 0,
    var outline: Int = -1,
    var inTable: Boolean = false,
    var list: Int = 0,
    var level: Int = 0,
    var old: ListType = ListType.NONE,
    var words: List<String> = emptyList(),
)

/** One character, which stands at [start] until [end] in the file. A picture, a table or another object is one as well. */
internal class RtfChar(val ch: Char, val start: Int, var end: Int, val props: CharProps, val embed: Int? = null)

/**
 * A paragraph of the file. Its mark stands at [mark] until [end]; the last one and tables have none, there both are the same.
 * [labels] are the bullets or numbers in front of it, [fields] the places of fields with the characters they show and
 * [breaks] where new sections and pages begin in it.
 */
internal class RtfParagraph(
    val chars: List<RtfChar>,
    val mark: Int,
    val end: Int,
    val props: ParaProps,
    val markProps: CharProps,
    val labels: List<IntRange>,
    val fields: List<Pair<IntRange, IntRange>>,
    val shown: Paragraph,
    val table: Boolean = false,
    val breaks: List<IntRange> = emptyList(),
)

/** An RTF file and all places that are needed to change it. */
internal class RtfSource(
    val document: TextDocument,
    val paragraphs: List<RtfParagraph>,
    /** Where the text begins, behind the tables of fonts, colours, styles and lists. */
    val head: Int,
    val tail: Int,
    /** The places of the closing braces of those tables that can take more. */
    val tables: Map<String, Int>,
    val styles: Map<Int, String>,
    val lists: Set<Int>,
    val extra: (CharProps) -> String?,
)

/** Where the text of the current group goes. */
private enum class Dest { BODY, SKIP, FONT_TABLE, COLOR_TABLE, STYLE_SHEET, LIST_TABLE, LIST_OVERRIDES, LIST_TEXT, OLD_LIST, PICTURE }

private class GroupState(
    val chars: CharProps,
    val para: ParaProps,
    var dest: Dest,
    var uc: Int,
    /** Set behind `\*` in the text until the word that says what it is. */
    var starred: Boolean = false,
)

internal class RtfReader(private val src: ByteArray) {
    private var pos = 0
    private var token = 0
    private var state = GroupState(CharProps(), ParaProps(), Dest.BODY, 1)
    private val stack = ArrayList<GroupState>()
    private val groups = ArrayList<Int>()
    private var skipChars = 0

    private var defaultCharset: Charset = Charset.forName("windows-1252")
    private var defaultFont = 0
    private val fontCharsets = HashMap<Int, Charset>()
    private val fontNames = HashMap<Int, String>()
    private val colors = ArrayList<Int?>()
    private val styleNames = HashMap<Int, String>()
    private val listKinds = HashMap<Int, List<Int>>()
    private val lists = HashMap<Int, Int>()

    // Text being collected for a table entry (font name, style name, colour) or list label.
    private val destText = StringBuilder()
    private var destNumber = 0
    private var colorParts = intArrayOf(-1, -1, -1)
    private val listLabel = StringBuilder()
    private var kinds = ArrayList<Int>()

    private val paragraphs = ArrayList<RtfParagraph>()
    private val embeds = LinkedHashMap<Int, Embed>()
    private var chars = ArrayList<RtfChar>()
    private var labels = ArrayList<IntRange>()
    private var fields = ArrayList<Pair<IntRange, IntRange>>()
    private var breaks = ArrayList<IntRange>()
    private var paraLabel: String? = null
    private var head = 0
    private var tail = src.size
    private val tables = HashMap<String, Int>()
    private var notes = 0

    // Tables: cells of the current row, rows of the current table.
    private val cell = StringBuilder()
    private val row = ArrayList<String>()
    private val table = ArrayList<List<String>>()
    private var closed = 0
    private var tableEnd = 0

    /** A picture, shape or note that is being read; [what] is the word it began with. */
    private class Pending(val depth: Int, val start: Int, val what: String, val label: String = "") { var picture: Embed? = null }
    private class Picture(val depth: Int) {
        val data = ByteArrayOutputStream()
        var half = -1
        var kind = ""
        var width = 0
        var height = 0
        var scaleX = 100
        var scaleY = 100
    }
    private class OpenField(val depth: Int, val start: Int, val paragraph: Int, val from: Int)

    private var pending: Pending? = null
    private var picture: Picture? = null
    private val openFields = ArrayList<OpenField>()

    private var bytes = ByteArray(256)
    private var from = IntArray(256)
    private var to = IntArray(256)
    private var count = 0

    fun read(): RtfSource {
        while (pos < src.size) {
            token = pos
            when (val c = src[pos].toInt() and 0xFF) {
                '{'.code -> {
                    pos++; flushBytes(); skipChars = 0
                    stack += state; groups += token
                    if (state.dest == Dest.STYLE_SHEET) { destNumber = 0; destText.clear() }
                    state = GroupState(state.chars.copy(), state.para.copy(), state.dest, state.uc)
                }
                '}'.code -> {
                    pos++; flushBytes(); skipChars = 0
                    if (stack.size <= 1) { tail = token; break }
                    endGroup()
                }
                '\\'.code -> controlWord()
                '\r'.code, '\n'.code, 0 -> pos++
                else -> { pos++; if (skipChars > 0) skipped() else rawByte(c) }
            }
        }
        flushBytes()
        if (row.isNotEmpty() || cell.isNotBlank()) { endRow(); tableEnd = tail }
        endParagraph(tail, tail, last = true)
        flushTable()
        val shown = paragraphs.map { it.shown }.ifEmpty { listOf(Paragraph(emptyList())) }
        return RtfSource(TextDocument(shown, lossyImport = false, embeds = embeds), paragraphs, head, tail, tables, styleNames, lists.keys, ::extra)
    }

    private fun endGroup() {
        val ending = state
        val start = groups.removeAt(groups.lastIndex)
        state = stack.removeAt(stack.lastIndex)
        when (ending.dest) {
            Dest.STYLE_SHEET -> if (destText.isNotEmpty()) {
                if (destNumber >= 0) styleNames[destNumber] = destText.toString().trim().trimEnd(';').lowercase()
                destText.clear()
            }
            Dest.FONT_TABLE -> endFont()
            else -> {}
        }
        if (ending.dest != state.dest) when (ending.dest) {
            Dest.FONT_TABLE -> header("fonts")
            Dest.COLOR_TABLE -> header("colors")
            Dest.STYLE_SHEET -> header("styles")
            Dest.LIST_TABLE -> header("lists")
            Dest.LIST_OVERRIDES -> header("overrides")
            Dest.LIST_TEXT -> {
                paraLabel = listLabel.toString().trim()
                listLabel.clear()
                labels += start until pos
            }
            Dest.OLD_LIST -> {
                state.para.old = ending.para.old
                state.para.words += String(src, start, pos - start, Charsets.ISO_8859_1)
            }
            else -> {}
        }
        picture?.takeIf { stack.size < it.depth }?.let { p ->
            picture = null
            pending?.picture = pending?.picture ?: embed(p)
        }
        pending?.takeIf { stack.size < it.depth }?.let { p -> pending = null; put(p) }
        openFields.lastOrNull()?.takeIf { stack.size < it.depth }?.let { f ->
            openFields.removeAt(openFields.lastIndex)
            if (f.paragraph == paragraphs.size && chars.size > f.from) fields += (f.start until pos) to (f.from until chars.size)
        }
    }

    /** One of the tables in front of the text has ended. */
    private fun header(name: String) {
        if (paragraphs.isNotEmpty() || chars.isNotEmpty() || table.isNotEmpty() || row.isNotEmpty()) return
        tables[name] = token
        head = pos
    }

    private fun endFont() {
        val name = destText.toString().substringBefore(';').trim()
        if (name.isNotEmpty()) fontNames[destNumber] = name
        destText.clear()
    }

    // --- pictures and other objects -----------------------------------------------------------------------------

    private fun begin(what: String, label: String = "") {
        if (pending == null) pending = Pending(stack.size, groups.lastOrNull() ?: token, what, label)
        state.dest = Dest.SKIP
    }

    private fun put(p: Pending) {
        if (inCell()) return
        val last = chars.lastOrNull()
        // The same picture once more for old programs.
        if (p.what == "nonshppict" && last?.embed != null && (last.end until p.start).all { src[it] <= 32 }) { last.end = pos; return }
        val e = p.picture ?: Embed(if (p.what == "footnote") EmbedKind.FIELD else EmbedKind.OBJECT, "", label = p.label)
        val id = embeds.size + 1
        embeds[id] = e
        chars += RtfChar(EMBED_CHAR, p.start, pos, state.chars.copy(), id)
    }

    private fun embed(p: Picture): Embed? {
        val data = p.data.toByteArray()
        if (data.size < 16) return null
        val wide = p.width * p.scaleX.coerceIn(1, 1000) / 100.0
        val high = p.height * p.scaleY.coerceIn(1, 1000) / 100.0
        val (file, kind) = when (p.kind) {
            "pngblip" -> data to "png"
            "jpegblip" -> data to "jpeg"
            "emfblip" -> data to "emf"
            "wmetafile" -> runCatching { Blips.placed(data, p.width * 635, p.height * 635) }.getOrDefault(data) to "wmf"
            "dibitmap" -> (runCatching { Blips.bitmap(data) }.getOrNull() ?: return null) to "bmp"
            else -> return null
        }
        val size = PictureSize.of(file)
        val w = if (wide > 0) wide / 15 else size?.let { it.widthPt / 0.75 } ?: 200.0
        val h = if (high > 0) high / 15 else size?.let { it.heightPt / 0.75 } ?: 150.0
        return DocxImages.newImage(file, kind, w.toInt().coerceIn(1, 20000), h.toInt().coerceIn(1, 20000), 700)
    }

    private fun pictureByte(p: Picture, c: Int) {
        val v = Character.digit(c, 16)
        if (v < 0) return
        if (p.half < 0) p.half = v else { p.data.write(p.half * 16 + v); p.half = -1 }
    }

    // --- characters ---------------------------------------------------------------------------------------------

    private fun rawByte(b: Int) {
        when (state.dest) {
            Dest.SKIP, Dest.LIST_TABLE, Dest.LIST_OVERRIDES, Dest.OLD_LIST -> {}
            Dest.PICTURE -> picture?.let { pictureByte(it, b) }
            // Colour entries end at each ';', between the control words that set them.
            Dest.COLOR_TABLE -> if (b == ';'.code) {
                colors += if (colorParts.all { it < 0 }) null else (colorParts[0].coerceIn(0, 255) shl 16) or (colorParts[1].coerceIn(0, 255) shl 8) or colorParts[2].coerceIn(0, 255)
                colorParts = intArrayOf(-1, -1, -1)
            }
            else -> {
                if (count == bytes.size) { bytes = bytes.copyOf(count * 2); from = from.copyOf(count * 2); to = to.copyOf(count * 2) }
                bytes[count] = b.toByte(); from[count] = token; to[count] = pos
                count++
            }
        }
    }

    /** A character for programs that do not know Unicode: it belongs to the one before. */
    private fun skipped() {
        skipChars--
        if (state.dest == Dest.BODY) chars.lastOrNull()?.end = pos
    }

    private fun font(): Int = if (state.chars.font >= 0) state.chars.font else defaultFont

    private fun flushBytes() {
        val n = count.also { count = 0 }
        if (n == 0) return
        val charset = fontCharsets[font()] ?: defaultCharset
        val s = String(bytes, 0, n, charset)
        if (state.dest != Dest.BODY || s.length == n) {
            if (s.length == n) for (i in 0 until n) emit(s[i], from[i], to[i]) else s.forEach { emit(it, from[0], to[n - 1]) }
            return
        }
        // Several bytes for one character: find out which ones.
        var i = 0
        while (i < n) {
            var size = 1
            var part = String(bytes, i, 1, charset)
            while (size < 4 && i + size < n && '\uFFFD' in part) { size++; part = String(bytes, i, size, charset).let { if (it.length > 1 && it.last() != '\uFFFD' && it.first() == '\uFFFD') "\uFFFD" else it } }
            if ('\uFFFD' in part) { size = 1; part = "\uFFFD" }
            part.forEachIndexed { k, ch -> emit(ch, if (k == 0) from[i] else to[i + size - 1], to[i + size - 1]) }
            i += size
        }
    }

    private fun emit(ch: Char, start: Int, end: Int) {
        when (state.dest) {
            Dest.FONT_TABLE, Dest.STYLE_SHEET -> destText.append(ch)
            Dest.LIST_TEXT -> listLabel.append(ch)
            Dest.BODY -> if (!state.chars.hidden && (ch >= ' ' || ch == '\t' || ch == '\n' && src[start] == '\\'.code.toByte() && src[start + 1] != '\''.code.toByte())) {
                val sign = if (ch.code in 0x21..0xFF || ch.code in 0xF021..0xF0FF) fontNames[font()]?.takeIf(Symbols::isFont)?.let { Symbols.plain((0xF000 + (ch.code and 0xFF)).toChar().toString(), it) } else null
                val shown = sign?.takeIf { it.isNotEmpty() } ?: ch.toString()
                if (inCell()) cell.append(shown)
                else {
                    val look = chars.lastOrNull()?.props?.takeIf { it == state.chars } ?: state.chars.copy()
                    shown.forEachIndexed { k, c -> chars += RtfChar(c, if (k == 0) start else end, end, look) }
                }
            }
            else -> {}
        }
    }

    /** What our text has no words for, the way Word documents say it. */
    private fun extra(p: CharProps): String? = buildString {
        fontNames[p.font]?.takeIf { !Symbols.isFont(it) }?.let { f -> xmlEscape(f, attribute = true).let { append("""<w:rFonts w:ascii="$it" w:hAnsi="$it" w:cs="$it"/>""") } }
        colors.getOrNull(p.color)?.takeIf { p.color > 0 }?.let { append("""<w:color w:val="${"%06X".format(it)}"/>""") }
        colors.getOrNull(p.back)?.takeIf { p.back > 0 }?.let { append("""<w:shd w:val="clear" w:color="auto" w:fill="${"%06X".format(it)}"/>""") }
        if (p.raise != 0) append("""<w:vertAlign w:val="${if (p.raise > 0) "superscript" else "subscript"}"/>""")
    }.ifEmpty { null }

    private fun runs(): List<TextRun> {
        val runs = ArrayList<TextRun>()
        var i = 0
        while (i < chars.size) {
            val p = chars[i].props
            var k = i + 1
            if (chars[i].embed == null) while (k < chars.size && chars[k].embed == null && chars[k].props == p) k++
            runs += TextRun(
                String(CharArray(k - i) { chars[i + it].ch }), p.bold, p.italic, p.underline, p.strike,
                p.halfPoints?.let { it / 2f }, chars[i].embed, extra(p),
            )
            i = k
        }
        return runs
    }

    // --- paragraphs and tables ----------------------------------------------------------------------------------

    /** The mark of the paragraph stands at [mark] until [end]. */
    private fun endParagraph(mark: Int, end: Int, last: Boolean = false) {
        if (!last && state.dest != Dest.BODY) return
        if (inCell() && !last) { cell.append('\n'); return }
        if (last && chars.isEmpty()) return
        flushTable()
        val para = state.para.copy()
        val name = styleNames[para.style].orEmpty()
        val style = when {
            name == "title" -> ParagraphStyle.TITLE
            name.startsWith("heading 1") || para.outline == 0 -> ParagraphStyle.HEADING1
            name.startsWith("heading 2") || para.outline == 1 -> ParagraphStyle.HEADING2
            name.startsWith("heading 3") || para.outline == 2 -> ParagraphStyle.HEADING3
            name == "quote" -> ParagraphStyle.QUOTE
            else -> ParagraphStyle.NORMAL
        }
        paragraphs += RtfParagraph(chars, mark, end, para, state.chars.copy(), labels, fields, Paragraph(runs(), style, list(para), para.align, source = "$ORIGIN${paragraphs.size}"), breaks = breaks)
        closed = end
        clear()
    }

    /** Whether text stands in a table: until its row ends even where nothing says so. */
    private fun inCell() = state.para.inTable || row.isNotEmpty() && pos <= lastCell

    private val lastCell: Int by lazy {
        val word = "\\cell".toByteArray()
        (src.size - 6 downTo 0).firstOrNull { at -> word.indices.all { src[at + it] == word[it] } && !isLetter(src[at + 5].toInt().toChar()) } ?: -1
    }

    private fun clear() {
        chars = ArrayList()
        labels = ArrayList()
        fields = ArrayList()
        breaks = ArrayList()
        paraLabel = null
    }

    private fun list(para: ParaProps): ListType {
        val label = paraLabel
        val kind = lists[para.list]?.let(listKinds::get)?.let { it.getOrNull(para.level) ?: it.lastOrNull() }
        return when {
            para.list > 0 && kind != null -> if (kind == 23) ListType.BULLET else if (kind == 255 && label.isNullOrEmpty()) ListType.NONE else if (kind == 255) sort(label) else ListType.NUMBERED
            para.old != ListType.NONE -> para.old
            !label.isNullOrEmpty() -> sort(label)
            else -> if (para.list > 0) ListType.BULLET else ListType.NONE
        }
    }

    private fun sort(label: String?) = if (label.orEmpty().any { it.isLetterOrDigit() }) ListType.NUMBERED else ListType.BULLET

    /** Text that stands in a table although nothing has said so before it. */
    private fun intoCell() {
        chars.forEach { if (it.embed == null) cell.append(it.ch) }
        clear()
    }

    private fun endCell() {
        intoCell()
        row += cell.toString().trimEnd('\n')
        cell.clear()
    }

    private fun endRow() {
        if (cell.isNotBlank()) endCell()
        cell.clear()
        if (row.isNotEmpty()) table += row.toList()
        row.clear()
        tableEnd = pos
    }

    private fun flushTable() {
        if (table.isEmpty()) return
        val id = embeds.size + 1
        embeds[id] = DocxTable.embed(DocxTable.create(table.size, table.maxOf { it.size }, table))
        val end = tableEnd
        val place = RtfChar(EMBED_CHAR, maxOf(closed, head), end, CharProps(), id)
        paragraphs += RtfParagraph(
            listOf(place), end, end, ParaProps(), CharProps(), emptyList(), emptyList(),
            Paragraph(listOf(TextRun(EMBED_CHAR.toString(), embedId = id)), source = "$ORIGIN${paragraphs.size}"), table = true,
        )
        closed = end
        table.clear()
    }

    // --- control words ------------------------------------------------------------------------------------------

    private fun controlWord() {
        pos++ // backslash
        if (pos >= src.size) return
        val c = src[pos].toInt().toChar()
        if (!isLetter(c)) {
            pos++
            when (c) {
                '\'' -> {
                    val hex = String(src, pos, minOf(2, src.size - pos), Charsets.ISO_8859_1)
                    pos = minOf(pos + 2, src.size)
                    if (skipChars > 0) skipped() else hex.toIntOrNull(16)?.let { rawByte(it) }
                }
                '\\', '{', '}' -> if (skipChars > 0) skipped() else rawByte(c.code)
                '~' -> literal('\u00A0')
                '_' -> literal('\u2011')
                '*' -> { flushBytes(); state.starred = state.dest == Dest.BODY; if (state.dest != Dest.PICTURE || picture?.depth != stack.size) state.dest = Dest.SKIP }
                '\n', '\r' -> { flushBytes(); endParagraph(token, pos) }
                else -> {}
            }
            return
        }
        flushBytes()
        val start = pos
        while (pos < src.size && isLetter(src[pos].toInt().toChar())) pos++
        val word = String(src, start, pos - start, Charsets.ISO_8859_1)
        var param: Int? = null
        if (pos < src.size && (isDigit(src[pos]) || src[pos] == '-'.code.toByte() && pos + 1 < src.size && isDigit(src[pos + 1]))) {
            val ps = pos
            pos++
            while (pos < src.size && isDigit(src[pos])) pos++
            param = String(src, ps, pos - ps, Charsets.ISO_8859_1).toIntOrNull()
        }
        val end = pos
        if (pos < src.size && src[pos] == ' '.code.toByte()) pos++
        if (word == "bin") {
            val n = (param ?: 0).coerceIn(0, src.size - pos)
            if (state.dest == Dest.PICTURE) picture?.data?.write(src, pos, n)
            pos += n
            return
        }
        apply(word, param)
        if (state.dest == Dest.BODY && ofParagraph(word)) state.para.words += String(src, token, end - token, Charsets.ISO_8859_1)
    }

    private fun isLetter(c: Char) = c in 'a'..'z' || c in 'A'..'Z'
    private fun isDigit(b: Byte) = b in 48..57

    private fun literal(c: Char) {
        flushBytes()
        if (skipChars > 0) skipped() else emit(c, token, pos)
    }

    private fun apply(word: String, param: Int?) {
        val ch = state.chars
        val on = param != 0
        if (state.starred) {
            state.starred = false
            when (word) { "shppict" -> begin(word); "do" -> begin("shp"); "footnote" -> begin(word, "${++notes}"); "pn", "listtext", "pntext" -> state.dest = Dest.BODY }
        }
        when (word) {
            // Destinations.
            "fonttbl" -> { state.dest = Dest.FONT_TABLE; destText.clear() }
            "colortbl" -> { state.dest = Dest.COLOR_TABLE; colors.clear() }
            "stylesheet" -> { state.dest = Dest.STYLE_SHEET; destText.clear() }
            "listtable" -> state.dest = Dest.LIST_TABLE
            "listoverridetable" -> state.dest = Dest.LIST_OVERRIDES
            "listtext", "pntext" -> if (state.dest == Dest.BODY) { state.dest = Dest.LIST_TEXT; listLabel.clear() }
            "pn" -> if (state.dest == Dest.BODY) state.dest = Dest.OLD_LIST
            "pict" -> if (state.dest == Dest.BODY || pending != null) {
                begin(word)
                if (picture == null && pending?.picture == null) { state.dest = Dest.PICTURE; picture = Picture(stack.size) }
            }
            "shp", "object", "nonshppict" -> if (state.dest == Dest.BODY) begin(word)
            "footnote" -> if (state.dest == Dest.BODY) begin(word, "${++notes}")
            "info", "header", "headerl", "headerr", "headerf", "footer", "footerl", "footerr", "footerf", "annotation", "fldinst", "themedata", "colorschememapping",
            "datastore", "latentstyles", "rsidtbl", "generator", "xmlnstbl", "mmathPr", "pgdsctbl", "filetbl", "revtbl", "bkmkstart", "bkmkend", "nonesttables", "tc", "xe", "rxe", "txe",
            -> state.dest = Dest.SKIP
            "field" -> if (state.dest == Dest.BODY && !inCell()) openFields += OpenField(stack.size, groups.lastOrNull() ?: token, paragraphs.size, chars.size)

            // Pictures.
            "pngblip", "jpegblip", "emfblip", "wmetafile", "dibitmap" -> picture?.kind = word
            "picwgoal" -> picture?.width = param ?: 0
            "pichgoal" -> picture?.height = param ?: 0
            "picscalex" -> picture?.scaleX = param ?: 100
            "picscaley" -> picture?.scaleY = param ?: 100

            // Document settings.
            "rtf" -> head = pos
            "ansicpg" -> param?.let { cp -> (runCatching { Charset.forName(if (cp == 65001) "UTF-8" else "windows-$cp") }.getOrNull() ?: runCatching { Charset.forName("IBM$cp") }.getOrNull())?.let { defaultCharset = it } }
            "mac" -> defaultCharset = runCatching { Charset.forName("x-MacRoman") }.getOrDefault(defaultCharset)
            "pc" -> defaultCharset = runCatching { Charset.forName("IBM437") }.getOrDefault(defaultCharset)
            "pca" -> defaultCharset = runCatching { Charset.forName("IBM850") }.getOrDefault(defaultCharset)
            "deff" -> defaultFont = param ?: 0
            "f" -> if (state.dest == Dest.FONT_TABLE) { if (destText.isNotEmpty()) endFont(); destNumber = param ?: 0 } else ch.font = param ?: 0
            "fcharset" -> if (state.dest == Dest.FONT_TABLE) charsetFor(param ?: 0)?.let { fontCharsets[destNumber] = it }
            "red" -> colorParts[0] = param ?: 0
            "green" -> colorParts[1] = param ?: 0
            "blue" -> colorParts[2] = param ?: 0
            "s" -> if (state.dest == Dest.STYLE_SHEET) { destText.clear(); destNumber = param ?: 0 } else state.para.style = param ?: 0
            "cs", "ds", "ts", "tsrowd" -> if (state.dest == Dest.STYLE_SHEET) destNumber = -1
            "list" -> if (state.dest == Dest.LIST_TABLE) kinds = ArrayList()
            "listlevel" -> if (state.dest == Dest.LIST_TABLE) kinds += 0
            "levelnfc", "levelnfcn" -> if (state.dest == Dest.LIST_TABLE && kinds.isNotEmpty()) kinds[kinds.lastIndex] = param ?: 0
            "listid" -> if (state.dest == Dest.LIST_TABLE) { listKinds[param ?: 0] = kinds; kinds = ArrayList() } else destNumber = param ?: 0
            "uc" -> state.uc = (param ?: 1).coerceIn(0, 100)
            "u" -> {
                emit(((param ?: 0) and 0xFFFF).toChar(), token, pos)
                skipChars = state.uc
            }

            // Characters.
            "b" -> ch.bold = on
            "i" -> ch.italic = on
            "ul", "uld", "uldb", "ulw", "ulth", "uldash", "ulwave", "uldashd", "uldashdd", "ulthd", "ulthdash", "ulhwave", "ululdbwave", "ulldash" -> ch.underline = on
            "ulnone" -> ch.underline = false
            "strike", "striked" -> ch.strike = on
            "fs" -> ch.halfPoints = param?.takeIf { it != 24 && it > 0 }
            "cf" -> ch.color = param ?: 0
            "highlight", "chcbpat", "cb" -> ch.back = param ?: 0
            "super" -> ch.raise = if (on) 1 else 0
            "sub" -> ch.raise = if (on) -1 else 0
            "nosupersub" -> ch.raise = 0
            "v" -> ch.hidden = on
            "plain" -> ch.apply { bold = false; italic = false; underline = false; strike = false; halfPoints = null; color = 0; hidden = false; font = -1; back = 0; raise = 0 }

            // Special characters.
            "par" -> endParagraph(token, pos)
            "sect" -> if (chars.isNotEmpty()) endParagraph(token, pos) else if (state.dest == Dest.BODY) breaks += token until pos
            "page", "column" -> if (state.dest == Dest.BODY) breaks += token until pos
            "line" -> literal('\n')
            "tab" -> literal('\t')
            "emdash" -> literal('\u2014')
            "endash" -> literal('\u2013')
            "emspace", "enspace", "qmspace" -> literal(' ')
            "bullet" -> literal('\u2022')
            "lquote" -> literal('\u2018')
            "rquote" -> literal('\u2019')
            "ldblquote" -> literal('\u201C')
            "rdblquote" -> literal('\u201D')

            // Paragraphs.
            "pard" -> state.para.apply { align = Alignment.START; style = 0; outline = -1; inTable = false; list = 0; level = 0; old = ListType.NONE; words = emptyList() }
            "ql" -> state.para.align = Alignment.START
            "qc" -> state.para.align = Alignment.CENTER
            "qr" -> state.para.align = Alignment.END
            "qj" -> state.para.align = Alignment.JUSTIFY
            "outlinelevel" -> state.para.outline = param ?: -1
            "ls" -> if (state.dest == Dest.LIST_OVERRIDES) lists[param ?: 0] = destNumber else state.para.list = param ?: 0
            "ilvl" -> state.para.level = (param ?: 0).coerceIn(0, 8)
            "pnlvlblt" -> state.para.old = ListType.BULLET
            "pnlvlbody", "pnlvl" -> state.para.old = ListType.NUMBERED
            "pnlvlcont" -> state.para.old = ListType.NONE
            "intbl" -> if (state.dest == Dest.BODY) { state.para.inTable = true; intoCell() }
            "cell" -> if (state.dest == Dest.BODY) endCell()
            "row" -> if (state.dest == Dest.BODY) endRow()
            "nestcell" -> if (state.dest == Dest.BODY) cell.append('\t')
            "nestrow" -> if (state.dest == Dest.BODY) cell.append('\n')
            else -> {}
        }
    }

    private fun charsetFor(rtfCharset: Int): Charset? = runCatching {
        when (rtfCharset) {
            0 -> Charset.forName("windows-1252")
            2 -> null // symbol
            77 -> Charset.forName("x-MacRoman")
            128 -> Charset.forName("Shift_JIS")
            129 -> Charset.forName("x-windows-949")
            134 -> Charset.forName("GBK")
            136 -> Charset.forName("Big5")
            161 -> Charset.forName("windows-1253")
            162 -> Charset.forName("windows-1254")
            163 -> Charset.forName("windows-1258")
            177 -> Charset.forName("windows-1255")
            178 -> Charset.forName("windows-1256")
            186 -> Charset.forName("windows-1257")
            204 -> Charset.forName("windows-1251")
            222 -> Charset.forName("x-windows-874")
            238 -> Charset.forName("windows-1250")
            else -> null
        }
    }.getOrNull()

    companion object {
        /** Stands in front of the number of a paragraph, which goes with it through the editor. */
        const val ORIGIN = "rtf "

        private val PARAGRAPH = setOf(
            "li", "lin", "ri", "rin", "fi", "culi", "curi", "cufi", "sb", "sa", "sbauto", "saauto", "lisb", "lisa", "sl", "slmult", "ql", "qc", "qr", "qj", "qd", "qk", "qt",
            "s", "ls", "ilvl", "outlinelevel", "keep", "keepn", "pagebb", "widctlpar", "nowidctlpar", "hyphpar", "contextualspace", "adjustright", "aspalpha", "aspnum", "faauto",
            "fahang", "facenter", "faroman", "favar", "fafixed", "ltrpar", "rtlpar", "itap", "tx", "tb", "box", "cbpat", "cfpat", "shading", "noline", "level", "indmirror", "nosnaplinegrid",
        )

        private fun ofParagraph(word: String) = word in PARAGRAPH || word.startsWith("brdr") || word.startsWith("tq") || word.startsWith("tl") && word != "tlswg" || word == "brsp"
    }
}
